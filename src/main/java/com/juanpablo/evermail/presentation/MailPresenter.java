package com.juanpablo.evermail.presentation;

import com.juanpablo.evermail.application.*;
import com.juanpablo.evermail.config.AppConstants;
import com.juanpablo.evermail.exception.AttachmentException;
import com.juanpablo.evermail.exception.ErrorCode;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.navigation.NavigationRules;
import com.juanpablo.evermail.navigation.NavigationRules.Route;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static com.juanpablo.evermail.presentation.MailViewState.*;
import static com.juanpablo.evermail.presentation.PresentationBackend.InboxAction;

/** Headless presentation. Invoke actions on the same serial dispatcher used for notifications. */
public final class MailPresenter {
    private enum Slot { SESSION, INBOX, SEARCH, READER, DOWNLOAD, IMAGES, AVATAR, BIMI, SEND }
    private static final MailSearchResult EMPTY_SEARCH = new MailSearchResult(List.of(), false, false);
    private final PresentationBackend backend;
    private final Executor dispatcher;
    private final Consumer<MailViewState> listener;
    private final EnumMap<Slot, OperationHandle<?>> running = new EnumMap<>(Slot.class);
    private final EnumMap<Slot, Long> revisions = new EnumMap<>(Slot.class);
    private long version;
    private Route requested = Route.INBOX;
    private boolean disposed, sessionBusy, inboxBusy, hasMore, stale, logoutConfirmation, discardConfirmation;
    private OperationError sessionError, inboxError, readerError, sendError;
    private List<MailHeader> items = List.of();
    private InboxCursor cursor;
    private MailFolder folder = MailFolder.INBOX;
    private String searchQuery = "";
    private MailSearchResult searchResult = EMPTY_SEARCH;
    private boolean searchBusy;
    private OperationError searchError;
    private UUID selected;
    private MailHeader header;
    private MailPresentation content;
    private ReaderPhase readerPhase = ReaderPhase.EMPTY;
    private BodyMode mode = BodyMode.TEXT;
    private ComposeDraft draft = ComposeDraft.empty();
    private UUID submissionId = UUID.randomUUID();
    private SendPhase sendPhase = SendPhase.EDITING;
    private final LinkedHashMap<String, AvatarPhoto> avatars = new LinkedHashMap<>();
    private final LinkedHashSet<String> avatarQueue = new LinkedHashSet<>();
    private final Map<UUID, SenderLogo> brandLogos = new HashMap<>();
    private final LinkedHashMap<UUID, Long> checkedBimi = new LinkedHashMap<>();
    private final LinkedHashSet<UUID> bimiQueue = new LinkedHashSet<>();
    private List<UUID> loadingBimi = List.of();
    private long bimiRequest;
    private boolean avatarPermissionRequired;
    private String loadingAvatar;
    private boolean automaticImages = true;
    private long imageRequest;

    public MailPresenter(PresentationBackend backend, Executor dispatcher, Consumer<MailViewState> listener) {
        this(backend, dispatcher, listener, true);
    }

    public MailPresenter(PresentationBackend backend, Executor dispatcher, Consumer<MailViewState> listener,
                         boolean automaticImages) {
        this.backend = Objects.requireNonNull(backend);
        this.dispatcher = Objects.requireNonNull(dispatcher);
        this.listener = Objects.requireNonNull(listener);
        this.automaticImages = automaticImages;
        version = backend.session().version();
    }

    public synchronized MailViewState state() {
        synchronizeSession();
        return snapshot();
    }

    private MailViewState snapshot() {
        return new MailViewState(disposed ? Route.CLOSED : NavigationRules.resolve(backend.session(), requested),
                backend.session(), sessionBusy, sessionError,
                searchQuery.isEmpty() ? new Inbox(items, inboxBusy, hasMore, stale, inboxError, folder)
                        : new Inbox(searchResult.items(), searchBusy, false, searchResult.localOnly(), searchError,
                                folder, searchQuery, searchResult.limited()),
                new Reader(selected, header, content, readerPhase, mode, readerError, running.containsKey(Slot.IMAGES),
                        running.containsKey(Slot.DOWNLOAD), downloadStatus),
                new Compose(draft, sendPhase, sendError, discardConfirmation), logoutConfirmation,
                avatars, avatarPermissionRequired, brandLogos);
    }

