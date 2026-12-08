package com.humanfactor.emf.repository.it.torture;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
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
            if (kind == EditGenerator.OpKind.VICTIM_CONTAINED_CREATE || kind == EditGenerator.OpKind.VICTIM_CASCADE) {
                continue; // adversarial-only, for the reason below, and asserted in the same adversarial test
            }
            if (kind == EditGenerator.OpKind.SHARED_REPARENT) {
                // Adversarial-only: it moves the shared grove fixture, which is seeded only in that mode. Its
                // non-vacuity is asserted by convergesUnderAdversarialCrossElementIntegrity, where it is
                // reachable — skipping it here without asserting it there would retire the guard rather than
                // move it, which is exactly how REPARENT once sat at zero through a green suite.
                continue;
            }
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
        Map<EditGenerator.OpKind, Integer> acrossSeeds = new EnumMap<>(EditGenerator.OpKind.class);
        for (long seed : new long[] {1L, 7L, 42L, 99L, 2_024L, 314_159L}) {
            ScenarioSpec spec = ScenarioSpec.defaults().withAdversarial(true)
                    .withClients(5).withRounds(20).withSyncProbability(0.4).withSeed(seed);
            try {
                TortureHarness.Result result = TortureHarness.run(spec);
                result.coverage().forEach((kind, n) -> acrossSeeds.merge(kind, n, Integer::sum));
                assertTrue(result.coverage().getOrDefault(EditGenerator.OpKind.DELETE, 0) > 0,
                        "an adversarial run should exercise deletes — coverage was " + result.coverage());
                assertTrue(result.coverage().getOrDefault(EditGenerator.OpKind.SHARED_REPARENT, 0) > 0,
                        "an adversarial run must move the shared forest, or move-vs-move is unreachable and "
                                + "ConvergenceOracle's detector-agreement check is green on a question nobody "
                                + "asked it — coverage was " + result.coverage());
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("adversarial scenario failed to converge for seed=" + seed, failure);
            }
        }
        // Across the seeds rather than per seed: one seed may never cascade a victim it filled, and a floor that
        // needs every seed to reach a rare shape is a floor nobody can keep. What it must not do is reach zero —
        // that is the narrowing in force until 2026-12-08, and every other assertion here would stay green on it.
        for (EditGenerator.OpKind kind : List.of(EditGenerator.OpKind.VICTIM_CONTAINED_CREATE,
                EditGenerator.OpKind.VICTIM_CASCADE)) {
            assertTrue(acrossSeeds.getOrDefault(kind, 0) > 0, "no adversarial seed produced " + kind
                    + ", so a shared delete target never owned a containment write and the second containment "
                    + "defect's shape is off the workload — coverage was " + acrossSeeds);
        }
    }

    @Test
    void aMergeFreeHistoryIsCleanlyInvertible() throws Exception {
        // A single client never rebases, so its accepted history is a pure canonized commit stream. The oracle's
        // reverse-cancellation check (reverse the whole history and land back on base) fires for exactly this case,
        // pinning that canonization preserves invertibility on the real, full-catalog operations the generator emits.
        // Merge-rebased histories are convergent but not cleanly invertible (design note finding #3), so the oracle
        // deliberately skips them.
        for (long seed : new long[] {1L, 42L, 2_024L, 314_159L}) {
            try {
                TortureHarness.run(ScenarioSpec.defaults().withClients(1).withRounds(15).withSyncProbability(0.5)
                        .withSeed(seed));
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("a merge-free history was not cleanly invertible for seed=" + seed, failure);
            }
        }
    }

    @Test
    void convergesUnderCrashAndRestart() throws Exception {
        // Actors occasionally crash mid-edit and restart from their durable pending log; each recovered actor must
        // still converge with everyone else after resuming (offline crash-recovery, spec §14.2). Low sync + a real
        // crash rate means crashes routinely land with un-synced pending — the interesting case.
        for (long seed : new long[] {1L, 7L, 42L, 99L, 2_024L, 314_159L}) {
            ScenarioSpec spec = ScenarioSpec.defaults().withClients(5).withRounds(20)
                    .withSyncProbability(0.35).withCrashProbability(0.25).withSeed(seed);
            try {
                TortureHarness.Result result = TortureHarness.run(spec);
                assertTrue(result.totalRecoveries() > 0,
                        "the crash scenario should crash+recover at least once — got " + result.totalRecoveries());
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("crash/restart scenario failed to converge for seed=" + seed, failure);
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

    @Test
    @EnabledIfSystemProperty(named = "vellum.torture", matches = "true")
    void crashAndAdversarialSoak() throws Exception {
        // Every chaos axis at once: cross-element integrity conflicts AND mid-edit crashes with durable recovery.
        for (long seed = 0; seed < 30; seed++) {
            TortureHarness.run(ScenarioSpec.defaults().withAdversarial(true).withClients(6).withRounds(40)
                    .withSyncProbability(0.4).withCrashProbability(0.2).withSeed(seed));
        }
    }
}
