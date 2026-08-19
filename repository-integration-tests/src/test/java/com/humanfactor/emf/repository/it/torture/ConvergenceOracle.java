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
