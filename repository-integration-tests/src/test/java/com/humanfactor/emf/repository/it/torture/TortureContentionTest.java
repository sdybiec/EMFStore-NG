package com.humanfactor.emf.repository.it.torture;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Real-thread contention ({@code docs/design/offline-torture-test-harness.md} §"Option 3", sub-option 3b): the same
 * full-catalog actors as {@link TierATortureTest}, but each on its own thread with a {@link java.util.concurrent.CyclicBarrier}
 * lining them up every round so their commits genuinely race the server's commit coordinator ({@link BarrierRunner}).
 * This exercises the lost-update / rebase-storm interleavings the single-threaded logical scheduler cannot — and every
 * replica must still converge to the one server head.
 *
 * <p>The interleaving is real-thread non-deterministic (only each actor's edit stream is seeded), so on failure the run
 * prints its seed. The default cases are small and run in the normal suite; the scaled soak is gated by
 * {@code -Dvellum.torture=true}, matching the repo's stress conventions.
 */
class TortureContentionTest {

    @Test
    void convergesUnderRealThreadContention() throws Exception {
        // Every actor commits every round (syncProbability 1.0) so the barrier maximizes collisions on one base.
        TortureHarness.Result result =
                BarrierRunner.run(ScenarioSpec.defaults().withClients(4).withRounds(12).withSyncProbability(1.0).withSeed(42L));
        assertTrue(result.totalCommits() > 0, "the contended scenario should have produced commits");
        assertTrue(result.totalRebases() > 0, "concurrent commits on one base should force at least one rebase");
    }

    @Test
    void convergesUnderRealThreadContentionAcrossSeeds() throws Exception {
        // Different seeds give different edit streams; combined with real-thread interleaving, all must still converge.
        for (long seed : new long[] {1L, 7L, 42L, 99L, 2_024L}) {
            try {
                BarrierRunner.run(ScenarioSpec.defaults().withClients(4).withRounds(12).withSyncProbability(0.8).withSeed(seed));
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("contended scenario failed to converge for seed=" + seed, failure);
            }
        }
    }

    @Test
    void convergesUnderAdversarialRealThreadContention() throws Exception {
        // Cross-element integrity conflicts (delete-vs-reference, double-delete) under genuine thread contention: the
        // merge must still reconcile them to a referentially-consistent, unique-reference head (asserted in the oracle).
        for (long seed : new long[] {1L, 42L, 314_159L}) {
            try {
                BarrierRunner.run(ScenarioSpec.defaults().withAdversarial(true)
                        .withClients(5).withRounds(15).withSyncProbability(0.7).withSeed(seed));
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("adversarial contended scenario failed to converge for seed=" + seed, failure);
            }
        }
    }

    /**
     * The opposite overlay is installed on every actor's merger — and this asserts it <b>fired</b>.
     *
     * <p>Installing it and watching a run stay green proves nothing about it: a workload that never contends a
     * single-valued opposite endpoint is green with the overlay and without it, which is the shape this
     * repository catalogues as "reached by nothing, passing". The tally counts only decisions where an operation
     * on one side carries the bidirectional opposite {@code EditGenerator} mints, so no other kind in the catalog
     * can inflate it.
     *
     * <p>Contended rather than scheduled, because the contradiction needs two actors to claim one target in the
     * same round, which is exactly what the barrier makes happen.
     */
    @Test
    void theOppositeOverlayGradesSomethingUnderContention() throws Exception {
        TortureHarness.Result result = BarrierRunner.run(ScenarioSpec.defaults()
                .withClients(4).withRounds(20).withSyncProbability(0.6).withSeed(7L));

        assertTrue(result.coverage().getOrDefault(EditGenerator.OpKind.BIDI_CLAIM, 0) > 0,
                "no bidirectional claim was minted, so the overlay had nothing to grade — coverage was "
                        + result.coverage());
        assertTrue(result.oppositeDecisions() > 0,
                "the overlay graded nothing: no actor's claim met another's on the same target, so this run says "
                        + "nothing about the dimension it was supposed to exercise — coverage was "
                        + result.coverage());
    }

    @Test
    @EnabledIfSystemProperty(named = "vellum.torture", matches = "true")
    void contentionSoak() throws Exception {
        for (long seed = 0; seed < 40; seed++) {
            BarrierRunner.run(ScenarioSpec.defaults().withClients(8).withRounds(40).withSyncProbability(0.8).withSeed(seed));
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "vellum.torture", matches = "true")
    void adversarialContentionSoak() throws Exception {
        for (long seed = 0; seed < 30; seed++) {
            BarrierRunner.run(ScenarioSpec.defaults().withAdversarial(true)
                    .withClients(8).withRounds(40).withSyncProbability(0.7).withSeed(seed));
        }
    }
}