    private void publish() { listener.accept(snapshot()); }

    public synchronized void start() {
        synchronizeSession();
        if (disposed || sessionBusy || (backend.session().phase() != SessionSnapshot.Phase.NEW
                && backend.session().phase() != SessionSnapshot.Phase.FAILED)) return;
        cancelAll(); clearAccountData();
        OperationHandle<StartupResult> task = backend.start();
        version = backend.session().version();
        sessionBusy = true; sessionError = null;
        publish();
        bind(Slot.SESSION, task, result -> {
            sessionBusy = false; sessionError = result.error();
            if (result.succeeded() && backend.session().hasSession()) beginInbox(InboxAction.CACHE);
        });
    }

    public synchronized void login(OAuthProvider provider) {
        synchronizeSession();
        if (disposed || sessionBusy || sendPhase == SendPhase.SENDING) return;
        SessionSnapshot before = backend.session();
        if (before.phase() != SessionSnapshot.Phase.LOGIN_REQUIRED && !before.hasSession()) return;
        cancelAll(); inboxBusy = false; inboxError = null; clearReader(); requested = Route.INBOX;
        clearAvatars(); resetSearch(); clearBimi();
        OperationHandle<Account> task = backend.login(provider);
        version = backend.session().version();
        sessionBusy = true; sessionError = null;
        publish();
        bind(Slot.SESSION, task, result -> {
            sessionBusy = false; sessionError = result.error();
            if (result.succeeded()) {
                boolean sameAccount = before.account() != null && before.account().getId().equals(result.value().getId());
                if (!sameAccount) clearAccountData();
                requested = Route.INBOX;
                // Reauthorization already has its visible cache: fetch with the new credentials now.
                // Switching accounts still loads that account's cache before contacting the provider.
                beginInbox(sameAccount ? InboxAction.REFRESH : InboxAction.CACHE);
            }
        });
    }

    public synchronized void cancelLogin() {
        if (backend.session().phase() == SessionSnapshot.Phase.AUTHENTICATING) {
            OperationHandle<?> task = running.get(Slot.SESSION);
            if (task != null) task.cancel();
        }
    }

    public synchronized void requestLogout() {
        if (!available()) return;
        logoutConfirmation = true;
        publish();
    }

    public synchronized void cancelLogout() { logoutConfirmation = false; publish(); }

    public synchronized void confirmLogout() {
        if (!available() || !logoutConfirmation) return;
        cancelAll(); clearAccountData();
        OperationHandle<Void> task = backend.logout();
        version = backend.session().version();
        sessionBusy = true; sessionError = null;
        publish();
        bind(Slot.SESSION, task, result -> { sessionBusy = false; sessionError = result.error(); });
    }

    public synchronized void loadInbox() {
        if (available() && !inboxBusy) beginInbox(InboxAction.CACHE);
    }

    /** Drops the previous list, reader and pending prefetch when switching provider mailboxes. The local compose draft stays in the window. */
    public synchronized void selectFolder(MailFolder next) {
        if (!available()) return;
        Objects.requireNonNull(next);
        if (folder == next) { backToInbox(); return; }
        cancel(Slot.INBOX); cancel(Slot.READER); cancel(Slot.IMAGES); cancel(Slot.AVATAR);
        resetSearch();
        backend.mailboxChanged();
        clearReader(); clearAvatars(); clearBimi();
        folder = next; items = List.of(); cursor = null; hasMore = false; stale = false;
        requested = Route.INBOX;
        beginInbox(InboxAction.CACHE);
    }

    public synchronized void refreshInbox() {
        if (!available()) return;
        if (!searchQuery.isEmpty()) {
            if (!searchBusy) searchInbox(searchQuery);
        } else if (!inboxBusy) {
            cancel(Slot.AVATAR); clearAvatars(); clearBimi();
            beginInbox(InboxAction.REFRESH);
        }
    }

