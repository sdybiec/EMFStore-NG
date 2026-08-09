package com.humanfactor.emf.repository.security;

/**
 * The shared exponential-backoff computation for failed-login lockout (ADR&nbsp;0003 Phase&nbsp;3), so the
 * per-node {@link InMemoryLoginThrottle} and the fleet-shared
 * {@link com.humanfactor.emf.repository.security.server.JdbcLoginThrottle JdbcLoginThrottle} lock for identical
 * windows. Below the threshold there is no lock; at and beyond it the window is {@code base * 2^(failures-threshold)},
 * capped at {@code max}.
 */
public final class LoginBackoff {

    private LoginBackoff() {
    }

    /**
     * The instant (epoch millis) a subject with {@code failures} consecutive failures is locked until, or
     * {@code 0} if it is still below {@code threshold} (not locked).
     */
    public static long lockedUntil(int failures, int threshold, long baseMillis, long maxMillis, long nowMillis) {
        if (failures < threshold) {
            return 0;
        }
        long shift = Math.min(failures - threshold, 20); // bound the exponent so the shift cannot overflow
        return nowMillis + Math.min(maxMillis, baseMillis << shift);
    }
}
