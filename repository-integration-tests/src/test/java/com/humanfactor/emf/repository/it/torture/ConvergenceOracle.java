package com.humanfactor.emf.repository.it.torture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryService;

import java.util.List;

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

    static void assertConverged(RepositoryService service, String projectId, List<ClientActor> actors) {
        Project head = service.checkout(projectId).project();
        for (ClientActor actor : actors) {
            assertFalse(actor.dirty(), actor.name() + " still has pending operations after the final drain");
            assertEquals(head, actor.project(),
                    actor.name() + " did not converge to the server head after draining");
        }
    }
}
