package com.humanfactor.emf.repository.example;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.RealtimeSynchronizer;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.emf.EmfModelMapper;
import com.humanfactor.emf.repository.emf.EmfProject;
import com.humanfactor.emf.repository.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.transport.HessianRpcClient;
import com.humanfactor.emf.repository.transport.JettyHessianServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.util.Enumerator;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's step 3 (spec §5.2, §5.4, §7): an EMF client edits the shared Gutenberg library through
 * an EMF.Edit <b>{@link EditingDomain} / {@link SetCommand} / {@link BasicCommandStack}</b> — with real
 * <b>do / undo / redo</b> — and every command, undo, and redo synchronizes over the <em>network</em> (a
 * {@link JettyHessianServer} hosting Hessian RPC) to a peer that tracks it in near-real-time.
 *
 * <p>Client A drives its model exclusively through commands, its {@link CommandStackChangeRecorder}
 * turning each command boundary (execute / undo / redo) into recorded operations. It works up an edit
 * <em>offline</em> (two commands, then an undo), commits the batch over the wire, then later redoes and
 * commits again. Client B never touches its own model directly: a {@link RealtimeSynchronizer} polls the
 * server and applies A's operations to B's live EMF model, converging on A's state — {@code BookCategory}
 * enum included — within a poll interval each time. B's recorder is suspended while those remote
 * operations apply, so B records nothing and never tries to commit A's work back.
 *
 * <p>This is the payoff of the whole stack: the same operation-based change recording that makes an
 * EMF.Edit command undoable locally is exactly what travels the wire, so undo/redo <em>are</em> just more
 * operations — no special network protocol for them.
 */
class EditingDomainSyncOverJettyTest {

    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit via commands");
    private static final String ANNOTATED = "The Annotated Fairy Tales";

    private JettyHessianServer server;
    private RealtimeSynchronizer synchronizer;

    // The tracking client's convergence signal, evaluated on the poller thread (which owns B's model).
    private volatile CountDownLatch converged;
    private volatile Predicate<EObject> expectation;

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
    void clientAEditsViaCommandsWithUndoRedo_andBTracksOverJetty() throws Exception {
        // Server: load the Gutenberg library, share it, host it on Jetty over Hessian RPC.
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet serverSet = mapper.newResourceSet();
        GutenbergLibrary.metamodel(mapper, serverSet);
        Project serverModel = mapper.toProject(GutenbergLibrary.load(mapper, serverSet));
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share("gutenberg", serverModel, log);
        server = new JettyHessianServer(service, 0).start();
        URI rpc = URI.create("http://localhost:" + server.port() + JettyHessianServer.RPC_PATH);

        Editor a = editor(mapper, rpc);
        Tracker b = tracker(mapper, rpc);

        // B tracks the server ~every 25 ms; each remote update applies with B's recorder suspended.
        synchronizer = new RealtimeSynchronizer(b.controller, Duration.ofMillis(25),
                update -> { b.recorder.suspend(); try { update.run(); } finally { b.recorder.resume(); } },
                result -> {
                    Predicate<EObject> want = expectation;
                    if (want != null && want.test(b.resource.getEObject("b0"))) {
                        converged.countDown();
                    }
                }).start();

        EObject aBook = a.resource.getEObject("b0");
        EStructuralFeature title = aBook.eClass().getEStructuralFeature("title");
        EStructuralFeature category = aBook.eClass().getEStructuralFeature("category");

        // Offline editing through commands: retitle, recategorize, then undo the recategorize.
        a.stack.execute(SetCommand.create(a.domain, aBook, title, ANNOTATED));
        a.stack.execute(SetCommand.create(a.domain, aBook, category, literal(a.pkg, "ScienceFiction")));
        a.stack.undo(); // category reverts to Biography; the reverse is itself recorded
        assertEquals(ANNOTATED, aBook.eGet(title));
        assertEquals("Biography", name(aBook.eGet(category)));
        assertEquals(3, a.space.pendingOperations().size()); // title-set, category-set, category-reverse

        // Commit the whole offline batch over the wire; B converges to the net state (title + Biography).
        assertEquals(CommitResult.Status.COMMITTED, a.controller.commit(log).status());
        awaitConvergence(b, book -> ANNOTATED.equals(book.eGet(title(book)))
                && "Biography".equals(name(book.eGet(category(book)))));

        // Redo the recategorize as a fresh command; commit; B converges to ScienceFiction.
        a.stack.redo();
        assertEquals("ScienceFiction", name(aBook.eGet(category)));
        assertEquals(1, a.space.pendingOperations().size()); // prior batch already committed & cleared
        assertEquals(CommitResult.Status.COMMITTED, a.controller.commit(log).status());
        awaitConvergence(b, book -> "ScienceFiction".equals(name(book.eGet(category(book)))));

        synchronizer.close(); // drain the in-flight poll so the assertions below see the poller's writes
        synchronizer = null;

        // B's live model carries A's final command-driven state, and B recorded nothing of its own.
        EObject bBook = b.resource.getEObject("b0");
        assertEquals(ANNOTATED, bBook.eGet(title(bBook)));
        assertEquals("ScienceFiction", name(bBook.eGet(category(bBook))));
        assertEquals(0, b.space.pendingOperations().size());
    }

