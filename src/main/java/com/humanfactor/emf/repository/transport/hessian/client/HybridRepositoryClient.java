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
import com.humanfactor.emf.repository.validation.ValidationException;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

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
import com.humanfactor.emf.repository.transport.hessian.HessianFrames;
import com.humanfactor.emf.repository.transport.hessian.HessianTypeAllowlist;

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

    public HybridRepositoryClient(URI base) {
        this(base, HttpClient.newHttpClient());
    }

    /** Builds a TLS client: one {@link SSLContext}-backed {@link HttpClient} drives both wires. */
    public HybridRepositoryClient(URI base, SSLContext tls) {
        this(base, HttpClient.newBuilder().sslContext(tls).build());
    }

    public HybridRepositoryClient(URI base, HttpClient http) {
        this.base = base;
        this.http = http;
        // The RPC path rides the same HttpClient, so it shares the streaming path's TLS configuration.
        this.rpc = new HessianRpcClient(base.resolve("/rpc"), http);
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
        Map<String, Object> response = asMap(sendForFrame("/commit-stream",
                HttpRequest.BodyPublishers.ofByteArrays(body)));
        Map<String, Object> result = resultOrThrow(response);
        return new Version(VersionId.of((String) result.get("version")), (String) result.get("branch"),
                ((Number) result.get("sequence")).intValue(), null, null, cp, null);
    }

    // ---- getChanges: always streamed -------------------------------------------

    @Override
    public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
        Map<String, Object> query = map("projectId", projectId, "from", from.value(), "to", to.value());
        HttpRequest request = HttpRequest.newBuilder(base.resolve("/changes-stream"))
                .header("Content-Type", "x-application/hessian")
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

    private Object sendForFrame(String path, HttpRequest.BodyPublisher body) {
        HttpRequest request = HttpRequest.newBuilder(base.resolve(path))
                .header("Content-Type", "x-application/hessian")
                .POST(body)
                .build();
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
