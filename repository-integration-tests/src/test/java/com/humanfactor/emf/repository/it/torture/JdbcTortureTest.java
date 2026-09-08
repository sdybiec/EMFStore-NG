package com.humanfactor.emf.repository.it.torture;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    /**
     * Anti-vacuity for the node-death axis: the nodes must actually stop, and only this tier can make them.
     *
     * <p>A death is armed for a seeded number of database statements; if the step then makes fewer, the node
     * survives and the step is an ordinary sync. A run where that happened every time would be green having
     * injected nothing — and so would a run on a substrate with no nodes to kill, which is every tier but this
     * one. The tally counts deaths that fired, so both mistakes fail here instead of passing quietly.
     */
    @Test
    void theFleetNodesActuallyDie() throws Exception {
        TortureHarness.Result result = JdbcTortureRunner.runScheduled(ScenarioSpec.defaults()
                .withClients(4).withRounds(12).withSyncProbability(0.8).withNodeDeathProbability(0.5).withSeed(7L));
        assertTrue(result.totalNodeDeaths() > 0,
                "no fleet node stopped, so this run exercised nothing a healthy fleet would not have; either the "
                        + "arming window (ClientActor.NODE_DEATH_WINDOW) has drifted past the number of statements "
                        + "a sync makes, or the substrate stopped reporting that it can kill nodes");
    }

    /**
     * The axis is off unless asked for, and off means the plan is the one it always was.
     *
     * <p>The same guard the power-cut axis carries, for the same reason: every crash seed whose failures are on
     * record was found against a particular plan, and a new draw taken unconditionally would silently replay a
     * different one.
     */
    @Test
    void theNodeDeathAxisIsOffUnlessAskedFor() {
        ScenarioSpec plain = ScenarioSpec.defaults().withClients(4).withRounds(12).withSyncProbability(0.8)
                .withSeed(7L);
        assertEquals(LogicalScheduler.plan(plain), LogicalScheduler.plan(plain.withNodeDeathProbability(0.0)),
                "P(node death) = 0 must consume no random numbers, or every existing fleet seed replays a "
                        + "different plan than the one its recorded failures were found on");
    }

    /**
     * Convergence across seeds while nodes stop mid-request and are restarted under their clients.
     *
     * <p>The whole exactly-once claim of the fleet is what this exercises. A client whose node stops does not know
     * whether its commit was taken, so it retries with the same batch and the same idempotency token through
     * whatever is now answering — and the {@link ConvergenceOracle} then grades what that produced: every replica
     * equal to head, head the serial replay of exactly what the server accepted, and the version chain
     * contiguous. An edit landing twice or a version orphaned into the chain fails there.
     */
    @Test
    void convergesWhileFleetNodesDieAndRestart() throws Exception {
        for (long seed : new long[] {1L, 7L, 42L, 99L, 2_024L}) {
            try {
                JdbcTortureRunner.runScheduled(ScenarioSpec.defaults().withClients(4).withRounds(12)
                        .withSyncProbability(0.8).withNodeDeathProbability(0.4).withSeed(seed));
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("fleet scenario with node deaths failed to converge for seed=" + seed,
                        failure);
            }
        }
    }

    /**
     * Every fault at once: cross-element integrity conflicts, a client losing power mid-write, and its server
     * stopping mid-request.
     *
     * <p>Worth running together rather than only separately, because the interesting states are the ones where
     * both ends are uncertain at the same time — a client recovering a pending batch it is not sure was committed,
     * against a node that may or may not have written it before it stopped.
     */
    @Test
    @EnabledIfSystemProperty(named = "vellum.torture", matches = "true")
    void convergesUnderEveryFaultAtOnce() throws Exception {
        for (long seed = 0; seed < 12; seed++) {
            JdbcTortureRunner.runScheduled(ScenarioSpec.defaults().withAdversarial(true)
                    .withClients(4).withRounds(20).withSyncProbability(0.6)
                    .withCrashProbability(0.25).withPowerCutProbability(0.7)
                    .withNodeDeathProbability(0.3).withSeed(seed));
        }
    }
}