    public synchronized void searchInbox(String input) {
        if (!available() || requested != Route.INBOX) return;
        String query = input.strip();
        if (query.isEmpty()) {
            if (!searchQuery.isEmpty()) { resetSearch(); publish(); }
            return;
        }
        if (query.length() > AppConstants.MAX_SEARCH_CHARS || query.codePoints().anyMatch(Character::isISOControl)) return;
        cancel(Slot.SEARCH);
        cancel(Slot.AVATAR); clearAvatars(); cancelBimiRequests();
        if (!searchQuery.equals(query)) searchResult = EMPTY_SEARCH;
        searchQuery = query; searchBusy = true; searchError = null;
        var task = backend.search(folder, query);
        publish();
        bind(Slot.SEARCH, task, result -> {
            searchBusy = false;
            if (result.succeeded()) searchResult = result.value();
            else searchError = result.error();
            nextBimi();
        });
    }

    private void resetSearch() {
        cancel(Slot.SEARCH);
        cancelBimiRequests();
        searchQuery = ""; searchResult = EMPTY_SEARCH; searchBusy = false; searchError = null;
    }

    private List<MailHeader> visibleItems() { return searchQuery.isEmpty() ? items : searchResult.items(); }

    public synchronized void requestBimi(List<UUID> mailIds) {
        if (!available() || !bimiInbox()) return;
        if (!loadingBimi.isEmpty() && Collections.disjoint(loadingBimi, mailIds)) cancelBimiRequests();
        bimiQueue.clear();
        long now = System.nanoTime();
        for (UUID id : mailIds) {
            if (bimiQueue.size() >= 24) break;
            Long retryAt = checkedBimi.get(id);
            if (!loadingBimi.contains(id) && !brandLogos.containsKey(id) && (retryAt == null || retryAt - now <= 0)
                    && visibleItems().stream().anyMatch(mail -> mail.getId().equals(id))) bimiQueue.add(id);
        }
        nextBimi();
    }

    private boolean bimiInbox() {
        SessionSnapshot session = backend.session();
        return requested == Route.INBOX && folder == MailFolder.INBOX
                && session.phase() == SessionSnapshot.Phase.READY
                && session.account().getProvider() == OAuthProvider.GOOGLE;
    }

    private void nextBimi() {
        if (!loadingBimi.isEmpty() || bimiQueue.isEmpty() || disposed || sessionBusy || inboxBusy || searchBusy || !bimiInbox()) return;
        List<UUID> batch = bimiQueue.stream().limit(AppConstants.BIMI_BATCH_SIZE).toList();
        bimiQueue.removeAll(batch);
        loadingBimi = batch;
        long requestId = ++bimiRequest;
        long sessionVersion = version;
        var request = backend.bimi(batch, partial -> dispatcher.execute(() -> {
            synchronized (MailPresenter.this) {
                if (disposed || requestId != bimiRequest || sessionVersion != backend.session().version() || !bimiInbox()) return;
                if (acceptBimi(batch, partial)) publish();
            }
        }));
        if (request.isEmpty()) { loadingBimi = List.of(); bimiQueue.clear(); return; }
        bind(Slot.BIMI, request.get(), result -> {
            loadingBimi = List.of();
            if (result.succeeded()) acceptBimi(batch, result.value());
            long retryAt = System.nanoTime() + Duration.ofSeconds(result.succeeded() ? 45 : 10).toNanos();
            for (UUID id : batch) {
                checkedBimi.remove(id);
                checkedBimi.put(id, retryAt);
            }
            while (checkedBimi.size() > 128) brandLogos.remove(checkedBimi.pollFirstEntry().getKey());
            nextBimi();
        });
    }

