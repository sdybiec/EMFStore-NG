package com.humanfactor.emf.repository.transport.http.server;

import com.humanfactor.emf.repository.admin.AdminControlApi;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.admin.job.InMemoryJobStore;
import com.humanfactor.emf.repository.api.admin.Job;
import com.humanfactor.emf.repository.admin.health.NodeHealth;
import com.humanfactor.emf.repository.admin.tenant.TenantLifecycle;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.StoreBackup;
import com.humanfactor.emf.repository.transport.Json;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
    private AdminControlApi api;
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
        api = new AdminControlApi(sessions, Set.of("op"), audit)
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
        // Self-contained — no external resources are LOADED (a placeholder URL in an input is fine; the CSP
        // blocks external loads anyway). Guard the actual load vectors, not every URL-looking string.
        assertTrue(!html.contains("<script src") && !html.contains("<link ") && !html.contains("@import")
                        && !html.contains("src=\"http") && !html.contains("//cdn"),
                "the console must not load external resources");
        assertTrue(r.headers().firstValue("Content-Security-Policy").isPresent(), "a CSP is set");
    }

    @Test
    void theConsoleDrivesTheActualAdminRoutes() throws Exception {
        String html = get("/ui", null).body();
        // Drift guard: the page must call the routes the server actually exposes.
        for (String route : new String[] {"/login", "/admin/node", "/admin/node/drain", "/admin/jobs",
                "/admin/tenants/", "/admin/snapshots/", "/admin/quotas", "/admin/config", "/admin/acl/",
                "/admin/audit", "/admin/backup", "/admin/events", "X-Session-Id"}) {
            assertTrue(html.contains(route), "console must reference " + route);
        }
        assertTrue(html.contains("snapshotPanel"), "console must have the snapshot-interval panel");
        assertTrue(html.contains("quotaPanel"), "console must have the quota-reconcile panel");
        assertTrue(html.contains("configPanel"), "console must have the runtime-configuration panel");
        assertTrue(html.contains("aclPanel"), "console must have the ACL-administration panel");
        assertTrue(html.contains("auditPanel"), "console must have the audit-trail panel");
        assertTrue(html.contains("backupPanel"), "console must have the backup/restore panel");
    }

    @Test
    void theConsoleHasaMultiNodePicker() throws Exception {
        String html = get("/", null).body();
        assertTrue(html.contains("nodeSelect") && html.contains("Add node"), "the picker UI is present");
        assertTrue(html.contains("vellum.nodes"), "node list is persisted in localStorage");
        // Node-scoped calls target the selected node; the connect-src CSP must allow https node endpoints.
        assertTrue(html.contains("'node'"), "readiness/drain are node-scoped");
    }

    /**
     * <b>Every admin response echoes the correlation id the request is logged under.</b>
     *
     * <h2>Why this port needed it second</h2>
     *
     * Both ports have always opened a {@code CorrelationContext} scope from the inbound header and logged
     * everything under it; only the repository port told the caller. On this port the omission is worse in one
     * way and better in another: better because nothing advertised it — no expose list, no client field, so
     * there was no false claim — and worse because the admin port is the one an operator drives by hand, and
     * "which request was that" is the question they are most likely to be asking.
     *
     * <p>Asserted with <b>no {@code Origin}</b> on the request. This is set at the request edge for every
     * response, and a test that sent an Origin would pass equally if the header were emitted only inside the
     * CORS branch — which is where someone adding it to this file would most naturally have put it.
     *
     * <p>The minted case is the one that pays: the scope generates an id for the logs whether or not the
     * caller sent one, and until this echo existed an operator calling by hand with {@code curl} had no way to
     * learn the value their own failure is filed under.
     */
    @Test
    void everyAdminResponseCarriesTheCorrelationIdItWasLoggedUnder() throws Exception {
        HttpResponse<String> echoed = http.send(
                HttpRequest.newBuilder(base.resolve("/admin/node"))
                        .header("X-Correlation-Id", "admin-caller-id").GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals("admin-caller-id", echoed.headers().firstValue("X-Correlation-Id").orElse(null),
                "the caller's own correlation id did not come back from the admin port, so an operator cannot "
                        + "confirm the node logged their call under the id they sent");

        HttpResponse<String> minted = http.send(
                HttpRequest.newBuilder(base.resolve("/admin/node")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        String id = minted.headers().firstValue("X-Correlation-Id").orElse(null);
        assertNotNull(id,
                "an admin call that carried no correlation id got none back, while the node minted one for its "
                        + "own logs anyway -- so the one line an operator would grep for is a value they were "
                        + "never told");
        assertTrue(id.length() > 8 && !id.equals("admin-caller-id"), "the minted id is not a fresh value: " + id);
    }

    @Test
    void corsIsOffByDefault() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(base.resolve("/admin/node"))
                .header("Origin", "https://console.internal").GET().build();
        HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertTrue(r.headers().firstValue("Access-Control-Allow-Origin").isEmpty(),
                "no CORS header without an allowlist (same-origin only)");
    }

    @Test
    void corsAllowsanAllowlistedOriginAndAnswersPreflight() throws Exception {
        AdminHttpServer cors = new AdminHttpServer(api, sessions, 0)
                .withAllowedOrigins("https://console.internal").start();
        try {
            URI corsBase = URI.create("http://localhost:" + cors.port());

            // A preflight from the allowlisted origin is answered with the CORS headers.
            HttpRequest preflight = HttpRequest.newBuilder(corsBase.resolve("/admin/node/drain"))
                    .header("Origin", "https://console.internal")
                    .header("Access-Control-Request-Method", "POST")
                    .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build();
            HttpResponse<String> pf = http.send(preflight, HttpResponse.BodyHandlers.ofString());
            assertEquals(204, pf.statusCode());
            assertEquals("https://console.internal", pf.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
            assertTrue(pf.headers().firstValue("Access-Control-Allow-Headers").orElse("").contains("X-Session-Id"));
            // The id is echoed on every response now, and a header a browser cannot read is one it was not
            // sent: without this entry the cross-node console that this allowlist exists for would receive the
            // correlation id and have no permission to use it.
            assertTrue(pf.headers().firstValue("Access-Control-Expose-Headers").orElse("").contains("X-Correlation-Id"),
                    "the admin port grants a cross-origin console no read access to the correlation id it "
                            + "sends: exposed=" + pf.headers().firstValue("Access-Control-Expose-Headers").orElse("<none>"));

            // A different origin is not granted CORS.
            HttpRequest other = HttpRequest.newBuilder(corsBase.resolve("/admin/node"))
                    .header("Origin", "https://evil.example").GET().build();
            assertTrue(http.send(other, HttpResponse.BodyHandlers.ofString())
                    .headers().firstValue("Access-Control-Allow-Origin").isEmpty(), "non-allowlisted origin denied");
        } finally {
            cors.stop();
        }
    }

    @Test
    void backupDownloadVerifyAndRestoreOverHttp() throws Exception {
        // A source node with real history, backup wired to its store.
        InMemoryPersistenceProvider source = new InMemoryPersistenceProvider();
        RepositoryService svc = new RepositoryService(source);
        LogMessage log = new LogMessage("alice", Instant.EPOCH, "seed");
        InMemoryProject proj = new InMemoryProject();
        proj.addElement(ModelElement.create(ModelElementId.fromString("book"), "Book"));
        svc.share("lib", proj, log);

        StoreBackup tool = new StoreBackup(new BinaryVersionCodec());
        AdminControlApi srcApi = new AdminControlApi(sessions, Set.of("op"), new InMemoryAuditLog())
                .withBackup(tool, source);
        AdminHttpServer srcServer = new AdminHttpServer(srcApi, sessions, 0).start();

        // A fresh (empty) recovery node.
        InMemoryPersistenceProvider target = new InMemoryPersistenceProvider();
        AdminControlApi tgtApi = new AdminControlApi(sessions, Set.of("op"), new InMemoryAuditLog())
                .withBackup(tool, target);
        AdminHttpServer tgtServer = new AdminHttpServer(tgtApi, sessions, 0).start();
        try {
            String op = login("op", "pw");

            // Download the archive from the source node.
            HttpResponse<byte[]> dl = http.send(HttpRequest.newBuilder(
                            URI.create("http://localhost:" + srcServer.port() + "/admin/backup"))
                    .header("X-Session-Id", op).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, dl.statusCode());
            assertEquals("application/octet-stream", dl.headers().firstValue("Content-Type").orElse(""));
            byte[] archive = dl.body();
            assertTrue(archive.length > 0);

            URI tgt = URI.create("http://localhost:" + tgtServer.port());

            // Verify the archive against the (empty) target node — sound.
            HttpResponse<String> ver = http.send(HttpRequest.newBuilder(tgt.resolve("/admin/backup/verify"))
                    .header("X-Session-Id", op).header("Content-Type", "application/octet-stream")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(archive)).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, ver.statusCode());
            assertTrue(ver.body().contains("\"ok\":true"));

            // Restore requires the confirmation query.
            assertEquals(400, http.send(HttpRequest.newBuilder(tgt.resolve("/admin/backup/restore"))
                    .header("X-Session-Id", op).header("Content-Type", "application/octet-stream")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(archive)).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());

            // Restore into the fresh node rebuilds the project.
            assertEquals(200, http.send(HttpRequest.newBuilder(tgt.resolve("/admin/backup/restore?confirm=restore"))
                    .header("X-Session-Id", op).header("Content-Type", "application/octet-stream")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(archive)).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertTrue(target.hasProject("lib"));

            // A second restore is refused (409) — the store is no longer empty.
            assertEquals(409, http.send(HttpRequest.newBuilder(tgt.resolve("/admin/backup/restore?confirm=restore"))
                    .header("X-Session-Id", op).header("Content-Type", "application/octet-stream")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(archive)).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());

            // A non-operator cannot download a backup.
            String user = login("user", "pw");
            assertEquals(403, http.send(HttpRequest.newBuilder(
                            URI.create("http://localhost:" + srcServer.port() + "/admin/backup"))
                    .header("X-Session-Id", user).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertFalse(source.projectIds().isEmpty()); // backup never mutates the source
        } finally {
            srcServer.stop();
            tgtServer.stop();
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
