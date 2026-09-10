package com.humanfactor.emf.repository.it.launch;

import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.server.JdbcAclStore;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The spec §13.3 performance slice reaches {@code /metrics} with real numbers.</b>
 *
 * <p>{@code PerformanceMetrics} carries the four signals an operator tunes on: replay depth (snapshot
 * spacing), commits vs stale-base rejections (optimistic contention), sync-lock grant/reject/hold/stale-break,
 * and the snapshot-cache hit ratio. Every recording call site existed and was correct —
 * {@code VersioningEngine.recordResolveReplayDepth}, {@code RepositoryService.recordCommit}, the four in
 * {@code LockManager} — each guarded by {@code if (metrics != null)}. <b>No production code constructed a
 * {@code PerformanceMetrics}</b>, so the guard was always false and the counters existed only in unit tests.
 *
 * <p>That shape is worth naming. The instrumentation was not missing, not wrong, and not untested; it was
 * <em>switched off by a null</em> nobody set, and a null-guarded recorder is silent in exactly the way a
 * working one is. A test that constructs the metrics object and calls the recorder passes either way — which
 * is why these tests scrape the live endpoint of a booted node instead.
 *
 * <p><b>Presence is not enough, so these assert on values.</b> A scrape that renders
 * {@code vellum_lock_acquires_rejected_total 0} is what a correctly-wired quiet server and a completely
 * unwired one both produce. Every assertion here therefore drives the behaviour first and demands the counter
 * moved: a dashboard showing zero rejections must mean "no contention", never "not measured".
 */
class PerformanceMetricsWiringTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");
    private static final ModelElementId BOOK = ModelElementId.fromString("b0");

    private static ServerLauncher.Config config(String jdbcUrl, Map<String, String> extra) {
        Map<String, String> env = new LinkedHashMap<>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0",
                "VELLUM_USERS", "admin:secret,bob:secret",
                "VELLUM_OPERATORS", "admin",
                "VELLUM_DB_URL", jdbcUrl));
        env.putAll(extra);
        return ServerLauncher.Config.fromEnvironment(env);
    }

    private static JdbcDataSource datasource(String url) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url);
        return ds;
    }

    private static RepositoryHttpClient client(ServerLauncher.Node node, String user) {
        RepositoryHttpClient c = new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
        c.login(user, "secret");
        return c;
    }

    /** Commits and stale-base rejections both reach the scrape, and both move. */
    @Test
    void commitAndContentionCountersReachTheScrape() throws Exception {
        String url = "jdbc:h2:mem:perfmetrics-commit;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), datasource(url))) {
            RepositoryHttpClient c = client(node, "admin");
            VersionId head = seed(c, "tuned");
            // Two commits, so the assertion is that the counter INCREMENTS rather than merely that it is
            // non-zero. (A share is not an optimistic commit and does not count -- checked, not assumed.)
            VersionId first = c.commit("tuned", Branch.DEFAULT, head, retitle("v1"), LOG);
            assertNotNull(c.commit("tuned", Branch.DEFAULT, first, retitle("v2"), LOG));

            // A third commit against the now-stale original base is the contention signal.
            assertThrows(RuntimeException.class,
                    () -> c.commit("tuned", Branch.DEFAULT, head, retitle("v3"), LOG));

            String scrape = scrape(node);
            assertTrue(metric(scrape, "vellum_commits_total") >= 2,
                    "vellum_commits_total is " + metric(scrape, "vellum_commits_total")
                            + " after two successful commits: RepositoryService holds a PerformanceMetrics "
                            + "that nothing exports, or none at all");
            assertTrue(metric(scrape, "vellum_commit_stale_base_rejections_total") >= 1,
                    "a commit was rejected for a stale base and the counter stayed at "
                            + metric(scrape, "vellum_commit_stale_base_rejections_total")
                            + ": the optimistic-contention signal is not recorded, so a fleet colliding on one "
                            + "branch head looks identical to an idle one");
        }
    }

    /** Replay depth reaches the scrape — the signal that sizes the snapshot interval. */
    @Test
    void replayDepthReachesTheScrape() throws Exception {
        String url = "jdbc:h2:mem:perfmetrics-replay;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(
                config(url, Map.of("VELLUM_SNAPSHOT_INTERVAL", "1000")), datasource(url))) {
            RepositoryHttpClient c = client(node, "admin");
            VersionId head = seed(c, "deep");
            for (int i = 0; i < 6; i++) {
                head = c.commit("deep", Branch.DEFAULT, head, retitle("v" + i), LOG);
            }
            assertNotNull(c.checkout("deep", Branch.DEFAULT));

            String scrape = scrape(node);
            assertTrue(scrape.contains("vellum_resolve_replay_depth"),
                    "the replay-depth histogram is absent from /metrics entirely");
            assertTrue(metric(scrape, "vellum_resolve_replay_depth_peak") > 0,
                    "peak replay depth is " + metric(scrape, "vellum_resolve_replay_depth_peak")
                            + " after resolving a six-deep history with snapshots effectively off: the engine "
                            + "is not recording replay cost, so the snapshot-interval tuning signal is flat");
        }
    }

    /**
     * The sync-lock counters, which reach {@code PerformanceMetrics} only <em>transitively</em>:
     * {@code RepositoryService.withMetrics} passes the same instance down to its {@code LockManager}. Wiring
     * the service and forgetting that hand-off leaves lock contention unmeasured while everything else works.
     */
    @Test
    void lockGrantAndRejectCountersReachTheScrape() throws Exception {
        String url = "jdbc:h2:mem:perfmetrics-locks;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), ds)) {
            RepositoryHttpClient a = client(node, "admin");
            RepositoryHttpClient b = client(node, "bob");
            seed(a, "contended");
            new JdbcAclStore(ds).put("contended", "bob", Role.WRITER);

            assertNotNull(a.acquireLock("contended", "admin"));
            assertThrows(RuntimeException.class, () -> b.acquireLock("contended", "bob"));

            String scrape = scrape(node);
            assertTrue(metric(scrape, "vellum_lock_acquires_granted_total") >= 1,
                    "a lock was granted and vellum_lock_acquires_granted_total is "
                            + metric(scrape, "vellum_lock_acquires_granted_total"));
            assertTrue(metric(scrape, "vellum_lock_acquires_rejected_total") >= 1,
                    "a lock acquire was refused and vellum_lock_acquires_rejected_total is "
                            + metric(scrape, "vellum_lock_acquires_rejected_total")
                            + ": RepositoryService.withMetrics is not handing its instance to the LockManager, "
                            + "so lock contention reads as zero forever");
        }
    }

    /**
     * A commit refused because another client holds the lock reaches the scrape.
     *
     * <h2>Why this counter had to exist before anything else could be built on it</h2>
     * A locked-path commit is refused for one of three reasons, and only the stale-base one had a meter — the
     * other two were a WARN line. That is backwards: a stale base under a lock is the <em>rarest</em> of the
     * three, while "someone committed without taking the lock" and "my own lease expired mid-sync" are the two
     * that bite in production, and an operator could not graph either.
     *
     * <p>Driven here the first way: {@code bob} holds the lock and {@code admin} commits without taking it, which
     * is legal — a lock is honoured while held but never required — and is exactly the optimistic-meets-locked
     * collision the counter is meant to surface.
     */
    @Test
    void aCommitRefusedByAnothersLockReachesTheScrape() throws Exception {
        String url = "jdbc:h2:mem:perfmetrics-locked-commit;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), ds)) {
            RepositoryHttpClient admin = client(node, "admin");
            RepositoryHttpClient bob = client(node, "bob");
            VersionId base = seed(admin, "held");
            new JdbcAclStore(ds).put("held", "bob", Role.WRITER);

            bob.acquireLock("held", "bob");
            ChangePackage cp = new ChangePackage(
                    List.of(new AttributeOperation(BOOK, "title", null, "while-locked")), LOG);
            assertThrows(CommitRejectedException.class,
                    () -> admin.commit("held", Branch.DEFAULT, base, cp, LOG),
                    "a commit while another client holds the lock must be refused, or this test is measuring "
                            + "nothing");

            String scrape = scrape(node);
            assertTrue(metric(scrape, "vellum_commit_locked_rejections_total") >= 1,
                    "a commit was refused by another client's lock and vellum_commit_locked_rejections_total is "
                            + metric(scrape, "vellum_commit_locked_rejections_total")
                            + ": the refusal is still only a log line, so the locked-path rejection an operator "
                            + "most needs to see stays invisible");
        }
    }

    /** The snapshot-cache gauges reach the scrape, with a hit ratio that has actually seen traffic. */
    @Test
    void snapshotCacheGaugesReachTheScrape() throws Exception {
        String url = "jdbc:h2:mem:perfmetrics-cache;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), datasource(url))) {
            RepositoryHttpClient c = client(node, "admin");
            VersionId head = seed(c, "cachey");
            c.commit("cachey", Branch.DEFAULT, head, retitle("v1"), LOG);
            for (int i = 0; i < 4; i++) {
                assertNotNull(c.checkout("cachey", Branch.DEFAULT));
            }

            String scrape = scrape(node);
            assertTrue(metric(scrape, "vellum_snapshot_cache_hits_total") > 0,
                    "vellum_snapshot_cache_hits_total is "
                            + metric(scrape, "vellum_snapshot_cache_hits_total")
                            + " after four identical reads: the live cache is not attached to the metrics as a "
                            + "stats source, so the hit ratio that sizes the byte budget is unavailable");
            assertTrue(scrape.contains("vellum_snapshot_cache_hit_ratio"),
                    "the hit-ratio gauge is absent from the scrape");
        }
    }

    /** With the cache off, its gauges are absent rather than reported as a flat zero ratio. */
    @Test
    void withTheCacheOffItsGaugesAreAbsentNotZero() throws Exception {
        String url = "jdbc:h2:mem:perfmetrics-nocache;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(
                config(url, Map.of("VELLUM_CACHE_ENABLED", "false")), datasource(url))) {
            RepositoryHttpClient c = client(node, "admin");
            seed(c, "nocache");
            assertNotNull(c.checkout("nocache", Branch.DEFAULT));

            String scrape = scrape(node);
            assertTrue(scrape.contains("vellum_commits_total"), "the rest of the §13.3 slice should still export");
            assertEquals(false, scrape.contains("vellum_snapshot_cache_hit_ratio"),
                    "a node with no cache reports a snapshot-cache hit ratio, which reads as a cache "
                            + "performing badly rather than as a cache that is not there");
        }
    }

    // ---- helpers -----------------------------------------------------------------------------------------

    private static String scrape(ServerLauncher.Node node) throws Exception {
        HttpResponse<String> resp = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(
                        "http://localhost:" + node.repositoryPort() + "/metrics")).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, resp.statusCode(), "the /metrics scrape did not answer 200");
        return resp.body();
    }

    /** The value of a Prometheus sample line, or -1 when the series is absent from the scrape. */
    private static double metric(String scrape, String name) {
        Matcher m = Pattern.compile("^" + Pattern.quote(name) + "(?:\\{[^}]*\\})?\\s+([0-9.eE+-]+)$",
                Pattern.MULTILINE).matcher(scrape);
        return m.find() ? Double.parseDouble(m.group(1)) : -1;
    }

    private static VersionId seed(RepositoryHttpClient c, String projectId) {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(BOOK, "Book"));
        return c.share(projectId, project, LOG);
    }

    private static ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(BOOK, "title", null, title)), LOG);
    }
}
