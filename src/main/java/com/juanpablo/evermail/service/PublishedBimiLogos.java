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
import java.util.function.Supplier;

/** Used by the presentation worker. Only authenticated From domains reach the configured proxy. */
public final class PublishedBimiLogos {
    private record Cached(Optional<BimiLogo> logo, long expiresAt) { }
    private final LinkedHashMap<String, Cached> cache = new LinkedHashMap<>(16, .75f, true);
    private final Supplier<ImageProxyClient> proxy;

    public PublishedBimiLogos() { this(() -> new ImageProxyClient(new EnvConfig())); }

    PublishedBimiLogos(Supplier<ImageProxyClient> proxy) { this.proxy = proxy; }

    public Map<UUID, SenderLogo> resolve(Map<UUID, SenderLogo> verified, Deadline deadline)
            throws EvermailException, InterruptedException {
        Map<String, BimiLogo> icons = new HashMap<>();
        Map<UUID, SenderLogo> result = new HashMap<>();
        Set<String> pending = new LinkedHashSet<>();
        verified.forEach((id, logo) -> {
            if (logo instanceof BimiLogo embedded) result.put(id, embedded);
            else if (logo instanceof SenderLogo.Published published) {
                Cached known = cache.get(published.domain());
                if (known != null && known.expiresAt() - System.nanoTime() > 0) {
                    known.logo().ifPresent(value -> icons.put(published.domain(), value));
                } else pending.add(published.domain());
            }
        });
        if (!pending.isEmpty()) {
            ImageProxyClient client = proxy.get();
            if (client.configured()) fetch(client, pending, icons, deadline);
        }
        verified.forEach((id, logo) -> {
            if (logo instanceof SenderLogo.Published published) {
                BimiLogo icon = icons.get(published.domain());
                if (icon != null) result.put(id, icon);
            }
        });
        return result;
    }

    private void fetch(ImageProxyClient client, Set<String> pending, Map<String, BimiLogo> icons, Deadline deadline)
            throws EvermailException, InterruptedException {
        var domains = pending.iterator();
        while (domains.hasNext()) {
            // Leave enough time to validate any SVG that arrives near the end of the network budget.
            long millis = Math.min(6500, deadline.remainingMillis() - 750L);
            if (millis < 250) break;
            Map<String, CompletableFuture<HttpResponse<byte[]>>> requests = new LinkedHashMap<>();
            while (domains.hasNext() && requests.size() < 2) {
                String domain = domains.next();
                requests.put(domain, client.requestBimi(domain, millis));
            }
            try {
                try {
                    CompletableFuture.allOf(requests.values().toArray(CompletableFuture<?>[]::new))
                            .get(millis, TimeUnit.MILLISECONDS);
                } catch (ExecutionException | TimeoutException unavailable) {
                    // Keep any results in this pair that did complete successfully.
                }
                for (var request : requests.entrySet()) {
                    var future = request.getValue();
                    if (!future.isDone() || future.isCompletedExceptionally()) continue;
                    HttpResponse<byte[]> response = future.join();
                    BimiLogo logo = null;
                    if (response.statusCode() == 200 && response.headers().firstValue("Content-Type").orElse("")
                            .equalsIgnoreCase("application/vnd.evermail.bimi+svg")) {
                        logo = BimiIndicator.publishedArtwork(response.body(), deadline);
                    }
                    if (logo != null) icons.put(request.getKey(), logo);
                    if (logo != null || response.statusCode() == 404 || response.statusCode() == 415) {
                        var ttl = logo == null ? Duration.ofMinutes(5) : Duration.ofHours(1);
                        cache.put(request.getKey(), new Cached(Optional.ofNullable(logo), System.nanoTime() + ttl.toNanos()));
                        if (cache.size() > 128) cache.pollFirstEntry();
                    }
                }
            } finally {
                requests.values().forEach(future -> future.cancel(true));
            }
        }
    }
}
