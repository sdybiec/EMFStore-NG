package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.admin.AdminService;
import com.humanfactor.emf.repository.api.admin.AuditEvent;
import com.humanfactor.emf.repository.admin.audit.AuditLog;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.admin.audit.JsonLinesAuditSink;
import com.humanfactor.emf.repository.admin.health.MaintenanceMode;
import com.humanfactor.emf.repository.admin.retention.MaxHistoryLengthRetentionPolicy;
import com.humanfactor.emf.repository.admin.health.ServerMetrics;
import com.humanfactor.emf.repository.admin.audit.ShippingAuditLog;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.StringWriter;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's administration & audit story (spec §13.1, §13.5): privileged operations on the Gutenberg
 * repository go through an {@link AdminService} that gates each on the caller's role (a server
 * <b>operator</b>, or the project's <b>ADMIN</b>) and writes an append-only {@link AuditEvent} — who did
 * what, to which target, when. The audit log is a {@link ShippingAuditLog}: it keeps a queryable local copy
 * <em>and</em> ships every event off the node as newline-delimited JSON ({@link JsonLinesAuditSink}) for a
 * SIEM to collect.
 *
 * <p>Only actions that actually happen are audited — a denied attempt throws before it is recorded, so the
 * trail can't be polluted by refused calls. Server metrics are operator-only; entering maintenance and
 * running a retention dry-run are for the project's admin.
 */
class AdminAndAuditSyncTest {

    private static final String PROJECT = "gutenberg";
    private final ModelElementId book = ModelElementId.fromString("b0");

    private VersioningEngine engine;
    private SessionManager sessions;
    private AclAuthorizationStrategy acl;
    private MaintenanceMode maintenance;
    private AuditLog audit;
    private StringWriter shipped; // the external SIEM sink's NDJSON
    private AdminService admin;

    @BeforeEach
    void bootRepositoryAndAdmin() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("ops-admin", "pw").addUser("alice", "pw").addUser("bob", "pw");
        sessions = new SessionManager(users);
        acl = new AclAuthorizationStrategy();

        engine = new VersioningEngine(new InMemoryPersistenceProvider());
        seedLibraryWithHistory(); // v0 (share) + 3 commits
        acl.grantOwner(PROJECT, "alice"); // alice administers the project

        shipped = new StringWriter();
        audit = new ShippingAuditLog(new InMemoryAuditLog(), new JsonLinesAuditSink(shipped));
        maintenance = new MaintenanceMode();
        AtomicLong clock = new AtomicLong(1_000);
        admin = new AdminService(sessions, acl, engine, audit, maintenance,
                Set.of("ops-admin"), clock::incrementAndGet); // ops-admin is the server operator
    }

    @Test
    void privilegedActionsAppendToTheAuditLogAndShipToTheSink() {
        SessionId ops = login("ops-admin");
        SessionId alice = login("alice");

        // Operator reads server metrics; the project admin quiesces the project, dry-runs retention, resumes.
        ServerMetrics metrics = admin.metrics(ops);
        assertEquals(1, metrics.projectCount());
        assertEquals(4, metrics.totalVersions());

        admin.enterMaintenance(alice, PROJECT);
        assertTrue(maintenance.isInMaintenance(PROJECT));
        List<VersionId> prunable = admin.retentionCandidates(alice, PROJECT, Branch.DEFAULT,
                new MaxHistoryLengthRetentionPolicy(2)); // keep newest 2 → v1 is a candidate
        assertEquals(List.of(engine.history(PROJECT, Branch.DEFAULT).get(1).id()), prunable);
        admin.exitMaintenance(alice, PROJECT);
        assertTrue(!maintenance.isInMaintenance(PROJECT));

        // Every privileged action left one append-only audit record: who / what / target.
        List<AuditEvent> log = audit.events();
        assertEquals(List.of("metrics", "enter-maintenance", "retention-candidates", "exit-maintenance"),
                log.stream().map(AuditEvent::action).toList());
        assertEquals(List.of("ops-admin", "alice", "alice", "alice"),
                log.stream().map(AuditEvent::actor).toList());
        assertTrue(log.get(0).timestamp() < log.get(3).timestamp()); // ordered in time

        // The same events were shipped off-node as newline-delimited JSON for a collector to tail.
        List<String> lines = shipped.toString().lines().filter(l -> !l.isBlank()).toList();
        assertEquals(4, lines.size());
        assertTrue(lines.get(1).contains("\"action\":\"enter-maintenance\""), lines.get(1));
        assertTrue(lines.get(1).contains("\"actor\":\"alice\""), lines.get(1));
        assertTrue(lines.get(1).contains("\"target\":\"gutenberg\""), lines.get(1));
    }

    @Test
    void authorizationGatesAdminActionsAndDeniedOnesAreNotAudited() {
        SessionId alice = login("alice"); // project ADMIN, but not a server operator
        SessionId bob = login("bob");     // no role at all

        // Metrics are operator-only: even the project admin is refused.
        assertThrows(AccessDeniedException.class, () -> admin.metrics(alice));
        // Entering maintenance needs project ADMIN (or operator): bob has neither.
        assertThrows(AccessDeniedException.class, () -> admin.enterMaintenance(bob, PROJECT));

        // Neither denied attempt touched the project or the audit trail.
        assertTrue(!maintenance.isInMaintenance(PROJECT));
        assertTrue(audit.events().isEmpty());
        assertTrue(shipped.toString().isBlank());
    }

    // ---- helpers ---------------------------------------------------------------

    private SessionId login(String user) {
        return sessions.login(new Credentials(user, "pw")).id();
    }

    private void seedLibraryWithHistory() {
        InMemoryProject initial = new InMemoryProject();
        ModelElement b0 = ModelElement.create(book, "Book");
        b0.setAttribute("title", "Grimms' Fairy Tales");
        initial.addElement(b0);
        engine.share(PROJECT, initial, log("share the Gutenberg library"));
        engine.commit(PROJECT, retitle("Grimms' Fairy Tales (annotated)"), log("annotate b0"));
        engine.commit(PROJECT, retitle("Grimms' Fairy Tales (2nd ed.)"), log("second edition"));
        engine.commit(PROJECT, retitle("Grimms' Fairy Tales (3rd ed.)"), log("third edition"));
    }

    private ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, title)), log("retitle"));
    }

    private LogMessage log(String message) {
        return new LogMessage("alice", Instant.ofEpochSecond(1_700), message);
    }
}
