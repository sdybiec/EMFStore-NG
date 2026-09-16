package com.humanfactor.emf.repository.it.torture;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The power-cut axis: actors whose machine stops <em>inside</em> a durable write sequence must still converge.
 *
 * <h2>What this reaches that {@code TierATortureTest.convergesUnderCrashAndRestart} does not</h2>
 * The crash axis calls {@code ProjectSpace.close()} from a scheduler step. That is a clean shutdown at a quiet
 * moment: every durable write sequence has already finished, so the state recovery starts from is always one the
 * code deliberately left behind. It is a real fault and it is the easy one.
 *
 * <p>A power cut is not scheduled from outside; it is armed inside the pending log and fires after a seeded number
 * of durable writes, wherever that lands. The states it leaves behind are the ones between the writes of a
 * sequence — a log replaced but a header not yet updated, a committed batch trimmed but a base version not yet
 * advanced, a batch swapped but a base version not yet moved. Four defects have been measured in exactly those
 * windows — three by hand-picked tests written before this axis existed ({@code PowerLossDuringRewriteTest},
 * {@code PowerLossBetweenHeaderAndLogTest}), and the fourth by this axis, which is the point of it: it walks the
 * windows a real workload produces rather than the ones someone thought to write down.
 *
 * <h2>What convergence means when work is legitimately lost, and what it therefore cannot see</h2>
 * A power cut loses work — that is what a power cut is. So the invariant is emphatically <em>not</em> "the actor
 * kept every edit it made". It is the {@link ConvergenceOracle}'s: after everyone drains, every replica equals the
 * server head, that head is the serial replay of exactly the change packages the server accepted, and the history
 * is contiguous and cleanly invertible. An edit that never reached the disk was never committed and is simply
 * absent from all of them, which is consistent. An edit that reached the disk, was committed, and then came back a
 * second time is <em>not</em>, and is what equality-to-head catches — reintroducing the confirmed-commit ordering
 * defect fails these scenarios.
 *
 * <p>The cost of that framing is worth stating plainly, because it bounds what a green run here means: a client
 * that comes back <b>poorer</b> is indistinguishable from one that had less to say. It commits less, everyone still
 * agrees, and no layer of the oracle is troubled. <b>Silent data loss is invisible to a convergence oracle by
 * construction</b> — measured by reverting the atomic {@code PendingLog.rewrite} and watching every scenario below
 * stay green. Loss windows are therefore stated directly, one test per window ({@code PowerLossDuringRewriteTest},
 * {@code PowerLossBetweenHeaderAndLogTest}, {@code PowerLossDuringRebaseTest}); what this axis contributes is
 * putting a fault somewhere nobody thought to look, which is how the third of those came to be written.
 */
class PowerCutTortureTest {

    /**
     * Anti-vacuity for the whole axis: a scheduled power cut that never trips proves nothing.
     *
     * <p>A cut is armed for a seeded number of durable writes; if the step then makes fewer, the fault never fires
     * and the step degenerates into an ordinary restart. A run in which that happened every time would be green and
     * would have tested nothing this file claims to test — so the tally counts trips, not schedulings, and this
     * insists on them. It is checked separately from convergence because the two failures mean opposite things: a
     * convergence failure is a defect in the product, a zero tally is a defect in the test.
     */
    @Test
    void thePowerCutsActuallyFire() throws Exception {
        ScenarioSpec spec = ScenarioSpec.defaults().withClients(4).withRounds(20)
                .withSyncProbability(0.4).withCrashProbability(0.4).withPowerCutProbability(1.0).withSeed(11L);
        TortureHarness.Result result = TortureHarness.run(spec);
        assertTrue(result.totalPowerCuts() > 0,
                "no power cut fired, so this run exercised no window a clean close could not have reached; the "
                        + "arming window (ClientActor.COMMIT_WRITE_WINDOW) may have drifted past the number of "
                        + "durable writes a step actually makes");
    }

