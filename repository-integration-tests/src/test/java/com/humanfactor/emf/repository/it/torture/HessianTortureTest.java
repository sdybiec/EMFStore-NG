package com.humanfactor.emf.repository.it.torture;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import com.humanfactor.emf.repository.it.torture.EditGenerator.OpKind;

/**
 * The <b>Hessian substrate</b> tier (Tier&nbsp;H): the same full-catalog actors and the same
 * {@link LogicalScheduler} plan {@link TierATortureTest} runs in process and {@link HttpTortureTest} runs over
 * JSON, with every checkout/commit/update crossing a real loopback {@link HessianTortureRunner} server and the
 * binary codec.
 *
 * <p>The tier existed for two substrates and the transport had three. Tier C's convergence result is a fact about
 * the JSON codec: the two transports share a service and a scenario but not a marshaller, so nothing Tier C
 * proves transfers. What this tier adds is the shape a scenario produces and a fixture does not — an operation
 * stream long enough to cover every {@code OpKind}, change packages carrying operations rebased onto a moved
 * base, snapshots fetched at a version rather than at head — and then asks the {@link ConvergenceOracle} whether
 * everyone still agrees.
 *
 * <h2>What it adds, measured rather than argued</h2>
 * The marginal value was checked before this was written down, by injecting a codec that preserves content and
 * loses <b>order</b> (every collection written reversed) and running it against all twelve Hessian suites. Ten
 * stayed green — including all four gateway-conformance subclasses, the fleet suite, and the quota suite. One
 * other caught it: {@code HessianWideSurfaceTest}, as {@code expected: <[v0, v2]> but was: <[v2, v0]>}.
 *
 * <p>That is the distinction worth keeping. The wide-surface suite notices <em>a returned list came back in the
 * wrong order</em>; this tier notices <em>the clients and the server no longer agree about the model</em>,
 * because operation order inside a change package is load-bearing. A codec could keep the order of every value
 * it returns and still mangle the order of operations it applies, and then only this tier fires. <b>A round-trip
 * assertion compares one value to itself; the oracle compares everyone's model to the server's.</b>
 *
 * <p>A blunter injection — every collection <em>truncated</em> by one element — was caught by four suites, which
 * is the honest limit of the claim: this tier is not the only thing standing between the binary codec and a
 * defect. It is the only thing that judges the resulting model.
 *
 * <p>One small always-on case keeps the binary wire in the normal suite; the scaled, adversarial and multi-seed
 * runs are gated by {@code -Dvellum.torture=true}, matching the other substrates.
 */
class HessianTortureTest {

    @Test
    void convergesOverHessian() throws Exception {
        // Small but real: a few actors racing over the binary wire, every actor committing, so the rebase path is
        // exercised through the record and enum serializers rather than around them.
        HessianTortureRunner.Run run = HessianTortureRunner.run(
                ScenarioSpec.defaults().withClients(3).withRounds(6).withSyncProbability(1.0).withSeed(42L));
        assertTrue(run.result().totalCommits() > 0, "the Hessian scenario should have produced commits");
        // The positive control. Convergence alone cannot tell this tier apart from Tier A: point the substrate
        // at the in-process service and everything here still passes, having tested no transport at all.
        assertTrue(run.portCalls() > run.result().totalCommits(),
                "the Hessian port served " + run.portCalls() + " request(s) for " + run.result().totalCommits()
                        + " commit(s), so this scenario did not cross the wire it is a claim about — the "
                        + "substrate is pointed somewhere else");
    }

    /**
     * Every operation kind crosses the binary codec, and the run still converges.
     *
     * <p>The case this whole tier's argument rests on, so it asserts the argument rather than assuming it: the
     * claim is that a scenario generates operation shapes a hand-written fixture does not, and a run that
     * happened to emit only attribute edits would prove none of it. {@code MOVE} in particular needs a list to
     * have grown to two elements first, which is why the spec is larger and the sync probability lower — the
     * same reason Tier&nbsp;A's equivalent case is shaped this way.
     */
    @Test
    @EnabledIfSystemProperty(named = "vellum.torture", matches = "true")
    void everyOperationKindCrossesTheBinaryWireAndStillConverges() throws Exception {
        TortureHarness.Result result = HessianTortureRunner.run(
                ScenarioSpec.defaults().withClients(6).withRounds(25).withSyncProbability(0.4).withSeed(7L))
                .result();
        for (OpKind kind : OpKind.values()) {
            if (kind == OpKind.VICTIM_CONTAINED_CREATE || kind == OpKind.VICTIM_CASCADE) {
                continue; // the same wire shapes as CONTAINED_CREATE and SUBTREE_DELETE, for the reason below
            }
            if (kind == OpKind.SHARED_REPARENT) {
                // Excluded on this test's OWN terms, which are about marshalling. A shared reparent and an
                // own-creation one are the same wire shape — one ReparentOperation — differing only in which
                // elements the generator picked, so REPARENT above already proves the codec carries it. The kind
                // exists to make the COLLIDING case visible in a coverage histogram, and that is a claim about
                // conflict grading, asserted where it belongs in TierATortureTest's adversarial run.
                //
                // Stated at length so the next reader does not "restore" it by making this scenario adversarial:
                // that would buy no marshalling coverage and would quietly change what this tier asserts.
                continue;
            }
            assertTrue(result.coverage().getOrDefault(kind, 0) > 0,
                    "operation kind never marshalled over Hessian: " + kind + " — coverage was "
                            + result.coverage());
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "vellum.torture", matches = "true")
    void convergesOverHessianAcrossSeeds() throws Exception {
        for (long seed : new long[] {1L, 7L, 42L, 99L, 2_024L}) {
            try {
                HessianTortureRunner.run(ScenarioSpec.defaults()
                        .withClients(4).withRounds(12).withSyncProbability(0.8).withSeed(seed));
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("Hessian scenario failed to converge for seed=" + seed, failure);
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "vellum.torture", matches = "true")
    void convergesOverHessianUnderAdversarialEdits() throws Exception {
        // Cross-element integrity conflicts (delete-vs-reference, double-delete) reconciled across the binary
        // wire: the merge must still land a referentially consistent, unique-reference head after real syncs.
        for (long seed : new long[] {1L, 42L, 314_159L}) {
            try {
                HessianTortureRunner.run(ScenarioSpec.defaults().withAdversarial(true)
                        .withClients(4).withRounds(10).withSyncProbability(0.7).withSeed(seed));
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("adversarial Hessian scenario failed to converge for seed=" + seed,
                        failure);
            }
        }
    }

    /**
     * Crash recovery over the binary wire.
     *
     * <p>Its own case because it is the only path that calls {@code checkoutVersion} — a recovered actor fetches
     * the base its durable pending log names, not head — and a snapshot at an arbitrary version is the largest
     * object this codec ever moves. Tier C covers the same path over JSON, where it is a different marshaller.
     */
    @Test
    @EnabledIfSystemProperty(named = "vellum.torture", matches = "true")
    void recoversFromACrashOverHessian() throws Exception {
        for (long seed : new long[] {3L, 11L, 77L}) {
            TortureHarness.Result result = HessianTortureRunner.run(ScenarioSpec.defaults()
                    .withClients(3).withRounds(10).withSyncProbability(0.8).withCrashProbability(0.3)
                    .withSeed(seed)).result();
            assertTrue(result.totalRecoveries() > 0,
                    "seed=" + seed + " produced no crash recovery, so this case proves nothing about the "
                            + "checkoutVersion path it exists to cover");
        }
    }
}
