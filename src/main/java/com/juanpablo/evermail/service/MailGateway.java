package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.exception.EvermailException;
import java.util.UUID;

/** Opens authenticated transports under the caller's deadline for a specific account. */
public interface MailGateway {
    InboxSession openInbox(UUID accountId, Deadline deadline) throws EvermailException;
    default InboxSession openMailbox(UUID accountId, com.juanpablo.evermail.model.MailFolder folder, Deadline deadline) throws EvermailException {
        if (folder == com.juanpablo.evermail.model.MailFolder.INBOX) return openInbox(accountId, deadline);
        throw new com.juanpablo.evermail.exception.MailFetchException(
                com.juanpablo.evermail.exception.ErrorCode.IMAP_FOLDER_NOT_FOUND, "Mailbox unavailable");
    }
    SmtpSession openSmtp(UUID accountId, Deadline deadline) throws EvermailException;
}
