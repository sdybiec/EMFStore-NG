package com.humanfactor.emf.repository.transport.hessian.server;

import com.humanfactor.emf.repository.transport.HttpCompression;
import com.humanfactor.emf.repository.transport.TransportException;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.transport.hessian.HessianPaths;
import com.humanfactor.emf.repository.transport.hessian.HessianTypeAllowlist;
import com.humanfactor.emf.repository.transport.hessian.HessianDomainSerializerFactory;

import com.caucho.hessian.io.SerializerFactory;
import com.caucho.hessian.server.HessianSkeleton;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.util.zip.GZIPOutputStream;

/**
 * The hybrid Hessian transport endpoint (spec §3.2, §14.7): one server, one port, two protocols
 * behind the {@link RepositoryEndpoint} seam.
 *
 * <ul>
 *   <li><b>{@code /rpc}</b> — a Hessian {@link HessianSkeleton} that marshals the small, chatty
 *       calls ({@code headOf}, {@code acquireLock}, {@code releaseLock}, and small {@code commit}s)
 *       straight onto the interface methods, raw domain objects via
 *       {@link HessianDomainSerializerFactory}.</li>
 *   <li><b>{@code /commit-stream}</b> and <b>{@code /changes-stream}</b> — length-framed streaming
 *       ({@link RepositoryStreamProtocol}) for the bulk transfers, so a large change package or change
 *       set moves one bounded {@link WireCodec} frame at a time instead of one buffered graph. Frames
 *       are neutral maps guarded by the strict {@link HessianTypeAllowlist}.</li>
 * </ul>
 *
 * Paired with {@link HybridRepositoryClient}, which routes each call to the right protocol by size.
 *
 * <h2>This host is the alternative, not the deployment</h2>
 * The streaming routes are now mounted on the node's own Jetty host by {@link HessianStreamServlet}, which is
 * what a launched node runs. This server keeps its place for the reason {@link HessianRpcServer} keeps its own:
 * it is the JDK {@code com.sun.net.httpserver} host, for an embedding that ships no Jetty. What it no longer is
 * is the <em>only</em> implementation of this wire — the protocol moved to {@link RepositoryStreamProtocol} so
 * that both hosts drive one copy of it.
 *
 * <p>Two things it still does not have, because it binds its own socket below the SPI: an
 * {@link com.humanfactor.emf.repository.transport.EmbeddedServerPolicy}'s edge controls, and a credential —
 * {@link com.humanfactor.emf.repository.transport.EndpointResolver}. It serves one endpoint to every caller.
 * That is the same trade {@link HessianRpcServer} makes and is only appropriate where the socket is not a trust
 * boundary.
 */
public final class HybridRepositoryServer {

    private final RepositoryEndpoint endpoint;
    private final HttpServer http;
    private final HessianSkeleton skeleton;
    private final SerializerFactory rpcSerializers = HessianDomainSerializerFactory.serializerFactory();
    private final RepositoryStreamProtocol protocol = new RepositoryStreamProtocol();

    public HybridRepositoryServer(RepositoryEndpoint endpoint, int port) {
        this(endpoint, port, null);
    }

    /** Serves over HTTPS when {@code tls} is non-null (the production configuration), else plaintext. */
    public HybridRepositoryServer(RepositoryEndpoint endpoint, int port, SSLContext tls) {
        this.endpoint = endpoint;
        this.skeleton = new HessianSkeleton(endpoint, RepositoryEndpoint.class);
        try {
            if (tls != null) {
                HttpsServer https = HttpsServer.create(new InetSocketAddress(port), 0);
                https.setHttpsConfigurator(new HttpsConfigurator(tls));
                this.http = https;
            } else {
                this.http = HttpServer.create(new InetSocketAddress(port), 0);
            }
        } catch (IOException e) {
            throw new TransportException("cannot bind hybrid server on port " + port, e);
        }
        http.createContext(HessianPaths.RPC_PATH, this::rpc);
        http.createContext(HessianPaths.COMMIT_STREAM_PATH, this::commitStream);
        http.createContext(HessianPaths.CHANGES_STREAM_PATH, this::changesStream);
    }

    public HybridRepositoryServer start() {
        http.start();
        return this;
    }

    public void stop() {
        http.stop(0);
    }

    public int port() {
        return http.getAddress().getPort();
    }

    // ---- RPC (small calls) -----------------------------------------------------

    private void rpc(HttpExchange exchange) throws IOException {
        try {
            exchange.getResponseHeaders().set("Content-Type", "x-application/hessian");
            // Inflate the request and compress the reply on the same terms the servlet host uses, because a
            // client cannot tell the two hosts apart and should not have to: it offers gzip to both.
            java.io.ByteArrayOutputStream reply = new java.io.ByteArrayOutputStream();
            try (InputStream in = HttpCompression.inflate(exchange.getRequestBody(),
                    exchange.getRequestHeaders().getFirst("Content-Encoding"))) {
                skeleton.invoke(in, reply, rpcSerializers);
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("hybrid RPC dispatch failed", e);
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

    // ---- streaming (large payloads) --------------------------------------------
    //
    // Both routes are one line each because the wire lives in RepositoryStreamProtocol, which this server and
    // HessianStreamServlet share. It used to live here, and moving it was the price of the port growing a second
    // host: a frame format implemented once per host is a frame format that drifts in whichever host has fewer
    // tests, and the node's host is not this one.

    /** Reads a header frame then one operation frame at a time, commits, and replies with one frame. */
    private void commitStream(HttpExchange exchange) throws IOException {
        stream(exchange, false, (in, out) -> protocol.commitStream(in, out, endpoint));
    }

    /** Reads a small query frame, then streams the change set one operation frame at a time. */
    private void changesStream(HttpExchange exchange) throws IOException {
        stream(exchange, true, (in, out) -> protocol.changesStream(in, out, endpoint));
    }

    /**
     * @param compressible whether this route's reply is bulk enough to gzip — the change stream is, a commit's
     *     one-frame result is not. Kept in step with {@link HessianStreamServlet} deliberately: two hosts that
     *     negotiate encodings differently are two wire protocols wearing one name.
     */
    private void stream(HttpExchange exchange, boolean compressible, Streamed call) throws IOException {
        boolean gzip = compressible
                && HttpCompression.accepts(exchange.getRequestHeaders().getFirst("Accept-Encoding"));
        try {
            if (gzip) {
                exchange.getResponseHeaders().set("Content-Encoding", HttpCompression.GZIP);
            }
            exchange.sendResponseHeaders(200, 0);
            // Inflate before anything counts or parses, as the servlet host does; this host has no byte ceiling
            // to put underneath it, which is one of the reasons it is not the host a node runs.
            try (InputStream in = HttpCompression.inflate(exchange.getRequestBody(),
                         exchange.getRequestHeaders().getFirst("Content-Encoding"));
                 OutputStream out = gzip
                         ? new GZIPOutputStream(exchange.getResponseBody())
                         : exchange.getResponseBody()) {
                call.run(in, out);
            }
        } finally {
            exchange.close();
        }
    }

    @FunctionalInterface
    private interface Streamed {
        void run(InputStream in, OutputStream out) throws IOException;
    }
}
