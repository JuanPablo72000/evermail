package com.juanpablo.evermail.ui;

import com.juanpablo.evermail.application.*;
import com.juanpablo.evermail.config.ImageSettings;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.presentation.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javafx.application.Platform;
import javafx.scene.*;
import javafx.scene.control.ScrollPane;
import javafx.scene.image.*;
import javafx.stage.Stage;

/** Opt-in diagnostic, not a performance assertion. No real backend, account, network or .env. */
public final class UiMemoryProbe {
    private static MailWindow window;
    private static Stage stage;
    private static final List<String> report = new ArrayList<>();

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
                window.root().applyCss(); window.root().layout();
                return null;
            });
            sample("current_eager_ui");
            fx(() -> {
                // Experiment only: replace displayed bitmap objects; source files/product code are unchanged.
                Map<String, Image> shared = new HashMap<>();
                for (Node node : nodes()) if (node instanceof FigmaImage asset) {
                    for (Node child : asset.getChildrenUnmodifiable()) if (child instanceof ImageView view) {
                        Image original = view.getImage();
                        String url = original.getUrl();
                        int maximum = asset.getSource().contains("imgImage1") ? 96 : 512;
                        view.setImage(shared.computeIfAbsent(url, key -> new Image(key, maximum, maximum, true, true)));
                    }
                }
                window.root().applyCss(); window.root().layout();
                return null;
            });
            sample("experiment_bounded_shared_assets");
            Path output = Path.of("build/reports/memory/ui-memory.csv");
            Files.createDirectories(output.getParent());
            Files.write(output, report);
        } finally {
            fx(() -> { if (window != null) window.close(); if (stage != null) stage.close(); return null; });
            Platform.exit();
        }
    }

    private static List<Node> nodes() throws Exception {
        List<Node> found = new ArrayList<>();
        Set<Node> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        var pending = new ArrayDeque<Node>();
        for (String name : List.of("login", "loading", "main", "reader")) {
            var field = MailWindow.class.getDeclaredField(name); field.setAccessible(true);
            Object view = field.get(window);
            var accessor = view.getClass().getDeclaredMethod("root"); accessor.setAccessible(true);
            pending.add((Node) accessor.invoke(view));
        }
        while (!pending.isEmpty()) {
            Node next = pending.removeFirst();
            if (!seen.add(next)) continue;
            found.add(next);
            if (next instanceof ScrollPane scroll && scroll.getContent() != null) pending.add(scroll.getContent());
            if (next instanceof Parent parent) pending.addAll(parent.getChildrenUnmodifiable());
        }
        return found;
    }

    private static void sample(String phase) throws Exception {
        // Forced collection belongs only in this diagnostic, never in normal application actions.
        fx(() -> null); System.gc(); Thread.sleep(500); fx(() -> null); System.gc(); Thread.sleep(500);
        long heap = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        long pixels = window == null ? 0 : fx(() -> {
            Set<Image> images = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Node node : nodes()) if (node instanceof ImageView view && view.getImage() != null) images.add(view.getImage());
            return images.stream().mapToLong(image -> (long) image.getWidth() * (long) image.getHeight()).sum();
        });
        if (report.isEmpty()) report.add("phase,java_heap_used_mib,imageview_rgba_equivalent_mib");
        String line = String.format(Locale.ROOT, "%s,%.2f,%.2f", phase, heap / 1048576.0, pixels * 4 / 1048576.0);
        report.add(line); System.out.println(line);
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        var result = new FutureTask<T>(action); Platform.runLater(result); return result.get(20, TimeUnit.SECONDS);
    }

    private static final class OfflineBackend implements PresentationBackend {
        public SessionSnapshot session() { return new SessionSnapshot(SessionSnapshot.Phase.LOGIN_REQUIRED, null, 1); }
        public OperationHandle<StartupResult> start() { throw new UnsupportedOperationException(); }
        public OperationHandle<Account> login(OAuthProvider provider) { throw new UnsupportedOperationException(); }
        public OperationHandle<Void> logout() { throw new UnsupportedOperationException(); }
        public OperationHandle<InboxPage> inbox(InboxAction action, InboxCursor cursor) { throw new UnsupportedOperationException(); }
        public OperationHandle<MailHeader> header(UUID id) { throw new UnsupportedOperationException(); }
        public OperationHandle<MailPresentation> content(UUID id) { throw new UnsupportedOperationException(); }
        public OperationHandle<SendResult> send(UUID id, ComposeDraft draft) { throw new UnsupportedOperationException(); }
        public CompletionStage<OperationResult<Void>> closeAsync() { return CompletableFuture.completedFuture(OperationResult.success(null)); }
    }
}
