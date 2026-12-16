package com.juanpablo.evermail.ui;

import com.juanpablo.evermail.model.BimiLogo;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import javafx.geometry.Rectangle2D;
import javafx.scene.Group;
import javafx.scene.SnapshotParameters;
import javafx.scene.image.Image;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Paint;
import javafx.scene.paint.Stop;
import javafx.scene.shape.FillRule;
import javafx.scene.shape.SVGPath;
import javafx.scene.transform.Affine;

/** Paint only normalized paths. The original SVG document never reaches JavaFX or WebView. */
final class BimiThumbnail {
    private static final int SIZE = 64;
    private static final Map<String, Optional<Image>> SHARED = new LinkedHashMap<>(16, .75f, true);

    private BimiThumbnail() { }

    static void clear() { SHARED.clear(); }

    static Image get(BimiLogo logo) {
        var known = SHARED.get(logo.key());
        if (known != null) return known.orElse(null);
        Image image = draw(logo);
        if (image != null && image.isError()) image = null;
        SHARED.put(logo.key(), Optional.ofNullable(image));
        if (SHARED.size() > 48) SHARED.remove(SHARED.keySet().iterator().next());
        return image;
    }

    private static Image draw(BimiLogo logo) {
        try {
            var artwork = new Group();
            for (BimiLogo.Path path : logo.paths()) {
                if ("none".equalsIgnoreCase(path.fill())) continue;
                var shape = new SVGPath();
                shape.setContent(path.data());
                shape.setFill(paint(path));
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

    private static Paint paint(BimiLogo.Path path) {
        var gradient = path.gradient();
        if (gradient == null) return Color.web(path.fill());
        var stops = gradient.stops().stream().map(stop ->
                new Stop(stop.offset(), Color.web(stop.color(), stop.opacity()))).toList();
        return new LinearGradient(gradient.x1(), gradient.y1(), gradient.x2(), gradient.y2(),
                true, CycleMethod.NO_CYCLE, stops);
    }
}
