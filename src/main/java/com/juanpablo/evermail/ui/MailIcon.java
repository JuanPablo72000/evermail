package com.juanpablo.evermail.ui;

import javafx.scene.layout.StackPane;

/** Original Figma vectors, rasterized at 3x for JavaFX ImageView. SVG sources are retained. */
public final class MailIcon extends StackPane {
    private final FigmaImage image = new FigmaImage();
    private String kind = "inbox";
    public MailIcon() {
        getStyleClass().add("mail-icon");
        setMouseTransparent(true);
        getChildren().add(image);
        setKind(kind);
    }
    public String getKind() { return kind; }
    /** Tint the original raster's alpha mask with the button's current text color. */
    void matchTextColor(javafx.scene.control.Button button) {
        if (!kind.equals("logout")) return;
        var color = new javafx.scene.effect.ColorInput();
        color.widthProperty().bind(image.widthProperty());
        color.heightProperty().bind(image.heightProperty());
        color.paintProperty().bind(button.textFillProperty());
        image.setEffect(new javafx.scene.effect.Blend(javafx.scene.effect.BlendMode.SRC_ATOP, null, color));
    }
    public void setKind(String value) {
        kind = value;
        if (value.equals("settings")) {
            var outline = new javafx.scene.shape.Polygon();
            for (int i = 0; i < 32; i++) {
                double angle = Math.PI * 2 * i / 32;
                double radius = i % 4 < 2 ? 12 : 9;
                outline.getPoints().addAll(radius * Math.cos(angle), radius * Math.sin(angle));
            }
            var center = new javafx.scene.shape.Circle(0, 0, 4);
            for (javafx.scene.shape.Shape shape : java.util.List.of(outline, center)) {
                shape.setFill(javafx.scene.paint.Color.TRANSPARENT);
                shape.setStroke(javafx.scene.paint.Color.web("#a7a7a7"));
                shape.setStrokeWidth(1.3);
                shape.setStrokeLineJoin(javafx.scene.shape.StrokeLineJoin.ROUND);
            }
            getChildren().setAll(new javafx.scene.Group(outline, center));
            return;
        }
        getChildren().setAll(image);
        String file = switch (value) {
            case "notes" -> "8-282-imgNotas";
            case "calendar" -> "8-282-imgCalendario";
            case "send" -> "8-282-imgSend";
            case "draft" -> "8-282-imgGroup2";
            case "logout" -> "8-282-imgGroup";
            case "search" -> "8-282-imgVector";
            case "refresh" -> "8-282-imgGroup1";
            case "back" -> "48-66-imgArrowLeft";
            case "previous", "next" -> "48-66-imgFlecha";
            case "reply" -> "48-66-imgIconos";
            case "forward" -> "48-66-imgIconos1";
            case "delete" -> "48-66-imgIconos2";
            case "archive" -> "48-66-imgIconos3";
            default -> "8-282-imgBandeja";
        };
        image.setSource(file + ".png");
        // Leave room for antialiasing around strokes that touch the original asset's edges.
        image.setPadding(value.equals("logout") ? new javafx.geometry.Insets(1) : javafx.geometry.Insets.EMPTY);
        image.setRotate(value.equals("next") ? 180 : 0);
    }
}
