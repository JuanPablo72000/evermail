package com.juanpablo.evermail.model;

import lombok.Value;
import lombok.ToString;
import java.nio.file.Path;
import java.util.UUID;
import java.util.List;

/** Carries the account and a stable submission ID for the current message, along with its selected file paths. */
@Value
@ToString(onlyExplicitlyIncluded = true)
public class ComposeRequest {
    UUID submissionId;
    UUID accountId;
    String subject;
    String plainText;
    List<Recipient> recipients;
    List<Path> attachments;

    public ComposeRequest(UUID submissionId, UUID accountId, String subject, String plainText, List<Recipient> recipients) {
        this(submissionId, accountId, subject, plainText, recipients, List.of());
    }

    public ComposeRequest(UUID submissionId, UUID accountId, String subject, String plainText, List<Recipient> recipients,
                          List<Path> attachments) {
        this.submissionId = submissionId;
        this.accountId = accountId;
        this.subject = subject;
        this.plainText = plainText;
        this.recipients = List.copyOf(recipients);
        this.attachments = List.copyOf(attachments);
    }
}
