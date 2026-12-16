package com.juanpablo.evermail.ui;

import com.juanpablo.evermail.model.AttachmentFormat;
import java.io.File;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.DragEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

/**
 * Manages optional recipients and the outgoing attachment strip.
 * The full attachment area accepts files dragged from the desktop while the draft is editable.
 * The file picker and the drop target both add files to the same draft.
 * @see com.juanpablo.evermail.presentation.MailPresenter#addAttachments(List)
 */
public final class ComposeController {
    private static final String FILE_DRAG = "file-drag";
    @FXML private VBox compose;
    @FXML private Label ccLabel, bccLabel, subjectLabel;
    @FXML private TextField ccField, bccField, subjectField;
    @FXML private Button ccButton, bccButton;
    @FXML private Button addAttachment;
    @FXML private HBox attachments;
    @FXML private Label attachmentHint;
    @FXML private ScrollPane attachmentScroll;
    @FXML private HBox attachmentCards;
    private final BooleanProperty ccExpanded = new SimpleBooleanProperty(false);
    private final BooleanProperty bccExpanded = new SimpleBooleanProperty(false);
    private final Map<String, Image> icons = new HashMap<>();
    private List<Path> displayedAttachments = List.of();
    private Consumer<Path> removeAttachment;

    @FXML private void initialize() {
        compose.getProperties().put(ComposeController.class, this);
        bindVisibility(ccLabel, ccExpanded); bindVisibility(ccField, ccExpanded);
        bindVisibility(bccLabel, bccExpanded); bindVisibility(bccField, bccExpanded);
        ccExpanded.addListener((o, before, after) -> arrange());
        bccExpanded.addListener((o, before, after) -> arrange());
        configureToggle(ccButton, ccField, ccExpanded, "CC");
        configureToggle(bccButton, bccField, bccExpanded, "CCO");
        attachmentHint.managedProperty().bind(attachmentHint.visibleProperty());
        arrange();
    }

    /**
     * Connects the file picker, drop target and remove buttons to the draft actions.
     * @param add adds a batch and reports whether the draft accepted it
     * @param remove removes one selected path from the draft
     */
    void bindAttachments(Predicate<List<Path>> add, Consumer<Path> remove) {
        removeAttachment = remove;
        addAttachment.setOnAction(e -> {
            FileChooser chooser = new FileChooser();
            chooser.setTitle("Adjuntar archivos");
            List<File> files = chooser.showOpenMultipleDialog(compose.getScene().getWindow());
            if (files != null) add.test(files.stream().map(File::toPath).toList());
        });
        // Capture drag events over the viewport, the cards and the button as well as the background.
        attachments.addEventFilter(DragEvent.DRAG_OVER, event -> {
            if (canReceiveFiles(event)) event.acceptTransferModes(TransferMode.COPY);
            highlightDropArea(event.isAccepted());
            event.consume();
        });
        attachments.addEventFilter(DragEvent.DRAG_DROPPED, event -> {
            highlightDropArea(false);
            boolean added = canReceiveFiles(event)
                    && add.test(event.getDragboard().getFiles().stream().map(File::toPath).toList());
            event.setDropCompleted(added);
            event.consume();
        });
        attachments.setOnDragExited(event -> highlightDropArea(false));
    }

    /**
     * Highlights the entire attachment area once while a file drag is accepted.
     * @param active whether the current drag can be dropped here
     */
    void highlightDropArea(boolean active) {
        var styles = attachments.getStyleClass();
        if (active == styles.contains(FILE_DRAG)) return;
        if (active) styles.add(FILE_DRAG);
        else styles.remove(FILE_DRAG);
    }

    private boolean canReceiveFiles(DragEvent event) {
        return !addAttachment.isDisabled() && event.getDragboard() != null && event.getDragboard().hasFiles();
    }