    private void awaitConvergence(Tracker b, Predicate<EObject> condition) throws InterruptedException {
        converged = new CountDownLatch(1);
        expectation = condition;
        assertTrue(converged.await(10, TimeUnit.SECONDS), "client B did not converge to A's edit in time");
    }

    // ---- clients ---------------------------------------------------------------

    private record Editor(EPackage pkg, XMIResource resource, ProjectSpace space,
                          EditingDomain domain, BasicCommandStack stack, SynchronizationController controller) {}

    private record Tracker(EPackage pkg, XMIResource resource, ProjectSpace space,
                           NotificationChangeRecorder recorder, SynchronizationController controller) {}

    /** A full editing client: model driven through an EMF.Edit command stack, recorded as operations. */
    private Editor editor(EmfModelMapper mapper, URI rpc) throws Exception {
        ResourceSet rs = mapper.newResourceSet();
        EPackage pkg = GutenbergLibrary.metamodel(mapper, rs);
        XMIResource resource = GutenbergLibrary.load(mapper, rs);
        EmfProject project = new EmfProject(resource, pkg);

        BasicCommandStack stack = new BasicCommandStack();
        EditingDomain domain = new AdapterFactoryEditingDomain(new ReflectiveItemProviderAdapterFactory(), stack, rs);

        VersionId base = new HessianRpcClient(rpc).headOf("gutenberg", Branch.DEFAULT);
        ProjectSpace space = new ProjectSpace("gutenberg", project, base);
        new CommandStackChangeRecorder(resource, stack).install(space);
        SynchronizationController controller = new SynchronizationController(new HessianRpcClient(rpc), space);
        return new Editor(pkg, resource, space, domain, stack, controller);
    }

    /** A tracking client: never edited by hand, converged onto the server by the realtime poller. */
    private Tracker tracker(EmfModelMapper mapper, URI rpc) throws Exception {
        ResourceSet rs = mapper.newResourceSet();
        EPackage pkg = GutenbergLibrary.metamodel(mapper, rs);
        XMIResource resource = GutenbergLibrary.load(mapper, rs);
        EmfProject project = new EmfProject(resource, pkg);

        HessianRpcClient endpoint = new HessianRpcClient(rpc);
        VersionId base = endpoint.headOf("gutenberg", Branch.DEFAULT);
        ProjectSpace space = new ProjectSpace("gutenberg", project, base);
        NotificationChangeRecorder recorder = new NotificationChangeRecorder(resource);
        recorder.install(space);
        SynchronizationController controller = new SynchronizationController(endpoint, space);
        return new Tracker(pkg, resource, space, recorder, controller);
    }

    private static EStructuralFeature title(EObject book) {
        return book.eClass().getEStructuralFeature("title");
    }

    private static EStructuralFeature category(EObject book) {
        return book.eClass().getEStructuralFeature("category");
    }

    private static String name(Object enumerator) {
        return ((Enumerator) enumerator).getName();
    }

    private static Object literal(EPackage pkg, String name) {
        return ((EEnum) pkg.getEClassifier("BookCategory")).getEEnumLiteral(name).getInstance();
    }
}
