package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.model.*;
import jakarta.mail.*;
import org.eclipse.angus.mail.imap.IMAPFolder;
import java.util.*;

final class ImapFolders {
    private ImapFolders() { }

    /** Resolves a logical role from IMAP special-use attributes or a known full name. Ambiguous special-use matches fail before the name fallback. */
    static Folder resolve(Store store, MailFolder role, OAuthProvider provider, Deadline deadline) throws Exception {
        if (role == MailFolder.INBOX) return store.getFolder("INBOX");
        Folder[] folders = store.getDefaultFolder().list("*");
        // LIST returns folder metadata, never messages or bodies.
        List<Folder> matches = new ArrayList<>();
        for (Folder folder : folders) {
            deadline.check();
            if (folder instanceof IMAPFolder imap && matches(role, imap.getAttributes())) matches.add(folder);
        }
        if (matches.size() == 1) return matches.getFirst();
        if (matches.size() > 1) throw unavailable(); // Never guess between two special-use mailboxes.
        List<String> known = provider == OAuthProvider.MICROSOFT
                ? role == MailFolder.SENT ? List.of("Sent Items", "Sent") : List.of("Drafts")
                : role == MailFolder.SENT ? List.of("[Gmail]/Sent Mail", "[Google Mail]/Sent Mail")
                : List.of("[Gmail]/Drafts", "[Google Mail]/Drafts");
        for (String name : known) {
            for (Folder folder : folders) {
                deadline.check();
                if (name.equalsIgnoreCase(folder.getFullName()) && (folder.getType() & Folder.HOLDS_MESSAGES) != 0)
                    return folder;
            }
        }
        throw unavailable();
    }

    static boolean matches(MailFolder role, String[] attributes) {
        return attributes != null && Arrays.stream(attributes).noneMatch("\\Noselect"::equalsIgnoreCase)
                && Arrays.stream(attributes).anyMatch(value -> value.equalsIgnoreCase(role.attribute()));
    }

    private static MailFetchException unavailable() {
        return new MailFetchException(ErrorCode.IMAP_FOLDER_NOT_FOUND, "Provider mailbox cannot be identified");
    }
}
