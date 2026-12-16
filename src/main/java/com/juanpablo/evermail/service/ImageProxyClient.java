package com.juanpablo.evermail.service;

import com.google.gson.Gson;
import com.juanpablo.evermail.config.*;
import com.juanpablo.evermail.util.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/**
 * Sends image and logo requests only to the configured proxy and rejects redirects.
 * @see ImageProxySessions
 */
public final class ImageProxyClient {
    record Download(String data, boolean denied) { }
    static final Download UNAVAILABLE = new Download(null, false);
    static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final URI endpoint;
    private static final Gson JSON = new Gson();
    private final String key;
    private final String header;

    public ImageProxyClient(EnvConfig config) {
        String url = config.imageProxyUrl(), secret = config.imageProxyKey();
        URI candidate = null;
        if (HtmlMail.safeImageUrl(url)) {
            URI uri = URI.create(url);
            if (uri.getRawQuery() == null && uri.getRawFragment() == null) candidate = uri;
        }
        endpoint = candidate;
        header = "x-functions-key";
        key = secret == null ? "" : secret.strip();
    }

    // Local fake server for transport tests; production configuration always requires HTTPS.
    ImageProxyClient(URI endpoint, String key) { this(endpoint, "x-functions-key", key); }

    private ImageProxyClient(URI endpoint, String header, String key) {
        this.endpoint = endpoint;
        this.header = header;
        this.key = key;
    }

    static ImageProxyClient session(URI endpoint, String value) {
        return new ImageProxyClient(endpoint, "Authorization", "Bearer " + value);
    }

    public boolean configured() { return endpoint != null && !key.isBlank(); }

    public String download(String url, Deadline deadline) {
        return fetch(url, deadline).data();
    }

    CompletableFuture<HttpResponse<byte[]>> requestBimi(String domain, long millis) {
        HttpRequest request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofMillis(millis))
                .header(header, key).header("Content-Type", "application/json")
                .header("Accept", "application/vnd.evermail.bimi+svg")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.toJson(Map.of("bimiDomain", domain)))).build();
        return HTTP.sendAsync(request, info -> new LimitedBody(32 * 1024));
    }

    Download fetch(String url, Deadline deadline) {
        if (!configured() || !HtmlMail.safeImageUrl(url)) return UNAVAILABLE;
        CompletableFuture<HttpResponse<byte[]>> pending = null;
        try {
            long millis = Math.min(9000, deadline.remainingMillis() - 500L);
            if (millis <= 0) return UNAVAILABLE;
            HttpRequest request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofMillis(millis))
                    .header(header, key).header("Content-Type", "application/json")
                    .header("Accept", "image/png,image/jpeg,image/gif")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.toJson(Map.of("url", url)))).build();
            pending = HTTP.sendAsync(request, info -> new LimitedBody(AppConstants.MAX_INLINE_IMAGE_BYTES));
            HttpResponse<byte[]> response = pending.get(millis, TimeUnit.MILLISECONDS);
            int status = response.statusCode();
            if (status == 401 || status == 403) return new Download(null, true);
            if (status != 200) return UNAVAILABLE;
            String type = response.headers().firstValue("Content-Type").orElse("").split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
            if (!Set.of("image/png", "image/jpeg", "image/gif").contains(type)) return UNAVAILABLE;
            return new Download(InlineImages.dataUri(response.body()), false);
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            return UNAVAILABLE;
        } catch (Exception unavailable) {
            // Do not log the URL, key, request, or response body.
            return UNAVAILABLE;
        } finally {
            if (pending != null && !pending.isDone()) pending.cancel(true);
        }
    }

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private long bytes;
        private final int limit;
        LimitedBody(int limit) { this.limit = limit; }
        public CompletionStage<byte[]> getBody() { return delegate.getBody(); }
        public void onSubscribe(Flow.Subscription value) { subscription = value; delegate.onSubscribe(value); }
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) bytes += buffer.remaining();
            if (bytes > limit) {
                subscription.cancel();
                delegate.onError(new IOException("Image exceeds limit"));
            } else delegate.onNext(buffers);
        }
        public void onError(Throwable error) { delegate.onError(error); }
        public void onComplete() { delegate.onComplete(); }
    }
}
