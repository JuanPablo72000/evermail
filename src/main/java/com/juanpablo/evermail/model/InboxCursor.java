package com.juanpablo.evermail.model;

import lombok.Value;
import lombok.With;
import lombok.ToString;
import java.time.Instant;
import java.util.UUID;

/** Continuation for a single account and mailbox generation. The next page has UIDs below {@code beforeUid}. */
@Value
@With
@ToString(onlyExplicitlyIncluded = true)
public class InboxCursor {
    UUID accountId;
    MailFolder folder;
    String mailboxName;
    long uidValidity;
    long beforeUid;

    public InboxCursor(UUID accountId, long uidValidity, long beforeUid) {
        this(accountId, MailFolder.INBOX, "INBOX", uidValidity, beforeUid);
    }
    public InboxCursor(UUID accountId, MailFolder folder, String mailboxName, long uidValidity, long beforeUid) {
        this.accountId = accountId;
        this.folder = java.util.Objects.requireNonNull(folder);
        this.mailboxName = java.util.Objects.requireNonNull(mailboxName);
        this.uidValidity = uidValidity;
        this.beforeUid = beforeUid;
    }
}
