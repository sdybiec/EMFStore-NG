package com.humanfactor.emf.repository.transport.http;

import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.TransportException;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.editsession.EditSession;
import com.humanfactor.emf.repository.editsession.EditSessionUnavailableException;
import com.humanfactor.emf.repository.editsession.EditViewProtocol;
import com.humanfactor.emf.repository.editsession.EditViewProtocol.ViewSnapshot;
import com.humanfactor.emf.repository.editsession.ViewCommand;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.Session;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.CommitRejectedException;
import com.humanfactor.emf.repository.version.Branch;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import javax.net.ssl.SSLContext;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The concrete HTTP + SSE transport for the Tier B view protocol (spec §3.2; design note
 * {@code docs/design/tier-b-buildout.md}): it binds an in-process {@link EditViewProtocol} to a socket so a
 * browser view can drive a server-hosted edit session. Shaped like {@link AdminHttpServer} — JSON via
 * {@link Json}, a worker pool so a held-open event stream never starves other requests, TLS when an
 * {@link SSLContext} is supplied, and domain-exception → HTTP-status mapping.
 *
 * <p>The protocol is <b>hint-then-pull</b>, so it maps onto HTTP + SSE rather than needing a bidirectional
 * WebSocket: <b>dispatch</b> and <b>render</b> are ordinary request/response (a command in, the fresh snapshot
 * out), and the one-way <b>push</b> is Server-Sent Events — the same channel the operator console already uses.
 * A WebSocket binding is a drop-in alternative where a full duplex socket is wanted, but the view never sends
 * on the push channel, so SSE suffices.
 *
 * <p>Routes: {@code POST /login}; {@code POST /edit/open} ({@code {viewKey, projectId, branch?}});
 * {@code GET /edit/{viewKey}} (render); {@code POST /edit/{viewKey}/dispatch}
 * ({@code {command}} or {@code {commands:[…]}}); {@code POST /edit/{viewKey}/commit} ({@code {message?}});
 * {@code POST /edit/{viewKey}/update}; {@code POST /edit/{viewKey}/close};
 * {@code GET /edit/{viewKey}/events} (SSE). The operator session travels in {@code X-Session-Id}.
 */
public final class EditViewHttpServer {

    private static final String SESSION_HEADER = "X-Session-Id";
    private static final Object HANDLED = new Object();

    private final EditViewProtocol protocol;
    private final SessionManager sessions;
    private final HttpServer http;
    private final ExecutorService pool;
    private volatile java.util.Set<String> allowedOrigins = java.util.Set.of();
    private volatile String editorHtml; // cached editor page

    public EditViewHttpServer(EditViewProtocol protocol, SessionManager sessions, int port) {
        this(protocol, sessions, port, null);
    }

    public EditViewHttpServer(EditViewProtocol protocol, SessionManager sessions, int port, SSLContext tls) {
        this.protocol = protocol;
        this.sessions = sessions;
        try {
            if (tls != null) {
                HttpsServer https = HttpsServer.create(new InetSocketAddress(port), 0);
                https.setHttpsConfigurator(new HttpsConfigurator(tls));
                this.http = https;
            } else {
                this.http = HttpServer.create(new InetSocketAddress(port), 0);
            }
        } catch (IOException e) {
            throw new TransportException("cannot bind edit-view server on port " + port, e);
        }
        this.pool = Executors.newCachedThreadPool(daemonFactory());
        http.setExecutor(pool);
        http.createContext("/", this::dispatch);
    }

