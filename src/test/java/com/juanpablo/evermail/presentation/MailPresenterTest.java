package com.juanpablo.evermail.presentation;

import com.juanpablo.evermail.application.*;
import com.juanpablo.evermail.exception.ErrorCode;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.navigation.NavigationRules.Route;
import org.junit.jupiter.api.Test;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static com.juanpablo.evermail.presentation.MailViewState.*;
import static org.junit.jupiter.api.Assertions.*;

/** Explicit event queue exercises late callbacks without threads, network or JavaFX. */
class MailPresenterTest {
    private final Account account = new Account(UUID.randomUUID(), OAuthProvider.GOOGLE, "subject",
            "user@example.com", "User", "key", AccountStatus.ACTIVE);
    private final FakeBackend backend = new FakeBackend();
    private final Queue<Runnable> events = new ArrayDeque<>();
    private final List<MailViewState> notifications = new ArrayList<>();
    private final MailPresenter presenter = new MailPresenter(backend, events::add, notifications::add);
    private final ComposeDraft draft = new ComposeDraft("to@example.com", "cc@example.com", "bcc@example.com", "Subject", "Private body");

    private void flush() { while (!events.isEmpty()) events.remove().run(); }
    private void ready(SessionSnapshot.Phase phase) {
        backend.session = new SessionSnapshot(phase, account, 1);
        presenter.state();
    }
    private MailHeader mail(long uid) {
        return new MailHeader(new UUID(0, uid), account.getId(), MailDirection.INBOX, new RemoteMailId(1, uid),
                "id", null, "sender@example.com", "Sender", "Subject", Instant.EPOCH, false, true);
    }
    private InboxPage page(boolean more, MailHeader... mails) {
        return new InboxPage(List.of(mails), more ? new InboxCursor(account.getId(), 1, 50) : null, more, false, false);
    }
    private void inbox(MailHeader... mails) {
        ready(SessionSnapshot.Phase.OFFLINE);
        presenter.loadInbox(); backend.inboxes.getLast().complete(page(false, mails)); flush();
    }
    private void body(UUID id, boolean html) {
        MailContent content = new MailContent(id, "Private body", html ? "<p>Body</p>" : null,
                html && backend.enhanceImages, List.of());
        backend.contents.getLast().complete(new MailPresentation(content, html ? "<html>Body</html>" : null)); flush();
    }

    @Test void startupRoutesToLoginOnlyAfterDispatchedCompletion() {
        presenter.start();
        assertEquals(Route.LOADING, presenter.state().route());
        backend.session = new SessionSnapshot(SessionSnapshot.Phase.LOGIN_REQUIRED, null, backend.session.version());
        backend.startup.complete(new StartupResult(null, StartupStatus.LOGIN_REQUIRED));
        assertTrue(presenter.state().sessionBusy());
        flush();
        assertEquals(Route.LOGIN, presenter.state().route());
        assertFalse(presenter.state().sessionBusy());
    }

    @Test void onlineStartupDisplaysCacheBeforeRefreshAndKeepsCacheWhenNetworkFails() {
        presenter.start();
        backend.session = new SessionSnapshot(SessionSnapshot.Phase.READY, account, backend.session.version());
        backend.startup.complete(new StartupResult(account, StartupStatus.READY)); flush();
        assertEquals(List.of(PresentationBackend.InboxAction.CACHE), backend.actions);
        backend.inboxes.getLast().complete(page(false, mail(1))); flush();
        assertEquals(1, presenter.state().inbox().items().size());
        assertEquals(PresentationBackend.InboxAction.REFRESH, backend.actions.getLast());
        backend.inboxes.getLast().fail(ErrorCode.IMAP_CONNECTION_FAILED); flush();
        backend.inboxes.getLast().fail(ErrorCode.IMAP_CONNECTION_FAILED); flush();
        assertEquals(1, presenter.state().inbox().items().size());
        assertTrue(presenter.state().inbox().stale());
        assertNotNull(presenter.state().inbox().error());
        assertFalse(presenter.state().inbox().empty());
    }

    @Test void startupWithEmptyCacheLoadsMailWithoutManualRefresh() {
        presenter.start();
        backend.session = new SessionSnapshot(SessionSnapshot.Phase.READY, account, backend.session.version());
        backend.startup.complete(new StartupResult(account, StartupStatus.READY)); flush();
        backend.inboxes.getLast().complete(page(false)); flush();
        assertEquals(List.of(PresentationBackend.InboxAction.CACHE, PresentationBackend.InboxAction.REFRESH), backend.actions);
        assertTrue(presenter.state().inbox().loading());
        backend.inboxes.getLast().complete(page(false, mail(1))); flush();
        assertEquals(List.of(mail(1).getId()), presenter.state().inbox().items().stream().map(MailHeader::getId).toList());
        assertFalse(presenter.state().inbox().loading());
    }

