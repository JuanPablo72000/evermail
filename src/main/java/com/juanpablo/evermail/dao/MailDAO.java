package com.juanpablo.evermail.dao;

import com.juanpablo.evermail.model.*;
import lombok.Value;
import java.sql.*;
import java.time.Instant;
import java.util.*;

/** Maps mail rows and provides body-free projections for listing and reconciling remote headers. */
public class MailDAO {
    private final MetadataCipher metadata;
    public MailDAO() { this(null); }
    public MailDAO(MetadataCipher metadata) { this.metadata = metadata; }
    private MetadataCipher.Scope scope(Connection c, UUID account) throws SQLException {
        return metadata == null ? null : metadata.account(c, account);
    }
    @Value
    public static class Row {
        MailHeader header;
        @lombok.ToString.Exclude
        String bodyCipher;
        int bodyFormat;

        public Row(MailHeader header, String bodyCipher) {
            this(header, bodyCipher, 0);
        }

        public Row(MailHeader header, String bodyCipher, int bodyFormat) {
            this.header = header;
            this.bodyCipher = bodyCipher;
            this.bodyFormat = bodyFormat;
        }
    }

    public Row find(Connection c, UUID accountId, UUID id) throws SQLException {
        var scope = scope(c, accountId);
        return Sql.one(c, "SELECT * FROM mail WHERE id_account=? AND id_mail=?", r -> map(r, scope), accountId, id);
    }

    /** Projects body availability as a flag so opening a header does not copy the encrypted body into memory. */
    public MailHeader findHeader(Connection c, UUID accountId, UUID id) throws SQLException {
        var scope = scope(c, accountId);
        Row row = Sql.one(c, "SELECT id_mail,id_account,direction,remote_uid,uid_validity,message_id,outbound_id,sender_email,sender_name,subject,occurred_at,is_read,body_format,metadata_version,mailbox_name,CASE WHEN body_cipher IS NULL THEN NULL ELSE '' END AS body_cipher FROM mail WHERE id_account=? AND id_mail=?",
                r -> map(r, scope), accountId, id);
        return row == null ? null : row.getHeader();
    }

    public Row findRemote(Connection c, UUID accountId, RemoteMailId remote) throws SQLException {
        var scope = scope(c, accountId);
        return Sql.one(c, "SELECT id_mail,id_account,direction,remote_uid,uid_validity,message_id,outbound_id,sender_email,sender_name,subject,occurred_at,is_read,body_format,metadata_version,mailbox_name,CASE WHEN body_cipher IS NULL THEN NULL ELSE '' END AS body_cipher FROM mail WHERE id_account=? AND direction=? AND mailbox_name=? AND uid_validity=? AND remote_uid=?",
                r -> map(r, scope), accountId, remote.getFolder(), remote.getMailboxName(), remote.getUidValidity(), remote.getUid());
    }

    public void updateSummary(Connection c, UUID account, UUID id, String subject, String senderName) throws SQLException {
        Integer version = Sql.one(c, "SELECT metadata_version FROM mail WHERE id_account=? AND id_mail=?", r -> r.getInt(1), account, id);
        var scope = version != null && version == 1 ? scope(c, account) : null;
        Sql.update(c, "UPDATE mail SET subject=?,sender_name=? WHERE id_account=? AND id_mail=?",
                protect(scope,id,"subject",subject), protect(scope,id,"senderName",senderName), account, id);
    }

    public void updateRemoteSummary(Connection c, UUID account, UUID id, RemoteMailHeader h) throws SQLException {
        var scope = scope(c, account);
        Sql.update(c, "UPDATE mail SET subject=?,sender_name=?,sender_email=?,message_id=?,occurred_at=?,metadata_version=? WHERE id_account=? AND id_mail=?",
                protect(scope,id,"subject",Objects.toString(h.getSubject(), "")), protect(scope,id,"senderName",h.getSenderName()),
                protect(scope,id,"senderEmail",h.getSenderEmail()), protect(scope,id,"messageId",h.getMessageId()),
                h.getOccurredAt(), scope == null ? 0 : 1, account, id);
    }

