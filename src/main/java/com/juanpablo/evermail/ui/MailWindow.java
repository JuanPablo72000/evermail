package com.juanpablo.evermail.ui;

import com.juanpablo.evermail.application.*;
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
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;
import javafx.stage.*;

/** JavaFX boundary: state and user actions only; services and credentials remain behind the presenter. */
public final class MailWindow {
    private final Stage stage;
    private final Runnable exit;
    private final Consumer<URI> browser;
    private final BorderPane root = new BorderPane();
    private final View login = load("Login-Screen.fxml"), loading = load("Loading-Screen.fxml"),
            main = load("Main-Screen.fxml"), reader = load("Reader-Screen.fxml");
    private final Label status = new Label(), sendStatus = new Label(), readerStatus = new Label();
    private final BorderPane banner = new BorderPane();
    private final Button dismissBanner = new AnimatedButton();
    private final Button retry = new AnimatedButton(), authorize = new AnimatedButton(), cancelLogin = new AnimatedButton();
    private final ListView<MailHeader> list;
    private final SafeMailBody body;
    private final MailPresenter presenter;
    private final ImageSettings imageSettings;
    private MailViewState state;
    private Stage confirmation;
    private Stage settingsDialog;
    private boolean rendering, closing, suppressDialogClose;
    private long version = -1;
    private Route route;
    private List<MailHeader> displayed = List.of();
    private Map<String, AvatarPhoto> displayedAvatars = Map.of();
    private String bannerKey = "", dismissedBannerKey;
    private boolean draftHadContent;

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
        sendStatus.setWrapText(true); sendStatus.setId("sendStatus");
        readerStatus.setWrapText(true); readerStatus.setId("readerStatus");
        ((VBox)main.node("compose")).getChildren().add(1, sendStatus);
        ((VBox)reader.node("reader")).getChildren().add(3, readerStatus);
        body = new SafeMailBody(this::openLink, message -> { readerStatus.setText(message); visible(readerStatus,true); });
        ((StackPane)reader.node("bodyHost")).getChildren().setAll(body);
        @SuppressWarnings("unchecked") ListView<MailHeader> inbox = (ListView<MailHeader>) main.node("mailList");
        list = inbox; list.setCellFactory(v -> new MailCell(email -> displayedAvatars.get(email), this::requestAvatar));
        presenter = new MailPresenter(backend, Platform::runLater, this::render, imageSettings.automatic());
        wire();
        wipePrivateViews();
        render(presenter.state());
        stage.setOnCloseRequest(event -> { event.consume(); close(); });
    }

    public Parent root() { return root; }
    public void start() { presenter.start(); }

    private void wire() {
        login.button("googleButton").setOnAction(e -> presenter.login(OAuthProvider.GOOGLE));
        login.button("microsoftButton").setOnAction(e -> presenter.login(OAuthProvider.MICROSOFT));
        cancelLogin.setOnAction(e -> presenter.cancelLogin());
        authorize.setOnAction(e -> { if (state.session().account() != null) presenter.login(state.session().account().getProvider()); });
        retry.setOnAction(e -> {
            if (route == Route.RECOVERY) presenter.start();
            else if (route == Route.READER) presenter.retryReader();
            else presenter.refreshInbox();
        });
        main.button("refreshButton").setOnAction(e -> presenter.refreshInbox());
        main.button("loadMoreButton").setOnAction(e -> presenter.loadMore());
        main.button("sendButton").setOnAction(e -> presenter.send());
        main.button("discardButton").setOnAction(e -> presenter.requestDiscard());
        for (String field : List.of("toField","ccField","bccField","subjectField","messageField"))
            main.field(field).textProperty().addListener((o,a,b) -> {
                if (!rendering && !closing) presenter.editDraft(new ComposeDraft(main.field("toField").getText(),
                        main.field("ccField").getText(), main.field("bccField").getText(),
                        main.field("subjectField").getText(), main.field("messageField").getText()));
            });
        list.setOnMouseClicked(e -> { if (e.getClickCount() == 2) openSelected(); });
        list.setOnKeyPressed(e -> { if (e.getCode() == KeyCode.ENTER) { openSelected(); e.consume(); } });
        list.setAccessibleText("Bandeja de entrada. Abre un correo con doble clic o Enter.");
        reader.button("backButton").setOnAction(e -> presenter.backToInbox());
        reader.button("previousButton").setOnAction(e -> presenter.previousMail());
        reader.button("nextButton").setOnAction(e -> presenter.nextMail());
        reader.button("textButton").setOnAction(e -> presenter.showText());
        reader.button("formattedButton").setOnAction(e -> presenter.showFormatted());
        reader.button("loadImagesButton").setOnAction(e -> presenter.loadImages());
        limitInput(main.field("subjectField"), com.juanpablo.evermail.config.AppConstants.MAX_SUBJECT_CHARS);
        limitInput(main.field("messageField"), com.juanpablo.evermail.config.AppConstants.MAX_BODY_BYTES);
        for (String id : List.of("toField", "ccField", "bccField")) limitInput(main.field(id), 128_000);
        for (View view : List.of(main,reader)) {
            view.button("logoutButton").setOnAction(e -> presenter.requestLogout());
            view.button("inboxButton").setOnAction(e -> presenter.selectFolder(MailFolder.INBOX));
            view.button("sentButton").setOnAction(e -> presenter.selectFolder(MailFolder.SENT));
            view.button("draftsButton").setOnAction(e -> presenter.selectFolder(MailFolder.DRAFTS));
            view.button("settingsButton").setOnAction(e -> showSettings());
            future(view.node("calendarButton"));
        }
        for (String id : List.of("replyButton","forwardButton","deleteButton","archiveButton")) future(reader.node(id));
        future(main.node("searchField"));
    }
    private void openSelected() {
        MailHeader selected = list.getSelectionModel().getSelectedItem();
        if (selected != null) presenter.openMail(selected.getId());
    }
    private static void limitInput(TextInputControl field, int maximum) {
        field.setTextFormatter(new TextFormatter<>(change -> change.getControlNewText().length() <= maximum ? change : null));
    }
    private static void future(Node control) {
        control.setDisable(true);
        if (control instanceof Control c) c.setTooltip(new Tooltip("Disponible en una versión futura"));
    }

    private void render(MailViewState next) {
        if (closing) return;
        rendering = true;
        try {
            state = next;
            if (version != next.session().version()) { wipePrivateViews(); dismissConfirmation(); dismissSettings(); version = next.session().version(); }
            boolean privateView = next.session().hasSession();
            if (!privateView) wipePrivateViews();
            if (route != next.route()) {
                if (next.route() != Route.READER) body.clear();
                route = next.route();
                root.setCenter(switch (route) {
                    case LOGIN -> login.root;
                    case INBOX -> main.root;
                    case READER -> reader.root;
                    default -> loading.root;
                });
            }
            login.button("googleButton").setDisable(next.sessionBusy());
            login.button("microsoftButton").setDisable(next.sessionBusy());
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
                if (route == Route.INBOX && next.inbox().error() != null) message = next.inbox().error().message() + " Se conserva la copia local.";
                if (route == Route.READER && next.reader().error() != null) message = next.reader().error().message();
            }
            status.setText(message);
            String key = next.session().version() + ":" + next.session().phase() + ":" + message
                    + ":" + retry.isVisible() + authorize.isVisible() + cancelLogin.isVisible();
            if (!key.equals(bannerKey)) dismissedBannerKey = null;
            bannerKey = key;
            visible(banner, !key.equals(dismissedBannerKey)
                    && (!message.isEmpty() || retry.isVisible() || authorize.isVisible() || cancelLogin.isVisible()));
            loading.label("loadingMessage").setText(route == Route.RECOVERY ? "No se pudo iniciar Evermail"
                    : next.session().phase() == SessionSnapshot.Phase.LOGGING_OUT ? "Cerrando sesión…" : "Iniciando tu experiencia de Correo");
            loading.label("loadingDetail").setText(route == Route.RECOVERY ? "Puedes reintentar sin borrar tus datos." : "Preparando el almacenamiento y la sesión…");
            ((ProgressBar)loading.node("loadingProgress")).setProgress(route == Route.RECOVERY ? 0 : -1);
            if (privateView) {
                if (!displayedAvatars.equals(next.avatars())) { displayedAvatars = next.avatars(); list.refresh(); }
                renderAccount(next.session().account()); renderInbox(next.inbox()); renderCompose(next.compose()); renderReader(next.reader());
            }
            if (!next.logoutConfirmation() && !next.compose().discardConfirmation()) dismissConfirmation();
            if (next.logoutConfirmation() || next.compose().discardConfirmation()) {
                long expected = version;
                Platform.runLater(() -> { if (!closing && version == expected && confirmation == null) confirmIfRequested(); });
            }
        } finally { rendering = false; }
    }

    private void renderAccount(Account account) {
        String name = account.getDisplayName() == null || account.getDisplayName().isBlank() ? account.getEmail() : account.getDisplayName();
        for (View view : List.of(main,reader)) {
            view.label("accountName").setText(name); view.label("accountEmail").setText(account.getEmail());
            view.label("accountAvatar").setText(initial(name));
        }
        main.field("fromField").setText(account.getEmail());
    }
    private void renderInbox(Inbox inbox) {
        main.label("folderTitle").setText(inbox.folder().title());
        list.setAccessibleText(inbox.folder().title() + ". Abre un correo con doble clic o Enter.");
        for (View view : List.of(main, reader)) {
            for (MailFolder folder : MailFolder.values()) {
                String id = switch (folder) { case INBOX -> "inboxButton"; case SENT -> "sentButton"; case DRAFTS -> "draftsButton"; };
                view.button(id).pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("selected"), inbox.folder() == folder);
                view.button(id).setDisable(state.sessionBusy());
            }
        }
        if (!displayed.equals(inbox.items())) {
            UUID selected = list.getSelectionModel().getSelectedItem() == null ? null : list.getSelectionModel().getSelectedItem().getId();
            displayed = inbox.items(); list.getItems().setAll(displayed);
            if (selected != null) displayed.stream().filter(m -> m.getId().equals(selected)).findFirst().ifPresent(m -> list.getSelectionModel().select(m));
        }
        main.label("mailCount").setText(inbox.items().size() + " Correos Cargados");
        main.label("updatedAt").setText(inbox.loading() ? "Actualizando…" : inbox.stale() ? "Copia local; actualización pendiente" : "Bandeja disponible");
        main.button("refreshButton").setDisable(inbox.loading());
        main.button("loadMoreButton").setDisable(!inbox.canLoadMore());
        ((Label)list.getPlaceholder()).setText(inbox.loading() ? "Cargando correos…" : inbox.error() != null ? "No se pudo cargar la bandeja" : "No hay correos para mostrar");
    }
    private void renderCompose(Compose compose) {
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
        main.button("discardButton").setDisable(compose.phase() == SendPhase.SENDING || compose.draft().isEmpty());
        String message = compose.error() != null ? compose.error().message() : switch (compose.phase()) {
            case SENDING -> "Enviando… No cierres la aplicación hasta conocer el resultado.";
            case SENT -> "El proveedor aceptó el correo y se guardó localmente.";
            default -> "";
        };
        sendStatus.setText(message); visible(sendStatus,!message.isEmpty());
    }
    private void resetRecipients() {
        ComposeController.of(main.node("compose")).reset();
    }
    private void renderReader(Reader data) {
        reader.button("previousButton").setDisable(!state.canReadPrevious());
        reader.button("nextButton").setDisable(!state.canReadNext());
        MailHeader selectedRow = list.getSelectionModel().getSelectedItem();
        if (data.mailId() != null && (selectedRow == null || !data.mailId().equals(selectedRow.getId()))) {
            for (int index = 0; index < list.getItems().size(); index++) {
                if (list.getItems().get(index).getId().equals(data.mailId())) {
                    list.getSelectionModel().select(index);
                    list.scrollTo(index);
                    break;
                }
            }
        }
        MailHeader header = data.header();
        reader.label("readerSubject").setText(header == null ? "Cargando correo…" : "Asunto: " + header.getSubject());
        reader.label("senderName").setText(header == null ? "" : Objects.toString(header.getSenderName(),header.getSenderEmail()));
        reader.label("senderEmail").setText(header == null ? "" : header.getSenderEmail());
        AvatarImage.show(reader.label("senderAvatar"), header == null ? null : reader.label("senderName").getText(),
                header == null ? null : displayedAvatars.get(AvatarPhoto.address(header.getSenderEmail())));
        if (header != null) requestAvatar(header.getSenderEmail());
        reader.label("sentAt").setText(header == null || header.getOccurredAt() == null ? "" : DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(ZoneId.systemDefault()).format(header.getOccurredAt()));
        reader.label("recipients").setText(data.content() == null ? "" : "Para: " + data.content().getContent().getRecipients().stream().map(Recipient::getEmail).collect(java.util.stream.Collectors.joining(", ")));
        reader.button("formattedButton").setDisable(!data.hasHtml());
        reader.button("textButton").setDisable(data.content() == null);
        visible(reader.button("loadImagesButton"), data.hasHtml() && data.content().getContent().isBlockedRemoteImages()
                && !data.imagesLoading());
        reader.button("loadImagesButton").setDisable(data.imagesLoading());
        String message = data.error() != null ? data.error().message()
                : data.phase() == ReaderPhase.HEADER_LOADING ? "Cargando encabezado…"
                : data.phase() == ReaderPhase.CONTENT_LOADING ? "Cargando contenido…"
                : data.imagesLoading() ? "Cargando imágenes… Ya puedes leer el correo."
                : data.content() != null && data.content().getContent().isBlockedRemoteImages()
                ? presenter.automaticImages() ? "Algunas imágenes externas no están disponibles."
                : "La descarga automática está desactivada. Puedes cargar las imágenes de este correo." : "";
        readerStatus.setText(message); visible(readerStatus,!message.isEmpty());
        body.show(data.content(),data.mode());
    }

    private void wipePrivateViews() {
        boolean previous = rendering; rendering = true;
        try {
            displayedAvatars = Map.of();
            AvatarImage.show(reader.label("senderAvatar"), null, null);
            body.clear(); displayed = List.of(); list.getItems().clear(); list.getSelectionModel().clearSelection();
            for (View view : List.of(main,reader)) for (String id : List.of("accountName","accountEmail","accountAvatar")) view.label(id).setText("");
            for (String id : List.of("fromField","toField","ccField","bccField","subjectField","messageField","searchField")) main.field(id).clear();
            resetRecipients(); draftHadContent = false;
            for (String id : List.of("readerSubject","senderName","senderEmail","senderAvatar","sentAt","recipients")) reader.label(id).setText("");
            sendStatus.setText(""); readerStatus.setText("");
        } finally { rendering = previous; }
    }

    private void requestAvatar(String email) {
        long expected = version;
        Platform.runLater(() -> {
            if (!closing && version == expected) presenter.requestAvatar(email);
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
        closing = true; dismissConfirmation(); dismissSettings(); wipePrivateViews();
        root.setCenter(loading.root); banner.setDisable(true);
        loading.label("loadingMessage").setText("Cerrando Evermail…");
        loading.label("loadingDetail").setText("Esperando a que terminen las operaciones y se liberen los recursos.");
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
    private void finishClose() { stage.setOnCloseRequest(null); stage.close(); exit.run(); }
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
