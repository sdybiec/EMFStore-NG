package com.humanfactor.emf.repository.transport.hessian.server;

import com.humanfactor.emf.repository.transport.EmbeddedServerPolicy;
import com.humanfactor.emf.repository.transport.EndpointResolver;
import com.humanfactor.emf.repository.transport.HttpCompression;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.io.InputStream;

/**
 * The edge controls every servlet on the Hessian port applies, in the order they have to be applied in.
 *
 * <h2>Why this is a base class and not a copied block</h2>
 * {@link EmbeddedServerPolicy} exists because "each binding growing its own edge controls… is how the Hessian
 * port came to be unmetered while the JSON ports were not". Carrying the policy through the SPI fixed that for
 * one servlet. Mounting a second one — {@link HessianStreamServlet}, for the streaming routes — would have
 * reintroduced the same failure one level down: two servlets on one port, each with its own copy of the guard
 * sequence, and a sixth control added later to whichever one the author had open.
 *
 * <p>So the sequence lives once. A new route on this port gets all five controls by extending this, or it does
 * not compile — which is the same argument the policy record makes for the five travelling together, applied to
 * the bindings rather than to the knobs.
 *
 * <h2>The order, which is the part that matters</h2>
 * <ol>
 *   <li><b>Count</b> first, so the node's request rate is the node's — every refusal below is also a request
 *       that arrived.</li>
 *   <li><b>Method</b>, before anything reads a body.</li>
 *   <li><b>Rate limit</b>, before the body is decoded and before any endpoint is resolved: shedding load is the
 *       whole purpose, so paying to parse a Hessian graph first would spend exactly what the limit saves.</li>
 *   <li><b>Declared body size</b>, refused as a clean {@code 413}. A chunked body carries no declaration, so
 *       the real ceiling is {@link #capped}, applied to the stream itself.</li>
 *   <li><b>Admission</b>, last of the refusals and first of the work: the limiter refuses a caller asking too
 *       often, this refuses everybody when the node is already at its concurrency ceiling.</li>
 * </ol>
 *
 * <p>The slot is released in a {@code finally}, or the ceiling ratchets down to zero one leaked slot at a time.
 */
abstract class PolicyGuardedServlet extends HttpServlet {

    protected final transient EndpointResolver endpoints;
    protected final transient EmbeddedServerPolicy policy;

    PolicyGuardedServlet(EndpointResolver endpoints, EmbeddedServerPolicy policy) {
        this.endpoints = endpoints;
        this.policy = policy;
    }

    @Override
    protected final void service(HttpServletRequest request, HttpServletResponse response) throws IOException {
        // Counted first, so the node's request rate is the node's and not the JSON ports'. Every refusal below
        // is also a request that arrived.
        policy.countRequest();
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            policy.countError();
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED, "this Hessian route requires POST");
            return;
        }
        // Metered before the body is decoded and before any endpoint is resolved: shedding load is the whole
        // purpose, so paying to parse a Hessian graph first would spend exactly what the limit exists to save.
        // Answered as 429 + Retry-After rather than as a Hessian fault for the same reason, and because it is
        // the status the JSON ports already give a throttled caller.
        if (!policy.admits(RateLimitKey.of(request))) {
            policy.countRateLimited();
            response.setHeader("Retry-After", String.valueOf(policy.retryAfterSeconds()));
            response.sendError(429, "rate limit exceeded");
            return;
        }
        // The body ceiling, declared before any of it is read. A skeleton deserialises the whole argument graph
        // before it invokes anything, so a call carrying a large byte[] — importHistory, uploadMetamodel — is
        // already in heap by the time a guarded method could object; there is no later place for this check.
        //
        // Two halves, because a client may not declare a length. A declared one is refused here as a clean 413,
        // the status the JSON port gives an over-sized blob. A chunked body is caught by the cap on the request
        // stream in dispatch(), which stops the read at the same ceiling — but Hessian converts a failed read
        // into a fault inside the 200 it has already begun, so that path refuses without being able to say 413.
        // Worth stating rather than hiding: the protection is the same, the diagnosis is worse.
        long declared = request.getContentLengthLong();
        if (declared > policy.maxRequestBytes()) {
            policy.countError();
            response.sendError(413, "request body exceeds the " + policy.maxRequestBytes() + "-byte limit");
            return;
        }
        // Admission control, after the rate limit and before any work: the limiter refuses a caller who is asking
        // too often, this refuses everybody when the node is already at its concurrency ceiling. 503 + Retry-After,
        // the same answer RepositoryHttpServer gives, because a client should not have to learn a second dialect
        // of "overloaded" per port.
        if (!policy.admitInFlight()) {
            policy.countError();
            response.setHeader("Retry-After", "1");
            response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "server overloaded; retry");
            return;
        }
        try {
            dispatch(request, response);
        } finally {
            policy.releaseSlot(); // in a finally, or the ceiling ratchets down one leaked slot at a time
        }
    }

    /** Serves the request, with the five controls above already applied. */
    protected abstract void dispatch(HttpServletRequest request, HttpServletResponse response) throws IOException;

    /**
     * The request body — inflated when the caller declared gzip, then capped at the policy's ceiling.
     *
     * <p><b>That order is the whole of the protection and it is easy to get backwards.</b> The cap counts bytes
     * as they are read, so wrapping it around the <em>compressed</em> stream would silently convert every
     * request-size limit on this port into a limit on the compressed size — and a few hundred kilobytes of
     * repeated frames inflate to gigabytes. Inflating first keeps the ceiling a ceiling on what the servlet
     * actually allocates, and a zip bomb then trips it at the same byte a plain oversized body does.
     *
     * <p>This is the same ordering {@code RepositoryHttpServer} applies on the JSON port, for the same reason,
     * and it is written out in both places rather than referenced from one because getting it wrong is silent.
     */
    protected final InputStream capped(HttpServletRequest request) throws IOException {
        return new CappedInputStream(
                HttpCompression.inflate(request.getInputStream(), request.getHeader("Content-Encoding")),
                policy.maxRequestBytes());
    }

    /**
     * Fails the read past {@code cap} bytes rather than buffering the excess.
     *
     * <p>Modelled on {@code RepositoryHttpServer}'s blob-upload cap, and placed at the same point in the flow:
     * around the stream, so the refusal happens <em>while</em> the body is being consumed. Anything later is too
     * late, because the skeleton has by then materialised the whole argument graph — which is the reason this
     * exists rather than a check inside the endpoint.
     */
    static final class CappedInputStream extends InputStream {
        private final InputStream in;
        private final long cap;
        private long read;

        CappedInputStream(InputStream in, long cap) {
            this.in = in;
            this.cap = cap;
        }

        @Override
        public int read() throws IOException {
            int b = in.read();
            if (b >= 0) {
                count(1);
            }
            return b;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int n = in.read(buffer, offset, length);
            if (n > 0) {
                count(n);
            }
            return n;
        }

        private void count(int n) throws IOException {
            read += n;
            if (read > cap) {
                throw new IOException("request body exceeds the " + cap + "-byte limit");
            }
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}
