package com.juanpablo.evermail.ui;

import com.juanpablo.evermail.model.BimiLogo;
import java.lang.ref.WeakReference;
import java.util.LinkedHashMap;
import java.util.Map;
import javafx.geometry.Rectangle2D;
import javafx.scene.Group;
import javafx.scene.SnapshotParameters;
import javafx.scene.image.Image;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;
import javafx.scene.shape.FillRule;
import javafx.scene.shape.SVGPath;
import javafx.scene.transform.Affine;

/** Paint only normalized paths. The original SVG document never reaches JavaFX or WebView. */
final class BimiThumbnail {
    private static final int SIZE = 96;
    private static final Map<String, WeakReference<Image>> SHARED = new LinkedHashMap<>();

    private BimiThumbnail() { }

    static Image get(BimiLogo logo) {
        var reference = SHARED.get(logo.key());
        Image known = reference == null ? null : reference.get();
        if (known != null) return known;
        Image image = draw(logo);
        if (image == null || image.isError()) return null;
        SHARED.values().removeIf(entry -> entry.refersTo(null));
        SHARED.put(logo.key(), new WeakReference<>(image));
        if (SHARED.size() > 128) SHARED.remove(SHARED.keySet().iterator().next());
        return image;
    }

    private static Image draw(BimiLogo logo) {
        try {
            var artwork = new Group();
            for (BimiLogo.Path path : logo.paths()) {
                if (path.fill().equalsIgnoreCase("none")) continue;
                var shape = new SVGPath();
                shape.setContent(path.data());
                shape.setFill(Color.web(path.fill()));
                shape.setFillRule(path.evenOdd() ? FillRule.EVEN_ODD : FillRule.NON_ZERO);
                artwork.getChildren().add(shape);
            }
            if (artwork.getChildren().isEmpty()) return null;
            double scale = SIZE / logo.side();
            artwork.getTransforms().add(new Affine(scale, 0, -logo.minX() * scale, 0, scale, -logo.minY() * scale));
            var parameters = new SnapshotParameters();
            parameters.setFill(Color.TRANSPARENT);
            parameters.setViewport(new Rectangle2D(0, 0, SIZE, SIZE));
            return new Group(artwork).snapshot(parameters, new WritableImage(SIZE, SIZE));
        } catch (RuntimeException rejected) {
            return null;
        }
    }
}
