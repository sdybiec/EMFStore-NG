package com.humanfactor.emf.repository.it.torture;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exactly-once, under the fault the idempotency token exists for: a commit that landed and was never acknowledged.
 *
 * <h2>The gap this fills</h2>
 * The harness can stop a client partway through its own durable writes and stop a server partway through a commit.
 * Neither produces the case in between — the request arrived, the server did the work, and the answer never came
 * back — and that is the case a commit token (spec §14.3) exists for. Every other axis leaves the client able to
 * work out where it stands by reading its own log or asking again; this one does not, which is precisely why the
 * protocol carries a token instead of relying on the client to know.
 *
 * <p>It was reached by accident before it was reached by design. A pooled keep-alive connection the server had
 * already closed failed one full-reactor run in twenty with {@code EOF reached while reading}, and the fix was to
 * retry a request whose response never began. That fix is only sound if a retried commit cannot land twice — a
 * claim nothing tested under the fault that provokes it. This makes the fault ordinary.
 *
 * <h2>What is asserted, and what breaking the token actually breaks</h2>
 * The {@link ConvergenceOracle}, unchanged. Nothing here needs a bespoke assertion — what it needs is for the fault
 * to be reachable at all, which is what {@link #lostAnswersActuallyHappen} insists on.
 *
 * <p>The interesting part is what the falsification showed, because it is not what this file was written expecting.
 * Disabling the server's token lookup does <b>not</b> duplicate the commit: the retry carries the base the client
 * still believes it is on, that base is now stale because the first attempt moved head, and the ordinary
 * optimistic check refuses it. So the guard against a doubled commit here is the stale-base check, not the token.
 *
 * <p>What the token prevents is the <em>churn</em>. Without it the client rebases its pending batch against a span
 * containing its own committed work, again, on every retry — and burns its attempt budget doing it. The
 * falsification fails as {@code did not converge its commit within 16 attempts}, which is a liveness failure, and
 * it takes real pressure to provoke: {@code P(sync) = 1.0} with {@code P(lost answer) = 0.6}. The token turns an
 * unbounded retry loop into one round trip, and that — not exactly-once — is what these scenarios measure.
 */
class LostAnswerTortureTest {

    /**
     * Anti-vacuity: the injected fault must actually fire, and the run must survive it.
     *
     * <p>Counted on the <em>client</em>, because that is the side that cannot tell what happened — which is the
     * whole subject. Whether the server had already committed is known only to the injector, and deliberately not
     * to anything the client does.
     */
    @Test
    void lostAnswersActuallyHappen() throws Exception {
        TortureHarness.Result result = TortureHarness.run(ScenarioSpec.defaults()
                .withClients(4).withRounds(20).withSyncProbability(0.9)
                .withLostAnswerProbability(0.3).withSeed(5L));
        assertTrue(result.totalLostAnswers() > 0,
                "no commit lost its answer, so this run exercised nothing an ordinary one would not have — the "
                        + "injector is wired through TortureHarness.bootstrap and only wraps the endpoint when "
                        + "P(lost answer) is above zero");
    }

    /** The axis is off by default, so every existing scenario runs against an endpoint that tells the truth. */
    @Test
    void theAxisIsOffUnlessAskedFor() throws Exception {
        TortureHarness.Result result = TortureHarness.run(ScenarioSpec.defaults()
                .withClients(3).withRounds(8).withSyncProbability(1.0).withSeed(5L));
        assertTrue(result.totalLostAnswers() == 0,
                "a scenario that did not ask for lost answers got them anyway, so every other scenario in this "
                        + "package is now measuring something it did not opt into");
    }

    /**
     * Convergence across seeds while commits routinely land unacknowledged.
     *
     * <p>{@code P(sync) = 1.0} and a high fault rate are not decoration: they are the pressure the falsification
     * needs. At {@code P(lost answer) = 0.35} with occasional syncs, disabling the server's token lookup leaves
     * this green — the client absorbs the churn inside its attempt budget. At 0.6 with every step syncing, it does
     * not, and the run fails to converge. A scenario tuned below the level at which its own defect shows is a
     * scenario that reads as coverage and is not.
     */
    @Test
    void convergesWhenCommitsLandWithoutBeingAcknowledged() throws Exception {
        for (long seed : new long[] {1L, 7L, 42L, 99L, 2_024L}) {
            try {
                TortureHarness.run(ScenarioSpec.defaults().withClients(4).withRounds(20)
                        .withSyncProbability(1.0).withLostAnswerProbability(0.6).withSeed(seed));
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("lost-answer scenario failed to converge for seed=" + seed, failure);
            }
        }
    }

    /**
     * The same fault with cross-element integrity conflicts in the mix. A retry after a lost answer rebases against
     * a span holding its own work, and doing that over deletes and reference edits is where a merge has the most
     * opportunity to mishandle its own operations — the shape a plain attribute workload cannot produce.
     */
    @Test
    void convergesWithLostAnswersAndAdversarialEdits() throws Exception {
        for (long seed : new long[] {3L, 42L, 1_729L}) {
            try {
                TortureHarness.run(ScenarioSpec.defaults().withAdversarial(true).withClients(4).withRounds(18)
                        .withSyncProbability(0.9).withLostAnswerProbability(0.35).withSeed(seed));
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("adversarial lost-answer scenario failed to converge for seed=" + seed,
                        failure);
            }
        }
    }

    /**
     * Every client-side fault at once: the machine stops mid-write, and the commits that do get out are not
     * acknowledged. The combination matters because recovery and retry meet — a client recovers a batch it is not
     * sure was committed, and then commits it into a server that may already have it.
     */
    @Test
    @EnabledIfSystemProperty(named = "vellum.torture", matches = "true")
    void lostAnswerSoak() throws Exception {
        for (long seed = 0; seed < 25; seed++) {
            TortureHarness.run(ScenarioSpec.defaults().withAdversarial(true).withClients(5).withRounds(30)
                    .withSyncProbability(0.8).withCrashProbability(0.25).withPowerCutProbability(0.7)
                    .withLostAnswerProbability(0.3).withSeed(seed));
        }
    }
}
