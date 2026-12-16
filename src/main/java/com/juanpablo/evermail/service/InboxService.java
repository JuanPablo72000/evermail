package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.*;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.repository.MailRepository;
import java.time.Duration;
import java.util.*;

/**
 * Loads headers and bodies for the selected provider mailbox, sharing account locking and encrypted storage with foreground and prefetch callers.
 * <p>To prepare a message for the reader, use the current account, selected message and deadline on the account worker.</p>
 * {@snippet :
 * MailContent body = inbox.loadContent(accountId, mailId, deadline);
 * MailPresentation view = presentations.prepareInitial(body, deadline);
 * }
 * @see #loadContent(UUID, UUID, Deadline)
 * @see MailPresentationService#prepareInitial(MailContent, Deadline)
 */
public class InboxService {
    private final MailGateway gateway;
    private final MailRepository mails;
    private final AccountCoordinator coordinator;

    public InboxService(MailGateway gateway, MailRepository mails, AccountCoordinator coordinator) {
        this.gateway = gateway;
        this.mails = mails;
        this.coordinator = coordinator;
    }

    public InboxPage readCached(UUID accountId, InboxCursor cursor) throws EvermailException {
        return mails.readInbox(accountId, cursor, AppConstants.MAX_EMAILS_DISPLAYED);
    }

    public InboxPage readCached(UUID accountId, MailFolder folder, InboxCursor cursor) throws EvermailException {
        return folder == MailFolder.INBOX ? readCached(accountId, cursor)
                : mails.readMailbox(accountId, folder, cursor, AppConstants.MAX_EMAILS_DISPLAYED);
    }

    /**
     * Searches the selected folder and preserves its pagination cursor.
     * An offline search reads cached headers. A provider connection or fetch failure can also fall back to those headers within the remaining time.
     * @param accountId owning account
     * @param folder logical mailbox selected by the reader
     * @param query nonblank search text
     * @param online whether to try the provider before searching locally
     * @param deadline shared time budget for both searches
     * @return matching headers with their source and truncation status
     * @throws EvermailException if the query is invalid or the search cannot complete
     * @see MailRepository#searchCached(UUID, MailFolder, String, int, Deadline)
     */
    public MailSearchResult search(UUID accountId, MailFolder folder, String query, boolean online,
                                   Deadline deadline) throws EvermailException {
        if (query.isBlank() || query.length() > AppConstants.MAX_SEARCH_CHARS
                || query.codePoints().anyMatch(Character::isISOControl)) {
            throw new MailFetchException(ErrorCode.IMAP_FETCH_FAILED, "Invalid search query");
        }
        int size = AppConstants.MAX_EMAILS_DISPLAYED;
        Duration remoteBudget = deadline.remaining().minusSeconds(4);
        if (online && remoteBudget.isPositive()) {
            Deadline remoteDeadline = Deadline.after(remoteBudget);
            try {
                return coordinator.exclusive(accountId, remoteDeadline, () -> {
                    try (InboxSession session = gateway.openMailbox(accountId, folder, remoteDeadline)) {
                        var matches = session.search(query, size + 1, remoteDeadline);
                        remoteDeadline.check();
                        var headers = mails.saveSearchMatches(accountId, folder,
                                matches.subList(0, Math.min(size, matches.size())), remoteDeadline);
                        return new MailSearchResult(headers, false, matches.size() > size);
                    }
                });
            } catch (EvermailException unavailable) {
                switch (unavailable.getErrorCode()) {
                    case IMAP_CONNECTION_FAILED, IMAP_FETCH_FAILED, IMAP_FOLDER_NOT_FOUND,
                            LOCAL_TIMEOUT, NETWORK_TIMEOUT, OAUTH_CONNECTION_FAILED -> deadline.check();
                    default -> throw unavailable;
                }
            }
        }
        var matches = mails.searchCached(accountId, folder, query, size + 1, deadline);
        return new MailSearchResult(matches.subList(0, Math.min(size, matches.size())), true, matches.size() > size);
    }

