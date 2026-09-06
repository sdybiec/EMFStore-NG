package com.humanfactor.emf.repository.transport.hessian.server;

import com.humanfactor.emf.repository.transport.HttpCompression;
import com.humanfactor.emf.repository.transport.TransportException;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.transport.hessian.HessianDomainSerializerFactory;

import com.caucho.hessian.io.SerializerFactory;
import com.caucho.hessian.server.HessianSkeleton;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;

/**
 * A prototype <em>RPC</em> Hessian endpoint (spec §3.2) — the interface-dispatch alternative to the
 * neutral-map {@link HessianRepositoryServer}. It wraps a {@link RepositoryEndpoint} in a Hessian
 * {@link HessianSkeleton}, which marshals each incoming call straight onto the interface method (no
 * hand-written routing or envelope), and serializes the <em>raw domain objects</em> through
 * {@link HessianDomainSerializerFactory} — records, {@link java.time.Instant}, and JDK immutable
 * collections included.
 *
 * <p>Deliberately built on {@code HessianSkeleton} rather than {@code HessianServlet}: the skeleton
 * is servlet-namespace-agnostic ({@code invoke(InputStream, OutputStream, SerializerFactory)}), so
 * this same core runs on the JDK {@code com.sun.net.httpserver} here and would drop into a Jetty 12
 * {@code jakarta} {@code Handler} (or a jakarta-fied {@code HessianServlet}) unchanged — the servlet
 * container is orthogonal to the RPC mechanics. The {@code SerializerFactory} carries the
 * type-allowlist guard, so a hostile peer can only construct the allowed repository types.
 */
public final class HessianRpcServer {

    private final HessianSkeleton skeleton;
    private final SerializerFactory serializers;
    private final HttpServer http;

    public HessianRpcServer(RepositoryEndpoint endpoint, int port) {
        this(endpoint, port, HessianDomainSerializerFactory.serializerFactory());
    }

    public HessianRpcServer(RepositoryEndpoint endpoint, int port, SerializerFactory serializers) {
        this.skeleton = new HessianSkeleton(endpoint, RepositoryEndpoint.class);
        this.serializers = serializers;
        try {
            this.http = HttpServer.create(new InetSocketAddress(port), 0);
        } catch (IOException e) {
            throw new TransportException("cannot bind Hessian RPC server on port " + port, e);
        }
        http.createContext("/", this::dispatch);
    }

    public HessianRpcServer start() {
        http.start();
        return this;
    }

    public void stop() {
        http.stop(0);
    }

    public int port() {
        return http.getAddress().getPort();
    }

    private void dispatch(HttpExchange exchange) throws IOException {
        try {
            exchange.getResponseHeaders().set("Content-Type", "x-application/hessian");
            // Inflate the request and compress the reply on the same terms the servlet host uses. A client
            // offers gzip to whichever host answers and cannot tell them apart, so a host that ignored the
            // offer would be handed compressed bytes it fed straight to the decoder — which surfaces as
            // Hessian's "unknown code" complaint about the gzip magic byte, naming a codec problem for what is
            // really a missing feature one layer up.
            java.io.ByteArrayOutputStream reply = new java.io.ByteArrayOutputStream();
            try (InputStream in = HttpCompression.inflate(exchange.getRequestBody(),
                    exchange.getRequestHeaders().getFirst("Content-Encoding"))) {
                skeleton.invoke(in, reply, serializers); // marshals the call onto the RepositoryEndpoint method
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("Hessian RPC dispatch failed", e);
            }
            byte[] body = reply.toByteArray();
            if (HttpCompression.worthCompressing(
                    exchange.getRequestHeaders().getFirst("Accept-Encoding"), body.length)) {
                body = HttpCompression.deflate(body);
                exchange.getResponseHeaders().set("Content-Encoding", HttpCompression.GZIP);
            }
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        } finally {
            exchange.close();
        }
    }
}
