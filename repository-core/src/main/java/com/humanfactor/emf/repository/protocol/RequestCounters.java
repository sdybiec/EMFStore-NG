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

    /**
     * The route of a request over an RPC binding, which has methods rather than routes: the Hessian port today.
     * Counted under one name so that the routes still add up to {@link #requests()}.
     */
    public static final String RPC_ROUTE = "rpc";

    private final LongAdder requests = new LongAdder();
    private final LongAdder errors = new LongAdder();
    private final LongAdder rateLimited = new LongAdder();
    private final java.util.concurrent.ConcurrentHashMap<String, LongAdder> byRoute =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Counts one request over an RPC binding, under {@link #RPC_ROUTE}. */
    public void recordRequest() {
        recordRequest(RPC_ROUTE);
    }

    /**
     * Counts one request, and one against {@code route} (Sonoteca D-1034).
     *
     * <p>{@code route} becomes a label value, so the caller passes one of a closed set -- a path template, never
     * the path a client sent. A label from the request itself would let any caller mint a series per request.
     */
    public void recordRequest(String route) {
        requests.increment();
        byRoute.computeIfAbsent(route, r -> new LongAdder()).increment();
    }

    /**
     * Requests by route since start, in route order. The values add up to {@link #requests()}: which of a
     * client's routes a node is answering, where the total says only how many.
     */
    public java.util.Map<String, Long> requestsByRoute() {
        java.util.Map<String, Long> out = new java.util.TreeMap<>();
        byRoute.forEach((route, n) -> out.put(route, n.sum()));
        return out;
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