    @Test void offlineCacheDoesNotAutomaticallyContactProvider() {
        inbox();
        assertEquals(List.of(PresentationBackend.InboxAction.CACHE), backend.actions);
        assertTrue(presenter.state().inbox().empty());
        assertFalse(presenter.state().inbox().canLoadMore());
    }

    @Test void paginationAppendsWithoutDuplicatesAndPreventsDoubleClicks() {
        ready(SessionSnapshot.Phase.OFFLINE);
        presenter.loadInbox(); backend.inboxes.getLast().complete(page(true, mail(2), mail(1))); flush();
        presenter.loadMore(); presenter.loadMore();
        assertEquals(2, backend.inboxes.size());
        assertNotNull(backend.lastCursor);
        backend.inboxes.getLast().complete(page(false, mail(1), mail(0))); flush();
        assertEquals(List.of(mail(2).getId(), mail(1).getId(), mail(0).getId()),
                presenter.state().inbox().items().stream().map(MailHeader::getId).toList());
        presenter.loadMore();
        assertEquals(2, backend.inboxes.size());
    }

    @Test void failedPaginationPreservesCursorAndExistingItemsForRetry() {
        ready(SessionSnapshot.Phase.OFFLINE);
        presenter.loadInbox(); backend.inboxes.getLast().complete(page(true, mail(1))); flush();
        presenter.loadMore(); InboxCursor previous = backend.lastCursor;
        backend.inboxes.getLast().fail(ErrorCode.NETWORK_TIMEOUT); flush();
        assertEquals(1, presenter.state().inbox().items().size());
        presenter.loadMore();
        assertEquals(previous, backend.lastCursor);
    }

    @Test void adjacentNavigationFollowsLoadedPagesAndStopsAtBothEnds() {
        inbox(mail(3), mail(2));
        presenter.openMail(mail(3).getId());
        assertFalse(presenter.state().canReadPrevious());
        assertTrue(presenter.state().canReadNext());
        presenter.previousMail();
        assertEquals(1, backend.headers.size());
        presenter.nextMail();
        assertEquals(mail(2).getId(), presenter.state().reader().mailId());
        assertFalse(presenter.state().canReadNext());
        assertTrue(presenter.state().canReadPrevious());
        presenter.nextMail();
        assertEquals(2, backend.headers.size());
        presenter.previousMail();
        assertEquals(mail(3).getId(), presenter.state().reader().mailId());
        assertEquals(Route.READER, presenter.state().route());
        presenter.backToInbox();
        presenter.nextMail();
        assertFalse(presenter.state().canReadNext());
        assertEquals(3, backend.headers.size());
    }

    @Test void rapidNavigationCancelsOldContentAndImagesAndPreservesDraft() {
        backend.enhanceImages = true;
        inbox(mail(3), mail(2), mail(1));
        presenter.editDraft(draft);
        presenter.openMail(mail(3).getId());
        backend.headers.getLast().complete(mail(3)); flush();
        body(mail(3).getId(), true);
        assertEquals(1, backend.images.size());
        var oldImages = backend.images.getLast();
        var oldPresentation = presenter.state().reader().content();
        presenter.nextMail();
        assertTrue(oldImages.cancelled);
        backend.headers.getLast().complete(mail(2)); flush();
        var oldBody = backend.contents.getLast();
        presenter.nextMail();
        assertTrue(oldBody.cancelled);
        oldImages.complete(oldPresentation);
        oldBody.complete(oldPresentation);
        flush();
        assertEquals(mail(1).getId(), presenter.state().reader().mailId());
        assertNull(presenter.state().reader().content());
        backend.headers.getLast().fail(ErrorCode.MAIL_NOT_FOUND); flush();
        assertTrue(presenter.state().canReadPrevious());
        presenter.previousMail();
        assertEquals(mail(2).getId(), presenter.state().reader().mailId());
        assertEquals(draft, presenter.state().compose().draft());
        assertFalse(presenter.state().inbox().items().get(1).isRead());
    }

    @Test void navigationCrossesExplicitlyLoadedPageBoundaryAndInvalidatesOnSessionChange() {
        ready(SessionSnapshot.Phase.OFFLINE);
        presenter.loadInbox(); backend.inboxes.getLast().complete(page(true, mail(3), mail(2))); flush();
        presenter.loadMore(); backend.inboxes.getLast().complete(page(false, mail(1))); flush();
        presenter.openMail(mail(2).getId());
        presenter.nextMail();
        assertEquals(mail(1).getId(), presenter.state().reader().mailId());
        assertEquals(2, backend.inboxes.size());
        backend.session = new SessionSnapshot(SessionSnapshot.Phase.LOGIN_REQUIRED, null, 2);
        presenter.previousMail();
        assertNull(presenter.state().reader().mailId());
        assertFalse(presenter.state().canReadPrevious());
    }

