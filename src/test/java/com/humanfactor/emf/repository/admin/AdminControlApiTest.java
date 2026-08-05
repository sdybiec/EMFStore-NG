package com.humanfactor.emf.repository.admin;

import com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@link AdminControlApi} (production-readiness PROD-18): the operator auth tier gates every command,
 * privileged actions delegate to the right subsystem and are audited, and an unwired subsystem is refused.
 */
class AdminControlApiTest {

    private SessionManager sessions;
    private InMemoryAuditLog audit;
    private NodeHealth health;
    private InMemoryJobStore jobs;
    private TenantLifecycle tenants;
    private InMemoryTenantKeyring keyring;
    private AdminControlApi api;
    private SessionId operator;
    private SessionId regularUser;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("op", "pw").addUser("user", "pw");
        sessions = new SessionManager(users);
        audit = new InMemoryAuditLog();
        health = new NodeHealth();
        jobs = new InMemoryJobStore();
        keyring = new InMemoryTenantKeyring();
        tenants = new TenantLifecycle(keyring, null, audit);
        api = new AdminControlApi(sessions, Set.of("op"), audit)
                .withHealth(health).withJobs(jobs).withTenants(tenants);

        operator = sessions.login(new Credentials("op", "pw")).id();
        regularUser = sessions.login(new Credentials("user", "pw")).id();
    }

    @Test
    void aNonOperatorIsDenied() {
        assertThrows(AccessDeniedException.class, () -> api.drainNode(regularUser));
        assertThrows(AccessDeniedException.class, () -> api.listJobs(regularUser));
    }

    @Test
    void anOperatorCanDrainTheNodeAndItIsAudited() {
        api.drainNode(operator);
        assertTrue(health.draining());
        assertTrue(audit.events().stream().anyMatch(e -> e.action().equals("node-drain") && e.actor().equals("op")));
    }

    @Test
    void anOperatorCanListAndCancelJobs() {
        jobs.create(Job.pending("j1", "reencode", "t", 5));
        assertEquals(1, api.listJobs(operator).size());

        api.cancelJob(operator, "j1");
        assertTrue(jobs.find("j1").cancelRequested());
        assertTrue(audit.events().stream().anyMatch(e -> e.action().equals("job-cancel")));
    }

    @Test
    void anOperatorGovernsTenantLifecycle() {
        tenants.provision("acme", keyring::withTenant);

        api.suspendTenant(operator, "acme");
        assertEquals(TenantStatus.SUSPENDED, api.tenantStatus(operator, "acme"));
        api.resumeTenant(operator, "acme");
        assertEquals(TenantStatus.ACTIVE, api.tenantStatus(operator, "acme"));

        api.placeLegalHold(operator, "acme");
        // Legal hold blocks delete.
        assertThrows(IllegalStateException.class, () -> api.deleteTenant(operator, "acme", "acme"));
        api.releaseLegalHold(operator, "acme");
        api.deleteTenant(operator, "acme", "acme");
        assertEquals(TenantStatus.DELETED, api.tenantStatus(operator, "acme"));

        assertTrue(audit.events().stream().anyMatch(e -> e.action().equals("tenant-delete")));
    }

    @Test
    void anUnconfiguredSubsystemIsRefused() {
        AdminControlApi bare = new AdminControlApi(sessions, Set.of("op"), audit); // no withJobs
        assertThrows(IllegalStateException.class, () -> bare.listJobs(operator));
    }
}
