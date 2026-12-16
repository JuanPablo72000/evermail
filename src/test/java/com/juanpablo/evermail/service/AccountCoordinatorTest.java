package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.exception.ErrorCode;
import com.juanpablo.evermail.exception.SessionException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AccountCoordinatorTest {
    private final AccountCoordinator coordinator = new AccountCoordinator();
    private final UUID account = UUID.randomUUID();

    private Deadline budget() { return Deadline.after(Duration.ofSeconds(10)); }

    @Test void nestedCallsTimeoutAndFailuresReleaseTheirReferences() throws Exception {
        try (var workers = Executors.newSingleThreadExecutor()) {
            var acquired = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var owner = workers.submit(() -> coordinator.exclusive(account, budget(), () -> {
                coordinator.exclusive(account, budget(), () -> null);
                acquired.countDown();
                try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return true;
            }));
            try {
                assertTrue(acquired.await(5, TimeUnit.SECONDS));
                var failure = assertThrows(SessionException.class, () -> coordinator.exclusive(account,
                        Deadline.after(Duration.ofMillis(100)), () -> fail("Concurrent access")));
                assertEquals(ErrorCode.LOCAL_TIMEOUT, failure.getErrorCode());
                assertTrue(coordinator.exclusive(UUID.randomUUID(), budget(), () -> Boolean.TRUE).booleanValue());
            } finally {
                release.countDown();
            }
            assertTrue(owner.get(5, TimeUnit.SECONDS));
        }
        assertThrows(IllegalStateException.class, () -> coordinator.exclusive(account, budget(), () -> {
            throw new IllegalStateException();
        }));
        assertReleased();
    }

    @Test void concurrentRequestsForSameAccountRemainSerialized() throws Exception {
        var active = new AtomicInteger();
        try (var workers = Executors.newFixedThreadPool(6)) {
            var tasks = new java.util.ArrayList<Future<Integer>>();
            for (int i = 0; i < 300; i++) {
                tasks.add(workers.submit(() -> coordinator.exclusive(account, budget(), () -> {
                    try {
                        int count = active.incrementAndGet();
                        Thread.yield();
                        return count;
                    } finally {
                        active.decrementAndGet();
                    }
                })));
            }
            for (var task : tasks) assertEquals(1, task.get(10, TimeUnit.SECONDS));
        }
        assertReleased();
    }

    private void assertReleased() throws Exception {
        var locks = AccountCoordinator.class.getDeclaredField("locks");
        locks.setAccessible(true);
        assertTrue(((Map<?, ?>) locks.get(coordinator)).isEmpty());
    }
}
