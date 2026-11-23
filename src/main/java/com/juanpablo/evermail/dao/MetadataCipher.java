package com.juanpablo.evermail.dao;

import com.juanpablo.evermail.model.CryptoContext;
import com.juanpablo.evermail.service.KeyStoreService;
import com.juanpablo.evermail.util.SecurityUtil;
import javax.crypto.*;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;

/** Short-lived account scope: no retained keys or plaintext cache between database operations. */
public final class MetadataCipher {
    private final SecurityUtil security;
    private final KeyStoreService keys;
    public MetadataCipher(SecurityUtil security, KeyStoreService keys) { this.security = security; this.keys = keys; }
    public Scope account(Connection connection, UUID account) throws SQLException {
        try {
            String ref = Sql.one(connection, "SELECT key_ref FROM account WHERE id_account=?", r -> r.getString(1), account);
            if (ref == null) throw new SQLException("Account key reference is unavailable");
            return new Scope(account, keys.read(ref));
        } catch (Exception failure) { throw new SQLException("Cannot access private metadata", failure); }
    }
    public final class Scope {
        private final UUID account;
        private final SecretKey key;
        private Scope(UUID account, SecretKey key) { this.account = account; this.key = key; }
        public String write(UUID record, String field, String value) throws SQLException {
            if (value == null) return null;
            try { return security.encrypt(value, key, new CryptoContext(account, record, "metadata." + field)); }
            catch (Exception failure) { throw new SQLException("Cannot protect private metadata", failure); }
        }
        public String read(UUID record, String field, String value, boolean encrypted) throws SQLException {
            if (value == null || !encrypted) return value;
            try { return security.decrypt(value, key, new CryptoContext(account, record, "metadata." + field)); }
            catch (Exception failure) { throw new SQLException("Cannot authenticate private metadata", failure); }
        }
        /** Derives the recipient index from the account key, parent record and normalized address. Rebuilding a different parent requires a new index. */
        public String addressKey(UUID record, String address) throws SQLException {
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(key.getEncoded(), "HmacSHA256"));
                return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(
                        (account + "/" + record + "/" + address).getBytes(StandardCharsets.UTF_8)));
            } catch (Exception failure) { throw new SQLException("Cannot protect recipient index", failure); }
        }
    }
}
