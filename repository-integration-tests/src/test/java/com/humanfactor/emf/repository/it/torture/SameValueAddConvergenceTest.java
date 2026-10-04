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
 * End-to-end regression for concurrent same-value adds to a multi-valued <b>reference</b>. References are unique
 * (every EMF {@code EReference} is {@code isUnique()}), so two clients concurrently adding the <b>same</b> target
 * converge to a single occurrence {@code [x]} (<b>set-union</b>), not a duplicate: the merge's re-record drops the
 * rebasing client's now-redundant add (the value the other client already added), so its rebased commit is empty and
 * the history stays cleanly invertible (design note finding #2 / the reference-uniqueness change). Ordered convergence
 * with genuinely repeated values is still exercised — on a non-unique multi-valued <i>attribute</i>, where duplicates
 * are legal — by {@link OrderedListConvergenceTest}.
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
    void concurrentSameValueMultiReferenceAddsConvergeToOneOccurrence() {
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
        // The rebase re-records b's add against a state that already holds x, so the redundant add is dropped and b's
        // pending is now empty — there is nothing left to commit (set-union, not a second [x]).
        assertEquals(CommitResult.Status.NOTHING_TO_COMMIT, b.controller.commit(log("b")).status(),
                "b's redundant same-value add was merged away");

        a.controller.update(); // a is already at head; nothing new to pull

        Project head = service.checkout("p").project();
        assertEquals(List.of(id("x")), head.element(id("e")).references("refs"),
                "concurrent same-value adds converge to one occurrence -> [x] (references are unique)");
        ConvergenceOracle.assertEqualByValue(head, a.space().project(), "client a converged to head");
        ConvergenceOracle.assertEqualByValue(head, b.space().project(), "client b converged to head");
    }
}
