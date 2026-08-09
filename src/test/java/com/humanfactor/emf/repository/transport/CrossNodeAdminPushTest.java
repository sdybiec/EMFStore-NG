package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.transport.http.server.AdminHttpServer;
import com.humanfactor.emf.repository.admin.AdminControlApi;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.admin.job.InMemoryJobStore;
import com.humanfactor.emf.repository.admin.event.JdbcAdminEventBus;
import com.humanfactor.emf.repository.admin.health.NodeHealth;
import com.humanfactor.emf.repository.admin.tenant.TenantLifecycle;
import com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;

import org.h2.jdbcx.JdbcDataSource;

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
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The fleet-wide push claim, end to end (design note admin-operator-ui): a command taken on <b>node A</b>
 * reaches a console streaming SSE from <b>node B</b>, because both nodes share a {@link JdbcAdminEventBus} over
 * one datastore. Node A publishes on its bus (an INSERT); node B's tail poller reads it and fans it to its
 * open SSE stream.
 */
class CrossNodeAdminPushTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private JdbcAdminEventBus busA;
    private JdbcAdminEventBus busB;
    private AdminControlApi apiA; // node A: issues commands
    private AdminHttpServer nodeB; // node B: serves the console SSE stream
    private HttpClient http;
    private URI baseB;
    private String opSession;

    @BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:cross-node-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");

        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("op", "pw");
        SessionManager sessions = new SessionManager(users); // a shared session store (a real fleet shares sessions)

        busA = new JdbcAdminEventBus(ds, 15, 0, System::currentTimeMillis);
        busB = new JdbcAdminEventBus(ds, 15, 0, System::currentTimeMillis);

        // Node A: commands publish to busA.
        apiA = new AdminControlApi(sessions, Set.of("op"), new InMemoryAuditLog())
                .withHealth(new NodeHealth()).withEventBus(busA);

        // Node B: its SSE endpoint subscribes to busB.
        AdminControlApi apiB = new AdminControlApi(sessions, Set.of("op"), new InMemoryAuditLog())
                .withHealth(new NodeHealth())
                .withJobs(new InMemoryJobStore())
                .withTenants(new TenantLifecycle(new InMemoryTenantKeyring(), null, new InMemoryAuditLog()))
                .withEventBus(busB);
        nodeB = new AdminHttpServer(apiB, sessions, 0).withEvents(busB).start();

        http = HttpClient.newHttpClient();
        baseB = URI.create("http://localhost:" + nodeB.port());
        opSession = sessions.login(new Credentials("op", "pw")).id().value();
    }

    @AfterEach
    void tearDown() {
        if (nodeB != null) {
            nodeB.stop();
        }
        if (busA != null) {
            busA.close();
        }
        if (busB != null) {
            busB.close();
        }
    }

    @Test
    void aCommandOnNodeAReachesaConsoleStreamingFromNodeB() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(baseB.resolve("/admin/events"))
                .header("X-Session-Id", opSession).GET().build();
        HttpResponse<InputStream> resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());

        assertTimeoutPreemptively(Duration.ofSeconds(6), () -> {
            BufferedReader r = new BufferedReader(new InputStreamReader(resp.body(), StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null && !line.contains("connected")) {
                // wait until node B's stream is subscribed
            }

            apiA.drainNode(new SessionId(opSession)); // the action happens on NODE A

            String data = null;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("data:")) {
                    data = line.substring(5).trim();
                    break;
                }
            }
            assertTrue(data != null && data.contains("\"kind\":\"node\"") && data.contains("\"action\":\"drain\""),
                    "node B's console should have received node A's drain event, got: " + data);
            resp.body().close();
        });
    }
}
