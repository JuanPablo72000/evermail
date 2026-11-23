package com.juanpablo.evermail.model;

import lombok.Value;
import lombok.With;
import lombok.ToString;
import java.time.Instant;
import java.util.UUID;

/** IMAP identity within an account. A UID is meaningful only in the named mailbox and UIDVALIDITY generation. */
@Value
@With
@ToString(onlyExplicitlyIncluded = true)
public class RemoteMailId {
    MailFolder folder;
    String mailboxName;
    long uidValidity;
    long uid;

    public RemoteMailId(long uidValidity, long uid) { this(MailFolder.INBOX, "INBOX", uidValidity, uid); }
    public RemoteMailId(MailFolder folder, String mailboxName, long uidValidity, long uid) {
        this.folder = java.util.Objects.requireNonNull(folder);
        this.mailboxName = java.util.Objects.requireNonNull(mailboxName);
        this.uidValidity = uidValidity;
        this.uid = uid;
    }
}
