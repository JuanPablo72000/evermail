package com.juanpablo.evermail.repository;

import com.google.gson.Gson;
import com.juanpablo.evermail.model.*;
import java.util.List;
import java.util.UUID;

/** One envelope for all new bodies, including locally confirmed sends. */
record StoredBody(String plainText, String html, boolean blockedRemoteImages, int imageReferencesVersion,
                  List<MailAttachment> attachments) {
    static final String FIELD = "body:hybrid-v1";
    private static final Gson JSON = new Gson();

    static String encode(RemoteMailContent content) {
        return JSON.toJson(new StoredBody(content.getPlainText(), content.getHtml(),
                content.isBlockedRemoteImages(), 2, content.getAttachments()));
    }

    static String encodeText(String text) {
        return JSON.toJson(new StoredBody(text, null, false, 2, List.of()));
    }

    static MailContent decode(UUID id, String decoded, List<Recipient> recipients, boolean plain, boolean inbox) {
        if (plain) return new MailContent(id, decoded, null, false, recipients, List.of(),
                inbox ? MailContent.Coverage.TEXT_ONLY : MailContent.Coverage.COMPLETE);
        StoredBody body = JSON.fromJson(decoded, StoredBody.class);
        if (body == null || body.plainText == null) throw new IllegalArgumentException("Invalid body");
        var coverage = body.html != null && body.imageReferencesVersion < 2 ? MailContent.Coverage.MISSING_RESOURCES
                : body.attachments == null ? MailContent.Coverage.MISSING_ATTACHMENTS : MailContent.Coverage.COMPLETE;
        return new MailContent(id, body.plainText, body.html, body.blockedRemoteImages, recipients,
                body.attachments == null ? List.of() : body.attachments, coverage);
    }
}
