package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.*;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.repository.AccountRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/** Coordinates OAuth authorization, key provisioning, credential renewal and recoverable local logout. */
public class AuthService {
    private final AccountRepository accounts;
    private final KeyStoreService keys;
    private final OAuthGateway oauth;
    private final EnvConfig config;
    private final AccountCoordinator coordinator;
    private final Clock clock;
    private volatile Proof proof;

    private static final class Proof {
        final UUID account;
        final String token;
        final Instant until;
        Proof(UUID account, String token, Instant until) {
            this.account = account;
            this.token = token;
            this.until = until;
        }
    }

    private void remember(UUID id, OAuthCredentials tokens) {
        String token = tokens.getIdentityProof();
        proof = token == null ? null : new Proof(id, token, Instant.now(clock).plusSeconds(2700));
    }

    // A cold start has only encrypted mail credentials. Ask the provider for a new OIDC assertion.
    String proxyProof(UUID id, Deadline deadline) throws EvermailException {
        return coordinator.exclusive(id, deadline, () -> {
            var current = proof;
            if (current != null && id.equals(current.account) && current.until.isAfter(Instant.now(clock)))
                return current.token;
            return credentials(id, deadline, true).getIdentityProof();
        });
    }

    void clearProof() { proof = null; }

    public AuthService(AccountRepository accounts, KeyStoreService keys, OAuthGateway oauth,
                       EnvConfig config, AccountCoordinator coordinator, Clock clock) {
        this.accounts = accounts;
        this.keys = keys;
        this.oauth = oauth;
        this.config = config;
        this.coordinator = coordinator;
        this.clock = clock;
    }

    public synchronized Account login(OAuthProvider provider, CancellationToken cancellation) throws EvermailException {
        AuthorizationResult result = oauth.authorize(config.loadProvider(provider), cancellation);
        cancellation.check();
        Account existing = accounts.findForLogin(result.getIdentity());
        if (existing != null) {
            return coordinator.exclusive(existing.getId(), Deadline.after(AppConstants.STARTUP_BUDGET), () -> {
                Account current = accounts.require(existing.getId());
                OAuthCredentials tokens = result.getCredentials();
                if (tokens.getRefreshToken() == null || tokens.getRefreshToken().isBlank()) {
                    tokens = tokens.withRefreshToken(accounts.readCredentials(current.getId()).getRefreshToken());
                }
                Account updated = current.withProviderSubject(result.getIdentity().getSubject()).withEmail(result.getIdentity().getEmail()).withDisplayName(result.getIdentity().getDisplayName());
                accounts.activate(updated, tokens);
                remember(updated.getId(), tokens);
                return updated.withStatus(AccountStatus.ACTIVE);
            });
        }
        if (result.getCredentials().getRefreshToken() == null || result.getCredentials().getRefreshToken().isBlank()) {
            throw new OAuthAuthenticationException(ErrorCode.OAUTH_INVALID_CREDENTIALS, "Offline authorization is required");
        }
        Account account = accounts.beginProvisioning(result.getIdentity());
        try {
            keys.create(account.getKeyRef());
            accounts.activate(account, result.getCredentials());
            remember(account.getId(), result.getCredentials());
            return account.withStatus(AccountStatus.ACTIVE);
        } catch (EvermailException e) {
            try {
                keys.delete(account.getKeyRef());
                accounts.deleteLocal(account.getId());
            } catch (EvermailException cleanup) {
                e.addSuppressed(cleanup);
                // PROVISIONING remains recoverable at the next startup.
            }
            throw e;
        }
    }

    public OAuthCredentials ensureCredentials(UUID id, Deadline deadline) throws EvermailException {
        return coordinator.exclusive(id, deadline, () -> credentials(id, deadline, false));
    }

    private OAuthCredentials credentials(UUID id, Deadline deadline, boolean renew) throws EvermailException {
        Account account = accounts.require(id);
        if (account.getStatus() == AccountStatus.REAUTH_REQUIRED) {
            throw new OAuthAuthenticationException(ErrorCode.REAUTH_REQUIRED, "Please authorize this account again");
        }
        OAuthCredentials credentials = accounts.readCredentials(id);
        if (!renew && credentials.getExpiresAt().isAfter(Instant.now(clock).plus(AppConstants.TOKEN_REFRESH_MARGIN))) {
            return credentials;
        }
        try {
            OAuthCredentials updated = oauth.refresh(config.loadProvider(account.getProvider()), credentials, deadline);
            accounts.activate(account, updated);
            remember(id, updated);
            return updated;
        } catch (OAuthAuthenticationException e) {
            if (e.getErrorCode() == ErrorCode.REAUTH_REQUIRED || e.getErrorCode() == ErrorCode.OAUTH_MAIL_PERMISSION_MISSING) {
                accounts.setStatus(id, AccountStatus.REAUTH_REQUIRED);
            }
            throw e;
        }
    }

    /** Checks local credentials and key availability at startup. The next operation that needs network credentials handles renewal. */
    public StartupResult restoreSession(Deadline deadline) throws EvermailException {
        deadline.check();
        for (Account account : accounts.list()) {
            deadline.check();
            if (account.getStatus() == AccountStatus.ACTIVE) {
                keys.read(account.getKeyRef());
                // Expiration does not imply offline: the initial inbox request renews
                // credentials on demand, without blocking local session restoration.
                accounts.readCredentials(account.getId());
                deadline.check();
                return new StartupResult(account, StartupStatus.READY);
            }
            if (account.getStatus() == AccountStatus.REAUTH_REQUIRED) {
                keys.read(account.getKeyRef());
                deadline.check();
                return new StartupResult(account, StartupStatus.OFFLINE);
            }
        }
        deadline.check();
        return new StartupResult(null, StartupStatus.LOGIN_REQUIRED);
    }

    public void logout(UUID id) throws EvermailException {
        logout(id, Deadline.after(AppConstants.STARTUP_BUDGET));
    }

    /** Marks the account as disconnecting before deleting its key and local records, so startup can finish an interrupted logout. */
    public void logout(UUID id, Deadline deadline) throws EvermailException {
        coordinator.exclusive(id, deadline, () -> {
            Account account = accounts.find(id);
            if (account == null) {
                return null;
            }
            clearProof();
            accounts.setStatus(id, AccountStatus.DISCONNECTING);
            accounts.deleteKeys(account);
            accounts.deleteLocal(id);
            return null;
        });
    }

    public void recoverAccountLifecycle() throws EvermailException {
        recoverAccountLifecycle(Deadline.after(AppConstants.STARTUP_BUDGET));
    }

    public void recoverAccountLifecycle(Deadline deadline) throws EvermailException {
        deadline.check();
        for (Account account : accounts.list()) {
            deadline.check();
            if (account.getStatus() == AccountStatus.PROVISIONING || account.getStatus() == AccountStatus.DISCONNECTING) {
                logout(account.getId(), deadline);
            }
        }
        deadline.check();
    }
}
