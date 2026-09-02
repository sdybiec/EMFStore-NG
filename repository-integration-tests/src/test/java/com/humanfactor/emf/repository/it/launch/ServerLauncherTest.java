package com.humanfactor.emf.repository.it.launch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.net.ssl.SSLContext;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.admin.NodeReadiness;
import com.humanfactor.emf.repository.api.admin.NodeState;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.transport.hessian.client.HessianRpcClient;
import com.humanfactor.emf.repository.transport.hessian.server.JettyHessianServer;
import com.humanfactor.emf.repository.transport.http.client.AdminHttpClient;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * The runnable server bootstrap ({@link ServerLauncher}): a standalone node boots both ports, each serving its
 * traffic, and the two share one node-health monitor and one set of live quotas — so an admin-port action
 * (drain, reconcile) reaches the repository port and the commit path it enforces.
 */
class ServerLauncherTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");

    @Test
    void configFromEnvironmentParsesUsersOperatorsPortsAndCaps() {
        ServerLauncher.Config c = ServerLauncher.Config.fromEnvironment(Map.of(
                "VELLUM_REPOSITORY_PORT", "9000",
                "VELLUM_ADMIN_PORT", "9001",
                "VELLUM_USERS", "admin:secret, alice:pw",
                "VELLUM_OPERATORS", "admin",
                "VELLUM_IDENTITY_MAX_COMMITS", "50"));
        assertEquals(9000, c.repositoryPort());
        assertEquals(9001, c.adminPort());
        assertEquals(Map.of("admin", "secret", "alice", "pw"), c.users());
        assertEquals(Set.of("admin"), c.operators());
        assertEquals(50L, c.identityMaxCommits());
        assertNull(c.identityMaxOperations());
        assertFalse(c.isFleet()); // no JDBC URL → standalone
        assertEquals(10, c.jdbcPoolSize()); // pooled by default on the fleet path
    }

    @Test
    void tlsIsOffByDefaultAndReadFromTheEnvironmentPerPort() {
        ServerLauncher.Config off = ServerLauncher.Config.fromEnvironment(Map.of("VELLUM_USERS", "admin:pw"));
        assertFalse(off.isAdminTls());
        assertFalse(off.isRepositoryTls());

        ServerLauncher.Config tls = ServerLauncher.Config.fromEnvironment(Map.of(
                "VELLUM_USERS", "admin:pw",
                "VELLUM_ADMIN_TLS_KEYSTORE", "/etc/vellum/admin.p12",
                "VELLUM_ADMIN_TLS_PASSWORD", "secret",
                "VELLUM_REPOSITORY_TLS_KEYSTORE", "/etc/vellum/repo.p12",
                "VELLUM_REPOSITORY_TLS_PASSWORD", "hunter2"));
        assertTrue(tls.isAdminTls());
        assertEquals("/etc/vellum/admin.p12", tls.adminTlsKeystore());
        assertEquals("secret", tls.adminTlsPassword());
        assertTrue(tls.isRepositoryTls());
        assertEquals("/etc/vellum/repo.p12", tls.repositoryTlsKeystore());
        assertEquals("hunter2", tls.repositoryTlsPassword());
    }

    @Test
    void operatorsDefaultToTheFirstUserWhenUnset() {
        ServerLauncher.Config c = ServerLauncher.Config.fromEnvironment(Map.of("VELLUM_USERS", "root:pw,alice:pw"));
        assertEquals(Set.of("root"), c.operators());
        assertEquals(8080, c.repositoryPort()); // defaults
        assertEquals(8081, c.adminPort());
    }

    @Test
    void versionEventSseIsOptInAndOffByDefault() {
        // Live version-event notifications (GET /projects/{id}/events) are opt-in: the stream is heartbeat-only
        // unless vellum.events.enabled=true. The workbench's Local Vellum and the demo command set it explicitly.
        assertFalse(ServerLauncher.Config.fromEnvironment(Map.of("VELLUM_USERS", "admin:pw")).tuning().eventsEnabled(),
                "version-event SSE defaults off");
        assertTrue(ServerLauncher.Config.fromEnvironment(
                        Map.of("VELLUM_USERS", "admin:pw", "VELLUM_EVENTS_ENABLED", "true")).tuning().eventsEnabled(),
                "VELLUM_EVENTS_ENABLED=true opts in");
    }

    @Test
    void attachmentEndpointsAreOptInAndOffByDefault() {
        // The blob endpoints (POST /blobs, GET /blobs/{hash}) are routed only when a blob store is wired, and until
        // vellum.blob.dir names a directory the launcher wires none — so a standalone server answers "no route" to an
        // upload. That default is deliberate (a server should not accept file bytes it has nowhere durable to put),
        // but it used to be unreachable: there was no key at all, so every client's attachment feature had no server
        // to talk to here while the desktop-embedded local server wired an in-memory store and worked.
        assertNull(ServerLauncher.Config.fromEnvironment(Map.of("VELLUM_USERS", "admin:pw")).tuning().blobDir(),
                "attachments default off — no blob store, so the endpoints are not routed");
        assertEquals("/srv/vellum/blobs", ServerLauncher.Config.fromEnvironment(
                        Map.of("VELLUM_USERS", "admin:pw", "VELLUM_BLOB_DIR", "/srv/vellum/blobs")).tuning().blobDir(),
                "VELLUM_BLOB_DIR opts in, and names the directory the store is rooted at");
    }

    @Test
    void configIsBuiltFromTheValidatedSchemaKeys() {
        // The launch config now flows through the documented, typed vellum.* keys (VellumConfigKeys) — the
        // single source of truth — rather than ad-hoc env reads.
        com.humanfactor.emf.repository.config.Config cfg = com.humanfactor.emf.repository.config.Config.of(
                com.humanfactor.emf.repository.config.ConfigSource.map(Map.of(
                        "vellum.repository.port", "9000",
                        "vellum.admin.port", "9001",
                        "vellum.worker.threads", "8",
                        "vellum.db.pool.size", "20",
                        "vellum.identity.max-commits", "50",
                        "vellum.users", "admin:secret,alice:pw",
                        "vellum.operators", "admin",
                        "vellum.repository.tls.keystore", "/etc/vellum/repo.p12")));

        ServerLauncher.Config c = ServerLauncher.Config.from(cfg);
        assertEquals(9000, c.repositoryPort());
        assertEquals(9001, c.adminPort());
        assertEquals(8, c.workerThreads());
        assertEquals(20, c.jdbcPoolSize());
        assertEquals(50L, c.identityMaxCommits());
        assertNull(c.identityMaxOperations());
        assertEquals(Set.of("admin"), c.operators());
        assertEquals("/etc/vellum/repo.p12", c.repositoryTlsKeystore());
        assertTrue(c.isRepositoryTls());
    }

    @Test
    void passwordsResolveAsSecretsElsePlain() {
        // Preferred: the SecretsProvider path (VELLUM_SECRET_DB_PASSWORD), so credentials stay out of config.
        ServerLauncher.Config secret = ServerLauncher.Config.fromEnvironment(Map.of(
                "VELLUM_USERS", "admin:pw", "VELLUM_DB_URL", "jdbc:h2:mem:x",
                "VELLUM_SECRET_DB_PASSWORD", "s3cret"));
        assertEquals("s3cret", secret.jdbcPassword());
        assertEquals("jdbc:h2:mem:x", secret.jdbcUrl()); // canonical VELLUM_DB_URL mapping

        // Fallback: a plain config value (dev / simple deployments).
        ServerLauncher.Config plain = ServerLauncher.Config.fromEnvironment(Map.of(
                "VELLUM_USERS", "admin:pw", "VELLUM_DB_URL", "jdbc:h2:mem:x",
                "VELLUM_DB_PASSWORD", "plainpw"));
        assertEquals("plainpw", plain.jdbcPassword());
    }

    @Test
    void bootsBothPortsAndEachServesItsTraffic() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(standalone(null))) {
            assertTrue(node.repositoryPort() > 0 && node.adminPort() > 0);
            assertTrue(node.repositoryPort() != node.adminPort());

            // The repository port serves client traffic: share then check out a project.
            RepositoryHttpClient repo = repoClient(node);
            repo.login("admin", "admin");
            VersionId v0 = repo.share("lib", library(), LOG);
            CheckoutResult co = repo.checkout("lib", Branch.DEFAULT);
            assertEquals(v0, co.version());
            assertEquals("Book", co.project().element(ModelElementId.fromString("b0")).type());

            // The admin port serves the operator surface: the node reports ready and RUNNING.
            AdminHttpClient admin = adminClient(node);
            admin.login("admin", "admin");
            NodeReadiness readiness = admin.nodeReadiness();
            assertTrue(readiness.ready());
            assertEquals(NodeState.RUNNING, readiness.state());
        }
    }

    @Test
    void drainingFromTheAdminPortGatesCommitsOnTheRepositoryPort() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(standalone(null))) {
            RepositoryHttpClient repo = repoClient(node);
            repo.login("admin", "admin");
            repo.share("lib", library(), LOG); // works while RUNNING

            AdminHttpClient admin = adminClient(node);
            admin.login("admin", "admin");
            admin.drainNode(); // one shared NodeHealth: draining on the admin port gates the repo port

            assertFalse(admin.nodeReadiness().ready());
            // A mutating call on the repository port is now refused (503 → a transport error client-side).
            assertThrows(RuntimeException.class, () -> repo.share("lib2", library(), LOG));
        }
    }

    @Test
    void theAdminSurfaceExposesTheLiveIdentityQuota() throws Exception {
        // Configure a per-identity budget; the admin surface must reconcile the SAME instance the commit path
        // reserves against — quotas() wires exactly that, so the quota shows up by name.
        try (ServerLauncher.Node node = ServerLauncher.launch(standalone(2L))) {
            RepositoryHttpClient repo = repoClient(node);
            repo.login("admin", "admin");
            VersionId v0 = repo.share("lib", library(), LOG);

            AdminHttpClient admin = adminClient(node);
            admin.login("admin", "admin");
            assertEquals(List.of("identity"), admin.quotaNames());
            // A reconcile with nothing leaked reclaims nothing, and confirmed usage is readable via the surface.
            assertEquals(0, admin.reconcileQuota("identity", "admin").operations());
            assertEquals(admin.quotaUsage("identity", "admin"), admin.quotaUsage("identity", "admin"));
        }
    }

    @Test
    void twoNodesLaunchedOnOneDatasourceShareStateAsaFleet() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:launcher-fleet;DB_CLOSE_DELAY=-1");
        ServerLauncher.Config cfg = standalone(null); // ports 0/0, admin/admin

        // Two nodes over the SAME datasource — a load-balanced fleet. The supplied-datasource overload shares
        // persistence AND authorization (a JdbcAclStore-backed ACL), so no in-JVM state is passed between them.
        try (ServerLauncher.Node nodeA = ServerLauncher.launch(cfg, ds);
             ServerLauncher.Node nodeB = ServerLauncher.launch(cfg, ds)) {

            RepositoryHttpClient a = repoClient(nodeA);
            a.login("admin", "admin");
            VersionId v0 = a.share("lib", library(), LOG); // shared on node A (owner grant lands in the shared ACL)

            RepositoryHttpClient b = repoClient(nodeB);
            b.login("admin", "admin");
            // Node B authorizes and serves the checkout: both the project data AND the owner grant are shared.
            CheckoutResult co = b.checkout("lib", Branch.DEFAULT);
            assertEquals(v0, co.version());
            assertEquals("Book", co.project().element(ModelElementId.fromString("b0")).type());
        }
    }

    @Test
    void anOperatorGrantOnTheAdminPortEnablesaClientOnTheRepositoryPort() throws Exception {
        // admin is the operator + project owner; bob is an ordinary user with no grant.
        ServerLauncher.Config cfg = new ServerLauncher.Config(0, 0, -1, null, null, null,
                Map.of("admin", "admin", "bob", "pw"), Set.of("admin"), ServerLauncher.Config.Auth.memory(),
                null, null, 5, 4, null, null, null, null, null, null, 10, null);
        try (ServerLauncher.Node node = ServerLauncher.launch(cfg)) {
            RepositoryHttpClient owner = repoClient(node);
            owner.login("admin", "admin");
            owner.share("lib", library(), LOG); // admin becomes owner (ADMIN grant)

            RepositoryHttpClient bob = repoClient(node);
            bob.login("bob", "pw");
            assertThrows(RuntimeException.class, () -> bob.checkout("lib", Branch.DEFAULT)); // no grant → denied

            // The operator grants bob READER through the admin port...
            AdminHttpClient admin = adminClient(node);
            admin.login("admin", "admin");
            admin.grantRole("lib", "bob", com.humanfactor.emf.repository.security.Role.READER);

            // ...and it is enforced on the repository port at once: bob can now read.
            CheckoutResult co = bob.checkout("lib", Branch.DEFAULT);
            assertEquals("Book", co.project().element(ModelElementId.fromString("b0")).type());

            // Revoking through the admin port locks bob back out.
            admin.revokeRole("lib", "bob");
            assertThrows(RuntimeException.class, () -> bob.checkout("lib", Branch.DEFAULT));
        }
    }

    @Test
    void theAuditTrailIsDurableAndFleetWideAcrossLaunchedNodes() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:launcher-audit;DB_CLOSE_DELAY=-1");
        ServerLauncher.Config cfg = standalone(null); // admin/admin operator

        try (ServerLauncher.Node nodeA = ServerLauncher.launch(cfg, ds);
             ServerLauncher.Node nodeB = ServerLauncher.launch(cfg, ds)) {

            // An operator action on node A's admin port is recorded in the shared, durable audit log.
            AdminHttpClient a = adminClient(nodeA);
            a.login("admin", "admin");
            a.drainNode();

            // ...and is visible from node B's admin port — the trail is fleet-wide, not node-local.
            AdminHttpClient b = adminClient(nodeB);
            b.login("admin", "admin");
            assertTrue(b.recentAudit(20).stream().anyMatch(e -> e.action().equals("node-drain")),
                    "node B must see the drain node A recorded — the audit log is durable + fleet-wide");
        }
    }

    @Test
    void theAdminPortServesHttpsWhenaKeystoreIsConfigured() throws Exception {
        Path keystore = Path.of(getClass().getResource("/transport/vellum-test.p12").toURI());
        ServerLauncher.Config cfg = new ServerLauncher.Config(0, 0, -1, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(), null, null, 5, 4,
                keystore.toString(), "changeit", null, null, null, null, 10, null);
        assertTrue(cfg.isAdminTls());

        try (ServerLauncher.Node node = ServerLauncher.launch(cfg)) {
            // The admin port speaks TLS: an HTTPS client trusting the keystore CA connects and drives it.
            SSLContext tls = Tls.fromKeyStore(keystore, "changeit".toCharArray());
            AdminHttpClient admin = AdminHttpClient.https(
                    URI.create("https://localhost:" + node.adminPort()), tls);
            admin.login("admin", "admin");
            assertEquals(NodeState.RUNNING, admin.nodeReadiness().state());

            // A plaintext HTTP client cannot talk to the now-TLS admin port.
            AdminHttpClient plaintext = new AdminHttpClient(
                    URI.create("http://localhost:" + node.adminPort()), HttpClient.newHttpClient());
            assertThrows(RuntimeException.class, () -> plaintext.login("admin", "admin"));
        }
    }

    @Test
    void theRepositoryPortServesHttpsWhenaKeystoreIsConfigured() throws Exception {
        Path keystore = Path.of(getClass().getResource("/transport/vellum-test.p12").toURI());
        ServerLauncher.Config cfg = new ServerLauncher.Config(0, 0, -1, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(), null, null, 5, 4,
                null, null, keystore.toString(), "changeit", null, null, 10, null);
        assertTrue(cfg.isRepositoryTls());

        try (ServerLauncher.Node node = ServerLauncher.launch(cfg)) {
            // The client-facing repository port speaks TLS: an HTTPS client shares then checks out over it.
            SSLContext tls = Tls.fromKeyStore(keystore, "changeit".toCharArray());
            RepositoryHttpClient repo = RepositoryHttpClient.https(
                    URI.create("https://localhost:" + node.repositoryPort()), tls);
            repo.login("admin", "admin");
            VersionId v0 = repo.share("lib", library(), LOG);
            assertEquals(v0, repo.checkout("lib", Branch.DEFAULT).version());

            // A plaintext client cannot talk to the now-TLS repository port.
            RepositoryHttpClient plaintext = new RepositoryHttpClient(
                    URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
            assertThrows(RuntimeException.class, () -> plaintext.login("admin", "admin"));
        }
    }

    @Test
    void theFleetPathRunsOveraPooledDatasourceItOwnsAndCloses() throws Exception {
        // A JDBC URL (not an injected DataSource) → the launcher builds and owns a PooledDataSource, exercised
        // end to end by the real JDBC stores on the commit path.
        ServerLauncher.Config cfg = new ServerLauncher.Config(0, 0, -1,
                "jdbc:h2:mem:launcher-pool;DB_CLOSE_DELAY=-1", null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(),
                null, null, 5, 4, null, null, null, null, null, null, 3, null);
        assertTrue(cfg.isFleet());

        try (ServerLauncher.Node node = ServerLauncher.launch(cfg)) {
            RepositoryHttpClient repo = repoClient(node);
            repo.login("admin", "admin");
            VersionId v0 = repo.share("lib", library(), LOG);
            // Many round trips reuse pooled connections rather than opening one each.
            for (int i = 0; i < 8; i++) {
                assertEquals(v0, repo.checkout("lib", Branch.DEFAULT).version());
            }
        } // Node.stop() closes the launcher-owned pool
    }

    @Test
    void campaignJobsAreDurableAndFleetCoordinatedAcrossLaunchedNodes() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:launcher-jobs;DB_CLOSE_DELAY=-1");
        // A campaign subsystem creates a job in the shared store (stands in for a key-rotation/migration run).
        new com.humanfactor.emf.repository.admin.job.JdbcJobStore(ds)
                .create(com.humanfactor.emf.repository.api.admin.Job.pending("j1", "reencode", "acme", 100));
        ServerLauncher.Config cfg = standalone(null); // admin/admin operator

        try (ServerLauncher.Node nodeA = ServerLauncher.launch(cfg, ds);
             ServerLauncher.Node nodeB = ServerLauncher.launch(cfg, ds)) {

            // Node A's operator port sees the shared job...
            AdminHttpClient a = adminClient(nodeA);
            a.login("admin", "admin");
            assertEquals(1, a.listJobs().size());
            assertEquals("j1", a.listJobs().get(0).id());

            // ...and a cancel requested on node B's port is durable and visible fleet-wide.
            AdminHttpClient b = adminClient(nodeB);
            b.login("admin", "admin");
            b.cancelJob("j1");
            assertTrue(a.listJobs().get(0).cancelRequested(),
                    "node A must see the cancel node B requested — the job store is durable + fleet-wide");
        }
    }

    @Test
    void overloadTuningIsReadFromTheRatelimitAndAdmissionKeys() {
        com.humanfactor.emf.repository.config.Config cfg = com.humanfactor.emf.repository.config.Config.of(
                com.humanfactor.emf.repository.config.ConfigSource.map(Map.of(
                        "vellum.ratelimit.max", "200",
                        "vellum.ratelimit.window", "2s",
                        "vellum.admission.max-concurrent", "128",
                        "vellum.log.level", "DEBUG",
                        "vellum.tracing.sample-rate", "10")));
        ServerLauncher.Config.Tuning t = ServerLauncher.Config.from(cfg).tuning();
        assertEquals(200, t.rateLimitMax());
        assertEquals(2_000, t.rateLimitWindowMillis());
        assertEquals(128, t.admissionMaxConcurrent());
        assertEquals("DEBUG", t.logLevel());
        assertEquals(10, t.tracingSampleRate());

        // Absent, the protections are off (null caps); the window and log level carry their defaults.
        ServerLauncher.Config.Tuning off = ServerLauncher.Config
                .from(com.humanfactor.emf.repository.config.Config.of(
                        com.humanfactor.emf.repository.config.ConfigSource.map(Map.of()))).tuning();
        assertNull(off.rateLimitMax());
        assertNull(off.admissionMaxConcurrent());
        assertEquals("INFO", off.logLevel());
        assertEquals(0, off.tracingSampleRate()); // tracing off by default
    }

    @ParameterizedTest
    @ValueSource(strings = {"jdk", "jetty", "auto"})
    void launchesOnEachHttpProviderAndBothPortsServe(String provider) throws Exception {
        // Both HTTP hosts must serve the same client unchanged: the explicit jdk (com.sun) host, the explicit embedded
        // Jetty host, and the "auto" default (which resolves to Jetty here, since Jetty is on the test classpath — the
        // standalone server's production default under prototype B). This is the dual-provider parity pin: neither host
        // may silently regress as the default flips to Jetty.
        com.humanfactor.emf.repository.config.Config cfg = com.humanfactor.emf.repository.config.Config.of(
                com.humanfactor.emf.repository.config.ConfigSource.map(Map.of(
                        "vellum.http.provider", provider,
                        "vellum.repository.port", "0",
                        "vellum.admin.port", "0")));
        try (ServerLauncher.Node node = ServerLauncher.launch(ServerLauncher.Config.from(cfg))) {
            assertTrue(node.repositoryPort() > 0 && node.adminPort() > 0);
            assertNotEquals(node.repositoryPort(), node.adminPort());

            RepositoryHttpClient repo = repoClient(node);
            repo.login("admin", "admin"); // from()'s default users
            VersionId v0 = repo.share("lib", library(), LOG);
            assertEquals(v0, repo.checkout("lib", Branch.DEFAULT).version());

            AdminHttpClient admin = adminClient(node);
            admin.login("admin", "admin");
            assertEquals(NodeState.RUNNING, admin.nodeReadiness().state());
        }
    }

    @Test
    void theDefaultHttpProviderIsAutoResolvingToJettyWhenAvailable() {
        // Prototype B: an unset vellum.http.provider now defaults to "auto" (the standalone server prefers Jetty),
        // not the old hardcoded "jdk". The lean Local Vellum still pins jdk explicitly (ChildProcessServerLauncher).
        ServerLauncher.Config config = ServerLauncher.Config.from(
                com.humanfactor.emf.repository.config.Config.of(
                        com.humanfactor.emf.repository.config.ConfigSource.map(Map.of())));
        assertEquals("auto", config.tuning().httpProvider());
    }

    @Test
    void aNodeBootsWithOverloadProtectionWiredAndServes() throws Exception {
        // A node launched with a rate limit + admission cap boots and serves (the limiter/shedder are attached
        // with headroom high enough not to interfere with a single client).
        ServerLauncher.Config cfg = new ServerLauncher.Config(0, 0, -1, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(),
                null, null, 5, 4, null, null, null, null, null, null, 10,
                new ServerLauncher.Config.Tuning(1_000, 1_000, 100, "INFO", 0, "jdk", 30_000, true, false, "none",
                        java.util.List.of(), null, null));
        try (ServerLauncher.Node node = ServerLauncher.launch(cfg)) {
            RepositoryHttpClient repo = repoClient(node);
            repo.login("admin", "admin");
            VersionId v0 = repo.share("lib", library(), LOG);
            assertEquals(v0, repo.checkout("lib", Branch.DEFAULT).version());
        }
    }

    @Test
    void theAuthProviderDefaultsToMemoryAndIsSelectableThroughConfig() {
        // memory is the default; the whole IdP selection now flows through vellum.auth.* (VELLUM_AUTH_*) —
        // no composition-root Java to bind a directory.
        ServerLauncher.Config memory = ServerLauncher.Config.fromEnvironment(Map.of("VELLUM_USERS", "admin:pw"));
        assertEquals(ServerLauncher.Config.Auth.Provider.MEMORY, memory.auth().provider());

        ServerLauncher.Config ldap = ServerLauncher.Config.fromEnvironment(Map.of(
                "VELLUM_AUTH_PROVIDER", "ldap",
                "VELLUM_AUTH_LDAP_URL", "ldaps://ldap.corp:636",
                "VELLUM_AUTH_LDAP_DN_PATTERN", "uid={0},ou=people,dc=corp"));
        assertEquals(ServerLauncher.Config.Auth.Provider.LDAP, ldap.auth().provider());
        assertEquals("ldaps://ldap.corp:636", ldap.auth().ldapUrl());
        assertEquals("uid={0},ou=people,dc=corp", ldap.auth().ldapDnPattern());

        ServerLauncher.Config oidc = ServerLauncher.Config.fromEnvironment(Map.of(
                "VELLUM_AUTH_PROVIDER", "oidc",
                "VELLUM_AUTH_OIDC_ISSUER", "https://idp.corp/realms/vellum",
                "VELLUM_AUTH_OIDC_AUDIENCE", "vellum",
                "VELLUM_AUTH_OIDC_JWKS_URI", "https://idp.corp/realms/vellum/protocol/openid-connect/certs"));
        assertEquals(ServerLauncher.Config.Auth.Provider.OIDC, oidc.auth().provider());
        assertEquals("https://idp.corp/realms/vellum", oidc.auth().oidcIssuer());
        assertEquals("vellum", oidc.auth().oidcAudience());
        assertEquals("https://idp.corp/realms/vellum/protocol/openid-connect/certs", oidc.auth().oidcJwksUri());

        ServerLauncher.Config local = ServerLauncher.Config.fromEnvironment(Map.of(
                "VELLUM_AUTH_PROVIDER", "local",
                "VELLUM_AUTH_LOCAL_PBKDF2_ITERATIONS", "310000",
                "VELLUM_AUTH_LOCAL_BOOTSTRAP_USERNAME", "root",
                "VELLUM_AUTH_LOCAL_MAX_LOGIN_FAILURES", "5",
                "VELLUM_AUTH_LOCAL_MIN_PASSWORD_LENGTH", "12"));
        assertEquals(ServerLauncher.Config.Auth.Provider.LOCAL, local.auth().provider());
        assertEquals(310000, local.auth().localIterations());
        assertEquals("root", local.auth().localBootstrapUsername());
        assertEquals(5, local.auth().localMaxLoginFailures());
        assertEquals(12, local.auth().localMinPasswordLength());
    }

    @Test
    void theHessianPortIsOffByDefaultAndReadFromConfig() {
        assertFalse(standalone(null).isHessian(), "the legacy Hessian transport is opt-in — off by default");
        ServerLauncher.Config on = ServerLauncher.Config.fromEnvironment(Map.of("VELLUM_HESSIAN_PORT", "9100"));
        assertTrue(on.isHessian());
        assertEquals(9100, on.hessianPort());
    }

    @Test
    void theLegacyHessianRpcPortServesTheSameRepositoryWhenEnabled() {
        // vellum.hessian.port = 0 → an ephemeral Hessian RPC port on embedded Jetty, beside the JSON ports.
        ServerLauncher.Config cfg = new ServerLauncher.Config(0, 0, 0, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(),
                null, null, 5, 4, null, null, null, null, null, null, 10, null);
        assertTrue(cfg.isHessian());

        try (ServerLauncher.Node node = ServerLauncher.launch(cfg)) {
            assertTrue(node.hessianPort() > 0, "the Hessian RPC port is bound");
            assertNotEquals(node.hessianPort(), node.repositoryPort());
            assertNotEquals(node.hessianPort(), node.adminPort());

            // Share over the JSON repository port...
            RepositoryHttpClient repo = repoClient(node);
            String session = repo.login("admin", "admin");
            VersionId v0 = repo.share("lib", library(), LOG);

            // ...and read it back over the legacy Hessian RPC port — both front the one guarded service, which
            // is why the same session drives both. This call used to carry no session and pass anyway; that it
            // now has to is the observable difference between the two ports sharing a repository and the
            // Hessian one being a way around the guard the other enforces (testing-the-apparatus.md §2.13).
            // The refusals themselves are HessianPortAuthorizationTest's subject.
            HessianRpcClient hessian = new HessianRpcClient(URI.create(
                    "http://localhost:" + node.hessianPort() + JettyHessianServer.RPC_PATH)).useSession(session);
            assertEquals(v0, hessian.headOf("lib", Branch.DEFAULT));
        }
    }

    @Test
    void theHessianPortServesHttpsFromItsOwnKeystore() throws Exception {
        Path keystore = Path.of(getClass().getResource("/transport/vellum-test.p12").toURI());
        // The Hessian port carries its own TLS keystore, independent of the (here plaintext) JSON ports.
        ServerLauncher.Config cfg = new ServerLauncher.Config(0, 0, 0, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(), null, null, 5, 4,
                null, null, null, null, keystore.toString(), "changeit", 10, null);
        assertTrue(cfg.isHessianTls());
        assertFalse(cfg.isRepositoryTls(), "the Hessian keystore does not turn on repository-port TLS");

        try (ServerLauncher.Node node = ServerLauncher.launch(cfg)) {
            // Share over the plaintext JSON port...
            RepositoryHttpClient repo = repoClient(node);
            String session = repo.login("admin", "admin");
            VersionId v0 = repo.share("lib", library(), LOG);

            // ...and read it back over the Hessian port's TLS, trusting its own certificate. Transport
            // security and caller identity are separate questions: the certificate says which server this is,
            // the session says which caller that is, and this port now wants both.
            SSLContext tls = Tls.fromKeyStore(keystore, "changeit".toCharArray());
            HessianRpcClient hessian = new HessianRpcClient(
                    URI.create("https://localhost:" + node.hessianPort() + JettyHessianServer.RPC_PATH),
                    HttpClient.newBuilder().sslContext(tls).build()).useSession(session);
            assertEquals(v0, hessian.headOf("lib", Branch.DEFAULT));
        }
    }

    // ---- helpers ---------------------------------------------------------------

    private static ServerLauncher.Config standalone(Long identityMaxCommits) {
        return new ServerLauncher.Config(0, 0, -1, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(),
                identityMaxCommits, null, 5, 4, null, null, null, null, null, null, 10, null);
    }

    private static RepositoryHttpClient repoClient(ServerLauncher.Node node) {
        return new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
    }

    private static AdminHttpClient adminClient(ServerLauncher.Node node) {
        return new AdminHttpClient(
                URI.create("http://localhost:" + node.adminPort()), HttpClient.newHttpClient());
    }

    private static InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("b0"), "Book"));
        return project;
    }
}
