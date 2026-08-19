package com.humanfactor.emf.repository.it.torture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;
import java.util.Map;

/**
 * The headline correctness check (design note §"Option 4 — the oracle"): after every actor has drained, each
 * actor's local {@link Project} must equal a fresh checkout of the server head, and therefore each other. Because
 * the server linearizes commits into a single contiguous history, that converged state is exactly the serial replay
 * of the accepted change packages — so equality-to-head is the convergence invariant. {@code InMemoryProject} has
 * value equality, so {@code assertEquals} compares whole-model state.
 *
 * <p>Richer oracles the design note enumerates (INV-* server invariants, algebra axioms, detector self-agreement,
 * an explicit serial-replay reference model) layer on top of this same shape.
 */
final class ConvergenceOracle {

    private ConvergenceOracle() {
    }

    static void assertConverged(RepositoryService service, String projectId, VersionId baseVersion,
                                List<ClientActor> actors) {
        Project head = service.checkout(projectId).project();
        for (ClientActor actor : actors) {
            assertFalse(actor.dirty(), actor.name() + " still has pending operations after the final drain");
            assertEquals(head, actor.project(),
                    actor.name() + " did not converge to the server head after draining");
        }
        assertReferentiallyConsistent(head);
        assertSerialReplayReproducesHead(service, projectId, baseVersion, head);
        // The reverse-cancellation axiom on the whole history holds for a merge-free run (a canonized commit stream is
        // cleanly invertible); a merge-rebased commit is forward-convergent but NOT cleanly invertible — see design
        // note finding #3 — so only assert it when no actor rebased.
        if (actors.stream().noneMatch(a -> a.rebases() > 0)) {
            assertHistoryReversesToBase(service, projectId, baseVersion);
        }
    }

    /**
     * The reverse-cancellation axiom (spec §8) checked on the whole accepted history, on the real operations the
     * generator produced rather than synthetic per-type unit cases: applying every committed operation base → head and
     * then applying each one's {@link AbstractOperation#reverse()} in reverse order must restore the base state. Each
     * operation is undone in exactly the context it was recorded against, so a single failure means some generated
     * operation's reverse is not a faithful inverse. Complements the forward serial-replay: one shows the history
     * builds head, this shows it is cleanly invertible.
     *
     * <p><b>Guaranteed only for a merge-free history.</b> A merge rebases local operations onto a different incoming
     * base without re-recording them, so a rebased commit can carry an index-bearing op that applies via the
     * value-fallback rather than positionally — forward-faithful (it still reproduces head), but its positional
     * reverse no longer lands the value where the fallback took it from. So the caller gates this on "no actor
     * rebased" (design note finding #3: merge commits are convergent but not cleanly invertible).
     */
    static void assertHistoryReversesToBase(RepositoryService service, String projectId, VersionId baseVersion) {
        VersionId headVersion = service.headOf(projectId, Branch.DEFAULT);
        Project base = service.resolve(projectId, baseVersion);
        Project rebuilt = base.copy();
        List<AbstractOperation> history = service.getChanges(projectId, baseVersion, headVersion);
        for (AbstractOperation op : history) {
            op.apply(rebuilt); // base -> head
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            history.get(i).reverse().apply(rebuilt); // head -> base, undoing each op in its recorded context
        }
        assertEquals(base, rebuilt,
                "reversing the accepted commit history did not restore the base state — a reverse-fidelity defect");
    }

    /**
     * An independent reference for the converged state: replaying the whole accepted commit history — the change
     * packages the server linearized from {@code baseVersion} to head, in commit order — onto the base snapshot must
     * reproduce the live head. Equality-to-head (above) shows the replicas <em>agree</em>; this shows they agree on
     * the <em>right</em> state — the serial replay of exactly the packages the server accepted — so a commit-ordering,
     * history-assembly, or non-deterministic-apply bug cannot hide behind unanimous replicas.
     */
    static void assertSerialReplayReproducesHead(RepositoryService service, String projectId, VersionId baseVersion,
                                                 Project head) {
        VersionId headVersion = service.headOf(projectId, Branch.DEFAULT);
        Project replay = service.resolve(projectId, baseVersion).copy();
        for (AbstractOperation op : service.getChanges(projectId, baseVersion, headVersion)) {
            op.apply(replay);
        }
        assertEquals(head, replay,
                "server head is not the serial replay of the accepted change packages from the base version");
    }

    /**
     * Referential integrity of the converged head: no reference may name an element that is not present. A dangling
     * id here means a delete stranded a reference without the merge (or a well-behaved delete) scrubbing it — the
     * failure the adversarial cross-element scenarios guard against. On non-adversarial runs (no shared deletes) this
     * is trivially satisfied.
     */
    static void assertReferentiallyConsistent(Project project) {
        for (ModelElementId ownerId : project.elementIds()) {
            for (Map.Entry<String, List<ModelElementId>> ref : project.element(ownerId).allReferences().entrySet()) {
                for (ModelElementId target : ref.getValue()) {
                    assertTrue(project.contains(target),
                            ownerId + "." + ref.getKey() + " references absent element " + target
                                    + " — a dangling reference survived the merge");
                }
            }
        }
    }
}