    @Test void downloadRequiresClickAndLateCompletionDoesNotFollowNavigation() {
        inbox(mail(1), mail(2));
        presenter.openMail(mail(1).getId());
        backend.headers.getLast().complete(mail(1)); flush();
        var file = new MailAttachment("/1", "invoice.pdf");
        var content = new MailContent(mail(1).getId(), "example", null, false, List.of(), List.of(file), MailContent.Coverage.COMPLETE);
        backend.contents.getLast().complete(new MailPresentation(content, null)); flush();
        assertTrue(backend.downloads.isEmpty());
        presenter.download(file);
        presenter.download(file);
        assertEquals(1, backend.downloads.size());
        assertTrue(presenter.state().reader().downloading());
        backend.downloads.getLast().complete("invoice (1).pdf"); flush();
        assertTrue(presenter.state().reader().downloadStatus().contains("invoice (1).pdf"));
        presenter.download(file);
        presenter.openMail(mail(2).getId());
        assertTrue(backend.downloads.getLast().cancelled);
        backend.downloads.getLast().complete("invoice (2).pdf"); flush();
        assertEquals("", presenter.state().reader().downloadStatus());
    }

    @Test void readerLoadsHeaderThenBodyAndSwitchesFormatsWithoutMoreRequests() {
        inbox(mail(1)); presenter.openMail(mail(1).getId());
        assertEquals(ReaderPhase.HEADER_LOADING, presenter.state().reader().phase());
        assertTrue(backend.contents.isEmpty());
        backend.headers.getLast().complete(mail(1)); flush();
        assertEquals(ReaderPhase.CONTENT_LOADING, presenter.state().reader().phase());
        body(mail(1).getId(), true);
        assertEquals(BodyMode.HTML, presenter.state().reader().mode());
        assertTrue(presenter.state().inbox().items().getFirst().isRead());
        presenter.showText(); assertEquals(BodyMode.TEXT, presenter.state().reader().mode());
        presenter.showFormatted(); assertEquals(BodyMode.HTML, presenter.state().reader().mode());
        assertEquals(1, backend.contents.size());
    }

    @Test void bodyIsReadableWhileImagesArePendingAndLateImagesCannotReplaceAnotherMail() {
        presenter.setAutomaticImages(false);
        backend.enhanceImages = true;
        inbox(mail(1), mail(2)); presenter.openMail(mail(1).getId());
        backend.headers.getLast().complete(mail(1)); flush(); body(mail(1).getId(), true);
        assertEquals(ReaderPhase.READY, presenter.state().reader().phase());
        var first = presenter.state().reader().content();
        assertTrue(backend.images.isEmpty());
        presenter.showText(); presenter.showFormatted();
        assertTrue(backend.images.isEmpty());
        presenter.loadImages();
        var pending = backend.images.getLast();
        presenter.showText();
        assertTrue(pending.cancelled);
        pending.complete(first); flush();
        assertEquals(BodyMode.TEXT, presenter.state().reader().mode());
        presenter.openMail(mail(1).getId());
        backend.headers.getLast().complete(mail(1)); flush(); body(mail(1).getId(), true);
        presenter.loadImages();
        pending = backend.images.getLast();
        presenter.openMail(mail(2).getId());
        assertTrue(pending.cancelled);
        pending.complete(first); flush();
        assertEquals(mail(2).getId(), presenter.state().reader().mailId());
        assertNull(presenter.state().reader().content());
    }

    @Test void failedImagesKeepReadableBodyAndLogoutRejectsTheirLateCompletion() {
        backend.enhanceImages = true;
        inbox(mail(1)); presenter.openMail(mail(1).getId());
        backend.headers.getLast().complete(mail(1)); flush(); body(mail(1).getId(), true);
        var first = presenter.state().reader().content();
        presenter.loadImages();
        backend.images.getLast().fail(ErrorCode.NETWORK_TIMEOUT); flush();
        assertSame(first, presenter.state().reader().content());
        assertEquals(ReaderPhase.READY, presenter.state().reader().phase());
        presenter.openMail(mail(1).getId());
        backend.headers.getLast().complete(mail(1)); flush(); body(mail(1).getId(), true);
        presenter.loadImages();
        var pending = backend.images.getLast();
        presenter.requestLogout(); presenter.confirmLogout();
        assertTrue(pending.cancelled);
        pending.complete(first); flush();
        assertNull(presenter.state().reader().content());
    }

    @Test void automaticImagesDefaultToOnAndChangingPreferenceCancelsAndRejectsOldResults() {
        backend.enhanceImages = true;
        assertTrue(presenter.automaticImages());
        inbox(mail(1)); presenter.openMail(mail(1).getId());
        backend.headers.getLast().complete(mail(1)); flush(); body(mail(1).getId(), true);
        assertEquals(1, backend.images.size());
        var first = presenter.state().reader().content();
        var old = backend.images.getFirst();
        presenter.setAutomaticImages(false);
        assertTrue(old.cancelled);
        assertFalse(presenter.state().reader().imagesLoading());
        presenter.showText(); presenter.showFormatted();
        assertEquals(1, backend.images.size());
        presenter.setAutomaticImages(true);
        assertEquals(2, backend.images.size());
        var obsolete = new MailPresentation(new MailContent(mail(1).getId(), "old", List.of()), null);
        backend.imageProgress.getFirst().accept(obsolete);
        old.complete(obsolete); flush();
        assertSame(first, presenter.state().reader().content());
        assertTrue(presenter.state().reader().imagesLoading());
        presenter.setAutomaticImages(false);
        presenter.openMail(mail(1).getId());
        backend.headers.getLast().complete(mail(1)); flush(); body(mail(1).getId(), true);
        assertEquals(2, backend.images.size());
        presenter.loadImages();
        assertEquals(3, backend.images.size());
    }

