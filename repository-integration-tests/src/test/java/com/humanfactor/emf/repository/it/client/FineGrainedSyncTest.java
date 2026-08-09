package com.humanfactor.emf.repository.it.client;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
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

/**
 * Fine-grained detection (Phase 4) plugged into the sync seam (Phase 3): disjoint
 * concurrent edits now merge on update, while overlapping edits still conflict.
 */
class FineGrainedSyncTest {

    private static final String P = "proj";
    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("scott", Instant.EPOCH, "msg");

    private RepositoryService server;

    @BeforeEach
    void setUp() {
        server = new RepositoryService(new InMemoryPersistenceProvider());
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(book, "Book"));
        server.share(P, initial, log);
    }

    private SynchronizationController checkoutFineGrained(String clientId) {
        CheckoutResult co = server.checkout(P);
        ProjectSpace ps = new ProjectSpace(P, co.project(), co.version());
        return new SynchronizationController(server, ps, "trunk",
                new FineGrainedConflictDetection(), clientId);
    }

    private ApiChangeRecorder recorderFor(SynchronizationController c) {
        ApiChangeRecorder rec = new ApiChangeRecorder();
        rec.install(c.projectSpace());
        return rec;
    }

    @Test
    void disjointConcurrentEditsMergeOnUpdate() {
        SynchronizationController a = checkoutFineGrained("A");
        SynchronizationController b = checkoutFineGrained("B");

        recorderFor(a).setAttribute(book, "title", "from-A");
        a.commit(log);

        recorderFor(b).setAttribute(book, "subtitle", "from-B"); // different feature — no hard conflict
        UpdateResult r = b.update();
        assertEquals(UpdateResult.Status.UPDATED, r.status());
        // incoming applied, local pending preserved, then commit lands both
        assertTrue(b.commit(log).isCommitted());
        assertEquals("from-A", b.projectSpace().project().element(book).getAttribute("title"));
        assertEquals("from-B", b.projectSpace().project().element(book).getAttribute("subtitle"));
    }

    @Test
    void overlappingConcurrentEditsStillConflict() {
        SynchronizationController a = checkoutFineGrained("A");
        SynchronizationController b = checkoutFineGrained("B");

        recorderFor(a).setAttribute(book, "title", "from-A");
        a.commit(log);

        recorderFor(b).setAttribute(book, "title", "from-B"); // same feature, different value → hard
        assertTrue(b.update().isConflict());
    }
}