    private static ThreadFactory daemonFactory() {
        AtomicInteger seq = new AtomicInteger();
        return runnable -> {
            Thread t = new Thread(runnable, "vellum-editview-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    /** Allows the listed browser origins to reach this endpoint cross-origin (opt-in; empty = same-origin). */
    public EditViewHttpServer withAllowedOrigins(String... origins) {
        this.allowedOrigins = java.util.Set.of(origins);
        return this;
    }

    public EditViewHttpServer start() {
        http.start();
        return this;
    }

    public void stop() {
        http.stop(0);
        pool.shutdownNow();
    }

    public int port() {
        return http.getAddress().getPort();
    }

    // ---- dispatch --------------------------------------------------------------

    private void dispatch(HttpExchange exchange) throws IOException {
        applyCors(exchange);
        try {
            String method = exchange.getRequestMethod();
            if (method.equals("OPTIONS")) {
                exchange.sendResponseHeaders(204, -1);
                return;
            }
            String[] p = exchange.getRequestURI().getPath().replaceAll("^/|/$", "").split("/");
            Object result = route(exchange, method, p);
            if (result != HANDLED) {
                respond(exchange, 200, result);
            }
        } catch (RuntimeException e) {
            respond(exchange, statusFor(e), Json.obj("error", String.valueOf(e.getMessage())));
        } finally {
            exchange.close();
        }
    }

    private Object route(HttpExchange ex, String method, String[] p) throws IOException {
        // The self-contained browser editor (a thin client over these routes). Unauthenticated to serve — every
        // action it performs authenticates via /login and passes the session's own authorization on the server.
        if (method.equals("GET") && (p.length == 0 || p[0].isEmpty() || p[0].equals("ui"))) {
            respondHtml(ex, editorHtml());
            return HANDLED;
        }
        if (method.equals("POST") && p.length == 1 && p[0].equals("login")) {
            return login(body(ex));
        }
        if (p.length >= 2 && p[0].equals("edit")) {
            SessionId sid = requireSession(ex);
            if (method.equals("POST") && p.length == 2 && p[1].equals("open")) {
                return openView(sid, body(ex)).toJson();
            }
            String viewKey = p[1];
            if (method.equals("GET") && p.length == 2) {
                return protocol.render(viewKey).toJson();
            }
            if (method.equals("GET") && p.length == 3 && p[2].equals("events")) {
                streamEvents(ex, viewKey);
                return HANDLED;
            }
            if (method.equals("POST") && p.length == 3) {
                return switch (p[2]) {
                    case "dispatch" -> dispatch(viewKey, body(ex)).toJson();
                    case "commit" -> protocol.commit(viewKey, logFrom(ex, body(ex))).toJson();
                    case "update" -> protocol.update(viewKey).toJson();
                    case "close" -> Json.obj("closed", protocol.close(viewKey));
                    default -> throw new IllegalArgumentException("no such edit action: " + p[2]);
                };
            }
        }
        throw new IllegalArgumentException("no route: " + method + " /" + String.join("/", p));
    }

    private ViewSnapshot openView(SessionId sid, Map<String, Object> body) {
        String viewKey = required(body, "viewKey");
        String projectId = required(body, "projectId");
        String branch = body.get("branch") == null ? Branch.DEFAULT : String.valueOf(body.get("branch"));
        return protocol.open(viewKey, sid, projectId, branch);
    }

    /** Applies a single {@code command} or a {@code commands} array from the body. */
    @SuppressWarnings("unchecked")
    private ViewSnapshot dispatch(String viewKey, Map<String, Object> body) {
        Object commands = body.get("commands");
        if (commands instanceof List<?> list) {
            List<ViewCommand> parsed = new ArrayList<>();
            for (Object o : list) {
                parsed.add(ViewCommand.fromJson((Map<String, Object>) o));
            }
            return protocol.dispatch(viewKey, parsed);
        }
        Object command = body.get("command");
        if (command instanceof Map<?, ?> map) {
            return protocol.dispatch(viewKey, ViewCommand.fromJson((Map<String, Object>) map));
        }
        throw new IllegalArgumentException("dispatch body needs a 'command' object or a 'commands' array");
    }

    // ---- SSE push --------------------------------------------------------------

    private void streamEvents(HttpExchange ex, String viewKey) throws IOException {
        protocol.render(viewKey); // 404s if the view session is not open before we hold the stream open
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.sendResponseHeaders(200, 0);

        BlockingQueue<Map<String, Object>> queue = new LinkedBlockingQueue<>();
        EditSession.Subscription sub = protocol.subscribe(viewKey, queue::offer);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(": connected\n\n".getBytes(StandardCharsets.UTF_8));
            os.flush();
            while (!Thread.currentThread().isInterrupted()) {
                Map<String, Object> event = queue.poll(20, TimeUnit.SECONDS);
                if (event == null) {
                    os.write(": ping\n\n".getBytes(StandardCharsets.UTF_8)); // heartbeat
                } else {
                    os.write(("data: " + Json.write(event) + "\n\n").getBytes(StandardCharsets.UTF_8));
                }
                os.flush();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException disconnected) {
            // client closed the stream — normal
        } finally {
            sub.close();
        }
    }

    // ---- helpers ---------------------------------------------------------------

    private Object login(Map<String, Object> body) {
        Session s = sessions.login(new Credentials((String) body.get("username"), (String) body.get("password")));
        return Json.obj("sessionId", s.id().value(), "username", s.username());
    }

    private LogMessage logFrom(HttpExchange ex, Map<String, Object> body) {
        String author = sessions.resolve(requireSession(ex)).username();
        String message = body.get("message") == null ? "" : String.valueOf(body.get("message"));
        return new LogMessage(author, Instant.now(), message);
    }

    /** Maps a domain exception to its HTTP status (mirrors {@code AdminHttpServer.statusFor}). */
    private static int statusFor(RuntimeException e) {
        if (e instanceof AuthenticationException) {
            return 401;
        }
        if (e instanceof AccessDeniedException) {
            return 403;
        }
        if (e instanceof EditSessionUnavailableException) {
            return 503; // node at capacity or draining — the load balancer should route elsewhere
        }
        if (e instanceof CommitRejectedException) {
            return 409; // the head moved — the view must update and retry
        }
        if (e instanceof IllegalArgumentException) {
            return 400; // unknown view, bad command, missing field
        }
        if (e instanceof IllegalStateException) {
            return 409;
        }
        return 500;
    }

    private void applyCors(HttpExchange ex) {
        if (allowedOrigins.isEmpty()) {
            return;
        }
        String origin = ex.getRequestHeaders().getFirst("Origin");
        if (origin != null && allowedOrigins.contains(origin)) {
            var h = ex.getResponseHeaders();
            h.set("Access-Control-Allow-Origin", origin);
            h.add("Vary", "Origin");
            h.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
            h.set("Access-Control-Allow-Headers", "X-Session-Id, Content-Type");
            h.set("Access-Control-Max-Age", "600");
        }
    }

    private SessionId requireSession(HttpExchange ex) {
        String value = ex.getRequestHeaders().getFirst(SESSION_HEADER);
        if (value == null || value.isEmpty()) {
            throw new AuthenticationException("missing " + SESSION_HEADER);
        }
        return new SessionId(value);
    }

    private static String required(Map<String, Object> body, String key) {
        Object v = body.get(key);
        if (v == null) {
            throw new IllegalArgumentException("missing '" + key + "'");
        }
        return String.valueOf(v);
    }

    private Map<String, Object> body(HttpExchange ex) throws IOException {
        byte[] bytes = ex.getRequestBody().readAllBytes();
        if (bytes.length == 0) {
            return Map.of();
        }
        return Json.parseObject(new String(bytes, StandardCharsets.UTF_8));
    }

    private void respond(HttpExchange ex, int status, Object body) throws IOException {
        byte[] bytes = Json.write(body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void respondHtml(HttpExchange ex, String html) throws IOException {
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        // The editor is self-contained (inline CSS/JS); a strict CSP keeps it that way. connect-src 'self'
        // covers the JSON calls and the SSE stream, both same-origin.
        ex.getResponseHeaders().set("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; "
                + "script-src 'unsafe-inline'; connect-src 'self'; base-uri 'none'; form-action 'none'");
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    /** Loads and caches the self-contained editor page from the classpath. */
    private String editorHtml() throws IOException {
        String cached = editorHtml;
        if (cached != null) {
            return cached;
        }
        try (java.io.InputStream in = EditViewHttpServer.class.getResourceAsStream("/edit-view.html")) {
            if (in == null) {
                throw new IOException("edit-view.html not found on the classpath");
            }
            cached = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            editorHtml = cached;
            return cached;
        }
    }
}
