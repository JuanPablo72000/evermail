package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.*;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.repository.MailRepository;
import java.util.UUID;

/** Loads headers and bodies for the selected provider mailbox, sharing account locking and encrypted storage with foreground and prefetch callers. */
public class InboxService {
    private final MailGateway gateway;
    private final MailRepository mails;
    private final AccountCoordinator coordinator;
    private final java.util.function.BooleanSupplier imageProxyConfigured;

    public InboxService(MailGateway gateway, MailRepository mails, AccountCoordinator coordinator) {
        this(gateway, mails, coordinator, () -> new ImageProxyClient(new EnvConfig()).configured());
    }

    InboxService(MailGateway gateway, MailRepository mails, AccountCoordinator coordinator,
                 java.util.function.BooleanSupplier imageProxyConfigured) {
        this.gateway = gateway;
        this.mails = mails;
        this.coordinator = coordinator;
        this.imageProxyConfigured = imageProxyConfigured;
    }

    public InboxPage readCached(UUID accountId, InboxCursor cursor) throws EvermailException {
        return mails.readInbox(accountId, cursor, AppConstants.MAX_EMAILS_DISPLAYED);
    }

    public InboxPage readCached(UUID accountId, MailFolder folder, InboxCursor cursor) throws EvermailException {
        return folder == MailFolder.INBOX ? readCached(accountId, cursor)
                : mails.readMailbox(accountId, folder, cursor, AppConstants.MAX_EMAILS_DISPLAYED);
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

    /** Metadata only: safe to release from the coordinator without doing disk I/O. */
    public void closeReader(UUID mailId) { mails.releaseBody(mailId); }
    public void selectReader(UUID mailId) { mails.protectBody(mailId); }

    /** Returns a cached body or fetches it with a disk reservation and the stored mailbox identity. Prefetch can call this without marking the message read. */
    public MailContent loadContent(UUID accountId, UUID mailId, Deadline deadline) throws EvermailException {
        return loadContent(accountId, mailId, deadline, false);
    }

    /** Explicit upgrade/retry only: ordinary opens never discard offline legacy text. */
    public MailContent reloadContent(UUID accountId, UUID mailId, Deadline deadline) throws EvermailException {
        return loadContent(accountId, mailId, deadline, true);
    }

    private MailContent loadContent(UUID accountId, UUID mailId, Deadline deadline, boolean reload) throws EvermailException {
        deadline.check();
        MailContent cached = mails.readContent(accountId, mailId);
        deadline.check();
        if (cached != null && !reload) {
            if (cached.isLegacyImageReferences() && imageProxyConfigured.getAsBoolean()) {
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
            MailContent again = mails.readContent(accountId, mailId);
            deadline.check();
            if (again != null && !reload) {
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
                MailContent result = mails.readContent(accountId, mailId);
                deadline.check();
                return result;
            } catch (MailFetchException e) {
                if (e.getErrorCode() == ErrorCode.MAIL_NOT_FOUND) {
                    mails.remove(accountId, mailId);
                }
                throw e;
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
