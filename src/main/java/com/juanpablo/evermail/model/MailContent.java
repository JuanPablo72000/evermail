package com.juanpablo.evermail.model;

import lombok.Value;
import lombok.ToString;
import java.util.UUID;
import java.util.List;

/**
 * Carries the readable body, its recipients and the list of downloadable parts.
 * <p>Attachment descriptors contain no file bytes. The reader can display the body before remote images arrive.
 * @see MailAttachment
 */
@Value
@ToString(onlyExplicitlyIncluded = true)
public class MailContent {
    /**
     * Describes which parts of the cached representation are available.
     * <p>Text-only copies allow manual recovery of formatting. Missing resources or attachment metadata can trigger a refresh.
     */
    public enum Coverage { COMPLETE, TEXT_ONLY, MISSING_ATTACHMENTS, MISSING_RESOURCES }

    UUID mailId;
    String plainText;
    String html;
    boolean blockedRemoteImages;
    List<Recipient> recipients;
    List<MailAttachment> attachments;
    Coverage coverage;

    public MailContent(UUID mailId, String plainText, List<Recipient> recipients) {
        this(mailId, plainText, null, false, recipients);
    }

    public MailContent(UUID mailId, String plainText, String html, boolean blocked, List<Recipient> recipients) {
        this(mailId, plainText, html, blocked, recipients, List.of(), Coverage.COMPLETE);
    }

    public MailContent(UUID mailId, String plainText, String html, boolean blocked, List<Recipient> recipients,
                       List<MailAttachment> attachments, Coverage coverage) {
        this.mailId = mailId;
        this.plainText = plainText;
        this.html = html;
        this.blockedRemoteImages = blocked;
        this.recipients = List.copyOf(recipients);
        this.attachments = List.copyOf(attachments);
        this.coverage = coverage;
    }

    public boolean canRestoreFormatting() { return coverage == Coverage.TEXT_ONLY; }
    public boolean missingResources() { return coverage == Coverage.MISSING_RESOURCES; }
    public boolean needsRefresh() { return missingResources() || coverage == Coverage.MISSING_ATTACHMENTS; }

    public MailContent withBlockedImages(boolean blocked) {
        return blocked == blockedRemoteImages ? this
                : new MailContent(mailId, plainText, html, blocked, recipients, attachments, coverage);
    }
}
