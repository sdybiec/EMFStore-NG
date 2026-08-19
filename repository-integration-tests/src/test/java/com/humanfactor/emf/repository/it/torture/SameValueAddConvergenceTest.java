package com.humanfactor.emf.repository.it.torture;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * End-to-end regression for the fix the torture harness drove out
 * ({@code docs/design/offline-torture-test-harness.md}, finding #2): two clients concurrently add the <b>same</b>
 * value to a multi-valued reference, and after both commit and drain, every replica converges — to {@code [x, x]}
 * (both adds survive, index-precise remove keeps reverse faithful through the rebase). Before the fix this diverged
 * (one replica held {@code [x]}, another {@code [x, x]}).
 */
class SameValueAddConvergenceTest {

    private static ModelElementId id(String s) {
        return ModelElementId.fromString(s);
    }

    private LogMessage log(String who) {
        return new LogMessage(who, Instant.ofEpochSecond(1_000), "add x to e.refs");
    }

    private record Client(ProjectSpace space, SynchronizationController controller, ApiChangeRecorder recorder) {}

    private Client checkout(RepositoryService service) {
        CheckoutResult co = service.checkout("p");
        ProjectSpace space = new ProjectSpace("p", co.project(), co.version());
        SynchronizationController controller = new SynchronizationController(service, space);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        return new Client(space, controller, recorder);
    }

    @Test
    void concurrentSameValueMultiReferenceAddsConverge() {
        // Seed: element e (the owner) and x (a valid reference target), e.refs empty.
        InMemoryProject seed = new InMemoryProject();
        seed.addElement(ModelElement.create(id("e"), "T"));
        seed.addElement(ModelElement.create(id("x"), "T"));
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share("p", seed, log("seed"));

        Client a = checkout(service);
        Client b = checkout(service);

        // Both clients add the same value x to e.refs, then both commit — b rebases over a's commit.
        a.recorder.addToReference(id("e"), "refs", 0, List.of(id("x")));
        assertEquals(CommitResult.Status.COMMITTED, a.controller.commit(log("a")).status());

        b.recorder.addToReference(id("e"), "refs", 0, List.of(id("x")));
        assertEquals(CommitResult.Status.REJECTED, b.controller.commit(log("b")).status(), "b's base has moved");
        b.controller.update(new PreferLocalPolicy());                       // rebase b's add over a's commit
        assertEquals(CommitResult.Status.COMMITTED, b.controller.commit(log("b")).status());

        a.controller.update(); // a pulls b's commit

        Project head = service.checkout("p").project();
        assertEquals(List.of(id("x"), id("x")), head.element(id("e")).references("refs"),
                "both same-value adds survive -> [x, x]");
        assertEquals(head, a.space().project(), "client a converged to head");
        assertEquals(head, b.space().project(), "client b converged to head");
    }
}
