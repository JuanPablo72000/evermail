package com.juanpablo.evermail.ui;

import com.juanpablo.evermail.application.*;
import com.juanpablo.evermail.config.AppConstants;
import com.juanpablo.evermail.config.ImageSettings;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.navigation.NavigationRules.Route;
import com.juanpablo.evermail.presentation.*;
import com.juanpablo.evermail.presentation.MailViewState.*;
import com.juanpablo.evermail.util.HtmlMail;
import java.io.IOException;
import java.net.URI;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.control.skin.VirtualFlow;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;
import javafx.stage.*;

/**
 * Displays the mailbox, composer and reader from presenter state.
 * <p>The sidebar contains Inbox, Sent, Drafts and Settings. It displays the Google account photo when available and the initial otherwise.
 * <p>The reader supports previous and next navigation and individual attachment downloads. Reply, forward, delete and archive actions are absent.
 * @see com.juanpablo.evermail.presentation.MailPresenter
 */
public final class MailWindow {
    private final Stage stage;
    private final Runnable exit;
    private final Consumer<URI> browser;
    private final BorderPane root = new BorderPane();
    private View view;
    private final Label status = new Label();
    private FlowPane attachments;
    private Label downloadStatus;
    private Label sendStatus, readerStatus;
    private final BorderPane banner = new BorderPane();
    private final Button dismissBanner = new AnimatedButton();
    private final Button retry = new AnimatedButton(), authorize = new AnimatedButton(), cancelLogin = new AnimatedButton();
    private ListView<MailHeader> list;
    private SafeMailBody body;
    private final MailPresenter presenter;
    private final ImageSettings imageSettings;
    private MailViewState state;
    private Stage confirmation;
    private Stage settingsDialog;
    private boolean rendering, closing, suppressDialogClose;
    private long version = -1;
    private Route route;
    private List<MailHeader> displayed = List.of();
    private MailFolder displayedFolder;
    private String displayedQuery = "";
    private Map<String, AvatarPhoto> displayedAvatars = Map.of();
    private Map<UUID, SenderLogo> displayedLogos = Map.of();
    private final Set<MailCell> mailCells = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<String> pendingPhotos = new LinkedHashSet<>();
    private boolean logoScanScheduled;
    private String bannerKey = "", dismissedBannerKey;
    private boolean draftHadContent;
    private long viewRevision;
    private InboxPosition inboxPosition;
    private UUID selectedMail;

    private record InboxPosition(MailFolder folder, String query, String searchText, UUID selected,
                                 UUID firstVisible, double scroll, boolean cc, boolean bcc) { }

    public MailWindow(Stage stage, PresentationBackend backend, Consumer<URI> browser, Runnable exit,
                      ImageSettings imageSettings) {
        this.stage = stage; this.browser = browser; this.exit = exit;
        this.imageSettings = Objects.requireNonNull(imageSettings);
        root.getStylesheets().add(getClass().getResource("/com/juanpablo/evermail/css/Common.css").toExternalForm());
        root.getStyleClass().add("evermail-view");
        status.setWrapText(true); status.setMaxWidth(700);
        retry.setId("retryOperation"); retry.setText("Reintentar");
        authorize.setId("reauthorize"); authorize.setText("Volver a autorizar");
        cancelLogin.setId("cancelLogin"); cancelLogin.setText("Cancelar autorización");
        banner.getStyleClass().add("operation-banner");
        banner.setId("operationBanner");
        banner.setCenter(new FlowPane(12, 8, status, retry, authorize, cancelLogin));
        dismissBanner.setId("dismissBanner"); dismissBanner.setText("×");
        dismissBanner.setAccessibleText("Cerrar aviso de sesión");
        dismissBanner.setTooltip(new Tooltip("Cerrar aviso"));
        dismissBanner.getStyleClass().add("banner-close");
        banner.setRight(dismissBanner); root.setTop(banner);
        dismissBanner.setOnAction(e -> { dismissedBannerKey = bannerKey; visible(banner, false); });
        presenter = new MailPresenter(backend, Platform::runLater, this::render, imageSettings.automatic());
        cancelLogin.setOnAction(e -> presenter.cancelLogin());
        authorize.setOnAction(e -> { if (state.session().account() != null) presenter.login(state.session().account().getProvider()); });
        retry.setOnAction(e -> {
            if (route == Route.RECOVERY) presenter.start();
            else if (route == Route.READER) presenter.retryReader();
            else presenter.refreshInbox();
        });
        render(presenter.state());
        stage.setOnCloseRequest(event -> { event.consume(); close(); });
    }

