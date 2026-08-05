package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.admin.AdminControlApi;
import com.humanfactor.emf.repository.admin.AdminNotConfiguredException;
import com.humanfactor.emf.repository.admin.Job;
import com.humanfactor.emf.repository.admin.NodeHealth;
import com.humanfactor.emf.repository.admin.TenantStatus;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.Session;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import javax.net.ssl.SSLContext;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The operator admin HTTP endpoint (production-readiness PROD-18 follow-on; design note
 * {@code docs/design/admin-operator-ui.md}). It binds the in-process {@link AdminControlApi} to a socket so a
 * web control UI (or scripts) can drive node drain, campaign jobs, and tenant lifecycle / legal hold over
 * HTTP — reusing the API's operator session/role gate and admin-action audit verbatim, so the transport adds
 * no privilege of its own.
 *
 * <p>Shaped like {@link RepositoryHttpServer}: JSON in/out via {@link Json}, a per-request correlation +
 * trace scope, and domain-exception → HTTP-status mapping the same way. Run it on a <b>separate, internal
 * port</b> (TLS in production) so the control surface can be firewalled apart from the repository transport.
 *
 * <p>Routes: {@code POST /login}; {@code GET /admin/node}, {@code POST /admin/node/drain};
 * {@code GET /admin/jobs}, {@code POST /admin/jobs/{id}/cancel}; {@code GET /admin/tenants/{t}},
 * {@code POST /admin/tenants/{t}/{suspend|resume|delete|hold|release}} (delete carries {@code {"confirm": t}}).
 */
public final class AdminHttpServer {

    private static final String SESSION_HEADER = "X-Session-Id";
    /** Sentinel: the handler already wrote its own (non-JSON) response; dispatch must not respond again. */
    private static final Object HANDLED = new Object();

    private final AdminControlApi api;
    private final SessionManager sessions;
    private final HttpServer http;
    private volatile String adminUi; // cached console HTML
    private volatile java.util.Set<String> allowedOrigins = java.util.Set.of(); // empty ⇒ same-origin only

    /** Plaintext server (loopback / internal testing only). */
    public AdminHttpServer(AdminControlApi api, SessionManager sessions, int port) {
        this(api, sessions, port, null);
    }

