package com.juanpablo.evermail.repository;

import com.juanpablo.evermail.dao.Sql;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.support.BackendFixture;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MailboxRepositoryTest extends BackendFixture {
    private RemoteInboxPage folderPage(MailFolder folder, String name, long validity, long from, long to, boolean more) {
        var messages = new ArrayList<RemoteMessage>();
        for (long uid = to; uid >= from; uid--) messages.add(new RemoteMessage(new RemoteMailHeader(
                new RemoteMailId(folder, name, validity, uid), "id", "from@example.com", "Sender",
                folder.title() + uid, Instant.EPOCH), List.of(recipient("to@example.com", RecipientType.TO))));
        return new RemoteInboxPage(folder, name, validity, from, to, messages, more);
    }
    private InboxPage read(MailFolder folder, InboxCursor cursor) throws Exception {
        return mails.readMailbox(account.getId(), folder, cursor, 50);
    }

    @Test void equalUidsAndValidityRemainIndependentAndPaginationStaysInTheFolder() throws Exception {
        for (MailFolder folder : MailFolder.values())
            mails.saveInboxPage(account.getId(), folderPage(folder, folder.name(), 7, 51, 100, true));
        var sent = read(MailFolder.SENT, null);
        assertEquals(50, sent.getItems().size());
        assertEquals(150, count("mail"));
        assertTrue(sent.getItems().stream().allMatch(h -> h.getDirection() == MailDirection.SENT));
        UUID inboxId = read(MailFolder.INBOX, null).getItems().getFirst().getId();
        assertNotEquals(inboxId, sent.getItems().getFirst().getId());
        assertEquals(ErrorCode.CURSOR_INVALID, assertThrows(EvermailException.class,
                () -> read(MailFolder.DRAFTS, sent.getNextCursor())).getErrorCode());
        mails.saveInboxPage(account.getId(), folderPage(MailFolder.SENT, "SENT", 7, 1, 50, false));
        var older = read(MailFolder.SENT, sent.getNextCursor());
        assertEquals(50, older.getItems().size());
        assertFalse(older.isHasMore());
        assertEquals(50, read(MailFolder.DRAFTS, null).getItems().size());
    }

    @Test void folderRenameAndUidValidityChangeInvalidateOnlyTheirOwnCache() throws Exception {
        for (MailFolder folder : MailFolder.values())
            mails.saveInboxPage(account.getId(), folderPage(folder, folder.name(), 7, 51, 100, true));
        var old = read(MailFolder.SENT, null);
        mails.saveInboxPage(account.getId(), folderPage(MailFolder.SENT, "Localized sent", 7, 1, 1, false));
        assertEquals(1, read(MailFolder.SENT, null).getItems().size());
        assertThrows(EvermailException.class, () -> read(MailFolder.SENT, old.getNextCursor()));
        mails.saveInboxPage(account.getId(), folderPage(MailFolder.DRAFTS, "DRAFTS", 8, 1, 1, false));
        assertEquals(50, read(MailFolder.INBOX, null).getItems().size());
        assertEquals(52, count("mail"));
    }

    @Test void draftRefreshDropsOldBodyAndEmptyRemoteFolderRemovesDeletedDrafts() throws Exception {
        var page = folderPage(MailFolder.DRAFTS, "Drafts", 1, 1, 3, false);
        mails.saveInboxPage(account.getId(), page);
        UUID id = read(MailFolder.DRAFTS, null).getItems().getFirst().getId();
        mails.saveContent(account.getId(), id, new RemoteMailContent("Old draft", List.of()));
        mails.saveMailboxPage(account.getId(), page, true);
        assertNull(mails.readContent(account.getId(), id));
        mails.saveMailboxPage(account.getId(), new RemoteInboxPage(MailFolder.DRAFTS, "Drafts", 1, 1, 1, List.of(), false), true);
        assertTrue(read(MailFolder.DRAFTS, null).getItems().isEmpty());
        assertFalse(read(MailFolder.DRAFTS, null).isHasMore());
    }

    @Test void sessionCleanupAndRemoteRemovalPreserveLocalSentAndPendingSubmissions() throws Exception {
        var sent = sender.send(request(UUID.randomUUID()), budget());
        assertEquals(DeliveryState.RECORDED, sent.getState());
        outbox.prepare(request(UUID.randomUUID()));
        for (MailFolder folder : MailFolder.values())
            mails.saveInboxPage(account.getId(), folderPage(folder, folder.name(), 1, 1, 1, false));
        UUID remoteSent = read(MailFolder.SENT, null).getItems().getFirst().getId();
        mails.clearInboxCache();
        assertEquals(2, count("mail")); // Local sent and cached provider sent are retained.
        assertEquals(2, count("outbox_message"));
        mails.remove(account.getId(), remoteSent);
        assertEquals(1, count("mail"));
        assertEquals(1, keys.values.size());
    }

    @Test void remoteSentBodiesShareCacheBudgetWithoutEvictingLocalSent() throws Exception {
        sender.send(request(UUID.randomUUID()), budget());
        mails.saveInboxPage(account.getId(), folderPage(MailFolder.SENT, "Sent", 1, 1, 100, true));
        mails.saveInboxPage(account.getId(), folderPage(MailFolder.SENT, "Sent", 1, 101, 102, true));
        List<UUID> ids = transactions.read(c -> Sql.list(c, "SELECT id_mail FROM mail WHERE remote_uid IS NOT NULL ORDER BY remote_uid",
                r -> UUID.fromString(r.getString(1))));
        for (UUID id : ids) {
            mails.saveContent(account.getId(), id, new RemoteMailContent("Cached sent body", List.of()));
            mails.retainBody(id);
        }
        assertEquals(103, count("mail"));
        assertEquals(100L, (long) transactions.read(c -> Sql.one(c, "SELECT COUNT(*) FROM mail WHERE remote_uid IS NOT NULL AND body_cipher IS NOT NULL", r -> r.getLong(1))));
        assertEquals(1L, (long) transactions.read(c -> Sql.one(c, "SELECT COUNT(*) FROM mail WHERE outbound_id IS NOT NULL AND body_cipher IS NOT NULL", r -> r.getLong(1))));
    }

    @Test void versionFourMigrationPreservesCiphertextRecipientsAndDeliveryStates() throws Exception {
        sender.send(request(UUID.randomUUID()), budget());
        mails.saveInboxPage(account.getId(), page(1, 1, 2, false));
        UUID id = mails.readInbox(account.getId(), null, 50).getItems().getFirst().getId();
        mails.saveContent(account.getId(), id, new RemoteMailContent("Encrypted saved body", List.of(recipient("reader@example.com", RecipientType.TO))));
        String body = transactions.read(c -> Sql.one(c, "SELECT body_cipher FROM mail WHERE id_mail=?", r -> r.getString(1), id));
        transactions.write(c -> {
            Sql.update(c, "DROP INDEX idx_mail_remote");
            Sql.update(c, "ALTER TABLE mail DROP COLUMN mailbox_name");
            Sql.update(c, "CREATE TABLE old_state AS SELECT id_account,uid_validity,oldest_fetched_uid,newest_fetched_uid,has_more,last_synced_at FROM inbox_state");
            Sql.update(c, "DROP TABLE inbox_state");
            Sql.update(c, "ALTER TABLE old_state RENAME TO inbox_state");
            Sql.update(c, "PRAGMA user_version=4");
            return null;
        });
        new DatabaseMigrator(transactions).migrate();
        new DatabaseMigrator(transactions).migrate();
        assertEquals(3, count("mail"));
        assertEquals(body, transactions.read(c -> Sql.one(c, "SELECT body_cipher FROM mail WHERE id_mail=?", r -> r.getString(1), id)));
        assertEquals("Encrypted saved body", mails.readContent(account.getId(), id).getPlainText());
        assertEquals("reader@example.com", mails.readContent(account.getId(), id).getRecipients().getFirst().getEmail());
        assertEquals("RECORDED", transactions.read(c -> Sql.one(c, "SELECT state FROM outbox_message", r -> r.getString(1))));
        assertTrue(transactions.read(c -> Sql.list(c, "PRAGMA foreign_key_check", r -> r.getString(1))).isEmpty());
        mails.saveInboxPage(account.getId(), folderPage(MailFolder.SENT, "Sent Items", 1, 1, 2, false));
        assertEquals(5, count("mail"));
    }
}
