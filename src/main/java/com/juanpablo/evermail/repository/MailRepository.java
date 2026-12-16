package com.juanpablo.evermail.repository;

import com.juanpablo.evermail.dao.*;
import com.juanpablo.evermail.config.AppConstants;
import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.service.KeyStoreService;
import com.juanpablo.evermail.util.SecurityUtil;
import java.time.Instant;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;

/** Reconciles provider pages with local headers and stores encrypted bodies independently of page coverage. */
public class MailRepository {
    // MIME limits bound the plaintext/inline images; allow JSON escaping and encrypted Base64 expansion.
    private static final long DOWNLOAD_RESERVATION = 24L * 1024 * 1024;
    private static final com.google.gson.Gson JSON = new com.google.gson.Gson();
    private final TransactionManager transactions;
    private final AccountRepository accounts;
    private final SecurityUtil security;
    private final KeyStoreService keys;
    private final MailDAO mails;
    private final RecipientDAO recipients;
    private final InboxStateDAO states = new InboxStateDAO();

    public MailRepository(TransactionManager transactions, AccountRepository accounts, SecurityUtil security, KeyStoreService keys) {
        this.transactions = transactions;
        this.accounts = accounts;
        this.security = security;
        this.keys = keys;
        var metadata = new MetadataCipher(security, keys);
        mails = new MailDAO(metadata);
        recipients = new RecipientDAO(metadata);
    }

    public record ArchiveHeader(long id, String subject, String date, String sender) {
        @Override public String toString() { return "ArchiveHeader"; }
    }

    /** Archive entries have no trustworthy IMAP UID. Read at most one page without fetching bodies. */
    public List<ArchiveHeader> archiveHeaders(UUID accountId, long before) throws EvermailException {
        var key = keys.read(accounts.require(accountId).getKeyRef());
        record Row(long id, String cipher) {}
        var rows = transactions.read(c -> Sql.list(c, """
                SELECT source_id,header_cipher FROM archived_mail WHERE id_account=? AND source_id<?
                ORDER BY source_id DESC LIMIT ?
                """, r -> new Row(r.getLong(1), r.getString(2)), accountId, before, AppConstants.MAX_EMAILS_DISPLAYED));
        List<ArchiveHeader> result = new ArrayList<>(rows.size());
        for (Row row : rows) {
            var context = new CryptoContext(accountId, new UUID(0, row.id()), "archive.header");
            String[] fields = JSON.fromJson(security.decrypt(row.cipher(), key, context), String[].class);
            result.add(new ArchiveHeader(row.id(), fields[0], fields[1], fields[2]));
        }
        return result;
    }

    public String archiveBody(UUID accountId, long sourceId) throws EvermailException {
        var account = accounts.require(accountId);
        String cipher = transactions.read(c -> Sql.one(c,
                "SELECT body_cipher FROM archived_mail WHERE id_account=? AND source_id=?",
                r -> r.getString(1), accountId, sourceId));
        if (cipher == null) throw new MailFetchException(ErrorCode.MAIL_NOT_FOUND, "Archived message not found");
        return security.decrypt(cipher, keys.read(account.getKeyRef()),
                new CryptoContext(accountId, new UUID(0, sourceId), "archive.body"));
    }

    public InboxPage readInbox(UUID accountId, InboxCursor cursor, int size) throws EvermailException {
        return readMailbox(accountId, MailFolder.INBOX, cursor, size);
    }