    private boolean acceptBimi(List<UUID> batch, Map<UUID, SenderLogo> logos) {
        boolean changed = false;
        for (UUID id : batch) {
            SenderLogo logo = logos.get(id);
            if (logo == null || brandLogos.containsKey(id)) continue;
            SenderLogo shared = brandLogos.values().stream().filter(existing -> existing.key().equals(logo.key()))
                    .findFirst().orElse(logo);
            brandLogos.put(id, shared);
            changed = true;
        }
        return changed;
    }

    private void cancelBimiRequests() {
        bimiRequest++;
        cancel(Slot.BIMI);
        bimiQueue.clear();
        loadingBimi = List.of();
    }

    private void clearBimi() {
        cancelBimiRequests();
        brandLogos.clear();
        checkedBimi.clear();
    }

    /** Requests come from the sidebar, visible rows and the reader; only one lookup runs and duplicates share its result. */
    public synchronized void requestAvatar(String email) {
        if (!available() || backend.session().account().getProvider() != OAuthProvider.GOOGLE) return;
        String address = AvatarPhoto.address(email);
        if (address.isEmpty() || avatars.containsKey(address) || address.equals(loadingAvatar)) return;
        if (address.equals(AvatarPhoto.address(backend.session().account().getEmail()))) {
            avatarQueue.addFirst(address);
            nextAvatar();
            return;
        }
        if (requested == Route.READER) {
            if (header == null || !AvatarPhoto.address(header.getSenderEmail()).equals(address)) return;
        } else if (visibleItems().stream().noneMatch(mail -> AvatarPhoto.address(mail.getSenderEmail()).equals(address))) return;
        if (avatarQueue.size() < 100) avatarQueue.add(address);
        nextAvatar();
    }

    private void nextAvatar() {
        if (running.containsKey(Slot.AVATAR) || avatarQueue.isEmpty() || disposed || sessionBusy) return;
        String email = avatarQueue.removeFirst();
        loadingAvatar = email;
        var task = backend.avatar(email);
        if (task.isEmpty()) { loadingAvatar = null; avatarQueue.clear(); return; }
        bind(Slot.AVATAR, task.get(), result -> {
            loadingAvatar = null;
            AvatarPhoto photo = result.succeeded() ? result.value() : AvatarPhoto.empty(AvatarPhoto.Status.UNAVAILABLE);
            avatars.put(email, photo);
            while (avatars.size() > 128) avatars.pollFirstEntry();
            avatarPermissionRequired |= photo.status() == AvatarPhoto.Status.PERMISSION_REQUIRED;
            nextAvatar();
        });
    }

    private void clearAvatars() {
        avatars.clear(); avatarQueue.clear(); loadingAvatar = null; avatarPermissionRequired = false;
    }

    private void cancelAvatarRequests() {
        cancel(Slot.AVATAR);
        avatarQueue.clear();
        loadingAvatar = null;
    }

    public synchronized void loadMore() {
        if (available() && searchQuery.isEmpty() && !inboxBusy && hasMore && cursor != null) beginInbox(InboxAction.MORE);
    }

    private void beginInbox(InboxAction action) {
        beginInbox(action, false);
    }

    private void beginInbox(InboxAction action, boolean retryConnection) {
        inboxBusy = true; inboxError = null;
        OperationHandle<InboxPage> task = backend.mailbox(folder, action, action == InboxAction.MORE ? cursor : null);
        publish();
        bind(Slot.INBOX, task, result -> {
            inboxBusy = false;
            if (!result.succeeded() && retryConnection && backend.session().phase() == SessionSnapshot.Phase.READY
                    && transientInboxFailure(result.error().code())) {
                beginInbox(InboxAction.REFRESH);
                return;
            }
            if (result.succeeded()) {
                InboxPage page = result.value();
                LinkedHashMap<UUID, MailHeader> merged = new LinkedHashMap<>();
                if (action == InboxAction.MORE) items.forEach(mail -> merged.put(mail.getId(), mail));
                page.getItems().forEach(mail -> merged.put(mail.getId(), mail));
                items = List.copyOf(merged.values());
                cursor = page.getNextCursor(); hasMore = page.isHasMore() && cursor != null; stale = page.isStale();
            } else {
                inboxError = result.error();
                stale = true;
            }
            // Cached data is displayed first. Reauthorization/offline startup never forces a network call.
            if (action == InboxAction.CACHE && backend.session().phase() == SessionSnapshot.Phase.READY)
                beginInbox(InboxAction.REFRESH, true);
            else nextBimi();
        });
    }

