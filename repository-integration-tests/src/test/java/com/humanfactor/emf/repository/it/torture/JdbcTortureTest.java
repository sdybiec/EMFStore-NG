package com.humanfactor.emf.repository.it.torture;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * The <b>JDBC fleet</b> tier ({@code docs/design/offline-torture-test-harness.md} §"Option 1 — the substrate",
 * Tier&nbsp;D): the same full-catalog actors and the same scenario {@link TierATortureTest} runs against one in-process
 * server, now spread across a fleet of separate {@link com.humanfactor.emf.repository.server.RepositoryService} nodes
 * over one shared H2 datastore, coordinated only through the database ({@link JdbcTortureRunner}). Convergence is still
 * graded by the {@link ConvergenceOracle} — so a cross-node commit-ordering, exactly-once, or lock-coordination bug
 * that a single-JVM tier cannot see surfaces here as a divergence or a rejected-but-lost commit.
 *
 * <p>The deterministic single-threaded run across the fleet is fast and stable, so it stays in the normal suite; the
 * real-thread contention run (concurrent commits from different nodes racing the JDBC coordinator and lock store) is
 * the slowest tier, so its multi-seed / adversarial / soak cases are gated by {@code -Dvellum.torture=true}.
 */
class JdbcTortureTest {

    @Test
    void convergesAcrossTheFleet() throws Exception {
        // Deterministic: every actor commits every round, but pinned to different fleet nodes, so each commit crosses
        // a node boundary and the JDBC coordinator. The whole fleet must still drain to one head.
        TortureHarness.Result result =
                JdbcTortureRunner.runScheduled(ScenarioSpec.defaults().withClients(4).withRounds(8).withSyncProbability(1.0).withSeed(42L));
        assertTrue(result.totalCommits() > 0, "the fleet scenario should have produced commits");
    }

    @Test
    void convergesUnderCrossNodeContention() throws Exception {
        // Modest real-thread contention across the fleet in the normal suite: concurrent commits from different nodes
        // race the shared coordinator, and every replica must still converge.
        TortureHarness.Result result =
                JdbcTortureRunner.runContended(ScenarioSpec.defaults().withClients(4).withRounds(8).withSyncProbability(1.0).withSeed(42L));
        assertTrue(result.totalCommits() > 0, "the contended fleet scenario should have produced commits");
        assertTrue(result.totalRebases() > 0, "concurrent cross-node commits on one base should force at least one rebase");
    }

    @Test
    @EnabledIfSystemProperty(named = "vellum.torture", matches = "true")
    void convergesUnderCrossNodeContentionAcrossSeeds() throws Exception {
        for (long seed : new long[] {1L, 7L, 42L, 99L, 2_024L}) {
            try {
                JdbcTortureRunner.runContended(ScenarioSpec.defaults().withClients(4).withRounds(12).withSyncProbability(0.8).withSeed(seed));
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("fleet scenario failed to converge for seed=" + seed, failure);
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "vellum.torture", matches = "true")
    void convergesUnderAdversarialCrossNodeContention() throws Exception {
        // Cross-element integrity conflicts (delete-vs-reference, double-delete) reconciled while commits race across
        // nodes: the merge must still land a referentially-consistent, unique-reference head (asserted in the oracle).
        for (long seed : new long[] {1L, 42L, 314_159L}) {
            try {
                JdbcTortureRunner.runContended(ScenarioSpec.defaults().withAdversarial(true)
                        .withClients(5).withRounds(12).withSyncProbability(0.7).withSeed(seed));
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("adversarial fleet scenario failed to converge for seed=" + seed, failure);
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "vellum.torture", matches = "true")
    void fleetSoak() throws Exception {
        for (long seed = 0; seed < 15; seed++) {
            JdbcTortureRunner.runContended(ScenarioSpec.defaults().withClients(6).withRounds(20).withSyncProbability(0.8).withSeed(seed));
        }
    }
}