    /**
     * Reads a page of headers within the locally inspected UID range.
     * @param accountId owning account
     * @param folder logical mailbox selected by the reader
     * @param cursor null for the newest page, otherwise the continuation issued for this mailbox generation
     * @param size requested header count, from 1 to 50
     * @return local headers and an indication of whether more provider data is needed
     * @throws EvermailException if the cursor is invalid or the local data cannot be read
     */
    public InboxPage readMailbox(UUID accountId, MailFolder folder, InboxCursor cursor, int size) throws EvermailException {
        accounts.require(accountId);
        if (size < 1 || size > 50 || (cursor != null && (!cursor.getAccountId().equals(accountId) || cursor.getFolder() != folder))) {
            throw new MailFetchException(ErrorCode.CURSOR_INVALID, "Invalid page request");
        }
        return transactions.read(c -> {
            InboxStateDAO.Row state = states.find(c, accountId, folder);
            if (state == null) {
                if (cursor != null) {
                    throw new MailFetchException(ErrorCode.CURSOR_INVALID, "Inbox generation is unavailable");
                }
                return new InboxPage(List.of(), null, true, true, true);
            }
            if (cursor != null && (cursor.getUidValidity() != state.getValidity() || !cursor.getMailboxName().equals(state.getMailboxName()))) {
                throw new MailFetchException(ErrorCode.CURSOR_INVALID, "Inbox generation changed");
            }
            // Search can cache sparse matches newer than the last refresh without extending its coverage.
            long before = cursor == null ? Math.min(state.getUpper(), Long.MAX_VALUE - 1) + 1 : cursor.getBeforeUid();
            List<MailDAO.Row> rows = mails.page(c, accountId, folder, state.getMailboxName(), state.getValidity(), before, state.getLower(), size + 1);
            boolean localMore = rows.size() > size;
            List<MailHeader> headers = rows.stream().limit(size).map(MailDAO.Row::getHeader).toList();
            boolean hasMore = localMore || state.isHasMore();
            long nextUid = headers.isEmpty() ? state.getLower() : headers.getLast().getRemoteId().getUid();
            InboxCursor next = hasMore ? new InboxCursor(accountId, folder, state.getMailboxName(), state.getValidity(), nextUid) : null;
            boolean needsRemote = headers.size() < size && state.isHasMore();
            boolean stale = Instant.now().toEpochMilli() - state.getSyncedAt() > 60_000;
            return new InboxPage(headers, next, hasMore, stale, needsRemote);
        });
    }

    public void saveInboxPage(UUID accountId, RemoteInboxPage page) throws EvermailException {
        saveMailboxPage(accountId, page, false);
    }

    /**
     * Commits headers, recipients and inspected UID coverage together. Reinspection invalidates cached draft bodies.
     * @param accountId account that owns the IMAP session
     * @param page provider mailbox name, generation, inclusive UID bounds and messages found within them
     * @param refresh true for a latest-page fetch, whose upper bound also invalidates higher cached UIDs
     * @throws EvermailException if the page is inconsistent or persistence fails
     */
    public void saveMailboxPage(UUID accountId, RemoteInboxPage page, boolean refresh) throws EvermailException {
        MailFolder folder = page.getFolder();
        accounts.require(accountId);
        validateRemoteMetadata(page.getMessages());
        if (page.getUidValidity() < 1 || page.getLowerUid() < 1 || page.getUpperUid() < page.getLowerUid()) {
            throw new MailFetchException(ErrorCode.IMAP_FETCH_FAILED, "Invalid remote page coverage");
        }
        transactions.write(pageStorageEstimate(page.getMessages()), c -> {
            InboxStateDAO.Row old = states.find(c, accountId, folder);
            if (old != null && (old.getValidity() != page.getUidValidity() || !old.getMailboxName().equals(page.getMailboxName()))) {
                Sql.update(c, "DELETE FROM mail WHERE id_account=? AND direction=? AND remote_uid IS NOT NULL", accountId, folder);
                old = null;
            }
            Set<Long> present = new HashSet<>();
            for (RemoteMessage message : page.getMessages()) {
                RemoteMailHeader h = message.getHeader();
                long uid = h.getRemoteId().getUid();
                if (h.getRemoteId().getFolder() != folder || !h.getRemoteId().getMailboxName().equals(page.getMailboxName())
                        || h.getRemoteId().getUidValidity() != page.getUidValidity() || uid < page.getLowerUid() || uid > page.getUpperUid()) {
                    throw new MailFetchException(ErrorCode.IMAP_FETCH_FAILED, "Message lies outside inspected range");
                }
                present.add(uid);
                storeRemoteHeader(c, accountId, message);
            }
            List<Object> parameters = new ArrayList<>(List.of(accountId, folder, page.getUidValidity(), page.getLowerUid(), page.getUpperUid()));
            parameters.addAll(present);
            String keep = present.isEmpty() ? "" : " AND remote_uid NOT IN (" + String.join(",", Collections.nCopies(present.size(), "?")) + ")";
            Sql.update(c, "DELETE FROM mail WHERE id_account=? AND direction=? AND uid_validity=? AND remote_uid>=? AND remote_uid<=?" + keep, parameters.toArray());
            if (refresh) Sql.update(c, "DELETE FROM mail WHERE id_account=? AND direction=? AND remote_uid>?",
                    accountId, folder, page.getUpperUid());
            long lower = page.getLowerUid();
            long upper = page.getUpperUid();
            boolean more = page.isHasMore();
            if (old != null && lower <= old.getUpper() + 1 && upper >= old.getLower() - 1) {
                lower = Math.min(lower, old.getLower());
                upper = Math.max(upper, old.getUpper());
                more = page.getLowerUid() <= old.getLower() ? page.isHasMore() : old.isHasMore();
            }
            states.save(c, accountId, folder, new InboxStateDAO.Row(page.getUidValidity(), lower, upper, more, System.currentTimeMillis(), page.getMailboxName()));
            return null;
        });
    }

