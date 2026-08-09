package com.humanfactor.emf.repository.resilience;

import java.util.function.LongSupplier;

/**
 * A circuit breaker (production-readiness PROD-12) around a failure-prone dependency — the DB, the
 * keyring/HSM. After {@code failureThreshold} consecutive failures it <b>opens</b> and fails fast for
 * {@code cooldownMillis}, so a sick dependency is not hammered and callers get an immediate, honest error
 * instead of piling up on timeouts. After the cooldown it goes <b>half-open</b> and lets one trial through:
 * success <b>closes</b> it, failure re-<b>opens</b> it.
 *
 * <p><b>Fail-closed.</b> An open breaker throws {@link CircuitOpenException} — it never fabricates a result.
 * Wrapping a crypto call in a breaker therefore preserves fail-closed: repeated HSM failures make calls fail
 * fast, never bypass the cipher.
 */
public final class CircuitBreaker {

    public enum State {
        CLOSED, OPEN, HALF_OPEN
    }

    /** The guarded work. */
    @FunctionalInterface
    public interface Action<T> {
        T run() throws Exception;
    }

    private final String name;
    private final int failureThreshold;
    private final long cooldownMillis;
    private final LongSupplier clock;

    private State state = State.CLOSED;
    private int consecutiveFailures;
    private long openedAt;

    public CircuitBreaker(String name, int failureThreshold, long cooldownMillis) {
        this(name, failureThreshold, cooldownMillis, System::currentTimeMillis);
    }

    /** Test seam: inject a deterministic clock. */
    CircuitBreaker(String name, int failureThreshold, long cooldownMillis, LongSupplier clock) {
        this.name = name;
        this.failureThreshold = Math.max(1, failureThreshold);
        this.cooldownMillis = Math.max(0, cooldownMillis);
        this.clock = clock;
    }

    /**
     * Runs {@code action} through the breaker. Throws {@link CircuitOpenException} without calling it while the
     * breaker is open and cooling down; otherwise calls it and records the outcome.
     */
    public synchronized <T> T call(Action<T> action) throws Exception {
        if (state == State.OPEN) {
            if (clock.getAsLong() - openedAt < cooldownMillis) {
                throw new CircuitOpenException(name);
            }
            state = State.HALF_OPEN; // cooldown elapsed — allow one trial
        }
        try {
            T result = action.run();
            onSuccess();
            return result;
        } catch (Exception e) {
            onFailure();
            throw e;
        }
    }

    public synchronized State state() {
        return state;
    }

    private void onSuccess() {
        consecutiveFailures = 0;
        state = State.CLOSED;
    }

    private void onFailure() {
        consecutiveFailures++;
        if (state == State.HALF_OPEN || consecutiveFailures >= failureThreshold) {
            state = State.OPEN;
            openedAt = clock.getAsLong();
        }
    }
}