    public List<Row> page(Connection c, UUID accountId, long validity, long before, long lower, int size) throws SQLException {
        return page(c, accountId, MailFolder.INBOX, "INBOX", validity, before, lower, size);
    }

    public List<Row> page(Connection c, UUID accountId, MailFolder folder, String mailboxName, long validity, long before, long lower, int size) throws SQLException {
        var scope = scope(c, accountId);
        return Sql.list(c, """
                SELECT id_mail,id_account,direction,remote_uid,uid_validity,message_id,outbound_id,
                       sender_email,sender_name,subject,occurred_at,is_read,body_format,metadata_version,mailbox_name,
                       CASE WHEN body_cipher IS NULL THEN NULL ELSE '' END AS body_cipher
                FROM mail WHERE id_account=? AND direction=? AND mailbox_name=? AND uid_validity=?
                AND remote_uid<? AND remote_uid>=? ORDER BY remote_uid DESC LIMIT ?
                """, r -> map(r, scope), accountId, folder, mailboxName, validity, before, lower, size);
    }

    public void insert(Connection c, Row row) throws SQLException {
        MailHeader h = row.getHeader();
        var scope = scope(c, h.getAccountId());
        Sql.update(c, "INSERT INTO mail(id_mail,id_account,direction,remote_uid,uid_validity,message_id,outbound_id,sender_email,sender_name,subject,occurred_at,body_cipher,is_read,body_format,metadata_version,mailbox_name) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", h.getId(), h.getAccountId(), h.getDirection(),
                h.getRemoteId() == null ? null : h.getRemoteId().getUid(),
                h.getRemoteId() == null ? null : h.getRemoteId().getUidValidity(),
                protect(scope,h.getId(),"messageId",h.getMessageId()), h.getOutboundId(),
                protect(scope,h.getId(),"senderEmail",h.getSenderEmail()), protect(scope,h.getId(),"senderName",h.getSenderName()),
                protect(scope,h.getId(),"subject",h.getSubject()), h.getOccurredAt(), row.getBodyCipher(), h.isRead() ? 1 : 0, row.getBodyFormat(), scope == null ? 0 : 1, h.getRemoteId() == null ? "INBOX" : h.getRemoteId().getMailboxName());
    }

    private static String protect(MetadataCipher.Scope scope, UUID id, String field, String value) throws SQLException {
        return scope == null ? value : scope.write(id, "mail." + field, value);
    }
    private static String reveal(MetadataCipher.Scope scope, UUID id, ResultSet rs, String column, String field) throws SQLException {
        return scope == null ? rs.getString(column) : scope.read(id, "mail." + field, rs.getString(column), rs.getInt("metadata_version") == 1);
    }
    private Row map(ResultSet rs, MetadataCipher.Scope scope) throws SQLException {
        MailDirection direction = MailDirection.valueOf(rs.getString("direction"));
        String outbound = rs.getString("outbound_id");
        String body = rs.getString("body_cipher");
        UUID id = UUID.fromString(rs.getString("id_mail"));
        return new Row(new MailHeader(id, UUID.fromString(rs.getString("id_account")),
                direction, rs.getObject("remote_uid") != null ? new RemoteMailId(MailFolder.valueOf(direction.name()), rs.getString("mailbox_name"), rs.getLong("uid_validity"), rs.getLong("remote_uid")) : null,
                reveal(scope,id,rs,"message_id","messageId"), outbound == null ? null : UUID.fromString(outbound),
                reveal(scope,id,rs,"sender_email","senderEmail"), reveal(scope,id,rs,"sender_name","senderName"), reveal(scope,id,rs,"subject","subject"),
                Instant.ofEpochMilli(rs.getLong("occurred_at")), rs.getInt("is_read") == 1, body != null), body, rs.getInt("body_format"));
    }
}
