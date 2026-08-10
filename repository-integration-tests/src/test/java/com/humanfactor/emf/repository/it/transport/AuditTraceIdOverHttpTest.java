package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.admin.AdminControlApi;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.admin.health.HealthProbe;
import com.humanfactor.emf.repository.admin.health.NodeHealth;
import com.humanfactor.emf.repository.api.admin.AuditEvent;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.tracing.TraceContext;
import com.humanfactor.emf.repository.transport.http.client.AdminHttpClient;
import com.humanfactor.emf.repository.transport.http.server.AdminHttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The server stamps an audit record with the W3C {@code traceId} the client propagated on the request, so the M10
 * §5 trace correlation is exact: a Sync Trace row and the server audit entry it triggered share one id. Proven over
 * a real client↔server round trip — an operator drains a node inside a client trace scope, and the recorded audit
 * event comes back carrying that scope's trace id; an action outside any request scope carries none.
 */
class AuditTraceIdOverHttpTest {

    @Test
    void auditEventCarriesThePropagatedTraceId() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("op", "pw");
        SessionManager sessions = new SessionManager(users);
        InMemoryAuditLog audit = new InMemoryAuditLog();
        NodeHealth health = new NodeHealth().addReadinessProbe(HealthProbe.of("db", () -> { /* ok */ }));
        AdminControlApi api = new AdminControlApi(sessions, Set.of("op"), audit).withHealth(health);
        AdminHttpServer server = new AdminHttpServer(api, sessions, 0).start();
        try {
            AdminHttpClient op = new AdminHttpClient(
                    URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
            op.login("op", "pw");

            String traceId;
            try (TraceContext.Scope scope = TraceContext.begin(null)) {
                traceId = TraceContext.current().traceId();
                op.drainNode();                       // audited "node-drain", inside this client trace scope
                List<AuditEvent> events = op.recentAudit(10);
                AuditEvent drain = events.stream()
                        .filter(e -> e.action().equals("node-drain"))
                        .findFirst().orElseThrow(() -> new AssertionError("no node-drain audit event"));
                assertNotNull(drain.traceId(), "the audit event captured a trace id");
                assertEquals(traceId, drain.traceId(), "it is the id the client propagated");
                assertTrue(traceId.matches("[0-9a-f]{32}"), "a 32-hex W3C trace id");
            }
        } finally {
            server.stop();
        }
    }

    @Test
    void anActionWithNoRequestScopeCarriesNoTraceId() {
        // A background audit record (no request in flight) has a null trace id — nothing to correlate against.
        InMemoryAuditLog audit = new InMemoryAuditLog();
        audit.record(new AuditEvent("retention", 0L, "orphan-gc", "lib", "orphans=3"));
        assertEquals(1, audit.events().size());
        assertEquals(null, audit.events().get(0).traceId());
    }
}
