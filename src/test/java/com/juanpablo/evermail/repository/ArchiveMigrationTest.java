package com.juanpablo.evermail.repository;

import com.juanpablo.evermail.config.*;
import com.juanpablo.evermail.dao.Sql;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.service.*;
import com.juanpablo.evermail.support.BackendFixture.MemoryKeys;
import com.juanpablo.evermail.util.SecurityUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ArchiveMigrationTest {
    @TempDir
    Path directory;

    @Test void resumesSchemaSixWithVerifiedAccountAndKeepsUnmappedDrafts() throws Exception {
        SecurityUtil security = new SecurityUtil();
        MemoryKeys keys = new MemoryKeys(security);
        keys.create("7");
        try (var db = new TransactionManager(new SqliteConnectionProvider(directory.resolve("mapped.db")))) {
            var migration = new DatabaseMigrator(db, security, keys);
            migration.migrate();
            var accounts = new AccountRepository(db, security, keys);
            var user = accounts.beginProvisioning(new Identity(OAuthProvider.GOOGLE, "verified", "u@example.com", "User"));
            keys.create(user.getKeyRef());
            accounts.activate(user, new OAuthCredentials("access", "refresh", Instant.now().plusSeconds(3600)));
            db.write(c -> {
                Sql.update(c, "DROP TABLE archived_mail");
                Sql.update(c, "DROP TABLE account_archive");
                Sql.update(c, "CREATE TABLE legacy_account(id_account INTEGER PRIMARY KEY,id_address INTEGER)");
                Sql.update(c, "CREATE TABLE legacy_account_map(legacy_id INTEGER PRIMARY KEY,account_id TEXT)");
                Sql.update(c, "CREATE TABLE legacy_email_address(id_address INTEGER PRIMARY KEY,email TEXT)");
                Sql.update(c, "CREATE TABLE legacy_draft(id_account INTEGER,content TEXT)");
                Sql.update(c, "CREATE TABLE legacy_mail(id_mail INTEGER PRIMARY KEY,id_account INTEGER,id_sender_address INTEGER,subject TEXT,date_received TEXT,body_plain_text TEXT)");
                Sql.update(c, "INSERT INTO legacy_email_address VALUES(1,'u@example.com')");
                Sql.update(c, "INSERT INTO legacy_account VALUES(7,1)");
                Sql.update(c, "INSERT INTO legacy_account_map VALUES(7,?)", user.getId());
                Sql.update(c, "INSERT INTO legacy_draft VALUES(7,'preserve')");
                Sql.update(c, "INSERT INTO legacy_mail VALUES(3,7,1,'first','date',?)", encryptLegacy("one", keys.read("7")));
                Sql.update(c, "INSERT INTO legacy_mail VALUES(4,7,1,'second','date','invalid')");
                Sql.update(c, "PRAGMA user_version=6");
                return null;
            });
            migration.migrate();
            assertThrows(com.juanpablo.evermail.exception.CryptoException.class,
                    () -> migration.finishArchive(Deadline.after(Duration.ofSeconds(10))));
            assertEquals(6, (int) db.read(c -> Sql.one(c, "PRAGMA user_version", r -> r.getInt(1))));
            var mails = new MailRepository(db, accounts, security, keys);
            assertEquals("one", mails.archiveBody(user.getId(), 3));
            db.write(c -> Sql.update(c, "UPDATE legacy_mail SET body_plain_text=? WHERE id_mail=4",
                    encryptLegacy("two", keys.read("7"))));
            var retry = new DatabaseMigrator(db, security, keys);
            retry.migrate();
            retry.finishArchive(Deadline.after(Duration.ofSeconds(10)));
            assertEquals("two", mails.archiveBody(user.getId(), 4));
            assertEquals(2, mails.archiveHeaders(user.getId(), Long.MAX_VALUE).size());
            assertEquals("refresh", accounts.readCredentials(user.getId()).getRefreshToken());
            assertEquals("preserve", db.read(c -> Sql.one(c, "SELECT content FROM legacy_draft", r -> r.getString(1))));
            assertNull(accounts.findForLogin(new Identity(OAuthProvider.GOOGLE, "different", user.getEmail(), "User")));
        }
    }

    private String encryptLegacy(String value, SecretKey key) throws Exception {
        byte[] nonce = new byte[12];
        new java.security.SecureRandom().nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
        byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array());
    }

    @Test
    void importsCredentialsPreservesArchiveAndReauthorizesWithoutChangingKey() throws Exception {
        SecurityUtil security = new SecurityUtil();
        MemoryKeys keys = new MemoryKeys(security);
        keys.create("7");
        try (TransactionManager transactions = new TransactionManager(new SqliteConnectionProvider(directory.resolve("old.db")))) {
            transactions.write(c -> {
                Sql.update(c, "CREATE TABLE email_address(id_address INTEGER PRIMARY KEY,email TEXT)");
                Sql.update(c, """
                        CREATE TABLE account(id_account INTEGER PRIMARY KEY,id_profile INTEGER,id_address INTEGER,
                        provider TEXT,account_name TEXT,access_token TEXT,refresh_token TEXT,token_expires_at TEXT)
                        """);
                Sql.update(c, """
                        CREATE TABLE mail(id_mail INTEGER PRIMARY KEY,id_account INTEGER REFERENCES account(id_account) ON DELETE CASCADE,
                        id_sender_address INTEGER,subject TEXT,date_received TEXT,body_plain_text TEXT)
                        """);
                Sql.update(c, "INSERT INTO email_address VALUES(1,'user@example.com')");
                Sql.update(c, "INSERT INTO account VALUES(7,1,1,'GOOGLE','User',?,?,?)",
                        encryptLegacy("old-access", keys.read("7")), encryptLegacy("old-refresh", keys.read("7")),
                        LocalDateTime.now().plusHours(1).toString());
                Sql.update(c, "INSERT INTO mail VALUES(3,7,1,'Archived','2026-09-19',?)",
                        encryptLegacy("Original body", keys.read("7")));
                return null;
            });
            var migrator = new DatabaseMigrator(transactions, security, keys);
            migrator.migrate();
            AccountRepository accounts = new AccountRepository(transactions, security, keys);
            migrator.migrate();
            migrator.finishArchive(Deadline.after(Duration.ofSeconds(10)));
            migrator.migrate();
            migrator.finishArchive(Deadline.after(Duration.ofSeconds(10)));
            Account migrated = accounts.list().getFirst();
            assertEquals(1, accounts.list().size());
            assertEquals(AccountStatus.REAUTH_REQUIRED, migrated.getStatus());
            assertEquals("old-refresh", accounts.readCredentials(migrated.getId()).getRefreshToken());
            assertEquals(0, (int) transactions.read(c -> Sql.one(c,
                    "SELECT count(*) FROM sqlite_master WHERE name GLOB 'legacy_*'", r -> r.getInt(1))));
            assertEquals(7, (int) transactions.read(c -> Sql.one(c, "PRAGMA user_version", r -> r.getInt(1))));
            var archive = new MailRepository(transactions, accounts, security, keys);
            assertEquals(1, archive.archiveHeaders(migrated.getId(), Long.MAX_VALUE).size());
            assertEquals("Original body", archive.archiveBody(migrated.getId(), 3));
            byte[] keyBefore = keys.read(migrated.getKeyRef()).getEncoded();
            OAuthGateway oauth = new OAuthGateway() {
                public AuthorizationResult authorize(ProviderConfig config, CancellationToken cancel) {
                    return new AuthorizationResult(new Identity(OAuthProvider.GOOGLE, "verified|subject", "user@example.com", "User"),
                            new OAuthCredentials("new-access", "new-refresh", Instant.now().plusSeconds(3600)));
                }
                public OAuthCredentials refresh(ProviderConfig config, OAuthCredentials previous, Deadline deadline) {
                    return previous;
                }
            };
            AuthService auth = new AuthService(accounts, keys, oauth, new EnvConfig(name -> name.endsWith("_REDIRECT_PORT") ? null : "configured"),
                    new AccountCoordinator(), Clock.systemUTC());
            Account authorized = auth.login(OAuthProvider.GOOGLE, new CancellationToken());
            assertEquals(migrated.getId(), authorized.getId());
            assertArrayEquals(keyBefore, keys.read(authorized.getKeyRef()).getEncoded());
            assertEquals("verified|subject", authorized.getProviderSubject());
            assertEquals("Original body", archive.archiveBody(authorized.getId(), 3));
            auth.logout(authorized.getId());
            migrator.migrate();
            migrator.finishArchive(Deadline.after(Duration.ofSeconds(10)));
            assertTrue(accounts.list().isEmpty());
            assertFalse(keys.values.containsKey("7"));
            assertEquals(0, (long) transactions.read(c -> Sql.one(c, "SELECT COUNT(*) FROM archived_mail", rs -> rs.getLong(1))));
        }
    }
}
