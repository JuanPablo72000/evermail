package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.config.EnvConfig;
import com.juanpablo.evermail.exception.EvermailException;
import com.juanpablo.evermail.model.BimiLogo;
import com.juanpablo.evermail.model.SenderLogo;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Used by the logo worker. Only authenticated From domains reach the configured proxy. */
public final class PublishedBimiLogos {
    private record Cached(Optional<BimiLogo> logo, long expiresAt) { }
    private final LinkedHashMap<String, Cached> cache = new LinkedHashMap<>(16, .75f, true);
    private final Supplier<ImageProxyClient> proxy;

    public PublishedBimiLogos() { this(() -> new ImageProxyClient(new EnvConfig())); }

    PublishedBimiLogos(Supplier<ImageProxyClient> proxy) { this.proxy = proxy; }

    public Map<UUID, SenderLogo> resolve(Map<UUID, SenderLogo> verified, Deadline deadline)
            throws EvermailException, InterruptedException {
        return resolve(verified, deadline, ignored -> {});
    }

    public Map<UUID, SenderLogo> resolve(Map<UUID, SenderLogo> verified, Deadline deadline,
                                        Consumer<Map<UUID, SenderLogo>> progress)
            throws EvermailException, InterruptedException {
        return resolve(verified, deadline, progress, proxy::get);
    }

    @FunctionalInterface
    public interface ClientSource { ImageProxyClient get() throws EvermailException; }

    public Map<UUID, SenderLogo> resolve(Map<UUID, SenderLogo> verified, Deadline deadline,
                                        Consumer<Map<UUID, SenderLogo>> progress, ClientSource source)
            throws EvermailException, InterruptedException {
        Map<UUID, SenderLogo> result = new HashMap<>();
        Map<String, List<UUID>> pending = new LinkedHashMap<>();
        verified.forEach((id, logo) -> {
            if (logo instanceof BimiLogo embedded) result.put(id, embedded);
            else if (logo instanceof SenderLogo.Published published) {
                Cached known = cache.get(published.domain());
                if (known != null && known.expiresAt() - System.nanoTime() > 0) {
                    known.logo().ifPresent(value -> result.put(id, value));
                } else pending.computeIfAbsent(published.domain(), domain -> new ArrayList<>()).add(id);
            }
        });
        if (!result.isEmpty()) progress.accept(Map.copyOf(result));
        if (!pending.isEmpty()) {
            ImageProxyClient client = source.get();
            if (client.configured()) fetch(client, pending, deadline, (domain, logo) -> {
                Map<UUID, SenderLogo> ready = new HashMap<>();
                pending.get(domain).forEach(id -> ready.put(id, logo));
                result.putAll(ready);
                progress.accept(Map.copyOf(ready));
            });
        }
        return result;
    }

    private void fetch(ImageProxyClient client, Map<String, List<UUID>> pending, Deadline deadline,
                       java.util.function.BiConsumer<String, BimiLogo> ready)
            throws EvermailException, InterruptedException {
        var domains = pending.keySet().iterator();
        var completed = new LinkedBlockingQueue<String>();
        Map<String, CompletableFuture<HttpResponse<byte[]>>> requests = new HashMap<>();
        try {
            while (!requests.isEmpty() || domains.hasNext()) {
                long remaining = deadline.remainingMillis() - 200L;
                if (remaining < 250) return;
                while (domains.hasNext() && requests.size() < 2) {
                    String domain = domains.next();
                    var future = client.requestBimi(domain, Math.min(7000, remaining));
                    requests.put(domain, future);
                    future.whenComplete((response, failure) -> completed.add(domain));
                }
                if (requests.isEmpty()) return;
                String domain = completed.poll(remaining, TimeUnit.MILLISECONDS);
                if (domain == null) return;
                var future = requests.remove(domain);
                if (future.isCompletedExceptionally()) continue;
                HttpResponse<byte[]> response = future.join();
                String type = response.headers().firstValue("Content-Type").orElse("").split(";", 2)[0].strip();
                boolean artwork = response.statusCode() == 200 && type.equalsIgnoreCase("application/vnd.evermail.bimi+svg");
                BimiLogo logo = artwork ? BimiIndicator.publishedArtwork(response.body(), deadline) : null;
                if (logo != null) ready.accept(domain, logo);
                if (artwork || response.statusCode() == 404 || response.statusCode() == 415) {
                    var ttl = logo == null ? Duration.ofMinutes(5) : Duration.ofHours(1);
                    cache.put(domain, new Cached(Optional.ofNullable(logo), System.nanoTime() + ttl.toNanos()));
                    if (cache.size() > 128) cache.pollFirstEntry();
                }
            }
        } finally {
            requests.values().forEach(future -> future.cancel(true));
        }
    }
}