    @Test void plainOnlyMailCannotSwitchToNonexistentHtml() {
        inbox(mail(1)); presenter.openMail(mail(1).getId());
        backend.headers.getLast().complete(mail(1)); flush(); body(mail(1).getId(), false);
        presenter.showFormatted(); assertEquals(BodyMode.TEXT, presenter.state().reader().mode());
    }

    @Test void selectingAnotherMailIgnoresOldHeaderEvenIfItCompletesLate() {
        inbox(mail(1), mail(2));
        presenter.openMail(mail(1).getId()); Pending<MailHeader> old = backend.headers.getLast();
        presenter.openMail(mail(2).getId());
        old.complete(mail(1)); flush();
        assertTrue(old.cancelled);
        assertTrue(backend.contents.isEmpty());
        backend.headers.getLast().complete(mail(2)); flush(); body(mail(2).getId(), false);
        assertEquals(mail(2).getId(), presenter.state().reader().mailId());
    }

    @Test void returningToInboxCancelsReaderAndRetainsDraftAndList() {
        inbox(mail(1)); presenter.editDraft(draft); presenter.openMail(mail(1).getId());
        backend.headers.getLast().complete(mail(1)); flush();
        presenter.backToInbox(); body(mail(1).getId(), true);
        assertEquals(Route.INBOX, presenter.state().route());
        assertNull(presenter.state().reader().content());
        assertEquals(draft, presenter.state().compose().draft());
        assertEquals(1, presenter.state().inbox().items().size());
    }

    @Test void contentFailureKeepsHeaderAndAllowsExplicitRetry() {
        inbox(mail(1)); presenter.openMail(mail(1).getId());
        backend.headers.getLast().complete(mail(1)); flush();
        backend.contents.getLast().fail(ErrorCode.NETWORK_TIMEOUT); flush();
        assertEquals(mail(1), presenter.state().reader().header());
        assertEquals(ReaderPhase.ERROR, presenter.state().reader().phase());
        presenter.retryReader(); assertEquals(2, backend.headers.size());
    }

    @Test void logoutNeedsConfirmationAndClearsSensitiveDataImmediately() {
        inbox(mail(1)); presenter.editDraft(draft);
        presenter.requestLogout(); presenter.cancelLogout(); presenter.confirmLogout();
        assertNull(backend.logout);
        presenter.requestLogout(); presenter.confirmLogout();
        assertTrue(presenter.state().inbox().items().isEmpty());
        assertTrue(presenter.state().compose().draft().isEmpty());
        backend.session = new SessionSnapshot(SessionSnapshot.Phase.LOGIN_REQUIRED, null, backend.session.version());
        backend.logout.complete(null); flush();
        assertEquals(Route.LOGIN, presenter.state().route());
    }

    @Test void sessionVersionIsCheckedAfterCallbackHasWaitedInUiQueue() {
        ready(SessionSnapshot.Phase.OFFLINE);
        presenter.loadInbox(); backend.inboxes.getLast().complete(page(false, mail(1)));
        backend.session = new SessionSnapshot(SessionSnapshot.Phase.LOGIN_REQUIRED, null, 2);
        flush();
        assertEquals(Route.LOGIN, presenter.state().route());
        assertTrue(presenter.state().inbox().items().isEmpty());
    }

    @Test void attachmentsFollowTheDraftAndCanBeRemovedAfterASafeSendFailure() {
        ready(SessionSnapshot.Phase.READY);
        presenter.editDraft(draft);
        Path first = Path.of("Informe.pdf").toAbsolutePath(), second = Path.of("Notas.md").toAbsolutePath();
        assertTrue(presenter.addAttachments(List.of(first, second, first)));
        assertEquals(List.of(first, second), presenter.state().compose().draft().attachments());

        presenter.send();
        assertEquals(List.of(first, second), backend.sentDraft.attachments());
        assertFalse(presenter.addAttachments(List.of(Path.of("Otro.pdf"))));
        presenter.removeAttachment(second);
        assertEquals(List.of(first, second), presenter.state().compose().draft().attachments());

        UUID previous = backend.submissions.getLast();
        backend.sends.getLast().fail(ErrorCode.ATTACHMENT_NOT_FOUND); flush();
        presenter.removeAttachment(second);
        presenter.send();
        assertNotEquals(previous, backend.submissions.getLast());
        assertEquals(List.of(first), backend.sentDraft.attachments());
        backend.sends.getLast().complete(new SendResult(backend.submissions.getLast(), DeliveryState.RECORDED, UUID.randomUUID(), null));
        flush();
        assertTrue(presenter.state().compose().draft().isEmpty());
    }

