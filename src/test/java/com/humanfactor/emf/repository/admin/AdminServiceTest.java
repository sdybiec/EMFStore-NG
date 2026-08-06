package com.humanfactor.emf.repository.admin;

import com.humanfactor.emf.repository.admin.retention.KeepAllRetentionPolicy;
import com.humanfactor.emf.repository.admin.health.MaintenanceMode;
import com.humanfactor.emf.repository.admin.health.ServerMetrics;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.VersioningEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdminServiceTest {

    private static final String P = "proj";
    private final ModelElementId e = ModelElementId.fromString("e");
    private final LogMessage log = new LogMessage("op", Instant.EPOCH, "m");

    private SessionManager sessions;
    private AclAuthorizationStrategy acl;
    private VersioningEngine engine;
    private InMemoryAuditLog audit;
    private MaintenanceMode maintenance;
    private AdminService admin;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy auth = new InMemoryAuthenticationStrategy()
                .addUser("op", "pw").addUser("alice", "pw").addUser("bob", "pw");
        sessions = new SessionManager(auth);
        acl = new AclAuthorizationStrategy();
        engine = new VersioningEngine(new InMemoryPersistenceProvider());
        audit = new InMemoryAuditLog();
        maintenance = new MaintenanceMode();
        admin = new AdminService(sessions, acl, engine, audit, maintenance, Set.of("op"));

        // alice shares P and becomes its ADMIN
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(e, "E"));
        engine.share(P, initial, log);
        acl.grantOwner(P, "alice");
    }

    private SessionId login(String user) {
        return sessions.login(new Credentials(user, "pw")).id();
    }

    @Test
    void operatorCanReadMetricsAndItIsAudited() {
        ServerMetrics m = admin.metrics(login("op"));
        assertEquals(1, m.projectCount());
        assertEquals(1, m.totalVersions()); // just v0
        assertTrue(audit.events().stream().anyMatch(ev -> ev.action().equals("metrics")));
    }

    @Test
    void nonOperatorCannotReadMetrics() {
        assertThrows(AccessDeniedException.class, () -> admin.metrics(login("alice")));
    }

    @Test
    void projectAdminCanEnterMaintenanceAndItIsAudited() {
        admin.enterMaintenance(login("alice"), P);
        assertTrue(maintenance.isInMaintenance(P));
        assertTrue(audit.events().stream()
                .anyMatch(ev -> ev.action().equals("enter-maintenance") && ev.target().equals(P)));
    }

    @Test
    void nonAdminCannotEnterMaintenance() {
        assertThrows(AccessDeniedException.class, () -> admin.enterMaintenance(login("bob"), P));
    }

    @Test
    void retentionCandidatesRequireAdmin() {
        // grant bob only WRITER — not enough for admin ops
        acl.grant(P, "bob", Role.WRITER);
        assertThrows(AccessDeniedException.class,
                () -> admin.retentionCandidates(login("bob"), P, "trunk", new KeepAllRetentionPolicy()));
        // alice (admin) can
        assertTrue(admin.retentionCandidates(login("alice"), P, "trunk", new KeepAllRetentionPolicy()).isEmpty());
    }
}