    public InboxPage refresh(UUID accountId, Deadline deadline) throws EvermailException {
        return refreshMailbox(accountId, MailFolder.INBOX, deadline);
    }
    public InboxPage refreshMailbox(UUID accountId, MailFolder folder, Deadline deadline) throws EvermailException {
        return coordinator.exclusive(accountId, deadline, () -> {
            try (InboxSession session = gateway.openMailbox(accountId, folder, deadline)) {
                RemoteInboxPage page = session.fetchLatest(AppConstants.MAX_EMAILS_DISPLAYED, deadline);
                deadline.check();
                requireFolder(page, folder);
                mails.saveMailboxPage(accountId, page, true);
                return readCached(accountId, folder, null);
            }
        });
    }

    public InboxPage loadMore(UUID accountId, InboxCursor cursor, Deadline deadline) throws EvermailException {
        return loadMore(accountId, MailFolder.INBOX, cursor, deadline);
    }
    public InboxPage loadMore(UUID accountId, MailFolder folder, InboxCursor cursor, Deadline deadline) throws EvermailException {
        deadline.check();
        if (cursor == null || !cursor.getAccountId().equals(accountId) || cursor.getFolder() != folder) {
            throw new MailFetchException(ErrorCode.CURSOR_INVALID, "A cursor for this account is required");
        }
        InboxPage cached = readCached(accountId, folder, cursor);
        deadline.check();
        if (!cached.isNeedsRemote()) {
            return cached;
        }
        return coordinator.exclusive(accountId, deadline, () -> {
            try (InboxSession session = gateway.openMailbox(accountId, folder, deadline)) {
                RemoteInboxPage page = session.fetchBefore(cursor, AppConstants.MAX_EMAILS_DISPLAYED, deadline);
                deadline.check();
                requireFolder(page, folder);
                mails.saveInboxPage(accountId, page);
                return readCached(accountId, folder, cursor);
            }
        });
    }

    public MailHeader openHeader(UUID accountId, UUID mailId) throws EvermailException {
        return mails.findHeader(accountId, mailId);
    }

    public Map<UUID, SenderLogo> loadBimi(UUID accountId, List<UUID> mailIds, Deadline deadline) throws EvermailException {
        if (mailIds.isEmpty() || mailIds.size() > AppConstants.BIMI_BATCH_SIZE) return Map.of();
        Map<RemoteMailId, String> senders = new LinkedHashMap<>();
        Map<UUID, RemoteMailId> remoteById = new HashMap<>();
        for (MailHeader header : mails.findHeaders(accountId, mailIds)) {
            deadline.check();
            RemoteMailId remote = header.getRemoteId();
            if (remote != null && remote.getFolder() == MailFolder.INBOX && header.getSenderEmail() != null) {
                senders.put(remote, header.getSenderEmail());
                remoteById.put(header.getId(), remote);
            }
        }
        if (senders.isEmpty()) return Map.of();
        Map<RemoteMailId, SenderLogo> results = coordinator.exclusive(accountId, deadline, () -> {
            try (InboxSession session = gateway.openInbox(accountId, deadline)) {
                return session.fetchBimi(senders, deadline);
            }
        });
        Map<UUID, SenderLogo> logos = new LinkedHashMap<>();
        for (UUID id : mailIds) {
            RemoteMailId remote = remoteById.get(id);
            SenderLogo logo = remote == null ? null : results.get(remote);
            if (logo != null) logos.put(id, logo);
        }
        return logos;
    }

    /** Metadata only: safe to release from the coordinator without doing disk I/O. */
    public void closeReader(UUID mailId) { mails.releaseBody(mailId); }
    public void selectReader(UUID mailId) { mails.protectBody(mailId); }

    /** Returns a cached body or fetches it with a disk reservation and the stored mailbox identity. Prefetch can call this without marking the message read. */
    public MailContent loadContent(UUID accountId, UUID mailId, Deadline deadline) throws EvermailException {
        return loadContent(accountId, mailId, deadline, false);
    }