    @Test void rejectsTheWholeAttachmentBatchWhenItExceedsTheLimit() {
        ready(SessionSnapshot.Phase.READY);
        Path original = Path.of("Informe.pdf").toAbsolutePath();
        assertTrue(presenter.addAttachments(List.of(original)));
        var additional = java.util.stream.IntStream.range(0, com.juanpablo.evermail.config.AppConstants.MAX_OUTGOING_ATTACHMENTS)
                .mapToObj(i -> Path.of("archivo-" + i + ".pdf")).toList();
        assertFalse(presenter.addAttachments(additional));
        assertEquals(List.of(original), presenter.state().compose().draft().attachments());
        assertEquals(ErrorCode.ATTACHMENT_COUNT_EXCEEDED, presenter.state().compose().error().code());
    }

    @Test void sendPreventsDoubleSubmissionAndPreservesIdentityAcrossConnectionFailure() {
        ready(SessionSnapshot.Phase.READY); presenter.editDraft(draft);
        presenter.send(); presenter.send(); presenter.editDraft(ComposeDraft.empty());
        assertEquals(1, backend.sends.size()); assertEquals(draft, presenter.state().compose().draft());
        UUID first = backend.submissions.getFirst();
        backend.sends.getLast().fail(ErrorCode.SMTP_CONNECTION_FAILED); flush();
        presenter.send(); assertEquals(first, backend.submissions.getLast());
    }

    @Test void uncertainDeliveryRetainsDraftAndLocksResendAndEditing() {
        ready(SessionSnapshot.Phase.READY); presenter.editDraft(draft); presenter.send();
        backend.sends.getLast().complete(new SendResult(backend.submissions.getLast(), DeliveryState.UNKNOWN, null, ErrorCode.DELIVERY_UNKNOWN)); flush();
        assertEquals(SendPhase.UNKNOWN, presenter.state().compose().phase());
        presenter.send(); presenter.editDraft(ComposeDraft.empty());
        assertEquals(1, backend.sends.size()); assertEquals(draft, presenter.state().compose().draft());
    }

    @Test void acceptedDeliveryWithPendingSaveNeverEnablesResend() {
        ready(SessionSnapshot.Phase.READY); presenter.editDraft(draft); presenter.send();
        backend.sends.getLast().complete(new SendResult(backend.submissions.getLast(), DeliveryState.ACCEPTED, null, ErrorCode.LOCAL_SAVE_PENDING)); flush();
        assertEquals(SendPhase.ACCEPTED, presenter.state().compose().phase());
        assertFalse(presenter.state().compose().canSend());
        assertEquals(draft, presenter.state().compose().draft());
    }

    @Test void confirmedSuccessClearsDraftAndNextMessageUsesNewIdentity() {
        ready(SessionSnapshot.Phase.READY); presenter.editDraft(draft); presenter.send();
        UUID first = backend.submissions.getLast();
        backend.sends.getLast().complete(new SendResult(first, DeliveryState.RECORDED, UUID.randomUUID(), null)); flush();
        assertEquals(SendPhase.SENT, presenter.state().compose().phase());
        assertTrue(presenter.state().compose().draft().isEmpty());
        presenter.editDraft(draft); presenter.send(); assertNotEquals(first, backend.submissions.getLast());
    }

    @Test void rejectionKeepsDraftButExplicitRetryGetsNewIdentity() {
        ready(SessionSnapshot.Phase.READY); presenter.editDraft(draft); presenter.send();
        UUID first = backend.submissions.getLast();
        backend.sends.getLast().complete(new SendResult(first, DeliveryState.FAILED, null, ErrorCode.SMTP_REJECTED)); flush();
        assertEquals(draft, presenter.state().compose().draft());
        presenter.send(); assertNotEquals(first, backend.submissions.getLast());
    }

    @Test void discardRequiresConfirmationAndDoesNotCancelASendingMessage() {
        ready(SessionSnapshot.Phase.READY); presenter.editDraft(draft);
        presenter.requestDiscard(); presenter.cancelDiscard(); presenter.confirmDiscard();
        assertEquals(draft, presenter.state().compose().draft());
        presenter.requestDiscard(); presenter.confirmDiscard(); assertTrue(presenter.state().compose().draft().isEmpty());
        presenter.editDraft(draft); presenter.send(); presenter.requestDiscard(); presenter.confirmDiscard();
        assertEquals(draft, presenter.state().compose().draft());
    }

