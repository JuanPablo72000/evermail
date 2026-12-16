package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.*;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.repository.*;
import com.juanpablo.evermail.util.SecurityUtil;
import lombok.Getter;
import java.nio.file.Path;
import java.time.Clock;
import java.util.function.BiFunction;

/** Owns the services and resources used by the desktop application's backend. */
@Getter
public class BackendContext implements AutoCloseable {
    private final TransactionManager transactions;
    private final KeyStoreService keys;
    private final AccountRepository accounts;
    private final MailRepository mails;
    private final OutboxRepository outbox;
    private final AuthService auth;
    private final ImageProxySessions imageSessions;
    private final AvatarService avatars;
    private final InboxService inbox;
    private final MailSendService sender;
    private final StartupService startup;
    private final MailGateway sessions;

    public BackendContext(Path database, KeyStoreService keys, OAuthGateway oauth, EnvConfig config) throws EvermailException {
        this(database, keys, oauth, config, MailSessionProvider::new);
    }

    /** Allows embedding the backend with a different mail transport. */
    public BackendContext(Path database, KeyStoreService keys, OAuthGateway oauth, EnvConfig config,
                          BiFunction<AuthService, AccountRepository, MailGateway> gatewayFactory) throws EvermailException {
        this(database, keys, oauth, config, gatewayFactory, StorageBudget.local(database));
    }

    private BackendContext(Path database, KeyStoreService keys, OAuthGateway oauth, EnvConfig config,
                           BiFunction<AuthService, AccountRepository, MailGateway> gatewayFactory,
                           StorageBudget budget) throws EvermailException {
        this.keys = keys;
        SecurityUtil security = new SecurityUtil();
        transactions = new TransactionManager(new SqliteConnectionProvider(budget));
        AccountCoordinator coordinator = new AccountCoordinator();
        accounts = new AccountRepository(transactions, security, keys);
        mails = new MailRepository(transactions, accounts, security, keys);
        outbox = new OutboxRepository(transactions, accounts, keys, security);
        auth = new AuthService(accounts, keys, oauth, config, coordinator, Clock.systemUTC());
        imageSessions = new ImageProxySessions(config, auth);
        avatars = new AvatarService(auth, new AvatarRepository(transactions, accounts, security, keys));
        try {
            sessions = java.util.Objects.requireNonNull(gatewayFactory.apply(auth, accounts));
        } catch (RuntimeException failure) {
            try { transactions.close(); } catch (Exception close) { failure.addSuppressed(close); }
            throw failure;
        }
        inbox = new InboxService(sessions, mails, coordinator);
        sender = new MailSendService(sessions, outbox, new ComposeService(), coordinator);
        startup = new StartupService(new DatabaseMigrator(transactions, security, keys), accounts, auth, sender)
                .protectMetadata(new MetadataMigration(transactions, security, keys));
    }

    public static BackendContext create() throws EvermailException {
        SecurityUtil security = new SecurityUtil();
        OsKeyStoreService keys = new OsKeyStoreService(security);
        try {
            Path database = StorageConfig.databasePath();
            return new BackendContext(database, keys, new OAuthClient(), EnvConfig.forBackend(),
                    MailSessionProvider::new, StorageBudget.application(database));
        } catch (Exception e) {
            try {
                keys.close();
            } catch (Exception close) {
                e.addSuppressed(close);
            }
            if (e instanceof EvermailException domain) {
                throw domain;
            }
            throw new ConfigurationException(ErrorCode.CONFIG_INVALID, "Cannot initialize backend", e);
        }
    }

    @Override
    public void close() throws Exception {
        try {
            imageSessions.clear();
            try { closeMailConnections(); }
            finally { transactions.close(); }
        } finally {
            if (keys instanceof AutoCloseable resource) {
                resource.close();
            }
        }
    }

    public void closeMailConnections() throws Exception {
        if (sessions instanceof AutoCloseable resource) resource.close();
    }
}
