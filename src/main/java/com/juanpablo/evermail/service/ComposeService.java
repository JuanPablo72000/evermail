package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.AppConstants;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.model.ComposeRequest;
import com.juanpablo.evermail.util.EmailValidator;

/** Validates and normalizes the outgoing request before a submission can enter the outbox. */
public class ComposeService {
    public ComposeRequest validate(ComposeRequest request) throws ValidationException {
        if (request == null || request.getAccountId() == null || request.getSubmissionId() == null) {
            throw new ValidationException(ErrorCode.INVALID_RECIPIENT, "Missing submission identity");
        }
        String subject = request.getSubject() == null ? "" : request.getSubject();
        String body = request.getPlainText() == null ? "" : request.getPlainText();
        if (subject.length() > com.juanpablo.evermail.config.AppConstants.MAX_SUBJECT_CHARS
                || body.length() > com.juanpablo.evermail.config.AppConstants.MAX_BODY_BYTES
                || body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > com.juanpablo.evermail.config.AppConstants.MAX_BODY_BYTES) {
            throw new ValidationException(ErrorCode.INVALID_RECIPIENT, "Message fields exceed size limits");
        }
        if (subject.contains("\r") || subject.contains("\n")) {
            throw new ValidationException(ErrorCode.INVALID_RECIPIENT, "Subject cannot contain line breaks");
        }
        if (request.getAttachments().size() > AppConstants.MAX_OUTGOING_ATTACHMENTS) {
            throw new ValidationException(ErrorCode.ATTACHMENT_COUNT_EXCEEDED, "Too many outgoing attachments");
        }
        return new ComposeRequest(request.getSubmissionId(), request.getAccountId(), subject,
                body,
                EmailValidator.validateRecipients(request.getRecipients()), request.getAttachments());
    }
}