    /** Explicit upgrade/retry only: ordinary opens never discard offline text. */
    public MailContent reloadContent(UUID accountId, UUID mailId, Deadline deadline) throws EvermailException {
        return loadContent(accountId, mailId, deadline, true);
    }

    private MailContent loadContent(UUID accountId, UUID mailId, Deadline deadline, boolean reload) throws EvermailException {
        deadline.check();
        MailContent cached = reload ? null : mails.readContent(accountId, mailId);
        deadline.check();
        if (cached != null) {
            if (cached.needsRefresh()) {
                long budget = Math.min(8000, deadline.remainingMillis() - 1500L);
                if (budget > 0) {
                    try {
                        return loadContent(accountId, mailId, Deadline.after(java.time.Duration.ofMillis(budget)), true);
                    } catch (EvermailException unavailable) {
                        if (unavailable.getErrorCode() == ErrorCode.MAIL_NOT_FOUND
                                || unavailable.getErrorCode() == ErrorCode.CANCELLED) throw unavailable;
                        // Keep the readable encrypted copy when offline or reauthentication is needed.
                        deadline.check();
                    }
                }
            }
            mails.retainBody(mailId);
            return cached;
        }
        return coordinator.exclusive(accountId, deadline, () -> {
            MailContent again = reload ? null : mails.readContent(accountId, mailId);
            deadline.check();
            if (again != null) {
                return again;
            }
            MailHeader header = mails.findHeader(accountId, mailId);
            if (header.getRemoteId() == null) {
                throw new MailFetchException(ErrorCode.MAIL_NOT_FOUND, "Sent content is unavailable");
            }
            try (var reservation = mails.reserveDownload(mailId);
                 InboxSession session = gateway.openMailbox(accountId, header.getRemoteId().getFolder(), deadline)) {
                RemoteMailContent content = session.fetchContent(header.getRemoteId(), deadline);
                deadline.check();
                mails.saveContent(accountId, mailId, content, reservation);
                mails.retainBody(mailId);
                deadline.check();
                return new MailContent(mailId, content.getPlainText(), content.getHtml(),
                        content.isBlockedRemoteImages(), content.getRecipients(), content.getAttachments(),
                        MailContent.Coverage.COMPLETE);
            } catch (MailFetchException e) {
                if (e.getErrorCode() == ErrorCode.MAIL_NOT_FOUND) {
                    mails.remove(accountId, mailId);
                }
                throw e;
            }
        });
    }

    /**
     * Reopens the original folder to download a single attachment by remote message identity.
     * <p>A cached body can be read offline, but downloading a file requires the original message on the server.
     * @param accountId the account that owns the message
     * @param mailId the local identifier of the selected message
     * @param file the attachment selected in the reader
     * @param deadline the time and cancellation budget for the transfer
     * @return the filename saved in Downloads
     * @throws EvermailException if the message has no remote identity or the download fails
     * @see com.juanpablo.evermail.util.AttachmentDownloads
     */
    public String download(UUID accountId, UUID mailId, MailAttachment file, Deadline deadline) throws EvermailException {
        return coordinator.exclusive(accountId, deadline, () -> {
            RemoteMailId remote = mails.findHeader(accountId, mailId).getRemoteId();
            if (remote == null) throw new MailFetchException(ErrorCode.MAIL_NOT_FOUND, "Missing remote message");
            try (InboxSession session = gateway.openMailbox(accountId, remote.getFolder(), deadline)) {
                return session.download(remote, file, deadline);
            }
        });
    }

    public void markRead(UUID accountId, UUID mailId) throws EvermailException {
        mails.markRead(accountId, mailId);
    }

    private static void requireFolder(RemoteInboxPage page, MailFolder folder) throws MailFetchException {
        if (page.getFolder() != folder) throw new MailFetchException(ErrorCode.CURSOR_INVALID, "Mailbox mismatch");
    }

}
