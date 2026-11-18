package com.humanfactor.emf.repository.it.torture;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * <b>Clients whose update gate lets a non-conflicting update apply under their pending edits still converge</b> (the
 * shared-model work's F1: the kit's proof, before the workbench switches its gate in F2).
 *
 * <p>The workbench's sync gateway uses {@code AlwaysConflictDetection}: any incoming change against any pending one is
 * a conflict, and opens the Merge Wizard. That is why an editor with an edit of its own cannot take an update, even one
 * touching a different book. The fine-grained gate lets such an update through and applies it <em>under</em> the
 * pending edits, which is only correct if every operation the gate calls non-conflicting really commutes with what
 * is pending, and the pending edits then commit cleanly on the new base. Nothing in this harness had driven that: every
 * actor merged on every update, and the one plain update it made ran with nothing pending.
 *
 * <p>So the scenario's gate is the one a live workbench would use (one reservation-backed detector for the gate and the
 * merger, over the generator's opposites), and every edit step is followed by the auto-update a workbench makes: a
 * plain update, and the merge only when the gate says conflict. The harness's oracle then checks what it checks for
 * every scenario: all replicas equal head, head referentially consistent, serial replay reproducing head, history
 * reversing to base. A few seeds, small enough for the ordinary sweep; and the run must have applied updates under
 * pending edits, and sent some to a merge, or it proved nothing about either.
 */
class FineGrainedGateConvergenceTest {

    private static final long[] SEEDS = {1L, 7L, 42L, 1_009L, 65_537L};

    @Test
    void updatesAppliedUnderPendingEditsConvergeAcrossSeeds() throws Exception {
        int appliedUnderPending = 0;
        int gatedToMerge = 0;
        List<String> perSeed = new ArrayList<>();
        for (long seed : SEEDS) {
            TortureHarness.run(ScenarioSpec.defaults().withFineGrainedGate(true).withSeed(seed));
            appliedUnderPending += ClientActor.appliedUnderPending();
            gatedToMerge += ClientActor.gatedToMerge();
            perSeed.add(seed + ": " + ClientActor.appliedUnderPending() + " applied under pending, "
                    + ClientActor.gatedToMerge() + " gated to a merge");
        }
        System.out.println("FINE-GATE " + perSeed); // the tallies, for the ledger
        assertTrue(appliedUnderPending > 0, "vacuous: no update was applied under pending edits, so the path the "
                + "fine-grained gate exists for never ran. " + perSeed);
        assertTrue(gatedToMerge > 0, "vacuous: the gate never reported a conflict, so its other half never ran. "
                + perSeed);
    }
}