    private static boolean transientInboxFailure(ErrorCode code) {
        return code == ErrorCode.LOCAL_TIMEOUT || code == ErrorCode.NETWORK_TIMEOUT || code == ErrorCode.OAUTH_TIMEOUT
                || code == ErrorCode.IMAP_CONNECTION_FAILED;
    }

    public synchronized void openMail(UUID id) {
        if (!available() || visibleItems().stream().noneMatch(mail -> mail.getId().equals(id))) return;
        resetDownload();
        cancel(Slot.READER);
        cancel(Slot.IMAGES);
        cancelAvatarRequests();
        cancelBimiRequests();
        if (selected != null && !selected.equals(id)) backend.readerClosed(selected);
        selected = id;
        header = null;
        content = null;
        readerError = null;
        mode = BodyMode.TEXT;
        requested = Route.READER;
        readerPhase = ReaderPhase.HEADER_LOADING;
        publish();
        bind(Slot.READER, backend.header(id), result -> {
            if (!result.succeeded()) {
                readerFailed(result.error());
                return;
            }
            header = result.value();
            readerPhase = ReaderPhase.CONTENT_LOADING;
            publish();
            bind(Slot.READER, backend.content(id), body -> acceptBody(id, body));
        });
    }

    private void readerFailed(OperationError error) {
        readerError = error;
        readerPhase = ReaderPhase.ERROR;
    }

    private void acceptBody(UUID id, OperationResult<MailPresentation> result) {
        if (!result.succeeded()) {
            readerFailed(result.error());
            return;
        }
        content = result.value();
        readerPhase = ReaderPhase.READY;
        mode = content.getDocument() == null ? BodyMode.TEXT : BodyMode.HTML;
        header = header.withRead(true);
        items = items.stream().map(mail -> mail.getId().equals(id) ? mail.withRead(true) : mail).toList();
        if (!searchQuery.isEmpty()) searchResult = new MailSearchResult(
                searchResult.items().stream().map(mail -> mail.getId().equals(id) ? mail.withRead(true) : mail).toList(),
                searchResult.localOnly(), searchResult.limited());
        publish(); // The readable body reaches JavaFX before any proxy request.
        if (automaticImages && mode == BodyMode.HTML) loadImages();
    }

    public synchronized boolean automaticImages() { return automaticImages; }

    public synchronized void setAutomaticImages(boolean enabled) {
        if (disposed || automaticImages == enabled) return;
        automaticImages = enabled;
        if (!enabled) cancel(Slot.IMAGES);
        else if (mode == BodyMode.HTML) loadImages();
        publish();
    }

    public synchronized void loadImages() {
        if (!available() || selected == null || content == null || content.getDocument() == null
                || !content.getContent().isBlockedRemoteImages()
                || readerPhase != ReaderPhase.READY || running.containsKey(Slot.IMAGES)) return;
        loadReaderImages(selected);
        publish();
    }

    private void loadReaderImages(UUID id) {
        long request = ++imageRequest;
        long imageVersion = version;
        long readerRevision = revisions.get(Slot.READER);
        backend.images(content.getContent(), partial -> dispatcher.execute(() -> {
            synchronized (MailPresenter.this) {
                if (disposed || request != imageRequest || backend.session().version() != imageVersion
                        || !Objects.equals(selected, id) || revisions.get(Slot.READER) != readerRevision
                        || !running.containsKey(Slot.IMAGES)) return;
                content = partial;
                publish();
            }
        })).ifPresent(task -> bind(Slot.IMAGES, task, images -> {
            // Failure leaves the readable body intact; bind rejects stale sessions/selections.
            if (images.succeeded()) content = images.value();
        }));
    }

    public synchronized void retryReader() { if (selected != null) openMail(selected); }

