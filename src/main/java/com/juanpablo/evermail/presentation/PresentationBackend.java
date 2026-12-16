package com.juanpablo.evermail.presentation;

import com.juanpablo.evermail.application.*;
import com.juanpablo.evermail.model.*;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/** Typed async boundary, replaceable in presentation tests without running JavaFX. */
public interface PresentationBackend {
    enum InboxAction { CACHE, REFRESH, MORE }
    SessionSnapshot session();
    OperationHandle<StartupResult> start();
    OperationHandle<Account> login(OAuthProvider provider);
    OperationHandle<Void> logout();
    OperationHandle<InboxPage> inbox(InboxAction action, InboxCursor cursor);
    default OperationHandle<InboxPage> mailbox(MailFolder folder, InboxAction action, InboxCursor cursor) {
        if (folder != MailFolder.INBOX) throw new UnsupportedOperationException("Mailbox not supported");
        return inbox(action, cursor);
    }
    default void mailboxChanged() { }
    default OperationHandle<MailSearchResult> search(MailFolder folder, String query) {
        throw new UnsupportedOperationException("Mailbox search not supported");
    }
    OperationHandle<MailHeader> header(UUID mailId);
    default java.util.Optional<OperationHandle<AvatarPhoto>> avatar(String email) { return java.util.Optional.empty(); }
    default java.util.Optional<OperationHandle<java.util.Map<UUID, SenderLogo>>> bimi(java.util.List<UUID> mailIds) {
        return java.util.Optional.empty();
    }
    default java.util.Optional<OperationHandle<java.util.Map<UUID, SenderLogo>>> bimi(java.util.List<UUID> mailIds,
            java.util.function.Consumer<java.util.Map<UUID, SenderLogo>> progress) { return bimi(mailIds); }
    default void readerClosed(UUID mailId) { }
    default OperationHandle<String> download(UUID mailId, MailAttachment file) {
        throw new UnsupportedOperationException("Attachments unavailable");
    }
    OperationHandle<MailPresentation> content(UUID mailId);
    /** Optional second stage; implementations without remote images need no extra operation. */
    default java.util.Optional<OperationHandle<MailPresentation>> images(MailContent content) {
        return java.util.Optional.empty();
    }
    default java.util.Optional<OperationHandle<MailPresentation>> images(MailContent content,
            java.util.function.Consumer<MailPresentation> progress) { return images(content); }
    OperationHandle<SendResult> send(UUID submissionId, ComposeDraft draft);
    CompletionStage<OperationResult<Void>> closeAsync();
}
