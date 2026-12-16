package com.juanpablo.evermail.ui;

import com.juanpablo.evermail.model.MailHeader;
import com.juanpablo.evermail.model.AvatarPhoto;
import com.juanpablo.evermail.model.SenderLogo;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Consumer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import javafx.fxml.FXMLLoader;
import javafx.scene.control.*;
import javafx.scene.layout.Region;

/**
 * Renders a reusable row from the header without decrypting the message body.
 * <p>A verified BIMI logo takes precedence over a contact photo. If neither is available, the row shows the initial. Empty rows release their graphics.
 * @see com.juanpablo.evermail.service.BimiIndicator
 * @see com.juanpablo.evermail.service.AvatarService
 */
final class MailCell extends ListCell<MailHeader> {
    private static final DateTimeFormatter MAIL_DATE = DateTimeFormatter.ofPattern("dd/MM HH:mm");
    private final Region row;
    private final Label avatar, sender, subject, preview, date;
    private final Function<String, AvatarPhoto> photos;
    private final Consumer<String> requestPhoto;
    private final Function<UUID, SenderLogo> logos;
    private final Consumer<UUID> requestLogo;
    MailCell() { this(email -> null, email -> {}); }
    MailCell(Function<String, AvatarPhoto> photos, Consumer<String> requestPhoto) {
        this(photos, requestPhoto, id -> null, id -> {});
    }
    MailCell(Function<String, AvatarPhoto> photos, Consumer<String> requestPhoto,
             Function<UUID, SenderLogo> logos, Consumer<UUID> requestLogo) {
        this.photos = photos; this.requestPhoto = requestPhoto;
        this.logos = logos; this.requestLogo = requestLogo;
        try {
            row = FXMLLoader.load(getClass().getResource("/com/juanpablo/evermail/fxml/Mail-Row.fxml"));
        } catch (IOException e) { throw new UncheckedIOException(e); }
        avatar = (Label) row.lookup("#avatar"); sender = (Label) row.lookup("#sender");
        subject = (Label) row.lookup("#subject"); preview = (Label) row.lookup("#preview");
        date = (Label) row.lookup("#date");
        setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        // The virtual flow owns the cell width; the graphic must not increase it on each layout pass.
        setPrefWidth(0);
        row.prefWidthProperty().bind(javafx.beans.binding.Bindings.createDoubleBinding(
                () -> Math.max(0, getWidth() - snappedLeftInset() - snappedRightInset()),
                widthProperty(), insetsProperty()));
    }
    @Override protected void updateItem(MailHeader mail, boolean empty) {
        super.updateItem(mail, empty); setText(null);
        if (empty || mail == null) {
            AvatarImage.show(avatar, null, null);
            sender.setText("");
            subject.setText("");
            preview.setText("");
            date.setText("");
            setGraphic(null); return;
        }
        String name = mail.getSenderName() == null || mail.getSenderName().isBlank() ? mail.getSenderEmail() : mail.getSenderName();
        sender.setText(name);
        if (!renderAvatar(mail, name)) {
            requestPhoto.accept(mail.getSenderEmail());
        }
        requestLogo.accept(mail.getId());
        subject.setText(mail.getSubject().isBlank() ? "(Sin asunto)" : mail.getSubject());
        preview.setText(mail.isRead() ? "Leído" : "Sin leer");
        date.setText(mail.getOccurredAt() == null ? "" : MAIL_DATE
                .withZone(ZoneId.systemDefault()).format(mail.getOccurredAt()));
        row.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("read"), mail.isRead());
        setGraphic(row);
    }

    void refreshAvatar() {
        MailHeader mail = getItem();
        if (mail != null && !isEmpty()) renderAvatar(mail, sender.getText());
    }

    private boolean renderAvatar(MailHeader mail, String name) {
        if (AvatarImage.showBrand(avatar, logos.apply(mail.getId()))) return true;
        AvatarImage.show(avatar, name, photos.apply(AvatarPhoto.address(mail.getSenderEmail())));
        return false;
    }
}
