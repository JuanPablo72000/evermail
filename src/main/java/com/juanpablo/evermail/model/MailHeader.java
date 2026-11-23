package com.juanpablo.evermail.model;

import lombok.Value;
import lombok.With;
import lombok.ToString;
import java.time.Instant;
import java.util.UUID;

/** Locally identified header with a body-availability flag and either a provider identity or a local submission reference. */
@Value
@With
@ToString(onlyExplicitlyIncluded = true)
public class MailHeader {
    UUID id;
    UUID accountId;
    MailDirection direction;
    RemoteMailId remoteId;
    String messageId;
    UUID outboundId;
    String senderEmail;
    String senderName;
    String subject;
    Instant occurredAt;
    boolean read;
    boolean bodyCached;
}
