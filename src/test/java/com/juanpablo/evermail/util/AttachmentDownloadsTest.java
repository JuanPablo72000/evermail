package com.juanpablo.evermail.util;

import com.juanpablo.evermail.config.*;
import com.juanpablo.evermail.model.MailAttachment;
import jakarta.mail.*;
import jakarta.mail.internet.*;
import jakarta.mail.util.ByteArrayDataSource;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class AttachmentDownloadsTest {
    @TempDir Path directory;
    private final Deadline deadline = Deadline.after(AppConstants.CONTENT_BUDGET);

    private MimeBodyPart file(String name, String type, byte[] data) throws Exception {
        MimeBodyPart part = new MimeBodyPart();
        part.setDataHandler(new jakarta.activation.DataHandler(new ByteArrayDataSource(data, type)));
        part.setFileName(name);
        part.setDisposition(Part.ATTACHMENT);
        return part;
    }

    private MimeMessage message(MimeBodyPart... files) throws Exception {
        Session session = Session.getInstance(new Properties());
        MimeMessage message = new MimeMessage(session);
        MimeMultipart mixed = new MimeMultipart();
        MimeBodyPart text = new MimeBodyPart();
        text.setText("Mensaje");
        mixed.addBodyPart(text);
        MimeMultipart nested = new MimeMultipart();
        for (var file : files) nested.addBodyPart(file);
        MimeBodyPart container = new MimeBodyPart();
        container.setContent(nested);
        mixed.addBodyPart(container);
        message.setContent(mixed);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        message.writeTo(out);
        return new MimeMessage(session, new ByteArrayInputStream(out.toByteArray()));
    }

    @Test void savesOnlySelectedFileAndPreservesDuplicates() throws Exception {
        byte[] pdf = "%PDF-1.7\nexample\n%%EOF".getBytes();
        byte[] png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAAB");
        var inline = file("logo.png", "image/png", png);
        inline.setDisposition(Part.INLINE);
        inline.setContentID("<logo>");
        var mail = message(file("../factura.pdf","application/pdf",pdf), inline,
                file("foto.png","application/octet-stream",png), file("sample.exe","application/octet-stream",pdf));
        var body = HybridMime.extract(mail, deadline);
        assertEquals("Mensaje", body.getPlainText());
        assertEquals(List.of(new MailAttachment("/1/0","factura.pdf"),
                new MailAttachment("/1/2","foto.png")), body.getAttachments());
        Files.writeString(directory.resolve("factura.pdf"), "original");
        assertEquals("factura (1).pdf", AttachmentDownloads.save(mail, body.getAttachments().getFirst(), directory, deadline));
        assertEquals("original", Files.readString(directory.resolve("factura.pdf")));
        assertArrayEquals(pdf, Files.readAllBytes(directory.resolve("factura (1).pdf")));
        AttachmentDownloads.save(mail, body.getAttachments().getLast(), directory, deadline);
        assertArrayEquals(png, Files.readAllBytes(directory.resolve("foto.png")));
    }

    @Test void rejectsOversizedDecodedStreamAndRemovesPartialDownload() throws Exception {
        var file = new MimeBodyPart() {
            @Override public InputStream getInputStream() {
                return new SequenceInputStream(new ByteArrayInputStream("%PDF-1.7".getBytes()),
                        new InputStream() {
                            public int read() { return 0; }
                            public int read(byte[] bytes, int offset, int length) { return length; }
                        });
            }
        };
        file.setHeader("Content-Type", "application/pdf");
        file.setDisposition(Part.ATTACHMENT);
        file.setFileName("large.pdf");
        var metadata = AttachmentDownloads.describe(file, "");
        IOException failure = assertThrows(IOException.class,
                () -> AttachmentDownloads.save(file, metadata, directory, deadline));
        assertEquals("Attachment too large", failure.getMessage());
        try (var files = Files.list(directory)) { assertEquals(0, files.count()); }
    }

    @Test void rejectsInvalidSignatureAndForgedNameWithoutLeavingFiles() throws Exception {
        var mail = message(file("CON.pdf","application/pdf","MZ invalid".getBytes()));
        var file = HybridMime.extract(mail, deadline).getAttachments().getFirst();
        assertEquals("adjunto.pdf", file.name());
        assertThrows(IOException.class, () -> AttachmentDownloads.save(mail, file, directory, deadline));
        assertThrows(IOException.class, () -> AttachmentDownloads.save(mail,
                new MailAttachment(file.path(), "../x.pdf"), directory, deadline));
        try (var files = Files.list(directory)) { assertEquals(0, files.count()); }
    }
}
