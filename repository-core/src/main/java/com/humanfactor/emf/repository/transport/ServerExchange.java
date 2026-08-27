package com.humanfactor.emf.repository.transport;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * A transport-neutral view of one HTTP request/response (production-readiness PROD-13). A Vellum request
 * handler is written against this seam once and can then be served by <b>any</b> HTTP provider — the JDK's
 * {@code com.sun.net.httpserver} (the zero-dependency default, {@code JdkServerExchange}) or an embedded server
 * such as Jetty behind the same interface — so replacing the default provider is an adapter, not a rewrite of
 * the routing/serialization logic. It captures exactly what the handlers need: the request line, first-value
 * header access, a request-body stream, per-header response mutation, and a response the handler completes by
 * committing the status + headers and writing a body stream.
 */
public interface ServerExchange extends AutoCloseable {

    /** Pass as the {@code length} to {@link #beginResponse} for a streamed / unknown-length body (chunked). */
    long CHUNKED = -1L;

    /** The request method (e.g. {@code GET}, {@code POST}). */
    String method();

    /** The decoded request path (e.g. {@code /projects/lib/commit}). */
    String path();

    /** The raw (undecoded) query string, or {@code null} if there is none. */
    String rawQuery();

    /** The first value of request header {@code name}, or {@code null} if absent. */
    String requestHeader(String name);

    /** The client's IP host address, or {@code null} if unavailable — the rate-limit fallback key. */
    String remoteAddress();

    /** The request body as a stream (read incrementally for streamed uploads). */
    InputStream requestBody();

    /** Sets a response header. Must be called <em>before</em> {@link #beginResponse}. */
    void setResponseHeader(String name, String value);

    /**
     * Commits the status line and headers, then returns the response body stream — call exactly once. A
     * {@code length >= 0} declares an exact {@code Content-Length}; {@link #CHUNKED} streams an unknown length.
     * The caller writes the body to the returned stream and closes it.
     */
    OutputStream beginResponse(int status, long length) throws IOException;

    /** Releases the exchange (idempotent). */
    @Override
    void close();

    /**
     * Detaches this exchange from the calling thread, so a <b>held-open</b> response — a version-event stream —
     * can be finished on another one and the request-serving thread returned to its pool immediately.
     *
     * <p>Providers differ in what that costs. The JDK {@code com.sun.net.httpserver} exchange is not bound to the
     * handler thread, so detaching is only a matter of not closing it when the handler returns. A servlet
     * container <em>does</em> complete the response when {@code service()} returns, so its binding starts an
     * async context instead. Both hand back the same thing: the handle that completes the response.
     *
     * <p>After a successful detach, {@link #close()} must do nothing — the returned handle is what finishes the
     * exchange, and calling it is the caller's obligation.
     *
     * @return the completion handle, or {@code null} if this provider cannot detach — in which case the caller
     *         streams inline on the calling thread, which is correct but holds a request thread for the
     *         connection's life
     */
    default Runnable detach() {
        return null;
    }
}
