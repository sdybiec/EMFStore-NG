package com.humanfactor.emf.repository.protocol;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Fixed-window per-key rate limiter (spec §14.7). Protects against abusive request
 * volume; time is injected for deterministic testing.
 */
public final class RateLimiter {

    private record Window(long start, int count) {
    }

    private final int maxPerWindow;
    private final long windowMillis;
    private final LongSupplier clock;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    public RateLimiter(int maxPerWindow, long windowMillis) {
        this(maxPerWindow, windowMillis, System::currentTimeMillis);
    }

    public RateLimiter(int maxPerWindow, long windowMillis, LongSupplier clock) {
        this.maxPerWindow = maxPerWindow;
        this.windowMillis = windowMillis;
        this.clock = clock;
    }

    /** The window length in milliseconds (e.g. to derive a {@code Retry-After} hint). */
    public long windowMillis() {
        return windowMillis;
    }

    /** Returns true if the request is allowed; false if the key is over its limit. */
    public synchronized boolean tryAcquire(String key) {
        long now = clock.getAsLong();
        Window w = windows.get(key);
        if (w == null || now - w.start() >= windowMillis) {
            windows.put(key, new Window(now, 1));
            return true;
        }
        if (w.count() >= maxPerWindow) {
            return false;
        }
        windows.put(key, new Window(w.start(), w.count() + 1));
        return true;
    }
}
