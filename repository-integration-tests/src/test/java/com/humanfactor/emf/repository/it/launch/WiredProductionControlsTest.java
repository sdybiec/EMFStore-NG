package com.humanfactor.emf.repository.it.launch;

import com.humanfactor.emf.repository.admin.AdminCli;
import com.humanfactor.emf.repository.api.admin.AuditEvent;
import com.humanfactor.emf.repository.api.admin.Job;
import com.humanfactor.emf.repository.api.admin.JobStatus;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.server.persistence.SchemaMigrator;
import com.humanfactor.emf.repository.server.persistence.VellumSchema;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The controls the production-readiness rows claim are installed by the composition root.</b>
 *
 * <p>Each test here corresponds to one row that was marked done while the control it cited was reached by nothing
 * in the shipped server — found by {@code ProductionControlReachabilityTest} and wired in response. The
 * distinction that makes these tests worth having is the one that defect class turns on: <b>every one of these
 * controls already had a passing unit test</b>. A unit test constructs the control and exercises it, so it is
 * green whether or not the server installs it. These tests never construct a control. They boot a node through
 * {@link ServerLauncher} and look for the control's effect, so removing the wire from the launcher — which no
 * unit test would notice — turns them red.
 *
 * <p>That is also why they assert on <em>observable behaviour</em> rather than on the launcher's structure. A test
 * that checked "the launcher calls {@code new SchemaMigrator(...)}" would pass on a migrator that migrates
 * nothing, which is a shape this repository has produced: the retention wire in this same change initially passed
 * a null branch name, which resolves to no branch, prunes nothing, and audits a successful-looking sweep.
 */
class WiredProductionControlsTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");

    private static ServerLauncher.Config config(String jdbcUrl, Map<String, String> operations) {
        var env = new java.util.LinkedHashMap<String, String>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0",
                "VELLUM_USERS", "admin:secret",
                "VELLUM_OPERATORS", "admin"));
        if (jdbcUrl != null) {
            env.put("VELLUM_DB_URL", jdbcUrl);
        }
        env.putAll(operations);
        return ServerLauncher.Config.fromEnvironment(env);
    }

    private static SessionId operator(ServerLauncher.Node node) {
        return node.sessions().login(new Credentials("admin", "secret")).id();
    }

    // ---- PROD-02: the schema migrator runs ---------------------------------------------------------------

    /**
     * The migrator's ledger records what version this database is at. Before the wire, {@code schema_migrations}
     * was written by nobody: the fourteen {@code Jdbc*} stores each issued their own {@code CREATE TABLE IF NOT
     * EXISTS} and the "single source of truth" PROD-02 describes had never run against a live database.
     */
    @Test
    void bootAppliesTheSchemaMigrationsAndRecordsThemInTheLedger() throws Exception {
        String url = "jdbc:h2:mem:wired-migrate;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url);

        try (ServerLauncher.Node ignored = ServerLauncher.launch(config(url, Map.of()), ds)) {
            List<Integer> applied = appliedVersions(ds);
            assertFalse(applied.isEmpty(),
                    "the schema_migrations ledger is empty: nothing ran the migrator at boot, so the schema is "
                            + "whatever the per-store CREATE TABLE IF NOT EXISTS happened to leave");
            assertEquals(applied.stream().sorted().toList(), applied.stream().distinct().sorted().toList(),
                    "a version was recorded twice");
        }
    }

    /** A second boot applies nothing new — the migrator is idempotent, and the wire must not re-run migrations. */
    @Test
    void aSecondBootAppliesNothingFurther() throws Exception {
        String url = "jdbc:h2:mem:wired-migrate-twice;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url);

        List<Integer> first;
        try (ServerLauncher.Node ignored = ServerLauncher.launch(config(url, Map.of()), ds)) {
            first = appliedVersions(ds);
        }
        try (ServerLauncher.Node ignored = ServerLauncher.launch(config(url, Map.of()), ds)) {
            assertEquals(first, appliedVersions(ds), "the second boot changed the migration ledger");
        }
    }

    private static List<Integer> appliedVersions(DataSource ds) throws SQLException {
        List<Integer> versions = new java.util.ArrayList<>();
        try (Connection c = ds.getConnection();
             var st = c.prepareStatement("SELECT version FROM schema_migrations ORDER BY version");
             var rs = st.executeQuery()) {
            while (rs.next()) {
                versions.add(rs.getInt(1));
            }
        }
        return versions;
    }

    /**
     * <b>A schema built by the migrator alone is complete.</b> Migrate an empty database, record every table,
     * then boot a node and exercise it — and no table may appear that the migrator did not create.
     *
     * <p>This is the check PROD-02's "single source of truth" always meant and never had. Until it was written,
     * {@code VellumSchema.MIGRATIONS} described eight fewer tables than the server writes to — {@code acl},
     * {@code admin_events}, {@code audit_log}, {@code credentials}, {@code jobs}, {@code login_throttle},
     * {@code presence_updates}, {@code project_snapshot_interval} — plus a {@code projects.content_type} column
     * no migration added. It never showed, because each store creates its own tables on construction, so the
     * migrator's incompleteness was invisible on every ordinary boot. It is <em>not</em> invisible on the path
     * the row exists for: {@code vellum.db.migrate=verify}, for deployments that migrate out of band, where
     * {@code SchemaMigrator.verify()} passes by comparing a ledger version number without looking at one table.
     *
     * <p>The assertion is a set difference rather than a count, so a failure names the table that is missing
     * from the migrations instead of saying a number changed.
     */
    @Test
    void aMigratedSchemaNeedsNothingFurtherFromTheStores() throws Exception {
        String url = "jdbc:h2:mem:wired-schema-complete;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url);

        assertTrue(new SchemaMigrator(ds).migrate() > 0, "the migrator applied nothing to an empty database");
        java.util.Set<String> afterMigration = tableNames(ds);

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of(
                "VELLUM_DB_MIGRATE", "verify",
                "VELLUM_RETENTION_KEEP_VERSIONS", "1")), ds)) {
            seedProject(node, "schema-project");
            SessionId sid = operator(node);
            node.admin().startCampaign(sid, "retention");       // jobs
            node.admin().recentAudit(sid, 10);                  // audit_log
            var client = repoClient(node);
            client.login("admin", "secret");                    // sessions, login_throttle
            assertThrows(RuntimeException.class, () -> client.login("admin", "nope"));
        }

        java.util.Set<String> afterUse = new java.util.TreeSet<>(tableNames(ds));
        afterUse.removeAll(afterMigration);
        assertEquals(java.util.Set.of(), afterUse,
                "these tables were created by a store after the schema had been migrated, so a deployment that "
                        + "migrates out of band gets a schema missing them and vellum.db.migrate=verify passes "
                        + "anyway. Add them to VellumSchema and a numbered migration");
    }

    /**
     * The migrations create every table {@code VellumSchema.TABLES} names. Separate from the test above so the
     * two fail for their own reasons: this one says the migration set is internally complete, that one says
     * nothing outside it creates a table. A table declared but never migrated fails here, on its own message.
     */
    @Test
    void everyDeclaredTableIsCreatedByAMigration() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:wired-schema-declared;DB_CLOSE_DELAY=-1");
        new SchemaMigrator(ds).migrate();

        java.util.Set<String> created = tableNames(ds);
        assertEquals(java.util.Set.of(), VellumSchema.TABLES.stream()
                        .filter(t -> !created.contains(t))
                        .collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new)),
                "VellumSchema.TABLES names tables its own migrations do not create, so a deployment that "
                        + "migrates out of band never gets them");
    }

    /** An unknown table fails loudly rather than creating something no migration describes. */
    @Test
    void ensureRefusesATableTheSchemaDoesNotDefine() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:wired-schema-unknown;DB_CLOSE_DELAY=-1");
        assertThrows(IllegalArgumentException.class, () -> VellumSchema.ensure(ds, "not_a_vellum_table"),
                "a store could create a table the migrator has never heard of, which is the whole defect");
    }

    private static java.util.Set<String> tableNames(DataSource ds) throws SQLException {
        java.util.Set<String> names = new java.util.TreeSet<>();
        try (Connection c = ds.getConnection();
             var rs = c.getMetaData().getTables(null, null, "%", new String[]{"TABLE"})) {
            while (rs.next()) {
                names.add(rs.getString("TABLE_NAME").toLowerCase(java.util.Locale.ROOT));
            }
        }
        names.remove("schema_migrations"); // the migrator's own ledger, created before any migration runs
        return names;
    }

    // ---- PROD-12: retry + circuit breaker on the datasource ----------------------------------------------

    /**
     * A datasource that refuses the first two acquisitions with a transient failure still boots a node. Without
     * the retry the very first store to ask for a connection propagates the failure out of {@code launch}.
     *
     * <p>The failure injected is a {@link SQLTransientConnectionException} — the driver's own word for "try
     * again" — because the retry is deliberately narrow. The next test pins the other half of that: a permanent
     * failure is not retried, so a wrong password stays a fast, honest error instead of a slow one.
     */
    @Test
    void aTransientDatabaseBlipAtBootIsRiddenOutRatherThanFatal() throws Exception {
        String url = "jdbc:h2:mem:wired-resilience;DB_CLOSE_DELAY=-1";
        JdbcDataSource real = new JdbcDataSource();
        real.setURL(url);
        FlakyDataSource flaky = new FlakyDataSource(real, 2, SQLTransientConnectionException::new);

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), flaky)) {
            assertNotNull(node);
            assertTrue(flaky.failuresInjected() > 0,
                    "the fault injector never fired, so this proves nothing about the retry");
        }
    }

    /** A permanent failure is not retried into a slow death: boot fails, and it fails after one attempt. */
    @Test
    void aPermanentDatabaseFailureIsNotRetried() {
        JdbcDataSource real = new JdbcDataSource();
        real.setURL("jdbc:h2:mem:wired-permanent;DB_CLOSE_DELAY=-1");
        FlakyDataSource flaky = new FlakyDataSource(real, Integer.MAX_VALUE,
                m -> new SQLException(m, "28000")); // invalid authorization — never transient

        assertThrows(RuntimeException.class,
                () -> ServerLauncher.launch(config("jdbc:h2:mem:wired-permanent", Map.of()), flaky));
        assertEquals(1, flaky.failuresInjected(),
                "a non-transient failure was retried " + flaky.failuresInjected() + " times; the retryOn "
                        + "predicate is the thing that keeps a refusal from being replayed");
    }

    /** Turning the control off must actually turn it off, or the config key is decorative. */
    @Test
    void resilienceCanBeTurnedOff() {
        JdbcDataSource real = new JdbcDataSource();
        real.setURL("jdbc:h2:mem:wired-noresilience;DB_CLOSE_DELAY=-1");
        FlakyDataSource flaky = new FlakyDataSource(real, 2, SQLTransientConnectionException::new);

        assertThrows(RuntimeException.class, () -> ServerLauncher.launch(
                config("jdbc:h2:mem:wired-noresilience", Map.of("VELLUM_DB_RESILIENCE", "false")), flaky));
    }

    // ---- PROD-12: retry + circuit breaker on the keyring -------------------------------------------------

    /**
     * The other half of PROD-12's "DB <b>and keyring/HSM</b> calls", and the reason it needs its own test: the
     * datasource guard does not cover it. {@code ResilientDataSource} retries {@code getConnection()} and stops
     * there, deliberately, because replaying an arbitrary statement mid-transaction is not idempotent. The
     * fault injected here is a <em>statement-level</em> failure on the salt query — the connection is handed
     * over fine and the query is what fails, which is what a mid-flight failover looks like — so it lands in
     * the gap the datasource guard leaves and only the keyring guard can close it.
     *
     * <p>The fault is armed after boot on purpose. Tenant provisioning reads the salt table through
     * {@code keySalts.shredded}, which this guard does not sit in front of; injecting during boot would fail
     * there and the test would go green or red for a reason that has nothing to do with what it claims.
     */
    @Test
    void aTransientKeyringBlipIsRiddenOutRatherThanFailingTheWrite() throws Exception {
        String url = "jdbc:h2:mem:wired-keyring-resilience;DB_CLOSE_DELAY=-1";
        JdbcDataSource real = new JdbcDataSource();
        real.setURL(url);
        StatementFaultDataSource faults = new StatementFaultDataSource(real, "tenant_key_salts");

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, encrypted()), faults)) {
            faults.arm(2); // exactly the two retries the guard has, so a third failure would still be fatal
            assertNotNull(shareSeed(node),
                    "a transient failure on the tenant-key-salt query failed the write: key acquisition is "
                            + "not guarded, so a momentary blip in the salt store (or in an HSM behind the "
                            + "same seam) surfaces as a failed share");
            assertEquals(2, faults.injected(),
                    "the fault injector fired " + faults.injected() + " times, not 2: the salt query is not "
                            + "on the path this test thinks it is, so it proves nothing about the retry");
        }
    }

    /** ...and with resilience off, the same blip is fatal — so the guard is what is doing the work above. */
    @Test
    void theKeyringGuardCanBeTurnedOff() throws Exception {
        String url = "jdbc:h2:mem:wired-keyring-noresilience;DB_CLOSE_DELAY=-1";
        JdbcDataSource real = new JdbcDataSource();
        real.setURL(url);
        StatementFaultDataSource faults = new StatementFaultDataSource(real, "tenant_key_salts");

        var env = new java.util.LinkedHashMap<>(encrypted());
        env.put("VELLUM_DB_RESILIENCE", "false");
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, env), faults)) {
            faults.arm(1);
            assertThrows(RuntimeException.class, () -> shareSeed(node),
                    "the write survived a salt-store failure with resilience switched off, so the guard is "
                            + "not what carried the test above");
        }
    }

    /** The encryption-at-rest configuration a keyring needs to exist at all. */
    private static Map<String, String> encrypted() {
        return Map.of(
                "VELLUM_KEYRING_MASTER", "test-master-secret-do-not-reuse",
                "VELLUM_ENCRYPTION_AT_REST", "true",
                "VELLUM_TENANTS", "acme",
                "VELLUM_GOVERNANCE_PROJECT_TENANTS", "acmeDocs=acme");
    }

    /** Shares a project owned by {@code acme}, which is the first call to derive that tenant's key. */
    private static VersionId shareSeed(ServerLauncher.Node node) {
        RepositoryHttpClient c = repoClient(node);
        c.login("admin", "secret");
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("b0"), "Book"));
        return c.share("acmeDocs", project, LOG);
    }

    // ---- PROD-08: security events reach the audit trail --------------------------------------------------

    /**
     * A rejected login lands in the trail twice: as the ordinary {@code login-failure} audit record an operator
     * reads, and as the {@code security.auth-failure} event a SIEM rule matches on. The shipper's own javadoc
     * has always said "call {@code onAuthFailure} from the authentication path on a rejected login"; nothing did.
     */
    @Test
    void aRejectedLoginShipsASecurityEvent() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(config(null, Map.of()))) {
            var client = repoClient(node);
            assertThrows(RuntimeException.class, () -> client.login("admin", "wrong-password"));

            List<AuditEvent> trail = node.admin().recentAudit(operator(node), 50);
            assertTrue(trail.stream().anyMatch(e -> "login-failure".equals(e.action())),
                    "the ordinary authentication audit record is missing, so this test is not observing the "
                            + "login path at all: " + actions(trail));
            assertTrue(trail.stream().anyMatch(e -> "security.auth-failure".equals(e.action())),
                    "no security.auth-failure event: the SIEM shipper is not on the authentication path. "
                            + "PROD-08 claims denied opens and auth failures are shipped; saw " + actions(trail));
        }
    }

    private static List<String> actions(List<AuditEvent> trail) {
        return trail.stream().map(AuditEvent::action).distinct().toList();
    }

    // ---- PROD-16: the WORM audit chain ------------------------------------------------------------------

    /**
     * With a retention floor configured, every audit event is additionally sealed into the tamper-evident chain
     * and an operator can ask whether it is intact. Both halves matter: a chain nothing writes to verifies
     * trivially, so the events are counted before the verdict is trusted.
     */
    @Test
    void theWormChainSealsAuditEventsAndVerifies() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(
                config(null, Map.of("VELLUM_AUDIT_WORM_RETENTION", "30d")))) {
            SessionId sid = operator(node);
            node.admin().drainNode(sid); // an auditable operator action, so the chain has something in it

            // The count comes first, and that ordering is the point. verifyIntegrity() answers true for an
            // EMPTY chain — correctly, and uselessly. This test asserted only the verdict at first and stayed
            // green with the sealing wire deleted from the launcher, because the chain it was verifying did not
            // exist. A negative result needs a positive control in the same run.
            assertTrue(node.admin().auditChainLength(sid) > 0,
                    "the WORM chain is empty: audit events are not being sealed into it, so verifying it "
                            + "proves nothing");
            assertTrue(node.admin().verifyAuditIntegrity(sid), "the WORM chain does not verify");
        }
    }

    /** Without the retention floor there is no chain, and asking is a configuration error rather than a lie. */
    @Test
    void withoutTheRetentionFloorThereIsNoChainToVerify() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(config(null, Map.of()))) {
            SessionId sid = operator(node);
            assertThrows(RuntimeException.class, () -> node.admin().verifyAuditIntegrity(sid));
        }
    }

    // ---- PROD-09 + PROD-11: campaigns run, and retention is one of them ----------------------------------

    /**
     * The campaign runner executes. Before the wire, {@code AdminControlApi} could list and cancel jobs that
     * nothing created and nothing ran — a job viewer, not the orchestration PROD-11 claims.
     *
     * <p>The retention campaign is the work-list: it is also the only production call site of
     * {@link com.humanfactor.emf.repository.admin.retention.RetentionExecutor}, so this covers PROD-09's executor
     * at the same time. The assertion is on the job reaching {@code COMPLETED} over a non-empty work-list and on
     * the executor's own audit records appearing — a campaign that completes zero items would otherwise satisfy
     * "the runner ran".
     */
    @Test
    void anOperatorCanRunTheRetentionCampaignAndItReachesTheExecutor() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(config(null, Map.of()))) {
            seedProject(node, "campaign-project");
            SessionId sid = operator(node);

            assertTrue(node.admin().campaignTypes(sid).contains("retention"),
                    "no retention campaign registered: " + node.admin().campaignTypes(sid));

            Job job = node.admin().startCampaign(sid, "retention");
            assertEquals(JobStatus.COMPLETED, job.status(), "campaign did not complete: " + job.detail());
            assertTrue(job.total() >= 1, "the campaign ran over an empty work-list, which proves nothing");
            assertEquals(job.total(), job.completed(), "the campaign stopped short of its work-list");

            List<AuditEvent> trail = node.admin().recentAudit(sid, 100);
            assertTrue(trail.stream().anyMatch(e -> "campaign-start".equals(e.action())),
                    "the runner did not audit a campaign start: " + actions(trail));
            assertTrue(trail.stream().anyMatch(e -> "retention-execute".equals(e.action())),
                    "the campaign completed without the retention executor running once — the step is wired to "
                            + "something that does nothing. Saw " + actions(trail));
        }
    }

    /**
     * The retention campaign actually removes history. This is separate from the test above because the two
     * fail for different reasons, and the second failure is the subtle one: {@code retention-execute} is audited
     * whether or not anything was pruned, so a wire that resolves no branch — passing a null branch name, which
     * {@code store.branch} answers null for — audits a clean, successful-looking sweep having removed nothing.
     * The first version of this wire did exactly that, and only an assertion on {@code pruned=} caught it.
     */
    @Test
    void theRetentionCampaignRemovesHistoryBeyondTheKeepWindow() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(
                config(null, Map.of("VELLUM_RETENTION_KEEP_VERSIONS", "1")))) {
            seedPrunableHistory(node, "prunable");

            SessionId sid = operator(node);
            assertEquals(JobStatus.COMPLETED, node.admin().startCampaign(sid, "retention").status());

            String detail = node.admin().recentAudit(sid, 100).stream()
                    .filter(e -> "retention-execute".equals(e.action()))
                    .map(AuditEvent::detail)
                    .findFirst()
                    .orElse("<no retention-execute event>");
            assertTrue(detail.contains("pruned=") && !detail.contains("pruned=0"),
                    "the retention pass removed nothing from a six-version history with keep=1. The executor "
                            + "ran and audited a success; it just had no branch to prune. Detail: " + detail);
        }
    }

    /**
     * <b>{@code vellum.retention.interval} is what starts the scheduled sweep, which nothing asserted.</b>
     *
     * <h2>The gap</h2>
     *
     * The three tests above cover the <em>campaign</em> path: an operator calls {@code startCampaign} and the
     * executor runs. PROD-09's other half is the sweep that runs with nobody asking, and <b>no test in the tree
     * set the key</b> — a grep for {@code VELLUM_RETENTION_INTERVAL} across every test source matched nothing.
     * Delete the launcher's {@code if (ops.retentionIntervalMillis() > 0)} block and all three stay green while
     * an operator who configured a nightly sweep gets no sweep, no error, and an audit trail that is empty
     * because nothing ran rather than because nothing needed pruning.
     *
     * <p>That is the same question as the crypto-shred reaching the cache and the speculation flag mounting its
     * channel: not "is the executor correct" — three tests say it is — but "where does this key reach".
     *
     * <h2>Why the effect and not the thread</h2>
     *
     * A cheaper assertion was available and is deliberately not used: the launcher names the sweeper thread
     * {@code vellum-retention}, and {@code consoleThreads()} in this same class shows thread-name counting is an
     * idiom here. But this class's contract is observable behaviour, for the reason its own header gives — the
     * first version of the retention wire passed a null branch name, which resolves to no branch and prunes
     * nothing while auditing a successful-looking sweep. A thread-name assertion passes on exactly that node.
     * So the observable is the one the campaign test already established as load-bearing: a
     * {@code retention-execute} carrying a non-zero {@code pruned=}.
     *
     * <h2>Why three assertions</h2>
     *
     * Polled rather than slept-on, because the sweep's first run is one interval after boot and a single sleep
     * either flakes or wastes the slack it needs. The {@code campaign-start} assertion is what makes the
     * {@code pruned=} assertion a statement about the <em>scheduler</em>: without it the test would pass against
     * a node that pruned because something else started a campaign. And the control below is what makes it a
     * statement about <em>the key</em>: without it the test would pass against a node that swept unconditionally.
     */
    @Test
    void aConfiguredIntervalSweepsHistoryWithNobodyStartingACampaign() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(config(null, Map.of(
                "VELLUM_RETENTION_INTERVAL", "250ms",
                "VELLUM_RETENTION_KEEP_VERSIONS", "1")))) {
            seedPrunableHistory(node, "swept");
            SessionId sid = operator(node);

            String detail = awaitScheduledPrune(node, sid, 30_000);
            assertNotNull(detail,
                    "vellum.retention.interval=250ms and 30s later nothing had been pruned from a six-version "
                            + "history with keep=1. Either the launcher is not reading the key into "
                            + "Tuning.Operations.retentionIntervalMillis, or it reads it and starts no sweeper: "
                            + "an operator who configured a periodic sweep has none, and gets no error saying so. "
                            + "The three campaign tests above stay green through this, because every one of them "
                            + "starts the campaign by hand. Audit trail: " + actions(node.admin().recentAudit(sid, 200)));

            assertFalse(node.admin().recentAudit(sid, 200).stream()
                            .anyMatch(e -> "campaign-start".equals(e.action())),
                    "something started a campaign on this node, so the prune above is not evidence of the "
                            + "scheduled sweep -- this test would pass on a launcher that ignores the interval");
        }
    }

    /** No interval configured ⇒ no sweep, which is what gives the test above its meaning (and is the default). */
    @Test
    void withNoIntervalConfiguredNothingSweepsOnItsOwn() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(
                config(null, Map.of("VELLUM_RETENTION_KEEP_VERSIONS", "1")))) {
            seedPrunableHistory(node, "unswept");
            SessionId sid = operator(node);

            assertNull(awaitScheduledPrune(node, sid, 3_000),
                    "history was pruned on a node that configured no retention interval -- twelve times the "
                            + "interval the test above needs. The sweep is running unconditionally, so that "
                            + "test says nothing about the key, and this node prunes history its operator never "
                            + "asked it to touch. Absent means no scheduled sweep, per the key's own "
                            + "documentation; an operator can still run the campaign on demand");
        }
    }

    /**
     * <b>A prune writes the pruned versions to cold storage.</b> PROD-09's third acceptance bullet is
     * "cold-storage/archival option; every prune audited", and until now only the audited half was true of a
     * running server: the launcher wired {@code ArchiveSink.DISCARD}, so every prune recorded an
     * archive-then-delete whose archive discarded. That is a worse state than an unwired control, because the
     * audit trail asserted the archiving had happened.
     *
     * <p>The assertion is on files existing on disk, not on the sink being constructed, and it counts them
     * against what the audit says was pruned — an archive holding fewer versions than the trail claims is the
     * same defect one size smaller.
     */
    @Test
    void aPruneArchivesToTheConfiguredDirectoryBeforeDeleting(@TempDir java.nio.file.Path archiveDir)
            throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(config(null, Map.of(
                "VELLUM_RETENTION_KEEP_VERSIONS", "1",
                "VELLUM_RETENTION_ARCHIVE_DIR", archiveDir.toString())))) {
            seedPrunableHistory(node, "archivable");

            SessionId sid = operator(node);
            assertEquals(JobStatus.COMPLETED, node.admin().startCampaign(sid, "retention").status());

            List<AuditEvent> trail = node.admin().recentAudit(sid, 200);
            long removed = trail.stream()
                    .filter(e -> "archivable".equals(e.target()))
                    .filter(e -> "retention-prune".equals(e.action()) || "orphan-gc".equals(e.action()))
                    .filter(e -> e.detail() != null && e.detail().startsWith("version="))
                    .count();
            assertTrue(removed > 0, "nothing was pruned, so this proves nothing about archiving");

            long archived;
            try (var files = java.nio.file.Files.walk(archiveDir)) {
                archived = files.filter(java.nio.file.Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(".vv"))
                        .count();
            }
            assertEquals(removed, archived,
                    "the audit trail records " + removed + " version(s) archived-then-deleted and cold storage "
                            + "holds " + archived + ": the prune is deleting without archiving, and auditing "
                            + "that it did not");
        }
    }

    /** With no directory configured the sink discards — the documented default, asserted so it stays a choice. */
    @Test
    void withNoArchiveDirectoryConfiguredAPruneStillRuns() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(
                config(null, Map.of("VELLUM_RETENTION_KEEP_VERSIONS", "1")))) {
            seedProject(node, "no-archive");
            assertEquals(JobStatus.COMPLETED,
                    node.admin().startCampaign(operator(node), "retention").status(),
                    "an unconfigured archive turned a prune into a failure; absent means discard, not break");
        }
    }

    /** Orphan GC is the second registered campaign, and reaches the same executor by its other entry point. */
    @Test
    void theOrphanGcCampaignReachesTheExecutor() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(config(null, Map.of()))) {
            seedProject(node, "gc-project");
            SessionId sid = operator(node);

            Job job = node.admin().startCampaign(sid, "orphan-gc");
            assertEquals(JobStatus.COMPLETED, job.status(), "campaign did not complete: " + job.detail());
            assertTrue(node.admin().recentAudit(sid, 100).stream()
                            .anyMatch(e -> "orphan-gc".equals(e.action())),
                    "the orphan-gc campaign completed without the executor collecting anything");
        }
    }

    /** An unknown campaign type is refused by name rather than silently doing nothing. */
    @Test
    void anUnknownCampaignTypeIsRefused() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(config(null, Map.of()))) {
            SessionId sid = operator(node);
            assertThrows(IllegalArgumentException.class, () -> node.admin().startCampaign(sid, "no-such-campaign"));
        }
    }

    // ---- PROD-18: the CLI runs ---------------------------------------------------------------------------

    /**
     * The CLI drives the booted node's own control surface from a stream of commands, which is what "CLI over the
     * admin API" means and what could not be done: {@code AdminCli} had no {@code main}, no run loop, and no
     * caller outside its own unit test.
     */
    @Test
    void theAdminConsoleRunsCommandsAgainstTheBootedNode() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(config(null, Map.of()))) {
            String script = String.join("\n", "login admin secret", "status", "campaigns", "quit") + "\n";
            ByteArrayOutputStream captured = new ByteArrayOutputStream();

            new AdminCli(node.admin(), node.sessions()).run(
                    new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8)),
                    new PrintStream(captured, true, StandardCharsets.UTF_8));

            String out = captured.toString(StandardCharsets.UTF_8);
            assertTrue(out.contains("logged in as admin"), out);
            assertTrue(out.contains("node: state="), "the console did not reach the control surface: " + out);
            assertTrue(out.contains("retention"), "the console did not see this node's campaigns: " + out);
        }
    }

    /**
     * The launcher starts the console when configured. The test above proves the CLI can drive a booted node;
     * this one proves the <em>server</em> starts it, which is a separate claim and the one PROD-18 makes. The
     * two were initially one test, and deleting the launcher's console wire left it green.
     */
    @Test
    void theLauncherStartsTheConsoleWhenConfigured() throws Exception {
        int before = consoleThreads();
        try (ServerLauncher.Node ignored = ServerLauncher.launch(
                config(null, Map.of("VELLUM_ADMIN_CONSOLE", "true")))) {
            assertTrue(consoleThreads() > before,
                    "no new " + ServerLauncher.ADMIN_CONSOLE_THREAD + " thread: vellum.admin.console=true did "
                            + "not start the operator console");
        }
    }

    /** ...and does not start it by default, or the key is not a choice. */
    @Test
    void theConsoleIsOffByDefault() throws Exception {
        int before = consoleThreads();
        try (ServerLauncher.Node ignored = ServerLauncher.launch(config(null, Map.of()))) {
            assertEquals(before, consoleThreads(), "the operator console started without being asked for");
        }
    }

    /**
     * Counts console threads rather than asking whether one exists. A console parked in a blocking read of
     * {@code System.in} does not wake when its node stops — stdin closes at process exit, not node shutdown —
     * so a previously-started console is still around when the next test runs, and an absolute check reads that
     * leftover as this launch's doing. The delta is the honest question: did *this* launch start one.
     */
    private static int consoleThreads() {
        return (int) Thread.getAllStackTraces().keySet().stream()
                .filter(t -> ServerLauncher.ADMIN_CONSOLE_THREAD.equals(t.getName()))
                .count();
    }

    /** Without a login the console refuses privileged commands — it adds no privilege of its own. */
    @Test
    void theConsoleAddsNoPrivilegeOfItsOwn() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(config(null, Map.of()))) {
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            new AdminCli(node.admin(), node.sessions()).run(
                    new ByteArrayInputStream("drain\nquit\n".getBytes(StandardCharsets.UTF_8)),
                    new PrintStream(captured, true, StandardCharsets.UTF_8));
            assertTrue(captured.toString(StandardCharsets.UTF_8).contains("not logged in"),
                    captured.toString(StandardCharsets.UTF_8));
        }
    }

    // ---- helpers -----------------------------------------------------------------------------------------

    /**
     * Six versions on the default branch: with {@code keep=1} a real pass audits {@code pruned=5} — measured,
     * from the falsification that made the sweep unconditional — so a pass that removes nothing and a pass that
     * removes everything it may are both visible in the one {@code retention-execute} detail.
     */
    private static void seedPrunableHistory(ServerLauncher.Node node, String projectId) {
        var client = repoClient(node);
        client.login("admin", "secret");
        InMemoryProject project = new InMemoryProject();
        ModelElementId book = ModelElementId.fromString("b0");
        project.addElement(ModelElement.create(book, "Book"));
        VersionId head = client.share(projectId, project, LOG);
        for (int i = 0; i < 5; i++) {
            head = client.commit(projectId, Branch.DEFAULT, head,
                    new ChangePackage(List.of(new AttributeOperation(book, "title", null, "v" + i)), LOG), LOG);
        }
    }

    /**
     * The detail of the first {@code retention-execute} that actually removed something, or {@code null} if none
     * appeared inside the window. Polled rather than slept-on: the positive use needs to wait for a scheduled
     * run whose latency it does not control, and the negative use needs a window long enough that a passing
     * result is not luck. Both are then one assertion on the same observable.
     */
    private static String awaitScheduledPrune(ServerLauncher.Node node, SessionId sid, long withinMillis)
            throws InterruptedException {
        long deadline = System.nanoTime() + withinMillis * 1_000_000L;
        do {
            var pruned = node.admin().recentAudit(sid, 200).stream()
                    .filter(e -> "retention-execute".equals(e.action()))
                    .map(AuditEvent::detail)
                    .filter(d -> d != null && d.contains("pruned=") && !d.contains("pruned=0"))
                    .findFirst();
            if (pruned.isPresent()) {
                return pruned.get();
            }
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        return null;
    }

    /** Shares a small project so the retention and GC campaigns have a real work-list. */
    private static void seedProject(ServerLauncher.Node node, String projectId) throws Exception {
        var client = repoClient(node);
        client.login("admin", "secret");
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("e1"), "Node"));
        client.share(projectId, project, LOG);
    }

    private static RepositoryHttpClient repoClient(ServerLauncher.Node node) {
        return new RepositoryHttpClient(
                java.net.URI.create("http://localhost:" + node.repositoryPort()),
                java.net.http.HttpClient.newHttpClient());
    }

    // ---- tags survive the node that took the call --------------------------------------------------------

    /**
     * A tag written through the repository port is still there after the node is replaced.
     *
     * <p>This is asserted end to end, through the same HTTP route {@code vellum tag} uses, because the defect
     * was never in the store — it was that {@code ServerLauncher} left {@code RepositoryService} on its in-heap
     * default while two javadocs said a deployment "swaps in a durable implementation" and none existed. A unit
     * test of {@code JdbcTagStore} passes whether or not anything installs it, which is exactly how the fleet
     * lock, the commit-token store and the tenant status all stayed node-local behind the same promise.
     */
    @Test
    void aTagSurvivesTheNodeThatTookTheCall() throws Exception {
        String url = "jdbc:h2:mem:wired-tags;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url);

        VersionId head;
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), ds)) {
            RepositoryHttpClient client = repoClient(node);
            client.login("admin", "secret");
            InMemoryProject project = new InMemoryProject();
            project.addElement(ModelElement.create(ModelElementId.fromString("b0"), "Book"));
            head = client.share("tagged", project, LOG);
            client.tag("tagged", head, "v1.0");
            assertEquals(Map.of("v1.0", head), client.tags("tagged"), "the tag is readable on the node that took it");
        }

        // A new node over the same database — the restart, and equally a second node in a fleet.
        try (ServerLauncher.Node restarted = ServerLauncher.launch(config(url, Map.of()), ds)) {
            RepositoryHttpClient client = repoClient(restarted);
            client.login("admin", "secret");
            assertEquals(Map.of("v1.0", head), client.tags("tagged"),
                    "the tag an author bound to a release is gone after a restart: RepositoryService is still on "
                            + "its in-heap default because nothing installed a durable TagStore");
        }
    }

    /**
     * A datasource whose first {@code n} acquisitions fail with an injected {@link SQLException}. The counter is
     * exposed so a test can assert the injector actually fired — a fault injector nobody checks is how a probe
     * comes back green having proved nothing.
     */
    private static final class FlakyDataSource implements DataSource {

        private final DataSource delegate;
        private final int failFirst;
        private final java.util.function.Function<String, SQLException> failure;
        private final AtomicInteger injected = new AtomicInteger();

        FlakyDataSource(DataSource delegate, int failFirst,
                        java.util.function.Function<String, SQLException> failure) {
            this.delegate = delegate;
            this.failFirst = failFirst;
            this.failure = failure;
        }

        int failuresInjected() {
            return injected.get();
        }

        @Override
        public Connection getConnection() throws SQLException {
            if (injected.get() < failFirst) {
                injected.incrementAndGet();
                throw failure.apply("injected database failure");
            }
            return delegate.getConnection();
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return delegate.getConnection(username, password);
        }

        @Override
        public PrintWriter getLogWriter() throws SQLException {
            return delegate.getLogWriter();
        }

        @Override
        public void setLogWriter(PrintWriter out) throws SQLException {
            delegate.setLogWriter(out);
        }

        @Override
        public void setLoginTimeout(int seconds) throws SQLException {
            delegate.setLoginTimeout(seconds);
        }

        @Override
        public int getLoginTimeout() throws SQLException {
            return delegate.getLoginTimeout();
        }

        @Override
        public Logger getParentLogger() {
            return Logger.getLogger(FlakyDataSource.class.getName());
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            return delegate.unwrap(iface);
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) throws SQLException {
            return delegate.isWrapperFor(iface);
        }
    }

    /**
     * Fails a <b>statement</b>, not a connection acquisition — the fault the datasource guard deliberately does
     * not cover, and therefore the only kind that can tell whether the keyring is guarded. Connections are handed
     * out normally and proxied; a {@code prepareStatement} whose SQL mentions {@code sqlContains} throws SQLSTATE
     * {@code 08006} while the injector is armed, which is a driver saying "the link went away mid-query".
     *
     * <p>{@link #arm} rather than a fail-first count, because the interesting window opens after boot: the
     * launcher reads the same table on an unguarded path while provisioning tenants, and a fault there would
     * decide the test before the code under test ran.
     */
    private static final class StatementFaultDataSource implements DataSource {

        private final DataSource delegate;
        private final String sqlContains;
        private final AtomicInteger remaining = new AtomicInteger();
        private final AtomicInteger injected = new AtomicInteger();

        StatementFaultDataSource(DataSource delegate, String sqlContains) {
            this.delegate = delegate;
            this.sqlContains = sqlContains;
        }

        /** Arms the injector to fail the next {@code count} matching statements. */
        void arm(int count) {
            remaining.set(count);
            injected.set(0);
        }

        int injected() {
            return injected.get();
        }

        @Override
        public Connection getConnection() throws SQLException {
            Connection real = delegate.getConnection();
            return (Connection) java.lang.reflect.Proxy.newProxyInstance(
                    Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                    (proxy, method, args) -> {
                        if ("prepareStatement".equals(method.getName()) && args != null && args.length > 0
                                && args[0] instanceof String sql && sql.contains(sqlContains)
                                && remaining.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
                            injected.incrementAndGet();
                            throw new SQLException("injected statement failure", "08006");
                        }
                        try {
                            return method.invoke(real, args);
                        } catch (java.lang.reflect.InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return delegate.getConnection(username, password);
        }

        @Override
        public PrintWriter getLogWriter() throws SQLException {
            return delegate.getLogWriter();
        }

        @Override
        public void setLogWriter(PrintWriter out) throws SQLException {
            delegate.setLogWriter(out);
        }

        @Override
        public void setLoginTimeout(int seconds) throws SQLException {
            delegate.setLoginTimeout(seconds);
        }

        @Override
        public int getLoginTimeout() throws SQLException {
            return delegate.getLoginTimeout();
        }

        @Override
        public Logger getParentLogger() {
            return Logger.getLogger(StatementFaultDataSource.class.getName());
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            return delegate.unwrap(iface);
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) throws SQLException {
            return delegate.isWrapperFor(iface);
        }
    }
}