    public synchronized void previousMail() { openAdjacent(-1); }

    public synchronized void nextMail() { openAdjacent(1); }

    private void openAdjacent(int offset) {
        if (available()) snapshot().adjacentMail(offset).ifPresent(this::openMail);
    }

    public synchronized void backToInbox() {
        if (!available()) return;
        if (requested == Route.READER) cancelAvatarRequests();
        cancel(Slot.READER); cancel(Slot.IMAGES); clearReader(); requested = Route.INBOX; publish();
    }

    public synchronized void showText() {
        if (available() && content != null) { cancel(Slot.IMAGES); mode = BodyMode.TEXT; publish(); }
    }

    public synchronized void showFormatted() {
        if (available() && content != null && content.getDocument() != null) {
            mode = BodyMode.HTML;
            if (automaticImages && content.getContent().isBlockedRemoteImages()) loadImages();
            publish();
        }
    }

    public synchronized void editDraft(ComposeDraft value) {
        if (!available() || !snapshot().compose().editable()) return;
        replaceDraft(value);
    }

    private void replaceDraft(ComposeDraft value) {
        if (!draft.equals(value)) { draft = Objects.requireNonNull(value); submissionId = UUID.randomUUID(); }
        sendPhase = SendPhase.EDITING; sendError = null; discardConfirmation = false;
        publish();
    }

    /**
     * Adds paths from the file picker or the drop target to the editable draft.
     * Repeated paths share a single card and the count limit applies to the whole selection.
     * @param paths the files selected by the user
     * @return whether the draft accepted the selection
     */
    public synchronized boolean addAttachments(List<Path> paths) {
        if (!available() || !snapshot().compose().editable()) return false;
        Set<Path> files = new LinkedHashSet<>(draft.attachments());
        paths.forEach(path -> files.add(path.toAbsolutePath().normalize()));
        if (files.size() > AppConstants.MAX_OUTGOING_ATTACHMENTS) {
            sendError = OperationError.from(new AttachmentException(ErrorCode.ATTACHMENT_COUNT_EXCEEDED));
            publish();
            return false;
        } else if (files.size() != draft.attachments().size()) {
            replaceDraft(draft.withAttachments(List.copyOf(files)));
        }
        return true;
    }

    public synchronized void removeAttachment(Path path) {
        if (!available() || !snapshot().compose().editable()) return;
        List<Path> files = new ArrayList<>(draft.attachments());
        if (files.remove(path)) replaceDraft(draft.withAttachments(files));
    }

    public synchronized void requestDiscard() {
        if (!available() || sendPhase == SendPhase.SENDING) return;
        discardConfirmation = !draft.isEmpty(); publish();
    }

    public synchronized void cancelDiscard() { discardConfirmation = false; publish(); }

    public synchronized void confirmDiscard() {
        if (!available() || !discardConfirmation || sendPhase == SendPhase.SENDING) return;
        resetDraft(); publish();
    }

    public synchronized void send() {
        if (!available() || !snapshot().compose().canSend()) return;
        sendPhase = SendPhase.SENDING; sendError = null; discardConfirmation = false;
        OperationHandle<SendResult> task = backend.send(submissionId, draft);
        publish();
        bind(Slot.SEND, task, result -> {
            if (!result.succeeded()) {
                sendError = result.error();
                ErrorCode code = sendError.code();
                sendPhase = code == ErrorCode.CANCELLED || code == ErrorCode.DELIVERY_UNKNOWN
                        || code == ErrorCode.LOCAL_SAVE_PENDING || code == null ? SendPhase.UNKNOWN : SendPhase.FAILED;
                return;
            }
            SendResult delivery = result.value();
            switch (delivery.getState()) {
                case RECORDED -> { resetDraft(); sendPhase = SendPhase.SENT; }
                case ACCEPTED -> {
                    sendPhase = SendPhase.ACCEPTED;
                    sendError = new OperationError(ErrorCode.LOCAL_SAVE_PENDING,
                            "El proveedor aceptó el correo; su guardado local está pendiente. No vuelvas a enviarlo.");
                }
                case UNKNOWN, SENDING, PENDING -> {
                    sendPhase = SendPhase.UNKNOWN;
                    sendError = new OperationError(ErrorCode.DELIVERY_UNKNOWN,
                            "No se pudo confirmar el envío. Comprueba el correo antes de volver a enviarlo.");
                }
                case FAILED -> {
                    sendPhase = SendPhase.FAILED;
                    // A confirmed rejection may be submitted again explicitly with a fresh identity.
                    submissionId = UUID.randomUUID();
                    sendError = new OperationError(delivery.getError(), "El proveedor rechazó el envío. Revisa el correo.");
                }
            }
        });
    }

