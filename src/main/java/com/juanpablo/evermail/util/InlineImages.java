package com.juanpablo.evermail.util;

import com.juanpablo.evermail.config.AppConstants;
import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.util.*;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** Accept only bounded raster images, never SVG, file paths, or remote URLs. */
public final class InlineImages {
    public record ImageInfo(String format, long pixels) { }
    public record Validated(String uri, long pixels) { }
    // Only hashes/dimensions, no image bytes or identities. Avoid decoding again on each progress update.
    private static final Map<String, ImageInfo> VERIFIED = Collections.synchronizedMap(
            new LinkedHashMap<>(64, .75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String,ImageInfo> entry) { return size() > 64; }
            });
    private InlineImages() { }

    public static ImageInfo inspect(byte[] bytes) {
        if (bytes.length == 0 || bytes.length > AppConstants.MAX_INLINE_IMAGE_BYTES) return null;
        try {
            String hash = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes));
            ImageInfo cached = VERIFIED.get(hash);
            if (cached != null) return cached;
            try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return null;
            var reader = readers.next();
            try {
                reader.setInput(input, false, true);
                String format = reader.getFormatName().toLowerCase(java.util.Locale.ROOT);
                if (!Set.of("png", "jpeg", "jpg", "gif").contains(format)) return null;
                int frames = format.equals("gif") ? reader.getNumImages(true) : 1;
                if (frames < 1 || frames > 32) return null;
                long pixels = 0;
                int canvasWidth = 0, canvasHeight = 0;
                if (format.equals("gif")) {
                    if (bytes.length < 10) return null;
                    int width = (bytes[6] & 255) | (bytes[7] & 255) << 8;
                    int height = (bytes[8] & 255) | (bytes[9] & 255) << 8;
                    if (!bounded(width, height) || (long) width * height * frames > 8_000_000) return null;
                    pixels = (long) width * height * frames;
                    canvasWidth = width; canvasHeight = height;
                }
                long framePixels = 0;
                for (int i = 0; i < frames; i++) {
                    int width = reader.getWidth(i), height = reader.getHeight(i);
                    if (!bounded(width, height)) return null;
                    if (format.equals("gif")) {
                        var tree = (javax.imageio.metadata.IIOMetadataNode) reader.getImageMetadata(i).getAsTree("javax_imageio_gif_image_1.0");
                        var descriptor = (javax.imageio.metadata.IIOMetadataNode) tree.getElementsByTagName("ImageDescriptor").item(0);
                        int left = Integer.parseInt(descriptor.getAttribute("imageLeftPosition"));
                        int top = Integer.parseInt(descriptor.getAttribute("imageTopPosition"));
                        if (left < 0 || top < 0 || (long) left + width > canvasWidth || (long) top + height > canvasHeight) return null;
                    }
                    framePixels += (long) width * height;
                    if (framePixels > 8_000_000) return null;
                }
                // Decode only after all dimensions have passed. A signature/header is insufficient.
                for (int i = 0; i < frames; i++) {
                    var decoded = reader.read(i);
                    if (decoded == null) return null;
                    decoded.flush();
                }
                ImageInfo info = new ImageInfo(format.equals("jpg") ? "jpeg" : format, Math.max(pixels, framePixels));
                VERIFIED.put(hash, info);
                return info;
            } finally { reader.dispose(); }
            }
        } catch (Exception | StackOverflowError ignored) { return null; }
    }

    private static boolean bounded(int width, int height) {
        return width > 0 && height > 0 && width <= 4096 && height <= 4096 && (long) width * height <= 8_000_000;
    }
    public static String dataUri(byte[] bytes) {
        ImageInfo info = inspect(bytes);
        return info == null ? null : "data:image/" + info.format() + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }
    public static Validated inspectDataUri(String uri) {
        if (uri == null || uri.length() > AppConstants.MAX_INLINE_IMAGE_BYTES * 4 / 3 + 100
                || !uri.startsWith("data:image/")) return null;
        int split = uri.indexOf(',');
        if (split < 0 || !Set.of("data:image/png;base64", "data:image/jpeg;base64", "data:image/gif;base64")
                .contains(uri.substring(0, split))) return null;
        try {
            byte[] bytes = Base64.getDecoder().decode(uri.substring(split + 1));
            ImageInfo info = inspect(bytes);
            if (info == null) return null;
            return new Validated("data:image/" + info.format() + ";base64," + Base64.getEncoder().encodeToString(bytes), info.pixels());
        } catch (IllegalArgumentException ignored) { return null; }
    }
    public static String validateDataUri(String uri) {
        Validated image = inspectDataUri(uri);
        return image == null ? null : image.uri();
    }
}
