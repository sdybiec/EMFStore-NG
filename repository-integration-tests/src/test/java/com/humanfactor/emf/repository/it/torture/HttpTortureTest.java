package com.humanfactor.emf.repository.it.torture;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * The <b>HTTP substrate</b> tier ({@code docs/design/offline-torture-test-harness.md} §"Option 1 — the substrate",
 * Tier&nbsp;C): the same full-catalog actors and the same {@link LogicalScheduler} plan {@link TierATortureTest} runs
 * in-process, but every checkout/commit/update now crosses a real loopback Jetty server, its wire codecs, and a per-actor
 * authenticated session ({@link HttpTortureRunner}). Convergence is still asserted against the true server head by the
 * {@link ConvergenceOracle} — so a codec, session, or envelope bug that Tier&nbsp;A cannot see surfaces here as a
 * divergence.
 *
 * <p>Real socket I/O is genuinely wall-clock non-deterministic (connection setup, async completion), so this tier is a
 * soak rather than a fast unit check: one small always-on case keeps the wire path in the normal suite, and the scaled /
 * adversarial / multi-seed runs are gated by {@code -Dvellum.torture=true}, matching the repo's stress conventions.
 */
class HttpTortureTest {

    @Test
    void convergesOverHttp() throws Exception {
        // Small but real: a few actors racing over the wire, every actor committing, so the rebase path is exercised
        // across the codecs. Kept modest because each commit is a real HTTP round-trip.
        TortureHarness.Result result =
                HttpTortureRunner.run(ScenarioSpec.defaults().withClients(3).withRounds(6).withSyncProbability(1.0).withSeed(42L));
        assertTrue(result.totalCommits() > 0, "the HTTP scenario should have produced commits");
    }

    @Test
    @EnabledIfSystemProperty(named = "vellum.torture", matches = "true")
    void convergesOverHttpAcrossSeeds() throws Exception {
        for (long seed : new long[] {1L, 7L, 42L, 99L, 2_024L}) {
            try {
                HttpTortureRunner.run(ScenarioSpec.defaults().withClients(4).withRounds(12).withSyncProbability(0.8).withSeed(seed));
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("HTTP scenario failed to converge for seed=" + seed, failure);
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "vellum.torture", matches = "true")
    void convergesOverHttpUnderAdversarialEdits() throws Exception {
        // Cross-element integrity conflicts (delete-vs-reference, double-delete) reconciled across the wire: the merge
        // must still land a referentially-consistent, unique-reference head (asserted in the oracle) after real HTTP syncs.
        for (long seed : new long[] {1L, 42L, 314_159L}) {
            try {
                HttpTortureRunner.run(ScenarioSpec.defaults().withAdversarial(true)
                        .withClients(4).withRounds(10).withSyncProbability(0.7).withSeed(seed));
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("adversarial HTTP scenario failed to converge for seed=" + seed, failure);
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "vellum.torture", matches = "true")
    void httpSoak() throws Exception {
        for (long seed = 0; seed < 20; seed++) {
            HttpTortureRunner.run(ScenarioSpec.defaults().withClients(5).withRounds(20).withSyncProbability(0.8).withSeed(seed));
        }
    }
}
