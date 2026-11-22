package com.juanpablo.evermail.util;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.*;

/** Counts bytes while streaming, before allocating an unbounded provider response. */
public final class LimitedHttpBody implements HttpResponse.BodySubscriber<String> {
    private final HttpResponse.BodySubscriber<String> delegate = HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8);
    private final long limit;
    private long bytes;
    private Flow.Subscription subscription;
    private boolean failed;
    private LimitedHttpBody(long limit) { this.limit = limit; }
    public static HttpResponse.BodyHandler<String> text(long limit) { return info -> new LimitedHttpBody(limit); }
    public CompletionStage<String> getBody() { return delegate.getBody(); }
    public void onSubscribe(Flow.Subscription value) { subscription = value; delegate.onSubscribe(value); }
    public void onNext(List<ByteBuffer> buffers) {
        if (failed) return;
        for (ByteBuffer buffer : buffers) bytes += buffer.remaining();
        if (bytes > limit) {
            failed = true; subscription.cancel(); delegate.onError(new IOException("Provider response exceeds limit"));
        } else delegate.onNext(buffers);
    }
    public void onError(Throwable error) { if (!failed) { failed = true; delegate.onError(error); } }
    public void onComplete() { if (!failed) delegate.onComplete(); }
}
