package com.juanpablo.evermail.ui;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.ref.WeakReference;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import javafx.beans.value.ObservableValue;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.Region;
import javafx.scene.shape.Rectangle;
import javafx.stage.Window;

/** An original design asset in a resizable native layout slot. */
public final class FigmaImage extends Region {
    private record DecodeSize(URL resource, int width) { }

    // The UI thread owns this cache. Only controls displaying an asset keep its pixels alive.
    private static final Map<DecodeSize, WeakReference<Image>> DECODED = new HashMap<>();
    private final ImageView image = new ImageView();
    private final ObservableValue<Number> renderScaleX = sceneProperty().flatMap(Scene::windowProperty)
            .flatMap(Window::renderScaleXProperty);
    private final ObservableValue<Number> renderScaleY = sceneProperty().flatMap(Scene::windowProperty)
            .flatMap(Window::renderScaleYProperty);
    private String source;
    private URL resource;
    private int sourceWidth, sourceHeight, decodedWidth;
    private boolean fitHeightOnly;

    public FigmaImage() {
        Rectangle clip = new Rectangle();
        clip.widthProperty().bind(widthProperty());
        clip.heightProperty().bind(heightProperty());
        setClip(clip);
        image.setPreserveRatio(true);
        image.setSmooth(true);
        setMouseTransparent(true);
        getChildren().add(image);
        renderScaleX.addListener(observable -> requestLayout());
        renderScaleY.addListener(observable -> requestLayout());
    }
    public String getSource() { return source; }
    public boolean isFitHeightOnly() { return fitHeightOnly; }
    public void setFitHeightOnly(boolean value) { fitHeightOnly = value; requestLayout(); }
    public void setSource(String source) {
        if (Objects.equals(this.source, source)) return;
        resource = Objects.requireNonNull(getClass().getResource("/com/juanpablo/evermail/images/figma/" + source));
        this.source = source;
        sourceWidth = 0;
        decodedWidth = 0;
        image.setImage(null);
        requestLayout();
    }

    @Override protected void layoutChildren() {
        double width = Math.max(0, getWidth() - snappedLeftInset() - snappedRightInset());
        double height = Math.max(0, getHeight() - snappedTopInset() - snappedBottomInset());
        if (resource != null && width > 0 && height > 0) updateImage(width, height);
        image.setFitWidth(fitHeightOnly ? 0 : width);
        image.setFitHeight(height);
        image.relocate(snappedLeftInset() + (width - image.getBoundsInLocal().getWidth()) / 2,
                snappedTopInset() + (height - image.getBoundsInLocal().getHeight()) / 2);
    }

    private void updateImage(double width, double height) {
        if (sourceWidth == 0) {
            // The bundled assets are PNGs. Their IHDR gives the size without decoding the bitmap.
            try (var header = new DataInputStream(resource.openStream())) {
                header.skipNBytes(16);
                sourceWidth = header.readInt();
                sourceHeight = header.readInt();
            } catch (IOException e) {
                throw new UncheckedIOException("Could not read image dimensions for " + source, e);
            }
        }
        double fit = height / sourceHeight;
        if (!fitHeightOnly) fit = Math.min(fit, width / sourceWidth);
        Window window = getScene() == null ? null : getScene().getWindow();
        double scale = window == null ? 1 : Math.max(window.getRenderScaleX(), window.getRenderScaleY());
        int needed = (int) Math.ceil(Math.min(sourceWidth, sourceWidth * fit * scale));
        // Use buckets so resizing a pane by a pixel does not decode the image again.
        int targetWidth = Math.min(sourceWidth, Math.max(1, Integer.highestOneBit(needed - 1) * 2));
        if (targetWidth == decodedWidth) return;

        var key = new DecodeSize(resource, targetWidth);
        WeakReference<Image> reference = DECODED.get(key);
        Image decoded = reference == null ? null : reference.get();
        if (decoded == null) {
            DECODED.values().removeIf(value -> value.get() == null);
            decoded = new Image(resource.toExternalForm(), targetWidth, 0, true, true);
            DECODED.put(key, new WeakReference<>(decoded));
        }
        decodedWidth = targetWidth;
        image.setImage(decoded);
    }
}
