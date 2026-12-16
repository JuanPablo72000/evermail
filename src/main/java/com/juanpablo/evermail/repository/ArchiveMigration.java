package com.juanpablo.evermail.repository;

import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.dao.*;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.service.KeyStoreService;
import com.juanpablo.evermail.util.SecurityUtil;
import java.sql.*;
import java.time.*;
import java.util.*;

/**
 * Converts prototype accounts and messages into the encrypted local archive.
 * <p>Each converted message keeps its source identifier. An interrupted conversion resumes without assigning IMAP UIDs or advancing folder cursors.
 * <p>Source tables with extra columns or unmapped records are retained to protect data that cannot be converted.
 * @see DatabaseMigrator#finishArchive
 */
final class ArchiveMigration {
    private static final com.google.gson.Gson JSON = new com.google.gson.Gson();
    private final TransactionManager db;
    private final KeyStoreService keys;
    private final SecurityUtil security;

    ArchiveMigration(TransactionManager db, SecurityUtil security, KeyStoreService keys) {
        this.db = db;
        this.keys = keys;
        this.security = security;
    }

    static boolean prepare(Connection c) throws SQLException {
        if (!exists(c, "legacy_account")) return false;
        if (exists(c, "legacy_account_map")) {
            Sql.update(c, """
                    INSERT INTO account_archive(id_account,source_key,pending_identity)
                    SELECT a.id_account,m.legacy_id,a.provider_subject='legacy:' || a.email
                    FROM legacy_account_map m JOIN account a ON m.account_id=a.id_account
                    ON CONFLICT(id_account) DO NOTHING
                    """);
        }
        // Keep the source consistent if recovery finishes a previously interrupted logout.
        try (var statement = c.createStatement()) {
            // Source tables exist only while upgrading an archived database.
            //noinspection SqlResolve
            statement.execute("""
                    CREATE TRIGGER IF NOT EXISTS remove_archive_source AFTER DELETE ON account_archive
                    BEGIN DELETE FROM legacy_account WHERE id_account=OLD.source_key; END
                    """);
        }
        return true;
    }

    private static boolean exists(Connection c, String name) throws SQLException {
        return Sql.one(c, "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", r -> true, name) != null;
    }

    void convert(Deadline deadline) throws EvermailException {
        while (true) {
            deadline.check();
            boolean more = db.write(c -> {
                //noinspection SqlResolve
                try (var statement = c.createStatement(); var row = statement.executeQuery("""
                        SELECT a.*,e.email FROM legacy_account a JOIN legacy_email_address e ON e.id_address=a.id_address
                        WHERE NOT EXISTS (SELECT 1 FROM account_archive WHERE source_key=a.id_account) LIMIT 1
                        """)) {
                    if (!row.next()) return false;
                    importAccount(c, row);
                    return true;
                }
            });
            if (!more) break;
        }
        long cursor = Long.MIN_VALUE;
        while (true) {
            deadline.check();
            long after = cursor;
            var next = db.read(c -> Sql.one(c, """
                    SELECT m.id_mail,b.id_account,b.source_key,a.key_ref,m.subject,m.date_received,e.email,m.body_plain_text
                    FROM legacy_mail m JOIN account_archive b ON m.id_account=b.source_key
                    JOIN account a ON a.id_account=b.id_account
                    LEFT JOIN legacy_email_address e ON m.id_sender_address=e.id_address
                    WHERE m.id_mail>? AND NOT EXISTS (SELECT 1 FROM archived_mail x WHERE x.id_account=b.id_account AND x.source_id=m.id_mail)
                    ORDER BY m.id_mail LIMIT 1
                    """, r -> new Source(r.getLong(1), UUID.fromString(r.getString(2)), r.getString(3),
                    r.getString(4), r.getString(5), r.getString(6), r.getString(7), r.getString(8)), after));
            if (next == null) break;
            cursor = next.id();
            var key = keys.read(next.targetKey());
            String text = next.body() == null ? "" : security.decryptLegacy(next.body(),
                    next.targetKey().equals(next.sourceKey()) ? key : keys.read(next.sourceKey()));
            String header = JSON.toJson(new String[]{next.subject(), next.date(), next.sender()});
            UUID id = new UUID(0, next.id());
            String encryptedHeader = security.encrypt(header, key, new CryptoContext(next.account(), id, "archive.header"));
            String encryptedBody = security.encrypt(text, key, new CryptoContext(next.account(), id, "archive.body"));
            db.write(65536L + 2L * (encryptedHeader.length() + encryptedBody.length()), c ->
                    Sql.update(c, "INSERT INTO archived_mail VALUES(?,?,?,?)",
                            next.account(), next.id(), encryptedHeader, encryptedBody));
        }
    }

