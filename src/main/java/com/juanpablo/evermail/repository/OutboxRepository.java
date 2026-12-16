package com.juanpablo.evermail.repository;

import com.juanpablo.evermail.dao.*;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.service.KeyStoreService;
import com.juanpablo.evermail.util.*;
import java.time.Instant;
import java.util.*;

/** Persists submission identity and delivery evidence across SMTP calls and restarts. */
public class OutboxRepository {
    private final TransactionManager transactions;
    private final AccountRepository accounts;
    private final KeyStoreService keys;
    private final SecurityUtil security;
    private final OutboxDAO outbox;
    private final RecipientDAO recipients;
    private final MailDAO mails;

    public OutboxRepository(TransactionManager transactions, AccountRepository accounts, KeyStoreService keys, SecurityUtil security) {
        this.transactions = transactions;
        this.accounts = accounts;
        this.keys = keys;
        this.security = security;
        var metadata = new MetadataCipher(security, keys);
        outbox = new OutboxDAO(metadata);
        recipients = new RecipientDAO(metadata);
        mails = new MailDAO(metadata);
    }

    /** Reserves the submission ID before SMTP. Reusing the ID requires the same outgoing message. */
    public OutboxMessage prepare(ComposeRequest request) throws EvermailException {
        return prepare(request, null);
    }

    public OutboxMessage prepare(ComposeRequest input, String attachmentFingerprint) throws EvermailException {
        ComposeRequest request = new com.juanpablo.evermail.service.ComposeService().validate(input);
        if (request.getAttachments().isEmpty() != (attachmentFingerprint == null)) {
            throw new IllegalArgumentException("Attachment fingerprint does not match the request");
        }
        List<Recipient> normalized = request.getRecipients();
        OutboxMessage existing = find(request.getAccountId(), request.getSubmissionId());
        if (existing != null) {
            verifySame(existing, request, attachmentFingerprint);
            return existing;
        }
        Account account = accounts.require(request.getAccountId());
        var key = keys.read(account.getKeyRef());
        String encrypted = security.encrypt(request.getPlainText(), key,
                new CryptoContext(account.getId(), request.getSubmissionId(), "outbox"));
        String fingerprintCipher = attachmentFingerprint == null ? null : security.encrypt(attachmentFingerprint, key,
                new CryptoContext(account.getId(), request.getSubmissionId(), "outbox.attachments"));
        Instant now = Instant.now();
        OutboxDAO.Row row = new OutboxDAO.Row(request.getSubmissionId(), account.getId(),
                "<" + request.getSubmissionId() + "@evermail.local>", request.getSubject(), encrypted,
                DeliveryState.PENDING, now, now, null, fingerprintCipher);
        boolean created = transactions.write(storageEstimate(encrypted, request.getSubject(), normalized), c -> {
            if (outbox.find(c, account.getId(), request.getSubmissionId()) != null) {
                return false;
            }
            outbox.insert(c, row);
            recipients.replace(c, row.getId(), normalized, true);
            return true;
        });
        OutboxMessage result = find(account.getId(), row.getId());
        if (!created) {
            verifySame(result, request, attachmentFingerprint);
        }
        return result;
    }

    private void verifySame(OutboxMessage existing, ComposeRequest request, String attachmentFingerprint) throws ValidationException {
        var oldRecipients = existing.getRecipients().stream().map(r -> r.getAddressKey() + "/" + r.getType()).sorted().toList();
        var newRecipients = request.getRecipients().stream().map(r -> r.getAddressKey() + "/" + r.getType()).sorted().toList();
        if (!existing.getSubject().equals(request.getSubject()) || !existing.getPlainText().equals(request.getPlainText())
                || !oldRecipients.equals(newRecipients) || !Objects.equals(existing.getAttachmentFingerprint(), attachmentFingerprint)) {
            throw new ValidationException(ErrorCode.IDEMPOTENCY_CONFLICT, "This submission already has different content");
        }
    }

