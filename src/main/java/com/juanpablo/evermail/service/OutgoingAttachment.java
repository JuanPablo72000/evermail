package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.AppConstants;
import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.exception.AttachmentException;
import com.juanpablo.evermail.exception.ErrorCode;
import com.juanpablo.evermail.exception.EvermailException;
import com.juanpablo.evermail.model.AttachmentFormat;
import jakarta.mail.util.ByteArrayDataSource;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/** The bytes and filename captured before SMTP, independent of later changes to the source file. */
public final class OutgoingAttachment {
    private final String name;
    private final byte[] content;

    private OutgoingAttachment(String name, byte[] content) {
        this.name = name;
        this.content = content;
    }

    String name() { return name; }

    ByteArrayDataSource dataSource() {
        return new ByteArrayDataSource(content, AttachmentFormat.forName(name).mediaType());
    }

    static List<OutgoingAttachment> readAll(List<Path> paths, Deadline deadline) throws EvermailException {
        int remaining = AppConstants.MAX_OUTGOING_ATTACHMENT_BYTES;
        List<OutgoingAttachment> attachments = new ArrayList<>(paths.size());
        for (Path path : paths) {
            OutgoingAttachment attachment = read(path, remaining, deadline);
            attachments.add(attachment);
            remaining -= attachment.content.length;
        }
        return List.copyOf(attachments);
    }

    private static OutgoingAttachment read(Path path, int remaining, Deadline deadline) throws EvermailException {
        deadline.check();
        Path leaf = path.getFileName();
        if (leaf == null || leaf.toString().isBlank() || leaf.toString().codePoints().anyMatch(Character::isISOControl)) {
            throw new AttachmentException(ErrorCode.ATTACHMENT_INVALID_NAME);
        }
        try {
            var before = Files.readAttributes(path, BasicFileAttributes.class);
            if (!before.isRegularFile()) throw new AttachmentException(ErrorCode.ATTACHMENT_NOT_FOUND);
            if (before.size() > remaining) throw new AttachmentException(ErrorCode.ATTACHMENT_TOO_LARGE);

            byte[] content = new byte[(int) before.size()];
            try (var input = Files.newInputStream(path)) {
                int offset = 0;
                while (offset < content.length) {
                    deadline.check();
                    int bytes = input.read(content, offset, Math.min(64 * 1024, content.length - offset));
                    if (bytes == -1) throw new AttachmentException(ErrorCode.ATTACHMENT_CHANGED);
                    offset += bytes;
                }
                deadline.check();
                if (input.read() != -1) throw new AttachmentException(ErrorCode.ATTACHMENT_CHANGED);
            }
            var after = Files.readAttributes(path, BasicFileAttributes.class);
            if (before.size() != after.size() || !before.lastModifiedTime().equals(after.lastModifiedTime())
                    || !Objects.equals(before.fileKey(), after.fileKey())) {
                throw new AttachmentException(ErrorCode.ATTACHMENT_CHANGED);
            }
            deadline.check();
            return new OutgoingAttachment(leaf.toString(), content);
        } catch (IOException | SecurityException failure) {
            deadline.check();
            throw new AttachmentException(ErrorCode.ATTACHMENT_NOT_FOUND, failure);
        }
    }

    static String fingerprint(List<OutgoingAttachment> attachments) {
        if (attachments.isEmpty()) return null;
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        for (OutgoingAttachment attachment : attachments) {
            byte[] name = attachment.name.getBytes(StandardCharsets.UTF_8);
            digest.update(ByteBuffer.allocate(8).putInt(name.length).putInt(attachment.content.length).array());
            digest.update(name);
            digest.update(attachment.content);
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
