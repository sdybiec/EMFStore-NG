package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.EmfProject;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.transport.hessian.client.HessianRpcClient;
import com.humanfactor.emf.repository.transport.hessian.server.JettyHessianServer;
import com.humanfactor.emf.repository.transport.hessian.client.SnapshotStreamClient;
import com.humanfactor.emf.repository.version.Branch;

import org.eclipse.emf.common.util.Enumerator;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's bootstrap step (spec §3.2, §7): a fresh EMF client starts with <b>nothing on disk</b> —
 * no local copy of the Gutenberg instance — and streams the whole model over the wire. The server loads
 * the library and shares it on a {@link JettyHessianServer}; a client fetches the baseline through a
 * {@link SnapshotStreamClient} (NDJSON, element-by-element — the full 22,565-book / 7,204-writer corpus,
 * never one buffered body), reconstructs it into a live EMF model, and from there syncs over Hessian RPC
 * exactly as before. This retires the phase 2 / 3 shortcut of loading an identical baseline from a
 * vendored file: the server is now the single source of the instance, and clients bootstrap from it.
 *
 * <p>Only the <em>metamodel</em> ({@code library220.ecore}, the shared schema) is loaded locally; the
 * <em>instance</em> arrives over the network. Two such freshly-streamed clients then commit and update
 * between each other — the {@code BookCategory} enum surviving the whole snapshot → EMF → operation →
 * wire path — to prove the streamed workspace is a fully-functional sync client.
 */
class StreamingCheckoutOverJettyTest {

    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit a book");
    private final ModelElementId book0 = ModelElementId.fromString("b0");
    private final ModelElementId patron1 = ModelElementId.fromString("p1");

    private JettyHessianServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void freshClientsStreamTheWholeLibraryThenSyncOverJetty() throws Exception {
        // Server: load the Gutenberg library once and share it on Jetty (RPC + streaming checkout).
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet serverSet = mapper.newResourceSet();
        GutenbergLibrary.metamodel(mapper, serverSet);
        Project serverModel = mapper.toProject(GutenbergLibrary.load(mapper, serverSet));
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share("gutenberg", serverModel, log);
        server = new JettyHessianServer(service, 0).start();
        String hostBase = "http://localhost:" + server.port();

        // Two fresh clients bootstrap the entire instance over the wire — no local .library file.
        Client a = streamFreshClient(mapper, hostBase);
        Client b = streamFreshClient(mapper, hostBase);

        // The streamed snapshot really is the whole corpus — books, writers, and the external Person
        // patrons — reconstructed into a live EMF model.
        assertTrue(a.checkout.project().contains(book0));
        assertTrue(a.checkout.project().contains(ModelElementId.fromString("b22564"))); // last book
        assertTrue(a.checkout.project().contains(ModelElementId.fromString("w7203")));  // last writer
        assertTrue(a.checkout.project().contains(patron1));                             // a Person patron
        EObject aBook0 = a.resource.getEObject("b0");
        assertEquals("A Study of Fairy Tales", aBook0.eGet(feature(aBook0, "title")));
        assertEquals("Biography", ((Enumerator) aBook0.eGet(feature(aBook0, "category"))).getName());
        EObject aPatron1 = a.resource.getEObject("p1");
        assertEquals("Person", aPatron1.eClass().getName()); // cross-metamodel type streamed and rebuilt

        // Client A edits book b0 and patron p1 on its streamed model and commits over Hessian RPC.
        aBook0.eSet(feature(aBook0, "title"), "Grimms' Fairy Tales (annotated)");
        aBook0.eSet(feature(aBook0, "category"), literal(a.pkg, "ScienceFiction"));
        aPatron1.eSet(feature(aPatron1, "profession"), "Head Librarian");
        assertEquals(CommitResult.Status.COMMITTED, a.controller.commit(log).status());

        // Client B (also freshly streamed) updates and sees A's edits — recorder suspended so applying
        // the incoming operations doesn't echo them back as B's own local edits.
        assertNotEquals("ScienceFiction", b.project.element(book0).getAttribute("category"));
        b.recorder.suspend();
        try {
            assertEquals(UpdateResult.Status.UPDATED, b.controller.update().status());
        } finally {
            b.recorder.resume();
        }
        EObject bBook0 = b.resource.getEObject("b0");
        assertEquals("Grimms' Fairy Tales (annotated)", bBook0.eGet(feature(bBook0, "title")));
        assertEquals("ScienceFiction", ((Enumerator) bBook0.eGet(feature(bBook0, "category"))).getName());
        EObject bPatron1 = b.resource.getEObject("p1");
        assertEquals("Head Librarian", bPatron1.eGet(feature(bPatron1, "profession")));
        assertEquals(0, b.space.pendingOperations().size()); // applied remote ops were not re-recorded
    }

    private record Client(EPackage pkg, CheckoutResult checkout, XMIResource resource, EmfProject project,
                          ProjectSpace space, NotificationChangeRecorder recorder,
                          SynchronizationController controller) {}

    /** A client that owns no instance file: it streams the baseline, then syncs over RPC. */
    private Client streamFreshClient(EmfModelMapper mapper, String hostBase) throws Exception {
        // Stream the whole snapshot over the wire (only the schema is loaded locally).
        SnapshotStreamClient snapshots = new SnapshotStreamClient(
                java.net.URI.create(hostBase + JettyHessianServer.CHECKOUT_PATH));
        CheckoutResult checkout = snapshots.checkout("gutenberg", Branch.DEFAULT);

        ResourceSet rs = mapper.newResourceSet();
        EPackage pkg = GutenbergLibrary.metamodel(mapper, rs);
        XMIResource resource = mapper.toResource(checkout.project(), pkg, rs, URI.createURI("client.library"));
        EmfProject project = new EmfProject(resource, pkg);

        ProjectSpace space = new ProjectSpace("gutenberg", project, checkout.version());
        NotificationChangeRecorder recorder = new NotificationChangeRecorder(resource);
        recorder.install(space);
        HessianRpcClient endpoint = new HessianRpcClient(
                java.net.URI.create(hostBase + JettyHessianServer.RPC_PATH));
        SynchronizationController controller = new SynchronizationController(endpoint, space);
        return new Client(pkg, checkout, resource, project, space, recorder, controller);
    }

    private static EStructuralFeature feature(EObject eo, String name) {
        return eo.eClass().getEStructuralFeature(name);
    }

    private static Object literal(EPackage pkg, String name) {
        return ((org.eclipse.emf.ecore.EEnum) pkg.getEClassifier("BookCategory")).getEEnumLiteral(name).getInstance();
    }
}
