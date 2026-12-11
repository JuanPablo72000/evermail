package com.juanpablo.evermail.integration;

import com.juanpablo.evermail.application.SessionSnapshot;
import com.juanpablo.evermail.dao.Sql;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.presentation.MailViewState;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import static org.junit.jupiter.api.Assertions.*;

@Tag("integration")
class InboxFlowIntegrationTest {
    @TempDir Path directory;

    @Test void searchFindsAnUnloadedMessageAndFallsBackToCachedHeadings() throws Exception {
        try (var app = new IntegrationHarness(directory.resolve("search.db"))) {
            Account account = app.seed();
            var ordinary = app.startReady().inbox().items();
            app.gateway.searchMatches = IntegrationHarness.page(90, 90).getMessages();
            app.presenter.searchInbox("Mail 90");
            var online = app.await(s -> s.inbox().searching() && !s.inbox().loading()).inbox();
            assertFalse(online.stale());
            assertEquals(1, online.items().size());
            MailHeader match = online.items().getFirst();
            assertEquals(90, match.getRemoteId().getUid());
            assertEquals(ordinary.stream().map(MailHeader::getId).toList(), app.context.getMails()
                    .readInbox(account.getId(), null, 50).getItems().stream().map(MailHeader::getId).toList());

            app.presenter.openMail(match.getId());
            app.await(s -> s.reader().phase() == MailViewState.ReaderPhase.READY);
            assertTrue(app.presenter.state().inbox().items().getFirst().isRead());
            app.presenter.backToInbox();
            app.gateway.offline = true;
            app.presenter.searchInbox("MAIL 90");
            var offline = app.await(s -> s.inbox().searching() && !s.inbox().loading()).inbox();
            assertTrue(offline.stale());
            assertEquals(match.getId(), offline.items().getFirst().getId());
            app.presenter.searchInbox("");
            assertEquals(ordinary, app.presenter.state().inbox().items());
        }
    }

    @Test void startupShowsPreviousCacheAndRefreshKeepsExistingIds() throws Exception {
        try (var app = new IntegrationHarness(directory.resolve("inbox.db"))) {
            Account account = app.seed();
            var gate = new ScriptedMailGateway.Gate();
            app.gateway.latestGate = gate;
            app.presenter.start();
            var cached = app.await(s -> s.inbox().loading() && s.inbox().items().size() == 50);
            assertTrue(gate.entered.await(5, TimeUnit.SECONDS));
            assertEquals(SessionSnapshot.Phase.READY, cached.session().phase());
            assertEquals(account.getId(), cached.session().account().getId());
            assertEquals(50, cached.inbox().items().size());
            assertEquals(50, cached.inbox().items().getFirst().getRemoteId().getUid());
            assertEquals(50, app.count("mail"));
            Map<Long, UUID> cachedIds = cached.inbox().items().stream().collect(Collectors.toMap(
                    m -> m.getRemoteId().getUid(), MailHeader::getId));

            gate.release.countDown();
            var refreshed = app.await(s -> !s.inbox().loading());
            assertNull(refreshed.inbox().error());
            assertFalse(refreshed.inbox().stale());
            assertEquals(50, refreshed.inbox().items().size());
            assertEquals(60, refreshed.inbox().items().getFirst().getRemoteId().getUid());
            assertEquals(11, refreshed.inbox().items().getLast().getRemoteId().getUid());
            assertEquals(50, refreshed.inbox().items().stream().map(MailHeader::getId).distinct().count());
            refreshed.inbox().items().forEach(m -> {
                UUID cachedId = cachedIds.get(m.getRemoteId().getUid());
                if (cachedId != null) assertEquals(cachedId, m.getId());
            });
            Map<Long, UUID> original = refreshed.inbox().items().stream().collect(Collectors.toMap(
                    m -> m.getRemoteId().getUid(), MailHeader::getId));
            app.presenter.refreshInbox();
            var again = app.await(s -> !s.inbox().loading());
            again.inbox().items().forEach(m -> assertEquals(original.get(m.getRemoteId().getUid()), m.getId()));
            assertEquals(60, app.count("mail"));
        }
    }

    @Test void offlineRefreshKeepsCacheReadableAndRecoversWithoutChangingSession() throws Exception {
        try (var app = new IntegrationHarness(directory.resolve("offline.db"))) {
            Account account = app.seed();
            var ready = app.startReady();
            MailHeader mail = ready.inbox().items().getFirst();
            app.presenter.openMail(mail.getId());
            app.await(s -> s.reader().phase() == MailViewState.ReaderPhase.READY);
            app.presenter.backToInbox();
            String body = "Private cached message for offline reading";
            app.context.getMails().saveContent(account.getId(), mail.getId(), new RemoteMailContent(body, List.of()));
            String cipher = app.context.getTransactions().read(c -> Sql.one(c,
                    "SELECT body_cipher FROM mail WHERE id_mail = ?", rs -> rs.getString(1), mail.getId().toString()));
            assertNotNull(cipher);
            assertFalse(cipher.contains(body));
            app.gateway.offline = true;
            app.presenter.refreshInbox();
            var offline = app.await(s -> !s.inbox().loading());
            long sessionVersion = offline.session().version();
            assertNotNull(offline.inbox().error());
            assertTrue(offline.inbox().stale());
            assertEquals(50, offline.inbox().items().size());

            app.presenter.openMail(mail.getId());
            var reader = app.await(s -> s.reader().phase() == MailViewState.ReaderPhase.READY);
            assertEquals(body, reader.reader().content().getContent().getPlainText());
            assertTrue(app.context.getMails().findHeader(account.getId(), mail.getId()).isRead());

            app.gateway.offline = false;
            app.presenter.backToInbox();
            app.presenter.refreshInbox();
            var recovered = app.await(s -> !s.inbox().loading());
            assertNull(recovered.inbox().error());
            assertFalse(recovered.inbox().stale());
            assertEquals(sessionVersion, recovered.session().version());
            assertEquals(account.getId(), recovered.session().account().getId());
            assertEquals(60, recovered.inbox().items().getFirst().getRemoteId().getUid());
            assertEquals(60, app.count("mail"));
            assertEquals(mail.getId(), recovered.inbox().items().stream()
                    .filter(m -> m.getRemoteId().equals(mail.getRemoteId())).findFirst().orElseThrow().getId());
        }
    }
}
