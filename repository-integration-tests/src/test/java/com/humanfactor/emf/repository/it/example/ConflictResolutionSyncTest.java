package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.FineGrainedConflictDetection;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.EmfProject;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.merge.PreferIncomingPolicy;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.version.Branch;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's conflict story (spec §8, §9): two EMF clients edit the shared Gutenberg library in
 * parallel, and the {@link SynchronizationController} — with {@link FineGrainedConflictDetection} — tells
 * apart edits that <em>coexist</em> from edits that genuinely <em>collide</em>, then resolves a collision
 * through a headless merge policy. Everything runs on the real {@code library220} model through
 * write-through {@link EmfProject}s, so the operation-level conflict machinery is shown exactly as a client
 * would meet it. (In-process for determinism; the {@code SynchronizationController} is transport-agnostic,
 * so the same {@code update} / {@code update(policy)} calls drive a {@code HessianRpcClient} unchanged.)
 *
 * <p>Fine-grained detection is per element <em>and feature</em>: concurrent edits to <em>different</em>
 * features of the same book merge cleanly, while overlapping edits to the <em>same</em> feature are a hard
 * conflict. A conflict is resolved by re-recording the workspace under a policy — a blanket headless rule
 * (keep the local edit, {@link PreferLocalPolicy}, or take the incoming one, {@link PreferIncomingPolicy}),
 * or an {@link InteractiveMergePolicy} that asks the user to resolve <em>each</em> decision on its own, so
 * one merge can keep local for one collision and take incoming for the next.
 */
class ConflictResolutionSyncTest {

    private final ModelElementId book0 = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit a book");

    private EmfModelMapper mapper;
    private EPackage pkg;
    private RepositoryService service;

    @BeforeEach
    void shareLibrary() throws Exception {
        mapper = new EmfModelMapper();
        ResourceSet serverSet = mapper.newResourceSet();
        pkg = GutenbergLibrary.metamodel(mapper, serverSet);
        Project serverModel = mapper.toProject(GutenbergLibrary.load(mapper, serverSet));
        service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share("gutenberg", serverModel, log);
    }

    /** Different features of the same book → no conflict; fine-grained detection lets them coexist. */
    @Test
    void concurrentEditsToDifferentFeaturesMergeCleanly() {
        Client a = checkout("A");
        Client b = checkout("B");

        a.recorder.setAttribute(book0, "title", "Grimms' Fairy Tales (annotated)"); // A edits the title
        assertEquals(CommitResult.Status.COMMITTED, a.controller.commit(log).status());

        b.recorder.setAttribute(book0, "category", "ScienceFiction"); // B edits the category — different feature
        assertEquals(UpdateResult.Status.UPDATED, b.controller.update().status()); // no conflict: clean update
        assertEquals(CommitResult.Status.COMMITTED, b.controller.commit(log).status());

        // Both edits survive on the server, on one book, from parallel clients.
        var head = service.checkout("gutenberg").project().element(book0);
        assertEquals("Grimms' Fairy Tales (annotated)", head.getAttribute("title"));
        assertEquals("ScienceFiction", head.getAttribute("category"));
    }

    /** Overlapping edits to the same feature → a hard conflict, reported, workspace untouched. */
    @Test
    void overlappingEditsToTheSameFeatureAreDetected() {
        Client a = checkout("A");
        Client b = checkout("B");

        a.recorder.setAttribute(book0, "title", "from-A");
        a.controller.commit(log);

        b.recorder.setAttribute(book0, "title", "from-B"); // same book, same feature → collision
        UpdateResult update = b.controller.update();
        assertEquals(UpdateResult.Status.CONFLICT, update.status());

        // A plain update reports the conflict and leaves B's workspace exactly as it was.
        assertEquals("from-B", b.project.element(book0).getAttribute("title"));
        assertTrue(b.space.hasPendingOperations());
    }

