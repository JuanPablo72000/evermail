package com.juanpablo.evermail.dao;

import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.exception.ErrorCode;
import lombok.Value;
import lombok.ToString;
import java.sql.*;
import java.time.Instant;
import java.util.*;

/** Persists submission attempts and conditionally advances their delivery state. */
public class OutboxDAO {
    private static final String SELECT_MESSAGE = "SELECT m.*, f.fingerprint_cipher FROM outbox_message m "
            + "LEFT JOIN outbox_attachment_fingerprint f ON f.id_outbox=m.id_outbox";
    private final MetadataCipher metadata;
    public OutboxDAO() { this(null); }
    public OutboxDAO(MetadataCipher metadata) { this.metadata = metadata; }
    @Value
    @ToString(onlyExplicitlyIncluded = true)
    public static class Row {
        UUID id;
        UUID accountId;
        String messageId;
        String subject;
        String bodyCipher;
        DeliveryState state;
        Instant createdAt;
        Instant updatedAt;
        ErrorCode error;
        String attachmentFingerprintCipher;
    }

    public Row find(Connection c, UUID accountId, UUID id) throws SQLException {
        var scope = metadata == null ? null : metadata.account(c, accountId);
        return Sql.one(c, SELECT_MESSAGE + " WHERE m.id_account=? AND m.id_outbox=?", r -> map(r, scope), accountId, id);
    }

    public void insert(Connection c, Row row) throws SQLException {
        var scope = metadata == null ? null : metadata.account(c, row.getAccountId());
        Sql.update(c, "INSERT INTO outbox_message(id_outbox,id_account,message_id,subject,body_cipher,state,created_at,updated_at,last_error_code,metadata_version) VALUES(?,?,?,?,?,?,?,?,?,?)", row.getId(), row.getAccountId(),
                row.getMessageId(), scope == null ? row.getSubject() : scope.write(row.getId(), "outbox.subject", row.getSubject()), row.getBodyCipher(), row.getState(),
                row.getCreatedAt(), row.getUpdatedAt(), row.getError(), scope == null ? 0 : 1);
        if (row.getAttachmentFingerprintCipher() != null) {
            Sql.update(c, "INSERT INTO outbox_attachment_fingerprint(id_outbox,fingerprint_cipher) VALUES(?,?)",
                    row.getId(), row.getAttachmentFingerprintCipher());
        }
    }

    public boolean transition(Connection c, UUID accountId, UUID id, DeliveryState expected,
                              DeliveryState next, ErrorCode error) throws SQLException {
        return Sql.update(c, "UPDATE outbox_message SET state=?,last_error_code=?,updated_at=? WHERE id_account=? AND id_outbox=? AND state=?",
                next, error, Instant.now(), accountId, id, expected) == 1;
    }

    public List<Row> recoverable(Connection c, UUID accountId) throws SQLException {
        var scope = metadata == null ? null : metadata.account(c, accountId);
        return Sql.list(c, SELECT_MESSAGE + " WHERE m.id_account=? AND m.state IN ('SENDING','ACCEPTED')",
                r -> map(r, scope), accountId);
    }

    private Row map(ResultSet rs, MetadataCipher.Scope scope) throws SQLException {
        String error = rs.getString("last_error_code");
        UUID id = UUID.fromString(rs.getString("id_outbox"));
        return new Row(id, UUID.fromString(rs.getString("id_account")),
                rs.getString("message_id"), scope == null ? rs.getString("subject") : scope.read(id, "outbox.subject", rs.getString("subject"), rs.getInt("metadata_version") == 1), rs.getString("body_cipher"),
                DeliveryState.valueOf(rs.getString("state")), Instant.ofEpochMilli(rs.getLong("created_at")),
                Instant.ofEpochMilli(rs.getLong("updated_at")), error == null ? null : ErrorCode.valueOf(error),
                rs.getString("fingerprint_cipher"));
    }
}