    public synchronized CompletionStage<OperationResult<Void>> closeAsync() {
        disposed = true; cancelAll(); clearAccountData(); sessionBusy = false;
        CompletionStage<OperationResult<Void>> result = backend.closeAsync();
        version = backend.session().version(); publish();
        return result;
    }

    private boolean available() { synchronizeSession(); return !disposed && !sessionBusy && backend.session().hasSession(); }

    private void synchronizeSession() {
        if (version == backend.session().version()) return;
        cancelAll(); clearAccountData(); sessionBusy = false; sessionError = null;
        version = backend.session().version();
    }

    private String downloadStatus = "";

    /**
     * Starts one download for an attachment listed in the current reader and reports the final filename or failure.
     * @param file the attachment selected in the reader
     */
    public synchronized void download(MailAttachment file) {
        if (!available() || content == null || running.containsKey(Slot.DOWNLOAD)
                || !content.getContent().getAttachments().contains(file)) return;
        downloadStatus = "Descargando " + file.name() + "…";
        bind(Slot.DOWNLOAD, backend.download(selected, file), result ->
                downloadStatus = result.succeeded() ? "Guardado en Descargas como " + result.value()
                        : "No se pudo descargar el adjunto. Comprueba la conexión, el formato y el límite de 25 MiB.");
        publish();
    }

    private void resetDownload() {
        cancel(Slot.DOWNLOAD);
        downloadStatus = "";
    }

    private void clearReader() {
        resetDownload();
        if (selected != null) backend.readerClosed(selected);
        selected = null; header = null; content = null; readerError = null;
        readerPhase = ReaderPhase.EMPTY; mode = BodyMode.TEXT;
    }
    private void resetDraft() {
        draft = ComposeDraft.empty(); submissionId = UUID.randomUUID();
        sendPhase = SendPhase.EDITING; sendError = null; discardConfirmation = false;
    }
    private void clearAccountData() {
        folder = MailFolder.INBOX;
        resetSearch();
        clearAvatars();
        clearBimi();
        items = List.of(); cursor = null; hasMore = false; stale = false; inboxError = null;
        inboxBusy = false; logoutConfirmation = false; requested = Route.INBOX;
        clearReader(); resetDraft();
    }
    private void cancel(Slot slot) {
        revisions.merge(slot, 1L, Long::sum);
        OperationHandle<?> previous = running.remove(slot);
        if (previous != null) previous.cancel();
    }
    private void cancelAll() { for (Slot slot : Slot.values()) cancel(slot); }

    /** Rechecks the request slot and session version on the dispatcher because cancellation can race with a queued completion. */
    private <T> void bind(Slot slot, OperationHandle<T> task, Consumer<OperationResult<T>> accept) {
        cancel(slot);
        long revision = revisions.get(slot);
        running.put(slot, task);
        task.result().whenComplete((result, failure) -> dispatcher.execute(() -> {
            synchronized (MailPresenter.this) {
                if (disposed || revisions.get(slot) != revision) return;
                if (task.sessionVersion() != backend.session().version()) {
                    synchronizeSession(); publish(); return;
                }
                running.remove(slot);
                OperationResult<T> outcome = failure == null ? result : OperationResult.failure(
                        new OperationError(null, "No se pudo completar la operación."));
                accept.accept(outcome);
                publish();
            }
        }));
    }
}
