package com.humanfactor.emf.repository.transport.hessian.server;

import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.logging.CorrelationContext;
import com.humanfactor.emf.repository.tracing.TraceContext;
import com.humanfactor.emf.repository.transport.EmbeddedServerPolicy;
import com.humanfactor.emf.repository.transport.EndpointResolver;
import com.humanfactor.emf.repository.transport.TransportHeaders;
import com.humanfactor.emf.repository.transport.hessian.HessianDomainSerializerFactory;

import com.caucho.hessian.io.SerializerFactory;
import com.caucho.hessian.server.HessianSkeleton;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;

/**
 * The Jakarta ({@code jakarta.servlet}) Hessian RPC endpoint (spec §3.2) — the servlet-container form
 * of {@link HessianRpcServer}, for deployment behind Jetty 12 / any Servlet 6 container.
 *
 * <p>This is deliberately <em>not</em> a subclass of Caucho's {@code com.caucho.hessian.server.HessianServlet}:
 * that class {@code extends javax.servlet.http.HttpServlet} and instantiates its service object by class
 * name, neither of which suits a Jakarta container driven from a live {@link RepositoryEndpoint}. Instead
 * this wraps the servlet-namespace-agnostic {@link HessianSkeleton} — {@code invoke(InputStream,
 * OutputStream, SerializerFactory)} — so the very same RPC core that runs on the JDK
 * {@code com.sun.net.httpserver} ({@link HessianRpcServer}, {@link HybridRepositoryServer}) drops onto
 * {@code jakarta.servlet} unchanged. Raw domain objects are marshaled through
 * {@link HessianDomainSerializerFactory}, whose {@code SerializerFactory} carries the type-allowlist
 * guard, so a hostile peer can construct only the allowed repository types.
 *
 * @see JettyHessianServer the embedded Jetty 12 host that mounts this servlet
 */
public final class VellumHessianServlet extends HttpServlet {

    private final transient EndpointResolver endpoints;
    private final transient EmbeddedServerPolicy policy;
    private final transient SerializerFactory serializers;
    /** The interface this mount dispatches — one per route, because a skeleton serves exactly one. */
    private final transient Class<?> api;

    /**
     * The largest request body this port will decode, in bytes. 256 MiB, matching the JSON port's blob ceiling,
     * because they are the same question asked of the same node.
     *
     * <p>A ceiling here and not in the endpoint, and that placement is the whole point. A skeleton deserialises
     * the entire argument graph before it invokes anything, so a call taking a large {@code byte[]} —
     * {@code importHistory}, {@code uploadMetamodel} — has already been materialised in heap by the time any
     * guarded method could look at it. There is no later place to put this.
     */
    public static final long DEFAULT_MAX_REQUEST_BYTES = 256L * 1024 * 1024;

    private final transient long maxRequestBytes;

    /**
     * Serves whatever endpoint {@code endpoints} returns for the caller's {@code X-Session-Id} — the guarded
     * form: hand it {@code SessionScopedRepository.resolver(secured)} and every RPC call is authenticated and
     * authorized exactly as the JSON port's equivalent is.
     */
    public VellumHessianServlet(EndpointResolver endpoints, EmbeddedServerPolicy policy) {
        this(endpoints, policy, RepositoryEndpoint.class);
    }

    /** Dispatches {@code api} — the sync contract, or one of the wider management surfaces on its own route. */
    public VellumHessianServlet(EndpointResolver endpoints, EmbeddedServerPolicy policy, Class<?> api) {
        this(endpoints, policy, api, HessianDomainSerializerFactory.serializerFactory());
    }

    public VellumHessianServlet(EndpointResolver endpoints, EmbeddedServerPolicy policy, Class<?> api,
                                SerializerFactory serializers) {
        this(endpoints, policy, api, serializers, DEFAULT_MAX_REQUEST_BYTES);
    }

    /** As above, with an explicit body ceiling — a test seam, and a knob for an embedding with other limits. */
    public VellumHessianServlet(EndpointResolver endpoints, EmbeddedServerPolicy policy, Class<?> api,
                                SerializerFactory serializers, long maxRequestBytes) {
        this.endpoints = endpoints;
        this.policy = policy;
        this.api = api;
        this.serializers = serializers;
        this.maxRequestBytes = maxRequestBytes;
    }

    /** Serves one endpoint to every caller, unauthenticated and unmetered — see {@link EndpointResolver#fixed}. */
    public VellumHessianServlet(RepositoryEndpoint endpoint) {
        this(EndpointResolver.fixed(endpoint), EmbeddedServerPolicy.none());
    }