    /** Stores sparse matches so the reader can open them, without claiming coverage of the intervening messages. */
    public List<MailHeader> saveSearchMatches(UUID accountId, MailFolder folder, List<RemoteMessage> messages,
                                             Deadline deadline) throws EvermailException {
        if (messages.isEmpty()) return List.of();
        accounts.require(accountId);
        validateRemoteMetadata(messages);
        var mailbox = messages.getFirst().getHeader().getRemoteId();
        for (RemoteMessage message : messages) {
            var id = message.getHeader().getRemoteId();
            if (id.getFolder() != folder || id.getUid() < 1 || id.getUidValidity() < 1
                    || !id.getMailboxName().equals(mailbox.getMailboxName()) || id.getUidValidity() != mailbox.getUidValidity()) {
                throw new MailFetchException(ErrorCode.IMAP_FETCH_FAILED, "Search returned an inconsistent mailbox");
            }
        }
        return transactions.write(pageStorageEstimate(messages), c -> {
            List<MailHeader> stored = new ArrayList<>();
            for (RemoteMessage message : messages) {
                deadline.check();
                stored.add(storeRemoteHeader(c, accountId, message));
            }
            return List.copyOf(stored);
        });
    }

    /** Scans cached, decrypted headers in batches. Search terms and indexes are kept out of SQLite. */
    public List<MailHeader> searchCached(UUID accountId, MailFolder folder, String query, int limit,
                                        Deadline deadline) throws EvermailException {
        accounts.require(accountId);
        String term = query.toLowerCase(Locale.ROOT);
        return transactions.read(c -> {
            InboxStateDAO.Row state = states.find(c, accountId, folder);
            if (state == null) return List.of();
            List<MailHeader> matches = new ArrayList<>();
            long before = Long.MAX_VALUE;
            while (matches.size() < limit) {
                deadline.check();
                var batch = mails.page(c, accountId, folder, state.getMailboxName(), state.getValidity(), before, 1, 100);
                for (MailDAO.Row row : batch) {
                    deadline.check();
                    var header = row.getHeader();
                    if (contains(header.getSubject(), term) || contains(header.getSenderEmail(), term)
                            || contains(header.getSenderName(), term) || recipients.find(c, header.getId(), false).stream()
                            .anyMatch(recipient -> contains(recipient.getEmail(), term) || contains(recipient.getDisplayName(), term))) {
                        matches.add(header);
                        if (matches.size() == limit) return matches;
                    }
                }
                if (batch.size() < 100) break;
                before = batch.getLast().getHeader().getRemoteId().getUid();
            }
            return matches;
        });
    }

