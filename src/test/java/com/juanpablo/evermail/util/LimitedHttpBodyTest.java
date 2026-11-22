package com.juanpablo.evermail.util;

import org.junit.jupiter.api.Test;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class LimitedHttpBodyTest {
    private static final class Subscription implements Flow.Subscription {
        boolean cancelled;
        public void request(long count) { }
        public void cancel() { cancelled = true; }
    }
    @Test void countsBytesAcrossChunksAndCancelsBeforeOversizedBodyCompletes() {
        var subscriber = LimitedHttpBody.text(8).apply(null);
        var subscription = new Subscription(); subscriber.onSubscribe(subscription);
        subscriber.onNext(List.of(ByteBuffer.wrap(new byte[5])));
        subscriber.onNext(List.of(ByteBuffer.wrap(new byte[4])));
        assertTrue(subscription.cancelled);
        assertThrows(CompletionException.class, () -> subscriber.getBody().toCompletableFuture().join());
        subscriber.onComplete(); // A late terminal callback cannot turn rejection into success.
        assertTrue(subscriber.getBody().toCompletableFuture().isCompletedExceptionally());
    }
    @Test void decodesUtf8AcrossChunksWithinTheByteLimit() {
        var subscriber = LimitedHttpBody.text(4).apply(null);
        var subscription = new Subscription(); subscriber.onSubscribe(subscription);
        byte[] bytes = "áé".getBytes(StandardCharsets.UTF_8);
        for (byte value : bytes) subscriber.onNext(List.of(ByteBuffer.wrap(new byte[]{value})));
        subscriber.onComplete();
        assertEquals("áé", subscriber.getBody().toCompletableFuture().join());
        assertFalse(subscription.cancelled);
    }
}
