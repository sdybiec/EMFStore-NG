package com.humanfactor.emf.repository.launch;

import com.humanfactor.emf.repository.admin.AdminControlApi;
import com.humanfactor.emf.repository.admin.event.AdminEventBus;
import com.humanfactor.emf.repository.admin.health.HealthProbe;
import com.humanfactor.emf.repository.admin.audit.AuditLog;
import com.humanfactor.emf.repository.admin.event.InMemoryAdminEventBus;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.admin.job.InMemoryJobStore;
import com.humanfactor.emf.repository.admin.event.JdbcAdminEventBus;
import com.humanfactor.emf.repository.admin.audit.JdbcAuditLog;
import com.humanfactor.emf.repository.admin.job.JdbcJobStore;
import com.humanfactor.emf.repository.admin.job.JobStore;
import com.humanfactor.emf.repository.admin.health.NodeHealth;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.AclStore;
import com.humanfactor.emf.repository.security.AuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAclStore;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.JdbcAclStore;
import com.humanfactor.emf.repository.security.JdbcSessionStore;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.snapshot.ConfigurableSnapshotPolicy;
import com.humanfactor.emf.repository.server.quota.InMemoryIdentityQuota;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.snapshot.InMemorySnapshotPolicy;
import com.humanfactor.emf.repository.server.commit.JdbcCommitCoordinator;
import com.humanfactor.emf.repository.server.quota.JdbcIdentityQuota;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.snapshot.JdbcSnapshotPolicy;
import com.humanfactor.emf.repository.server.quota.IdentityQuota;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.StoreBackup;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.transport.http.AdminHttpServer;
import com.humanfactor.emf.repository.transport.http.RepositoryHttpServer;
import com.humanfactor.emf.repository.transport.Tls;

