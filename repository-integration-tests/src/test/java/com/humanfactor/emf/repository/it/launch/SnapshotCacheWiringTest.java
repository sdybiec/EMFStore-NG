package com.humanfactor.emf.repository.it.launch;

import com.humanfactor.emf.repository.api.admin.JobStatus;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.config.ConfigException;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The snapshot-cache tier, which four documented config keys configured and nothing built.</b>
 *
 * <p>{@code CachingProviderFactory} reads {@code vellum.cache.enabled}, {@code .budget},
 * {@code .disabled-tenants} and {@code .reuse-profiler.sample-rate}; all four are in the schema, defaulted, and
 * documented in {@code docs/config-reference.md} as live settings. The launcher never constructed the factory,
 * so setting any of them did nothing at all. The only thing in production that mentioned the class was a
 * <em>javadoc comment</em> in {@code SecuredRepositoryService} — and a comment is not a caller, which is the
 * rule the reachability guard already enforces elsewhere.
 *
 * <p>The factory's own javadoc carried the wiring as a worked code sample. That is the same shape
 * {@code docs/schema-migrations.md} had before PROD-02 was wired: a sample showing exactly what to call, and
 * nobody calling it. <b>A code sample is evidence that someone knew what the wiring should be, not evidence
 * that it exists.</b>
 */
class SnapshotCacheWiringTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");
    private static final ModelElementId BOOK = ModelElementId.fromString("b0");

    /**
     * <b>The fourth key, which this class named in its own javadoc and then did not test.</b>
     *
     * <p>The class opens by saying {@code CachingProviderFactory} reads four keys that "configured and nothing
     * built" — {@code .enabled}, {@code .budget}, {@code .disabled-tenants} and
     * {@code .reuse-profiler.sample-rate} — and its other tests cover three of them. The fourth has unit
     * coverage at both ends and none in the middle: {@code CachingProviderFactoryTest} proves the factory
     * builds a profiler when the rate is non-zero, {@code PerformanceMetricsTest} proves the metrics export one
     * when handed it, and **nothing proved the launcher hands it over**.
     *
     * <p>Delete {@code ServerLauncher}'s {@code if (cache.profiler() != null)
     * performanceMetrics.trackReuseDistance(...)} and both unit tests stay green while an operator who sets the
     * key collects nothing. That is the same shape as the crypto-shred wire recorded two entries ago: two
     * correct controls and an untested composition between them.
     *
     * <p>The two halves here are a pair on purpose. Presence alone would pass if the histogram were exported
     * unconditionally, so the control is a node at the default rate of 0, where the family must be <b>absent</b>
     * — which is also the assertion that would notice the key being ignored in the other direction.
     */
    @Test
    void theReuseProfilerKeyReachesTheMetrics() throws Exception {
        String sampled = "jdbc:h2:mem:reuse-on;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(
                config(sampled, Map.of("VELLUM_CACHE_REUSE_PROFILER_SAMPLE_RATE", "1")), datasource(sampled))) {
            RepositoryHttpClient c = client(node);
            VersionId head = seed(c, "profiled");
            c.commit("profiled", Branch.DEFAULT, head, retitle("v1"), LOG);
            for (int i = 0; i < 4; i++) {
                c.checkout("profiled", Branch.DEFAULT);
            }

            String metrics = scrape(node);
            assertTrue(metrics.contains("vellum_snapshot_cache_reuse_distance_bytes"),
                    "vellum.cache.reuse-profiler.sample-rate is set and the reuse-distance histogram is not in "
                            + "the scrape. The factory builds the profiler and the cache feeds it on every "
                            + "access, so the missing link is the launcher handing it to PerformanceMetrics -- "
                            + "an operator who turns this diagnostic on collects nothing and nothing says so.\n"
                            + metrics);
        }

        String off = "jdbc:h2:mem:reuse-off;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(config(off, Map.of()), datasource(off))) {
            RepositoryHttpClient c = client(node);
            VersionId head = seed(c, "unprofiled");
            c.commit("unprofiled", Branch.DEFAULT, head, retitle("v1"), LOG);
            c.checkout("unprofiled", Branch.DEFAULT);

            assertFalse(scrape(node).contains("vellum_snapshot_cache_reuse_distance_bytes"),
                    "the default sample rate is 0 and the histogram is exported anyway, so its presence above "
                            + "says nothing about the key -- the assertion would pass on a node that ignored "
                            + "the setting entirely");
        }
    }

    /** The Prometheus scrape, which the repository port serves unauthenticated. */
    private static String scrape(ServerLauncher.Node node) throws Exception {
        java.net.http.HttpResponse<String> resp = java.net.http.HttpClient.newHttpClient().send(
                java.net.http.HttpRequest.newBuilder(
                        java.net.URI.create("http://localhost:" + node.repositoryPort() + "/metrics")).GET().build(),
                java.net.http.HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(200, resp.statusCode(), "the /metrics scrape did not answer 200");
        return resp.body();
    }

    private static ServerLauncher.Config config(String jdbcUrl, Map<String, String> extra) {
        Map<String, String> env = new LinkedHashMap<>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0",
                "VELLUM_USERS", "admin:secret",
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

    private static RepositoryHttpClient client(ServerLauncher.Node node) {
        RepositoryHttpClient c = new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
        c.login("admin", "secret");
        return c;
    }

    /**
     * <b>A malformed cache setting fails the boot.</b> This is the assertion that the key is <em>read</em> on
     * the boot path, which is the whole of what "the config is wired" means — and it is exactly what an
     * unwired factory cannot do: a key nothing reads accepts any value, including nonsense, in silence.
     *
     * <p>PROD-06's first acceptance bullet is "typed fail-fast accessors". That was true of {@code Config} in
     * isolation and false of this key in a running server, because fail-fast requires someone to ask.
     */
    @Test
    void aMalformedCacheBudgetIsRefusedRatherThanIgnored() {
        assertThrows(ConfigException.class,
                () -> config("jdbc:h2:mem:cache-badbudget;DB_CLOSE_DELAY=-1",
                        Map.of("VELLUM_CACHE_BUDGET", "not-a-size")),
                "a nonsense cache budget was accepted, so nothing on the boot path reads the key and setting "
                        + "it to a sensible value would be equally inert");
    }

    /** The control: a well-formed budget boots and serves, so the test above is about the value, not the key. */
    @Test
    void aWellFormedCacheBudgetBoots() throws Exception {
        String url = "jdbc:h2:mem:cache-goodbudget;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(
                config(url, Map.of("VELLUM_CACHE_BUDGET", "8MB")), datasource(url))) {
            RepositoryHttpClient c = client(node);
            seed(c, "sized");
            assertNotNull(c.checkout("sized", Branch.DEFAULT),
                    "a valid cache budget was parsed but the node cannot serve a read through the cache");
        }
    }

    /** Turning the cache off boots and still serves reads — the flag is honoured, not merely parsed. */
    @Test
    void theCacheCanBeTurnedOffAndReadsStillWork() throws Exception {
        String url = "jdbc:h2:mem:cache-off;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(
                config(url, Map.of("VELLUM_CACHE_ENABLED", "false")), datasource(url))) {
            RepositoryHttpClient c = client(node);
            seed(c, "uncached");
            assertNotNull(c.checkout("uncached", Branch.DEFAULT));
        }
    }

    /**
     * <b>The cache is actually in the read path.</b> Repeated reads of the same version must register hits on
     * the live cache.
     *
     * <p>This test exists because the first version of this class did not have it, and the falsification came
     * back <b>green</b>: every other test here — the config parse, the reads, even the prune interaction —
     * passed with the cache assembly bypassed entirely. A cache is transparent by construction, so correct
     * behaviour is exactly what you observe whether or not it is installed. <b>Proving a transparent component
     * is installed needs an observable the component itself produces</b>; for a cache that is its hit counter,
     * which is why {@code Node.cacheStats()} exists.
     */
    @Test
    void repeatedReadsRegisterCacheHits() throws Exception {
        String url = "jdbc:h2:mem:cache-hits;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), datasource(url))) {
            RepositoryHttpClient c = client(node);
            VersionId head = seed(c, "cached");
            VersionId next = c.commit("cached", Branch.DEFAULT, head, retitle("v1"), LOG);

            assertNotNull(node.cacheStats(), "no snapshot cache on a node with the cache enabled by default");
            for (int i = 0; i < 4; i++) {
                assertEquals(next, c.checkout("cached", Branch.DEFAULT).version());
            }

            assertTrue(node.cacheStats().hits() > 0,
                    "four identical reads produced no cache hit, so the snapshot cache is not in the read "
                            + "path — reads go straight to the store and the vellum.cache.* keys configure "
                            + "an object nothing consults. Saw hits=" + node.cacheStats().hits()
                            + " misses=" + node.cacheStats().misses());
        }
    }

    /** The control: with the cache off there is no cache to report on, rather than an idle one. */
    @Test
    void withTheCacheOffThereIsNoCacheToReportOn() throws Exception {
        String url = "jdbc:h2:mem:cache-off-stats;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(
                config(url, Map.of("VELLUM_CACHE_ENABLED", "false")), datasource(url))) {
            RepositoryHttpClient c = client(node);
            VersionId head = seed(c, "uncached2");
            c.commit("uncached2", Branch.DEFAULT, head, retitle("v1"), LOG);
            c.checkout("uncached2", Branch.DEFAULT);
            assertNull(node.cacheStats(),
                    "the node reports cache statistics with vellum.cache.enabled=false, so the flag is parsed "
                            + "and then ignored");
        }
    }

    /** ...and with it on, reads still agree with what was committed — the cache must not change answers. */
    @Test
    void withTheCacheOnReadsStillReturnWhatWasCommitted() throws Exception {
        String url = "jdbc:h2:mem:cache-on;DB_CLOSE_DELAY=-1";
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), datasource(url))) {
            RepositoryHttpClient c = client(node);
            VersionId head = seed(c, "cached");
            VersionId next = c.commit("cached", Branch.DEFAULT, head, retitle("v1"), LOG);
            assertEquals(next, c.checkout("cached", Branch.DEFAULT).version());
            assertNotNull(c.checkoutVersion("cached", head), "an older version became unreadable");
        }
    }

    /**
     * <b>A prune must not leave the cache serving what the store no longer has.</b>
     *
     * <p>This is the defect that appears the moment the cache is wired at all, and it is a correctness bug
     * rather than a stale-performance one: retention removes versions through the {@code PersistenceProvider}
     * it was handed, and reads come through whatever the engine was handed. Hand retention the raw store while
     * the engine reads through the cache and a pruned version stays readable indefinitely — deleted from the
     * database, still served to clients, and invisible to any test that does not prune and read in the same run.
     *
     * <p>The launcher therefore hands the <em>cached</em> provider to everything downstream. Nothing else in
     * the suite covers this: the cache had no caller before, so the interaction could not previously exist.
     */
    @Test
    void aPrunedVersionIsNotStillServedFromTheCache() throws Exception {
        String url = "jdbc:h2:mem:cache-prune;DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);
        try (ServerLauncher.Node node = ServerLauncher.launch(
                config(url, Map.of("VELLUM_RETENTION_KEEP_VERSIONS", "1")), ds)) {
            RepositoryHttpClient c = client(node);
            VersionId head = seed(c, "prunable");
            VersionId oldest = head;
            for (int i = 0; i < 5; i++) {
                head = c.commit("prunable", Branch.DEFAULT, head, retitle("v" + i), LOG);
            }

            // Warm the cache on the version about to be pruned, so a stale hit is possible if one can happen.
            assertNotNull(c.checkoutVersion("prunable", oldest), "the version to be pruned is not readable yet");

            SessionId sid = node.sessions().login(new Credentials("admin", "secret")).id();
            assertEquals(JobStatus.COMPLETED, node.admin().startCampaign(sid, "retention").status());

            assertThrows(RuntimeException.class, () -> c.checkoutVersion("prunable", oldest),
                    "a version the retention pass deleted is still being served: retention pruned through a "
                            + "different provider than reads come from, so the cache is handing out rows that "
                            + "are gone from the database");
        }
    }

    private static VersionId seed(RepositoryHttpClient c, String projectId) {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(BOOK, "Book"));
        return c.share(projectId, project, LOG);
    }

    private static ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(BOOK, "title", null, title)), LOG);
    }

    /** An unconfigured node caches, which is what the config reference documents as the default. */
    @Test
    void theCacheDefaultsToOn() {
        assertTrue(ServerLauncher.Config.fromEnvironment(Map.of(
                        "VELLUM_REPOSITORY_PORT", "0", "VELLUM_ADMIN_PORT", "0", "VELLUM_USERS", "admin:secret"))
                .tuning().operations().caching().enabled(),
                "the snapshot cache is off by default, which is not what the config reference documents");
    }
}
