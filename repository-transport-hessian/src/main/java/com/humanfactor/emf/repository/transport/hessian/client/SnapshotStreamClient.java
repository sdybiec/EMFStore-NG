package com.humanfactor.emf.repository.transport.hessian.client;

import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.HttpCompression;
import com.humanfactor.emf.repository.transport.TransportHeaders;
import com.humanfactor.emf.repository.transport.TransportException;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.transport.hessian.SnapshotStreamProtocol;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * The client that bootstraps a fresh workspace from a {@link SnapshotStreamServlet} (spec §3.2): a
 * streaming GET of the full project snapshot as NDJSON, decoded element-by-element into an
 * {@link InMemoryProject}, so a large checkout is never held as one buffered body. This is the piece
 * that lets a client start from the server's copy of a model instead of a local baseline: pair it with
 * a {@link HessianRpcClient} on the same host — one streams the initial checkout, the other carries the
 * ongoing {@code commit}/{@code update}/{@code sync} — and a client needs nothing on disk to begin.
 *
 * <p>Give it a {@code java.net.http.HttpClient} built with an {@code SSLContext} to stream over TLS
 * (sharing the deployment's handshake); the default is a plain client for the plaintext endpoint.
 */
public final class SnapshotStreamClient {

    private final URI checkoutEndpoint;
    private final HttpClient http;
    private volatile String sessionId;

    /** Streams from {@code checkoutEndpoint} (e.g. {@code http://host:port/checkout}) over plaintext. */
    public SnapshotStreamClient(URI checkoutEndpoint) {
        this(checkoutEndpoint, HttpClient.newHttpClient());
    }

    /** Streams over the given HTTP client — supply one with an {@code SSLContext} for a TLS endpoint. */
    public SnapshotStreamClient(URI checkoutEndpoint, HttpClient http) {
        this.checkoutEndpoint = checkoutEndpoint;
        this.http = http;
    }

    /**
     * Presents {@code sessionId} on every subsequent stream, which a guarded checkout route requires — the same
     * session the RPC client carries ({@code HessianRpcClient.useSession}) and the same one the JSON port's
     * {@code login} minted. Without it a secured route answers {@code 401}.
     */
    public SnapshotStreamClient useSession(String sessionId) {
        this.sessionId = sessionId;
        return this;
    }

    /** Streams the full snapshot at the head of {@code branch}. */
    public CheckoutResult checkout(String projectId, String branch) {
        return receive(query(SnapshotStreamProtocol.PROJECT_PARAM, projectId,
                SnapshotStreamProtocol.BRANCH_PARAM, branch));
    }

    /** Streams the full snapshot at a specific {@code version}. */
    public CheckoutResult checkoutVersion(String projectId, VersionId version) {
        return receive(query(SnapshotStreamProtocol.PROJECT_PARAM, projectId,
                SnapshotStreamProtocol.VERSION_PARAM, version.value()));
    }

    private CheckoutResult receive(String query) {
        URI target = URI.create(checkoutEndpoint + "?" + query);
        HttpRequest.Builder builder = CleartextHttpVersion.pin(HttpRequest.newBuilder(target), target).GET()
                // java.net.http neither offers gzip nor decodes it, unlike most HTTP clients, so both halves
                // are ours: asking without decoding below would turn every checkout into garbage.
                .header("Accept-Encoding", HttpCompression.GZIP);
        TransportHeaders.stampContext(builder::header);
        String session = sessionId;
        if (session != null) {
            builder.header(TransportHeaders.SESSION, session);
        }
        HttpRequest request = builder.build();
        HttpResponse<InputStream> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException e) {
            throw new TransportException("transport failure streaming checkout from " + checkoutEndpoint, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TransportException("interrupted streaming checkout from " + checkoutEndpoint, e);
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(
                        HttpCompression.inflate(response.body(),
                                response.headers().firstValue("content-encoding").orElse(null)),
                        StandardCharsets.UTF_8))) {
            int status = response.statusCode();
            if (status != 200) {
                // The two the caller can act on get their own types, matching what the RPC routes raise and what
                // RepositoryHttpClient reconstructs: a stale session is a thing to refresh, a missing grant is
                // not, and neither is a generic transport failure. Reported as a status string, both looked
                // like the stream was broken.
                String detail = firstNonBlank(reader);
                if (status == 401) {
                    throw new AuthenticationException(detail.isEmpty() ? "unauthenticated" : detail);
                }
                if (status == 403) {
                    throw new AccessDeniedException(detail.isEmpty() ? "access denied" : detail);
                }
                throw new TransportException("checkout stream failed (" + status + "): " + detail);
            }
            Map<String, Object> header = Json.parseObject(reader.readLine());
            InMemoryProject project = new InMemoryProject();
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                if (!line.isBlank()) {
                    project.addElement(WireCodec.decodeElement(Json.parse(line)));
                }
            }
            String branch = (String) header.get("branch");
            return new CheckoutResult(project, VersionId.of((String) header.get("version")),
                    branch == null || branch.isEmpty() ? null : branch);
        } catch (IOException e) {
            throw new TransportException("failure reading checkout stream from " + checkoutEndpoint, e);
        }
    }

    private static String firstNonBlank(BufferedReader reader) throws IOException {
        for (String line = reader.readLine(); line != null; line = reader.readLine()) {
            if (!line.isBlank()) {
                return line.trim();
            }
        }
        return "no detail";
    }

    private static String query(String k1, String v1, String k2, String v2) {
        return enc(k1) + "=" + enc(v1) + "&" + enc(k2) + "=" + enc(v2);
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
