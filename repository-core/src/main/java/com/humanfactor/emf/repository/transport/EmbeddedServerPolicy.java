package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.protocol.LoadShedder;
import com.humanfactor.emf.repository.protocol.RateLimiter;
import com.humanfactor.emf.repository.protocol.RequestCounters;

import java.time.Duration;

/**
 * Edge policy an {@link EmbeddedServerProvider} must apply — the controls that belong at a transport rather than
 * below it, handed to the binding so it cannot simply not have them.
 *
 * <p>Most of what guards a call belongs in the service, where every transport inherits it and none can opt out;
 * the node drain gate moved there for exactly that reason. What is left here is what genuinely needs the request
 * or the socket: rate limiting keys on the caller's address when there is no session yet and must refuse before
 * the work is done; admission control counts requests in flight; the timeouts are properties of a connection.
 *
 * <p>That distinction is worth stating because the alternative — each binding growing its own edge controls — is
 * how the Hessian port came to be unmetered while the JSON ports were not. Passing the policy through the SPI
 * makes it something a new binding receives and must decide what to do with, rather than something it silently
 * lacks.
 *
 * <h2>Why this record grew</h2>
 * It carried only the rate limiter at first, because the pass that created it was asked to close the drain gate
 * and the rate limit and closed exactly those two. Three more controls turned out to have the same shape — a
 * documented, runtime-tunable {@code vellum.*} key applied to two of the node's three ports:
 * {@code vellum.request.timeout}, {@code vellum.drain.timeout} (PROD-04) and
 * {@code vellum.admission.max-concurrent}. <b>Fixing the two controls someone points at is not the same as
 * fixing the category they belong to</b>, and the category here is "an edge control the launcher configures per
 * port". Carrying them together means the next binding gets all five or none, rather than whichever the person
 * wiring it happened to remember.
 *
 * @param rateLimiter        refuses a caller over budget, keyed by session or address; null = unmetered
 * @param loadShedder        caps requests in flight on this node; null = unbounded concurrency
 * @param requestTimeout     connection idle timeout; null = the host's own default rather than the configured one
 * @param drainTimeoutSeconds how long a stop waits for in-flight requests; 0 = sever at once
 * @param maxRequestBytes     largest request body a binding will decode; see {@link #DEFAULT_MAX_REQUEST_BYTES}
 */
public record EmbeddedServerPolicy(RateLimiter rateLimiter, LoadShedder loadShedder,
                                   Duration requestTimeout, int drainTimeoutSeconds,
                                   RequestCounters counters, long maxRequestBytes) {

    /**
     * The body ceiling a binding applies when none is configured: 256 MiB, matching the JSON port's blob cap.
     *
     * <p><b>The one control here that defaults to on.</b> Every other component is null-or-zero for "absent",
     * because a rate limiter or a shedder an operator did not ask for should not appear. An absent ceiling is
     * not the same kind of default: it is not the neutral choice, it is unbounded decoding, and a binding
     * cannot recover from it later — an RPC skeleton materialises the whole argument graph before any guarded
     * code runs. So the safe value is the one you get by saying nothing, and an operator raises or lowers it
     * deliberately.
     */
    public static final long DEFAULT_MAX_REQUEST_BYTES = 256L * 1024 * 1024;

    /** No edge policy: unmetered, unbounded, host defaults — but still the default body ceiling, see above. */
    public static EmbeddedServerPolicy none() {
        return new EmbeddedServerPolicy(null, null, null, 0, null, DEFAULT_MAX_REQUEST_BYTES);
    }

    /**
     * The shape before the other three controls travelled with the limiter. Kept because an embedder that built
     * a policy before they did should keep compiling — and get the documented defaults, not a silent change.
     */
    public EmbeddedServerPolicy(RateLimiter rateLimiter) {
        this(rateLimiter, null, null, 0, null, DEFAULT_MAX_REQUEST_BYTES);
    }

    /** The shape before the shared request counters travelled with the rest. */
    public EmbeddedServerPolicy(RateLimiter rateLimiter, LoadShedder loadShedder,
                                Duration requestTimeout, int drainTimeoutSeconds) {
        this(rateLimiter, loadShedder, requestTimeout, drainTimeoutSeconds, null);
    }

    /** The shape before the body ceiling travelled with the rest. */
    public EmbeddedServerPolicy(RateLimiter rateLimiter, LoadShedder loadShedder,
                                Duration requestTimeout, int drainTimeoutSeconds, RequestCounters counters) {
        this(rateLimiter, loadShedder, requestTimeout, drainTimeoutSeconds, counters, DEFAULT_MAX_REQUEST_BYTES);
    }

    /**
     * Whether {@code key} may make a request now. Always true when no limiter is configured, so a binding can
     * call this unconditionally.
     */
    public boolean admits(String key) {
        return rateLimiter == null || rateLimiter.tryAcquire(key);
    }

    /** Seconds a refused caller should wait, for a {@code Retry-After} header; at least 1. */
    public long retryAfterSeconds() {
        return rateLimiter == null ? 1 : Math.max(1, rateLimiter.windowMillis() / 1000);
    }

    /**
     * Takes an in-flight slot, or false when the node is at its concurrency ceiling. True when no shedder is
     * configured, so a binding can call this unconditionally — but a binding that calls it <b>must</b> call
     * {@link #releaseSlot()} in a {@code finally}, or the ceiling ratchets down to zero one leaked slot at a time.
     */
    public boolean admitInFlight() {
        return loadShedder == null || loadShedder.tryAcquire();
    }

    /** Returns a slot taken by {@link #admitInFlight()}; a no-op when no shedder is configured. */
    public void releaseSlot() {
        if (loadShedder != null) {
            loadShedder.release();
        }
    }

    /** Counts one request against the node's totals; a no-op when no counters are configured. */
    public void countRequest() {
        if (counters != null) {
            counters.recordRequest();
        }
    }

    /** Counts one rate-limited refusal; a no-op when no counters are configured. */
    public void countRateLimited() {
        if (counters != null) {
            counters.recordRateLimited();
        }
    }

    /**
     * Counts one failed request; a no-op when no counters are configured.
     *
     * <p><b>A failed request, not an error status.</b> That distinction was got wrong once and is worth keeping
     * written down: an RPC transport returns a server-side exception as a fault inside a {@code 200}, and the
     * argument that such a call therefore should not be counted here rested on it being visible below the
     * transport instead — in the audit trail and the domain metrics. Neither covers it. The audit log records
     * admin actions and login outcomes, and the operation-error metric is discarded whenever trace sampling is
     * off, which is the default. Meanwhile {@code RepositoryHttpServer} counts every {@code RuntimeException} it
     * catches regardless of the status it maps to, so the metric already meant "a request that failed" on the
     * ports that had it. A binding that lets a call fail is expected to call this.
     */
    public void countError() {
        if (counters != null) {
            counters.recordError();
        }
    }
}
