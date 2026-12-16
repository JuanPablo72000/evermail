package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.exception.EvermailException;
import com.juanpablo.evermail.model.OutboxMessage;
import java.util.List;

/** Reports the outcome of a submission after SMTP transmission has been claimed locally. */
public interface SmtpSession extends AutoCloseable {
    enum Outcome {
        ACCEPTED, REJECTED, UNKNOWN
    }

    Outcome submit(OutboxMessage message, List<OutgoingAttachment> attachments, Deadline deadline) throws EvermailException;
    @Override
    void close();
}
