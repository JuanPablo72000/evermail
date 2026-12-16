package com.juanpablo.evermail.util;

import com.juanpablo.evermail.config.AppConstants;
import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.model.MailAttachment;
import com.sun.jna.platform.win32.KnownFolders;
import com.sun.jna.platform.win32.Shell32Util;
import jakarta.mail.*;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.MimeUtility;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Lists PDF, PNG, JPEG, GIF and WebP attachments from IMAP BODYSTRUCTURE.
 * <p>Opening a message reads attachment metadata. Only a download request reads the selected file.
 * <p>The reader checks the MIME part, filename and file signature before saving up to 25 MiB of decoded data.
 * <p>These checks do not detect malware. Evermail never opens the saved file automatically.
 * @see com.juanpablo.evermail.service.InboxService#download
 */
public final class AttachmentDownloads {
    private static final int LIMIT = 25 * 1024 * 1024;
    private static final Pattern DEVICE = Pattern.compile(
            "(?i)^(con|prn|aux|nul|com[0-9¹²³]|lpt[0-9¹²³]) *(\\.|$)");
    private AttachmentDownloads() {}

    static MailAttachment describe(Part part, String path) {
        try {
            String type = new ContentType(part.getContentType()).getBaseType().toLowerCase(Locale.ROOT);
            if (!type.equals("application/pdf") && !type.equals("application/octet-stream")
                    && !type.startsWith("image/")) return null;
            String name = part.getFileName();
            if (!Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition())
                    && (name == null || Part.INLINE.equalsIgnoreCase(part.getDisposition())
                    || part instanceof jakarta.mail.internet.MimePart mime && mime.getContentID() != null)) return null;
            if (name == null) name = "";
            if (name.contains("=?")) name = MimeUtility.decodeText(name);
            name = name.substring(1 + Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')));
            int dot = name.lastIndexOf('.');
            String ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
            String suffix = switch (type) {
                case "application/pdf" -> "pdf";
                case "image/png" -> "png";
                case "image/jpeg", "image/jpg" -> ext.equals("jpeg") ? "jpeg" : "jpg";
                case "image/gif" -> "gif";
                case "image/webp" -> "webp";
                case "application/octet-stream" -> dot >= 0 && Set.of("pdf","png","jpg","jpeg","gif","webp").contains(ext) ? ext : null;
                default -> null;
            };
            if (suffix == null) return null;
            String stem = (dot < 0 ? name : name.substring(0, dot))
                    .replaceAll("[^\\p{L}\\p{N} ._()-]", "_").strip();
            if (stem.length() > 100) stem = stem.substring(0, 100);
            if (stem.isEmpty() || stem.startsWith(".") || DEVICE.matcher(stem).find()) stem = "adjunto";
            return new MailAttachment(path, stem + "." + suffix);
        } catch (UnsupportedEncodingException | MessagingException | IllegalArgumentException invalid) {
            return null;
        }
    }

    /**
     * Saves one attachment in the Windows Downloads folder.
     * <p>Existing files keep their names. A duplicate gets a numeric suffix. The temporary file is removed on failure.
     * <p>On supported volumes the saved file carries the Windows Internet zone marker.
     * @param message the remote message selected by the reader
     * @param file the part path and sanitized name listed for this message
     * @param deadline the time and cancellation budget for the transfer
     * @return the filename actually saved, including any numeric suffix
     * @throws Exception if retrieval, validation or writing fails or the request is cancelled
     */
    public static String download(Message message, MailAttachment file, Deadline deadline) throws Exception {
        Path directory = Path.of(Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_Downloads));
        return save(message, file, directory, deadline);
    }

    static String save(Part part, MailAttachment file, Path directory, Deadline deadline) throws Exception {
        deadline.check();
        if (!file.path().isEmpty()) {
            String[] steps = file.path().split("/");
            if (steps.length > 31) throw new IOException("Invalid MIME depth");
            for (int i = 1; i < steps.length; i++) {
                deadline.check();
                if (!part.isMimeType("multipart/*")) throw new IOException("Missing multipart");
                Multipart multi = (Multipart) part.getContent();
                if (multi.getCount() > AppConstants.MAX_MIME_PARTS) throw new IOException("Too many parts");
                part = multi.getBodyPart(Integer.parseInt(steps[i]));
            }
        }
        if (!file.equals(describe(part, file.path()))) throw new IOException("Attachment changed");
        Path temp = Files.createTempFile(directory, "evermail-", ".part");
        try {
            try (InputStream input = part.getInputStream(); OutputStream output = Files.newOutputStream(temp)) {
                byte[] header = input.readNBytes(12);
                if (!matches(file.name(), header)) throw new IOException("Invalid file signature");
                output.write(header);
                int total = header.length;
                byte[] buffer = new byte[32768];
                for (int n; (n = input.read(buffer)) != -1;) {
                    deadline.check();
                    if ((total += n) > LIMIT) throw new IOException("Attachment too large");
                    output.write(buffer, 0, n);
                }
            }
            // Preserve Windows Internet Zone warnings on volumes supporting alternate streams.
            var attributes = Files.getFileAttributeView(temp, java.nio.file.attribute.UserDefinedFileAttributeView.class);
            if (com.sun.jna.Platform.isWindows() && attributes != null
                    && Files.getFileStore(temp).supportsFileAttributeView("user")) {
                attributes.write("Zone.Identifier", java.nio.charset.StandardCharsets.US_ASCII.encode("[ZoneTransfer]\r\nZoneId=3\r\n"));
            }
            int dot = file.name().lastIndexOf('.');
            for (int i = 0; i < 1000; i++) {
                deadline.check();
                String name = i == 0 ? file.name() : file.name().substring(0, dot) + " (" + i + ")" + file.name().substring(dot);
                try {
                    Files.move(temp, directory.resolve(name));
                    return name;
                } catch (FileAlreadyExistsException duplicate) {
                    // Try the next suffix without replacing any user file.
                }
            }
            throw new IOException("No available filename");
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static boolean matches(String name, byte[] header) {
        String magic = new String(header, java.nio.charset.StandardCharsets.ISO_8859_1);
        return switch (name.substring(name.lastIndexOf('.') + 1)) {
            case "pdf" -> magic.startsWith("%PDF-");
            case "png" -> magic.startsWith("\u0089PNG\r\n\u001a\n");
            case "jpg", "jpeg" -> magic.startsWith("\u00ff\u00d8\u00ff");
            case "gif" -> magic.startsWith("GIF87a") || magic.startsWith("GIF89a");
            case "webp" -> magic.startsWith("RIFF") && magic.startsWith("WEBP", 8);
            default -> false;
        };
    }
}
