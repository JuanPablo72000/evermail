package com.juanpablo.evermail.model;

import lombok.Value;
import lombok.ToString;
import java.time.Instant;
import java.util.UUID;
import java.util.List;

/** An inspected inclusive UID range. Missing UIDs inside that range allow the repository to reconcile deletions. */
@Value
@ToString(onlyExplicitlyIncluded = true)
public class RemoteInboxPage {
    MailFolder folder;
    String mailboxName;
    long uidValidity;
    long lowerUid;
    long upperUid;
    List<RemoteMessage> messages;
    boolean hasMore;

    public RemoteInboxPage(long uidValidity, long lowerUid, long upperUid, List<RemoteMessage> messages, boolean hasMore) {
        this(MailFolder.INBOX, "INBOX", uidValidity, lowerUid, upperUid, messages, hasMore);
    }

    public RemoteInboxPage(MailFolder folder, String mailboxName, long uidValidity, long lowerUid, long upperUid,
                           List<RemoteMessage> messages, boolean hasMore) {
        this.folder = java.util.Objects.requireNonNull(folder);
        this.mailboxName = java.util.Objects.requireNonNull(mailboxName);
        this.uidValidity = uidValidity;
        this.lowerUid = lowerUid;
        this.upperUid = upperUid;
        this.messages = List.copyOf(messages);
        this.hasMore = hasMore;
    }
}
