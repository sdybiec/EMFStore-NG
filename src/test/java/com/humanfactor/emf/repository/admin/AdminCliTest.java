package com.humanfactor.emf.repository.admin;

import com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the {@link AdminCli} dispatch over {@link AdminControlApi} (production-readiness PROD-18):
 * privileged commands require an operator login, and each drives the audited control operation.
 */
class AdminCliTest {

    private InMemoryJobStore jobs;
    private NodeHealth health;
    private TenantLifecycle tenants;
    private InMemoryTenantKeyring keyring;
    private AdminCli cli;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("op", "pw").addUser("user", "pw");
        SessionManager sessions = new SessionManager(users);
        InMemoryAuditLog audit = new InMemoryAuditLog();
        health = new NodeHealth();
        jobs = new InMemoryJobStore();
        keyring = new InMemoryTenantKeyring();
        tenants = new TenantLifecycle(keyring, null, audit);
        AdminControlApi api = new AdminControlApi(sessions, Set.of("op"), audit)
                .withHealth(health).withJobs(jobs).withTenants(tenants);
        cli = new AdminCli(api, sessions);
    }

    @Test
    void commandsRequireLogin() {
        assertTrue(cli.execute("drain").startsWith("denied"), "must require login first");
    }

    @Test
    void anOperatorDrainsTheNode() {
        assertTrue(cli.execute("login op pw").startsWith("logged in"));
        assertEquals("node draining", cli.execute("drain"));
        assertTrue(health.draining());
    }

    @Test
    void aNonOperatorIsDenied() {
        cli.execute("login user pw");
        assertTrue(cli.execute("drain").startsWith("denied"));
    }

    @Test
    void listsJobsAndCancels() {
        jobs.create(Job.pending("j1", "reencode", "t", 3));
        cli.execute("login op pw");
        assertTrue(cli.execute("jobs").contains("j1"));
        assertTrue(cli.execute("job-cancel j1").contains("j1"));
        assertTrue(jobs.find("j1").cancelRequested());
    }

    @Test
    void governsaTenantThroughTheCli() {
        tenants.provision("acme", keyring::withTenant);
        cli.execute("login op pw");
        assertTrue(cli.execute("suspend acme").contains("suspended"));
        assertTrue(cli.execute("tenant-status acme").contains("SUSPENDED"));
        cli.execute("resume acme");
        assertTrue(cli.execute("hold acme").contains("legal hold placed"));
        assertTrue(cli.execute("delete acme acme").startsWith("error"), "delete refused under legal hold");
        cli.execute("release acme");
        assertTrue(cli.execute("delete acme acme").contains("crypto-shred"));
        assertEquals(TenantStatus.DELETED, tenants.status("acme"));
    }

    @Test
    void helpAndUnknownCommand() {
        assertTrue(cli.execute("help").contains("commands:"));
        assertTrue(cli.execute("frobnicate").startsWith("error: unknown command"));
    }
}
