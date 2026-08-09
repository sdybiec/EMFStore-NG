package com.humanfactor.emf.repository.it.client;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.FineGrainedConflictDetection;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Interactive, per-decision merge resolution (spec §9.1) via {@link InteractiveMergePolicy}. */
class InteractiveMergeTest {

    private static final String P = "proj";
    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId note = ModelElementId.fromString("note");
    private final LogMessage log = new LogMessage("scott", Instant.EPOCH, "msg");

    private RepositoryService server;

    @BeforeEach
    void setUp() {
        server = new RepositoryService(new InMemoryPersistenceProvider());
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(book, "Book"));
        initial.addElement(ModelElement.create(note, "Note"));
        server.share(P, initial, log);
    }

    private SynchronizationController checkout(String clientId) {
        CheckoutResult co = server.checkout(P);
        ProjectSpace ps = new ProjectSpace(P, co.project(), co.version());
        return new SynchronizationController(server, ps, "trunk", new FineGrainedConflictDetection(), clientId);
    }

    private ApiChangeRecorder recorderFor(SynchronizationController c) {
        ApiChangeRecorder rec = new ApiChangeRecorder();
        rec.install(c.projectSpace());
        return rec;
    }

    @Test
    void eachDecisionIsResolvedIndividually() {
        SynchronizationController a = checkout("A");
        SynchronizationController b = checkout("B");

        recorderFor(a).setAttribute(book, "title", "A-book");
        recorderFor(a).setAttribute(note, "text", "A-note");
        a.commit(log);

        ApiChangeRecorder bRec = recorderFor(b);
        bRec.setAttribute(book, "title", "B-book");
        bRec.setAttribute(note, "text", "B-note");

        // Keep local for the book collision, take incoming for the note collision.
        InteractiveMergePolicy policy = new InteractiveMergePolicy(decision ->
                decision.localOperations().get(0).modelElementId().equals(book)
                        ? MergeChoice.ACCEPT_LOCAL : MergeChoice.ACCEPT_INCOMING);

        assertEquals(UpdateResult.Status.MERGED, b.update(policy).status());
        assertEquals(2, policy.presented().size()); // two independent decisions
        assertEquals("B-book", b.projectSpace().project().element(book).getAttribute("title"));
        assertEquals("A-note", b.projectSpace().project().element(note).getAttribute("text"));

        assertTrue(b.commit(log).isCommitted());
        var head = server.checkout(P).project();
        assertEquals("B-book", head.element(book).getAttribute("title"));
        assertEquals("A-note", head.element(note).getAttribute("text"));
    }

    @Test
    void abortingThePromptReportsConflictAndLeavesWorkspaceUntouched() {
        SynchronizationController a = checkout("A");
        SynchronizationController b = checkout("B");

        recorderFor(a).setAttribute(book, "title", "A-book");
        a.commit(log);

        recorderFor(b).setAttribute(book, "title", "B-book");

        // The user cancels the merge: the prompt returns null on the first decision.
        InteractiveMergePolicy policy = new InteractiveMergePolicy(decision -> null);
        UpdateResult result = b.update(policy);

        assertTrue(result.isConflict());
        assertEquals("B-book", b.projectSpace().project().element(book).getAttribute("title")); // untouched
        assertTrue(b.projectSpace().hasPendingOperations());
    }
}
