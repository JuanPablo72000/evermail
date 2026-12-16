package com.juanpablo.evermail.model;

import lombok.Value;
import lombok.ToString;

import java.util.UUID;
import java.util.List;

@Value
@ToString(onlyExplicitlyIncluded = true)
public class RemoteMailContent {
    List<MailAttachment> attachments;
    String plainText;
    String html;
    boolean blockedRemoteImages;
    List<Recipient> recipients;

    public RemoteMailContent(String plainText, List<Recipient> recipients) {
        this(plainText, null, false, recipients);
    }

    public RemoteMailContent(String plainText, String html, boolean blockedRemoteImages, List<Recipient> recipients) {
        this(plainText, html, blockedRemoteImages, recipients, List.of());
    }

    public RemoteMailContent(String plainText, String html, boolean blockedRemoteImages, List<Recipient> recipients,
                       List<MailAttachment> attachments) {
        this.attachments = List.copyOf(attachments);
        this.plainText = plainText;
        this.html = html;
        this.blockedRemoteImages = blockedRemoteImages;
        this.recipients = List.copyOf(recipients);
    }
}
