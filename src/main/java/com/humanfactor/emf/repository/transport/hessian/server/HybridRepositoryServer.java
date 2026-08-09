package com.humanfactor.emf.repository.transport.hessian.server;

import com.humanfactor.emf.repository.transport.TransportException;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.api.LockUnavailableException;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.validation.ValidationException;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.humanfactor.emf.repository.transport.hessian.HessianFrames;
import com.humanfactor.emf.repository.transport.hessian.HessianTypeAllowlist;
import com.humanfactor.emf.repository.transport.hessian.HessianDomainSerializerFactory;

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
 *       ({@link HessianFrames}) for the bulk transfers, so a large change package or change set moves
 *       one bounded {@link WireCodec} frame at a time instead of one buffered graph. Frames are
 *       neutral maps guarded by the strict {@link HessianTypeAllowlist}.</li>
 * </ul>
 *
 * Paired with {@link HybridRepositoryClient}, which routes each call to the right protocol by size.
 */
public final class HybridRepositoryServer {

    private final RepositoryEndpoint endpoint;
    private final HttpServer http;
    private final HessianSkeleton skeleton;
    private final SerializerFactory rpcSerializers = HessianDomainSerializerFactory.serializerFactory();
    private final SerializerFactory frameSerializers = HessianTypeAllowlist.strict().serializerFactory();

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
        http.createContext("/rpc", this::rpc);
        http.createContext("/commit-stream", this::commitStream);
        http.createContext("/changes-stream", this::changesStream);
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
            exchange.sendResponseHeaders(200, 0);
            try (InputStream in = exchange.getRequestBody(); OutputStream out = exchange.getResponseBody()) {
                skeleton.invoke(in, out, rpcSerializers);
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("hybrid RPC dispatch failed", e);
            }
        } finally {
            exchange.close();
        }
    }

    // ---- streaming (large payloads) --------------------------------------------

    /** Reads a header frame then one operation frame at a time, commits, replies with one frame. */
    private void commitStream(HttpExchange exchange) throws IOException {
        Object response;
        try {
            InputStream in = exchange.getRequestBody();
            Map<String, Object> header = asMap(HessianFrames.readFrame(in, frameSerializers));
            List<AbstractOperation> operations = new ArrayList<>();
            for (Object frame = HessianFrames.readFrame(in, frameSerializers); frame != null;
                 frame = HessianFrames.readFrame(in, frameSerializers)) {
                operations.add(WireCodec.decodeOp(frame));
            }
            LogMessage log = WireCodec.decodeLog(header.get("log"));
            Object tokenValue = header.get("token");
            CommitToken token = tokenValue == null ? null : new CommitToken((String) tokenValue);
            Version v = endpoint.commit((String) header.get("projectId"), (String) header.get("branch"),
                    VersionId.of((String) header.get("expectedBase")),
                    new ChangePackage(operations, log), log, (String) header.get("owner"), token);
            response = map("result", map("version", v.id().value(), "branch", v.branch(),
                    "sequence", (long) v.sequence()));
        } catch (RuntimeException e) {
            response = map("error", error(e));
        } catch (Exception e) {
            response = map("error", map("type", "error", "message", String.valueOf(e.getMessage())));
        }
        respondFrame(exchange, response);
    }

    /** Reads a small query frame, then streams the change set one operation frame at a time. */
    private void changesStream(HttpExchange exchange) throws IOException {
        List<AbstractOperation> operations = null;
        Map<String, Object> errorFrame = null;
        try {
            Map<String, Object> query = asMap(HessianFrames.readFrame(exchange.getRequestBody(), frameSerializers));
            operations = endpoint.getChanges((String) query.get("projectId"),
                    VersionId.of((String) query.get("from")), VersionId.of((String) query.get("to")));
        } catch (RuntimeException e) {
            errorFrame = map("error", error(e));
        }
        try {
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                if (errorFrame != null) {
                    HessianFrames.writeFrame(out, errorFrame, frameSerializers);
                    return;
                }
                HessianFrames.writeFrame(out, map("ok", Boolean.TRUE), frameSerializers); // status frame
                for (AbstractOperation op : operations) {
                    HessianFrames.writeFrame(out, WireCodec.encodeOp(op), frameSerializers);
                }
            }
        } finally {
            exchange.close();
        }
    }

    // ---- helpers ---------------------------------------------------------------

    private void respondFrame(HttpExchange exchange, Object frame) throws IOException {
        try {
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                HessianFrames.writeFrame(out, frame, frameSerializers);
            }
        } finally {
            exchange.close();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        if (!(o instanceof Map)) {
            throw new IllegalArgumentException("expected a frame map, got " + o);
        }
        return (Map<String, Object>) o;
    }

    private static Map<String, Object> map(Object... keyValues) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            m.put((String) keyValues[i], keyValues[i + 1]);
        }
        return m;
    }

    private static Map<String, Object> error(RuntimeException e) {
        return map("type", errorType(e), "message", String.valueOf(e.getMessage()));
    }

    private static String errorType(RuntimeException e) {
        if (e instanceof CommitRejectedException) {
            return "commit-rejected";
        }
        if (e instanceof LockUnavailableException) {
            return "lock-unavailable";
        }
        if (e instanceof ValidationException) {
            return "validation";
        }
        if (e instanceof IllegalArgumentException) {
            return "illegal-argument";
        }
        return "error";
    }
}
