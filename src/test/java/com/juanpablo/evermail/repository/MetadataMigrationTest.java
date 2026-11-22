package com.juanpablo.evermail.repository;

import com.juanpablo.evermail.dao.*;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.support.BackendFixture;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class MetadataMigrationTest extends BackendFixture {
    @Test void protectsExistingInboxHeadersWithoutReplacingTheBody() throws Exception {
        mails.saveInboxPage(account.getId(), page(1, 1, 1, false));
        UUID id = mails.readInbox(account.getId(), null, 50).getItems().getFirst().getId();
        mails.saveContent(account.getId(), id, new RemoteMailContent("Saved body", List.of()));
        transactions.write(c -> {
            Sql.update(c, "UPDATE mail SET subject=?,message_id=?,sender_email=?,sender_name=?,metadata_version=0 WHERE id_mail=?",
                    "OLD INBOX PRIVATE", "<private-id@example.com>", "private-sender@example.com", "Private Sender", id);
            new RecipientDAO().replace(c, id, List.of(recipient("private-reader@example.com", RecipientType.TO)), false);
            return null;
        });
        new MetadataMigration(transactions, security, keys).migrate(budget());
        assertEquals("OLD INBOX PRIVATE", mails.findHeader(account.getId(), id).getSubject());
        assertEquals("private-sender@example.com", mails.findHeader(account.getId(), id).getSenderEmail());
        assertEquals("Saved body", mails.readContent(account.getId(), id).getPlainText());
        String disk = Files.readString(directory.resolve("test.db"), StandardCharsets.ISO_8859_1);
        assertFalse(disk.contains("OLD INBOX PRIVATE"));
        assertFalse(disk.contains("private-reader@example.com"));
        assertFalse(disk.contains("private-sender@example.com"));
    }

    @Test void missingKeyPreservesOriginalMetadataForLaterRecovery() throws Exception {
        var message = outbox.prepare(request(UUID.randomUUID()));
        transactions.write(c -> {
            Sql.update(c, "UPDATE outbox_message SET subject=?,metadata_version=0 WHERE id_outbox=?", "recoverable subject", message.getId());
            new RecipientDAO().replace(c, message.getId(), List.of(recipient("recoverable@example.com", RecipientType.BCC)), true);
            return null;
        });
        var key = keys.values.remove(account.getKeyRef());
        try {
            assertThrows(com.juanpablo.evermail.exception.EvermailException.class,
                    () -> new MetadataMigration(transactions, security, keys).migrate(budget()));
            assertEquals("recoverable subject", transactions.read(c -> Sql.one(c, "SELECT subject FROM outbox_message WHERE id_outbox=?", r -> r.getString(1), message.getId())));
        } finally { keys.values.put(account.getKeyRef(), key); }
        new MetadataMigration(transactions, security, keys).migrate(budget());
        assertEquals("recoverable@example.com", outbox.find(account.getId(), message.getId()).getRecipients().getFirst().getEmail());
    }

    @Test void migratesOldMetadataAtomicallyPreservingBodiesAndDeliveryState() throws Exception {
        var message = outbox.prepare(request(UUID.randomUUID()));
        UUID id = message.getId();
        String cipher = transactions.read(c -> Sql.one(c, "SELECT body_cipher FROM outbox_message WHERE id_outbox=?", r -> r.getString(1), id));
        transactions.write(c -> {
            Sql.update(c, "UPDATE outbox_message SET subject=?,metadata_version=0 WHERE id_outbox=?", "OLD PRIVATE SUBJECT", id);
            new RecipientDAO().replace(c, id, List.of(recipient("old-hidden@example.com", RecipientType.BCC)), true);
            return null;
        });
        var migration = new MetadataMigration(transactions, security, keys);
        migration.migrate(budget()); migration.migrate(budget());
        var recovered = outbox.find(account.getId(), id);
        assertEquals("OLD PRIVATE SUBJECT", recovered.getSubject());
        assertEquals("old-hidden@example.com", recovered.getRecipients().getFirst().getEmail());
        assertEquals(message.getPlainText(), recovered.getPlainText());
        assertEquals(DeliveryState.PENDING, recovered.getState());
        assertEquals(cipher, transactions.read(c -> Sql.one(c, "SELECT body_cipher FROM outbox_message WHERE id_outbox=?", r -> r.getString(1), id)));
        String disk = Files.readString(directory.resolve("test.db"), StandardCharsets.ISO_8859_1);
        assertFalse(disk.contains("OLD PRIVATE SUBJECT"));
        assertFalse(disk.contains("old-hidden@example.com"));
    }
    @Test void authenticationRejectsMovingSubjectsBetweenMessages() throws Exception {
        var first = outbox.prepare(request(UUID.randomUUID()));
        var second = outbox.prepare(request(UUID.randomUUID()));
        transactions.write(c -> {
            Sql.update(c, "UPDATE outbox_message SET subject=(SELECT subject FROM outbox_message WHERE id_outbox=?) WHERE id_outbox=?", first.getId(), second.getId());
            return null;
        });
        assertThrows(com.juanpablo.evermail.exception.EvermailException.class, () -> outbox.find(account.getId(), second.getId()));
    }
    @Test void upgradesVersionThreeSchemaWithoutDeletingRows() throws Exception {
        mails.saveInboxPage(account.getId(), page(1, 1, 2, false));
        transactions.write(c -> {
            Sql.update(c, "DROP INDEX idx_mail_metadata_pending");
            Sql.update(c, "DROP INDEX idx_outbox_metadata_pending");
            Sql.update(c, "ALTER TABLE mail DROP COLUMN metadata_version");
            Sql.update(c, "ALTER TABLE outbox_message DROP COLUMN metadata_version");
            Sql.update(c, "PRAGMA user_version=3");
            return null;
        });
        new DatabaseMigrator(transactions).migrate();
        assertEquals(2, count("mail"));
        assertEquals(5, (int) transactions.read(c -> Sql.one(c, "PRAGMA user_version", r -> r.getInt(1))));
    }
}
