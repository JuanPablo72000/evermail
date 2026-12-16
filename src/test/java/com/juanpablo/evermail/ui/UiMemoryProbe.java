package com.juanpablo.evermail.ui;

import com.juanpablo.evermail.application.*;
import com.juanpablo.evermail.config.ImageSettings;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.presentation.ComposeDraft;
import com.juanpablo.evermail.presentation.PresentationBackend;
import com.juanpablo.evermail.util.HtmlMail;
import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.platform.win32.Kernel32;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.IntStream;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.web.WebView;
import javafx.stage.Stage;

/** Opt-in diagnostic with synthetic messages and no real account or network. */
public final class UiMemoryProbe {
    private static MailWindow window;
    private static Stage stage;
    private static final double MIB = 1024.0 * 1024;
    private static final List<WeakReference<Node>> detachedViews = new ArrayList<>();
    private static final List<WeakReference<Node>> detachedRenderers = new ArrayList<>();
    private static final List<String> report = new ArrayList<>(List.of(
            "phase,java_heap_used_mib,working_set_mib,private_commit_mib,detached_views_alive,detached_renderers_alive"));

    public static void main(String[] args) throws Exception {
        var ready = new CountDownLatch(1);
        Platform.startup(() -> { Platform.setImplicitExit(false); ready.countDown(); });
        if (!ready.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("JavaFX startup timed out");
        try {
            sample("toolkit");
            fx(() -> {
                stage = new Stage();
                window = new MailWindow(stage, new OfflineBackend(), uri -> {}, () -> {},
                        new ImageSettings(Path.of("build/memory-probe/images.properties")));
                stage.setScene(new Scene(window.root(), 1280, 720));
                return null;
            });
            await(() -> window.root().lookup("#googleButton") != null);
            sample("login");
            fx(() -> { ((Button) window.root().lookup("#googleButton")).fire(); return null; });
            awaitInbox();
            sample("inbox_50");
            open(0);
            await(() -> window.root().lookup(".reader-text") instanceof javafx.scene.control.TextArea text
                    && text.getText().equals("Correo de prueba"));
            sample("text");
            backToInbox();
            open(1);
            awaitHtml();
            sample("html");
            backToInbox();
            sample("inbox_after_html");
            for (int repeat = 0; repeat < 5; repeat++) {
                open(1);
                awaitHtml();
                backToInbox();
            }
            sample("inbox_after_6_html");
            for (int batch = 1; batch <= 3; batch++) {
                for (int repeat = 0; repeat < 12; repeat++) {
                    open(2);
                    awaitHtml();
                    backToInbox();
                }
                sample("inbox_after_" + (batch * 12) + "_attachments");
            }
            Path output = Path.of("build/reports/memory/ui-memory.csv");
            Files.createDirectories(output.getParent());
            Files.write(output, report);
        } finally {
            fx(() -> { if (window != null) window.close(); if (stage != null) stage.close(); return null; });
            Platform.exit();
        }
    }

    private static void open(int index) throws Exception {
        fx(() -> {
            rememberView();
            ListView<?> list = (ListView<?>) window.root().lookup("#mailList");
            list.getSelectionModel().select(index);
            list.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
            return null;
        });
    }

    private static void backToInbox() throws Exception {
        fx(() -> {
            rememberView();
            Node bar = window.root().lookup("#attachments");
            if (bar != null && bar.isVisible()) {
                detachedViews.add(new WeakReference<>(bar));
                for (Node button : ((javafx.scene.layout.FlowPane) bar).getChildren())
                    detachedViews.add(new WeakReference<>(button));
            }
            Node renderer = window.root().lookup(".web-view");
            if (renderer != null) detachedRenderers.add(new WeakReference<>(renderer));
            ((Button) window.root().lookup("#backButton")).fire();
            return null;
        });
        awaitInbox();
    }

    private static void rememberView() {
        Node current = ((BorderPane)window.root()).getCenter();
        detachedViews.add(new WeakReference<>(current));
        if (current instanceof ScrollPane scroll) detachedViews.add(new WeakReference<>(scroll.getContent()));
    }

    private static void awaitInbox() throws Exception {
        await(() -> window.root().lookup("#mailList") instanceof ListView<?> list && list.getItems().size() == 50);
    }

    private static void awaitHtml() throws Exception {
        await(() -> window.root().lookup(".web-view") instanceof WebView web && web.getEngine().getDocument() != null);
    }

    private static void await(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            if (fx(() -> {
                window.root().applyCss();
                window.root().layout();
                return condition.call();
            })) return;
            Thread.sleep(25);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException("The simulated view did not reach its expected state");
    }

    private static void sample(String phase) throws Exception {
        fx(() -> {
            if (window != null) window.root().snapshot(null, null);
            return null;
        });
        // Let rendering finish, then measure the objects retained in the heap.
        System.gc();
        Thread.sleep(500);
        fx(() -> null);
        System.gc();
        Thread.sleep(500);
        long heap = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        detachedViews.removeIf(ref -> ref.refersTo(null));
        detachedRenderers.removeIf(ref -> ref.refersTo(null));
        String line = String.format(Locale.ROOT, "%s,%.2f,%s,%d,%d", phase, heap / MIB, windowsMemory(),
                detachedViews.size(), detachedRenderers.size());
        report.add(line);
        System.out.println(line);
    }

    private static String windowsMemory() {
        if (!com.sun.jna.Platform.isWindows()) return ",";
        // PROCESS_MEMORY_COUNTERS_EX has two DWORDs followed by nine SIZE_Ts.
        int sizeT = Native.SIZE_T_SIZE;
        try (Memory counters = new Memory(8L + 9L * sizeT)) {
            counters.setInt(0, (int) counters.size());
            var getMemory = NativeLibrary.getInstance("psapi")
                    .getFunction("GetProcessMemoryInfo", Function.ALT_CONVENTION);
            if (getMemory.invokeInt(new Object[]{Kernel32.INSTANCE.GetCurrentProcess(), counters, (int) counters.size()}) == 0) {
                throw new IllegalStateException("GetProcessMemoryInfo failed: " + Native.getLastError());
            }
            long workingSet = getSizeT(counters, 8L + sizeT);
            long privateCommit = getSizeT(counters, 8L + 8L * sizeT);
            return String.format(Locale.ROOT, "%.2f,%.2f", workingSet / MIB, privateCommit / MIB);
        }
    }

    private static long getSizeT(Memory counters, long offset) {
        return Native.SIZE_T_SIZE == 8 ? counters.getLong(offset) : Integer.toUnsignedLong(counters.getInt(offset));
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        var result = new FutureTask<>(action);
        Platform.runLater(result);
        return result.get(20, TimeUnit.SECONDS);
    }

    private static final class OfflineBackend implements PresentationBackend {
        private final Account account = new Account(UUID.randomUUID(), OAuthProvider.GOOGLE, "probe", "evermail@example.invalid",
                "Evermail", "probe", AccountStatus.ACTIVE);
        private final List<MailHeader> mail = IntStream.rangeClosed(1, 50).mapToObj(i ->
                new MailHeader(UUID.randomUUID(), account.getId(), MailDirection.INBOX, new RemoteMailId(1, i), null, null,
                        "sender@example.invalid", "Remitente", "Correo de prueba " + i, Instant.EPOCH, false, false)).toList();
        private SessionSnapshot session = new SessionSnapshot(SessionSnapshot.Phase.LOGIN_REQUIRED, null, 1);

        public SessionSnapshot session() { return session; }
        public OperationHandle<StartupResult> start() { throw new UnsupportedOperationException(); }
        public OperationHandle<Account> login(OAuthProvider provider) {
            session = new SessionSnapshot(SessionSnapshot.Phase.OFFLINE, account, session.version() + 1);
            return completed(account);
        }
        public OperationHandle<InboxPage> inbox(InboxAction action, InboxCursor cursor) {
            return completed(new InboxPage(mail, null, false, true, false));
        }
        public OperationHandle<MailHeader> header(UUID id) {
            return completed(mail.stream().filter(item -> item.getId().equals(id)).findFirst().orElseThrow());
        }
        public OperationHandle<MailPresentation> content(UUID id) {
            boolean attachments = id.equals(mail.get(2).getId());
            String document = attachments || id.equals(mail.get(1).getId())
                    ? HtmlMail.document("<h1>Correo de prueba</h1>" + "<p>Un párrafo con <b>formato</b>.</p>".repeat(30)) : null;
            var content = attachments ? new MailContent(id, "Correo de prueba", null, false, List.of(),
                    List.of(new MailAttachment("/1", "factura.pdf"), new MailAttachment("/2", "foto.png")),
                    MailContent.Coverage.COMPLETE) : new MailContent(id, "Correo de prueba", List.of());
            return completed(MailPresentation.initial(content, document));
        }
        public OperationHandle<Void> logout() { throw new UnsupportedOperationException(); }
        public OperationHandle<SendResult> send(UUID id, ComposeDraft draft) { throw new UnsupportedOperationException(); }
        public CompletionStage<OperationResult<Void>> closeAsync() {
            return CompletableFuture.completedFuture(OperationResult.success(null));
        }

        private <T> OperationHandle<T> completed(T value) {
            long version = session.version();
            return new OperationHandle<>() {
                public CompletionStage<OperationResult<T>> result() {
                    return CompletableFuture.completedFuture(OperationResult.success(value));
                }
                public long sessionVersion() { return version; }
                public boolean cancel() { return false; }
            };
        }
    }
}
