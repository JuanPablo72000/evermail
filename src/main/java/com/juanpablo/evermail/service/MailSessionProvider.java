package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.repository.AccountRepository;
import com.juanpablo.evermail.util.MimeUtil;
import com.juanpablo.evermail.util.HybridMime;
import jakarta.mail.*;
import jakarta.mail.internet.*;
import jakarta.mail.search.*;
import org.eclipse.angus.mail.imap.IMAPFolder;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Owns the reusable, exclusively leased IMAP connection and opens SMTP sessions for outgoing submissions. */
public class MailSessionProvider implements MailGateway, AutoCloseable {
    private final AuthService auth;
    private final AccountRepository accounts;
    private ImapInbox reusable;
    private UUID reusableAccount;
    private String reusableToken;
    private MailFolder reusableFolder;
    private static final ScheduledThreadPoolExecutor CLOSER = createCloser();

    private static ScheduledThreadPoolExecutor createCloser() {
        var executor = new ScheduledThreadPoolExecutor(2, Thread.ofPlatform().daemon().name("evermail-deadline-", 0).factory());
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    public MailSessionProvider(AuthService auth, AccountRepository accounts) {
        this.auth = auth;
        this.accounts = accounts;
    }

    public static Properties imapProperties(int timeoutMillis) {
        Properties properties = new Properties();
        properties.setProperty("mail.imaps.auth.mechanisms", "XOAUTH2");
        properties.setProperty("mail.imaps.ssl.enable", "true");
        properties.setProperty("mail.imaps.ssl.checkserveridentity", "true");
        properties.put("mail.imaps.ssl.socketFactory", new BoundedImapSocketFactory());
        properties.setProperty("mail.imaps.socketFactory.fallback", "false");
        properties.setProperty("mail.imaps.peek", "true");
        // Fewer round trips for HTML bodies; keep bounded partial reads and skip attachments.
        properties.setProperty("mail.imaps.partialfetch", "true");
        properties.setProperty("mail.imaps.fetchsize", "131072");
        timeouts(properties, "imaps", timeoutMillis);
        return properties;
    }

    public static Properties smtpProperties(int timeoutMillis) {
        Properties properties = new Properties();
        properties.setProperty("mail.smtp.auth.mechanisms", "XOAUTH2");
        properties.setProperty("mail.smtp.auth", "true");
        properties.setProperty("mail.smtp.starttls.enable", "true");
        properties.setProperty("mail.smtp.starttls.required", "true");
        properties.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        properties.setProperty("mail.smtp.sendpartial", "false");
        properties.setProperty("mail.smtp.quitwait", "false");
        timeouts(properties, "smtp", timeoutMillis);
        return properties;
    }

    private static void timeouts(Properties properties, String protocol, int timeoutMillis) {
        properties.setProperty("mail.debug", "false");
        properties.setProperty("mail.debug.auth", "false");
        properties.setProperty("mail." + protocol + ".auth.login.disable", "true");
        properties.setProperty("mail." + protocol + ".auth.plain.disable", "true");
        for (String option : List.of("connectiontimeout", "timeout", "writetimeout")) {
            properties.setProperty("mail." + protocol + "." + option, String.valueOf(Math.max(1, timeoutMillis)));
        }
    }

    @Override
    public synchronized InboxSession openInbox(UUID accountId, Deadline deadline) throws EvermailException {
        return openMailbox(accountId, MailFolder.INBOX, deadline);
    }

    @Override
    public synchronized InboxSession openMailbox(UUID accountId, MailFolder role, Deadline deadline) throws EvermailException {
        OAuthCredentials credentials = auth.ensureCredentials(accountId, deadline);
        Account account = accounts.require(accountId);
        if (reusable != null && reusable.isLeased())
            throw new SessionException(ErrorCode.LOCAL_TIMEOUT, "Inbox connection is already in use");
        if (reusable != null && role == reusableFolder && accountId.equals(reusableAccount)
                && credentials.getAccessToken().equals(reusableToken) && reusable.borrow(deadline)) return reusable;
        close();
        Store store = null;
        ScheduledFuture<?> closer = null;
        java.util.concurrent.atomic.AtomicBoolean connecting = new java.util.concurrent.atomic.AtomicBoolean(true);
        try {
            store = Session.getInstance(imapProperties(deadline.remainingMillis())).getStore("imaps");
            Store toClose = store;
            closer = CLOSER.schedule(() -> {
                if (connecting.compareAndSet(true, false)) closeStore(toClose);
            }, deadline.remainingMillis(), TimeUnit.MILLISECONDS);
            store.connect(account.getProvider().getImapHost(), account.getProvider().getImapPort(),
                    account.getEmail(), credentials.getAccessToken());
            Folder folder = ImapFolders.resolve(store, role, account.getProvider(), deadline);
            folder.open(Folder.READ_ONLY);
            if (!(folder instanceof UIDFolder uidFolder)) {
                throw new MessagingException("Server has no UID support");
            }
            deadline.check();
            if (!connecting.compareAndSet(true, false)) throw new MessagingException("Connection deadline elapsed");
            closer.cancel(false);
            // A connect timeout may already be running: never reuse a store it could still close.
            deadline.check();
            String bimiAccount = role == MailFolder.INBOX && account.getProvider() == OAuthProvider.GOOGLE
                    ? account.getEmail() : null;
            ImapInbox opened = new ImapInbox(store, folder, uidFolder, CLOSER, role, this::forget, bimiAccount);
            if (!opened.borrow(deadline)) throw new MessagingException("Inbox connection unavailable");
            reusable = opened;
            reusableAccount = accountId;
            reusableFolder = role;
            reusableToken = credentials.getAccessToken();
            return opened;
        } catch (Exception e) {
            if (closer != null) {
                closer.cancel(false);
            }
            closeStore(store);
            if (e instanceof EvermailException domain) {
                throw domain;
            }
            throw new MailFetchException(ErrorCode.IMAP_CONNECTION_FAILED, "Unable to connect to inbox", e);
        }
    }

    @Override public synchronized void close() {
        if (reusable != null) reusable.dispose();
    }

    private synchronized void forget(ImapInbox closed) {
        if (reusable != closed) return;
        reusable = null;
        reusableAccount = null;
        reusableToken = null;
        reusableFolder = null;
    }

    @Override
    public SmtpSession openSmtp(UUID accountId, Deadline deadline) throws EvermailException {
        OAuthCredentials credentials = auth.ensureCredentials(accountId, deadline);
        Account account = accounts.require(accountId);
        Transport transport = null;
        ScheduledFuture<?> closer = null;
        try {
            Session session = Session.getInstance(smtpProperties(deadline.remainingMillis()));
            transport = session.getTransport("smtp");
            Transport toClose = transport;
            closer = CLOSER.schedule(() -> closeTransport(toClose), deadline.remainingMillis(), TimeUnit.MILLISECONDS);
            transport.connect(account.getProvider().getSmtpHost(account.getProviderSubject()), account.getProvider().getSmtpPort(),
                    account.getEmail(), credentials.getAccessToken());
            deadline.check();
            return new SmtpTransport(session, transport, account.getEmail(), closer);
        } catch (Exception e) {
            if (closer != null) {
                closer.cancel(false);
            }
            closeTransport(transport);
            if (e instanceof EvermailException domain) {
                throw domain;
            }
            throw new MailSendException(ErrorCode.SMTP_CONNECTION_FAILED, "Unable to connect to outgoing mail", e);
        }
    }

    private static void closeStore(Store store) {
        try {
            if (store != null) {
                store.close();
            }
        } catch (Exception ignored) {
            // Socket timeout remains the final bound if a close races with I/O.
        }
    }

    private static void closeTransport(Transport transport) {
        try {
            if (transport != null) {
                transport.close();
            }
        } catch (Exception ignored) {
        }
    }

    static final class ImapInbox implements InboxSession {
        private static final int SEARCH_BATCH = 500;
        private final Store store;
        private final Folder folder;
        private final UIDFolder uids;
        private final MailFolder role;
        private ScheduledFuture<?> closer;
        private long generation;
        private boolean leased;
        private boolean broken;
        private final ScheduledExecutorService scheduler;
        private final Consumer<ImapInbox> onClosed;
        private final String bimiAccount;
        ImapInbox(Store store, Folder folder, UIDFolder uids, ScheduledExecutorService scheduler) {
            this(store, folder, uids, scheduler, MailFolder.INBOX, inbox -> {}, null);
        }
        ImapInbox(Store store, Folder folder, UIDFolder uids, ScheduledExecutorService scheduler, MailFolder role,
                  Consumer<ImapInbox> onClosed, String bimiAccount) {
            this.store = store;
            this.folder = folder;
            this.uids = uids;
            this.scheduler = scheduler;
            this.role = role;
            this.onClosed = onClosed;
            this.bimiAccount = bimiAccount;
        }
        synchronized boolean isLeased() { return leased; }

        synchronized boolean borrow(Deadline deadline) throws EvermailException {
            deadline.check();
            // Do not perform a NOOP/health check while holding the timer monitor.
            // A disconnected transport is invalidated by the next bounded fetch.
            if (broken || leased) return false;
            leased = true;
            arm(deadline.remainingMillis());
            return true;
        }

        /** Ties this timeout to the current lease or idle period so a stale timer cannot close a later borrower's connection. */
        private synchronized void arm(long millis) {
            if (closer != null) closer.cancel(false);
            long ticket = ++generation;
            closer = scheduler.schedule(() -> {
                synchronized (ImapInbox.this) {
                    if (ticket != generation || broken) return;
                    broken = true; // Mark unavailable before releasing the monitor and closing I/O.
                }
                closeConnection();
            }, millis, TimeUnit.MILLISECONDS);
        }

        void dispose() {
            synchronized (this) {
                broken = true;
                ++generation;
                if (closer != null) closer.cancel(false);
            }
            closeConnection();
        }

        private void closeConnection() {
            // Drop the cached folder and credential after the socket closes. Never enter the
            // provider's monitor while holding this lease's monitor.
            closeStore(store);
            onClosed.accept(this);
        }

        @Override
        public RemoteInboxPage fetchLatest(int size, Deadline deadline) throws EvermailException {
            try {
                return page(folder.getMessageCount(), Long.MAX_VALUE, size, deadline);
            } catch (StackOverflowError malformed) {
                throw fetchError(new java.io.IOException("IMAP structure exceeds limit"));
            } catch (Exception e) {
                throw fetchError(e);
            }
        }

        @Override
        public List<RemoteMessage> search(String query, int limit, Deadline deadline) throws EvermailException {
            try {
                deadline.check();
                long validity = uids.getUIDValidity();
                var criteria = new OrTerm(new SearchTerm[]{new SubjectTerm(query), new FromStringTerm(query),
                        new RecipientStringTerm(Message.RecipientType.TO, query),
                        new RecipientStringTerm(Message.RecipientType.CC, query),
                        new RecipientStringTerm(Message.RecipientType.BCC, query)});
                List<RemoteMessage> result = new ArrayList<>();
                for (int end = folder.getMessageCount(); end > 0 && result.size() < limit; end -= SEARCH_BATCH) {
                    deadline.check();
                    int first = Math.max(1, end - SEARCH_BATCH + 1);
                    // Keep both the IMAP response and Angus's header-only fallback bounded.
                    Message[] matches = folder.search(criteria, folder.getMessages(first, end));
                    Arrays.sort(matches, Comparator.comparingInt(Message::getMessageNumber));
                    int offset = Math.max(0, matches.length - (limit - result.size()));
                    result.addAll(headers(Arrays.copyOfRange(matches, offset, matches.length), validity, deadline));
                }
                deadline.check();
                return List.copyOf(result);
            } catch (StackOverflowError malformed) {
                throw fetchError(new java.io.IOException("IMAP structure exceeds limit"));
            } catch (Exception e) {
                throw fetchError(e);
            }
        }

        @Override
        public RemoteInboxPage fetchBefore(InboxCursor cursor, int size, Deadline deadline) throws EvermailException {
            try {
                if (cursor.getFolder() != role || !cursor.getMailboxName().equals(folder.getFullName())
                        || cursor.getUidValidity() != uids.getUIDValidity()) {
                    throw new MailFetchException(ErrorCode.CURSOR_INVALID, "Mailbox generation changed");
                }
                Message anchor = uids.getMessageByUID(cursor.getBeforeUid());
                if (anchor != null && !anchor.isExpunged()) {
                    return page(anchor.getMessageNumber() - 1, cursor.getBeforeUid(), size, deadline);
                }
                // Deleted anchor: binary search sequence numbers without materializing the mailbox.
                int low = 1;
                int high = folder.getMessageCount();
                int end = 0;
                while (low <= high) {
                    deadline.check();
                    int middle = low + (high - low) / 2;
                    long uid = uids.getUID(folder.getMessage(middle));
                    if (uid < cursor.getBeforeUid()) {
                        end = middle;
                        low = middle + 1;
                    } else {
                        high = middle - 1;
                    }
                }
                return page(end, cursor.getBeforeUid(), size, deadline);
            } catch (StackOverflowError malformed) {
                throw fetchError(new java.io.IOException("IMAP structure exceeds limit"));
            } catch (Exception e) {
                throw fetchError(e);
            }
        }

        private RemoteInboxPage page(int end, long before, int size, Deadline deadline) throws Exception {
            deadline.check();
            long validity = uids.getUIDValidity();
            long upper = before == Long.MAX_VALUE
                    ? (end == 0 ? Math.max(1, uids.getUIDNext() - 1) : uids.getUID(folder.getMessage(end)))
                    : Math.max(1, before - 1);
            if (end == 0) {
                return new RemoteInboxPage(role, folder.getFullName(), validity, 1, upper, List.of(), false);
            }
            int start = Math.max(1, end - size + 1);
            List<RemoteMessage> result = headers(folder.getMessages(start, end), validity, deadline);
            long lower = result.isEmpty() ? upper : Math.min(upper, result.getLast().getHeader().getRemoteId().getUid());
            return new RemoteInboxPage(role, folder.getFullName(), validity, start == 1 ? 1 : lower, upper, result, start > 1);
        }

        private List<RemoteMessage> headers(Message[] messages, long validity, Deadline deadline) throws Exception {
            if (messages.length == 0) return List.of();
            FetchProfile profile = new FetchProfile();
            profile.add(FetchProfile.Item.ENVELOPE);
            profile.add(UIDFolder.FetchProfileItem.UID);
            profile.add("Message-ID");
            folder.fetch(messages, profile);
            List<RemoteMessage> result = new ArrayList<>();
            for (int i = messages.length - 1; i >= 0; i--) {
                deadline.check();
                Message message = messages[i];
                if (message.isExpunged()) {
                    throw new MailFetchException(ErrorCode.IMAP_FETCH_FAILED, "Inbox changed while loading; refresh again");
                }
                long uid = uids.getUID(message);
                Address[] from = message.getFrom();
                InternetAddress sender = from != null && from.length > 0 && from[0] instanceof InternetAddress a ? a : null;
                Date date = role == MailFolder.INBOX ? message.getReceivedDate() : message.getSentDate();
                if (date == null) date = message.getReceivedDate();
                String[] ids = message.getHeader("Message-ID");
                result.add(new RemoteMessage(new RemoteMailHeader(new RemoteMailId(role, folder.getFullName(), validity, uid),
                        ids == null || ids.length == 0 ? null : MimeUtil.boundedHeader(ids[0], 1024),
                        sender == null ? null : MimeUtil.boundedHeader(sender.getAddress(), 254),
                        sender == null ? null : MimeUtil.boundedHeader(sender.getPersonal(), com.juanpablo.evermail.config.AppConstants.MAX_NAME_CHARS),
                        MimeUtil.boundedHeader(Objects.toString(message.getSubject(), ""), com.juanpablo.evermail.config.AppConstants.MAX_SUBJECT_CHARS),
                        date == null ? Instant.now() : date.toInstant()), MimeUtil.extractRecipients(message)));
            }
            return result;
        }

        @Override
        public Map<RemoteMailId, SenderLogo> fetchBimi(Map<RemoteMailId, String> senders, Deadline deadline) throws EvermailException {
            if (bimiAccount == null || !(folder instanceof IMAPFolder imap)
                    || senders.isEmpty() || senders.size() > com.juanpablo.evermail.config.AppConstants.BIMI_BATCH_SIZE) return Map.of();
            try {
                deadline.check();
                long validity = uids.getUIDValidity();
                String mailbox = folder.getFullName();
                Map<Long, String> byUid = new LinkedHashMap<>();
                senders.forEach((id, sender) -> {
                    if (id.getFolder() == MailFolder.INBOX && id.getUidValidity() == validity && id.getMailboxName().equals(mailbox))
                        byUid.put(id.getUid(), sender);
                });
                Map<Long, SenderLogo> results = BimiIndicator.readGmail(imap, byUid, bimiAccount, deadline);
                Map<RemoteMailId, SenderLogo> logos = new HashMap<>();
                results.forEach((uid, logo) -> logos.put(new RemoteMailId(MailFolder.INBOX, mailbox, validity, uid), logo));
                return logos;
            } catch (StackOverflowError malformed) {
                throw fetchError(new java.io.IOException("IMAP header structure exceeds limit"));
            } catch (Exception e) {
                throw fetchError(e);
            }
        }

        @Override
        public RemoteMailContent fetchContent(RemoteMailId id, Deadline deadline) throws EvermailException {
            try {
                deadline.check();
                if (id.getFolder() != role || !id.getMailboxName().equals(folder.getFullName())
                        || id.getUidValidity() != uids.getUIDValidity()) {
                    throw new MailFetchException(ErrorCode.CURSOR_INVALID, "Mailbox generation changed");
                }
                Message message = uids.getMessageByUID(id.getUid());
                if (message == null || message.isExpunged()) {
                    throw new MailFetchException(ErrorCode.MAIL_NOT_FOUND, "Message no longer exists in inbox");
                }
                FetchProfile profile = new FetchProfile();
                profile.add(FetchProfile.Item.CONTENT_INFO);
                profile.add(FetchProfile.Item.ENVELOPE);
                folder.fetch(new Message[]{message}, profile);
                RemoteMailContent content = HybridMime.extract(message, deadline);
                deadline.check();
                return content;
            } catch (StackOverflowError malformed) {
                throw fetchError(new java.io.IOException("IMAP structure exceeds limit"));
            } catch (Exception e) {
                throw fetchError(e);
            }
        }

        private EvermailException fetchError(Exception e) {
            synchronized (this) { broken = true; }
            return e instanceof EvermailException domain ? domain
                    : new MailFetchException(ErrorCode.IMAP_FETCH_FAILED, "Inbox operation failed", e);
        }

        @Override
        public void close() {
            synchronized (this) {
                leased = false;
                if (!broken && !Thread.currentThread().isInterrupted()) {
                    arm(30_000); // Idle connection expires without polling.
                    return;
                }
            }
            dispose();
        }
    }

    private static final class SmtpTransport implements SmtpSession {
        private final Session session;
        private final Transport transport;
        private final String sender;
        private final ScheduledFuture<?> closer;

        private SmtpTransport(Session session, Transport transport, String sender, ScheduledFuture<?> closer) {
            this.session = session;
            this.transport = transport;
            this.sender = sender;
            this.closer = closer;
        }

        @Override
        public Outcome submit(OutboxMessage outgoing, Deadline deadline) throws EvermailException {
            try {
                deadline.check();
                MimeMessage message = new MimeMessage(session);
                message.setFrom(new InternetAddress(sender));
                List<Address> envelope = new ArrayList<>();
                for (Recipient recipient : outgoing.getRecipients()) {
                    InternetAddress address = new InternetAddress(recipient.getEmail());
                    envelope.add(address);
                    if (recipient.getType() != RecipientType.BCC) {
                        message.addRecipient(recipient.getType() == RecipientType.TO ? Message.RecipientType.TO : Message.RecipientType.CC, address);
                    }
                }
                message.setSubject(outgoing.getSubject(), "UTF-8");
                message.setText(outgoing.getPlainText(), "UTF-8");
                message.setSentDate(new Date());
                message.saveChanges();
                message.setHeader("Message-ID", outgoing.getMessageId());
                deadline.check();
                transport.sendMessage(message, envelope.toArray(Address[]::new));
                return Outcome.ACCEPTED;
            } catch (SendFailedException e) {
                if (e.getValidSentAddresses() != null && e.getValidSentAddresses().length > 0) {
                    return Outcome.UNKNOWN;
                }
                // Only explicit recipient rejection is certain. DATA/transport errors remain uncertain.
                if (e.getInvalidAddresses() != null && e.getInvalidAddresses().length > 0) {
                    return Outcome.REJECTED;
                }
                return Outcome.UNKNOWN;
            } catch (Exception e) {
                return Outcome.UNKNOWN;
            }
        }

        @Override
        public void close() {
            closer.cancel(false);
            closeTransport(transport);
        }
    }
}