    /** Resolve the collision by keeping the local edit: B's value wins and is committed. */
    @Test
    void conflictResolvedByKeepingTheLocalEdit() {
        Client a = checkout("A");
        Client b = checkout("B");

        a.recorder.setAttribute(book0, "title", "from-A");
        a.controller.commit(log);

        b.recorder.setAttribute(book0, "title", "from-B");
        assertEquals(UpdateResult.Status.MERGED, b.controller.update(new PreferLocalPolicy()).status());
        assertEquals("from-B", b.project.element(book0).getAttribute("title")); // local kept through the merge
        assertEquals(CommitResult.Status.COMMITTED, b.controller.commit(log).status());
        assertEquals("from-B", service.checkout("gutenberg").project().element(book0).getAttribute("title"));
    }

    /** Resolve the collision by taking the incoming edit: A's value wins, B has nothing left to commit. */
    @Test
    void conflictResolvedByTakingTheIncomingEdit() {
        Client a = checkout("A");
        Client b = checkout("B");

        a.recorder.setAttribute(book0, "title", "from-A");
        a.controller.commit(log);

        b.recorder.setAttribute(book0, "title", "from-B");
        assertEquals(UpdateResult.Status.MERGED, b.controller.update(new PreferIncomingPolicy()).status());
        assertEquals("from-A", b.project.element(book0).getAttribute("title")); // incoming won; B's edit dropped
        assertEquals(CommitResult.Status.NOTHING_TO_COMMIT, b.controller.commit(log).status());
        // And B's live EMF model carries the incoming value too.
        var emfBook = b.resource.getEObject("b0");
        assertEquals("from-A", emfBook.eGet(emfBook.eClass().getEStructuralFeature("title")));
    }

    /**
     * Interactive merge: two independent collisions in one update, resolved <em>differently</em> — the
     * per-conflict choice a merge UI gives a user, which no single blanket policy can express.
     */
    @Test
    void interactiveMergeResolvesEachConflictOnItsOwn() {
        ModelElementId book1 = ModelElementId.fromString("b1");
        Client a = checkout("A");
        Client b = checkout("B");

        // A retitles two books and commits.
        a.recorder.setAttribute(book0, "title", "A-b0");
        a.recorder.setAttribute(book1, "title", "A-b1");
        a.controller.commit(log);

        // B retitles the same two books — two independent collisions on this update.
        b.recorder.setAttribute(book0, "title", "B-b0");
        b.recorder.setAttribute(book1, "title", "B-b1");

        // The "user" answers each decision on its own: keep mine for b0, take theirs for b1.
        InteractiveMergePolicy policy = new InteractiveMergePolicy(decision -> {
            ModelElementId element = decision.localOperations().get(0).modelElementId();
            return element.equals(book0) ? MergeChoice.ACCEPT_LOCAL : MergeChoice.ACCEPT_INCOMING;
        });
        assertEquals(UpdateResult.Status.MERGED, b.controller.update(policy).status());

        // Two separate decisions were raised — one per colliding book — and answered independently.
        assertEquals(2, policy.presented().size());
        assertEquals("B-b0", b.project.element(book0).getAttribute("title")); // b0: local kept
        assertEquals("A-b1", b.project.element(book1).getAttribute("title")); // b1: incoming taken

        // B commits the one edit it kept; the server carries the split outcome.
        assertEquals(CommitResult.Status.COMMITTED, b.controller.commit(log).status());
        var head = service.checkout("gutenberg").project();
        assertEquals("B-b0", head.element(book0).getAttribute("title"));
        assertEquals("A-b1", head.element(book1).getAttribute("title"));
    }

    private record Client(EmfProject project, XMIResource resource,
                          ProjectSpace space, SynchronizationController controller, ApiChangeRecorder recorder) {}

    private Client checkout(String clientId) {
        CheckoutResult co = service.checkout("gutenberg");
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = mapper.toResource(co.project(), pkg, rs, URI.createURI("client-" + clientId + ".library"));
        EmfProject project = new EmfProject(resource, pkg);
        ProjectSpace space = new ProjectSpace("gutenberg", project, co.version());
        SynchronizationController controller = new SynchronizationController(
                service, space, Branch.DEFAULT, new FineGrainedConflictDetection(), clientId);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        return new Client(project, resource, space, controller, recorder);
    }
}
