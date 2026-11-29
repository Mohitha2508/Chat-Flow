package com.chatflow.util;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread-safe fixed-window counter keyed by an arbitrary string (IP, username...).
 * Used for login and registration throttling.
 */
public final class FixedWindowRateLimiter {

    private record Window(long startMillis, AtomicInteger count) { }

    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();
    private final int limit;
    private final long windowMillis;

    public FixedWindowRateLimiter(int limit, long windowSeconds) {
        this.limit = limit;
        this.windowMillis = windowSeconds * 1000L;
    }

    /** Records an attempt and returns true when it is still within the limit. */
    public boolean tryAcquire(String key) {
        long now = System.currentTimeMillis();
        Window w = windows.compute(key, (k, existing) ->
                existing == null || now - existing.startMillis() >= windowMillis
                        ? new Window(now, new AtomicInteger()) : existing);
        return w.count().incrementAndGet() <= limit;
    }

    public void reset(String key) {
        windows.remove(key);
    }

    /** Drops expired windows; called periodically so the map cannot grow without bound. */
    public void evictExpired() {
        long now = System.currentTimeMillis();
        windows.entrySet().removeIf(e -> now - e.getValue().startMillis() >= windowMillis);
    }
}
