package com.humanfactor.emf.repository.it.torture;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * The Tier-A torture skeleton in action ({@code docs/design/offline-torture-test-harness.md}). N users edit one
 * shared in-process project concurrently, defer their syncs (the offline axis), then everyone drains — and every
 * replica must converge to the single server head. Each run is a pure function of its seed, so a failure reproduces
 * exactly from {@code ScenarioSpec.seed()}.
 *
 * <p>The default cases are small and CI-cheap. The scaled soak is gated by {@code -Dvellum.torture=true}, matching
 * the repo's {@code -Dvellum.stress} / {@code -Dvellum.bench} conventions.
 */
class TierATortureTest {

    @Test
    void convergesUnderConcurrentDeferredEditing() throws Exception {
        TortureHarness.Result result = TortureHarness.run(ScenarioSpec.defaults());
        // Convergence is asserted inside the harness (ConvergenceOracle); here we just sanity-check the run did work.
        assertTrue(result.totalCommits() > 0, "the scenario should have produced commits");
    }

    @Test
    void exercisesTheFullOperationCatalogAndConverges() throws Exception {
        // A slightly larger run so every operation kind — including the MOVEs, which need lists of size >= 2 to have
        // grown first — is generated at least once. Convergence is still asserted inside the harness.
        ScenarioSpec spec = ScenarioSpec.defaults().withClients(6).withRounds(25).withSyncProbability(0.4).withSeed(7L);
        TortureHarness.Result result = TortureHarness.run(spec);
        for (EditGenerator.OpKind kind : EditGenerator.OpKind.values()) {
            assertTrue(result.coverage().getOrDefault(kind, 0) > 0,
                    "operation kind never exercised: " + kind + " — coverage was " + result.coverage());
        }
    }

    @Test
    void convergesAcrossManySeeds() throws Exception {
        // Each seed is a different interleaving and edit stream; all must converge. A failure prints its seed.
        for (long seed : new long[] {1L, 7L, 42L, 99L, 2_024L, 314_159L}) {
            try {
                TortureHarness.run(ScenarioSpec.defaults().withSeed(seed));
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("torture scenario failed to converge for seed=" + seed, failure);
            }
        }
    }

    @Test
    void convergesWhenActorsStayOfflineLonger() throws Exception {
        // Low sync probability ⇒ actors accumulate deep divergence before the final drain — the offline stress.
        TortureHarness.run(ScenarioSpec.defaults().withSyncProbability(0.2).withRounds(16).withSeed(20_240_819L));
    }

    @Test
    void convergesUnderAdversarialCrossElementIntegrity() throws Exception {
        // Actors delete and reference a shared pool of victim elements, so concurrent runs produce delete-vs-reference
        // and double-delete collisions. The merge must reconcile them: every replica converges to a
        // referentially-consistent head (both asserted inside the harness's ConvergenceOracle), and the redundant
        // deletes never reach the server as "delete of unknown element".
        for (long seed : new long[] {1L, 7L, 42L, 99L, 2_024L, 314_159L}) {
            ScenarioSpec spec = ScenarioSpec.defaults().withAdversarial(true)
                    .withClients(5).withRounds(20).withSyncProbability(0.4).withSeed(seed);
            try {
                TortureHarness.Result result = TortureHarness.run(spec);
                assertTrue(result.coverage().getOrDefault(EditGenerator.OpKind.DELETE, 0) > 0,
                        "an adversarial run should exercise deletes — coverage was " + result.coverage());
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("adversarial scenario failed to converge for seed=" + seed, failure);
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "vellum.torture", matches = "true")
    void soak() throws Exception {
        for (long seed = 0; seed < 50; seed++) {
            TortureHarness.run(ScenarioSpec.defaults().withClients(8).withRounds(60).withSyncProbability(0.5)
                    .withSeed(seed));
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "vellum.torture", matches = "true")
    void adversarialSoak() throws Exception {
        for (long seed = 0; seed < 50; seed++) {
            TortureHarness.run(ScenarioSpec.defaults().withAdversarial(true).withClients(8).withRounds(60)
                    .withSyncProbability(0.5).withSeed(seed));
        }
    }
}
