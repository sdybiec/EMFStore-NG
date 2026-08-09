package com.humanfactor.emf.repository.server.quota;

import com.humanfactor.emf.repository.api.quota.WindowedQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * In-memory time-window {@link CommitQuota} (spec §13.2, §14.7): a fixed-window throughput cap on
 * the total commits and/or operations accepted per rolling window (e.g. "500 operations per hour"),
 * refreshed when the clock crosses into a new window. Unlike the cumulative subject-scoped quotas,
 * this budget resets each window; unlike the edge rate limiter, it weighs operations and enforces in
 * the commit path with reserve/confirm/cancel semantics.
 *
 * <p>Each reservation is tied to the window it was taken in: if the window rolls before the commit
 * settles, {@link Reservation#confirm() confirm}/{@link Reservation#cancel() cancel} adjust the old
 * (now orphaned) window harmlessly, never the fresh one. Time is injected for deterministic testing.
 * A limit of {@link #UNLIMITED} (-1) disables that dimension.
 */
public final class WindowedCommitQuota implements CommitQuota {

    /** Sentinel: no cap on that dimension. */
    public static final long UNLIMITED = -1;

    private final long maxCommits;
    private final long maxOperations;
    private final long windowMillis;
    private final LongSupplier clock;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    public WindowedCommitQuota(long maxCommits, long maxOperations, long windowMillis) {
        this(maxCommits, maxOperations, windowMillis, System::currentTimeMillis);
    }

    public WindowedCommitQuota(long maxCommits, long maxOperations, long windowMillis, LongSupplier clock) {
        if (windowMillis <= 0) {
            throw new IllegalArgumentException("windowMillis must be > 0: " + windowMillis);
        }
        this.maxCommits = maxCommits;
        this.maxOperations = maxOperations;
        this.windowMillis = windowMillis;
        this.clock = clock;
    }

    /** Caps total operations per window, leaving the commit count unlimited. */
    public static WindowedCommitQuota ofMaxOperationsPerWindow(long maxOperations, long windowMillis) {
        return new WindowedCommitQuota(UNLIMITED, maxOperations, windowMillis);
    }

    /** Caps total commits per window, leaving the operation count unlimited. */
    public static WindowedCommitQuota ofMaxCommitsPerWindow(long maxCommits, long windowMillis) {
        return new WindowedCommitQuota(maxCommits, UNLIMITED, windowMillis);
    }

    @Override
    public Reservation reserve(String subject, int operations) {
        if (operations < 0) {
            throw new IllegalArgumentException("operations must be >= 0: " + operations);
        }
        long now = clock.getAsLong();
        // Atomically pick the live window for this subject, rolling to a fresh one if the last elapsed.
        Window window = windows.compute(subject,
                (k, current) -> current == null || now - current.start >= windowMillis ? new Window(now) : current);
        synchronized (window) {
            long projectedCommits = window.committedCommits + window.reservedCommits + 1;
            long projectedOperations = window.committedOperations + window.reservedOperations + operations;
            if (maxCommits != UNLIMITED && projectedCommits > maxCommits) {
                throw new WindowedQuotaExceededException(
                        "commit quota exceeded: limit " + maxCommits + " commits per " + windowMillis + "ms window");
            }
            if (maxOperations != UNLIMITED && projectedOperations > maxOperations) {
                throw new WindowedQuotaExceededException("operation quota exceeded: limit " + maxOperations
                        + " operations per " + windowMillis + "ms window");
            }
            window.reservedCommits += 1;
            window.reservedOperations += operations;
        }
        return new Reservation() {
            private boolean settled;

            @Override
            public synchronized void confirm() {
                if (settled) {
                    return;
                }
                settled = true;
                synchronized (window) {
                    window.reservedCommits -= 1;
                    window.reservedOperations -= operations;
                    window.committedCommits += 1;
                    window.committedOperations += operations;
                }
            }

            @Override
            public synchronized void cancel() {
                if (settled) {
                    return;
                }
                settled = true;
                synchronized (window) {
                    window.reservedCommits -= 1;
                    window.reservedOperations -= operations;
                }
            }
        };
    }

    /** Confirmed usage within the <em>current</em> window; zero once the last window has elapsed. */
    @Override
    public QuotaUsage usage(String subject) {
        Window window = windows.get(subject);
        if (window == null) {
            return new QuotaUsage(0, 0);
        }
        synchronized (window) {
            if (clock.getAsLong() - window.start >= windowMillis) {
                return new QuotaUsage(0, 0); // the window has elapsed — a fresh budget begins on next commit
            }
            return new QuotaUsage(window.committedCommits, window.committedOperations);
        }
    }

    private static final class Window {
        private final long start;
        private long committedCommits;
        private long committedOperations;
        private long reservedCommits;
        private long reservedOperations;

        private Window(long start) {
            this.start = start;
        }
    }
}
