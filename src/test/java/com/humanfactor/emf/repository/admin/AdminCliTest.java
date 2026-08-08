package com.humanfactor.emf.repository.admin;

import com.humanfactor.emf.repository.admin.tenant.TenantLifecycle;
import com.humanfactor.emf.repository.admin.tenant.TenantStatus;
import com.humanfactor.emf.repository.admin.job.InMemoryJobStore;
import com.humanfactor.emf.repository.admin.job.Job;
import com.humanfactor.emf.repository.admin.health.NodeHealth;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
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
    void operatorRetunesAQuotaBudget() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("op", "pw");
        SessionManager sessions = new SessionManager(users);
        InMemoryAuditLog audit = new InMemoryAuditLog();
        var tenant = new com.humanfactor.emf.repository.server.quota.InMemoryTenantQuota(
                2, com.humanfactor.emf.repository.server.quota.CommitQuota.UNLIMITED);
        AdminControlApi api = new AdminControlApi(sessions, Set.of("op"), audit)
                .withQuotas(java.util.Map.of("tenant", tenant));
        AdminCli qCli = new AdminCli(api, sessions);

        assertTrue(qCli.execute("quota-budget tenant 5 -1").startsWith("denied"), "requires login");
        qCli.execute("login op pw");

        tenant.reserve("acme", 1).confirm();
        tenant.reserve("acme", 1).confirm();
        assertTrue(qCli.execute("quota-budget tenant 5 -1").contains("maxCommits=5"));
        tenant.reserve("acme", 1).confirm();
        assertEquals(3, tenant.usage("acme").commits());
    }

    @Test
    void operatorListsSetsAndResetsRuntimeConfig() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("op", "pw").addUser("user", "pw");
        SessionManager sessions = new SessionManager(users);
        InMemoryAuditLog audit = new InMemoryAuditLog();
        var boot = com.humanfactor.emf.repository.config.Config.of(
                com.humanfactor.emf.repository.config.ConfigSource.map(java.util.Map.of("vellum.ratelimit.max", "100")));
        var runtime = new com.humanfactor.emf.repository.config.MutableConfig(
                boot, com.humanfactor.emf.repository.config.VellumConfigKeys.SCHEMA);
        var limiter = new com.humanfactor.emf.repository.protocol.RateLimiter(100, 1_000);
        runtime.onChange((k, v) -> {
            if (k.startsWith("vellum.ratelimit.")) {
                limiter.reconfigure(runtime.getInt("vellum.ratelimit.max", limiter.maxPerWindow()), 1_000);
            }
        });
        AdminControlApi api = new AdminControlApi(sessions, Set.of("op"), audit).withMutableConfig(runtime);
        AdminCli cfgCli = new AdminCli(api, sessions);

        assertTrue(cfgCli.execute("config-set vellum.ratelimit.max 250").startsWith("denied"), "requires login");
        cfgCli.execute("login op pw");

        assertTrue(cfgCli.execute("config").contains("vellum.ratelimit.max = 100"));
        assertEquals("set vellum.ratelimit.max = 250", cfgCli.execute("config-set vellum.ratelimit.max 250"));
        assertEquals(250, limiter.maxPerWindow(), "the live limiter is retuned");
        assertTrue(cfgCli.execute("config").contains("vellum.ratelimit.max = 250 (overridden"));

        assertEquals("reset vellum.ratelimit.max", cfgCli.execute("config-reset vellum.ratelimit.max"));
        assertEquals(100, limiter.maxPerWindow());

        // A boot-only key is rejected with a readable error.
        assertTrue(cfgCli.execute("config-set vellum.repository.port 9000").startsWith("error:"));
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
    void backupVerifyAndRestoreThroughTheCli(@TempDir Path dir) {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("op", "pw");
        SessionManager sessions = new SessionManager(users);
        InMemoryPersistenceProvider source = new InMemoryPersistenceProvider();
        RepositoryService svc = new RepositoryService(source);
        LogMessage log = new LogMessage("alice", Instant.EPOCH, "seed");
        InMemoryProject proj = new InMemoryProject();
        proj.addElement(ModelElement.create(ModelElementId.fromString("book"), "Book"));
        svc.share("lib", proj, log);
        StoreBackup tool = new StoreBackup(new BinaryVersionCodec());

        AdminCli srcCli = new AdminCli(new AdminControlApi(sessions, Set.of("op"), new InMemoryAuditLog())
                .withBackup(tool, source), sessions);
        srcCli.execute("login op pw");
        String file = dir.resolve("store.vellum").toString();
        assertTrue(srcCli.execute("backup " + file).contains("backup written"));
        assertTrue(srcCli.execute("verify " + file).contains("OK"));

        // Restore into a fresh node through the CLI rebuilds the project.
        InMemoryPersistenceProvider target = new InMemoryPersistenceProvider();
        AdminCli tgtCli = new AdminCli(new AdminControlApi(sessions, Set.of("op"), new InMemoryAuditLog())
                .withBackup(tool, target), sessions);
        tgtCli.execute("login op pw");
        assertTrue(tgtCli.execute("restore " + file).contains("restored"));
        assertTrue(target.hasProject("lib"));
        // A second restore is refused — the store is no longer empty.
        assertTrue(tgtCli.execute("restore " + file).startsWith("error"));
    }

    @Test
    void helpAndUnknownCommand() {
        assertTrue(cli.execute("help").contains("commands:"));
        assertTrue(cli.execute("frobnicate").startsWith("error: unknown command"));
    }
}
