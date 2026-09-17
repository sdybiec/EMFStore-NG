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
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's offline story (spec §7.4, §14.2): a roaming EMF client edits the Gutenberg library while
 * <b>disconnected</b>, its edits mirrored to a crash-recoverable {@link ProjectSpace#enableDurability
 * durable pending log}; the process then <b>crashes</b> (only the on-disk log survives); meanwhile a
 * connected colleague commits; and on <b>restart + reconnect</b> the roamer {@link ProjectSpace#recover
 * recovers} its offline work from disk and <b>syncs</b> — pulling the colleague's change and pushing its own.
 *
 * <p>Because Vellum records <em>operations</em>, offline editing is just recording without a server, and
 * reconnecting is the ordinary update-then-commit. The durable log makes the pending operations survive a
 * power loss; fine-grained detection lets the offline work and the concurrent commit coexist since they
 * touched different elements.
 */
class OfflineReconnectSyncTest {

    private static final String PROJECT = "gutenberg";
    private final ModelElementId book0 = ModelElementId.fromString("b0");
    private final ModelElementId book1 = ModelElementId.fromString("b1");
    private final ModelElementId patron1 = ModelElementId.fromString("p1");
    private final Instant when = Instant.ofEpochSecond(1_700);

    private EmfModelMapper mapper;
    private EPackage pkg;
    private RepositoryService service;
    private VersionId v0;

    @BeforeEach
    void shareLibrary() throws Exception {
        mapper = new EmfModelMapper();
        ResourceSet serverSet = mapper.newResourceSet();
        pkg = GutenbergLibrary.metamodel(mapper, serverSet);
        Project serverModel = mapper.toProject(GutenbergLibrary.load(mapper, serverSet));
        service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, serverModel, new LogMessage("alice", when, "share the Gutenberg library"));
        v0 = service.headOf(PROJECT, Branch.DEFAULT);
    }

    @Test
    void offlineEditsSurviveACrashThenSyncOnReconnect(@TempDir Path workspace) throws Exception {
        // Roamer checks out at v0 and turns on crash-recoverable durability (per-record fsync).
        Client roamer = checkout("roamer");
        ProjectSpace offline = roamer.space;
        offline.enableDurability(workspace); // SYNC_EACH: each offline edit is on disk before it returns

        // Disconnected editing: a book title and a patron's profession — no server involved.
        roamer.recorder.setAttribute(book0, "title", "Fairy Tales (roamer's offline draft)");
        roamer.recorder.setAttribute(patron1, "profession", "Traveling Librarian");
        assertEquals(2, offline.pendingOperations().size());
        assertTrue(Files.exists(workspace.resolve("pending.log"))); // the offline work is on disk

        // ---- crash: the roamer process is gone; only the durability directory survives. The in-memory
        //      `roamer` client is now abandoned (we never sync it). ----
        //
        // Closing it is part of MODELLING the crash, not a departure from it. A process that dies has its file
        // handles released by the OS; leaving this one open models a crash in which the dead process somehow
        // still holds the log, which is not a state any real client can be in. On Linux the difference is
        // invisible, because renaming over a file someone holds open is legal. On Windows it is an
        // AccessDeniedException out of FilePendingLog.rebase — which is exactly what this test did on
        // windows-build once confirmCommitted began routing every commit through that rename.
        offline.close();

        // Meanwhile a connected colleague commits a non-overlapping change.
        Client office = checkout("office");
        office.recorder.setAttribute(book1, "title", "The Office Copy");
        assertEquals(CommitResult.Status.COMMITTED, office.controller.commit(logOf("office")).status());

        // Restart + recover: reload the base model at v0 (the client's cached baseline) and replay the
        // durable pending log onto it — the pre-crash local state is reconstructed from disk.
        CheckoutResult base = service.checkoutVersion(PROJECT, v0);
        EmfProject recoveredModel = new EmfProject(toResource(base, "roamer-restarted"), pkg);
        ProjectSpace recovered = ProjectSpace.recover(workspace, recoveredModel);
        // Closed at the end of the test: an open handle on pending.log is free on Linux and refuses the next
        // rename on Windows (OpenHandleHygieneTest).

        assertEquals(2, recovered.pendingOperations().size()); // offline work survived the crash
        assertEquals("Fairy Tales (roamer's offline draft)", recoveredModel.element(book0).getAttribute("title"));
        assertEquals("Traveling Librarian", recoveredModel.element(patron1).getAttribute("profession"));

        // Reconnect and sync: update pulls the colleague's commit; commit pushes the offline work.
        SynchronizationController controller = new SynchronizationController(
                service, recovered, Branch.DEFAULT, new FineGrainedConflictDetection(), "roamer");
        assertEquals(UpdateResult.Status.UPDATED, controller.update().status());
        assertEquals("The Office Copy", recoveredModel.element(book1).getAttribute("title")); // colleague's change pulled in
        assertEquals("Fairy Tales (roamer's offline draft)",
                recoveredModel.element(book0).getAttribute("title")); // offline edit retained across the update
        assertEquals(CommitResult.Status.COMMITTED, controller.commit(logOf("roamer")).status());

        // The server now carries both the offline work and the concurrent change; the durable log is drained.
        Project head = service.checkout(PROJECT).project();
        assertEquals("Fairy Tales (roamer's offline draft)", head.element(book0).getAttribute("title"));
        assertEquals("Traveling Librarian", head.element(patron1).getAttribute("profession"));
        assertEquals("The Office Copy", head.element(book1).getAttribute("title"));
        assertFalse(recovered.hasPendingOperations()); // committed work cleared from the pending log
        recovered.close();
    }

    // ---- helpers ---------------------------------------------------------------

    private record Client(EmfProject project, ProjectSpace space,
                          SynchronizationController controller, ApiChangeRecorder recorder) {}

    private Client checkout(String clientId) {
        CheckoutResult co = service.checkout(PROJECT);
        EmfProject project = new EmfProject(toResource(co, clientId), pkg);
        ProjectSpace space = new ProjectSpace(PROJECT, project, co.version());
        SynchronizationController controller = new SynchronizationController(
                service, space, Branch.DEFAULT, new FineGrainedConflictDetection(), clientId);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        return new Client(project, space, controller, recorder);
    }

    private XMIResource toResource(CheckoutResult co, String clientId) {
        ResourceSet rs = mapper.newResourceSet(pkg);
        return mapper.toResource(co.project(), pkg, rs, URI.createURI(clientId + ".library"));
    }

    private LogMessage logOf(String author) {
        return new LogMessage(author, when, "sync " + author);
    }
}
