package com.juanpablo.evermail.repository;

import com.juanpablo.evermail.dao.*;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.service.KeyStoreService;
import com.juanpablo.evermail.util.SecurityUtil;
import java.time.Instant;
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
            long before = cursor == null ? Long.MAX_VALUE : cursor.getBeforeUid();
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
        if (page.getMessages().size() > 100)
            throw new MailFetchException(ErrorCode.IMAP_FETCH_FAILED, "Inbox page exceeds limit");
        for (RemoteMessage message : page.getMessages()) {
            var h = message.getHeader();
            if (Objects.toString(h.getSubject(), "").length() > com.juanpablo.evermail.config.AppConstants.MAX_SUBJECT_CHARS
                    || Objects.toString(h.getSenderName(), "").length() > com.juanpablo.evermail.config.AppConstants.MAX_NAME_CHARS
                    || Objects.toString(h.getSenderEmail(), "").length() > 254
                    || Objects.toString(h.getMessageId(), "").length() > 1024
                    || message.getRecipients().size() > com.juanpablo.evermail.config.AppConstants.MAX_RECIPIENTS)
                throw new MailFetchException(ErrorCode.IMAP_FETCH_FAILED, "Inbox metadata exceeds limit");
        }
        if (page.getUidValidity() < 1 || page.getLowerUid() < 1 || page.getUpperUid() < page.getLowerUid()) {
            throw new MailFetchException(ErrorCode.IMAP_FETCH_FAILED, "Invalid remote page coverage");
        }
        transactions.write(pageStorageEstimate(page), c -> {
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
                MailDAO.Row existing = mails.findRemote(c, accountId, h.getRemoteId());
                UUID id = existing == null ? UUID.randomUUID() : existing.getHeader().getId();
                if (existing == null) {
                    mails.insert(c, new MailDAO.Row(new MailHeader(id, accountId, folder.direction(),
                            h.getRemoteId(), h.getMessageId(), null, h.getSenderEmail(), h.getSenderName(),
                            h.getSubject() == null ? "" : h.getSubject(), h.getOccurredAt(), false, false), null));
                } else {
                    mails.updateRemoteSummary(c, accountId, id, h);
                    if (folder == MailFolder.DRAFTS) {
                        Sql.update(c, "UPDATE mail SET body_cipher=NULL,body_format=0 WHERE id_mail=?", id);
                    }
                }
                recipients.replace(c, id, message.getRecipients(), false);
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

    public MailHeader findHeader(UUID accountId, UUID mailId) throws EvermailException {
        accounts.require(accountId);
        MailHeader header = transactions.read(c -> mails.findHeader(c, accountId, mailId));
        if (header == null) {
            throw new MailFetchException(ErrorCode.MAIL_NOT_FOUND, "Mail is unavailable");
        }
        return header;
    }

    private static long pageStorageEstimate(RemoteInboxPage page) {
        long bytes = 64 * 1024;
        for (RemoteMessage message : page.getMessages()) {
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
        MailDAO.Row row = transactions.read(c -> mails.find(c, accountId, mailId));
        if (row == null) {
            throw new MailFetchException(ErrorCode.MAIL_NOT_FOUND, "Mail is unavailable");
        }
        if (row.getBodyCipher() == null) {
            return null;
        }
        String decoded = security.decrypt(row.getBodyCipher(), keys.read(account.getKeyRef()),
                new CryptoContext(accountId, mailId, row.getBodyFormat() == 0 ? "body" : "body:hybrid-v1"));
        var addresses = transactions.read(c -> recipients.find(c, mailId, false));
        if (row.getBodyFormat() == 0) {
            return new MailContent(mailId, decoded, null, false,
                    row.getHeader().getDirection() == MailDirection.INBOX, addresses);
        }
        try {
            StoredBody body = JSON.fromJson(decoded, StoredBody.class);
            if (body == null || body.plainText() == null) throw new IllegalArgumentException("Invalid body");
            return new MailContent(mailId, body.plainText(), body.html(), body.blockedRemoteImages(), false, addresses,
                    body.html() != null && body.imageReferencesVersion() < 2);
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
        String serialized = JSON.toJson(new StoredBody(content.getPlainText(), content.getHtml(), content.isBlockedRemoteImages(), 2));
        String encrypted = security.encrypt(serialized, keys.read(account.getKeyRef()),
                new CryptoContext(accountId, mailId, "body:hybrid-v1"));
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

    private record StoredBody(String plainText, String html, boolean blockedRemoteImages, int imageReferencesVersion) { }

    /** Session inbox/draft caches only. Accounts, credentials, sent mail and outbox are retained. */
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
