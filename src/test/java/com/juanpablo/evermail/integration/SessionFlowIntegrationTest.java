package com.juanpablo.evermail.integration;

import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.navigation.NavigationRules.Route;
import com.juanpablo.evermail.presentation.MailViewState;
import com.juanpablo.evermail.support.BackendFixture.MemoryKeys;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

@Tag("integration")
class SessionFlowIntegrationTest {
    @TempDir Path directory;

    @Test void reopeningOfflineRetainsCachedMailAndLocalReadState() throws Exception {
        Path database = directory.resolve("close.db");
        Account account;
        MemoryKeys keys;
        UUID inboxId;
        UUID draftId;
        try (var app = new IntegrationHarness(database)) {
            account = app.seed(); keys = app.keys;
            var draft = new RemoteMessage(new RemoteMailHeader(new RemoteMailId(MailFolder.DRAFTS, "Drafts", 1, 1),
                    "<draft@example.com>", "owner@example.com", "Owner", "Draft", Instant.EPOCH), List.of());
            app.context.getMails().saveMailboxPage(account.getId(),
                    new RemoteInboxPage(MailFolder.DRAFTS, "Drafts", 1, 1, 1, List.of(draft), false), true);
            draftId = app.context.getMails().readMailbox(account.getId(), MailFolder.DRAFTS, null, 50).getItems().getFirst().getId();
            app.context.getMails().saveContent(account.getId(), draftId, new RemoteMailContent("Cached draft", List.of()));
            var ready = app.startReady();
            inboxId = ready.inbox().items().getFirst().getId();
            app.presenter.openMail(inboxId);
            app.await(s -> s.reader().phase() == MailViewState.ReaderPhase.READY);
        }
        assertTrue(keys.values.containsKey(account.getKeyRef()));
        var offline = new ScriptedMailGateway();
        offline.offline = true;
        try (var reopened = new IntegrationHarness(database, keys, offline)) {
            var ready = reopened.startReady();
            assertEquals(account.getId(), ready.session().account().getId());
            assertEquals(inboxId, ready.inbox().items().getFirst().getId());
            assertNotNull(reopened.context.getMails().readInbox(account.getId(), null, 50).getNextCursor());
            assertTrue(reopened.context.getMails().findHeader(account.getId(), inboxId).isRead());
            assertEquals("Cached draft", reopened.context.getMails().readContent(account.getId(), draftId).getPlainText());
            reopened.presenter.openMail(inboxId);
            var reader = reopened.await(s -> s.reader().phase() == MailViewState.ReaderPhase.READY);
            assertEquals("Late remote body", reader.reader().content().getContent().getPlainText());
            assertEquals(0, offline.bodyRequests.get());
        }
    }

    @Test void logoutClearsPresentationAndDiscardsLateBodyBeforeDeletingLocalAccount() throws Exception {
        try (var app = new IntegrationHarness(directory.resolve("logout.db"))) {
            var account = app.seed();
            var gate = new ScriptedMailGateway.Gate();
            app.gateway.contentGate = gate;
            var ready = app.startReady();
            app.presenter.openMail(ready.inbox().items().getFirst().getId());
            app.await(s -> s.reader().phase() == MailViewState.ReaderPhase.HEADER_LOADING);
            assertTrue(gate.entered.await(5, TimeUnit.SECONDS));
            app.presenter.requestLogout();
            app.presenter.confirmLogout();
            int afterLogout = app.notifications.size();
            assertTrue(app.presenter.state().inbox().items().isEmpty());
            assertNull(app.presenter.state().reader().content());
            assertNull(app.presenter.state().session().account());

            gate.release.countDown();
            app.await(s -> s.route() == Route.LOGIN && !s.sessionBusy());
            app.drainCallbacks();
            assertNull(app.presenter.state().sessionError());
            for (var state : app.notifications.subList(afterLogout, app.notifications.size())) {
                assertTrue(state.inbox().items().isEmpty());
                assertNull(state.reader().content());
                assertNull(state.reader().header());
            }
            assertFalse(app.keys.values.containsKey(account.getKeyRef()));
            for (String table : new String[]{"account", "mail", "mail_recipient", "inbox_state", "outbox_message", "outbox_recipient"})
                assertEquals(0, app.count(table), table + " must be empty after logout");
            assertEquals(1, app.gateway.bodyRequests.get());
            assertEquals(0, app.gateway.activeSessions.get());
        }
    }
}