    /**
     * Shows the current attachment selection and enables adding or removing files when editing is allowed.
     * @param files the paths currently selected in the draft
     * @param editable whether the draft can be edited
     */
    void renderAttachments(List<Path> files, boolean editable) {
        addAttachment.setDisable(!editable);
        attachmentHint.setVisible(editable && files.isEmpty());
        if (!editable) highlightDropArea(false);
        if (displayedAttachments.equals(files)) return;
        boolean appended = files.size() > displayedAttachments.size() && files.containsAll(displayedAttachments);
        displayedAttachments = files;
        attachmentCards.getChildren().setAll(files.stream().map(this::attachmentCard).toList());
        if (appended) Platform.runLater(() -> {
            if (displayedAttachments.equals(files)) attachmentScroll.setHvalue(attachmentScroll.getHmax());
        });
    }

    private StackPane attachmentCard(Path path) {
        String name = path.getFileName().toString();
        String kind = AttachmentFormat.forName(name).icon();
        Image image = icons.computeIfAbsent(kind, key -> {
            String resource = "file" + (key.equals("file") ? "" : "-" + key) + ".png";
            return new Image(getClass().getResource("/com/juanpablo/evermail/images/attachments/" + resource).toExternalForm());
        });
        ImageView icon = new ImageView(image);
        icon.setFitHeight(37);
        icon.setFitWidth(37);
        icon.setPreserveRatio(true);

        Label filename = new Label(name);
        filename.setMaxWidth(Double.MAX_VALUE);
        filename.getStyleClass().add("attachment-filename");
        VBox info = new VBox(2, icon, filename);
        info.setAlignment(Pos.CENTER);

        Button remove = new Button("×");
        remove.getStyleClass().add("remove-attachment");
        remove.setAccessibleText("Quitar " + name);
        remove.setTooltip(new Tooltip("Quitar " + name));
        remove.disableProperty().bind(addAttachment.disableProperty());
        remove.setOnAction(e -> {
            removeAttachment.accept(path);
            addAttachment.requestFocus();
        });

        StackPane card = new StackPane(info, remove);
        StackPane.setAlignment(remove, Pos.TOP_RIGHT);
        card.getStyleClass().add("attachment-card");
        Tooltip.install(card, new Tooltip(name));
        return card;
    }

    private static void configureToggle(Button button, TextField field, BooleanProperty expanded, String label) {
        button.setOnAction(e -> {
            expanded.set(!expanded.get());
            if (expanded.get()) field.requestFocus(); else button.requestFocus();
        });
        // Collapsing preserves the draft; make retained recipients visible on the button.
        button.textProperty().bind(Bindings.createStringBinding(
                () -> label + (!expanded.get() && !field.getText().isBlank() ? " •" : ""),
                expanded, field.textProperty()));
        var description = Bindings.createStringBinding(() -> (expanded.get() ? "Ocultar " : "Mostrar ")
                + label + (!expanded.get() && !field.getText().isBlank() ? " (destinatarios conservados)" : ""),
                expanded, field.textProperty());
        button.accessibleTextProperty().bind(description);
        Tooltip tooltip = new Tooltip(); tooltip.textProperty().bind(description); button.setTooltip(tooltip);
        button.disableProperty().bind(field.editableProperty().not());
    }

    private static void bindVisibility(Node node, BooleanProperty expanded) {
        node.visibleProperty().bind(expanded);
        node.managedProperty().bind(expanded);
    }

    private void arrange() {
        int row = 3;
        GridPane.setRowIndex(ccLabel, row); GridPane.setRowIndex(ccField, row);
        if (ccExpanded.get()) row++;
        GridPane.setRowIndex(bccLabel, row); GridPane.setRowIndex(bccField, row);
        if (bccExpanded.get()) row++;
        GridPane.setRowIndex(subjectLabel, row); GridPane.setRowIndex(subjectField, row);
    }

    boolean ccExpanded() { return ccExpanded.get(); }
    boolean bccExpanded() { return bccExpanded.get(); }
    void expand(boolean cc, boolean bcc) { ccExpanded.set(cc); bccExpanded.set(bcc); }
    void reset() { expand(false, false); }

    static ComposeController of(Node compose) {
        return (ComposeController)compose.getProperties().get(ComposeController.class);
    }
}
