package com.juanpablo.evermail.dao;

import com.juanpablo.evermail.model.*;
import java.sql.*;
import java.util.*;

/** Reads and replaces the recipients belonging to a mail row or an outbox submission. */
public class RecipientDAO {
    private final MetadataCipher metadata;
    public RecipientDAO() { this(null); }
    public RecipientDAO(MetadataCipher metadata) { this.metadata = metadata; }
    private record Parent(UUID account, boolean encrypted) { }
    private Parent parent(Connection c, UUID id, boolean outbox) throws SQLException {
        return Sql.one(c, "SELECT id_account,metadata_version FROM " + (outbox ? "outbox_message WHERE id_outbox=?" : "mail WHERE id_mail=?"),
                r -> new Parent(UUID.fromString(r.getString(1)), r.getInt(2) == 1), id);
    }
    public List<Recipient> find(Connection c, UUID id, boolean outbox) throws SQLException {
        String table = outbox ? "outbox_recipient" : "mail_recipient";
        String column = outbox ? "id_outbox" : "id_mail";
        Parent parent = metadata == null ? null : parent(c, id, outbox);
        var scope = parent == null ? null : metadata.account(c, parent.account());
        return Sql.list(c, "SELECT * FROM " + table + " WHERE " + column + "=? ORDER BY recipient_type,address_key", rs -> {
            String index = rs.getString("address_key");
            String field = table + "." + index + "." + rs.getString("recipient_type");
            String email = scope == null ? rs.getString("email") : scope.read(id, field + ".email", rs.getString("email"), parent.encrypted());
            String name = outbox ? null : scope == null ? rs.getString("display_name") : scope.read(id, field + ".name", rs.getString("display_name"), parent.encrypted());
            return new Recipient(email, parent != null && parent.encrypted() ? email : index, name, RecipientType.valueOf(rs.getString("recipient_type")));
        }, id);
    }

    public void replace(Connection c, UUID id, List<Recipient> recipients, boolean outbox) throws SQLException {
        String table = outbox ? "outbox_recipient" : "mail_recipient";
        String column = outbox ? "id_outbox" : "id_mail";
        Parent parent = metadata == null ? null : parent(c, id, outbox);
        var scope = parent == null ? null : metadata.account(c, parent.account());
        Sql.update(c, "DELETE FROM " + table + " WHERE " + column + "=?", id);
        for (Recipient recipient : recipients) {
            String index = scope == null ? recipient.getAddressKey() : scope.addressKey(id, recipient.getEmail());
            String field = table + "." + index + "." + recipient.getType();
            String email = scope == null ? recipient.getEmail() : scope.write(id, field + ".email", recipient.getEmail());
            String name = scope == null ? recipient.getDisplayName() : scope.write(id, field + ".name", recipient.getDisplayName());
            if (outbox) {
                Sql.update(c, "INSERT INTO outbox_recipient VALUES(?,?,?,?)", id, index, email, recipient.getType());
            } else {
                Sql.update(c, "INSERT INTO mail_recipient VALUES(?,?,?,?,?)", id, index, email, name, recipient.getType());
            }
        }
    }
}
