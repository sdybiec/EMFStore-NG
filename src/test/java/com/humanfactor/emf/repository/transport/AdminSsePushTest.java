package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.transport.http.server.AdminHttpServer;
import com.humanfactor.emf.repository.admin.AdminControlApi;
import com.humanfactor.emf.repository.admin.event.InMemoryAdminEventBus;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.admin.job.InMemoryJobStore;
import com.humanfactor.emf.repository.admin.health.NodeHealth;
import com.humanfactor.emf.repository.admin.tenant.TenantLifecycle;
import com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves real-time push over SSE (design note admin-operator-ui): a console subscribed to
 * {@code GET /admin/events} receives an {@link com.humanfactor.emf.repository.admin.event.AdminEvent} the moment an
 * operator command changes state — the stream is operator-gated, and unavailable when no event bus is wired.
 */
class AdminSsePushTest {

    private SessionManager sessions;
    private AdminControlApi api;
    private InMemoryAdminEventBus bus;
    private AdminHttpServer server;
    private HttpClient http;
    private URI base;
    private String opSession;

    @BeforeEach
    void setUp() throws Exception {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("op", "pw").addUser("user", "pw");
        sessions = new SessionManager(users);
        InMemoryAuditLog audit = new InMemoryAuditLog();
        bus = new InMemoryAdminEventBus();
        NodeHealth health = new NodeHealth();
        InMemoryJobStore jobs = new InMemoryJobStore();
        TenantLifecycle tenants = new TenantLifecycle(new InMemoryTenantKeyring(), null, audit);
        api = new AdminControlApi(sessions, Set.of("op"), audit)
                .withHealth(health).withJobs(jobs).withTenants(tenants).withEventBus(bus);

        server = new AdminHttpServer(api, sessions, 0).withEvents(bus).start();
        http = HttpClient.newHttpClient();
        base = URI.create("http://localhost:" + server.port());
        opSession = sessions.login(new com.humanfactor.emf.repository.security.Credentials("op", "pw")).id().value();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void aCommandPushesAnEventToaSubscribedConsole() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(base.resolve("/admin/events"))
                .header("X-Session-Id", opSession).GET().build();
        HttpResponse<InputStream> resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(200, resp.statusCode());
        assertTrue(resp.headers().firstValue("Content-Type").orElse("").contains("text/event-stream"));

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            BufferedReader r = new BufferedReader(new InputStreamReader(resp.body(), StandardCharsets.UTF_8));
            // The server writes ": connected" right AFTER it subscribes — wait for it so the event we trigger
            // next cannot be missed.
            String line;
            while ((line = r.readLine()) != null && !line.contains("connected")) {
                // skip until connected
            }

            // Trigger a state change; the bus fans it to the open stream.
            api.drainNode(new SessionId(opSession));

            String data = null;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("data:")) {
                    data = line.substring(5).trim();
                    break;
                }
            }
            assertTrue(data != null && data.contains("\"kind\":\"node\"") && data.contains("\"action\":\"drain\""),
                    "expected a node/drain event, got: " + data);
            resp.body().close();
        });
    }

    @Test
    void theStreamRequiresanOperator() throws Exception {
        String userSession = sessions.login(
                new com.humanfactor.emf.repository.security.Credentials("user", "pw")).id().value();
        HttpRequest req = HttpRequest.newBuilder(base.resolve("/admin/events"))
                .header("X-Session-Id", userSession).GET().build();
        assertEquals(403, http.send(req, HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    void theStreamIsUnavailableWithoutanEventBus() throws Exception {
        // A server with no bus wired → 501 on the events endpoint.
        AdminHttpServer noBus = new AdminHttpServer(api, sessions, 0).start();
        try {
            HttpRequest req = HttpRequest.newBuilder(
                            URI.create("http://localhost:" + noBus.port()).resolve("/admin/events"))
                    .header("X-Session-Id", opSession).GET().build();
            assertEquals(501, http.send(req, HttpResponse.BodyHandlers.ofString()).statusCode());
        } finally {
            noBus.stop();
        }
    }
}
