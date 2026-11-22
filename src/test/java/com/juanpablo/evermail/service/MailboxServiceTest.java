package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.support.BackendFixture;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MailboxServiceTest extends BackendFixture {
    @Test void requestsOnlyChosenMailboxAndFetchesOldSentBodyWithoutOpeningInbox() throws Exception {
        List<MailFolder> opened = new ArrayList<>();
        MailGateway transport = new MailGateway() {
            public InboxSession openInbox(UUID id, Deadline d) { throw new AssertionError("Must not scan inbox"); }
            public SmtpSession openSmtp(UUID id, Deadline d) { throw new AssertionError("Read only"); }
            public InboxSession openMailbox(UUID id, MailFolder folder, Deadline d) {
                opened.add(folder);
                return new InboxSession() {
                    public RemoteInboxPage fetchLatest(int size, Deadline deadline) {
                        assertEquals(50, size);
                        return new RemoteInboxPage(folder, "Localized", 1, 1, 1, List.of(new RemoteMessage(
                                new RemoteMailHeader(new RemoteMailId(folder, "Localized", 1, 1), "old", "me@example.com", "Me",
                                        "Old sent", Instant.parse("2000-01-01T00:00:00Z")), List.of())), false);
                    }
                    public RemoteInboxPage fetchBefore(InboxCursor cursor, int size, Deadline deadline) { throw new AssertionError(); }
                    public RemoteMailContent fetchContent(RemoteMailId remote, Deadline deadline) {
                        assertEquals(folder, remote.getFolder()); assertEquals("Localized", remote.getMailboxName());
                        return new RemoteMailContent("Content " + folder, List.of());
                    }
                    public void close() { }
                };
            }
        };
        var service = new InboxService(transport, mails, coordinator, () -> false);
        for (MailFolder folder : List.of(MailFolder.SENT, MailFolder.DRAFTS)) {
            var page = service.refreshMailbox(account.getId(), folder, budget());
            assertEquals(1, page.getItems().size());
            var header = page.getItems().getFirst();
            assertEquals(folder.direction(), header.getDirection());
            assertEquals("Content " + folder, service.loadContent(account.getId(), header.getId(), budget()).getPlainText());
            assertFalse(service.openHeader(account.getId(), header.getId()).isRead(), "Prefetch must not mark read");
        }
        assertEquals(List.of(MailFolder.SENT, MailFolder.SENT, MailFolder.DRAFTS, MailFolder.DRAFTS), opened);
        assertTrue(service.readCached(account.getId(), null).getItems().isEmpty());
        assertEquals(ErrorCode.CURSOR_INVALID, assertThrows(EvermailException.class, () -> service.loadMore(account.getId(),
                MailFolder.DRAFTS, new InboxCursor(account.getId(), MailFolder.SENT, "Localized", 1, 1), budget())).getErrorCode());
    }

    @Test void specialUseAttributesDistinguishLocalizedFoldersAndRejectNonSelectableFolders() {
        assertTrue(ImapFolders.matches(MailFolder.SENT, new String[]{"\\HasNoChildren", "\\Sent"}));
        assertTrue(ImapFolders.matches(MailFolder.DRAFTS, new String[]{"\\drafts"}));
        assertFalse(ImapFolders.matches(MailFolder.SENT, new String[]{"\\Drafts"}));
        assertFalse(ImapFolders.matches(MailFolder.SENT, new String[]{"\\Sent", "\\Noselect"}));
    }
}
