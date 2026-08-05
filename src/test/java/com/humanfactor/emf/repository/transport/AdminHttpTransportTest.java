package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.admin.AdminControlApi;
import com.humanfactor.emf.repository.admin.InMemoryAuditLog;
import com.humanfactor.emf.repository.admin.InMemoryJobStore;
import com.humanfactor.emf.repository.admin.Job;
import com.humanfactor.emf.repository.admin.NodeHealth;
import com.humanfactor.emf.repository.admin.TenantLifecycle;
import com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A real client↔server exercise of the {@link AdminHttpServer} (design note admin-operator-ui): the operator
 * control API is driven over HTTP, the operator auth tier is enforced at the edge, and domain outcomes map to
 * the expected status codes.
 */
class AdminHttpTransportTest {

    private SessionManager sessions;
    private NodeHealth health;
    private InMemoryJobStore jobs;
    private TenantLifecycle tenants;
    private InMemoryTenantKeyring keyring;
    private AdminHttpServer server;
    private HttpClient http;
    private URI base;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("op", "pw").addUser("user", "pw");
        sessions = new SessionManager(users);
        InMemoryAuditLog audit = new InMemoryAuditLog();
        health = new NodeHealth();
        jobs = new InMemoryJobStore();
        keyring = new InMemoryTenantKeyring();
        tenants = new TenantLifecycle(keyring, null, audit);
        AdminControlApi api = new AdminControlApi(sessions, Set.of("op"), audit)
                .withHealth(health).withJobs(jobs).withTenants(tenants);

        server = new AdminHttpServer(api, sessions, 0).start();
        http = HttpClient.newHttpClient();
        base = URI.create("http://localhost:" + server.port());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private HttpResponse<String> post(String path, String session, Object jsonBody) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(base.resolve(path))
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody == null ? "" : Json.write(jsonBody)));
        if (session != null) {
            b.header("X-Session-Id", session);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String session) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(base.resolve(path)).GET();
        if (session != null) {
            b.header("X-Session-Id", session);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String login(String user, String pw) throws Exception {
        HttpResponse<String> r = post("/login", null, Map.of("username", user, "password", pw));
        assertEquals(200, r.statusCode());
        return (String) Json.parseObject(r.body()).get("sessionId");
    }

    @Test
    void operatorCanDrainOverHttp() throws Exception {
        String op = login("op", "pw");
        HttpResponse<String> r = post("/admin/node/drain", op, null);
        assertEquals(200, r.statusCode());
        assertTrue(health.draining());
    }

    @Test
    void nonOperatorIsForbidden() throws Exception {
        String user = login("user", "pw");
        assertEquals(403, post("/admin/node/drain", user, null).statusCode());
    }

    @Test
    void missingSessionIsUnauthorized() throws Exception {
        assertEquals(401, post("/admin/node/drain", null, null).statusCode());
    }

    @Test
    void jobsCanBeListedAndCancelled() throws Exception {
        jobs.create(Job.pending("j1", "reencode", "t", 5));
        String op = login("op", "pw");

        HttpResponse<String> list = get("/admin/jobs", op);
        assertEquals(200, list.statusCode());
        assertTrue(list.body().contains("j1"));

        assertEquals(200, post("/admin/jobs/j1/cancel", op, null).statusCode());
        assertTrue(jobs.find("j1").cancelRequested());
    }

    @Test
    void tenantLifecycleOverHttpIncludingLegalHold() throws Exception {
        tenants.provision("acme", keyring::withTenant);
        String op = login("op", "pw");

        assertEquals(200, post("/admin/tenants/acme/suspend", op, null).statusCode());
        assertTrue(get("/admin/tenants/acme", op).body().contains("SUSPENDED"));
        assertEquals(200, post("/admin/tenants/acme/resume", op, null).statusCode());

        // Legal hold blocks delete → 409.
        assertEquals(200, post("/admin/tenants/acme/hold", op, null).statusCode());
        assertEquals(409, post("/admin/tenants/acme/delete", op, Map.of("confirm", "acme")).statusCode());

        // Release, then a crypto-shred delete succeeds.
        assertEquals(200, post("/admin/tenants/acme/release", op, null).statusCode());
        assertEquals(200, post("/admin/tenants/acme/delete", op, Map.of("confirm", "acme")).statusCode());
        assertTrue(get("/admin/tenants/acme", op).body().contains("DELETED"));
    }

    @Test
    void badConfirmationIsBadRequest() throws Exception {
        tenants.provision("acme", keyring::withTenant);
        String op = login("op", "pw");
        assertEquals(400, post("/admin/tenants/acme/delete", op, Map.of("confirm", "wrong")).statusCode());
    }

    @Test
    void theOperatorConsoleIsServedAndSelfContained() throws Exception {
        HttpResponse<String> r = get("/", null); // unauthenticated: the page is static
        assertEquals(200, r.statusCode());
        assertTrue(r.headers().firstValue("Content-Type").orElse("").contains("text/html"));
        String html = r.body();
        assertTrue(html.contains("Operator Console"), "served the console page");
        // Self-contained — no external script/style origins (CSP would block them anyway).
        assertTrue(!html.contains("http://") && !html.contains("https://") && !html.contains("//cdn"),
                "the console must not reference external origins");
        assertTrue(r.headers().firstValue("Content-Security-Policy").isPresent(), "a CSP is set");
    }

    @Test
    void theConsoleDrivesTheActualAdminRoutes() throws Exception {
        String html = get("/ui", null).body();
        // Drift guard: the page must call the routes the server actually exposes.
        for (String route : new String[] {"/login", "/admin/node", "/admin/node/drain", "/admin/jobs",
                "/admin/tenants/", "X-Session-Id"}) {
            assertTrue(html.contains(route), "console must reference " + route);
        }
    }

    @Test
    void anUnwiredSubsystemIsNotImplemented() throws Exception {
        // A server whose API has no JobStore wired.
        AdminControlApi bare = new AdminControlApi(sessions, Set.of("op"), new InMemoryAuditLog())
                .withHealth(health);
        AdminHttpServer bareServer = new AdminHttpServer(bare, sessions, 0).start();
        try {
            HttpClient c = HttpClient.newHttpClient();
            String op = login("op", "pw");
            HttpRequest req = HttpRequest.newBuilder(
                            URI.create("http://localhost:" + bareServer.port()).resolve("/admin/jobs"))
                    .header("X-Session-Id", op).GET().build();
            assertEquals(501, c.send(req, HttpResponse.BodyHandlers.ofString()).statusCode());
        } finally {
            bareServer.stop();
        }
    }
}
