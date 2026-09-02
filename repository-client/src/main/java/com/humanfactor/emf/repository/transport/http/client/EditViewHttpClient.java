package com.humanfactor.emf.repository.transport.http.client;

import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.TransportException;
import com.humanfactor.emf.repository.editsession.EditSessionUnavailableException;
import com.humanfactor.emf.repository.editsession.ViewSnapshot;
import com.humanfactor.emf.repository.editsession.SessionEvent;
import com.humanfactor.emf.repository.editsession.ViewCommand;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.transport.TransportHeaders;

import javax.net.ssl.SSLContext;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The remote client for a Tier B browser view: drives an {@link com.humanfactor.emf.repository.transport.http.server.EditViewHttpServer EditViewHttpServer} over JSON/HTTP(S) and its
 * SSE event stream, returning the same {@link ViewSnapshot}s the in-process {@code EditViewProtocol} does.
 * Mirrors {@code AdminHttpClient}: authenticate once via {@link #login}; the session token rides every request;
 * server statuses map back to their original exception types (401/403/409/503).
 */
public final class EditViewHttpClient {

    private static final String SESSION_HEADER = TransportHeaders.SESSION;

    private final URI base;
    private final HttpClient http;
    private volatile String sessionId;
    private volatile HttpClient.Version lastResponseVersion; // the protocol the last call negotiated (h2 or 1.1)

    public EditViewHttpClient(URI baseUri, HttpClient http) {
        this.base = baseUri;
        this.http = http;
    }

    /**
     * A TLS client that <b>prefers HTTP/2</b>: it negotiates {@code h2} by ALPN against the Jetty provider and
     * transparently falls back to HTTP/1.1 against the JDK provider — the view protocol returns the same
     * snapshots either way. {@link #httpVersion()} reports what the last call negotiated.
     */
    public static EditViewHttpClient https(URI baseUri, SSLContext tls) {
        return new EditViewHttpClient(baseUri,
                HttpClient.newBuilder().sslContext(tls).version(HttpClient.Version.HTTP_2).build());
    }

    /**
     * The HTTP protocol version the most recent call negotiated ({@code HTTP_2} against an HTTP/2 server such as
     * the Jetty provider, {@code HTTP_1_1} against the JDK provider), or {@code null} before any call. A
     * diagnostic — the protocol never changes the returned snapshots.
     */
    public HttpClient.Version httpVersion() {
        return lastResponseVersion;
    }

    public String sessionId() {
        return sessionId;
    }

    public EditViewHttpClient useSession(String sessionId) {
        this.sessionId = sessionId;
        return this;
    }

    // ---- calls -----------------------------------------------------------------

    public String login(String username, String password) {
        this.sessionId = (String) post("/login", Json.obj("username", username, "password", password)).get("sessionId");
        return sessionId;
    }

    /** Opens (or reattaches) a view session on the default branch, returning its initial render. */
    public ViewSnapshot open(String viewKey, String projectId) {
        return snapshot(post("/edit/open", Json.obj("viewKey", viewKey, "projectId", projectId)));
    }

    /** Opens (or reattaches) a view session on {@code branch}. */
    public ViewSnapshot open(String viewKey, String projectId, String branch) {
        return snapshot(post("/edit/open", Json.obj("viewKey", viewKey, "projectId", projectId, "branch", branch)));
    }

    /** The current render of the view's session. */
    public ViewSnapshot render(String viewKey) {
        return snapshot(get("/edit/" + seg(viewKey)));
    }

    /** Applies one edit gesture and returns the re-rendered authoritative state. */
    public ViewSnapshot dispatch(String viewKey, ViewCommand command) {
        return snapshot(post("/edit/" + seg(viewKey) + "/dispatch", Json.obj("command", command.toJson())));
    }

    /** Applies a sequence of gestures (a grouped action) and renders once. */
    public ViewSnapshot dispatch(String viewKey, List<ViewCommand> commands) {
        return snapshot(post("/edit/" + seg(viewKey) + "/dispatch",
                Json.obj("commands", commands.stream().map(ViewCommand::toJson).toList())));
    }

    /** Commits the session's pending edits. Throws {@link CommitRejectedException} (409) if the head moved. */
    public ViewSnapshot commit(String viewKey, String message) {
        return snapshot(post("/edit/" + seg(viewKey) + "/commit", Json.obj("message", message)));
    }

    /** Reconciles the session with the branch head and returns the render, tagged with the outcome. */
    public ViewSnapshot update(String viewKey) {
        return snapshot(post("/edit/" + seg(viewKey) + "/update", Map.of()));
    }

    /** Closes the view session (discarding uncommitted edits). */
    public boolean close(String viewKey) {
        return Boolean.TRUE.equals(post("/edit/" + seg(viewKey) + "/close", Map.of()).get("closed"));
    }

    /**
     * Subscribes to the view's SSE event stream on a background daemon thread; each {@link SessionEvent} is
     * decoded and handed to {@code listener}. The returned {@link AutoCloseable} stops delivery (closing the
     * underlying stream). Delivery is best-effort — the view re-pulls via {@link #render}/{@link #update}.
     */
    public AutoCloseable subscribe(String viewKey, Consumer<SessionEvent> listener) {
        HttpResponse<InputStream> response = exchange(
                HttpRequest.newBuilder(base.resolve("/edit/" + seg(viewKey) + "/events")).GET(),
                HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() / 100 != 2) {
            throw mapError(response.statusCode(), "event stream unavailable");
        }
        InputStream stream = response.body();
        BufferedReader in = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
        try {
            // Block until the server's ": connected" line. The server writes it AFTER registering the
            // subscription, so returning here guarantees no event can be missed between subscribe and read.
            String first;
            while ((first = in.readLine()) != null && first.isEmpty()) {
                // skip blank frame terminators
            }
        } catch (Exception e) {
            throw new TransportException("edit-view event stream failed to connect", e);
        }
        Thread reader = new Thread(() -> readEvents(in, listener), "vellum-editview-sse");
        reader.setDaemon(true);
        reader.start();
        return () -> {
            try {
                stream.close(); // unblocks the reader thread
            } catch (Exception ignored) {
                // best-effort
            }
        };
    }

    private void readEvents(BufferedReader in, Consumer<SessionEvent> listener) {
        try {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.startsWith("data:")) {
                    listener.accept(decodeEvent(Json.parseObject(line.substring(5).trim())));
                }
            }
        } catch (Exception closed) {
            // stream closed by unsubscribe or server stop — end the reader quietly
        }
    }

    // ---- decoding --------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static ViewSnapshot snapshot(Map<String, Object> r) {
        return new ViewSnapshot(
                (String) r.get("sessionKey"),
                (String) r.get("baseVersion"),
                Boolean.TRUE.equals(r.get("hasPending")),
                (String) r.get("outcome"),
                (Map<String, Object>) r.get("model"));
    }

    private static SessionEvent decodeEvent(Map<String, Object> json) {
        Object head = json.get("head");
        return new SessionEvent(
                (String) json.get("sessionKey"),
                SessionEvent.Kind.valueOf((String) json.get("kind")),
                head == null ? null : VersionId.of((String) head));
    }

    // ---- transport (mirrors AdminHttpClient) -----------------------------------

    private Map<String, Object> get(String pathAndQuery) {
        return send(HttpRequest.newBuilder(base.resolve(pathAndQuery)).GET());
    }

    private Map<String, Object> post(String path, Map<String, Object> body) {
        return send(HttpRequest.newBuilder(base.resolve(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.write(body), StandardCharsets.UTF_8)));
    }

    private Map<String, Object> send(HttpRequest.Builder builder) {
        HttpResponse<String> resp = exchange(builder, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() / 100 != 2) {
            Map<String, Object> json = safeParse(resp.body());
            throw mapError(resp.statusCode(), String.valueOf(json.getOrDefault("error", "HTTP " + resp.statusCode())));
        }
        return safeParse(resp.body());
    }

    private <T> HttpResponse<T> exchange(HttpRequest.Builder builder, HttpResponse.BodyHandler<T> handler) {
        if (sessionId != null) {
            builder.header(SESSION_HEADER, sessionId);
        }
        try {
            HttpResponse<T> resp = http.send(builder.build(), handler);
            lastResponseVersion = resp.version();
            return resp;
        } catch (HttpTimeoutException e) {
            throw new TransportException("edit-view request to " + base + " timed out", e);
        } catch (java.io.IOException e) {
            throw new TransportException("edit-view transport failure calling " + base, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TransportException("interrupted calling " + base, e);
        }
    }

    private static Map<String, Object> safeParse(String body) {
        return body == null || body.isEmpty() ? Map.of() : Json.parseObject(body);
    }

    private static RuntimeException mapError(int status, String message) {
        return switch (status) {
            case 401 -> new AuthenticationException(message);
            case 403 -> new AccessDeniedException(message);
            case 409 -> new CommitRejectedException(message);
            case 503 -> new EditSessionUnavailableException(message);
            case 400, 404 -> new IllegalArgumentException(message);
            default -> new TransportException("edit-view server error " + status + ": " + message);
        };
    }

    private static String seg(String pathSegment) {
        return java.net.URLEncoder.encode(pathSegment, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
