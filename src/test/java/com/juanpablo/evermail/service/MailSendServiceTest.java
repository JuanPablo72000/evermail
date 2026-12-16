package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.AppConstants;
import com.juanpablo.evermail.dao.Sql;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.repository.DatabaseMigrator;
import com.juanpablo.evermail.support.BackendFixture;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class MailSendServiceTest extends BackendFixture {
    @Test
    void sendsTheOriginalBytesAndUnicodeFilenameWithoutExposingBcc() throws Exception {
        byte[] bytes = {0, 1, 10, 13, (byte) 0xff};
        Path pdf = Files.write(directory.resolve("Revisión del año – gráfico.PDF"), bytes);
        Path markdown = Files.writeString(directory.resolve("notas.md"), "# Texto\n");
        UUID id = UUID.randomUUID();
        ComposeRequest request = new ComposeRequest(id, account.getId(), "Informe", "",
                List.of(recipient("target@example.com", RecipientType.TO), recipient("blind@example.com", RecipientType.BCC)),
                List.of(pdf, markdown));
        assertEquals(DeliveryState.RECORDED, sender.send(request, budget()).getState());

        // Serialize the same bytes the SMTP transport receives, even if the source is now gone.
        Files.delete(pdf);
        var session = Session.getInstance(new Properties());
        var outgoing = SmtpMessage.create(session, account.getEmail(), outbox.find(account.getId(), id), gateway.lastAttachments);
        assertEquals(Set.of("target@example.com", "blind@example.com"),
                Arrays.stream(outgoing.envelope()).map(Object::toString).collect(java.util.stream.Collectors.toSet()));
        var wire = new ByteArrayOutputStream();
        outgoing.mime().writeTo(wire);
        var message = new MimeMessage(session, new ByteArrayInputStream(wire.toByteArray()));
        assertNull(message.getHeader("Bcc"));
        assertEquals("<" + id + "@evermail.local>", message.getMessageID());
        assertTrue(message.isMimeType("multipart/mixed"));
        var mixed = (MimeMultipart) message.getContent();
        assertEquals(3, mixed.getCount());
        assertTrue(mixed.getBodyPart(0).isMimeType("text/plain"));
        assertEquals("", mixed.getBodyPart(0).getContent());
        var attachment = mixed.getBodyPart(1);
        assertEquals(Part.ATTACHMENT, attachment.getDisposition());
        assertEquals(pdf.getFileName().toString(), attachment.getFileName());
        assertTrue(attachment.isMimeType("application/pdf"));
        assertArrayEquals(bytes, attachment.getInputStream().readAllBytes());
        assertTrue(mixed.getBodyPart(2).isMimeType("text/markdown"));
        assertArrayEquals(Files.readAllBytes(markdown), mixed.getBodyPart(2).getInputStream().readAllBytes());
    }

    @Test
    void rejectsMissingFilesAndOversizedCombinedAttachmentsBeforeRecordingAnAttempt() throws Exception {
        ComposeRequest missing = withFiles(request(UUID.randomUUID()), directory.resolve("missing.pdf"));
        var unreadable = assertThrows(AttachmentException.class, () -> sender.send(missing, budget()));
        assertEquals(ErrorCode.ATTACHMENT_NOT_FOUND, unreadable.getErrorCode());
        Path first = directory.resolve("first.zip"), second = directory.resolve("second.7z");
        try (var a = new RandomAccessFile(first.toFile(), "rw"); var b = new RandomAccessFile(second.toFile(), "rw")) {
            a.setLength(AppConstants.MAX_OUTGOING_ATTACHMENT_BYTES / 2);
            b.setLength(AppConstants.MAX_OUTGOING_ATTACHMENT_BYTES / 2 + 1);
        }
        ComposeRequest tooLarge = withFiles(request(UUID.randomUUID()), first, second);
        var oversized = assertThrows(AttachmentException.class, () -> sender.send(tooLarge, budget()));
        assertEquals(ErrorCode.ATTACHMENT_TOO_LARGE, oversized.getErrorCode());
        assertEquals(0, gateway.submissions.get());
        assertEquals(0, count("outbox_message"));
    }

    @Test
    void sameSubmissionCannotSendChangedAttachments() throws Exception {
        Path file = Files.writeString(directory.resolve("notes.txt"), "first");
        ComposeRequest request = withFiles(request(UUID.randomUUID()), file);
        sender.send(request, budget());
        assertEquals(DeliveryState.RECORDED, sender.send(request, budget()).getState());
        assertEquals(1, count("outbox_attachment_fingerprint"));
        Files.writeString(file, "other");
        var conflict = assertThrows(ValidationException.class, () -> sender.send(request, budget()));
        assertEquals(ErrorCode.IDEMPOTENCY_CONFLICT, conflict.getErrorCode());
        assertEquals(1, gateway.submissions.get());
    }

    @Test
    void schemaSixPreservesTheIdempotencyOfVersionFiveSubmissions() throws Exception {
        ComposeRequest old = request(UUID.randomUUID());
        var sent = sender.send(old, budget());
        transactions.write(c -> {
            Sql.update(c, "DROP TABLE outbox_attachment_fingerprint");
            Sql.update(c, "PRAGMA user_version=5");
            return null;
        });
        new DatabaseMigrator(transactions).migrate();
        assertEquals(sent.getSentMailId(), sender.send(old, budget()).getSentMailId());
        assertEquals(1, gateway.submissions.get());
        assertEquals(0, count("outbox_attachment_fingerprint"));
    }

    private static ComposeRequest withFiles(ComposeRequest request, Path... files) {
        return new ComposeRequest(request.getSubmissionId(), request.getAccountId(), request.getSubject(),
                request.getPlainText(), request.getRecipients(), List.of(files));
    }

    @Test
    void successfulSubmissionIsIdempotentAndNotInInbox() throws Exception {
        ComposeRequest request = request(UUID.randomUUID());
        SendResult first = sender.send(request, budget());
        SendResult second = sender.send(request, budget());
        assertEquals(DeliveryState.RECORDED, first.getState());
        assertEquals(first.getSentMailId(), second.getSentMailId());
        assertEquals(1, gateway.submissions.get());
        assertEquals(1, count("mail"));
        assertTrue(mails.readInbox(account.getId(), null, 50).getItems().isEmpty());
        assertEquals("Private body", mails.readContent(account.getId(), first.getSentMailId()).getPlainText());
    }

    @Test
    void duplicateRecipientsInDifferentRolesFailBeforeSmtp() {
        ComposeRequest request = new ComposeRequest(UUID.randomUUID(), account.getId(), "", "",
                List.of(recipient("one@example.com", RecipientType.TO), recipient("one@example.com", RecipientType.CC)));
        assertThrows(ValidationException.class, () -> sender.send(request, budget()));
        assertEquals(0, gateway.submissions.get());
    }

    @Test
    void duplicateRecipientsSameRoleAreConsolidated() throws Exception {
        ComposeRequest request = new ComposeRequest(UUID.randomUUID(), account.getId(), "", "",
                List.of(recipient("one@EXAMPLE.com", RecipientType.TO), recipient("one@example.com", RecipientType.TO)));
        sender.send(request, budget());
        assertEquals(1, count("mail_recipient"));
    }

    @Test
    void ambiguousNetworkFailureNeverResends() throws Exception {
        gateway.throwDuringSend = true;
        ComposeRequest request = request(UUID.randomUUID());
        assertEquals(DeliveryState.UNKNOWN, sender.send(request, budget()).getState());
        assertEquals(DeliveryState.UNKNOWN, sender.send(request, budget()).getState());
        sender.recover(account.getId());
        assertEquals(1, gateway.submissions.get());
        assertEquals(0, count("mail"));
    }

    @Test
    void acceptedSmtpWithLocalFailureRecoversWithoutAnotherDelivery() throws Exception {
        transactions.write(c -> { Sql.update(c, "CREATE TRIGGER fail_sent BEFORE INSERT ON mail BEGIN SELECT RAISE(ABORT,'test'); END"); return null; });
        ComposeRequest request = request(UUID.randomUUID());
        SendResult pending = sender.send(request, budget());
        assertEquals(DeliveryState.ACCEPTED, pending.getState());
        assertEquals(ErrorCode.LOCAL_SAVE_PENDING, pending.getError());
        assertEquals(0, count("mail"));
        assertEquals(0, count("mail_recipient"));
        transactions.write(c -> { Sql.update(c, "DROP TRIGGER fail_sent"); return null; });
        sender.recover(account.getId());
        assertEquals(DeliveryState.RECORDED, outbox.find(account.getId(), request.getSubmissionId()).getState());
        assertEquals(1, gateway.submissions.get());
        assertEquals(1, count("mail"));
    }

    @Test
    void failedAcknowledgementWriteLeavesRecoverableUnknown() throws Exception {
        transactions.write(c -> { Sql.update(c, "CREATE TRIGGER fail_ack BEFORE UPDATE OF state ON outbox_message WHEN NEW.state='ACCEPTED' BEGIN SELECT RAISE(ABORT,'test'); END"); return null; });
        ComposeRequest request = request(UUID.randomUUID());
        assertEquals(DeliveryState.UNKNOWN, sender.send(request, budget()).getState());
        transactions.write(c -> { Sql.update(c, "DROP TRIGGER fail_ack"); return null; });
        sender.recover(account.getId());
        assertEquals(DeliveryState.UNKNOWN, outbox.find(account.getId(), request.getSubmissionId()).getState());
        sender.send(request, budget());
        assertEquals(1, gateway.submissions.get());
    }

    @Test
    void submissionIdCannotBeReusedForDifferentBody() throws Exception {
        ComposeRequest request = request(UUID.randomUUID());
        sender.send(request, budget());
        ComposeRequest different = new ComposeRequest(request.getSubmissionId(), request.getAccountId(), "", "changed", request.getRecipients());
        ValidationException error = assertThrows(ValidationException.class, () -> sender.send(different, budget()));
        assertEquals(ErrorCode.IDEMPOTENCY_CONFLICT, error.getErrorCode());
        assertEquals(1, gateway.submissions.get());
    }

    @Test
    void concurrentRequestsSendOnlyOnce() throws Exception {
        ComposeRequest request = request(UUID.randomUUID());
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<SendResult> a = pool.submit(() -> sender.send(request, budget()));
            Future<SendResult> b = pool.submit(() -> sender.send(request, budget()));
            assertEquals(DeliveryState.RECORDED, a.get().getState());
            assertEquals(DeliveryState.RECORDED, b.get().getState());
        }
        assertEquals(1, gateway.submissions.get());
    }

    @Test
    void interruptedSendingIsMarkedUnknownAtStartup() throws Exception {
        ComposeRequest request = request(UUID.randomUUID());
        outbox.prepare(request);
        assertTrue(outbox.claim(account.getId(), request.getSubmissionId()));
        sender.recover(account.getId());
        assertEquals(DeliveryState.UNKNOWN, outbox.find(account.getId(), request.getSubmissionId()).getState());
        assertEquals(0, gateway.submissions.get());
    }
}
