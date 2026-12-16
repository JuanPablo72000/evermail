package com.juanpablo.evermail.ui;

import com.juanpablo.evermail.application.*;
import com.juanpablo.evermail.exception.ErrorCode;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.presentation.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javafx.application.Platform;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.stage.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class MailWindowTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path preferencesDirectory;
    private final FakeBackend backend = new FakeBackend();
    private final AtomicInteger exits = new AtomicInteger();
    private MailWindow window;
    private Stage stage;
    private final Account account = new Account(UUID.randomUUID(),OAuthProvider.GOOGLE,"subject","private@example.com","Private User","key",AccountStatus.ACTIVE);
    private final MailHeader mail = new MailHeader(UUID.randomUUID(),account.getId(),MailDirection.INBOX,new RemoteMailId(1,1),null,null,
            "sender@example.com","Sender","Private subject",Instant.now(),false,false);

    @BeforeAll static void initializeFx() throws Exception {
        CountDownLatch ready = new CountDownLatch(1);
        try { Platform.startup(() -> { Platform.setImplicitExit(false); ready.countDown(); }); }
        catch (IllegalStateException running) { ready.countDown(); }
        assertTrue(ready.await(10,TimeUnit.SECONDS));
    }
    private static <T> T fx(Callable<T> task) throws Exception {
        FutureTask<T> result = new FutureTask<>(task); Platform.runLater(result); return result.get(15,TimeUnit.SECONDS);
    }
    @BeforeEach void createWindow() throws Exception {
        fx(() -> {
            stage = new Stage(); window = new MailWindow(stage,backend,uri -> {},exits::incrementAndGet,
                    new com.juanpablo.evermail.config.ImageSettings(preferencesDirectory.resolve("images.properties")));
            stage.setScene(new Scene(window.root(),1280,720)); window.start(); return null;
        });
    }
    @AfterEach void cleanup() throws Exception {
        fx(() -> { backend.closed.complete(OperationResult.success(null)); window.close(); return null; });
        fx(() -> null);
    }
    private Node node(String id) {
        window.root().applyCss(); window.root().layout();
        return Objects.requireNonNull(window.root().lookup("#"+id),id);
    }
    private Button button(String id) { return (Button)node(id); }
    private TextInputControl field(String id) { return (TextInputControl)node(id); }
    private void ready() throws Exception {
        fx(() -> { backend.session = new SessionSnapshot(SessionSnapshot.Phase.OFFLINE,account,backend.session.version());
            backend.startup.complete(new StartupResult(account,StartupStatus.OFFLINE)); return null; });
        fx(() -> { backend.inbox.complete(new InboxPage(List.of(mail),null,false,true,false)); return null; });
        fx(() -> null);
    }

    @Test void settingsMenuOrderAndPersistentAutomaticImageChoice() throws Exception {
        ready();
        fx(() -> {
            var navigation = (javafx.scene.layout.VBox) button("settingsButton").getParent();
            assertEquals(List.of("inboxButton", "sentButton", "draftsButton", "settingsButton"),
                    navigation.getChildren().stream().map(Node::getId).toList());
            assertFalse(button("settingsButton").isDisabled());
            button("settingsButton").fire();
            Stage dialog = settingsDialog();
            Parent content = dialog.getScene().getRoot(); content.applyCss(); content.layout();
            CheckBox automatic = (CheckBox) content.lookup("#automaticImagesCheckBox");
            assertTrue(automatic.isSelected());
            FxmlViewsTest.save(content.snapshot(null, null), "runtime-settings.png");
            automatic.fire();
            assertFalse(new com.juanpablo.evermail.config.ImageSettings(
                    preferencesDirectory.resolve("images.properties")).automatic());
            assertTrue(dialog.isShowing());
            ((Button)content.lookup("#closeSettingsButton")).fire();
            assertFalse(dialog.isShowing());
            button("settingsButton").fire();
            dialog = settingsDialog();
            automatic = (CheckBox) dialog.getScene().lookup("#automaticImagesCheckBox");
            assertFalse(automatic.isSelected());
            automatic.fire();
            assertTrue(new com.juanpablo.evermail.config.ImageSettings(
                    preferencesDirectory.resolve("images.properties")).automatic());
            ((Button)dialog.getScene().lookup("#closeSettingsButton")).fire();
            return null;
        });
    }

    @Test void navigationRecreatesDetachedViewsAndRestoresInboxState() throws Exception {
        ready();
        TextInputControl oldDraft = fx(() -> {
            button("ccButton").fire();
            field("ccField").setText("copy@example.com");
            field("messageField").setText("Draft in progress");
            field("searchField").setText("unsubmitted search");
            TextInputControl draft = field("messageField");
            ListView<?> list = (ListView<?>)node("mailList");
            list.getSelectionModel().selectFirst();
            list.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
            assertNull(draft.getScene());
            assertEquals("", draft.getText());
            return draft;
        });
        Node oldReader = fx(() -> {
            Node reader = node("bodyHost");
            button("backButton").fire();
            assertNull(reader.getScene());
            assertNotSame(oldDraft, field("messageField"));
            assertEquals("Draft in progress", field("messageField").getText());
            assertEquals("copy@example.com", field("ccField").getText());
            assertTrue(field("ccField").isVisible());
            assertEquals("unsubmitted search", field("searchField").getText());
            ListView<?> list = (ListView<?>)node("mailList");
            assertEquals(mail, list.getSelectionModel().getSelectedItem());
            list.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
            return reader;
        });
        fx(() -> { assertNotSame(oldReader, node("bodyHost")); return null; });
    }

    @Test void sentAndDraftFoldersReuseInboxLayoutAndKeepReaderBackInTheSelectedFolder() throws Exception {
        ready();
        var searchBounds = fx(() -> node("searchBox").localToScene(node("searchBox").getLayoutBounds()));
        var refreshBounds = fx(() -> button("refreshButton").localToScene(button("refreshButton").getLayoutBounds()));
        for (MailFolder folder : List.of(MailFolder.SENT, MailFolder.DRAFTS)) {
            MailHeader item = mail.withDirection(folder.direction()).withRemoteId(new RemoteMailId(folder, folder.name(), 1, 1));
            fx(() -> {
                Button navigation = button(folder == MailFolder.SENT ? "sentButton" : "draftsButton");
                assertFalse(navigation.isDisabled()); navigation.fire();
                assertEquals(folder, backend.folder);
                assertEquals(folder.title(), ((Label)node("folderTitle")).getText());
                backend.inbox.complete(new InboxPage(List.of(item), null, false, false, false));
                return null;
            });
            fx(() -> {
                assertFalse(button("refreshButton").isDisabled());
                assertEquals(searchBounds, node("searchBox").localToScene(node("searchBox").getLayoutBounds()));
                assertEquals(refreshBounds, button("refreshButton").localToScene(button("refreshButton").getLayoutBounds()));
                assertEquals(searchBounds.getHeight(), refreshBounds.getHeight());
                var title = (Label) node("folderTitle");
                var heading = (InboxHeading) title.getParent();
                var controls = heading.getChildren().getLast();
                var expectedCenter = (heading.getInsets().getLeft() + controls.getBoundsInParent().getMinX()
                        - heading.getHgap()) / 2;
                assertEquals(javafx.geometry.Pos.CENTER, title.getAlignment());
                assertEquals(expectedCenter, title.getBoundsInParent().getCenterX(), 1);
                assertEquals(searchBounds.getCenterY(), title.localToScene(title.getLayoutBounds()).getCenterY(), 1);
                assertTrue(button("loadMoreButton").isDisabled());
                assertEquals(List.of(item), ((ListView<?>)node("mailList")).getItems());
                FxmlViewsTest.save(window.root().snapshot(null, null), "runtime-" + folder.name().toLowerCase(Locale.ROOT) + ".png");
                @SuppressWarnings("unchecked") ListView<MailHeader> list = (ListView<MailHeader>)node("mailList");
                list.getSelectionModel().selectFirst();
                list.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"","",KeyCode.ENTER,false,false,false,false));
                backend.header.complete(item);
                return null;
            });
            fx(() -> null);
            fx(() -> {
                button("backButton").fire();
                assertEquals(folder.title(), ((Label)node("folderTitle")).getText());
                assertEquals(List.of(item), ((ListView<?>)node("mailList")).getItems());
                return null;
            });
        }
    }

    @Test void searchUsesTheCurrentFolderAndClearingItRestoresTheList() throws Exception {
        ready();
        MailHeader sent = mail.withDirection(MailDirection.SENT).withRemoteId(new RemoteMailId(MailFolder.SENT, "Sent", 1, 1));
        fx(() -> {
            button("sentButton").fire();
            backend.inbox.complete(new InboxPage(List.of(sent), null, false, false, false));
            return null;
        });
        fx(() -> {
            TextField search = (TextField) field("searchField");
            search.setText("sender@example.com");
            search.fireEvent(new javafx.event.ActionEvent());
            assertEquals(MailFolder.SENT, backend.searchFolder);
            assertEquals("sender@example.com", backend.query);
            assertFalse(button("loadMoreButton").isVisible());
            backend.search.complete(new MailSearchResult(List.of(), false, false));
            return null;
        });
        fx(() -> {
            assertTrue(((ListView<?>) node("mailList")).getItems().isEmpty());
            button("searchButton").fire();
            var late = backend.search;
            field("searchField").clear();
            late.complete(new MailSearchResult(List.of(), false, false));
            return null;
        });
        fx(() -> {
            assertEquals(List.of(sent), ((ListView<?>) node("mailList")).getItems());
            assertTrue(button("loadMoreButton").isVisible());
            return null;
        });
    }

    private Stage settingsDialog() {
        return Window.getWindows().stream().filter(w -> w instanceof Stage s && s.getOwner() == stage
                && s.getTitle().equals("Configuración")).map(w -> (Stage) w).findFirst().orElseThrow();
    }

    @Test void attachmentButtonDownloadsOnlyOnClick() throws Exception {
        ready();
        var file = new MailAttachment("/1", "factura.pdf");
        fx(() -> {
            ListView<?> list = (ListView<?>) node("mailList");
            list.getSelectionModel().select(0);
            list.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"","",KeyCode.ENTER,false,false,false,false));
            backend.header.complete(mail);
            return null;
        });
        fx(() -> {
            var content = new MailContent(mail.getId(), "Factura", null, false, List.of(), List.of(file), MailContent.Coverage.COMPLETE);
            backend.content.complete(new MailPresentation(content, null));
            return null;
        });
        fx(() -> {
            var bar = (javafx.scene.layout.FlowPane) node("attachments");
            assertTrue(bar.isVisible());
            var button = (Button) bar.getChildren().getFirst();
            assertEquals("Descargar factura.pdf", button.getText());
            assertNull(backend.requestedFile);
            button.fire();
            assertEquals(file, backend.requestedFile);
            assertTrue(button.isDisabled());
            return null;
        });
    }

    @Test void readerNavigationButtonsFollowSelectionAndDisableAtBoundaries() throws Exception {
        ready();
        MailHeader second = new MailHeader(UUID.randomUUID(), account.getId(), MailDirection.INBOX,
                new RemoteMailId(1, 2), null, null, "second@example.com", "Second", "Second mail",
                Instant.now(), false, false);
        fx(() -> {
            button("refreshButton").fire();
            backend.inbox.complete(new InboxPage(List.of(mail, second), null, false, false, false));
            return null;
        });
        fx(() -> {
            ListView<?> list = (ListView<?>) node("mailList");
            list.getSelectionModel().select(0);
            list.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"","",KeyCode.ENTER,false,false,false,false));
            assertTrue(button("previousButton").isDisabled());
            assertFalse(button("nextButton").isDisabled());
            button("nextButton").fire();
            assertTrue(button("nextButton").isDisabled());
            assertFalse(button("previousButton").isDisabled());
            backend.header.complete(second);
            return null;
        });
        fx(() -> {
            assertTrue(((Label) node("readerSubject")).getText().contains("Second mail"));
            button("previousButton").fire();
            assertTrue(button("previousButton").isDisabled());
            assertFalse(button("nextButton").isDisabled());
            return null;
        });
    }

    @Test void sidebarUsesAccountPhotoAndReleasesItOnClose() throws Exception {
        backend.enableProfile = true;
        ready();
        var output = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(96, 96, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", output);
        fx(() -> {
            assertEquals("P", ((Label) node("accountAvatar")).getText());
            backend.avatar.complete(new AvatarPhoto(output.toByteArray(), AvatarPhoto.Status.AVAILABLE));
            return null;
        });
        fx(() -> {
            Label avatar = (Label) node("accountAvatar");
            assertEquals("", avatar.getText());
            assertInstanceOf(javafx.scene.image.ImageView.class, avatar.getGraphic());
            assertInstanceOf(javafx.scene.shape.Circle.class, avatar.getGraphic().getClip());
            window.close();
            assertNull(avatar.getGraphic());
            return null;
        });
    }

    @Test void senderPhotoAppearsInRowAndReaderAndClearsWhenCellIsReusedOrWindowCloses() throws Exception {
        backend.enableAvatars = true;
        ready();
        fx(() -> {
            ListView<?> list = (ListView<?>) node("mailList");
            list.getSelectionModel().select(0);
            list.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"","",KeyCode.ENTER,false,false,false,false));
            backend.header.complete(mail);
            return null;
        });
        fx(() -> null);
        var output = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(96, 96, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", output);
        AvatarPhoto photo = new AvatarPhoto(output.toByteArray(), AvatarPhoto.Status.AVAILABLE);
        fx(() -> { assertNotNull(backend.avatar); backend.avatar.complete(photo); return null; });
        fx(() -> {
            Label avatar = (Label) node("senderAvatar");
            assertInstanceOf(javafx.scene.image.ImageView.class, avatar.getGraphic());
            assertInstanceOf(javafx.scene.shape.Circle.class, avatar.getGraphic().getClip());
            assertEquals("", avatar.getText());
            var cell = new MailCell(email -> photo, email -> {});
            cell.updateItem(mail, false);
            Label rowAvatar = (Label) cell.getGraphic().lookup("#avatar");
            assertInstanceOf(javafx.scene.image.ImageView.class, rowAvatar.getGraphic());
            AvatarImage.show(rowAvatar, "Sender", AvatarPhoto.empty(AvatarPhoto.Status.ABSENT));
            assertEquals("S", rowAvatar.getText());
            assertNull(rowAvatar.getGraphic());
            assertTrue(rowAvatar.getTooltip().getText().contains("Google no ofrece"));
            AvatarImage.show(rowAvatar, "Sender", AvatarPhoto.empty(AvatarPhoto.Status.UNAVAILABLE));
            assertTrue(rowAvatar.getTooltip().getText().contains("No se pudo consultar"));
            cell.updateItem(null, true);
            assertNull(rowAvatar.getGraphic());
            assertNull(rowAvatar.getTooltip());
            window.close();
            assertNull(avatar.getGraphic());
            return null;
        });
    }

    @Test void reauthorizeFromReaderReturnsToInboxAndLoadsFreshMessages() throws Exception {
        ready();
        fx(() -> {
            ListView<?> list = (ListView<?>) node("mailList");
            list.getSelectionModel().select(0);
            list.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"","",KeyCode.ENTER,false,false,false,false));
            backend.header.complete(mail);
            return null;
        });
        fx(() -> {
            backend.session = new SessionSnapshot(SessionSnapshot.Phase.REAUTH_REQUIRED, account, backend.session.version());
            backend.content.result.complete(OperationResult.failure(new OperationError(ErrorCode.REAUTH_REQUIRED,"Autoriza la cuenta")));
            return null;
        });
        fx(() -> {
            button("reauthorize").fire();
            assertTrue(button("googleButton").isDisabled());
            backend.session = new SessionSnapshot(SessionSnapshot.Phase.READY, account, backend.session.version());
            backend.login.complete(account);
            return null;
        });
        fx(() -> {
            assertNotNull(node("mailList"));
            assertNull(window.root().lookup("#bodyHost"));
            assertEquals(PresentationBackend.InboxAction.REFRESH, backend.action);
            assertTrue(button("refreshButton").isDisabled());
            backend.inbox.complete(new InboxPage(List.of(mail),null,false,false,false));
            return null;
        });
        fx(() -> {
            assertFalse(button("refreshButton").isDisabled());
            assertFalse(node("operationBanner").isVisible());
            assertEquals(1, ((ListView<?>) node("mailList")).getItems().size());
            assertNull(backend.logout);
            return null;
        });
    }

    @Test void inboxBrandRendersAsBoundedThumbnailAndClearsOnCellReuse() throws Exception {
        fx(() -> {
            var logo = new BimiLogo("row-logo", 10, 10, 20,
                    List.of(new BimiLogo.Path("M10 10 L30 10 L30 30 L10 30 Z", "#8541ba", false)));
            var cell = new MailCell(email -> null, email -> {}, id -> id.equals(mail.getId()) ? logo : null, id -> {});
            cell.updateItem(mail, false);
            Label avatar = (Label)cell.getGraphic().lookup("#avatar");
            var icon = assertInstanceOf(javafx.scene.image.ImageView.class, avatar.getGraphic()).getImage();
            assertEquals(64.0, icon.getWidth());
            assertEquals(javafx.scene.paint.Color.web("#8541ba"), icon.getPixelReader().getColor(32, 32));
            cell.updateItem(mail.withId(UUID.randomUUID()), false);
            assertNull(avatar.getGraphic());
            assertEquals("S", avatar.getText());
            return null;
        });
    }

    @Test void visibleInboxLoadsBrandWithoutOpeningTheMessage() throws Exception {
        backend.enableBimi = true;
        fx(() -> {
            backend.session = new SessionSnapshot(SessionSnapshot.Phase.READY, account, backend.session.version());
            backend.startup.complete(new StartupResult(account, StartupStatus.READY));
            return null;
        });
        fx(() -> { backend.inbox.complete(new InboxPage(List.of(mail), null, false, false, false)); return null; });
        fx(() -> { backend.inbox.complete(new InboxPage(List.of(mail), null, false, false, false)); return null; });
        fx(() -> { node("mailList"); return null; });
        var originalAvatar = fx(() -> node("mailList").lookupAll("#avatar").stream().map(Label.class::cast)
                .filter(label -> "S".equals(label.getText())).findFirst().orElseThrow());
        fx(() -> {
            assertEquals(List.of(mail.getId()), backend.bimiMails);
            assertNull(backend.header);
            assertNull(backend.content);
            backend.bimi.complete(Map.of(mail.getId(), new BimiLogo("visible-brand", 0, 0, 16,
                    List.of(new BimiLogo.Path("M0 0 L16 0 L16 16 L0 16 Z", "#8541ba", false)))));
            return null;
        });
        fx(() -> {
            var avatars = node("mailList").lookupAll("#avatar");
            assertTrue(avatars.stream().map(Label.class::cast).anyMatch(
                    label -> label.getTooltip() != null && label.getTooltip().getText().contains("BIMI")));
            assertTrue(avatars.contains(originalAvatar));
            assertNotNull(originalAvatar.getGraphic());
            return null;
        });
    }

    @Test void logoThumbnailPaintsTheValidatedGradient() throws Exception {
        fx(() -> {
            var gradient = new BimiLogo.LinearGradient(0, 0, 1, 0, List.of(
                    new BimiLogo.Stop(0, "black", 1), new BimiLogo.Stop(1, "white", 1)));
            var logo = new BimiLogo("gradient-fixture", 0, 0, 16,
                    List.of(new BimiLogo.Path("M0 0 L16 0 L16 16 L0 16 Z", null, false, gradient)));
            var thumbnail = BimiThumbnail.get(logo);
            assertNotNull(thumbnail);
            assertTrue(thumbnail.getPixelReader().getColor(8, 32).getBrightness()
                    < thumbnail.getPixelReader().getColor(56, 32).getBrightness());
            return null;
        });
    }

    @Test void loginButtonsInvokeBothProvidersAndSupportCancellation() throws Exception {
        fx(() -> { backend.session = new SessionSnapshot(SessionSnapshot.Phase.LOGIN_REQUIRED,null,backend.session.version());
            backend.startup.complete(new StartupResult(null,StartupStatus.LOGIN_REQUIRED)); return null; });
        for (OAuthProvider provider : OAuthProvider.values()) {
            fx(() -> {
                button(provider == OAuthProvider.GOOGLE ? "googleButton" : "microsoftButton").fire();
                assertEquals(provider,backend.provider); assertTrue(button("googleButton").isDisabled());
                button("cancelLogin").fire(); return null;
            });
            fx(() -> { assertFalse(button("googleButton").isDisabled()); assertNull(window.root().lookup("#accountEmail")); return null; });
        }
    }

    @Test void optionalRecipientsRevealIndependentlyAndResetAfterSending() throws Exception {
        ready();
        fx(() -> {
            assertFalse(field("ccField").isManaged());
            assertFalse(field("bccField").isManaged());
            double initialMessageHeight = field("messageField").getHeight();
            button("bccButton").fire();
            assertTrue(field("bccField").isVisible());
            assertTrue(node("bccLabel").isManaged());
            assertFalse(field("ccField").isManaged());
            assertEquals(3, javafx.scene.layout.GridPane.getRowIndex(field("bccField")));
            button("ccButton").fire();
            assertTrue(field("ccField").isManaged());
            assertTrue(node("recipientActions").isManaged());
            assertTrue(button("ccButton").isVisible());
            assertTrue(button("bccButton").isVisible());
            assertTrue(field("messageField").getHeight() < initialMessageHeight);
            field("toField").setText("recipient@example.com");
            field("ccField").setText("copy@example.com");
            field("bccField").setText("hidden@example.com");
            button("ccButton").fire();
            assertFalse(field("ccField").isManaged());
            assertEquals("copy@example.com", field("ccField").getText());
            assertEquals("CC •", button("ccButton").getText());
            field("messageField").setText("Draft");
            button("sendButton").fire();
            backend.send.complete(new SendResult(backend.submission,DeliveryState.RECORDED,UUID.randomUUID(),null));
            return null;
        });
        fx(() -> {
            assertFalse(field("ccField").isManaged());
            assertFalse(field("bccField").isManaged());
            assertTrue(button("ccButton").isVisible());
            assertTrue(button("bccButton").isVisible());
            assertEquals("", field("ccField").getText());
            assertEquals("", field("bccField").getText());
            assertEquals("CC", button("ccButton").getText());
            return null;
        });
    }

    @Test void inboxRowFitsCellAndHoverKeepsRoundedBackground() throws Exception {
        ready();
        fx(() -> {
            var list = (ListView<?>)node("mailList");
            list.getSelectionModel().select(0);
            var row = (javafx.scene.layout.Region)list.lookup(".mail-row");
            row.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("hover"), true);
            window.root().applyCss(); window.root().layout();
            var cell = (ListCell<?>)list.lookup(".list-cell:filled");
            assertTrue(row.getWidth() <= cell.getWidth() - cell.getInsets().getLeft() - cell.getInsets().getRight() + 1);
            assertTrue(row.getBackground().getFills().getFirst().getRadii().getTopLeftHorizontalRadius() > 0);
            assertEquals(javafx.scene.paint.Color.web("#505050"), row.getBackground().getFills().getFirst().getFill());
            for (Node child : list.lookupAll(".scroll-bar")) {
                ScrollBar bar = (ScrollBar)child;
                if (bar.getOrientation() == javafx.geometry.Orientation.HORIZONTAL) assertFalse(bar.isVisible());
            }
            FxmlViewsTest.save(window.root().snapshot(null, null), "runtime-inbox-hover.png");
            return null;
        });
    }

    @Test void dismissedBannerStaysHiddenDuringDraftEditsAndReturnsForNewError() throws Exception {
        ready();
        fx(() -> {
            assertTrue(node("operationBanner").isVisible());
            button("dismissBanner").fire();
            field("messageField").setText("Draft");
            assertFalse(node("operationBanner").isManaged());
            button("refreshButton").fire();
            backend.inbox.result.complete(OperationResult.failure(new OperationError(ErrorCode.CANCELLED,"Actualización cancelada")));
            return null;
        });
        fx(() -> { assertTrue(node("operationBanner").isVisible()); return null; });
    }

    @Test void uncertainSendLocksFormAndDoesNotResubmit() throws Exception {
        ready();
        fx(() -> {
            field("toField").setText("recipient@example.com"); field("subjectField").setText("Subject"); field("messageField").setText("Private draft");
            assertEquals(account.getEmail(),field("fromField").getText()); assertFalse(field("fromField").isEditable());
            button("sendButton").fire(); assertEquals(1,backend.sends);
            backend.send.complete(new SendResult(backend.submission,DeliveryState.UNKNOWN,null,ErrorCode.DELIVERY_UNKNOWN)); return null;
        });
        fx(() -> {
            assertTrue(button("sendButton").isDisabled()); assertFalse(field("messageField").isEditable());
            assertEquals("Private draft",field("messageField").getText()); button("sendButton").fire(); assertEquals(1,backend.sends);
            assertTrue(((Label)node("sendStatus")).getText().contains("confirmar")); return null;
        });
    }

    @Test void transparentLogoutCancelsWithEscapeWithoutLosingDraft() throws Exception {
        ready();
        fx(() -> { field("messageField").setText("Keep this draft"); button("logoutButton").fire(); return null; });
        fx(() -> {
            Stage dialog = (Stage)Window.getWindows().stream().filter(w -> w instanceof Stage s && s.getTitle().equals("Cerrar sesión")).findFirst().orElseThrow();
            assertEquals(StageStyle.TRANSPARENT, dialog.getStyle());
            assertEquals(javafx.scene.paint.Color.TRANSPARENT, dialog.getScene().getFill());
            assertTrue(dialog.getWidth() <= 571);
            Parent content = dialog.getScene().getRoot(); content.applyCss(); content.layout();
            var snapshot = content.snapshot(null, null);
            assertEquals(0, snapshot.getPixelReader().getColor(5, 5).getOpacity(), 0.01);
            FxmlViewsTest.save(snapshot, "runtime-logout-transparent.png");
            content.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"","",KeyCode.ESCAPE,false,false,false,false));
            assertFalse(dialog.isShowing());
            assertEquals("Keep this draft",field("messageField").getText());
            assertNull(backend.logout);
            return null;
        });
    }

    @Test void discardKeepsDraftOnEscapeAndClearsOnlyAfterConfirmation() throws Exception {
        ready();
        fx(() -> { field("messageField").setText("Keep this draft"); button("discardButton").fire(); return null; });
        fx(() -> {
            Stage dialog = discardDialog();
            Parent content = dialog.getScene().getRoot(); content.applyCss(); content.layout();
            FxmlViewsTest.save(content.snapshot(null, null), "runtime-discard.png");
            content.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"","",KeyCode.ESCAPE,false,false,false,false));
            assertFalse(dialog.isShowing());
            assertEquals("Keep this draft",field("messageField").getText());
            button("discardButton").fire();
            return null;
        });
        fx(() -> {
            Stage dialog = discardDialog();
            ((Button)dialog.getScene().lookup("#confirmDiscard")).fire();
            assertFalse(dialog.isShowing());
            assertEquals("",field("messageField").getText());
            return null;
        });
    }

    @Test void discardAfterUncertainSendPreservesWarningAndFitsText() throws Exception {
        ready();
        fx(() -> {
            field("toField").setText("recipient@example.com"); field("messageField").setText("Private draft");
            button("sendButton").fire();
            backend.send.complete(new SendResult(backend.submission,DeliveryState.UNKNOWN,null,ErrorCode.DELIVERY_UNKNOWN));
            return null;
        });
        fx(() -> { button("discardButton").fire(); return null; });
        fx(() -> {
            Stage dialog = discardDialog();
            Parent content = dialog.getScene().getRoot(); content.applyCss(); content.layout();
            Label message = (Label)content.lookup("#discardMessage");
            assertTrue(message.getText().contains("no cancela ni revierte el envío"));
            assertTrue(message.getHeight() >= message.prefHeight(message.getWidth()) - 1);
            FxmlViewsTest.save(content.snapshot(null, null), "runtime-discard-uncertain.png");
            ((Button)content.lookup("#cancelDiscard")).fire();
            assertEquals("Private draft",field("messageField").getText());
            assertTrue(button("sendButton").isDisabled());
            assertEquals(1,backend.sends);
            return null;
        });
    }

    private Stage discardDialog() {
        return (Stage)Window.getWindows().stream()
                .filter(w -> w instanceof Stage s && s.getTitle().equals("Descartar correo"))
                .findFirst().orElseThrow();
    }

    @Test void logoutClearsHiddenDraftUndoHistoryAndRejectsLateReaderContent() throws Exception {
        ready();
        TextInputControl draft = fx(() -> { TextInputControl value = field("messageField"); value.replaceText(0,0,"PRIVATE_DRAFT"); return value; });
        fx(() -> {
            ListView<?> list = (ListView<?>)node("mailList"); list.getSelectionModel().select(0);
            list.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"","",KeyCode.ENTER,false,false,false,false));
            backend.header.complete(mail); return null;
        });
        fx(() -> { button("logoutButton").fire(); return null; });
        fx(() -> {
            Stage dialog = (Stage)Window.getWindows().stream().filter(w -> w instanceof Stage s && s.getTitle().equals("Cerrar sesión")).findFirst().orElseThrow();
            dialog.getScene().getRoot().applyCss();
            dialog.getScene().getRoot().layout();
            FxmlViewsTest.save(dialog.getScene().getRoot().snapshot(null, null), "runtime-logout.png");
            ((Button)dialog.getScene().lookup("#confirmLogoutButton")).fire();
            assertEquals("",draft.getText()); draft.undo(); assertEquals("",draft.getText());
            backend.content.complete(new MailPresentation(new MailContent(mail.getId(),"LATE_PRIVATE_BODY",List.of()),null));
            backend.session = new SessionSnapshot(SessionSnapshot.Phase.LOGIN_REQUIRED,null,backend.session.version()); backend.logout.complete(null);
            return null;
        });
        fx(() -> { assertFalse(button("googleButton").isDisabled()); assertNull(window.root().lookup("#bodyHost")); assertEquals("",draft.getText()); return null; });
    }

    @Test void windowWaitsForBackendCloseAfterImmediatelyClearingPrivateFields() throws Exception {
        ready();
        TextInputControl draft = fx(() -> { TextInputControl value = field("messageField"); value.setText("PRIVATE_DRAFT"); window.close(); return value; });
        fx(() -> { assertEquals("",draft.getText()); assertEquals(0,exits.get()); backend.closed.complete(OperationResult.success(null)); return null; });
        fx(() -> { assertEquals(1,exits.get()); return null; });
    }

    @Test void recordedSendClearsDraftAndRefreshAndPaginationUseBackend() throws Exception {
        ready();
        fx(() -> {
            button("refreshButton").fire(); assertEquals(PresentationBackend.InboxAction.REFRESH,backend.action);
            backend.inbox.complete(new InboxPage(List.of(mail),new InboxCursor(account.getId(),1,1),true,false,false)); return null;
        });
        fx(() -> { button("loadMoreButton").fire(); assertEquals(PresentationBackend.InboxAction.MORE,backend.action);
            backend.inbox.complete(new InboxPage(List.of(),null,false,false,false)); return null; });
        fx(() -> { field("toField").setText("recipient@example.com"); field("messageField").setText("Draft"); button("sendButton").fire();
            backend.send.complete(new SendResult(backend.submission,DeliveryState.RECORDED,UUID.randomUUID(),null)); return null; });
        fx(() -> { assertEquals("",field("messageField").getText()); assertTrue(button("sendButton").isDisabled()); return null; });
    }

    private static final class Pending<T> implements OperationHandle<T> {
        final long version; final CompletableFuture<OperationResult<T>> result = new CompletableFuture<>(); Runnable onCancel = () -> {};
        Pending(long version) { this.version = version; }
        public long sessionVersion() { return version; }
        public CompletionStage<OperationResult<T>> result() { return result; }
        public boolean cancel() { onCancel.run(); return true; }
        void complete(T value) { result.complete(OperationResult.success(value)); }
    }
    private static final class FakeBackend implements PresentationBackend {
        MailFolder folder;
        MailFolder searchFolder;
        String query;
        Pending<MailSearchResult> search;
        public OperationHandle<MailSearchResult> search(MailFolder folder, String term) {
            searchFolder = folder; query = term;
            return search = new Pending<>(session.version());
        }
        public OperationHandle<InboxPage> mailbox(MailFolder value, InboxAction action, InboxCursor cursor) {
            folder = value; return inbox(action, cursor);
        }
        boolean enableProfile;
        boolean enableAvatars;
        boolean enableBimi;
        List<UUID> bimiMails;
        Pending<Map<UUID, SenderLogo>> bimi;
        Pending<AvatarPhoto> avatar;
        public Optional<OperationHandle<AvatarPhoto>> avatar(String email) {
            if (email.equals(session.account().getEmail()) ? !enableProfile : !enableAvatars) return Optional.empty();
            avatar = new Pending<>(session.version()); return Optional.of(avatar);
        }
        public Optional<OperationHandle<Map<UUID, SenderLogo>>> bimi(List<UUID> mailIds) {
            if (!enableBimi) return Optional.empty();
            bimiMails = mailIds;
            bimi = new Pending<>(session.version());
            return Optional.of(bimi);
        }
        SessionSnapshot session = new SessionSnapshot(SessionSnapshot.Phase.NEW,null,0);
        Pending<StartupResult> startup; Pending<Account> login; Pending<Void> logout;
        Pending<InboxPage> inbox; Pending<MailHeader> header; Pending<MailPresentation> content; Pending<SendResult> send;
        OAuthProvider provider; InboxAction action; UUID submission; int sends;
        CompletableFuture<OperationResult<Void>> closed = new CompletableFuture<>();
        public SessionSnapshot session() { return session; }
        public OperationHandle<StartupResult> start() { session = new SessionSnapshot(SessionSnapshot.Phase.STARTING,null,session.version()+1); return startup = new Pending<>(session.version()); }
        public OperationHandle<Account> login(OAuthProvider value) {
            provider=value; session = new SessionSnapshot(SessionSnapshot.Phase.AUTHENTICATING,null,session.version()+1);
            login = new Pending<>(session.version()); login.onCancel = () -> {
                session = new SessionSnapshot(SessionSnapshot.Phase.LOGIN_REQUIRED,null,session.version());
                login.result.complete(OperationResult.failure(new OperationError(ErrorCode.CANCELLED,"Cancelado")));
            }; return login;
        }
        public OperationHandle<Void> logout() { session = new SessionSnapshot(SessionSnapshot.Phase.LOGGING_OUT,null,session.version()+1); return logout = new Pending<>(session.version()); }
        public OperationHandle<InboxPage> inbox(InboxAction value, InboxCursor cursor) { action=value; return inbox = new Pending<>(session.version()); }
        public OperationHandle<MailHeader> header(UUID id) { return header = new Pending<>(session.version()); }
        MailAttachment requestedFile;
        public OperationHandle<String> download(UUID id, MailAttachment file) {
            requestedFile = file;
            return new Pending<>(session.version());
        }
        public OperationHandle<MailPresentation> content(UUID id) { return content = new Pending<>(session.version()); }
        public OperationHandle<SendResult> send(UUID id, ComposeDraft draft) { sends++; submission=id; return send = new Pending<>(session.version()); }
        public CompletionStage<OperationResult<Void>> closeAsync() { session = new SessionSnapshot(SessionSnapshot.Phase.CLOSED,null,session.version()+1); return closed; }
    }
}
