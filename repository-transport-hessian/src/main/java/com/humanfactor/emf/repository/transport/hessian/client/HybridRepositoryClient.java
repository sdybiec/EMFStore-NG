package com.humanfactor.emf.repository.transport.hessian.client;

import com.humanfactor.emf.repository.transport.TransportException;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.LockUnavailableException;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.transport.TransportHeaders;
import com.humanfactor.emf.repository.transport.hessian.HessianFrames;
import com.humanfactor.emf.repository.transport.hessian.HessianPaths;
import com.humanfactor.emf.repository.transport.hessian.HessianTypeAllowlist;

import com.caucho.hessian.io.SerializerFactory;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The hybrid Hessian transport client (spec §3.2, §14.7): a {@link RepositoryEndpoint} that routes
 * each call to the right protocol on the {@link HybridRepositoryServer}.
 *
 * <ul>
 *   <li>{@code headOf} / {@code acquireLock} / {@code releaseLock}, and any {@code commit} below the
 *       {@linkplain #withStreamThreshold(int) stream threshold} → <b>RPC</b> (a
 *       {@link HessianRpcClient} proxy over {@code /rpc}).</li>
 *   <li>A {@code commit} at or above the threshold → <b>streamed</b> to {@code /commit-stream}, one
 *       operation frame at a time (never buffered as one graph); {@code getChanges} → streamed from
 *       {@code /changes-stream}, since the change set can be arbitrarily large.</li>
 * </ul>
 *
 * So the sync controller drives one endpoint while chatty calls stay cheap (binary RPC) and bulk
 * transfers stay bounded (framed streaming).
 *
 * <h2>The credential</h2>
 * {@link #useSession} binds the session id every route on a guarded node requires, and it reaches <b>both</b>
 * wires — the RPC proxy and the two streaming requests. That is worth stating because it was the defect that
 * kept this client from being deployable: the streaming requests set {@code Content-Type} and nothing else, so
 * against a resolver-backed node every streamed call would have arrived unauthenticated and been refused, while
 * the RPC half worked. Neither of this class's tests could see it, because both serve a fixed endpoint to every
 * caller — {@code EndpointResolver.fixed} — which is precisely the configuration in which a missing credential
 * is invisible.
 */
public final class HybridRepositoryClient implements RepositoryEndpoint {

    /** Default operation count at or above which a commit streams instead of using RPC. */
    public static final int DEFAULT_STREAM_THRESHOLD = 256;

    private final URI base;
    private final HessianRpcClient rpc;
    private final HttpClient http;
    private final SerializerFactory frameSerializers = HessianTypeAllowlist.strict().serializerFactory();
    private volatile int streamThreshold = DEFAULT_STREAM_THRESHOLD;
    private volatile String lastCommitTransport; // "rpc" or "stream" — for observability/tests
    private volatile String session; // null ⇒ send no credential, for an unguarded embedding

    public HybridRepositoryClient(URI base) {
        this(base, HttpClient.newHttpClient());
    }

    /** Builds a TLS client: one {@link SSLContext}-backed {@link HttpClient} drives both wires. */
    public HybridRepositoryClient(URI base, SSLContext tls) {
        this(base, HttpClient.newBuilder().sslContext(tls).build());
    }

    public HybridRepositoryClient(URI base, HttpClient http) {
        // The RPC path rides the same HttpClient, so it shares the streaming path's TLS configuration.
        this(base, http, new HessianRpcClient(base.resolve(HessianPaths.RPC_PATH), http));
    }

    /**
     * Routes over a caller-supplied RPC half, so a facade that already built one — {@link VellumHessianClient},
     * whose four routes share one connection factory and one session binding — does not end up with two.
     */
    public HybridRepositoryClient(URI base, HttpClient http, HessianRpcClient rpc) {
        this.base = base;
        this.http = http;
        this.rpc = rpc;
    }

    /**
     * Presents {@code sessionId} on every call this client makes, over both wires; null clears it.
     *
     * <p>The RPC half and the streaming half authenticate through different machinery — Hessian's connection
     * abstraction and a bare {@link HttpRequest} — so this sets both from one place. Splitting it is how the
     * streaming routes came to send no credential at all.
     */
    public HybridRepositoryClient useSession(String sessionId) {
        this.session = sessionId;
        rpc.useSession(sessionId);
        return this;
    }

    /** Sets the operation count at or above which a commit streams instead of using RPC. */
    public HybridRepositoryClient withStreamThreshold(int operations) {
        this.streamThreshold = operations;
        return this;
    }

    /** Which transport the last {@link #commit} used ("rpc" or "stream"). */
    public String lastCommitTransport() {
        return lastCommitTransport;
    }

    // ---- small calls → RPC -----------------------------------------------------

    @Override
    public VersionId headOf(String projectId, String branch) {
        return rpc.headOf(projectId, branch);
    }

    @Override
    public LockToken acquireLock(String projectId, String owner) {
        return rpc.acquireLock(projectId, owner);
    }

    @Override
    public void releaseLock(String projectId, LockToken token) {
        rpc.releaseLock(projectId, token);
    }

    // ---- commit: RPC when small, streamed when large ---------------------------

    @Override
    public Version commit(String projectId, String branch, VersionId expectedBase,
                          ChangePackage changePackage, LogMessage log, String owner) {
        if (changePackage.size() < streamThreshold) {
            lastCommitTransport = "rpc";
            return rpc.commit(projectId, branch, expectedBase, changePackage, log, owner);
        }
        lastCommitTransport = "stream";
        return streamCommit(projectId, branch, expectedBase, changePackage, log, owner, null);
    }

    /**
     * Optimistic commit carrying the caller's idempotency token (spec §14.3), so a
     * {@link com.humanfactor.emf.repository.client.SynchronizationController}'s durable per-commit token
     * de-duplicates a retried commit over this hybrid transport. A tokened commit always takes the
     * <b>streaming</b> wire — which carries the token as a neutral header field — because the RPC skeleton
     * cannot dispatch the tokened {@code commit} overload; the small efficiency cost buys exactly-once. A
     * {@code null} token falls back to the size-based RPC/stream routing.
     */
    @Override
    public Version commit(String projectId, String branch, VersionId expectedBase,
                          ChangePackage changePackage, LogMessage log, String owner, CommitToken token) {
        if (token == null) {
            return commit(projectId, branch, expectedBase, changePackage, log, owner);
        }
        lastCommitTransport = "stream";
        return streamCommit(projectId, branch, expectedBase, changePackage, log, owner, token);
    }

    private Version streamCommit(String projectId, String branch, VersionId expectedBase,
                                 ChangePackage cp, LogMessage log, String owner, CommitToken token) {
        Map<String, Object> header = map("projectId", projectId, "branch", branch,
                "expectedBase", expectedBase.value(), "log", WireCodec.encodeLog(log), "owner", owner);
        if (token != null) {
            header.put("token", token.value());
        }
        Iterable<byte[]> body = () -> new Iterator<byte[]>() {
            private int i = -1; // -1 emits the header frame first, then one operation per frame

            @Override
            public boolean hasNext() {
                return i < cp.operations().size();
            }

            @Override
            public byte[] next() {
                byte[] frame = i < 0
                        ? HessianFrames.frame(header, frameSerializers)
                        : HessianFrames.frame(WireCodec.encodeOp(cp.operations().get(i)), frameSerializers);
                i++;
                return frame;
            }
        };
        Map<String, Object> response = asMap(sendForFrame(HessianPaths.COMMIT_STREAM_PATH,
                HttpRequest.BodyPublishers.ofByteArrays(body)));
        Map<String, Object> result = resultOrThrow(response);
        return new Version(VersionId.of((String) result.get("version")), (String) result.get("branch"),
                ((Number) result.get("sequence")).intValue(), null, null, cp, null);
    }

    // ---- getChanges: always streamed -------------------------------------------

    @Override
    public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
        Map<String, Object> query = map("projectId", projectId, "from", from.value(), "to", to.value());
        HttpRequest request = authenticated(base.resolve(HessianPaths.CHANGES_STREAM_PATH))
                .POST(HttpRequest.BodyPublishers.ofByteArray(HessianFrames.frame(query, frameSerializers)))
                .build();
        HttpResponse<InputStream> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException e) {
            throw new TransportException("transport failure calling " + base, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TransportException("interrupted calling " + base, e);
        }
        try (InputStream in = response.body()) {
            Map<String, Object> status = asMap(HessianFrames.readFrame(in, frameSerializers)); // ok / error
            Object error = status.get("error");
            if (error != null) {
                throw mapError(asMap(error));
            }
            List<AbstractOperation> operations = new ArrayList<>();
            for (Object frame = HessianFrames.readFrame(in, frameSerializers); frame != null;
                 frame = HessianFrames.readFrame(in, frameSerializers)) {
                operations.add(WireCodec.decodeOp(frame));
            }
            return operations;
        } catch (IOException e) {
            throw new TransportException("failure reading change stream from " + base, e);
        }
    }

    // ---- HTTP plumbing ---------------------------------------------------------

    /** A request carrying the content type and, when one is bound, the session every guarded route requires. */
    private HttpRequest.Builder authenticated(URI uri) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .header("Content-Type", "x-application/hessian");
        String credential = session;
        if (credential != null) {
            builder.header(TransportHeaders.SESSION, credential);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            // Cleartext only: pin these two routes to HTTP/1.1, because the h2c upgrade and a streaming request
            // body do not survive each other. The JDK client offers "Upgrade: h2c" on a cleartext request, Jetty
            // answers 101, and then reads the frames that follow as an HTTP/2 connection preface — the server
            // fails in PrefaceParser and resets the stream, and the client reports a bare "RST_STREAM: Stream
            // cancelled" with nothing in it naming the cause.
            //
            // It is also order-dependent, which is what makes it worth pinning rather than tolerating: the
            // upgrade only happens on the FIRST request over a connection, so a streamed commit succeeds or
            // fails depending on whether an RPC call happened to run before it and upgrade the connection first.
            //
            // Over TLS none of this applies — ALPN negotiates h2 during the handshake, with no upgrade and no
            // preface to misread — so an https client keeps HTTP/2 and its multiplexing. That is the deployment
            // configuration; this branch exists for a loopback or behind-a-proxy one.
            builder.version(HttpClient.Version.HTTP_1_1);
        }
        return builder;
    }

    private Object sendForFrame(String path, HttpRequest.BodyPublisher body) {
        HttpRequest request = authenticated(base.resolve(path)).POST(body).build();
        HttpResponse<byte[]> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            throw new TransportException("transport failure calling " + base, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TransportException("interrupted calling " + base, e);
        }
        try {
            return HessianFrames.readFrame(new java.io.ByteArrayInputStream(response.body()), frameSerializers);
        } catch (IOException e) {
            throw new TransportException("failure reading response frame from " + base, e);
        }
    }

    private Map<String, Object> resultOrThrow(Map<String, Object> response) {
        Object error = response.get("error");
        if (error != null) {
            throw mapError(asMap(error));
        }
        return asMap(response.get("result"));
    }

    private static RuntimeException mapError(Map<String, Object> error) {
        String type = String.valueOf(error.get("type"));
        String message = String.valueOf(error.get("message"));
        return switch (type) {
            case "commit-rejected" -> new CommitRejectedException(message);
            case "lock-unavailable" -> new LockUnavailableException(message);
            case "validation" -> new ValidationException(message);
            case "illegal-argument" -> new IllegalArgumentException(message);
            default -> new TransportException("remote error: " + message);
        };
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        if (!(o instanceof Map)) {
            throw new TransportException("expected a frame map, got " + o);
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
}
