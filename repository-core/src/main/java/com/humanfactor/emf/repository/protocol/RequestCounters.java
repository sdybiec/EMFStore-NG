package com.humanfactor.emf.repository.protocol;

import java.util.concurrent.atomic.LongAdder;

/**
 * Lightweight, thread-safe request counters for the transport edge (spec §13.3): total requests,
 * those answered with an error status, and those rejected by the rate limiter. Exported via the
 * {@code /metrics} endpoint. {@link LongAdder} keeps counting cheap under concurrency.
 *
 * <p>In {@code protocol} beside {@link RateLimiter} and {@link LoadShedder} rather than in the server tier's
 * observability package, and for the same reason those live here: <b>a node has one request rate, not one per
 * port.</b> While this class sat in {@code repository-server} only the JSON ports could reach it, so every call
 * over the optional Hessian port was missing from {@code vellum_http_requests_total} — and every Hessian refusal
 * from {@code vellum_http_rate_limited_total}, while spending the same shared limiter's budget. Nothing
 * malfunctioned; an operator reading the node's request rate was simply reading a fraction of it, with no
 * indication of which fraction.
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