    public Parent root() { return root; }
    public void start() { presenter.start(); }

    private View loadInbox() {
        View main = load("Main-Screen.fxml");
        sendStatus = new Label();
        sendStatus.setWrapText(true); sendStatus.setId("sendStatus");
        ((VBox)main.node("compose")).getChildren().add(1, sendStatus);
        @SuppressWarnings("unchecked") ListView<MailHeader> inbox = (ListView<MailHeader>) main.node("mailList");
        list = inbox;
        long revision = viewRevision;
        list.setCellFactory(v -> {
            MailCell cell = new MailCell(displayedEmail -> displayedAvatars.get(displayedEmail), email -> requestAvatar(email, revision),
                    id -> displayedLogos.get(id), id -> requestBimi(revision));
            mailCells.add(cell);
            return cell;
        });
        main.button("refreshButton").setOnAction(e -> presenter.refreshInbox());
        TextField search = (TextField) main.field("searchField");
        limitInput(search, AppConstants.MAX_SEARCH_CHARS);
        search.setOnAction(e -> presenter.searchInbox(search.getText()));
        main.button("searchButton").setOnAction(e -> presenter.searchInbox(search.getText()));
        search.textProperty().addListener((o, previous, current) -> {
            if (!rendering && view == main && (current == null || current.isBlank())) presenter.searchInbox("");
        });
        search.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) { search.clear(); e.consume(); }
        });
        main.button("loadMoreButton").setOnAction(e -> presenter.loadMore());
        main.button("sendButton").setOnAction(e -> presenter.send());
        main.button("discardButton").setOnAction(e -> presenter.requestDiscard());
        ComposeController.of(main.node("compose")).bindAttachments(presenter::addAttachments, presenter::removeAttachment);
        for (String field : List.of("toField","ccField","bccField","subjectField","messageField"))
            main.field(field).textProperty().addListener((o,a,b) -> {
                if (!rendering && view == main) presenter.editDraft(new ComposeDraft(main.field("toField").getText(),
                        main.field("ccField").getText(), main.field("bccField").getText(),
                        main.field("subjectField").getText(), main.field("messageField").getText(),
                        presenter.state().compose().draft().attachments()));
            });
        list.setOnMouseClicked(e -> { if (e.getClickCount() == 2) openSelected(); });
        list.setOnKeyPressed(e -> { if (e.getCode() == KeyCode.ENTER) { openSelected(); e.consume(); } });
        list.setAccessibleText("Bandeja de entrada. Abre un correo con doble clic o Enter.");
        limitInput(main.field("subjectField"), AppConstants.MAX_SUBJECT_CHARS);
        limitInput(main.field("messageField"), AppConstants.MAX_BODY_BYTES);
        for (String id : List.of("toField", "ccField", "bccField")) limitInput(main.field(id), 128_000);
        wireSidebar(main);
        return main;
    }

    private View loadReader() {
        View reader = load("Reader-Screen.fxml");
        readerStatus = new Label();
        readerStatus.setWrapText(true); readerStatus.setId("readerStatus");
        ((VBox)reader.node("reader")).getChildren().add(3, readerStatus);
        attachments = new FlowPane(8, 6);
        attachments.setId("attachments");
        downloadStatus = new Label();
        downloadStatus.setWrapText(true);
        VBox column = (VBox) reader.node("reader");
        column.getChildren().addAll(column.getChildren().indexOf(reader.node("bodyHost")), List.of(attachments, downloadStatus));
        body = new SafeMailBody(this::openLink, message -> { readerStatus.setText(message); visible(readerStatus,true); });
        ((StackPane)reader.node("bodyHost")).getChildren().setAll(body);
        reader.button("backButton").setOnAction(e -> presenter.backToInbox());
        reader.button("previousButton").setOnAction(e -> presenter.previousMail());
        reader.button("nextButton").setOnAction(e -> presenter.nextMail());
        reader.button("textButton").setOnAction(e -> presenter.showText());
        reader.button("formattedButton").setOnAction(e -> presenter.showFormatted());
        reader.button("loadImagesButton").setOnAction(e -> presenter.loadImages());
        wireSidebar(reader);
        return reader;
    }

    private void wireSidebar(View sidebar) {
        sidebar.button("logoutButton").setOnAction(e -> presenter.requestLogout());
        sidebar.button("inboxButton").setOnAction(e -> presenter.selectFolder(MailFolder.INBOX));
        sidebar.button("sentButton").setOnAction(e -> presenter.selectFolder(MailFolder.SENT));
        sidebar.button("draftsButton").setOnAction(e -> presenter.selectFolder(MailFolder.DRAFTS));
        sidebar.button("settingsButton").setOnAction(e -> showSettings());
    }
    private void openSelected() {
        MailHeader selected = list == null ? null : list.getSelectionModel().getSelectedItem();
        if (selected != null) presenter.openMail(selected.getId());
    }
    private View loadLogin() {
        View view = load("Login-Screen.fxml");
        view.button("googleButton").setOnAction(e -> presenter.login(OAuthProvider.GOOGLE));
        view.button("microsoftButton").setOnAction(e -> presenter.login(OAuthProvider.MICROSOFT));
        return view;
    }
    private static void limitInput(TextInputControl field, int maximum) {
        field.setTextFormatter(new TextFormatter<>(change -> change.getControlNewText().length() <= maximum ? change : null));
    }
    private void render(MailViewState next) {
        if (closing) return;
        MailViewState previous = state;
        rendering = true;
        try {
            state = next;
            if (version != next.session().version()) {
                releaseView(false);
                BimiThumbnail.clear();
                inboxPosition = null; selectedMail = null; draftHadContent = false;
                dismissConfirmation(); dismissSettings(); version = next.session().version();
            }
            boolean privateView = next.session().hasSession();
            boolean newView = route != next.route();
            if (newView) showView(next.route());
            boolean authenticating = next.session().phase() == SessionSnapshot.Phase.AUTHENTICATING;
            visible(cancelLogin, authenticating);
            visible(authorize, privateView && !next.sessionBusy() && (next.session().phase() == SessionSnapshot.Phase.REAUTH_REQUIRED
                    || next.avatarPermissionRequired()));
            boolean failure = route == Route.RECOVERY || route == Route.READER && next.reader().error() != null
                    || route == Route.INBOX && next.inbox().error() != null;
            visible(retry, failure && !next.sessionBusy() && !next.inbox().loading());
            String message = next.sessionError() != null ? next.sessionError().message()
                    : authenticating ? "Autoriza el acceso en tu navegador. Puedes cancelar aquí."
                    : next.session().phase() == SessionSnapshot.Phase.REAUTH_REQUIRED ? "La cuenta necesita autorización. Puedes consultar la copia local."
                    : next.session().phase() == SessionSnapshot.Phase.OFFLINE ? "Sesión local disponible. Actualiza la bandeja para intentar conectar."
                    : next.avatarPermissionRequired() ? "Para mostrar las fotos disponibles, vuelve a autorizar el acceso a tus contactos de Google."
                    : route == Route.RECOVERY ? "No se pudo iniciar Evermail. Revisa el almacenamiento local y vuelve a intentar."
                    : "";
            if (next.sessionError() == null) {
                if (route == Route.INBOX && next.inbox().error() != null) message = next.inbox().error().message()
                        + (next.inbox().searching() ? "" : " Se conserva la copia local.");
                if (route == Route.READER && next.reader().error() != null) message = next.reader().error().message();
            }
            status.setText(message);
            String key = next.session().version() + ":" + next.session().phase() + ":" + message
                    + ":" + retry.isVisible() + authorize.isVisible() + cancelLogin.isVisible();
            if (!key.equals(bannerKey)) dismissedBannerKey = null;
            bannerKey = key;
            visible(banner, !key.equals(dismissedBannerKey)
                    && (!message.isEmpty() || retry.isVisible() || authorize.isVisible() || cancelLogin.isVisible()));
            switch (route) {
                case LOGIN -> {
                    view.button("googleButton").setDisable(next.sessionBusy());
                    view.button("microsoftButton").setDisable(next.sessionBusy());
                }
                case INBOX, READER -> {
                    updateAvatars(next);
                    renderSidebar();
                    if (route == Route.INBOX) {
                        if (newView || !previous.inbox().equals(next.inbox())) {
                            renderInbox(next.inbox());
                            restoreInboxPosition();
                            requestBimi(viewRevision);
                        }
                        if (newView || !previous.compose().equals(next.compose())) renderCompose(next.compose());
                    } else renderReader(next.reader());
                }
                default -> {
                    view.label("loadingMessage").setText(route == Route.RECOVERY ? "No se pudo iniciar Evermail"
                            : next.session().phase() == SessionSnapshot.Phase.LOGGING_OUT ? "Cerrando sesión…" : "Iniciando tu experiencia de Correo");
                    view.label("loadingDetail").setText(route == Route.RECOVERY ? "Puedes reintentar sin borrar tus datos."
                            : "Preparando el almacenamiento y la sesión…");
                    ((ProgressBar)view.node("loadingProgress")).setProgress(route == Route.RECOVERY ? 0 : -1);
                }
            }
            if (!next.logoutConfirmation() && !next.compose().discardConfirmation()) dismissConfirmation();
            if (next.logoutConfirmation() || next.compose().discardConfirmation()) {
                long expected = version;
                Platform.runLater(() -> { if (!closing && version == expected && confirmation == null) confirmIfRequested(); });
            }
        } finally { rendering = false; }
    }

    private void updateAvatars(MailViewState next) {
        var oldPhotos = displayedAvatars;
        var oldLogos = displayedLogos;
        displayedAvatars = next.avatars();
        displayedLogos = next.brandLogos();
        if (oldPhotos.equals(displayedAvatars) && oldLogos.equals(displayedLogos)) return;
        for (MailCell cell : mailCells) {
            MailHeader mail = cell.getItem();
            if (mail == null || cell.isEmpty()) continue;
            String address = AvatarPhoto.address(mail.getSenderEmail());
            if (oldPhotos.get(address) != displayedAvatars.get(address)
                    || oldLogos.get(mail.getId()) != displayedLogos.get(mail.getId())) cell.refreshAvatar();
        }
    }

    private void showView(Route next) {
        releaseView(true);
        route = next;
        view = switch (route) {
            case LOGIN -> loadLogin();
            case INBOX -> loadInbox();
            case READER -> loadReader();
            default -> load("Loading-Screen.fxml");
        };
        root.setCenter(view.root);
    }

    private void renderSidebar() {
        Account account = state.session().account();
        String name = account.getDisplayName() == null || account.getDisplayName().isBlank() ? account.getEmail() : account.getDisplayName();
        view.label("accountName").setText(name); view.label("accountEmail").setText(account.getEmail());
        String address = AvatarPhoto.address(account.getEmail());
        AvatarPhoto profile = displayedAvatars.get(address);
        AvatarImage.showAccount(view.label("accountAvatar"), name, profile);
        if (profile == null && account.getProvider() == OAuthProvider.GOOGLE && !state.sessionBusy())
            requestAvatar(address, viewRevision);
        for (MailFolder folder : MailFolder.values()) {
            String id = switch (folder) { case INBOX -> "inboxButton"; case SENT -> "sentButton"; case DRAFTS -> "draftsButton"; };
            view.button(id).pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("selected"), state.inbox().folder() == folder);
            view.button(id).setDisable(state.sessionBusy());
        }
    }

    private void renderInbox(Inbox inbox) {
        View main = view;
        main.field("fromField").setText(state.session().account().getEmail());
        main.label("folderTitle").setText(inbox.folder().title());
        if (displayedFolder != inbox.folder() || !displayedQuery.equals(inbox.query())) {
            displayedFolder = inbox.folder(); displayedQuery = inbox.query();
            TextInputControl field = main.field("searchField");
            if (!field.getText().equals(displayedQuery)) field.setText(displayedQuery);
        }
        list.setAccessibleText(inbox.folder().title() + ". Abre un correo con doble clic o Enter.");
        if (!displayed.equals(inbox.items())) {
            UUID selected = list.getSelectionModel().getSelectedItem() == null ? null : list.getSelectionModel().getSelectedItem().getId();
            displayed = inbox.items(); list.getItems().setAll(displayed);
            if (selected != null) displayed.stream().filter(m -> m.getId().equals(selected)).findFirst().ifPresent(m -> list.getSelectionModel().select(m));
        }
        main.label("mailCount").setText(inbox.items().size() + (inbox.searching() ? " Resultados" : " Correos Cargados"));
        String searchStatus = inbox.loading() ? "Buscando correos…" : inbox.error() != null ? "Búsqueda pendiente"
                : inbox.stale() ? "Resultados en la copia local" : "Resultados del proveedor";
        main.label("updatedAt").setText(inbox.searching()
                ? searchStatus + (inbox.searchLimited() && !inbox.loading() ? " · Primeros 50 resultados" : "")
                : inbox.loading() ? "Actualizando…" : inbox.stale() ? "Copia local; actualización pendiente" : "Bandeja disponible");
        main.button("refreshButton").setDisable(inbox.loading());
        visible(main.button("loadMoreButton"), !inbox.searching());
        main.button("loadMoreButton").setDisable(!inbox.canLoadMore());
        ((Label)list.getPlaceholder()).setText(inbox.searching()
                ? inbox.loading() ? "Buscando correos…" : inbox.error() != null ? "No se pudo completar la búsqueda" : "No hay coincidencias"
                : inbox.loading() ? "Cargando correos…" : inbox.error() != null ? "No se pudo cargar la bandeja" : "No hay correos para mostrar");
    }
    private void renderCompose(Compose compose) {
        View main = view;
        ComposeDraft draft = compose.draft();
        if (draft.isEmpty() && draftHadContent && compose.phase() == SendPhase.SENT) resetRecipients();
        draftHadContent = !draft.isEmpty();
        String[] names = {"toField","ccField","bccField","subjectField","messageField"};
        String[] values = {draft.to(),draft.cc(),draft.bcc(),draft.subject(),draft.message()};
        for (int i=0;i<names.length;i++) {
            TextInputControl field = main.field(names[i]);
            if (!field.getText().equals(values[i])) field.setText(values[i]);
            field.setEditable(compose.editable());
        }
        main.button("sendButton").setDisable(!compose.canSend());
        ComposeController.of(main.node("compose")).renderAttachments(draft.attachments(), compose.editable());
        main.button("discardButton").setDisable(compose.phase() == SendPhase.SENDING || compose.draft().isEmpty());
        String message = compose.error() != null ? compose.error().message() : switch (compose.phase()) {
            case SENDING -> "Enviando… No cierres la aplicación hasta conocer el resultado.";
            case SENT -> "El proveedor aceptó el correo y se guardó localmente.";
            default -> "";
        };
        sendStatus.setText(message); visible(sendStatus,!message.isEmpty());
    }
    private void resetRecipients() {
        if (route == Route.INBOX) ComposeController.of(view.node("compose")).reset();
    }
    private void renderReader(Reader data) {
        View reader = view;
        reader.button("previousButton").setDisable(!state.canReadPrevious());
        reader.button("nextButton").setDisable(!state.canReadNext());
        if (data.mailId() != null) selectedMail = data.mailId();
        MailHeader header = data.header();
        reader.label("readerSubject").setText(header == null ? "Cargando correo…" : "Asunto: " + header.getSubject());
        reader.label("senderName").setText(header == null ? "" : Objects.toString(header.getSenderName(),header.getSenderEmail()));
        reader.label("senderEmail").setText(header == null ? "" : header.getSenderEmail());
        AvatarImage.show(reader.label("senderAvatar"), header == null ? null : reader.label("senderName").getText(),
                header == null ? null : displayedAvatars.get(AvatarPhoto.address(header.getSenderEmail())));
        if (header != null) requestAvatar(header.getSenderEmail(), viewRevision);
        reader.label("sentAt").setText(header == null || header.getOccurredAt() == null ? "" : DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(ZoneId.systemDefault()).format(header.getOccurredAt()));
        reader.label("recipients").setText(data.content() == null ? "" : "Para: " + data.content().getContent().getRecipients().stream().map(Recipient::getEmail).collect(java.util.stream.Collectors.joining(", ")));
        List<MailAttachment> files = data.content() == null ? List.of() : data.content().getContent().getAttachments();
        if (!files.equals(attachments.getUserData())) {
            attachments.setUserData(files);
            attachments.getChildren().clear();
            for (MailAttachment file : files) {
                Button button = new Button("Descargar " + file.name());
                button.setMnemonicParsing(false);
                button.setMaxWidth(310);
                button.setTooltip(new Tooltip(file.name() + " · Guardar en Descargas"));
                button.getStyleClass().add("outline");
                button.setOnAction(event -> presenter.download(file));
                attachments.getChildren().add(button);
            }
        }
        visible(attachments, !files.isEmpty());
        attachments.setDisable(data.downloading());
        downloadStatus.setText(data.downloadStatus());
        visible(downloadStatus, !data.downloadStatus().isEmpty());
        reader.button("formattedButton").setDisable(!data.hasHtml());
        reader.button("textButton").setDisable(data.content() == null);
        visible(reader.button("loadImagesButton"), data.hasHtml() && data.content().getContent().isBlockedRemoteImages()
                && !data.imagesLoading());
        reader.button("loadImagesButton").setDisable(data.imagesLoading());
        String message = data.error() != null ? data.error().message()
                : data.phase() == ReaderPhase.HEADER_LOADING ? "Cargando encabezado…"
                : data.phase() == ReaderPhase.CONTENT_LOADING ? "Cargando contenido…"
                : data.imagesLoading() ? "Cargando imágenes… Ya puedes leer el correo."
                : data.content() != null && data.mode() == BodyMode.HTML && data.content().isProxyDenied()
                ? "El proxy rechazó el acceso a las imágenes externas. El correo sigue disponible."
                : data.content() != null && data.content().getContent().isBlockedRemoteImages()
                ? presenter.automaticImages() ? "Algunas imágenes externas no están disponibles."
                : "La descarga automática está desactivada. Puedes cargar las imágenes de este correo." : "";
        readerStatus.setText(message); visible(readerStatus,!message.isEmpty());
        body.show(data.content(),data.mode());
    }

    private void releaseView(boolean rememberInbox) {
        View previous = view;
        if (previous == null) return;
        if (route == Route.INBOX && rememberInbox) rememberInboxPosition();
        view = null;
        viewRevision++;
        root.setCenter(null);
        if (list != null || body != null) {
            previous.label("accountName").setText("");
            previous.label("accountEmail").setText("");
            AvatarImage.showAccount(previous.label("accountAvatar"), null, null);
        }
        if (list != null) {
            list.getSelectionModel().clearSelection();
            list.getItems().clear();
            for (String id : List.of("fromField","toField","ccField","bccField","subjectField","messageField","searchField"))
                previous.field(id).clear();
            list.setSkin(null);
            mailCells.clear();
            list = null; sendStatus = null;
            displayed = List.of(); displayedFolder = null; displayedQuery = "";
        }
        if (body != null) {
            body.clear();
            attachments.getChildren().clear();
            attachments.setUserData(null);
            downloadStatus.setText("");
            AvatarImage.show(previous.label("senderAvatar"), null, null);
            for (String id : List.of("readerSubject","senderName","senderEmail","sentAt","recipients"))
                previous.label(id).setText("");
            body = null; readerStatus = null; attachments = null; downloadStatus = null;
        }
        if (previous.root instanceof ScrollPane scroll) {
            scroll.setContent(null);
            scroll.setSkin(null);
        }
        displayedAvatars = Map.of();
        displayedLogos = Map.of();
        pendingPhotos.clear();
        logoScanScheduled = false;
        route = null;
    }

    private void rememberInboxPosition() {
        MailHeader selected = list.getSelectionModel().getSelectedItem();
        selectedMail = selected == null ? null : selected.getId();
        UUID firstVisible = null;
        if (list.lookup(".virtual-flow") instanceof VirtualFlow<?> flow
                && flow.getFirstVisibleCell() instanceof ListCell<?> cell && cell.getItem() instanceof MailHeader mail)
            firstVisible = mail.getId();
        var recipients = ComposeController.of(view.node("compose"));
        inboxPosition = new InboxPosition(displayedFolder, displayedQuery, view.field("searchField").getText(),
                selectedMail, firstVisible, ((ScrollPane)view.root).getVvalue(), recipients.ccExpanded(), recipients.bccExpanded());
    }

    private void restoreInboxPosition() {
        InboxPosition saved = inboxPosition;
        if (saved == null) return;
        inboxPosition = null;
        ComposeController.of(view.node("compose")).expand(saved.cc(), saved.bcc());
        ((ScrollPane)view.root).setVvalue(saved.scroll());
        if (saved.folder() != displayedFolder || !saved.query().equals(displayedQuery)) return;
        view.field("searchField").setText(saved.searchText());
        int anchor = -1;
        for (int index = 0; index < displayed.size(); index++) {
            UUID id = displayed.get(index).getId();
            if (id.equals(selectedMail)) {
                list.getSelectionModel().select(index);
                if (!id.equals(saved.selected())) { list.scrollTo(index); return; }
            }
            if (id.equals(saved.firstVisible())) anchor = index;
        }
        if (anchor >= 0) list.scrollTo(anchor);
    }

    private void requestAvatar(String email, long expectedView) {
        if (closing || expectedView != viewRevision) return;
        boolean schedule = pendingPhotos.isEmpty();
        pendingPhotos.add(email);
        if (!schedule) return;
        Platform.runLater(() -> {
            if (closing || viewRevision != expectedView) return;
            var batch = new ArrayList<>(pendingPhotos);
            pendingPhotos.clear();
            batch.forEach(presenter::requestAvatar);
        });
    }

    private void requestBimi(long expectedView) {
        if (closing || logoScanScheduled || expectedView != viewRevision
                || route != Route.INBOX || state.inbox().folder() != MailFolder.INBOX
                || state.session().phase() != SessionSnapshot.Phase.READY
                || state.session().account().getProvider() != OAuthProvider.GOOGLE) return;
        logoScanScheduled = true;
        Platform.runLater(() -> {
            if (closing || viewRevision != expectedView) return;
            logoScanScheduled = false;
            if (!(list.lookup(".virtual-flow") instanceof VirtualFlow<?> flow)) return;
            var first = flow.getFirstVisibleCell();
            var last = flow.getLastVisibleCell();
            if (first == null || last == null) return;
            int start = Math.max(0, first.getIndex());
            int end = Math.min(list.getItems().size(), Math.min(last.getIndex() + 5, start + 24));
            if (start < end) presenter.requestBimi(list.getItems().subList(start, end).stream().map(MailHeader::getId).toList());
        });
    }

    private void confirmIfRequested() {
        if (state.logoutConfirmation()) {
            View view = load("Logout-Dialog.fxml");
            Stage dialog = dialog("Cerrar sesión",view.root,570,550,true);
            view.button("cancelButton").setOnAction(e -> { dismissConfirmation(); presenter.cancelLogout(); });
            view.button("cancelButton").setCancelButton(true);
            view.button("cancelButton").requestFocus();
            view.button("confirmLogoutButton").setOnAction(e -> { dismissConfirmation(); presenter.confirmLogout(); });
            dialog.setOnCloseRequest(e -> { e.consume(); dismissConfirmation(); presenter.cancelLogout(); });
        } else if (state.compose().discardConfirmation()) {
            View view = load("Discard-Dialog.fxml");
            if (state.compose().phase() == SendPhase.UNKNOWN || state.compose().phase() == SendPhase.ACCEPTED) {
                view.label("discardMessage").setText("El correo puede haber sido aceptado. Descartar el texto no cancela ni revierte el envío.");
            }
            Button cancel = view.button("cancelDiscard"), accept = view.button("confirmDiscard");
            Stage dialog = dialog("Descartar correo",view.root,420,-1,true);
            cancel.setOnAction(e -> { dismissConfirmation(); presenter.cancelDiscard(); });
            cancel.setCancelButton(true);
            cancel.requestFocus();
            accept.setOnAction(e -> { dismissConfirmation(); presenter.confirmDiscard(); resetRecipients(); });
            dialog.setOnCloseRequest(e -> { e.consume(); dismissConfirmation(); presenter.cancelDiscard(); });
        }
    }
    private void showSettings() {
        if (closing || !state.session().hasSession()) return;
        if (settingsDialog != null) { settingsDialog.toFront(); return; }
        View view = load("Settings-Dialog.fxml");
        CheckBox automatic = (CheckBox) view.node("automaticImagesCheckBox");
        automatic.setSelected(imageSettings.automatic());
        automatic.setOnAction(event -> {
            try {
                imageSettings.save(automatic.isSelected());
                presenter.setAutomaticImages(imageSettings.automatic());
                view.label("settingsStatus").setText(imageSettings.automatic()
                        ? "Guardado. Las imágenes se descargarán automáticamente."
                        : "Guardado. Las nuevas descargas requerirán tu autorización; las imágenes ya cargadas se conservan.");
            } catch (IOException failure) {
                automatic.setSelected(imageSettings.automatic());
                view.label("settingsStatus").setText("No se pudo guardar el cambio. Se conserva la configuración anterior.");
            }
            if (settingsDialog != null) settingsDialog.sizeToScene();
        });
        settingsDialog = dialog("Configuración", view.root, 480, -1, true, false);
        settingsDialog.setOnHidden(event -> settingsDialog = null);
        view.button("closeSettingsButton").setCancelButton(true);
        view.button("closeSettingsButton").setOnAction(event -> dismissSettings());
    }

    private void dismissSettings() {
        if (settingsDialog != null) { settingsDialog.close(); settingsDialog = null; }
    }

    private Stage dialog(String title, Parent content, double width, double height, boolean transparent) {
        return dialog(title, content, width, height, transparent, true);
    }

    private Stage dialog(String title, Parent content, double width, double height, boolean transparent, boolean isConfirmation) {
        Stage dialog = new Stage(); dialog.initOwner(stage); dialog.initModality(Modality.WINDOW_MODAL);
        WindowAppearance.install(dialog);
        if (transparent) { dialog.initStyle(StageStyle.TRANSPARENT); dialog.setResizable(false); }
        dialog.setTitle(title); dialog.setMinWidth(360); dialog.setMinHeight(height < 0 ? 0 : 220);
        var screens = Screen.getScreensForRectangle(stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight());
        var bounds = (screens.isEmpty() ? Screen.getPrimary() : screens.getFirst()).getVisualBounds();
        Scene scene = new Scene(content,Math.min(width, bounds.getWidth() - 40),Math.min(height, bounds.getHeight() - 90));
        if (transparent) scene.setFill(javafx.scene.paint.Color.TRANSPARENT);
        scene.getStylesheets().add(root.getStylesheets().getFirst());
        dialog.setScene(scene);
        if (isConfirmation) confirmation = dialog;
        dialog.setOnHidden(e -> {
            if (!isConfirmation) return;
            if (suppressDialogClose || closing) return;
            confirmation = null;
            if (state.logoutConfirmation()) presenter.cancelLogout();
            else if (state.compose().discardConfirmation()) presenter.cancelDiscard();
        });
        dialog.show();
        if (transparent) {
            double centerX = stage.isShowing() ? stage.getX() + stage.getWidth() / 2 : bounds.getMinX() + bounds.getWidth() / 2;
            double centerY = stage.isShowing() ? stage.getY() + stage.getHeight() / 2 : bounds.getMinY() + bounds.getHeight() / 2;
            dialog.setX(Math.max(bounds.getMinX(), Math.min(centerX - dialog.getWidth() / 2, bounds.getMaxX() - dialog.getWidth())));
            dialog.setY(Math.max(bounds.getMinY(), Math.min(centerY - dialog.getHeight() / 2, bounds.getMaxY() - dialog.getHeight())));
        }
        return dialog;
    }
    private void dismissConfirmation() {
        if (confirmation == null) return;
        suppressDialogClose = true;
        try { confirmation.close(); confirmation = null; } finally { suppressDialogClose = false; }
    }

    private void openLink(URI uri) {
        if (!HtmlMail.safeLink(uri.toString()) || closing || route != Route.READER) return;
        try { browser.accept(uri); }
        catch (RuntimeException failure) { readerStatus.setText("No se pudo abrir el enlace en el navegador."); visible(readerStatus,true); }
    }

    public CompletionStage<OperationResult<Void>> close() {
        if (closing) return presenter.closeAsync();
        closing = true; dismissConfirmation(); dismissSettings();
        releaseView(false); inboxPosition = null; selectedMail = null;
        showView(Route.LOADING); banner.setDisable(true);
        view.label("loadingMessage").setText("Cerrando Evermail…");
        view.label("loadingDetail").setText("Esperando a que terminen las operaciones y se liberen los recursos.");
        CompletionStage<OperationResult<Void>> result = presenter.closeAsync();
        state = null;
        result.whenComplete((outcome,failure) -> Platform.runLater(() -> {
            if (failure == null && outcome.succeeded()) finishClose();
            else {
                status.setText("No se pudieron cerrar todos los recursos correctamente. La sesión visible se ha limpiado.");
                banner.setDisable(false); visible(banner,true); visible(authorize,false); visible(cancelLogin,false);
                visible(retry,true); retry.setText("Salir"); retry.setOnAction(e -> finishClose());
            }
        }));
        return result;
    }
    private void finishClose() {
        releaseView(false);
        BimiThumbnail.clear();
        stage.setOnCloseRequest(null);
        stage.close();
        exit.run();
    }
    static String initial(String name) { return name == null || name.isBlank() ? "?" : name.substring(0,name.offsetByCodePoints(0,1)).toUpperCase(Locale.ROOT); }
    private static void visible(Node node, boolean visible) { node.setVisible(visible); node.setManaged(visible); }
    private static View load(String resource) {
        try { return new View(FXMLLoader.load(MailWindow.class.getResource("/com/juanpablo/evermail/fxml/"+resource))); }
        catch (IOException e) { throw new java.io.UncheckedIOException("No se pudo cargar la interfaz",e); }
    }
    private record View(Parent root) {
        Node node(String id) {
            Parent content = root instanceof ScrollPane scroll ? (Parent)scroll.getContent() : root;
            return Objects.requireNonNull(content.lookup("#"+id),id);
        }
        Button button(String id) { return (Button)node(id); }
        Label label(String id) { return (Label)node(id); }
        TextInputControl field(String id) { return (TextInputControl)node(id); }
    }
}
