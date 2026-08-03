package com.humanfactor.emf.repository.observability;

import java.util.concurrent.atomic.LongAdder;

/**
 * Lightweight, thread-safe request counters for the transport edge (spec §13.3): total requests,
 * those answered with an error status, and those rejected by the rate limiter. Exported via the
 * {@code /metrics} endpoint. {@link LongAdder} keeps counting cheap under concurrency.
 */
public final class RequestCounters {

    private final LongAdder requests = new LongAdder();
    private final LongAdder errors = new LongAdder();
    private final LongAdder rateLimited = new LongAdder();

    public void recordRequest() {
        requests.increment();
    }

    public void recordError() {
        errors.increment();
    }

    public void recordRateLimited() {
        rateLimited.increment();
    }

    public long requests() {
        return requests.sum();
    }

    public long errors() {
        return errors.sum();
    }

    public long rateLimited() {
        return rateLimited.sum();
    }
}
