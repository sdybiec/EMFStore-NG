package com.humanfactor.emf.repository.security;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Per-node {@link LoginThrottle} with <b>exponential backoff</b> (ADR&nbsp;0003 Phase&nbsp;3): after
 * {@code threshold} consecutive failures a subject is locked for a window that doubles with each further failure,
 * capped at {@code maxLockoutMillis}; a successful login clears the count. Backoff (not a permanent lock) bounds
 * both brute force and the lockout-DoS an attacker could otherwise inflict on a victim.
 *
 * <p>This binding is per-node — adequate for a single server, and the honest first step for a fleet. A
 * fleet-wide throttle (shared counters, so an attacker cannot reset backoff by rotating nodes) is a JDBC
 * implementation behind the same {@link LoginThrottle} seam, mirroring how the session and credential stores gain
 * a shared variant.
 */
public final class InMemoryLoginThrottle implements LoginThrottle {

    private record Attempt(int failures, long lockedUntil) {
    }

    private final ConcurrentHashMap<String, Attempt> attempts = new ConcurrentHashMap<>();
    private final int threshold;
    private final long baseLockoutMillis;
    private final long maxLockoutMillis;
    private final LongSupplier clockMillis;

    /**
     * @param threshold         consecutive failures before the first lock (must be &gt;= 1)
     * @param baseLockoutMillis the first lock's duration; each further failure doubles it
     * @param maxLockoutMillis  the ceiling on the lock window
     * @param clockMillis       the wall clock (injected so backoff is deterministically testable)
     */
    public InMemoryLoginThrottle(int threshold, long baseLockoutMillis, long maxLockoutMillis,
                                 LongSupplier clockMillis) {
        if (threshold < 1) {
            throw new IllegalArgumentException("threshold must be >= 1: " + threshold);
        }
        this.threshold = threshold;
        this.baseLockoutMillis = baseLockoutMillis;
        this.maxLockoutMillis = Math.max(baseLockoutMillis, maxLockoutMillis);
        this.clockMillis = clockMillis;
    }

    @Override
    public boolean isLocked(String subject) {
        Attempt a = attempts.get(subject);
        return a != null && clockMillis.getAsLong() < a.lockedUntil();
    }

    @Override
    public void recordFailure(String subject) {
        long now = clockMillis.getAsLong();
        attempts.compute(subject, (key, a) -> {
            int failures = (a == null ? 0 : a.failures()) + 1;
            long lockedUntil = 0;
            if (failures >= threshold) {
                long shift = Math.min(failures - threshold, 20); // bound the exponent so the shift cannot overflow
                lockedUntil = now + Math.min(maxLockoutMillis, baseLockoutMillis << shift);
            }
            return new Attempt(failures, lockedUntil);
        });
    }

    @Override
    public void recordSuccess(String subject) {
        attempts.remove(subject);
    }
}
