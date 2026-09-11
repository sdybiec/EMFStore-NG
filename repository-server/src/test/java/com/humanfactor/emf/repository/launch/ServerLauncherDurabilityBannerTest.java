package com.humanfactor.emf.repository.launch;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The startup banner's durability marker: that every node with a datastore states its power-loss posture, and
 * that the posture it states is the one it booted in.
 *
 * <h2>What this is guarding against</h2>
 * A node with {@code vellum.db.force-writes} off and a node with it on are indistinguishable — same throughput,
 * same API, same logs, same metrics — until a machine loses power. The banner is the only place a running node
 * says which of the two it is, so a marker that drifted from the truth would be worse than no marker: it would
 * be the operator's one source for a fact they cannot otherwise check, quietly wrong.
 *
 * <p>The stronger cases here are the ones that go through the real configuration path
 * ({@link ServerLauncher.Config#fromEnvironment(Map)} → {@code forceWritesIfRequested} → the real
 * {@code ServiceLoader} chain), because the posture is derived from the URL rewrite that path performs. A test
 * that only handed {@link ServerLauncher#durabilityPosture} two strings it made up would confirm the comparison
 * and nothing about whether a real forced node produces two strings that differ.
 *
 * @see StubForcingDurability for why the forcing provider under test here is a stand-in
 */
class ServerLauncherDurabilityBannerTest {

    private static ServerLauncher.Config config(Map<String, String> env) {
        return ServerLauncher.Config.fromEnvironment(env);
    }

    private static String banner(ServerLauncher.Config config, String configuredUrl) {
        return ServerLauncher.startupBanner(config, 8080, 8081, -1, configuredUrl);
    }

    /**
     * <b>The case the marker exists for.</b> A persistent node that is <em>not</em> power-loss durable says so.
     *
     * <p>This is the default posture of every file-backed deployment, and before the marker existed an operator
     * had to already know the setting existed in order to discover they did not have it.
     */
    @Test
    void aPersistentNodeWithoutForcedWritesSaysSo() {
        String url = "jdbc:h2:file:/var/lib/vellum/store;WRITE_DELAY=0";
        ServerLauncher.Config config = config(Map.of("VELLUM_DB_URL", url));

        assertTrue(banner(config, url).contains("[no forced writes]"),
                "a file-backed node printed no durability posture: " + banner(config, url));
    }

    /**
     * Forced writes, resolved through the real config path: the provider rewrites the URL and the banner reports
     * the rewrite.
     *
     * <p>Both halves of the wiring are live here — {@code forceWritesIfRequested} really consults the
     * {@code ServiceLoader} chain, and the {@code Config} the banner reads really carries the rewritten URL. The
     * assertion that the two URLs differ is not decoration: if a future change made the banner read the
     * effective URL for both arguments, every node would report {@code [no forced writes]} and this file's other
     * cases would all still pass.
     */
    @Test
    void forcedWritesAreReportedWhenTheProviderRewritesTheUrl() {
        String url = StubForcingDurability.PREFIX + "/var/lib/vellum/store";
        ServerLauncher.Config config = config(Map.of(
                "VELLUM_DB_URL", url,
                "VELLUM_DB_FORCE_WRITES", "true"));

        assertEquals(StubForcingDurability.FORCED_PREFIX + "/var/lib/vellum/store", config.jdbcUrl(),
                "the launcher did not route the URL through the provider, so the banner has nothing to read");
        assertTrue(banner(config, url).contains("[forced writes]"),
                "the node opened a rewritten URL and the banner did not say so: " + banner(config, url));
    }

    /**
     * An already-durable engine is reported as such, and the marker keeps the word that makes it honest.
     *
     * <p>{@code AlreadyDurableEngines} asserts what PostgreSQL does <em>in its default configuration</em>; it is
     * not a measurement of the running server, and a PostgreSQL with {@code synchronous_commit=off} looks
     * identical from a JDBC URL. A marker that dropped "by default" would turn an assumption into a claim.
     */
    @Test
    void anAlreadyDurableEngineIsReportedWithItsAssumptionIntact() {
        String url = "jdbc:postgresql://db:5432/vellum";

        for (Map<String, String> env : java.util.List.of(
                Map.of("VELLUM_DB_URL", url),
                Map.of("VELLUM_DB_URL", url, "VELLUM_DB_FORCE_WRITES", "true"))) {
            String line = banner(config(env), url);
            assertTrue(line.contains("[engine-durable by default]"),
                    "PostgreSQL reported the wrong posture with env " + env + ": " + line);
        }
    }

    /**
     * The setting is not what is reported — the outcome is.
     *
     * <p>Asking for forced writes on PostgreSQL is honoured by doing nothing, so the posture is the engine's,
     * not the operator's request. That is why {@link #anAlreadyDurableEngineIsReportedWithItsAssumptionIntact}
     * asserts the same marker with the flag on and off: a banner that echoed the flag would print
     * {@code [forced writes]} for a node on which nothing was forced.
     */
    @Test
    void requestingForcedWritesOnADurableEngineDoesNotClaimForcedWrites() {
        String url = "jdbc:postgresql://db:5432/vellum";
        ServerLauncher.Config config = config(Map.of(
                "VELLUM_DB_URL", url, "VELLUM_DB_FORCE_WRITES", "true"));

        assertEquals(url, config.jdbcUrl(), "an already-durable engine's URL must not be rewritten");
        assertFalse(banner(config, url).contains("[forced writes]"),
                "the banner claimed forced writes on an engine where nothing was forced: " + banner(config, url));
    }

    /**
     * An in-memory node carries no durability marker, because {@code standalone, in-memory} says more than one
     * could and {@code [no forced writes]} there would imply forcing was the missing piece.
     *
     * <p>This is what makes absence readable: a marker is present on every node that has a datastore and only
     * those, so no marker means "nothing to sync" rather than "not checked".
     */
    @Test
    void anInMemoryNodeCarriesNoDurabilityMarker() {
        String line = banner(config(Map.of()), null);

        assertTrue(line.contains("(standalone, in-memory)"), "unexpected banner shape: " + line);
        assertFalse(line.contains("forced writes"), "an in-memory node printed a durability posture: " + line);
        assertFalse(line.contains("durable"), "an in-memory node printed a durability posture: " + line);
    }

    /** The marker sits beside the ports' own postures, and the rest of the line is unchanged by it. */
    @Test
    void theMarkerFollowsTheBackendAndLeavesTheRestOfTheLineAlone() {
        String url = "jdbc:h2:file:/var/lib/vellum/store;WRITE_DELAY=0";
        ServerLauncher.Config config = config(Map.of("VELLUM_DB_URL", url, "VELLUM_DB_POOL_SIZE", "4"));
        assertEquals(4, config.jdbcPoolSize(), "the pool size did not come through, so this line is not the "
                + "banner a fleet node prints");

        assertTrue(banner(config, url).startsWith(
                        "Vellum node up — repository :8080 [plaintext], admin :8081 [plaintext] "
                                + "(fleet, shared database (pool 4)) [no forced writes]"),
                "the durability marker is not where the banner's format says it is: " + banner(config, url));
    }

    /**
     * The posture function itself, over the three inputs the launcher can hand it.
     *
     * <p>Kept beneath the config-path cases rather than instead of them: this asserts the comparison, and the
     * cases above assert that a real forced node produces inputs that differ.
     */
    @Test
    void thePostureIsDecidedByWhetherTheOpenedUrlDiffersFromTheConfiguredOne() {
        assertEquals("", ServerLauncher.durabilityPosture(null, null));
        assertEquals("", ServerLauncher.durabilityPosture("", ""));
        assertEquals(" [no forced writes]", ServerLauncher.durabilityPosture("jdbc:h2:file:/s", "jdbc:h2:file:/s"));
        assertEquals(" [forced writes]", ServerLauncher.durabilityPosture("jdbc:h2:file:/s", "jdbc:h2:file:x:/s"));
        assertEquals(" [engine-durable by default]",
                ServerLauncher.durabilityPosture("jdbc:postgresql://db/v", "jdbc:postgresql://db/v"));
        assertEquals(" [no forced writes]",
                ServerLauncher.durabilityPosture("jdbc:mysql://db/v", "jdbc:mysql://db/v"),
                "an engine nothing here has a fact about must not be claimed durable; [no forced writes] is a "
                        + "statement about Vellum and is true either way");
    }
}