    @Test void reauthorizationFromReaderRefreshesImmediatelyAndRejectsOldSessionResults() {
        inbox(mail(1));
        presenter.editDraft(draft);
        presenter.openMail(mail(1).getId());
        backend.headers.getLast().complete(mail(1)); flush();
        backend.session = new SessionSnapshot(SessionSnapshot.Phase.REAUTH_REQUIRED, account, backend.session.version());
        backend.contents.getLast().fail(ErrorCode.REAUTH_REQUIRED); flush();
        presenter.refreshInbox();
        var oldInbox = backend.inboxes.getLast();

        presenter.login(OAuthProvider.GOOGLE);
        backend.session = new SessionSnapshot(SessionSnapshot.Phase.READY, account, backend.session.version());
        backend.login.complete(account); flush();
        assertEquals(Route.INBOX, presenter.state().route());
        assertEquals(PresentationBackend.InboxAction.REFRESH, backend.actions.getLast());
        assertTrue(presenter.state().inbox().loading());
        assertNull(presenter.state().reader().mailId());
        assertEquals(draft, presenter.state().compose().draft());

        oldInbox.fail(ErrorCode.REAUTH_REQUIRED); flush();
        assertTrue(presenter.state().inbox().loading());
        assertNull(presenter.state().inbox().error());
        backend.inboxes.getLast().complete(page(false, mail(2), mail(1))); flush();
        assertEquals(List.of(mail(2), mail(1)), presenter.state().inbox().items());
        assertFalse(presenter.state().inbox().loading());
        assertFalse(presenter.state().sessionBusy());
    }

    @Test void reauthorizationRefreshFailurePreservesCacheAndAllowsRetry() {
        inbox(mail(1));
        presenter.login(OAuthProvider.GOOGLE);
        backend.session = new SessionSnapshot(SessionSnapshot.Phase.READY, account, backend.session.version());
        backend.login.complete(account); flush();
        backend.inboxes.getLast().fail(ErrorCode.IMAP_CONNECTION_FAILED); flush();
        assertEquals(List.of(mail(1)), presenter.state().inbox().items());
        assertTrue(presenter.state().inbox().stale());
        presenter.refreshInbox();
        assertTrue(presenter.state().inbox().loading());
        backend.inboxes.getLast().complete(page(false, mail(2))); flush();
        assertEquals(List.of(mail(2)), presenter.state().inbox().items());
    }

    @Test void failedReauthorizationKeepsDraftAndAllowsInboxToLoadAgain() {
        ready(SessionSnapshot.Phase.REAUTH_REQUIRED); presenter.editDraft(draft); presenter.loadInbox();
        presenter.login(OAuthProvider.GOOGLE);
        backend.session = new SessionSnapshot(SessionSnapshot.Phase.REAUTH_REQUIRED, account, backend.session.version());
        backend.login.fail(ErrorCode.CANCELLED); flush();
        assertEquals(draft, presenter.state().compose().draft());
        assertFalse(presenter.state().inbox().loading());
        presenter.loadInbox(); assertEquals(2, backend.inboxes.size());
    }

    @Test void closeRejectsLateCallbacksAndRemovesPrivateData() {
        inbox(mail(1)); presenter.editDraft(draft); presenter.refreshInbox();
        presenter.closeAsync(); backend.inboxes.getLast().complete(page(false, mail(1))); flush();
        assertEquals(Route.CLOSED, presenter.state().route());
        assertTrue(presenter.state().inbox().items().isEmpty());
        assertTrue(presenter.state().compose().draft().isEmpty());
    }

    private static final class Pending<T> implements OperationHandle<T> {
        final long version;
        final CompletableFuture<OperationResult<T>> future = new CompletableFuture<>();
        boolean cancelled;
        Pending(long version) { this.version = version; }
        public long sessionVersion() { return version; }
        public CompletionStage<OperationResult<T>> result() { return future; }
        public boolean cancel() { cancelled = true; return true; }
        void complete(T value) { future.complete(OperationResult.success(value)); }
        void fail(ErrorCode code) { future.complete(OperationResult.failure(new OperationError(code, "Test error"))); }
    }

    @Test void avatarRequestsDeduplicateAndLatePhotosCannotReturnAfterReauthorization() {
        backend.enableAvatars = true;
        inbox(mail(1));
        String sender = mail(1).getSenderEmail();
        presenter.requestAvatar(sender); presenter.requestAvatar(sender.toUpperCase(Locale.ROOT));
        assertEquals(1, backend.avatars.size());
        var old = backend.avatars.getFirst();
        presenter.login(OAuthProvider.GOOGLE);
        old.complete(new AvatarPhoto(new byte[]{1}, AvatarPhoto.Status.AVAILABLE)); flush();
        assertTrue(presenter.state().avatars().isEmpty());
        assertTrue(old.cancelled);
    }

    @Test void missingAvatarPermissionLeavesInboxUsableAndOffersConsent() {
        backend.enableAvatars = true;
        inbox(mail(1));
        backend.session = new SessionSnapshot(SessionSnapshot.Phase.READY, account, backend.session.version());
        presenter.requestAvatar(mail(1).getSenderEmail());
        backend.avatars.getFirst().complete(AvatarPhoto.empty(AvatarPhoto.Status.PERMISSION_REQUIRED)); flush();
        assertTrue(presenter.state().avatarPermissionRequired());
        assertNull(presenter.state().sessionError());
        assertEquals(SessionSnapshot.Phase.READY, presenter.state().session().phase());
        presenter.openMail(mail(1).getId());
        assertEquals(Route.READER, presenter.state().route());
        presenter.requestLogout(); presenter.confirmLogout();
        assertTrue(presenter.state().avatars().isEmpty());
        assertFalse(presenter.state().avatarPermissionRequired());
    }

