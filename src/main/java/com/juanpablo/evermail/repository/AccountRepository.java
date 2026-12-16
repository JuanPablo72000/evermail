package com.juanpablo.evermail.repository;

import com.juanpablo.evermail.dao.*;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.service.KeyStoreService;
import com.juanpablo.evermail.util.SecurityUtil;
import java.util.*;

/** Links provider identity and recoverable account state to encrypted credentials and an operating-system key reference. */
public class AccountRepository {
    private final TransactionManager transactions;
    private final AccountDAO dao = new AccountDAO();
    private final SecurityUtil security;
    private final KeyStoreService keys;

    public AccountRepository(TransactionManager transactions, SecurityUtil security, KeyStoreService keys) {
        this.transactions = transactions;
        this.security = security;
        this.keys = keys;
    }

    public Account find(UUID id) throws EvermailException {
        AccountDAO.Row row = transactions.read(c -> dao.find(c, id));
        return row == null ? null : row.getAccount();
    }

    public Account require(UUID id) throws EvermailException {
        return requireRow(id).getAccount();
    }

    private AccountDAO.Row requireRow(UUID id) throws EvermailException {
        AccountDAO.Row row = transactions.read(c -> dao.find(c, id));
        Account account = row == null ? null : row.getAccount();
        if (account == null || account.getStatus() == AccountStatus.DISCONNECTING
                || account.getStatus() == AccountStatus.PROVISIONING) {
            throw new SessionException(ErrorCode.SESSION_UNAVAILABLE, "Account is unavailable");
        }
        return row;
    }

    public Account findByIdentity(Identity identity) throws EvermailException {
        AccountDAO.Row row = transactions.read(c -> dao.findByIdentity(c, identity));
        return row == null ? null : row.getAccount();
    }

    public List<Account> list() throws EvermailException {
        return transactions.read(c -> dao.list(c).stream().map(AccountDAO.Row::getAccount).toList());
    }

    public Account beginProvisioning(Identity identity) throws EvermailException {
        Account account = new Account(UUID.randomUUID(), identity.getProvider(), identity.getSubject(),
                identity.getEmail(), identity.getDisplayName(), UUID.randomUUID().toString(), AccountStatus.PROVISIONING);
        transactions.write(c -> {
            dao.insert(c, new AccountDAO.Row(account, null, null, null));
            return null;
        });
        return account;
    }

    public void activate(Account account, OAuthCredentials credentials) throws EvermailException {
        if (credentials.getRefreshToken() == null || credentials.getRefreshToken().isBlank()
                || credentials.getAccessToken() == null || credentials.getExpiresAt() == null) {
            throw new OAuthAuthenticationException(ErrorCode.OAUTH_INVALID_CREDENTIALS, "Reusable credentials are required");
        }
        var key = keys.read(account.getKeyRef());
        String access = security.encrypt(credentials.getAccessToken(), key, new CryptoContext(account.getId(), account.getId(), "access"));
        String refresh = security.encrypt(credentials.getRefreshToken(), key, new CryptoContext(account.getId(), account.getId(), "refresh"));
        transactions.write(c -> {
            AccountDAO.Row current = dao.find(c, account.getId());
            if (current == null || current.getAccount().getStatus() == AccountStatus.DISCONNECTING) {
                throw new SessionException(ErrorCode.SESSION_UNAVAILABLE, "Account is closing");
            }
            dao.update(c, new AccountDAO.Row(account.withStatus(AccountStatus.ACTIVE), access, refresh, credentials.getExpiresAt()));
            if (!current.getAccount().getProviderSubject().equals(account.getProviderSubject())) {
                Sql.update(c, "UPDATE account_archive SET pending_identity=0 WHERE id_account=?", account.getId());
            }
            return null;
        });
    }

    public OAuthCredentials readCredentials(UUID id) throws EvermailException {
        AccountDAO.Row row = requireRow(id);
        Account account = row.getAccount();
        var key = keys.read(account.getKeyRef());
        if (row.getAccessCipher() == null || row.getRefreshCipher() == null) {
            throw new OAuthAuthenticationException(ErrorCode.REAUTH_REQUIRED, "Authorization is required");
        }
        return new OAuthCredentials(security.decrypt(row.getAccessCipher(), key, new CryptoContext(id, id, "access")),
                security.decrypt(row.getRefreshCipher(), key, new CryptoContext(id, id, "refresh")), row.getExpiresAt());
    }

    public void setStatus(UUID id, AccountStatus status) throws EvermailException {
        transactions.write(c -> {
            if (Sql.update(c, "UPDATE account SET status=? WHERE id_account=?", status, id) != 1) {
                throw new SessionException(ErrorCode.SESSION_UNAVAILABLE, "Account not found");
            }
            return null;
        });
    }

    public Account findForLogin(Identity identity) throws EvermailException {
        return transactions.read(c -> {
            var verified = dao.findByIdentity(c, identity);
            if (verified != null) return verified.getAccount();
            UUID pending = Sql.one(c, """
                    SELECT a.id_account FROM account a JOIN account_archive b ON a.id_account=b.id_account
                    WHERE b.pending_identity=1 AND a.status='REAUTH_REQUIRED' AND a.provider=? AND a.email=?
                    """, r -> UUID.fromString(r.getString(1)), identity.getProvider(), identity.getEmail());
            return pending == null ? null : dao.find(c, pending).getAccount();
        });
    }

    public void deleteKeys(Account account) throws EvermailException {
        String source = transactions.read(c -> Sql.one(c,
                "SELECT source_key FROM account_archive WHERE id_account=?", r -> r.getString(1), account.getId()));
        if (source != null && !source.equals(account.getKeyRef())) keys.delete(source);
        keys.delete(account.getKeyRef());
    }

    public void deleteLocal(UUID id) throws EvermailException {
        transactions.write(c -> {
            Sql.update(c, "DELETE FROM mail WHERE id_account=?", id);
            Sql.update(c, "DELETE FROM outbox_message WHERE id_account=?", id);
            Sql.update(c, "DELETE FROM account WHERE id_account=?", id);
            return null;
        });
    }
}
