package com.juanpablo.evermail.repository;

import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.service.KeyStoreService;
import com.juanpablo.evermail.util.SecurityUtil;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/** Upgrades SQLite structure before account recovery and per-record metadata migration. */
public class DatabaseMigrator {
    private final TransactionManager transactions;
    private static final int VERSION = 7;
    private boolean pendingArchive;

    private final SecurityUtil security;
    private final KeyStoreService keys;

    /**
     * Finishes pending archive conversion before committing schema version 7.
     * @param deadline the time and cancellation budget for migration
     * @throws EvermailException if conversion or verification cannot finish
     * @see ArchiveMigration
     */
    public void finishArchive(Deadline deadline) throws EvermailException {
        deadline.check();
        if (!pendingArchive) return;
        new ArchiveMigration(transactions, security, keys).convert(deadline);
        deadline.check();
        transactions.write(c -> {
            ArchiveMigration.finish(c);
            try (var statement = c.createStatement()) {
                statement.execute("PRAGMA user_version=" + VERSION);
            }
            return null;
        });
        pendingArchive = false;
    }

    public DatabaseMigrator(TransactionManager transactions) {
        this(transactions, null, null);
    }

    public DatabaseMigrator(TransactionManager transactions, SecurityUtil security, KeyStoreService keys) {
        this.security = security;
        this.keys = keys;
        this.transactions = transactions;
    }

    /** Upgrades the structural schema and user_version in one transaction. The subsequent metadata pass runs separately against account keys. */
    public void migrate() throws EvermailException {
        try {
            pendingArchive = transactions.write(connection -> {
                try (var statement = connection.createStatement()) {
                    int version;
                    try (var result = statement.executeQuery("PRAGMA user_version")) {
                        result.next();
                        version = result.getInt(1);
                    }
                    if (version > VERSION) {
                        throw new DatabaseException(ErrorCode.DB_MIGRATION_FAILED, "Database was created by a newer application");
                    }
                    if (version == VERSION) {
                        return false;
                    }
                    if (version == 1) {
                        statement.execute("ALTER TABLE mail ADD COLUMN body_format INTEGER NOT NULL DEFAULT 0 CHECK (body_format IN (0, 1))");
                    }
                    if (version >= 1 && version < 4) {
                        for (String table : List.of("mail", "outbox_message")) {
                            boolean hasMetadataVersion = false;
                            try (var columns = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
                                while (columns.next()) hasMetadataVersion |= "metadata_version".equals(columns.getString("name"));
                            }
                            if (!hasMetadataVersion) statement.execute("ALTER TABLE " + table + " ADD COLUMN metadata_version INTEGER NOT NULL DEFAULT 0 CHECK (metadata_version IN (0, 1))");
                        }
                    }
                    boolean legacy = false;
                    try (var result = statement.executeQuery("PRAGMA table_info(account)")) {
                        while (result.next()) {
                            legacy |= result.getString("name").equals("id_profile");
                        }
                    }
                    if (legacy) {
                        // Preserve the entire previous database, including ciphertext and relationships.
                        for (String table : List.of("app_profile", "email_address", "account", "mail", "draft",
                                "attachment", "label", "mail_label", "mail_address", "draft_address")) {
                            try (var exists = connection.prepareStatement("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?")) {
                                exists.setString(1, table);
                                try (var result = exists.executeQuery()) {
                                    if (result.next()) {
                                        statement.execute("ALTER TABLE " + table + " RENAME TO legacy_" + table);
                                    }
                                }
                            }
                        }
                    }
                    if (!legacy && version >= 1 && version < 5) {
                        executeScript(statement, "/db/migrate-mailbox-v5.sql");
                    }
                    executeScript(statement, "/db/schema.sql");
                    boolean pending = ArchiveMigration.prepare(connection);
                    statement.execute("PRAGMA user_version=" + (pending ? 6 : VERSION));
                    return pending;
                }
            });
        } catch (EvermailException e) {
            throw e;
        } catch (Exception e) {
            throw new DatabaseException(ErrorCode.DB_MIGRATION_FAILED, "Database migration failed", e);
        }
    }

    private static void executeScript(Statement statement, String resource) throws IOException, SQLException {
        try (var stream = DatabaseMigrator.class.getResourceAsStream(resource)) {
            if (stream == null) throw new IOException("Missing SQL resource " + resource);
            String script = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            for (String sql : script.split(";")) {
                if (!sql.isBlank()) statement.execute(sql);
            }
        }
    }
}