import javax.net.ssl.SSLContext;
import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The runnable server bootstrap (spec §3.2, §14.7): assembles one Vellum node and boots its <b>two</b> HTTP
 * ports — the client-facing repository transport and the internal operator admin surface — from a single
 * {@link Config}. It is the composition root the individual pieces (persistence, sessions, quotas, health,
 * event bus) were built to plug into; wiring them here once means the admin surface reconciles the very quota
 * instances the commit path enforces (via {@link SecuredRepositoryService#quotas()}), and node drain triggered
 * from the admin port gates commits on the repository port through one shared {@link NodeHealth}.
 *
 * <p><b>Durability follows the datasource.</b> With {@link Config#jdbcUrl a JDBC URL} the node is a member of a
 * horizontally-scaled fleet — persistence, sessions, the identity budget, the snapshot-interval overrides, and
 * the admin event bus all live in the shared database, so many launched nodes behind a load balancer share one
 * consistent state. Without one it is a single, non-durable in-memory node (development / demo). Everything
 * else is identical.
 *
 * <p>Run it: {@code java com.humanfactor.emf.repository.launch.ServerLauncher}, configured by environment
 * variables (see {@link Config#fromEnvironment()}). {@link #launch(Config)} returns a live {@link Node} for
 * embedding and tests; {@code main} adds a shutdown hook and blocks until the process is signalled.
 */
public final class ServerLauncher {

    private ServerLauncher() {
    }

    /**
     * One node's launch configuration. {@code jdbcUrl} null/blank selects the in-memory single-node build;
     * otherwise its driver must be on the classpath. {@code users} is the authentication seam (username →
     * password) — a real deployment swaps the {@link InMemoryAuthenticationStrategy} for its identity provider;
     * {@code operators} names the usernames granted the server-operator role. A null quota cap leaves that
     * dimension uncapped; both null ⇒ the identity quota is off. Each {@code *TlsKeystore} (a PKCS#12 path)
     * turns its port to HTTPS; null/blank leaves that port plaintext (loopback / development only). The two
     * ports take independent keystores — the repository port often faces clients with a public certificate
     * while the admin port uses an internal CA.
     */
    public record Config(
            int repositoryPort,
            int adminPort,
            String jdbcUrl,
            String jdbcUser,
            String jdbcPassword,
            Map<String, String> users,
            Set<String> operators,
            Long identityMaxCommits,
            Long identityMaxOperations,
            int snapshotInterval,
            int workerThreads,
            String adminTlsKeystore,
            String adminTlsPassword,
            String repositoryTlsKeystore,
            String repositoryTlsPassword,
            int jdbcPoolSize) {

        public Config {
            if (repositoryPort < 0 || adminPort < 0) {
                throw new IllegalArgumentException("ports must be >= 0 (0 selects an ephemeral port)");
            }
            if (repositoryPort != 0 && repositoryPort == adminPort) {
                throw new IllegalArgumentException("repository and admin ports must differ: " + repositoryPort);
            }
            if (users == null || users.isEmpty()) {
                throw new IllegalArgumentException("at least one user must be configured");
            }
            if (snapshotInterval < 1) {
                throw new IllegalArgumentException("snapshotInterval must be >= 1: " + snapshotInterval);
            }
            if (workerThreads < 1) {
                throw new IllegalArgumentException("workerThreads must be >= 1: " + workerThreads);
            }
            if (jdbcPoolSize < 0) {
                throw new IllegalArgumentException("jdbcPoolSize must be >= 0 (0 disables pooling): " + jdbcPoolSize);
            }
            users = Map.copyOf(users);
            operators = Set.copyOf(operators == null ? Set.of() : operators);
        }

        /** True when this node joins a shared-database fleet rather than running standalone in memory. */
        public boolean isFleet() {
            return jdbcUrl != null && !jdbcUrl.isBlank();
        }

        /** True when the admin port is configured for HTTPS (a keystore is set). */
        public boolean isAdminTls() {
            return adminTlsKeystore != null && !adminTlsKeystore.isBlank();
        }

        /** True when the repository (client-facing) port is configured for HTTPS (a keystore is set). */
        public boolean isRepositoryTls() {
            return repositoryTlsKeystore != null && !repositoryTlsKeystore.isBlank();
        }

        /**
         * Reads a {@link Config} from environment variables, with development defaults:
         * <ul>
         *   <li>{@code VELLUM_REPOSITORY_PORT} (default 8080), {@code VELLUM_ADMIN_PORT} (default 8081)</li>
         *   <li>{@code VELLUM_JDBC_URL} / {@code VELLUM_JDBC_USER} / {@code VELLUM_JDBC_PASSWORD} — omit for in-memory</li>
         *   <li>{@code VELLUM_USERS} = {@code "admin:secret,alice:pw"} (default {@code "admin:admin"})</li>
         *   <li>{@code VELLUM_OPERATORS} = {@code "admin,ops"} (default: the first user)</li>
         *   <li>{@code VELLUM_IDENTITY_MAX_COMMITS} / {@code VELLUM_IDENTITY_MAX_OPERATIONS} — omit for off</li>
         *   <li>{@code VELLUM_SNAPSHOT_INTERVAL} (default 5), {@code VELLUM_WORKER_THREADS} (default 16)</li>
         *   <li>{@code VELLUM_ADMIN_TLS_KEYSTORE} / {@code VELLUM_ADMIN_TLS_PASSWORD} — a PKCS#12 keystore to
         *       serve the admin port over HTTPS; omit for plaintext (loopback / development only)</li>
         *   <li>{@code VELLUM_REPOSITORY_TLS_KEYSTORE} / {@code VELLUM_REPOSITORY_TLS_PASSWORD} — the same for
         *       the client-facing repository port</li>
         *   <li>{@code VELLUM_JDBC_POOL_SIZE} (default 10) — max pooled connections on the fleet path; 0 opens
         *       a fresh connection per operation (unpooled)</li>
         * </ul>
         */
        public static Config fromEnvironment() {
            return fromEnvironment(System.getenv());
        }

        /** As {@link #fromEnvironment()} but reading from an explicit map — the testable core. */
        public static Config fromEnvironment(Map<String, String> env) {
            Map<String, String> users = parseUsers(env.getOrDefault("VELLUM_USERS", "admin:admin"));
            String operatorsRaw = env.get("VELLUM_OPERATORS");
            Set<String> operators = operatorsRaw == null || operatorsRaw.isBlank()
                    ? Set.of(users.keySet().iterator().next())
                    : Set.of(operatorsRaw.split("\\s*,\\s*"));
            return new Config(
                    intEnv(env, "VELLUM_REPOSITORY_PORT", 8080),
                    intEnv(env, "VELLUM_ADMIN_PORT", 8081),
                    env.get("VELLUM_JDBC_URL"),
                    env.get("VELLUM_JDBC_USER"),
                    env.get("VELLUM_JDBC_PASSWORD"),
                    users,
                    operators,
                    longEnv(env, "VELLUM_IDENTITY_MAX_COMMITS"),
                    longEnv(env, "VELLUM_IDENTITY_MAX_OPERATIONS"),
                    intEnv(env, "VELLUM_SNAPSHOT_INTERVAL", 5),
                    intEnv(env, "VELLUM_WORKER_THREADS", 16),
                    env.get("VELLUM_ADMIN_TLS_KEYSTORE"),
                    env.get("VELLUM_ADMIN_TLS_PASSWORD"),
                    env.get("VELLUM_REPOSITORY_TLS_KEYSTORE"),
                    env.get("VELLUM_REPOSITORY_TLS_PASSWORD"),
                    intEnv(env, "VELLUM_JDBC_POOL_SIZE", 10));
        }

        private static Map<String, String> parseUsers(String raw) {
            Map<String, String> users = new LinkedHashMap<>();
            for (String pair : raw.split("\\s*,\\s*")) {
                if (pair.isBlank()) {
                    continue;
                }
                int colon = pair.indexOf(':');
                if (colon < 0) {
                    throw new IllegalArgumentException("VELLUM_USERS entry must be user:password: " + pair);
                }
                users.put(pair.substring(0, colon), pair.substring(colon + 1));
            }
            return users;
        }

        private static int intEnv(Map<String, String> env, String key, int fallback) {
            String v = env.get(key);
            return v == null || v.isBlank() ? fallback : Integer.parseInt(v.trim());
        }

        private static Long longEnv(Map<String, String> env, String key) {
            String v = env.get(key);
            return v == null || v.isBlank() ? null : Long.parseLong(v.trim());
        }
    }

    /**
     * A live two-port node. {@link #stop()} drains and shuts down both ports and releases the shared
     * resources; {@link #awaitShutdown()} blocks the caller until then. Implements {@link AutoCloseable} so it
     * can be used in a try-with-resources block (tests do this).
     */
    public static final class Node implements AutoCloseable {

        private final RepositoryHttpServer repository;
        private final AdminHttpServer admin;
        private final List<Runnable> closers;
        private final Object shutdown = new Object();
        private volatile boolean stopped;

        private Node(RepositoryHttpServer repository, AdminHttpServer admin, List<Runnable> closers) {
            this.repository = repository;
            this.admin = admin;
            this.closers = closers;
        }

        /** The bound repository (client-facing) port — the real port even when {@code 0} was requested. */
        public int repositoryPort() {
            return repository.port();
        }

        /** The bound admin (operator) port. */
        public int adminPort() {
            return admin.port();
        }

        /** Stops both ports and releases shared resources; idempotent. */
        public void stop() {
            synchronized (shutdown) {
                if (stopped) {
                    return;
                }
                stopped = true;
                admin.stop();          // stop the control surface first
                repository.stop();     // then drain and stop client traffic
                for (Runnable closer : closers) {
                    try {
                        closer.run();
                    } catch (RuntimeException ignored) {
                        // best-effort resource release; keep releasing the rest
                    }
                }
                shutdown.notifyAll();
            }
        }

        /** Blocks until {@link #stop()} is called (e.g. by the shutdown hook). */
        public void awaitShutdown() throws InterruptedException {
            synchronized (shutdown) {
                while (!stopped) {
                    shutdown.wait();
                }
            }
        }

        @Override
        public void close() {
            stop();
        }
    }

    /**
     * Assembles and starts a node from {@code config}, returning the live two-port {@link Node}. When the
     * config names a JDBC URL the node is a fleet member over a {@link PooledDataSource} (a bounded connection
     * pool of {@code jdbcPoolSize}, or an unpooled {@link DriverManagerDataSource} when the size is 0);
     * otherwise it runs standalone in memory. The launcher owns and closes this datasource on {@link Node#stop()}.
     */
    public static Node launch(Config config) {
        DataSource ds = config.isFleet() ? buildDataSource(config) : null;
        return launchWith(config, ds, ds != null); // the launcher owns the datasource it built
    }

    /**
     * Assembles and starts a node against a caller-supplied {@code dataSource} — the embedding path a real
     * deployment uses to hand in its own pooled datasource (HikariCP, the app server's pool) instead of the
     * launcher's built-in {@link PooledDataSource}. A non-null datasource makes the node a fleet member
     * regardless of {@code config.jdbcUrl}; a null one runs it standalone in memory. Authorization follows the
     * datasource too: a fleet gets a {@link JdbcAclStore}-backed ACL (shared across nodes), a standalone node
     * the in-memory ACL. The caller owns the datasource's lifecycle — {@link Node#stop()} does not close it.
     */
    public static Node launch(Config config, DataSource ds) {
        return launchWith(config, ds, false); // the caller owns the datasource
    }

    private static Node launchWith(Config config, DataSource ds, boolean ownsDataSource) {
        // One ACL store, shared by the enforcing authorization strategy and the operator ACL-admin surface —
        // durable/fleet-wide over a datasource, node-local in memory otherwise.
        AclStore aclStore = ds != null ? new JdbcAclStore(ds) : new InMemoryAclStore();
        return launch(config, ds, new AclAuthorizationStrategy(aclStore), aclStore, ownsDataSource);
    }

    /**
     * As {@link #launch(Config, DataSource)} but with a caller-supplied {@link AuthorizationStrategy} — for a
     * deployment whose authorization lives in its own system (an external policy service, LDAP groups) rather
     * than the repository database. The datasource-driven overload already shares the ACL fleet-wide via
     * {@link JdbcAclStore}; use this only to override that with a different authorization backend. The built-in
     * ACL-admin surface is off in this mode (the deployment administers its own authorization).
     */
    public static Node launch(Config config, DataSource ds, AuthorizationStrategy authorization) {
        return launch(config, ds, authorization, null, false);
    }

    private static Node launch(Config config, DataSource ds, AuthorizationStrategy authorization, AclStore aclStore,
                               boolean ownsDataSource) {
        List<Runnable> closers = new ArrayList<>();
        if (ownsDataSource && ds instanceof AutoCloseable closeable) {
            closers.add(() -> closeQuietly(closeable)); // the launcher built the pool; close it on shutdown
        }

        // Authentication seam + sessions (shared in the DB for a fleet, so a login works on any node).
        InMemoryAuthenticationStrategy auth = new InMemoryAuthenticationStrategy();
        config.users().forEach(auth::addUser);
        SessionManager sessions = ds != null
                ? new SessionManager(auth, new JdbcSessionStore(ds))
                : new SessionManager(auth);

        // Persistence + the snapshot policy the versioning engine consults (durable overrides for a fleet).
        PersistenceProvider provider = ds != null
                ? new JdbcPersistenceProvider(ds)
                : new InMemoryPersistenceProvider();
        ConfigurableSnapshotPolicy snapshots = ds != null
                ? new JdbcSnapshotPolicy(ds, config.snapshotInterval())
                : new InMemorySnapshotPolicy(config.snapshotInterval());
        RepositoryService repositoryService = new RepositoryService(new VersioningEngine(provider, snapshots));
        if (ds != null) {
            repositoryService.withCommitCoordinator(new JdbcCommitCoordinator(ds)); // fleet-safe commit ordering
        }

        // The secured service, with an optional identity budget (shared fleet-wide when backed by the DB).
        SecuredRepositoryService secured =
                new SecuredRepositoryService(repositoryService, sessions, authorization);
        if (config.identityMaxCommits() != null || config.identityMaxOperations() != null) {
            secured.withIdentityQuota(identityQuota(ds, config));
        }

        // One shared health monitor: the admin port's drain flips readiness and gates commits on the repo port.
        NodeHealth health = new NodeHealth().addReadinessProbe(HealthProbe.of("store", provider::projectIds));

        // The real-time admin event bus (fleet-wide over the DB, else per-node).
        AdminEventBus events;
        if (ds != null) {
            JdbcAdminEventBus jdbcBus = new JdbcAdminEventBus(ds);
            closers.add(jdbcBus::close); // stops its tail poller on shutdown
            events = jdbcBus;
        } else {
            events = new InMemoryAdminEventBus();
        }

        // The admin-action audit trail: durable + fleet-wide over the DB, else this node's memory.
        AuditLog audit = ds != null ? new JdbcAuditLog(ds) : new InMemoryAuditLog();

        // Campaign jobs: durable + fleet-coordinated over the DB (a job survives restart and only one node
        // runs it), else this node's memory.
        JobStore jobs = ds != null ? new JdbcJobStore(ds) : new InMemoryJobStore();

        // The operator control surface, wired from the SAME live pieces the commit path uses.
        AdminControlApi adminApi = new AdminControlApi(sessions, config.operators(), audit)
                .withHealth(health)
                .withJobs(jobs)
                .withSnapshotPolicy(snapshots)
                .withQuotas(secured.quotas())
                .withBackup(new StoreBackup(new BinaryVersionCodec()), provider)
                .withEventBus(events);
        if (aclStore != null) {
            adminApi.withAcl(aclStore); // the SAME ACL the authorization strategy enforces
        }

        // Boot both ports. Each serves HTTPS when its keystore is configured (the production posture — neither
        // client traffic nor the operator control surface should travel in the clear), plaintext otherwise.
        RepositoryHttpServer repository = (config.isRepositoryTls()
                ? new RepositoryHttpServer(secured, sessions, config.repositoryPort(),
                        tls(config.repositoryTlsKeystore(), config.repositoryTlsPassword()))
                : new RepositoryHttpServer(secured, sessions, config.repositoryPort()))
                        .withHealth(health)
                        .withWorkerThreads(config.workerThreads());
        AdminHttpServer admin = config.isAdminTls()
                ? new AdminHttpServer(adminApi, sessions, config.adminPort(),
                        tls(config.adminTlsKeystore(), config.adminTlsPassword()))
                : new AdminHttpServer(adminApi, sessions, config.adminPort());
        admin.withEvents(events);

        admin.start();
        repository.start();
        return new Node(repository, admin, closers);
    }

    /** How long a borrow blocks for a pooled connection before failing when all are checked out. */
    private static final long POOL_BORROW_TIMEOUT_MILLIS = 10_000;

    /** The launcher's default fleet datasource: a bounded {@link PooledDataSource}, or unpooled at size 0. */
    private static DataSource buildDataSource(Config config) {
        DriverManagerDataSource physical =
                new DriverManagerDataSource(config.jdbcUrl(), config.jdbcUser(), config.jdbcPassword());
        return config.jdbcPoolSize() > 0
                ? new PooledDataSource(physical, config.jdbcPoolSize(), POOL_BORROW_TIMEOUT_MILLIS)
                : physical;
    }

    private static void closeQuietly(AutoCloseable closeable) {
        try {
            closeable.close();
        } catch (Exception ignored) {
            // best-effort resource release on shutdown
        }
    }

    private static SSLContext tls(String keystore, String password) {
        return Tls.fromKeyStore(Path.of(keystore), (password == null ? "" : password).toCharArray());
    }

    private static IdentityQuota identityQuota(DataSource ds, Config config) {
        long maxCommits = config.identityMaxCommits() == null
                ? JdbcIdentityQuota.UNLIMITED : config.identityMaxCommits();
        long maxOperations = config.identityMaxOperations() == null
                ? JdbcIdentityQuota.UNLIMITED : config.identityMaxOperations();
        return ds != null
                ? new JdbcIdentityQuota(ds, maxCommits, maxOperations)
                : new InMemoryIdentityQuota(maxCommits, maxOperations);
    }

    public static void main(String[] args) throws InterruptedException {
        Config config = Config.fromEnvironment();
        Node node = launch(config);
        Runtime.getRuntime().addShutdownHook(new Thread(node::stop, "vellum-shutdown"));
        String backend = config.isFleet()
                ? "fleet, shared database" + (config.jdbcPoolSize() > 0
                        ? " (pool " + config.jdbcPoolSize() + ")" : " (unpooled)")
                : "standalone, in-memory";
        System.out.printf("Vellum node up — repository :%d %s, admin :%d %s (%s)%n",
                node.repositoryPort(), config.isRepositoryTls() ? "[TLS]" : "[plaintext]",
                node.adminPort(), config.isAdminTls() ? "[TLS]" : "[plaintext]",
                backend);
        System.out.println("Press Ctrl-C to stop.");
        node.awaitShutdown();
    }
}
