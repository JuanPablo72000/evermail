package com.juanpablo.evermail.application;

import com.juanpablo.evermail.config.*;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.service.*;
import java.util.UUID;

/** Owns backend resources. Account operations use the account worker and sender photo lookups use the avatar worker. */
public interface BackendAccess extends AutoCloseable {
    StartupResult start(Deadline deadline) throws Exception;
    Account login(OAuthProvider provider, CancellationToken cancellation) throws Exception;
    void logout(UUID accountId, Deadline deadline) throws Exception;
    InboxService inbox();
    MailSendService sender();
    default AvatarPhoto avatar(Account account, String email, boolean online, Deadline deadline) throws Exception {
        return AvatarPhoto.empty(AvatarPhoto.Status.ABSENT);
    }
    default void resetAvatars() { }

    static BackendAccess open() throws Exception {
        return from(BackendContext.create());
    }

    /** Transfers ownership of an assembled context to this adapter. */
    static BackendAccess from(BackendContext context) {
        return new BackendAccess() {
            private boolean initialized;
            public StartupResult start(Deadline deadline) throws Exception {
                StartupResult result = context.getStartup().start(deadline);
                initialized = true;
                context.getMails().clearInboxCache(); // Also recover cache left by a forced shutdown.
                return result;
            }
            public Account login(OAuthProvider provider, CancellationToken cancellation) throws Exception {
                context.closeMailConnections();
                return context.getAuth().login(provider, cancellation);
            }
            public void logout(UUID accountId, Deadline deadline) throws Exception {
                context.closeMailConnections();
                context.getAuth().logout(accountId, deadline);
            }
            public InboxService inbox() { return context.getInbox(); }
            public MailSendService sender() { return context.getSender(); }
            public AvatarPhoto avatar(Account account, String email, boolean online, Deadline deadline) throws Exception {
                return context.getAvatars().load(account, email, online, deadline);
            }
            public void resetAvatars() { context.getAvatars().reset(); }
            public void close() throws Exception {
                try {
                    if (initialized) context.getMails().clearInboxCache();
                } finally { context.close(); }
            }
        };
    }
}
