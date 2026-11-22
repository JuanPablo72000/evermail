package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.model.*;
import jakarta.mail.*;
import org.eclipse.angus.mail.imap.*;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ImapFoldersTest {
    private Deadline budget() { return Deadline.after(Duration.ofSeconds(2)); }

    @Test void usesProviderAttributesEvenWithLocalizedOrCustomNames() throws Exception {
        var store = new TestStore();
        var sent = new TestFolder(store, "Personal/Enviados", "\\Sent");
        var drafts = new TestFolder(store, "Personal/Borradores", "\\Drafts");
        store.folders = new Folder[]{new TestFolder(store, "INBOX"), sent, drafts};
        assertSame(sent, ImapFolders.resolve(store, MailFolder.SENT, OAuthProvider.GOOGLE, budget()));
        assertSame(drafts, ImapFolders.resolve(store, MailFolder.DRAFTS, OAuthProvider.MICROSOFT, budget()));
        assertEquals(2, store.lists);
    }

    @Test void microsoftFallbackSelectsExactKnownFolderAndDoesNotMatchArbitraryNames() throws Exception {
        var store = new TestStore();
        var sent = new TestFolder(store, "Sent Items");
        store.folders = new Folder[]{new TestFolder(store, "Projects/Sent Items"), sent};
        assertSame(sent, ImapFolders.resolve(store, MailFolder.SENT, OAuthProvider.MICROSOFT, budget()));
        store.folders = new Folder[]{new TestFolder(store, "Projects/Sent Items")};
        assertEquals(ErrorCode.IMAP_FOLDER_NOT_FOUND, assertThrows(EvermailException.class,
                () -> ImapFolders.resolve(store, MailFolder.SENT, OAuthProvider.MICROSOFT, budget())).getErrorCode());
    }

    @Test void missingAndAmbiguousFoldersFailWithoutReadingAnotherMailbox() {
        var store = new TestStore();
        store.folders = new Folder[]{new TestFolder(store, "INBOX")};
        assertThrows(MailFetchException.class, () -> ImapFolders.resolve(store, MailFolder.DRAFTS, OAuthProvider.GOOGLE, budget()));
        store.folders = new Folder[]{new TestFolder(store, "A", "\\Sent"), new TestFolder(store, "B", "\\Sent")};
        assertThrows(MailFetchException.class, () -> ImapFolders.resolve(store, MailFolder.SENT, OAuthProvider.GOOGLE, budget()));
    }

    private static final class TestStore extends IMAPStore {
        Folder[] folders = new Folder[0];
        int lists;
        TestStore() { super(Session.getInstance(new Properties()), new URLName("imap", "example.test", 993, null, null, null)); }
        @Override public Folder getDefaultFolder() { return new TestFolder(this, ""); }
    }
    private static final class TestFolder extends IMAPFolder {
        private final TestStore owner;
        private final String[] flags;
        TestFolder(TestStore owner, String name, String... flags) { super(name, '/', owner, false); this.owner = owner; this.flags = flags; }
        @Override public String[] getAttributes() { return flags; }
        @Override public int getType() { return HOLDS_MESSAGES; }
        @Override public Folder[] list(String pattern) { assertEquals("*", pattern); owner.lists++; return owner.folders; }
        @Override public Message[] getMessages() { throw new AssertionError("Discovery must not fetch messages"); }
        @Override public int getMessageCount() { throw new AssertionError("Discovery must not scan a mailbox"); }
    }
}