    /** A power cut is off by default, and off means the plan is the one it always was. */
    @Test
    void theAxisIsOffUnlessAskedFor() {
        ScenarioSpec crashOnly = ScenarioSpec.defaults().withClients(4).withRounds(12)
                .withSyncProbability(0.5).withCrashProbability(0.3).withSeed(5L);
        assertEquals(LogicalScheduler.plan(crashOnly), LogicalScheduler.plan(crashOnly.withPowerCutProbability(0.0)),
                "P(power cut) = 0 must consume no random numbers, or every existing crash seed replays a different "
                        + "plan than the one its recorded failures were found on");
        assertTrue(LogicalScheduler.plan(crashOnly).stream()
                        .noneMatch(step -> step.action() == LogicalScheduler.Action.POWER_CUT),
                "a crash-only scenario must schedule no power cuts");
    }

    /**
     * Convergence across seeds with every cut being a power cut.
     *
     * <p>{@code P(power cut) = 1.0} rather than a mix: the crash flavour is already covered, and mixing the two
     * would halve the number of power cuts a seed produces for no extra coverage. Low sync so a cut routinely lands
     * on an actor holding un-committed pending, which is the case where the log is the only copy of the work.
     */
    @Test
    void convergesUnderPowerCuts() throws Exception {
        for (long seed : new long[] {1L, 7L, 42L, 99L, 2_024L, 314_159L}) {
            ScenarioSpec spec = ScenarioSpec.defaults().withClients(5).withRounds(20)
                    .withSyncProbability(0.35).withCrashProbability(0.3).withPowerCutProbability(1.0).withSeed(seed);
            try {
                TortureHarness.run(spec);
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("power-cut scenario failed to converge for seed=" + seed, failure);
            }
        }
    }

    /**
     * Power cuts on top of the adversarial generator: cross-element integrity conflicts and a machine that stops
     * mid-write, at once. The two axes interact — a merge rebases a pending batch and rewrites the log, so a cut
     * during recovery-then-rebase lands on operations the merger has already reshaped once.
     *
     * <p>These dimensions used to be chosen because larger ones failed: six clients over forty rounds failed 7
     * seeds in 30 while a rebase wrote its batch and its base version as two durable steps. They are now the
     * fast case rather than the safe one, and {@link #powerCutSoak} runs the size that used to be red.
     */
    @Test
    void convergesUnderPowerCutsWithAdversarialEdits() throws Exception {
        for (long seed : new long[] {3L, 42L, 1_729L}) {
            ScenarioSpec spec = ScenarioSpec.defaults().withAdversarial(true).withClients(4).withRounds(18)
                    .withSyncProbability(0.4).withCrashProbability(0.3).withPowerCutProbability(1.0).withSeed(seed);
            try {
                TortureHarness.run(spec);
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("adversarial power-cut scenario failed to converge for seed=" + seed,
                        failure);
            }
        }
    }

    /**
     * The long-running version, for the soak — the size and shape that open finding #5 was found at.
     *
     * <p>Adversarial edits and power cuts together, six clients over forty rounds: 7 seeds in 30 failed here while
     * a rebase wrote its merged batch and its new base version as two durable steps, and a power loss between them
     * paired the one with the other. {@code PendingLog.rebase} made that one atomic step and this went to 0 in 30,
     * as did the non-adversarial soak that failed 3. It is the size that used to be red on purpose: shrinking a
     * soak until it passes is how a finding stops being findable.
     */
    @Test
    @EnabledIfSystemProperty(named = "vellum.torture", matches = "true")
    void powerCutSoak() throws Exception {
        for (long seed = 0; seed < 30; seed++) {
            try {
                TortureHarness.run(ScenarioSpec.defaults().withAdversarial(true).withClients(6).withRounds(40)
                        .withSyncProbability(0.4).withCrashProbability(0.25).withPowerCutProbability(0.7)
                        .withSeed(seed));
            } catch (AssertionError | RuntimeException failure) {
                // Every sibling in this file names its seed on the way out; this one did not, and a soak that
                // reports "something in 0..29 failed" costs a bisect by hand before the investigation can start.
                throw new AssertionError("power-cut soak failed to converge for seed=" + seed, failure);
            }
        }
    }
}
