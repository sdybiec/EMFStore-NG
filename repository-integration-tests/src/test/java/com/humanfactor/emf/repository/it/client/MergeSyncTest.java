package com.humanfactor.emf.repository.it.client;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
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

/** Update-with-merge (spec §9) driven by a headless policy through the controller. */
class MergeSyncTest {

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

    private SynchronizationController checkout(String clientId) {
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
    void hardConflictResolvedByPreferLocalThenCommits() {
        SynchronizationController a = checkout("A");
        SynchronizationController b = checkout("B");

        recorderFor(a).setAttribute(book, "title", "from-A");
        a.commit(log);

        recorderFor(b).setAttribute(book, "title", "from-B"); // overlapping → hard conflict
        UpdateResult r = b.update(new PreferLocalPolicy());
        assertEquals(UpdateResult.Status.MERGED, r.status());
        assertEquals("from-B", b.projectSpace().project().element(book).getAttribute("title"));

        assertTrue(b.commit(log).isCommitted());
        // server head now reflects B's resolved value
        assertEquals("from-B", server.checkout(P).project().element(book).getAttribute("title"));
    }

    @Test
    void abortPolicyReportsConflictAndLeavesWorkspace() {
        SynchronizationController a = checkout("A");
        SynchronizationController b = checkout("B");

        recorderFor(a).setAttribute(book, "title", "from-A");
        a.commit(log);

        recorderFor(b).setAttribute(book, "title", "from-B");
        UpdateResult r = b.update(new AbortOnHardConflictPolicy());
        assertTrue(r.isConflict());
        // workspace untouched: B still has its own pending value and its old base
        assertEquals("from-B", b.projectSpace().project().element(book).getAttribute("title"));
        assertTrue(b.projectSpace().hasPendingOperations());
    }
}