    @Override
    protected void service(HttpServletRequest request, HttpServletResponse response) throws IOException {
        // Counted first, so the node's request rate is the node's and not the JSON ports'. Every refusal below
        // is also a request that arrived.
        policy.countRequest();
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            policy.countError();
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED, "Hessian RPC requires POST");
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
        if (declared > maxRequestBytes) {
            policy.countError();
            response.sendError(413, "request body exceeds the " + maxRequestBytes + "-byte limit");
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

    private void dispatch(HttpServletRequest request, HttpServletResponse response) throws IOException {
        // One skeleton per request, because the caller's identity is what it dispatches onto: HessianSkeleton
        // binds its service object at construction, so a shared one would be a shared identity. It costs a
        // reflective scan of one interface, next to a socket round trip and a model graph.
        Object endpoint = endpoints.resolve(request.getHeader(TransportHeaders.SESSION));
        if (!api.isInstance(endpoint)) {
            // The resolver's endpoint does not serve this route. Not reachable for an unauthenticated caller —
            // that refusal implements every surface precisely so it answers here as 401 rather than as a
            // missing feature — so this means a deployment mounted a route its resolver cannot serve.
            policy.countError();
            response.sendError(HttpServletResponse.SC_NOT_IMPLEMENTED,
                    "this endpoint does not serve " + api.getSimpleName());
            return;
        }
        HessianSkeleton skeleton = new HessianSkeleton(countingErrors(endpoint), api);

        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("x-application/hessian");
        // The request context the caller carried (PROD-03/07), bound for the duration of the dispatch exactly as
        // RepositoryHttpServer binds it. Without this a call over this port has no correlation id and starts its
        // own trace, so its audit lines and spans cannot be joined to the request that caused them — the work is
        // still done correctly and is simply unfindable afterwards, which is the failure mode that only shows up
        // when someone is already trying to explain an incident. begin() mints one when the header is absent.
        try (CorrelationContext.Scope correlation =
                     CorrelationContext.begin(request.getHeader(CorrelationContext.HEADER));
             TraceContext.Scope trace = TraceContext.begin(request.getHeader(TraceContext.HEADER));
             InputStream in = new CappedInputStream(request.getInputStream(), maxRequestBytes);
             OutputStream out = response.getOutputStream()) {
            skeleton.invoke(in, out, serializers); // marshals the call onto the RepositoryEndpoint method
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Hessian servlet dispatch failed", e);
        }
    }

    /**
     * Fails the read past {@code cap} bytes rather than buffering the excess.
     *
     * <p>Modelled on {@code RepositoryHttpServer}'s blob-upload cap, and placed at the same point in the flow:
     * around the stream, so the refusal happens <em>while</em> the body is being consumed. Anything later is too
     * late, because the skeleton has by then materialised the whole argument graph — which is the reason this
     * exists rather than a check inside the endpoint.
     */
    private static final class CappedInputStream extends InputStream {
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

    /**
     * Wraps the endpoint so a call that fails server-side is counted, as the JSON port counts the same failure.
     *
     * <p>This used to be argued away rather than done, and the argument is worth recording because it was wrong in
     * an instructive way. {@code vellum_http_errors_total} was said to count requests answered with an error
     * <em>status</em>, and since a Hessian fault travels inside a {@code 200} it was not one — with the
     * compensating claim that such a call is visible anyway in the audit trail and the domain metrics, which sit
     * below the transport. <b>Neither half held.</b> The audit log records admin actions and login outcomes, not a
     * denied read or a conflicting commit on the repository path; and the operation-error metric is fed from
     * {@code Span.recordError}, which {@code SamplingTracer} discards whenever {@code vellum.tracing.sample-rate}
     * is {@code 0} — the default. So on a default node the refusal was recorded nowhere at all.
     *
     * <p>It was not even a definitional asymmetry. {@code RepositoryHttpServer} bumps the same counter for
     * <em>every</em> {@code RuntimeException} it catches, whatever status it then maps it to, so the metric already
     * meant "a request that failed" on two of the node's three ports. Counting here is what makes the third one
     * agree, rather than a widening of what the number means.
     *
     * <p>A dynamic proxy because {@code HessianSkeleton} swallows the target exception into a fault reply and hands
     * the servlet nothing to observe. It costs one proxy per request next to a skeleton that is already built per
     * request, and it is skipped entirely when no counters are configured.
     */
    private Object countingErrors(Object endpoint) {
        if (policy.counters() == null) {
            return endpoint;
        }
        return Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[] {api}, (proxy, method, args) -> {
            try {
                return method.invoke(endpoint, args);
            } catch (InvocationTargetException failed) {
                policy.countError();
                throw failed.getCause(); // the endpoint's own exception, for the skeleton to marshal as a fault
            }
        });
    }
}
