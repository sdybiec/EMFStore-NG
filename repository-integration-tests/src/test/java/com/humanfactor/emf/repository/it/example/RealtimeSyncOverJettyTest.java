package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.RealtimeSynchronizer;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.EmfProject;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.transport.hessian.client.HessianRpcClient;
import com.humanfactor.emf.repository.transport.hessian.server.JettyHessianServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.common.util.Enumerator;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's step 2 (spec §7.2): two EMF clients sharing the Gutenberg library across the
 * <em>real network</em> — a {@link JettyHessianServer} (Jetty 12 / {@code jakarta.servlet}) hosting the
 * Hessian RPC endpoint — with <b>near-real-time synchronization</b>. Client B runs a
 * {@link RealtimeSynchronizer} that polls {@code update()} on a short cadence; when client A edits its
 * live EMF model (a plain {@code eSet} on a book and on an external {@code Person} patron, captured by a
 * {@link NotificationChangeRecorder}) and commits over the wire, B's poller applies A's operations to B's
 * own live model within one poll interval — the {@code BookCategory} enum and the patron included.
 *
 * <p>Because B's model is itself observed by a {@code NotificationChangeRecorder}, applying the incoming
 * remote operations would — naively — be re-recorded as fresh <em>local</em> edits, and B would try to
 * re-commit A's change back to the server. The synchronizer's {@link RealtimeSynchronizer.UpdateGuard}
 * suspends B's recorder around each update, so the applied remote operations leave B's pending change
 * set empty. This test asserts exactly that: B converges to A's title, enum, and patron, and records nothing.
 */
class RealtimeSyncOverJettyTest {

    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit a book");

    private JettyHessianServer server;
    private RealtimeSynchronizer synchronizer;

    @AfterEach
    void tearDown() {
        if (synchronizer != null) {
            synchronizer.close();
        }
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void clientBTracksClientAsCommitInNearRealtimeOverJetty() throws Exception {
        // Server: load the Gutenberg library, share it, and stand it up on Jetty over Hessian RPC.
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet serverSet = mapper.newResourceSet();
        GutenbergLibrary.metamodel(mapper, serverSet);
        Project serverModel = mapper.toProject(GutenbergLibrary.load(mapper, serverSet));
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share("gutenberg", serverModel, log);
        server = new JettyHessianServer(service, 0).start();
        URI rpc = URI.create("http://localhost:" + server.port() + JettyHessianServer.RPC_PATH);

        // Each client loads its own local copy of the published baseline (identical to the server's v0)
        // and drives the same shared endpoint through its own HessianRpcClient.
        Client a = client(mapper, rpc);
        Client b = client(mapper, rpc);

        // B polls the server ~every 25 ms; its recorder is suspended while remote updates apply, so
        // incoming operations don't echo back as local edits. A latch fires the moment B sees A's title.
        CountDownLatch sawTitle = new CountDownLatch(1);
        String newTitle = "Grimms' Fairy Tales (annotated)";
        synchronizer = new RealtimeSynchronizer(b.controller, Duration.ofMillis(25),
                update -> { b.recorder.suspend(); try { update.run(); } finally { b.recorder.resume(); } },
                result -> {
                    if (newTitle.equals(b.resource.getEObject("b0").eGet(titleOf(b))) ) {
                        sawTitle.countDown();
                    }
                }).start();

        // Client A edits its live EMF model — book b0's title and BookCategory enum, and a patron (the
        // external Person p1) — then commits. Book edit and Person edit ride the same commit.
        EObject aBook = a.resource.getEObject("b0");
        aBook.eSet(titleOf(a), newTitle);
        aBook.eSet(categoryOf(a), literal(a.pkg, "ScienceFiction"));
        EObject aPatron = a.resource.getEObject("p1");
        aPatron.eSet(professionOf(aPatron), "Head Librarian");
        assertEquals(3, a.space.pendingOperations().size());
        assertEquals(CommitResult.Status.COMMITTED, a.controller.commit(log).status());

        // Near-real-time: B's poller applies A's commit within a poll interval or two, well under 10 s.
        assertTrue(sawTitle.await(10, TimeUnit.SECONDS), "client B did not converge to A's edit in time");
        synchronizer.close(); // drain the in-flight poll so the assertions below see the poller's writes
        synchronizer = null;

        // B's live EMF model carries A's title, the reconstructed EEnumLiteral (not a String), and the
        // edited external Person patron...
        EObject bBook = b.resource.getEObject("b0");
        assertEquals(newTitle, bBook.eGet(titleOf(b)));
        assertEquals("ScienceFiction", ((Enumerator) bBook.eGet(categoryOf(b))).getName());
        EObject bPatron = b.resource.getEObject("p1");
        assertEquals("Head Librarian", bPatron.eGet(professionOf(bPatron)));

        // ...and applying those remote operations left B with nothing to commit (suppression worked).
        assertEquals(0, b.space.pendingOperations().size());
    }

    private record Client(EPackage pkg, XMIResource resource, EmfProject project,
                          ProjectSpace space, NotificationChangeRecorder recorder,
                          SynchronizationController controller) {}

    private Client client(EmfModelMapper mapper, URI rpc) throws Exception {
        ResourceSet rs = mapper.newResourceSet();
        EPackage pkg = GutenbergLibrary.metamodel(mapper, rs);
        XMIResource resource = GutenbergLibrary.load(mapper, rs);
        EmfProject project = new EmfProject(resource, pkg);

        HessianRpcClient endpoint = new HessianRpcClient(rpc);
        VersionId base = endpoint.headOf("gutenberg", Branch.DEFAULT); // the shared baseline (v0)
        ProjectSpace space = new ProjectSpace("gutenberg", project, base);
        NotificationChangeRecorder recorder = new NotificationChangeRecorder(resource);
        recorder.install(space);
        SynchronizationController controller = new SynchronizationController(endpoint, space);
        return new Client(pkg, resource, project, space, recorder, controller);
    }

    private static EStructuralFeature titleOf(Client c) {
        return c.resource.getEObject("b0").eClass().getEStructuralFeature("title");
    }

    private static EStructuralFeature categoryOf(Client c) {
        return c.resource.getEObject("b0").eClass().getEStructuralFeature("category");
    }

    private static EStructuralFeature professionOf(EObject person) {
        return person.eClass().getEStructuralFeature("profession");
    }

    private static Object literal(EPackage pkg, String name) {
        return ((EEnum) pkg.getEClassifier("BookCategory")).getEEnumLiteral(name).getInstance();
    }
}
