package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.exception.*;
import java.util.UUID;
import java.util.HashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** Serializes operations on the same account, including credential changes and work using its mail transport. */
public class AccountCoordinator {
    private static final class Entry {
        final ReentrantLock lock = new ReentrantLock(true);
        int users;
    }
    private final HashMap<UUID, Entry> locks = new HashMap<>();

    // Count waiters and reentrant calls before releasing the map monitor.
    private synchronized Entry acquire(UUID id) {
        Entry entry = locks.computeIfAbsent(id, ignored -> new Entry());
        entry.users++;
        return entry;
    }

    private synchronized void release(UUID id, Entry entry) {
        if (--entry.users == 0) locks.remove(id);
    }

    @FunctionalInterface
    public interface Work<T> {
        T run() throws EvermailException;
    }

    /** Holds the account's reentrant lock for the full callback, including any network I/O. Waiting for the lock consumes the supplied deadline. */
    public <T> T exclusive(UUID accountId, Deadline deadline, Work<T> work) throws EvermailException {
        Entry entry = acquire(accountId);
        try {
            if (!entry.lock.tryLock(deadline.remainingMillis(), TimeUnit.MILLISECONDS)) {
                throw new SessionException(ErrorCode.LOCAL_TIMEOUT, "Account operation is busy");
            }
            try {
                deadline.check();
                return work.run();
            } finally {
                entry.lock.unlock();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SessionException(ErrorCode.CANCELLED, "Operation interrupted", e);
        } finally {
            release(accountId, entry);
        }
    }
}
