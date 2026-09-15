package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.RealtimeSynchronizer;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.VellumCommandStack;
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

import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.util.Enumerator;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.AddCommand;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's step 3 (spec §5.2, §5.4, §7): an EMF client edits the shared Gutenberg library through
 * an EMF.Edit <b>{@link EditingDomain} / {@link SetCommand} / {@link BasicCommandStack}</b> — with real
 * <b>do / undo / redo</b> — and every command, undo, and redo synchronizes over the <em>network</em> (a
 * {@link JettyHessianServer} hosting Hessian RPC) to a peer that tracks it in near-real-time.
 *
 * <p>Client A drives its model exclusively through commands, its {@link CommandStackChangeRecorder}
 * turning each command boundary (execute / undo / redo) into recorded operations. It works up a book edit
 * <em>offline</em> (two commands, then an undo), commits the batch over the wire, redoes and commits again,
 * then does the same on an external {@code Person} patron (a command, then an undo). Client B never touches
 * its own model directly: a {@link RealtimeSynchronizer} polls the server and applies A's operations to B's
 * live EMF model, converging on A's state — {@code BookCategory} enum and cross-metamodel patron included —
 * within a poll interval each time. B's recorder is suspended while those remote operations apply, so B
 * records nothing and never tries to commit A's work back.
 *
 * <p>A second test drives the same do / undo / redo over an {@code AddCommand} that <b>creates a whole new
 * Person patron</b> and links it into the library: one command is one composite (create the element, then
 * add it to {@code patrons}), undo unlinks and deletes it, redo brings it back — and B converges on each.
 * (This is also what surfaced the need for {@code EmfElementIds} to remember an element's id across a
 * <em>detach</em>: an {@code XMIResource} clears the xmi:id on removal, but the recorder sees the removal
 * only afterwards, so recording a delete needs the element's original id, not a freshly minted one.)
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

    /**
     * The tracking client's convergence signal, evaluated on the poller thread (which owns B's model).
     *
     * <p>This was a pair of volatile fields — a latch and a predicate — and they raced: a poll that had read
     * the previous predicate could count down the <em>next</em> latch, so the next wait returned without B
     * having converged and every assertion after it read a state the test had already moved past. The latch and
     * the condition are one published value now; see {@link ConvergenceSignal}.
     */
    private final ConvergenceSignal signal = new ConvergenceSignal();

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
        Fixture f = startTutorial();
        Editor a = f.editor();
        Tracker b = f.tracker();

        EObject aBook = a.resource.getEObject("b0");
        EStructuralFeature title = aBook.eClass().getEStructuralFeature("title");
        EStructuralFeature category = aBook.eClass().getEStructuralFeature("category");
        EObject aPatron = a.resource.getEObject("p1");
        EStructuralFeature profession = aPatron.eClass().getEStructuralFeature("profession");

        // Offline editing through commands: retitle, recategorize, then undo the recategorize.
        a.stack.execute(SetCommand.create(a.domain, aBook, title, ANNOTATED));
        a.stack.execute(SetCommand.create(a.domain, aBook, category, literal(a.pkg, "ScienceFiction")));
        a.stack.undo(); // category reverts to Biography; the recorded category-set is removed, not compensated
        assertEquals(ANNOTATED, aBook.eGet(title));
        assertEquals("Biography", name(aBook.eGet(category)));
        // One, not three. The undo pops the entry its command recorded, so the log holds the title-set alone
        // rather than [title-set, category-set, category-reverse] waiting for canonization to cancel the pair.
        assertEquals(1, a.space.pendingOperations().size());

        // Commit the whole offline batch over the wire; B converges to the net state (title + Biography).
        assertEquals(CommitResult.Status.COMMITTED, a.controller.commit(log).status());
        awaitConvergence(b, res -> ANNOTATED.equals(book0(res).eGet(title(book0(res))))
                && "Biography".equals(name(book0(res).eGet(category(book0(res))))));

        // Redo the recategorize as a fresh command; commit; B converges to ScienceFiction.
        a.stack.redo();
        assertEquals("ScienceFiction", name(aBook.eGet(category)));
        assertEquals(1, a.space.pendingOperations().size()); // prior batch already committed & cleared
        assertEquals(CommitResult.Status.COMMITTED, a.controller.commit(log).status());
        awaitConvergence(b, res -> "ScienceFiction".equals(name(book0(res).eGet(category(book0(res))))));

        // The command story extends to the external Person patrons: retitle a patron's profession via a
        // command, commit; then undo it, commit — B converges on each over the wire.
        a.stack.execute(SetCommand.create(a.domain, aPatron, profession, "Head Librarian"));
        assertEquals(CommitResult.Status.COMMITTED, a.controller.commit(log).status());
        awaitConvergence(b, res -> "Head Librarian".equals(patron1(res).eGet(professionOf(patron1(res)))));
        a.stack.undo(); // back to the original profession, recorded as a further operation
        assertEquals("Philosopher", aPatron.eGet(profession));
        assertEquals(CommitResult.Status.COMMITTED, a.controller.commit(log).status());
        awaitConvergence(b, res -> "Philosopher".equals(patron1(res).eGet(professionOf(patron1(res)))));

        synchronizer.close(); // drain the in-flight poll so the assertions below see the poller's writes
        synchronizer = null;

        // B's live model carries A's final command-driven state — book and patron — and recorded nothing.
        EObject bBook = b.resource.getEObject("b0");
        assertEquals(ANNOTATED, bBook.eGet(title(bBook)));
        assertEquals("ScienceFiction", name(bBook.eGet(category(bBook))));
        assertEquals("Philosopher", patron1(b.resource).eGet(professionOf(patron1(b.resource))));
        assertEquals(0, b.space.pendingOperations().size());
    }

    @Test
    void clientAAddsANewPatronViaCommandWithUndoRedo_andBTracksOverJetty() throws Exception {
        Fixture f = startTutorial();
        Editor a = f.editor();
        Tracker b = f.tracker();

        EObject aLibrary = a.resource.getEObject("library");
        EStructuralFeature patrons = aLibrary.eClass().getEStructuralFeature("patrons");
        EClass personClass = ((EReference) patrons).getEReferenceType();
        int patronsBefore = patronCount(a.resource);

        // Build a brand-new Person with a stable id, and add it to the library through a command. One
        // AddCommand becomes one composite operation: create the element, then link it into `patrons`.
        EObject newPatron = EcoreUtil.create(personClass);
        a.resource.setID(newPatron, "p-new");
        newPatron.eSet(personClass.getEStructuralFeature("firstName"), "Marian");
        newPatron.eSet(personClass.getEStructuralFeature("lastName"), "Paroo");
        newPatron.eSet(personClass.getEStructuralFeature("profession"), "Librarian");

        // Do: the new patron is created and linked; B converges — the Person appears, typed by its
        // external metamodel, contained under the library.
        a.stack.execute(AddCommand.create(a.domain, aLibrary, patrons, newPatron));
        assertEquals(patronsBefore + 1, patronCount(a.resource));
        assertEquals(1, a.space.pendingOperations().size()); // one composite: create + multi-ref add
        assertEquals(CommitResult.Status.COMMITTED, a.controller.commit(log).status());
        awaitConvergence(b, res -> hasPatron(res, "p-new")
                && "Marian".equals(firstName(patron(res, "p-new"))));

        // Undo: the add reverses — the patron is unlinked and deleted; B converges to its absence.
        a.stack.undo();
        assertEquals(patronsBefore, patronCount(a.resource));
        assertEquals(CommitResult.Status.COMMITTED, a.controller.commit(log).status());
        awaitConvergence(b, res -> !hasPatron(res, "p-new"));

        // Redo: the patron is re-created and re-linked; B converges to its return.
        a.stack.redo();
        assertEquals(patronsBefore + 1, patronCount(a.resource));
        assertEquals(CommitResult.Status.COMMITTED, a.controller.commit(log).status());
        awaitConvergence(b, res -> hasPatron(res, "p-new"));

        synchronizer.close(); // drain the in-flight poll so the assertions below see the poller's writes
        synchronizer = null;

        // B's live model holds the re-added external Person, with its attributes, and recorded nothing.
        EObject bPatron = patron(b.resource, "p-new");
        assertNotNull(bPatron);
        assertEquals("Person", bPatron.eClass().getName());
        assertEquals("Marian", firstName(bPatron));
        assertEquals("Librarian", bPatron.eGet(bPatron.eClass().getEStructuralFeature("profession")));
        assertEquals(0, b.space.pendingOperations().size());
    }

    private void awaitConvergence(Tracker b, Predicate<XMIResource> condition) throws InterruptedException {
        // Declared before the wait and bound to its own latch, so a poll still finishing against the previous
        // condition cannot release this one.
        ConvergenceSignal.Waiter waiter = signal.expect(condition);
        assertTrue(waiter.await(10, TimeUnit.SECONDS), "client B did not converge to A's edit in time");
    }

    /** Shares the Gutenberg library on Jetty, builds an editing client A and a tracking client B, and
     *  starts B's realtime synchronizer (its recorder suspended around each applied remote update). */
    private Fixture startTutorial() throws Exception {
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
        synchronizer = new RealtimeSynchronizer(b.controller, Duration.ofMillis(25),
                update -> { b.recorder.suspend(); try { update.run(); } finally { b.recorder.resume(); } },
                result -> signal.offer(b.resource)).start();
        return new Fixture(a, b);
    }

    private record Fixture(Editor editor, Tracker tracker) {}

    private static EObject book0(XMIResource resource) {
        return resource.getEObject("b0");
    }

    private static EObject patron1(XMIResource resource) {
        return resource.getEObject("p1");
    }

    private static EStructuralFeature professionOf(EObject person) {
        return person.eClass().getEStructuralFeature("profession");
    }

    private static List<?> patronsList(XMIResource resource) {
        EObject library = resource.getEObject("library");
        return (List<?>) library.eGet(library.eClass().getEStructuralFeature("patrons"));
    }

    private static int patronCount(XMIResource resource) {
        return patronsList(resource).size();
    }

    /** The patron in the library's {@code patrons} containment with the given id, by actual membership
     *  (not the resource id-map, which can retain a detached object after a delete). */
    private static EObject patron(XMIResource resource, String id) {
        for (Object candidate : patronsList(resource)) {
            if (id.equals(resource.getID((EObject) candidate))) {
                return (EObject) candidate;
            }
        }
        return null;
    }

    private static boolean hasPatron(XMIResource resource, String id) {
        return patron(resource, id) != null;
    }

    private static String firstName(EObject person) {
        return person == null ? null : (String) person.eGet(person.eClass().getEStructuralFeature("firstName"));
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

        VellumCommandStack stack = new VellumCommandStack();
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