    @Test void switchingFoldersCancelsOldResultsAndKeepsComposeAndNavigationScoped() {
        inbox(mail(1)); presenter.editDraft(draft);
        presenter.refreshInbox();
        var previous = backend.inboxes.getLast();
        presenter.selectFolder(MailFolder.SENT);
        assertTrue(previous.cancelled);
        assertTrue(presenter.state().inbox().items().isEmpty());
        assertEquals(MailFolder.SENT, backend.folders.getLast());
        previous.complete(page(false, mail(1))); flush();
        assertTrue(presenter.state().inbox().items().isEmpty());
        var sentCursor = new InboxCursor(account.getId(), MailFolder.SENT, "Sent", 1, 9);
        backend.inboxes.getLast().complete(new InboxPage(List.of(mail(3), mail(2)), sentCursor, true, false, false)); flush();
        presenter.loadMore();
        assertEquals(sentCursor, backend.lastCursor);
        assertEquals(MailFolder.SENT, backend.folders.getLast());
        backend.inboxes.getLast().complete(page(false, mail(4))); flush();
        presenter.openMail(mail(2).getId());
        presenter.nextMail();
        assertEquals(mail(4).getId(), presenter.state().reader().mailId());
        var oldHeader = backend.headers.getLast();
        presenter.selectFolder(MailFolder.DRAFTS);
        oldHeader.complete(mail(4)); flush();
        assertNull(presenter.state().reader().mailId());
        assertEquals(MailFolder.DRAFTS, presenter.state().inbox().folder());
        assertEquals(draft, presenter.state().compose().draft());
        backend.inboxes.getLast().complete(page(false)); flush();
        assertTrue(presenter.state().inbox().empty());
        assertFalse(presenter.state().canReadNext());
        presenter.selectFolder(MailFolder.INBOX);
        assertEquals(MailFolder.INBOX, backend.folders.getLast());
    }

    @Test void readerBackReturnsToItsFolderAndFolderFailureDoesNotShowInboxMessages() {
        inbox(mail(1));
        presenter.selectFolder(MailFolder.SENT);
        backend.inboxes.getLast().complete(page(false, mail(2))); flush();
        presenter.openMail(mail(2).getId()); presenter.backToInbox();
        assertEquals(MailFolder.SENT, presenter.state().inbox().folder());
        assertEquals(List.of(mail(2)), presenter.state().inbox().items());
        presenter.selectFolder(MailFolder.DRAFTS);
        backend.inboxes.getLast().fail(ErrorCode.IMAP_FOLDER_NOT_FOUND); flush();
        assertTrue(presenter.state().inbox().items().isEmpty());
        assertEquals(ErrorCode.IMAP_FOLDER_NOT_FOUND, presenter.state().inbox().error().code());
    }

    @Test void initialInboxRetriesOneTimeoutWithoutDiscardingCachedHeaders() {
        ready(SessionSnapshot.Phase.READY);
        presenter.loadInbox();
        MailHeader cached = mail(1);
        backend.inboxes.getLast().complete(page(false, cached)); flush();
        backend.inboxes.getLast().fail(ErrorCode.NETWORK_TIMEOUT); flush();
        assertEquals(List.of(PresentationBackend.InboxAction.CACHE, PresentationBackend.InboxAction.REFRESH,
                PresentationBackend.InboxAction.REFRESH), backend.actions);
        assertEquals(List.of(cached), presenter.state().inbox().items());
        assertTrue(presenter.state().inbox().loading());
        assertNull(presenter.state().inbox().error());
        backend.inboxes.getLast().fail(ErrorCode.NETWORK_TIMEOUT); flush();
        assertEquals(3, backend.actions.size());
        assertEquals(ErrorCode.NETWORK_TIMEOUT, presenter.state().inbox().error().code());
        assertEquals(List.of(cached), presenter.state().inbox().items());
    }

    @Test void bimiRunsAfterInboxLoadAndIgnoresLateRepliesWhenChangingFolders() {
        ready(SessionSnapshot.Phase.READY);
        presenter.refreshInbox();
        MailHeader first = mail(1), second = mail(2), third = mail(3);
        backend.inboxes.getLast().complete(page(false, first, second, third)); flush();
        presenter.requestBimi(List.of(first.getId(), second.getId(), first.getId()));
        assertEquals(List.of(List.of(first.getId(), second.getId())), backend.logoBatches);
        presenter.requestBimi(List.of(first.getId(), second.getId(), third.getId()));
        var logo = new BimiLogo("fixture", 0, 0, 96, List.of(new BimiLogo.Path("M0 0 L96 0 L96 96 Z", "black", false)));
        backend.logos.getFirst().complete(Map.of(first.getId(), logo)); flush();
        assertEquals(Map.of(first.getId(), logo), presenter.state().brandLogos());
        assertEquals(List.of(List.of(first.getId(), second.getId()), List.of(third.getId())), backend.logoBatches);
        var pending = backend.logos.getLast();
        presenter.selectFolder(MailFolder.SENT);
        assertTrue(pending.cancelled);
        pending.complete(Map.of(third.getId(), logo)); flush();
        assertTrue(presenter.state().brandLogos().isEmpty());
    }

