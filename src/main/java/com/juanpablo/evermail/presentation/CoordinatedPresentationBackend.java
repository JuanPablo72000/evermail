package com.juanpablo.evermail.presentation;

import com.juanpablo.evermail.application.*;
import com.juanpablo.evermail.config.AppConstants;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.service.MailPresentationService;
import com.juanpablo.evermail.service.PublishedBimiLogos;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/** Routes view requests to the current session and schedules prefetch only for the mailbox revision that produced the page. */
public final class CoordinatedPresentationBackend implements PresentationBackend {
    private final ApplicationCoordinator coordinator;
    private final MailPresentationService presentations = new MailPresentationService();
    private final PublishedBimiLogos bimiLogos = new PublishedBimiLogos();
    private final java.util.concurrent.atomic.AtomicLong mailboxRevision = new java.util.concurrent.atomic.AtomicLong();
    public CoordinatedPresentationBackend(ApplicationCoordinator coordinator) { this.coordinator = Objects.requireNonNull(coordinator); }
    public SessionSnapshot session() { return coordinator.session(); }
    public OperationHandle<StartupResult> start() { return coordinator.start(); }
    public OperationHandle<Account> login(OAuthProvider provider) { return coordinator.login(provider); }
    public OperationHandle<Void> logout() { return coordinator.logout(); }
    public OperationHandle<InboxPage> inbox(InboxAction action, InboxCursor cursor) {
        return mailbox(MailFolder.INBOX, action, cursor);
    }
    public synchronized void mailboxChanged() { mailboxRevision.incrementAndGet(); coordinator.clearPrefetch(); }
    @Override public OperationHandle<MailSearchResult> search(MailFolder folder, String query) {
        boolean online = session().phase() == SessionSnapshot.Phase.READY;
        coordinator.clearPrefetch();
        return coordinator.submit(AppConstants.INBOX_BUDGET, (b, a, d) -> b.inbox().search(a.getId(), folder, query, online, d));
    }
    /** Captures the folder revision before submitting work so a late page cannot refill a newer folder's prefetch queue. */
    public OperationHandle<InboxPage> mailbox(MailFolder folder, InboxAction action, InboxCursor cursor) {
        long version = session().version();
        long revision = mailboxRevision.get();
        return coordinator.submit(AppConstants.INBOX_BUDGET, (b, a, d) -> {
            d.check();
            InboxPage page = switch (action) {
                case CACHE -> b.inbox().readCached(a.getId(), folder, cursor);
                case REFRESH -> folder == MailFolder.INBOX ? b.inbox().refresh(a.getId(), d)
                        : b.inbox().refreshMailbox(a.getId(), folder, d);
                case MORE -> folder == MailFolder.INBOX ? b.inbox().loadMore(a.getId(), cursor, d)
                        : b.inbox().loadMore(a.getId(), folder, cursor, d);
            };
            d.check();
            synchronized (this) {
                if (action != InboxAction.CACHE && mailboxRevision.get() == revision)
                    coordinator.prefetch(version, page.getItems(), action == InboxAction.REFRESH);
            }
            return page;
        });
    }
    public OperationHandle<MailHeader> header(UUID mailId) {
        coordinator.prioritize(mailId);
        OperationHandle<MailHeader> task = coordinator.submit(AppConstants.OPEN_HEADER_BUDGET, (b, a, d) -> {
            d.check();
            MailHeader header = b.inbox().openHeader(a.getId(), mailId);
            d.check();
            return header;
        });
        task.result().thenAccept(result -> { if (!result.succeeded()) coordinator.readerReady(mailId); });
        return task;
    }
    public void readerClosed(UUID mailId) { coordinator.readerClosed(mailId); }
    public Optional<OperationHandle<AvatarPhoto>> avatar(String email) {
        return Optional.of(coordinator.avatar(email));
    }
    public Optional<OperationHandle<Map<UUID, SenderLogo>>> bimi(List<UUID> mailIds) {
        return bimi(mailIds, ignored -> {});
    }
    public Optional<OperationHandle<Map<UUID, SenderLogo>>> bimi(List<UUID> mailIds, Consumer<Map<UUID, SenderLogo>> progress) {
        SessionSnapshot snapshot = session();
        if (snapshot.phase() != SessionSnapshot.Phase.READY || snapshot.account().getProvider() != OAuthProvider.GOOGLE)
            return Optional.empty();
        return Optional.of(coordinator.logos(java.time.Duration.ofSeconds(22), deadline -> {
            deadline.check();
            if (session().version() != snapshot.version()) return Map.of();
            OperationHandle<Map<UUID, SenderLogo>> headers = coordinator.submit(java.time.Duration.ofSeconds(3), (b, a, d) ->
                    a.getId().equals(snapshot.account().getId()) ? b.inbox().loadBimi(a.getId(), mailIds, d) : Map.of());
            try {
                var verified = headers.result().toCompletableFuture()
                        .get(Math.min(9000, deadline.remainingMillis()), java.util.concurrent.TimeUnit.MILLISECONDS);
                deadline.check();
                if (!verified.succeeded()) throw new com.juanpablo.evermail.exception.SessionException(
                        verified.error().code(), "Could not check sender authentication");
                if (session().version() != snapshot.version()) return Map.of();
                return bimiLogos.resolve(verified.value(), deadline, progress,
                        () -> coordinator.imageProxy(snapshot, deadline));
            } finally {
                headers.cancel();
            }
        }));
    }
    public OperationHandle<String> download(UUID mailId, MailAttachment file) {
        return coordinator.submit(java.time.Duration.ofSeconds(90),
                (b, a, d) -> b.inbox().download(a.getId(), mailId, file, d));
    }

    @Override
    public OperationHandle<MailPresentation> content(UUID mailId) {
        OperationHandle<MailPresentation> task = coordinator.submit(AppConstants.CONTENT_BUDGET, (b, a, d) -> {
            MailContent content = b.inbox().loadContent(a.getId(), mailId, d);
            MailPresentation presentation = presentations.prepareInitial(content, d);
            b.inbox().markRead(a.getId(), mailId);
            d.check();
            return presentation;
        });
        task.result().whenComplete((result, failure) -> coordinator.readerReady(mailId));
        return task;
    }
    public Optional<OperationHandle<MailPresentation>> images(MailContent content) {
        return images(content, ignored -> {});
    }
    public Optional<OperationHandle<MailPresentation>> images(MailContent content,
            java.util.function.Consumer<MailPresentation> progress) {
        if (content.getHtml() == null) return Optional.empty();
        var snapshot = session();
        return Optional.of(coordinator.present(AppConstants.CONTENT_BUDGET,
                d -> presentations.prepare(content, d, progress, coordinator.imageProxy(snapshot, d))));
    }
    public OperationHandle<SendResult> send(UUID submissionId, ComposeDraft draft) {
        return coordinator.submit(AppConstants.SEND_BUDGET,
                (b, a, d) -> b.sender().send(draft.request(a.getId(), submissionId), d));
    }
    public CompletionStage<OperationResult<Void>> closeAsync() {
        return coordinator.closeAsync().whenComplete((result, failure) -> presentations.close());
    }
}
