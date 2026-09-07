package com.humanfactor.emf.repository.transport.hessian.server;

import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.transport.EmbeddedServerPolicy;
import com.humanfactor.emf.repository.transport.EndpointResolver;
import com.humanfactor.emf.repository.transport.HttpCompression;
import com.humanfactor.emf.repository.transport.TransportHeaders;
import com.humanfactor.emf.repository.transport.hessian.HessianDomainSerializerFactory;

import com.caucho.hessian.io.SerializerFactory;
import com.caucho.hessian.server.HessianSkeleton;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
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
public final class VellumHessianServlet extends PolicyGuardedServlet {

    /**
     * Pinned to the value the JVM had been computing, so declaring an identity here changes nothing.
     *
     * <p>Serializable only by inheritance: {@code jakarta.servlet.http.HttpServlet} implements it, so every servlet
     * does. Nothing serializes this one — a container persists sessions, not servlet instances — so it carries the
     * fragility of an undeclared identity without the exposure. Pinned for the same reason the rest of the tree is:
     * an identity computed from the class's own member signatures makes "add a method" a question about where
     * instances might have been written, and pinning removes the question instead of re-answering it.
     *
     * <p>Found by the reflective sweep rather than the source one, which had walked the type graph from the JDK's
     * serializable bases and did not know {@code HttpServlet} was one.
     */
    private static final long serialVersionUID = -180652229057949994L;

    private final transient SerializerFactory serializers;
    /** The interface this mount dispatches — one per route, because a skeleton serves exactly one. */
    private final transient Class<?> api;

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
        super(endpoints, policy);
        this.api = api;
        this.serializers = serializers;
    }

    /** Serves one endpoint to every caller, unauthenticated and unmetered — see {@link EndpointResolver#fixed}. */
    public VellumHessianServlet(RepositoryEndpoint endpoint) {
        this(EndpointResolver.fixed(endpoint), EmbeddedServerPolicy.none());
    }

    @Override
    protected void dispatch(HttpServletRequest request, HttpServletResponse response) throws IOException {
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
        // The reply is marshalled into memory rather than straight onto the socket, so its size is known before
        // anything is written and the 512-byte honesty threshold can be applied to it. That is a real cost and
        // it is small here for a specific reason: a skeleton materialises the entire reply object graph before
        // it serialises a byte, so this route already holds the whole answer — buffering its encoding adds one
        // copy of something already in heap, rather than turning a streamed response into a buffered one. The
        // routes where that distinction would matter are the framed ones, and they are not this servlet.
        ByteArrayOutputStream reply = new ByteArrayOutputStream();
        // The caller's correlation id and trace are already bound — PolicyGuardedServlet does it around every
        // dispatch on this port, which is where all three servlets used to do it identically.
        try (InputStream in = capped(request)) {
            skeleton.invoke(in, reply, serializers); // marshals the call onto the RepositoryEndpoint method
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Hessian servlet dispatch failed", e);
        }

        // Below the threshold the reply is sent as it is: headOf returns a few dozen bytes, and gzip's header
        // and trailer alone are about twenty. Above it — a change set, a project listing, a downloaded metamodel
        // — it is worth far more than the density of Hessian's encoding suggests: a 400-operation change set
        // measures 8,858 bytes plain and 1,090 gzipped, 8.1x. Hessian is dense per value and still repeats a
        // field name per object, which is exactly what a dictionary is for.
        byte[] body = reply.toByteArray();
        boolean gzip = HttpCompression.worthCompressing(request.getHeader("Accept-Encoding"), body.length);
        if (gzip) {
            body = HttpCompression.deflate(body);
            response.setHeader("Content-Encoding", HttpCompression.GZIP);
        }
        // An exact Content-Length either way, because the bytes are in hand. Hessian's own client reads to the
        // end of the body rather than trusting a length, but a proxy in between does not have to.
        response.setContentLength(body.length);
        try (OutputStream out = response.getOutputStream()) {
            out.write(body);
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