    private final class FakeBackend implements PresentationBackend {
        List<MailFolder> folders = new ArrayList<>();
        public OperationHandle<InboxPage> mailbox(MailFolder folder, InboxAction action, InboxCursor cursor) {
            folders.add(folder); return inbox(action, cursor);
        }
        boolean enableAvatars;
        List<Pending<AvatarPhoto>> avatars = new ArrayList<>();
        public Optional<OperationHandle<AvatarPhoto>> avatar(String email) {
            if (!enableAvatars) return Optional.empty();
            var pending = new Pending<AvatarPhoto>(session.version()); avatars.add(pending); return Optional.of(pending);
        }
        List<List<UUID>> logoBatches = new ArrayList<>();
        List<Pending<Map<UUID, SenderLogo>>> logos = new ArrayList<>();
        public Optional<OperationHandle<Map<UUID, SenderLogo>>> bimi(List<UUID> mailIds) {
            logoBatches.add(mailIds);
            var pending = new Pending<Map<UUID, SenderLogo>>(session.version());
            logos.add(pending);
            return Optional.of(pending);
        }
        SessionSnapshot session = new SessionSnapshot(SessionSnapshot.Phase.NEW, null, 0);
        Pending<StartupResult> startup;
        Pending<Account> login;
        Pending<Void> logout;
        List<Pending<InboxPage>> inboxes = new ArrayList<>();
        List<InboxAction> actions = new ArrayList<>();
        List<Pending<MailHeader>> headers = new ArrayList<>();
        List<Pending<String>> downloads = new ArrayList<>();
        public OperationHandle<String> download(UUID id, MailAttachment file) {
            var pending = new Pending<String>(session.version());
            downloads.add(pending);
            return pending;
        }
        List<Pending<MailPresentation>> contents = new ArrayList<>();
        boolean enhanceImages;
        List<Pending<MailPresentation>> images = new ArrayList<>();
        List<java.util.function.Consumer<MailPresentation>> imageProgress = new ArrayList<>();
        public Optional<OperationHandle<MailPresentation>> images(MailContent content,
                java.util.function.Consumer<MailPresentation> progress) {
            imageProgress.add(progress);
            return images(content);
        }
        public Optional<OperationHandle<MailPresentation>> images(MailContent content) {
            if (!enhanceImages) return Optional.empty();
            var pending = new Pending<MailPresentation>(session.version());
            images.add(pending);
            return Optional.of(pending);
        }
        List<Pending<SendResult>> sends = new ArrayList<>();
        List<UUID> submissions = new ArrayList<>();
        ComposeDraft sentDraft;
        InboxCursor lastCursor;
        public SessionSnapshot session() { return session; }
        public OperationHandle<StartupResult> start() {
            session = new SessionSnapshot(SessionSnapshot.Phase.STARTING, null, session.version() + 1);
            return startup = new Pending<>(session.version());
        }
        public OperationHandle<Account> login(OAuthProvider provider) {
            session = new SessionSnapshot(SessionSnapshot.Phase.AUTHENTICATING, session.account(), session.version() + 1);
            return login = new Pending<>(session.version());
        }
        public OperationHandle<Void> logout() {
            session = new SessionSnapshot(SessionSnapshot.Phase.LOGGING_OUT, null, session.version() + 1);
            return logout = new Pending<>(session.version());
        }
        public OperationHandle<InboxPage> inbox(InboxAction action, InboxCursor cursor) {
            actions.add(action); lastCursor = cursor;
            Pending<InboxPage> pending = new Pending<>(session.version()); inboxes.add(pending); return pending;
        }
        public OperationHandle<MailHeader> header(UUID id) {
            Pending<MailHeader> pending = new Pending<>(session.version()); headers.add(pending); return pending;
        }
        public OperationHandle<MailPresentation> content(UUID id) {
            Pending<MailPresentation> pending = new Pending<>(session.version()); contents.add(pending); return pending;
        }
        public OperationHandle<SendResult> send(UUID id, ComposeDraft draft) {
            submissions.add(id);
            sentDraft = draft;
            Pending<SendResult> pending = new Pending<>(session.version()); sends.add(pending); return pending;
        }
        public CompletionStage<OperationResult<Void>> closeAsync() {
            session = new SessionSnapshot(SessionSnapshot.Phase.CLOSED, null, session.version() + 1);
            return CompletableFuture.completedFuture(OperationResult.success(null));
        }
    }
}