    static void finish(Connection c) throws SQLException {
        if (Sql.one(c, """
                SELECT 1 FROM legacy_account a LEFT JOIN account_archive b ON b.source_key=a.id_account
                WHERE b.id_account IS NULL LIMIT 1
                """, r -> true) != null || Sql.one(c, """
                SELECT 1 FROM legacy_mail m LEFT JOIN account_archive b ON b.source_key=m.id_account
                LEFT JOIN archived_mail x ON x.id_account=b.id_account AND x.source_id=m.id_mail
                WHERE x.source_id IS NULL LIMIT 1
                """, r -> true) != null) throw new SQLException("Incomplete archive conversion");
        try (var statement = c.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS legacy_account_map");
            // Unknown draft, attachment or relationship data must never be discarded.
            if (Sql.one(c, """
                    SELECT 1 FROM sqlite_master WHERE type='table' AND name GLOB 'legacy_*'
                    AND name NOT IN ('legacy_account','legacy_mail','legacy_email_address') LIMIT 1
                    """, r -> true) != null) return;
            if (!columns(c, "legacy_mail").equals(Set.of("id_mail","id_account","id_sender_address",
                    "subject","date_received","body_plain_text"))
                    || !columns(c, "legacy_account").equals(Set.of("id_account","id_profile","id_address",
                    "provider","account_name","access_token","refresh_token","token_expires_at"))
                    || !columns(c, "legacy_email_address").equals(Set.of("id_address","email"))) return;
            if (Sql.one(c, """
                    SELECT 1 FROM legacy_email_address e WHERE NOT EXISTS
                    (SELECT 1 FROM legacy_account WHERE id_address=e.id_address)
                    AND NOT EXISTS (SELECT 1 FROM legacy_mail WHERE id_sender_address=e.id_address) LIMIT 1
                    """, r -> true) != null) return;
            //noinspection SqlResolve
            statement.execute("DROP TRIGGER remove_archive_source");
            //noinspection SqlResolve
            statement.execute("DROP TABLE legacy_mail");
            //noinspection SqlResolve
            statement.execute("DROP TABLE legacy_account");
            //noinspection SqlResolve
            statement.execute("DROP TABLE legacy_email_address");
        }
    }

    private static Set<String> columns(Connection c, String table) throws SQLException {
        return Set.copyOf(Sql.list(c, "SELECT name FROM pragma_table_info(?)", r -> r.getString(1), table));
    }

    private record Source(long id, UUID account, String sourceKey, String targetKey,
                          String subject, String date, String sender, String body) {}

    private void importAccount(Connection c, ResultSet row) throws Exception {
        String email = row.getString("email");
        var provider = OAuthProvider.valueOf(row.getString("provider"));
        var dao = new AccountDAO();
        var existing = dao.findByIdentity(c, new Identity(provider, "legacy:" + email, email, null));
        long source = row.getLong("id_account");
        UUID id = existing == null ? UUID.randomUUID() : existing.getAccount().getId();
        if (existing == null) {
            // Reuse the original account key so a rollback cannot orphan a newly generated key.
            String ref = Long.toString(source);
            var key = keys.read(ref);
            var account = new Account(id, provider, "pending:" + id, email, row.getString("account_name"),
                    ref, AccountStatus.REAUTH_REQUIRED);
            String access = security.decryptLegacy(row.getString("access_token"), key);
            String refresh = security.decryptLegacy(row.getString("refresh_token"), key);
            var expiry = LocalDateTime.parse(row.getString("token_expires_at")).atZone(ZoneId.systemDefault()).toInstant();
            dao.insert(c, new AccountDAO.Row(account,
                    security.encrypt(access, key, new CryptoContext(id, id, "access")),
                    security.encrypt(refresh, key, new CryptoContext(id, id, "refresh")), expiry));
        }
        Sql.update(c, "INSERT INTO account_archive VALUES(?,?,1)", id, source);
    }
}
