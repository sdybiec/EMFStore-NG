package com.humanfactor.emf.repository.admin;

import com.humanfactor.emf.repository.admin.health.MaintenanceMode;
import com.humanfactor.emf.repository.admin.audit.AuditEvent;
import com.humanfactor.emf.repository.admin.audit.AuditLog;
import com.humanfactor.emf.repository.admin.audit.AuditSink;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.admin.audit.JsonLinesAuditSink;
import com.humanfactor.emf.repository.admin.audit.ShippingAuditLog;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.VersioningEngine;

import org.junit.jupiter.api.Test;

import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Audit-log shipping (spec §13.5): {@link ShippingAuditLog} keeps a local, queryable copy of each
 * event and forwards it to an external {@link AuditSink} — here {@link JsonLinesAuditSink} to a
 * writer, standing in for a collector-tailed file.
 */
class AuditShippingTest {

    @Test
    void eventsAreShippedAsJsonLinesAndRetainedLocally() {
        StringWriter shipped = new StringWriter();
        InMemoryAuditLog local = new InMemoryAuditLog();
        ShippingAuditLog log = new ShippingAuditLog(local, new JsonLinesAuditSink(shipped));

        log.record(new AuditEvent("op", 1000L, "enter-maintenance", "proj", "reason=\"upgrade\""));
        log.record(new AuditEvent("op", 2000L, "metrics", "<server>", ""));

        String[] lines = shipped.toString().split("\n");
        assertEquals(2, lines.length);
        assertTrue(lines[0].contains("\"actor\":\"op\""), lines[0]);
        assertTrue(lines[0].contains("\"timestamp\":1000"), lines[0]);
        assertTrue(lines[0].contains("\"action\":\"enter-maintenance\""), lines[0]);
        assertTrue(lines[0].contains("\"detail\":\"reason=\\\"upgrade\\\"\""), lines[0]); // quotes escaped
        assertTrue(lines[1].contains("\"action\":\"metrics\""), lines[1]);

        assertEquals(2, local.events().size()); // local query still works
    }

    @Test
    void aSinkFailureDoesNotBreakRecordingButIsSurfaced() {
        InMemoryAuditLog local = new InMemoryAuditLog();
        List<RuntimeException> failures = new ArrayList<>();
        AuditSink brokenSink = event -> {
            throw new IllegalStateException("collector unreachable");
        };
        ShippingAuditLog log = new ShippingAuditLog(local, brokenSink, failures::add);

        log.record(new AuditEvent("op", 1L, "metrics", "<server>", "")); // must not throw

        assertEquals(1, local.events().size());          // the action's audit is still retained
        assertEquals(1, failures.size());                // the delivery failure was surfaced
        assertTrue(failures.get(0).getMessage().contains("collector unreachable"));
    }

    @Test
    void adminActionsAreShippedThroughTheAdminService() {
        StringWriter shipped = new StringWriter();
        InMemoryAuthenticationStrategy auth = new InMemoryAuthenticationStrategy().addUser("op", "pw");
        SessionManager sessions = new SessionManager(auth);
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider());
        AuditLog shippingLog = new ShippingAuditLog(new InMemoryAuditLog(), new JsonLinesAuditSink(shipped));
        AdminService admin = new AdminService(sessions, new AclAuthorizationStrategy(), engine,
                shippingLog, new MaintenanceMode(), Set.of("op"));

        SessionId op = sessions.login(new Credentials("op", "pw")).id();
        admin.metrics(op); // an operator action → audited → shipped

        assertTrue(shipped.toString().contains("\"actor\":\"op\""), shipped.toString());
        assertTrue(shipped.toString().contains("\"action\":\"metrics\""), shipped.toString());
    }
}
