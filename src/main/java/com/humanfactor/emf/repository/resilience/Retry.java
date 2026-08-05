package com.humanfactor.emf.repository.resilience;

import java.util.function.Predicate;

/**
 * Bounded retry with exponential backoff (production-readiness PROD-12) for <b>transient</b> failures around
 * the DB and the keyring/HSM — a dropped connection, a momentary timeout. Not for logic errors: a
 * {@code retryOn} predicate decides what is transient, and a non-matching exception is rethrown immediately.
 *
 * <p><b>Crypto stays fail-closed.</b> Retrying a keyring/HSM <i>reachability</i> blip is fine, but a wrong-key
 * or denied-open is not transient — configure {@code retryOn} to exclude it, so a decrypt failure never turns
 * into a bypass, only a fast, honest error.
 */
public final class Retry {

    /** Sleeps for a backoff interval; injectable so tests don't actually wait. */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    /** The work to retry. */
    @FunctionalInterface
    public interface Action<T> {
        T run() throws Exception;
    }

    private final int maxAttempts;
    private final long baseDelayMillis;
    private final long maxDelayMillis;
    private final Predicate<Exception> retryOn;
    private final Sleeper sleeper;

    public Retry(int maxAttempts, long baseDelayMillis, long maxDelayMillis, Predicate<Exception> retryOn) {
        this(maxAttempts, baseDelayMillis, maxDelayMillis, retryOn, Thread::sleep);
    }

    /** Test seam: inject a no-op sleeper so backoff does not stall the suite. */
    Retry(int maxAttempts, long baseDelayMillis, long maxDelayMillis, Predicate<Exception> retryOn,
          Sleeper sleeper) {
        this.maxAttempts = Math.max(1, maxAttempts);
        this.baseDelayMillis = Math.max(0, baseDelayMillis);
        this.maxDelayMillis = Math.max(baseDelayMillis, maxDelayMillis);
        this.retryOn = retryOn;
        this.sleeper = sleeper;
    }

    /**
     * Runs {@code action}, retrying a {@code retryOn}-matching failure with exponential backoff up to
     * {@code maxAttempts}. Rethrows a non-retryable exception at once, and the last failure once attempts are
     * exhausted.
     */
    public <T> T call(Action<T> action) throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                return action.run();
            } catch (Exception e) {
                if (!retryOn.test(e)) {
                    throw e; // not transient — fail fast (keeps crypto fail-closed)
                }
                last = e;
                if (attempt < maxAttempts) {
                    backoff(attempt);
                }
            }
        }
        throw last;
    }

    private void backoff(int attempt) throws InterruptedException {
        long delay = Math.min(maxDelayMillis, baseDelayMillis * (1L << (attempt - 1)));
        sleeper.sleep(delay);
    }
}
