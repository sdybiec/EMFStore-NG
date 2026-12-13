package com.humanfactor.emf.repository.admin;

import com.humanfactor.emf.repository.admin.tenant.TenantLifecycle;
import com.humanfactor.emf.repository.api.admin.TenantStatus;
import com.humanfactor.emf.repository.admin.job.InMemoryJobStore;
import com.humanfactor.emf.repository.api.admin.Job;
import com.humanfactor.emf.repository.admin.health.NodeHealth;
import com.humanfactor.emf.repository.api.admin.AuditEvent;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.InMemoryCredentialStore;
import com.humanfactor.emf.repository.security.Pbkdf2PasswordHasher;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.security.StoredCredential;
import com.humanfactor.emf.repository.security.server.LocalUserAdmin;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.quota.CommitQuota;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.StoreBackup;
import com.humanfactor.emf.repository.api.admin.AdminNotConfiguredException;
import com.humanfactor.emf.repository.api.admin.AclGrant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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

    private AdminControlApi withLocalUsers(InMemoryCredentialStore store, Pbkdf2PasswordHasher hasher) {
        return new AdminControlApi(sessions, Set.of("op"), audit)
                .withLocalUsers(new LocalUserAdmin(store, hasher, sessions::revokeUser));
    }

    @Test
    void localUserAdminIsOperatorGatedAndAudited() {
        var store = new InMemoryCredentialStore();
        var api = withLocalUsers(store, new Pbkdf2PasswordHasher(1_000, null));

        assertThrows(AccessDeniedException.class, () -> api.createLocalUser(regularUser, "alice", "pw"));
        assertThrows(AccessDeniedException.class, () -> api.listLocalUsers(regularUser));

        api.createLocalUser(operator, "alice", "pw");
        assertTrue(api.listLocalUsers(operator).stream().anyMatch(u -> u.username().equals("alice") && u.enabled()));
        assertTrue(audit.events().stream()
                .anyMatch(e -> e.action().equals("user-create") && e.actor().equals("op")));

        api.setLocalUserEnabled(operator, "alice", false);
        assertTrue(api.listLocalUsers(operator).stream().anyMatch(u -> u.username().equals("alice") && !u.enabled()));
    }

    @Test
    void localUserOperationsAreRefusedWhenTheProviderIsNotLocal() {
        // `api` (from setUp) has no local users wired — the memory provider is active.
        assertThrows(AdminNotConfiguredException.class, () -> api.listLocalUsers(operator));
        assertThrows(AdminNotConfiguredException.class, () -> api.createLocalUser(operator, "x", "pw"));
    }

    @Test
    void selfServicePasswordChangeIsNotOperatorGatedAndRevokesTheCallersSessions() {
        var store = new InMemoryCredentialStore();
        var hasher = new Pbkdf2PasswordHasher(1_000, null);
        store.put(new StoredCredential("user", hasher.hash("pw".toCharArray()), true)); // matches regularUser's identity
        var api = withLocalUsers(store, hasher);

        // A regular (non-operator) authenticated user may change their OWN password.
        api.changeOwnPassword(regularUser, "pw", "new-pw");
        assertTrue(hasher.verify("new-pw".toCharArray(), store.find("user").orElseThrow().verifier()));
        assertTrue(audit.events().stream()
                .anyMatch(e -> e.action().equals("user-change-password") && e.actor().equals("user")));

        // The change revoked the caller's sessions — the session no longer resolves.
        assertThrows(AuthenticationException.class, () -> sessions.resolve(regularUser));

        // A wrong current password is rejected (re-login via the memory strategy for a fresh session).
        SessionId again = sessions.login(new Credentials("user", "pw")).id();
        assertThrows(AuthenticationException.class, () -> api.changeOwnPassword(again, "wrong", "x"));
    }

    @Test
    void anOperatorRetunesRuntimeConfigLiveAndItIsGatedAndAudited() {
        var boot = com.humanfactor.emf.repository.config.Config.of(
                com.humanfactor.emf.repository.config.ConfigSource.map(Map.of(
                        com.humanfactor.emf.repository.config.VellumConfigKeys.RATE_LIMIT_MAX, "100",
                        com.humanfactor.emf.repository.config.VellumConfigKeys.RATE_LIMIT_WINDOW, "1s")));
        var runtime = new com.humanfactor.emf.repository.config.MutableConfig(
                boot, com.humanfactor.emf.repository.config.VellumConfigKeys.SCHEMA);
        var limiter = new com.humanfactor.emf.repository.protocol.RateLimiter(100, 1_000);
        runtime.onChange((k, v) -> {
            if (k.startsWith("vellum.ratelimit.")) {
                limiter.reconfigure(
                        runtime.getInt("vellum.ratelimit.max", limiter.maxPerWindow()),
                        runtime.getDuration("vellum.ratelimit.window",
                                java.time.Duration.ofMillis(limiter.windowMillis())).toMillis());
            }
        });
        AdminControlApi cfgApi = new AdminControlApi(sessions, Set.of("op"), audit).withMutableConfig(runtime);

        // A non-operator can neither read nor set runtime config.
        assertThrows(AccessDeniedException.class, () -> cfgApi.setConfig(regularUser, "vellum.ratelimit.max", "5"));
        assertThrows(AccessDeniedException.class, () -> cfgApi.configEntries(regularUser));

        // The operator retunes it live — the wired limiter is reconfigured — and it is audited.
        cfgApi.setConfig(operator, "vellum.ratelimit.max", "250");
        assertEquals(250, limiter.maxPerWindow());
        assertTrue(audit.events().stream()
                .anyMatch(e -> e.action().equals("config-set") && e.actor().equals("op")));

        // A boot-only key cannot be changed at runtime.
        assertThrows(com.humanfactor.emf.repository.config.ConfigException.class,
                () -> cfgApi.setConfig(operator, "vellum.repository.port", "9000"));

        // The mutable keys are visible to the operator, and a reset reverts the live value.
        assertTrue(cfgApi.configEntries(operator).stream()
                .anyMatch(e -> e.key().equals("vellum.ratelimit.max")));
        cfgApi.resetConfig(operator, "vellum.ratelimit.max");
        assertEquals(100, limiter.maxPerWindow());
    }

    @Test
    void anOperatorRetunesTheIdentityBudgetLive() {
        var quota = new com.humanfactor.emf.repository.server.quota.InMemoryIdentityQuota(
                2, com.humanfactor.emf.repository.server.quota.IdentityQuota.UNLIMITED); // 2-commit cap
        var boot = com.humanfactor.emf.repository.config.Config.of(
                com.humanfactor.emf.repository.config.ConfigSource.map(Map.of("vellum.identity.max-commits", "2")));
        var runtime = new com.humanfactor.emf.repository.config.MutableConfig(
                boot, com.humanfactor.emf.repository.config.VellumConfigKeys.SCHEMA);
        runtime.onChange((k, v) -> {
            if (k.startsWith("vellum.identity.max-")) {
                long mc = runtime.find("vellum.identity.max-commits").map(Long::parseLong)
                        .orElse(com.humanfactor.emf.repository.server.quota.IdentityQuota.UNLIMITED);
                long mo = runtime.find("vellum.identity.max-operations").map(Long::parseLong)
                        .orElse(com.humanfactor.emf.repository.server.quota.IdentityQuota.UNLIMITED);
                quota.reconfigure(mc, mo);
            }
        });
        AdminControlApi cfgApi = new AdminControlApi(sessions, Set.of("op"), audit).withMutableConfig(runtime);

        // At the boot cap of 2: two commits, then rejected.
        quota.reserve("alice", 1).confirm();
        quota.reserve("alice", 1).confirm();
        assertThrows(com.humanfactor.emf.repository.api.quota.IdentityQuotaExceededException.class,
                () -> quota.reserve("alice", 1));

        // The operator raises the budget live through the control surface → the quota admits more; audited.
        cfgApi.setConfig(operator, "vellum.identity.max-commits", "5");
        quota.reserve("alice", 1).confirm();
        assertEquals(3, quota.usage("alice").commits());
        assertTrue(audit.events().stream()
                .anyMatch(e -> e.action().equals("config-set") && e.target().equals("vellum.identity.max-commits")));
    }

    @Test
    void anOperatorRetunesAnyRegisteredQuotaBudget() {
        var tenant = new com.humanfactor.emf.repository.server.quota.InMemoryTenantQuota(2,
                com.humanfactor.emf.repository.server.quota.CommitQuota.UNLIMITED); // 2-commit cap
        var fixed = new com.humanfactor.emf.repository.server.quota.UnlimitedCommitQuota(); // cannot reconfigure
        AdminControlApi qApi = new AdminControlApi(sessions, Set.of("op"), audit)
                .withQuotas(Map.of("tenant", tenant, "fixed", fixed));

        // A non-operator cannot retune a budget.
        assertThrows(AccessDeniedException.class, () -> qApi.setQuotaBudget(regularUser, "tenant", 5, -1));

        // At the boot cap of 2: two commits, then rejected.
        tenant.reserve("acme", 1).confirm();
        tenant.reserve("acme", 1).confirm();
        assertThrows(com.humanfactor.emf.repository.api.quota.TenantQuotaExceededException.class,
                () -> tenant.reserve("acme", 1));

        // The operator raises the budget live → the quota admits more; audited.
        qApi.setQuotaBudget(operator, "tenant", 5, -1);
        tenant.reserve("acme", 1).confirm();
        assertEquals(3, tenant.usage("acme").commits());
        assertTrue(audit.events().stream()
                .anyMatch(e -> e.action().equals("quota-budget-set") && e.target().equals("tenant")));

        // An unregistered quota is not-configured; a quota that cannot be retuned is a bad request.
        assertThrows(AdminNotConfiguredException.class, () -> qApi.setQuotaBudget(operator, "nope", 1, 1));
        assertThrows(IllegalArgumentException.class, () -> qApi.setQuotaBudget(operator, "fixed", 1, 1));
    }

    @Test
    void configCommandsAreRefusedWhenNotWired() {
        // The setUp api has no MutableConfig wired.
        assertThrows(AdminNotConfiguredException.class,
                () -> api.setConfig(operator, "vellum.ratelimit.max", "5"));
        assertThrows(AdminNotConfiguredException.class, () -> api.configEntries(operator));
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
    void anOperatorReconcilesAQuotaAndItIsGatedAndAudited() {
        RecordingQuota identity = new RecordingQuota(new QuotaUsage(1, 6), new QuotaUsage(3, 40));
        AdminControlApi quotaApi = new AdminControlApi(sessions, Set.of("op"), audit)
                .withQuotas(Map.of("identity", identity));

        // A non-operator can neither read nor reconcile a quota.
        assertThrows(AccessDeniedException.class, () -> quotaApi.reconcileQuota(regularUser, "identity", "alice"));
        assertThrows(AccessDeniedException.class, () -> quotaApi.quotaUsage(regularUser, "identity", "alice"));

        assertEquals(java.util.List.of("identity"), quotaApi.quotaNames(operator));
        assertEquals(new QuotaUsage(3, 40), quotaApi.quotaUsage(operator, "identity", "alice"));

        // Reconcile delegates to the quota, returns the reclaimed capacity, and is audited with the amount.
        assertEquals(new QuotaUsage(1, 6), quotaApi.reconcileQuota(operator, "identity", "alice"));
        assertEquals("alice", identity.reconciledSubject);
        assertTrue(audit.events().stream().anyMatch(e -> e.action().equals("quota-reconcile")
                && e.target().equals("identity:alice") && e.detail().contains("ops=6")));

        // An unknown quota name is refused as an unwired subsystem.
        assertThrows(AdminNotConfiguredException.class, () -> quotaApi.reconcileQuota(operator, "tenant", "acme"));
    }

    /** A {@link CommitQuota} that records the reconcile call and returns a fixed released/usage figure. */
    private static final class RecordingQuota implements CommitQuota {
        private final QuotaUsage released;
        private final QuotaUsage usage;
        private String reconciledSubject;

        RecordingQuota(QuotaUsage released, QuotaUsage usage) {
            this.released = released;
            this.usage = usage;
        }

        @Override
        public Reservation reserve(String subject, int operations) {
            throw new UnsupportedOperationException();
        }

        @Override
        public QuotaUsage usage(String subject) {
            return usage;
        }

        @Override
        public QuotaUsage reconcile(String subject) {
            this.reconciledSubject = subject;
            return released;
        }
    }

    @Test
    void anOperatorAdministersProjectAclAndItIsGatedAndAudited() {
        com.humanfactor.emf.repository.security.InMemoryAclStore acl =
                new com.humanfactor.emf.repository.security.InMemoryAclStore();
        AdminControlApi aclApi = new AdminControlApi(sessions, Set.of("op"), audit).withAcl(acl);
        var role = com.humanfactor.emf.repository.security.Role.WRITER;

        // A non-operator can neither read nor administer the ACL.
        assertThrows(AccessDeniedException.class, () -> aclApi.grantRole(regularUser, "lib", "bob", role));
        assertThrows(AccessDeniedException.class, () -> aclApi.listAcl(regularUser, "lib"));

        // Grant lands in the store, is audited with the (user=role) detail, and is reflected in reads.
        aclApi.grantRole(operator, "lib", "bob", role);
        assertEquals(role, aclApi.aclRoleOf(operator, "lib", "bob"));
        assertEquals(role, acl.roleOf("lib", "bob")); // the SAME store the authorization strategy would read
        assertEquals(List.of(new AclGrant("bob", role)), aclApi.listAcl(operator, "lib"));
        assertTrue(audit.events().stream().anyMatch(e -> e.action().equals("acl-grant")
                && e.target().equals("lib") && e.detail().equals("bob=WRITER")));

        // Revoke removes it and is audited.
        aclApi.revokeRole(operator, "lib", "bob");
        assertNull(aclApi.aclRoleOf(operator, "lib", "bob"));
        assertTrue(aclApi.listAcl(operator, "lib").isEmpty());
        assertTrue(audit.events().stream().anyMatch(e -> e.action().equals("acl-revoke")));

        // ACL commands are refused when the subsystem is unwired.
        AdminControlApi bare = new AdminControlApi(sessions, Set.of("op"), audit);
        assertThrows(AdminNotConfiguredException.class, () -> bare.listAcl(operator, "lib"));
    }

    @Test
    void anOperatorReadsTheAuditTrailAndItIsGated() {
        tenants.provision("acme", keyring::withTenant);
        api.drainNode(operator);              // records node-drain
        api.suspendTenant(operator, "acme");  // records tenant-suspend (most recent)

        // Newest first, and the trail is readable through the operator surface.
        List<AuditEvent> recent = api.recentAudit(operator, 10);
        assertEquals("tenant-suspend", recent.get(0).action());
        assertTrue(recent.stream().anyMatch(e -> e.action().equals("node-drain")));
        assertEquals(1, api.recentAudit(operator, 1).size()); // bounded to the newest

        // A non-operator cannot read the audit trail.
        assertThrows(AccessDeniedException.class, () -> api.recentAudit(regularUser, 10));
    }

    @Test
    void anUnconfiguredSubsystemIsRefused() {
        AdminControlApi bare = new AdminControlApi(sessions, Set.of("op"), audit); // no withJobs
        assertThrows(IllegalStateException.class, () -> bare.listJobs(operator));
        // Backup is likewise refused when unwired.
        assertThrows(IllegalStateException.class, () -> bare.backupStore(operator, new ByteArrayOutputStream()));
    }

    @Test
    void anOperatorCanBackupVerifyAndRestore() {
        InMemoryPersistenceProvider source = new InMemoryPersistenceProvider();
        RepositoryService svc = new RepositoryService(source);
        LogMessage log = new LogMessage("alice", Instant.EPOCH, "seed");
        InMemoryProject proj = new InMemoryProject();
        proj.addElement(ModelElement.create(ModelElementId.fromString("book"), "Book"));
        svc.share("lib", proj, log);

        StoreBackup tool = new StoreBackup(new BinaryVersionCodec());
        AdminControlApi backupApi = new AdminControlApi(sessions, Set.of("op"), audit).withBackup(tool, source);

        // A non-operator cannot export the store.
        assertThrows(AccessDeniedException.class, () -> backupApi.backupStore(regularUser, new ByteArrayOutputStream()));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        backupApi.backupStore(operator, out);
        byte[] archive = out.toByteArray();
        assertTrue(archive.length > 0);
        assertTrue(audit.events().stream().anyMatch(e -> e.action().equals("store-backup")));

        // Verify is sound and read-only (source untouched).
        assertTrue(backupApi.verifyBackup(operator, new ByteArrayInputStream(archive)).ok());
        assertTrue(source.hasProject("lib"));

        // Restore into a fresh store — bad confirmation is refused, the right one rebuilds the project.
        InMemoryPersistenceProvider target = new InMemoryPersistenceProvider();
        AdminControlApi restoreApi = new AdminControlApi(sessions, Set.of("op"), audit).withBackup(tool, target);
        assertThrows(IllegalArgumentException.class,
                () -> restoreApi.restoreStore(operator, new ByteArrayInputStream(archive), "nope"));
        restoreApi.restoreStore(operator, new ByteArrayInputStream(archive), "restore");
        assertTrue(target.hasProject("lib"));
        assertTrue(audit.events().stream().anyMatch(e -> e.action().equals("store-restore")));

        // A restore over a non-empty store is refused (it only rebuilds a fresh recovery node).
        assertThrows(IllegalStateException.class,
                () -> restoreApi.restoreStore(operator, new ByteArrayInputStream(archive), "restore"));
    }

    /** A project "lib" with one book titled EMF, and the API wired for migration with one rename named "v2". */
    private com.humanfactor.emf.repository.server.VersioningEngine migratable(
            com.humanfactor.emf.repository.admin.health.MaintenanceMode maintenance) {
        var engine = new com.humanfactor.emf.repository.server.VersioningEngine(new InMemoryPersistenceProvider());
        LogMessage log = new LogMessage("op", Instant.EPOCH, "share");
        InMemoryProject initial = new InMemoryProject();
        ModelElementId book = ModelElementId.fromString("book");
        initial.addElement(ModelElement.create(book, "Book"));
        engine.share("lib", initial, log);
        engine.commit("lib", new com.humanfactor.emf.repository.change.ChangePackage(List.of(
                new com.humanfactor.emf.repository.operation.AttributeOperation(book, "title", null, "EMF")), log), log);
        engine.provider().setMetamodel("lib", "http://example.org/library/1.0.0");
        var rename = new com.humanfactor.emf.repository.migration.AttributeRenameMigration("title", "name");
        com.humanfactor.emf.repository.migration.MigrationStrategy v2 =
                new com.humanfactor.emf.repository.migration.MigrationStrategy() {
                    @Override
                    public com.humanfactor.emf.repository.model.Project migrate(
                            com.humanfactor.emf.repository.model.Project state) {
                        return rename.migrate(state);
                    }

                    @Override
                    public java.util.Optional<String> targetMetamodelId() {
                        return java.util.Optional.of("http://example.org/library/2.0.0");
                    }
                };
        api.withMigrations(new com.humanfactor.emf.repository.migration.MigrationService(engine, maintenance),
                maintenance).withMigration("v2", v2);
        return engine;
    }

    @Test
    void migrateRunsANamedMigrationInMaintenanceRecordsTheMetamodelAndIsAudited() {
        var maintenance = new com.humanfactor.emf.repository.admin.health.MaintenanceMode();
        var engine = migratable(maintenance);

        assertEquals(List.of("v2"), api.migrationNames(operator));
        var version = api.migrate(operator, "lib", "trunk", "v2");

        var head = engine.resolve("lib", version.id());
        assertEquals("EMF", head.element(ModelElementId.fromString("book")).getAttribute("name"));
        assertEquals("http://example.org/library/2.0.0", engine.provider().metamodel("lib").orElseThrow());
        assertTrue(!maintenance.isInMaintenance("lib"), "the project leaves the maintenance mode the call put it in");
        assertTrue(audit.events().stream().anyMatch(e -> e.action().equals("migrate") && e.target().equals("lib")
                && e.detail().contains("migration=v2")));
    }

    @Test
    void migrateLeavesAProjectAlreadyInMaintenanceThere() {
        var maintenance = new com.humanfactor.emf.repository.admin.health.MaintenanceMode();
        migratable(maintenance);
        maintenance.enter("lib");

        api.migrate(operator, "lib", "trunk", "v2");

        assertTrue(maintenance.isInMaintenance("lib"));
    }

    @Test
    void migrateRefusesAnUnknownMigrationAndNonOperators() {
        var maintenance = new com.humanfactor.emf.repository.admin.health.MaintenanceMode();
        var engine = migratable(maintenance);

        assertThrows(IllegalArgumentException.class, () -> api.migrate(operator, "lib", "trunk", "v3"));
        assertThrows(AccessDeniedException.class, () -> api.migrate(regularUser, "lib", "trunk", "v2"));
        assertThrows(AccessDeniedException.class, () -> api.migrationNames(regularUser));
        assertEquals("http://example.org/library/1.0.0", engine.provider().metamodel("lib").orElseThrow());
        assertTrue(!maintenance.isInMaintenance("lib"));
    }

    @Test
    void migrateIsRefusedOnANodeWithoutMigration() {
        assertThrows(AdminNotConfiguredException.class, () -> api.migrate(operator, "lib", "trunk", "v2"));
    }
}