    /** HTTPS when {@code tls} is non-null (the production configuration for the internal admin port). */
    public AdminHttpServer(AdminControlApi api, SessionManager sessions, int port, SSLContext tls) {
        this.api = api;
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
            throw new TransportException("cannot bind admin server on port " + port, e);
        }
        http.createContext("/", this::dispatch);
    }

    /**
     * Allows a single operator console to reach <b>this</b> node's admin endpoint cross-origin from the listed
     * console origins (for the multi-node picker: one console served by node A drives node B's drain). CORS is
     * <b>opt-in and allowlisted</b> — empty (the default) means same-origin only. Because the operator session
     * travels in the {@code X-Session-Id} header (not a cookie), a cross-origin request cannot be forged
     * without the token, and the allowlist bounds who may preflight it. Keep the admin port internal-only.
     */
    public AdminHttpServer withAllowedOrigins(String... origins) {
        this.allowedOrigins = java.util.Set.of(origins);
        return this;
    }

    public AdminHttpServer start() {
        http.start();
        return this;
    }

    public void stop() {
        http.stop(0);
    }

    public int port() {
        return http.getAddress().getPort();
    }

    // ---- dispatch --------------------------------------------------------------

    private void dispatch(HttpExchange exchange) throws IOException {
        try (com.humanfactor.emf.repository.logging.CorrelationContext.Scope scope =
                     com.humanfactor.emf.repository.logging.CorrelationContext.begin(
                             exchange.getRequestHeaders().getFirst(
                                     com.humanfactor.emf.repository.logging.CorrelationContext.HEADER));
             com.humanfactor.emf.repository.tracing.TraceContext.Scope trace =
                     com.humanfactor.emf.repository.tracing.TraceContext.begin(
                             exchange.getRequestHeaders().getFirst(
                                     com.humanfactor.emf.repository.tracing.TraceContext.HEADER))) {
            dispatch0(exchange);
        }
    }

    private void dispatch0(HttpExchange exchange) throws IOException {
        applyCors(exchange);
        try {
            String method = exchange.getRequestMethod();
            if (method.equals("OPTIONS")) { // CORS preflight — headers already applied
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

    /** Emits allowlisted CORS response headers so a cross-node console (the node picker) can call this node. */
    private void applyCors(HttpExchange ex) {
        if (allowedOrigins.isEmpty()) {
            return; // same-origin only (the secure default)
        }
        String origin = ex.getRequestHeaders().getFirst("Origin");
        if (origin != null && allowedOrigins.contains(origin)) {
            var h = ex.getResponseHeaders();
            h.set("Access-Control-Allow-Origin", origin);
            h.add("Vary", "Origin");
            h.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
            h.set("Access-Control-Allow-Headers", "X-Session-Id, Content-Type, X-Correlation-Id, traceparent");
            h.set("Access-Control-Max-Age", "600");
        }
    }

    private Object route(HttpExchange ex, String method, String[] p) throws IOException {
        // The operator console (a self-contained static page). Unauthenticated to serve — every action it
        // performs authenticates via /login and is checked by the API's operator gate.
        if (method.equals("GET") && (p.length == 0 || p[0].isEmpty() || p[0].equals("ui"))) {
            respondHtml(ex, adminUi());
            return HANDLED;
        }
        if (method.equals("POST") && p.length == 1 && p[0].equals("login")) {
            return login(body(ex));
        }
        if (p.length >= 2 && p[0].equals("admin")) {
            SessionId sid = requireSession(ex);
            switch (p[1]) {
                case "node":
                    if (method.equals("GET") && p.length == 2) {
                        return renderReadiness(api.nodeReadiness(sid));
                    }
                    if (method.equals("POST") && p.length == 3 && p[2].equals("drain")) {
                        api.drainNode(sid);
                        return Json.obj("ok", true, "action", "node-drain");
                    }
                    break;
                case "jobs":
                    if (method.equals("GET") && p.length == 2) {
                        return renderJobs(api.listJobs(sid));
                    }
                    if (method.equals("POST") && p.length == 4 && p[3].equals("cancel")) {
                        api.cancelJob(sid, p[2]);
                        return Json.obj("ok", true, "action", "job-cancel", "job", p[2]);
                    }
                    break;
                case "tenants":
                    if (p.length == 3 && method.equals("GET")) {
                        TenantStatus status = api.tenantStatus(sid, p[2]);
                        return Json.obj("tenant", p[2], "status", status == null ? null : status.name());
                    }
                    if (p.length == 4 && method.equals("POST")) {
                        return tenantCommand(ex, sid, p[2], p[3]);
                    }
                    break;
                default:
                    break;
            }
        }
        throw new IllegalArgumentException("no route: " + method + " /" + String.join("/", p));
    }

    private Object tenantCommand(HttpExchange ex, SessionId sid, String tenant, String command)
            throws IOException {
        switch (command) {
            case "suspend" -> api.suspendTenant(sid, tenant);
            case "resume" -> api.resumeTenant(sid, tenant);
            case "delete" -> api.deleteTenant(sid, tenant, String.valueOf(body(ex).get("confirm")));
            case "hold" -> api.placeLegalHold(sid, tenant);
            case "release" -> api.releaseLegalHold(sid, tenant);
            default -> throw new IllegalArgumentException("no such tenant command: " + command);
        }
        return Json.obj("ok", true, "action", "tenant-" + command, "tenant", tenant);
    }

    private Object login(Map<String, Object> body) {
        Session s = sessions.login(new Credentials((String) body.get("username"), (String) body.get("password")));
        return Json.obj("sessionId", s.id().value(), "username", s.username());
    }

    private static Object renderReadiness(NodeHealth.Readiness r) {
        List<Object> checks = new ArrayList<>();
        r.checks().forEach(c -> checks.add(Json.obj("name", c.name(), "healthy", c.healthy(), "detail", c.detail())));
        return Json.obj("ready", r.ready(), "state", r.state().name(), "checks", checks);
    }

    private static Object renderJobs(List<Job> jobs) {
        List<Object> rows = new ArrayList<>();
        for (Job j : jobs) {
            rows.add(Json.obj("id", j.id(), "type", j.type(), "target", j.target(), "status", j.status().name(),
                    "total", (long) j.total(), "completed", (long) j.completed(),
                    "cancelRequested", j.cancelRequested()));
        }
        return Json.obj("jobs", rows);
    }

    /** Maps a domain exception to its HTTP status (mirrors {@code RepositoryHttpServer.statusFor}). */
    private static int statusFor(RuntimeException e) {
        if (e instanceof AuthenticationException) {
            return 401;
        }
        if (e instanceof AccessDeniedException) {
            return 403;
        }
        if (e instanceof AdminNotConfiguredException) {
            return 501; // a command against a subsystem this deployment did not wire
        }
        if (e instanceof IllegalArgumentException) {
            return 400; // bad confirmation, no such tenant, unknown route
        }
        if (e instanceof IllegalStateException) {
            return 409; // legal hold, already-provisioned, deleted-cannot-resume
        }
        return 500;
    }

    // ---- helpers (mirroring RepositoryHttpServer) ------------------------------

    private SessionId requireSession(HttpExchange ex) {
        String value = ex.getRequestHeaders().getFirst(SESSION_HEADER);
        if (value == null || value.isEmpty()) {
            throw new AuthenticationException("missing " + SESSION_HEADER);
        }
        return new SessionId(value);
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
        // The console is self-contained (inline CSS/JS); a strict CSP keeps it that way and blocks injection.
        // connect-src allows same-origin plus any https node endpoint (the multi-node picker targets other
        // nodes' admin ports by URL); everything else is locked down.
        ex.getResponseHeaders().set("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; "
                + "script-src 'unsafe-inline'; connect-src 'self' https:; base-uri 'none'; form-action 'none'");
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    /** Loads and caches the self-contained operator-console page from the classpath. */
    private String adminUi() throws IOException {
        String cached = adminUi;
        if (cached != null) {
            return cached;
        }
        try (InputStream in = AdminHttpServer.class.getResourceAsStream("/admin-ui.html")) {
            if (in == null) {
                throw new IOException("admin-ui.html not found on the classpath");
            }
            cached = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            adminUi = cached;
            return cached;
        }
    }
}
