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

    private volatile int maxPerWindow;   // runtime-mutable (vellum.ratelimit.max)
    private volatile long windowMillis;  // runtime-mutable (vellum.ratelimit.window)
    private final LongSupplier clock;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    public RateLimiter(int maxPerWindow, long windowMillis) {
        this(maxPerWindow, windowMillis, System::currentTimeMillis);
    }

    public RateLimiter(int maxPerWindow, long windowMillis, LongSupplier clock) {
        validate(maxPerWindow, windowMillis);
        this.maxPerWindow = maxPerWindow;
        this.windowMillis = windowMillis;
        this.clock = clock;
    }

    /** The window length in milliseconds (e.g. to derive a {@code Retry-After} hint). */
    public long windowMillis() {
        return windowMillis;
    }

    /** The current per-window request limit. */
    public int maxPerWindow() {
        return maxPerWindow;
    }

    /**
     * Retunes the limit and window at runtime (an operator reacting to abuse), applied to the next request —
     * in-flight windows keep their existing counts and roll over into the new window on their next hit.
     */
    public void reconfigure(int maxPerWindow, long windowMillis) {
        validate(maxPerWindow, windowMillis);
        this.maxPerWindow = maxPerWindow;
        this.windowMillis = windowMillis;
    }

    private static void validate(int maxPerWindow, long windowMillis) {
        if (maxPerWindow < 1) {
            throw new IllegalArgumentException("maxPerWindow must be >= 1: " + maxPerWindow);
        }
        if (windowMillis < 1) {
            throw new IllegalArgumentException("windowMillis must be >= 1: " + windowMillis);
        }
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