    public OutboxMessage find(UUID accountId, UUID id) throws EvermailException {
        Account account = accounts.require(accountId);
        OutboxDAO.Row row = transactions.read(c -> outbox.find(c, accountId, id));
        if (row == null) {
            return null;
        }
        var key = keys.read(account.getKeyRef());
        String plain = security.decrypt(row.getBodyCipher(), key, new CryptoContext(accountId, id, "outbox"));
        String fingerprint = row.getAttachmentFingerprintCipher() == null ? null
                : security.decrypt(row.getAttachmentFingerprintCipher(), key, new CryptoContext(accountId, id, "outbox.attachments"));
        return new OutboxMessage(id, accountId, row.getMessageId(), row.getSubject(), plain,
                transactions.read(c -> recipients.find(c, id, true)), row.getState(), row.getCreatedAt(), row.getUpdatedAt(), row.getError(), fingerprint);
    }

    public boolean claim(UUID accountId, UUID id) throws EvermailException {
        return transactions.write(c -> outbox.transition(c, accountId, id, DeliveryState.PENDING, DeliveryState.SENDING, null));
    }

    public void transition(UUID accountId, UUID id, DeliveryState next, ErrorCode error) throws EvermailException {
        if (!Set.of(DeliveryState.ACCEPTED, DeliveryState.FAILED, DeliveryState.UNKNOWN).contains(next)) {
            throw new IllegalArgumentException("Invalid delivery transition");
        }
        transactions.write(c -> {
            if (!outbox.transition(c, accountId, id, DeliveryState.SENDING, next, error)) {
                throw new SessionException(ErrorCode.SESSION_UNAVAILABLE, "Delivery state changed");
            }
            return null;
        });
    }

    /** Records a confirmed SMTP submission and its local sent copy atomically. Calling again after RECORDED returns the same local mail ID. */
    public SendResult commitSent(UUID accountId, UUID id) throws EvermailException {
        OutboxMessage message = find(accountId, id);
        if (message == null || (message.getState() != DeliveryState.ACCEPTED && message.getState() != DeliveryState.RECORDED)) {
            throw new SessionException(ErrorCode.SESSION_UNAVAILABLE, "No confirmed delivery to record");
        }
        Account account = accounts.require(accountId);
        UUID mailId = UUID.nameUUIDFromBytes(("sent/" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String cipher = security.encrypt(StoredBody.encodeText(message.getPlainText()), keys.read(account.getKeyRef()),
                new CryptoContext(accountId, mailId, StoredBody.FIELD));
        return transactions.write(storageEstimate(cipher, message.getSubject(), message.getRecipients()), c -> {
            OutboxDAO.Row row = outbox.find(c, accountId, id);
            if (row.getState() == DeliveryState.RECORDED) {
                return new SendResult(id, DeliveryState.RECORDED, mailId, null);
            }
            if (row.getState() != DeliveryState.ACCEPTED) {
                throw new SessionException(ErrorCode.SESSION_UNAVAILABLE, "Delivery is not confirmed");
            }
            mails.insert(c, new MailDAO.Row(new MailHeader(mailId, accountId, MailDirection.SENT, null,
                    row.getMessageId(), id, account.getEmail(), account.getDisplayName(), row.getSubject(),
                    row.getUpdatedAt(), true, true), cipher, 1));
            recipients.replace(c, mailId, message.getRecipients(), false);
            outbox.transition(c, accountId, id, DeliveryState.ACCEPTED, DeliveryState.RECORDED, null);
            return new SendResult(id, DeliveryState.RECORDED, mailId, null);
        });
    }

    public List<OutboxDAO.Row> recoverable(UUID accountId) throws EvermailException {
        return transactions.read(c -> outbox.recoverable(c, accountId));
    }

    private static long storageEstimate(String cipher, String subject, List<Recipient> addresses) {
        long recipients = addresses.stream().mapToLong(recipient ->
                1024L + 4L * (recipient.getEmail().length() + Objects.toString(recipient.getDisplayName(), "").length())).sum();
        return 64 * 1024 + 2L * cipher.length() + 4L * subject.length() + recipients;
    }
}