    private static boolean contains(String value, String term) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(term);
    }

    private MailHeader storeRemoteHeader(Connection c, UUID accountId, RemoteMessage message) throws SQLException {
        var header = message.getHeader();
        var remote = header.getRemoteId();
        MailDAO.Row existing = mails.findRemote(c, accountId, remote);
        MailHeader previous = existing == null ? null : existing.getHeader();
        boolean draft = remote.getFolder() == MailFolder.DRAFTS;
        UUID id = previous == null ? UUID.randomUUID() : previous.getId();
        var stored = new MailHeader(id, accountId, remote.getFolder().direction(), remote, header.getMessageId(),
                previous == null ? null : previous.getOutboundId(), header.getSenderEmail(), header.getSenderName(),
                Objects.toString(header.getSubject(), ""), header.getOccurredAt(), previous != null && previous.isRead(),
                previous != null && !draft && previous.isBodyCached());
        if (previous == null) {
            mails.insert(c, new MailDAO.Row(stored, null));
        } else {
            mails.updateRemoteSummary(c, accountId, id, header);
            if (draft) Sql.update(c, "UPDATE mail SET body_cipher=NULL,body_format=0 WHERE id_mail=?", id);
        }
        recipients.replace(c, id, message.getRecipients(), false);
        return stored;
    }

    private static void validateRemoteMetadata(List<RemoteMessage> messages) throws MailFetchException {
        if (messages.size() > 100) throw new MailFetchException(ErrorCode.IMAP_FETCH_FAILED, "Inbox page exceeds limit");
        for (RemoteMessage message : messages) {
            var h = message.getHeader();
            if (Objects.toString(h.getSubject(), "").length() > AppConstants.MAX_SUBJECT_CHARS
                    || Objects.toString(h.getSenderName(), "").length() > AppConstants.MAX_NAME_CHARS
                    || Objects.toString(h.getSenderEmail(), "").length() > 254
                    || Objects.toString(h.getMessageId(), "").length() > 1024
                    || message.getRecipients().size() > AppConstants.MAX_RECIPIENTS) {
                throw new MailFetchException(ErrorCode.IMAP_FETCH_FAILED, "Inbox metadata exceeds limit");
            }
        }
    }

    public MailHeader findHeader(UUID accountId, UUID mailId) throws EvermailException {
        accounts.require(accountId);
        MailHeader header = transactions.read(c -> mails.findHeader(c, accountId, mailId));
        if (header == null) {
            throw new MailFetchException(ErrorCode.MAIL_NOT_FOUND, "Mail is unavailable");
        }
        return header;
    }

    /** Read a small group of optional UI headers under one SQLite read transaction. */
    public List<MailHeader> findHeaders(UUID accountId, List<UUID> ids) throws EvermailException {
        accounts.require(accountId);
        return transactions.read(c -> {
            List<MailHeader> headers = new ArrayList<>(ids.size());
            for (UUID id : ids) {
                MailHeader header = mails.findHeader(c, accountId, id);
                if (header != null) headers.add(header);
            }
            return headers;
        });
    }

    private static long pageStorageEstimate(List<RemoteMessage> messages) {
        long bytes = 64 * 1024;
        for (RemoteMessage message : messages) {
            RemoteMailHeader header = message.getHeader();
            bytes += 2048L + 4L * (Objects.toString(header.getSubject(), "").length()
                    + Objects.toString(header.getSenderName(), "").length()
                    + Objects.toString(header.getSenderEmail(), "").length()
                    + Objects.toString(header.getMessageId(), "").length());
            for (Recipient recipient : message.getRecipients()) {
                bytes += 1024L + 4L * (recipient.getEmail().length()
                        + Objects.toString(recipient.getDisplayName(), "").length());
            }
        }
        return bytes;
    }

    /**
     * Decrypts the selected body using the owning account's key.
     * @return the decoded content, or null when the header exists and the body is absent
     * @throws EvermailException if the message is missing or the content cannot be read
     */
    public MailContent readContent(UUID accountId, UUID mailId) throws EvermailException {
        Account account = accounts.require(accountId);
        record BodyRow(String cipher, int format, boolean inbox) {}
        BodyRow row = transactions.read(c -> Sql.one(c, """
                SELECT body_cipher,body_format,direction FROM mail WHERE id_account=? AND id_mail=?
                """, r -> new BodyRow(r.getString(1), r.getInt(2), "INBOX".equals(r.getString(3))), accountId, mailId));
        if (row == null) throw new MailFetchException(ErrorCode.MAIL_NOT_FOUND, "Mail is unavailable");
        if (row.cipher() == null) return null;
        String decoded = security.decrypt(row.cipher(), keys.read(account.getKeyRef()),
                new CryptoContext(accountId, mailId, row.format() == 0 ? "body" : StoredBody.FIELD));
        var addresses = transactions.read(c -> recipients.find(c, mailId, false));
        try {
            return StoredBody.decode(mailId, decoded, addresses, row.format() == 0, row.inbox());
        } catch (RuntimeException error) {
            throw new com.juanpablo.evermail.exception.DatabaseException(ErrorCode.DB_QUERY_FAILED, "Cannot decode cached body", error);
        }
    }

    public void saveContent(UUID accountId, UUID mailId, RemoteMailContent content) throws EvermailException {
        try (var reservation = transactions.reserveCache(mailId, 0)) {
            saveContent(accountId, mailId, content, reservation);
        }
    }

    public TransactionManager.CacheReservation reserveDownload(UUID mailId) throws EvermailException {
        return transactions.reserveCache(mailId, DOWNLOAD_RESERVATION);
    }

    public void saveContent(UUID accountId, UUID mailId, RemoteMailContent content,
                            TransactionManager.CacheReservation reservation) throws EvermailException {
        Account account = accounts.require(accountId);
        String serialized = StoredBody.encode(content);
        String encrypted = security.encrypt(serialized, keys.read(account.getKeyRef()),
                new CryptoContext(accountId, mailId, StoredBody.FIELD));
        long recipientBytes = content.getRecipients().stream().mapToLong(recipient ->
                1024L + 4L * (recipient.getEmail().length() + Objects.toString(recipient.getDisplayName(), "").length())).sum();
        // Additional pages cover row/index overhead; the SQLite ceiling remains the final bound.
        reservation.save(encrypted.length() * 2L + recipientBytes + 64 * 1024, c -> {
            if (Sql.update(c, "UPDATE mail SET body_cipher=?,body_format=1 WHERE id_account=? AND id_mail=?", encrypted, accountId, mailId) != 1) {
                throw new MailFetchException(ErrorCode.MAIL_NOT_FOUND, "Mail disappeared during download");
            }
            recipients.replace(c, mailId, content.getRecipients(), false);
            return null;
        });
    }

    public void markRead(UUID accountId, UUID mailId) throws EvermailException {
        accounts.require(accountId);
        transactions.write(c -> {
            if (Sql.update(c, "UPDATE mail SET is_read=1 WHERE id_account=? AND id_mail=?", accountId, mailId) != 1) {
                throw new MailFetchException(ErrorCode.MAIL_NOT_FOUND, "Mail is unavailable");
            }
            return null;
        });
    }

    /** Explicitly purges regenerable Inbox, Drafts and avatar data. Retains accounts, Sent and outbox. */
    public void clearInboxCache() throws EvermailException {
        transactions.write(c -> {
            Sql.update(c, "DELETE FROM mail WHERE direction IN ('INBOX','DRAFTS')");
            Sql.update(c, "DELETE FROM inbox_state WHERE folder IN ('INBOX','DRAFTS')");
            Sql.update(c, "DELETE FROM avatar_cache");
            return null;
        });
        // auto_vacuum=FULL returns freed pages on commit without creating a temporary database copy.
    }

    public void discardBody(UUID accountId, UUID mailId) throws EvermailException {
        transactions.write(c -> {
            Sql.update(c, "UPDATE mail SET body_cipher=NULL,body_format=0 WHERE id_account=? AND id_mail=? AND remote_uid IS NOT NULL", accountId, mailId);
            return null;
        });
    }

    public void retainBody(UUID mailId) throws EvermailException {
        transactions.touchBody(mailId);
        transactions.trimInboxBodies();
    }

    public void protectBody(UUID mailId) { transactions.selectBody(mailId); }
    public void releaseBody(UUID mailId) { transactions.releaseBody(mailId); }

    public void remove(UUID accountId, UUID mailId) throws EvermailException {
        transactions.write(c -> {
            Sql.update(c, "DELETE FROM mail WHERE id_account=? AND id_mail=? AND remote_uid IS NOT NULL", accountId, mailId);
            return null;
        });
    }
}
