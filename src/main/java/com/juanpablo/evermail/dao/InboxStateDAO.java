package com.juanpablo.evermail.dao;

import lombok.Value;
import java.sql.*;
import java.util.UUID;
import com.juanpablo.evermail.model.MailFolder;

/** Stores the inspected UID range and mailbox generation for each account and logical folder. */
public class InboxStateDAO {
    @Value
    public static class Row {
        long validity;
        long lower;
        long upper;
        boolean hasMore;
        long syncedAt;
        String mailboxName;
        public Row(long validity, long lower, long upper, boolean hasMore, long syncedAt) {
            this(validity, lower, upper, hasMore, syncedAt, "INBOX");
        }
        public Row(long validity, long lower, long upper, boolean hasMore, long syncedAt, String mailboxName) {
            this.validity = validity; this.lower = lower; this.upper = upper;
            this.hasMore = hasMore; this.syncedAt = syncedAt; this.mailboxName = mailboxName;
        }
    }

    public Row find(Connection c, UUID id) throws SQLException {
        return find(c, id, MailFolder.INBOX);
    }
    public Row find(Connection c, UUID id, MailFolder folder) throws SQLException {
        return Sql.one(c, "SELECT * FROM inbox_state WHERE id_account=? AND folder=?", rs -> new Row(rs.getLong("uid_validity"),
                rs.getLong("oldest_fetched_uid"), rs.getLong("newest_fetched_uid"),
                rs.getInt("has_more") == 1, rs.getLong("last_synced_at"), rs.getString("mailbox_name")), id, folder);
    }

    public void save(Connection c, UUID id, Row row) throws SQLException {
        save(c, id, MailFolder.INBOX, row);
    }
    public void save(Connection c, UUID id, MailFolder folder, Row row) throws SQLException {
        Sql.update(c, """
                INSERT INTO inbox_state VALUES(?,?,?,?,?,?,?,?) ON CONFLICT(id_account,folder) DO UPDATE SET
                uid_validity=excluded.uid_validity,oldest_fetched_uid=excluded.oldest_fetched_uid,
                newest_fetched_uid=excluded.newest_fetched_uid,has_more=excluded.has_more,last_synced_at=excluded.last_synced_at,
                mailbox_name=excluded.mailbox_name
                """, id, row.getValidity(), row.getLower(), row.getUpper(), row.isHasMore() ? 1 : 0, row.getSyncedAt(), folder, row.getMailboxName());
    }
}
