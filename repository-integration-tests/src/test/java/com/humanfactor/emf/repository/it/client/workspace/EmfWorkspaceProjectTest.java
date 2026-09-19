package com.humanfactor.emf.repository.it.client.workspace;

import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.VellumCommandStack;
import org.eclipse.emf.edit.command.ChangeCommand;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfPushConflictException;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspace;
import com.humanfactor.emf.repository.client.workspace.SyncRetry;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspaceProject;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The EMF-flavored handle (golden-paths note §Option 2): its verbs drive the offline loop over a live EMF resource,
 * and — the point of the seam — every incoming-applying verb manages the recorder lifecycle so an applied span does
 * not echo back as a local edit.
 */
class EmfWorkspaceProjectTest {

    private static final String PROJECT = "library";
    private static final ModelElementId BOOK = ModelElementId.fromString("b0");

    private EPackage metamodel;
    private RepositoryService service;

    @BeforeEach void setUp() {
        metamodel = buildMetamodel();
        service = new RepositoryService(new InMemoryPersistenceProvider());
    }

    private ServerConnection conn() {
        return InProcessServerConnection.of(service);
    }

    private static EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/emfworkspace");
        lib.setNsPrefix("lib");
        EClass book = f.createEClass();
        book.setName("Book");
        EAttribute title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        book.getEStructuralFeatures().add(title);
        lib.getEClassifiers().add(book);
        return lib;
    }

    private static InMemoryProject seed(String title) {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement book = new InMemoryModelElement(BOOK, "Book");
        book.setAttribute("title", title);
        p.addElement(book);
        return p;
    }

    private static void retitle(EmfWorkspaceProject p, String to) {
        p.edit(res -> {
            EObject book = res.getEObject("b0");
            book.eSet(feature(book, "title"), to);
        });
    }

    private static String titleOf(EmfWorkspaceProject p) {
        EObject book = p.eObject("b0");
        return (String) book.eGet(feature(book, "title"));
    }

    private static EStructuralFeature feature(EObject book, String name) {
        return book.eClass().getEStructuralFeature(name);
    }

    @Test void editThroughLiveEmfPushesAndConverges() {
        EmfWorkspaceProject ada = EmfWorkspace.of(conn(), "ada", java.time.Clock.systemUTC())
                .share(PROJECT, seed("A"), metamodel, "seed");
        EmfWorkspaceProject bob = EmfWorkspace.of(conn(), "bob", java.time.Clock.systemUTC())
                .checkout(PROJECT, metamodel);
        assertEquals("A", titleOf(bob));

        // Both edit the same title offline (a real collision), through ordinary EMF — recorded automatically.
        retitle(ada, "Ada");
        retitle(bob, "Bob");
        assertTrue(ada.dirty());
        assertTrue(bob.dirty());

        ada.push("ada retitles");                              // first writer, no conflict
        bob.push("bob retitles", new PreferLocalPolicy());     // rejected → rebase (PreferLocal) → re-commit
        assertFalse(bob.dirty());
        assertEquals("Bob", titleOf(bob));

        // Ada pulls forward. The recorder is auto-suspended around the apply, so Bob's incoming edit lands in Ada's
        // live resource WITHOUT echoing back as a fresh local edit — the footgun the seam exists to kill.
        ada.update();
        assertEquals("Bob", titleOf(ada));
        assertEquals(bob.baseVersion(), ada.baseVersion());
        assertFalse(ada.dirty(), "an applied incoming span must not be re-recorded as a local edit");

        ada.close();
        bob.close();
    }

    /**
     * The EMF handle waits between rebase rounds, like the neutral one.
     *
     * <h2>Why this test exists on this handle specifically</h2>
     * {@code EmfWorkspaceProject.push} carried its <b>own</b> copy of the rebase loop — it has to, because it must
     * update through the managed controller so the recorder is suspended around the incoming apply — and that copy
     * kept the tight-loop defect after the neutral handle's was fixed: a fixed sixteen immediate retries with no
     * delay, which measured at 98 of 100 contending clients landing nothing.
     *
     * <p>Two copies of a loop are two chances to hold a defect and one place people remember to fix, so the copy
     * needs its own guard rather than inheriting the other's. Asserted through the injectable sleeper: the point is
     * that the waiting is on this path, and a wall-clock assertion would be measuring the scheduler.
     */
    @Test void emfPushWaitsBetweenRebaseRoundsRatherThanSpinning() {
        java.util.concurrent.atomic.AtomicInteger waits = new java.util.concurrent.atomic.AtomicInteger();
        SyncRetry counting = SyncRetry.defaults().withSleeper(d -> waits.incrementAndGet());

        EmfWorkspaceProject ada = EmfWorkspace.of(conn(), "ada", java.time.Clock.systemUTC())
                .share(PROJECT, seed("A"), metamodel, "seed");
        EmfWorkspaceProject bob = EmfWorkspace.of(conn(), "bob", java.time.Clock.systemUTC())
                .checkout(PROJECT, metamodel);
        retitle(ada, "Ada's title");
        retitle(bob, "Bob's title");

        ada.push("ada retitles");
        // Bob is rejected against Ada's head, rebases under a policy that resolves, and re-commits — pausing in
        // between, which is the line this test exists to keep.
        bob.push("bob retitles", new PreferLocalPolicy(), counting);

        assertTrue(waits.get() > 0,
                "the EMF handle's push retried a rejected commit without waiting. That is the shape measured at "
                        + "98 of 100 contending clients landing nothing, and this handle kept it after the neutral "
                        + "WorkspaceProject.push was fixed, because it owns a separate copy of the loop");
    }

    @Test void defaultPushThrowsOnAHardConflictAndKeepsPending() {
        EmfWorkspaceProject ada = EmfWorkspace.of(conn(), "ada", java.time.Clock.systemUTC())
                .share(PROJECT, seed("A"), metamodel, "seed");
        EmfWorkspaceProject bob = EmfWorkspace.of(conn(), "bob", java.time.Clock.systemUTC())
                .checkout(PROJECT, metamodel);

        retitle(ada, "Ada");
        retitle(bob, "Bob");
        ada.push("ada retitles");

        // Bob's default push uses the aborting policy → the rebase aborts and surfaces a conflict; pending intact.
        assertThrows(EmfPushConflictException.class, () -> bob.push("bob retitles"));
        assertTrue(bob.dirty());

        ada.close();
        bob.close();
    }

    /**
     * A handle can record through the command stack and keep everything the handle manages.
     *
     * <h2>What was in the way</h2>
     * {@code CommandStackChangeRecorder} groups one command's operations into one composite — the unit conflict
     * detection and merge reason about. It was reachable only by assembling a spine by hand, and a caller who did
     * that gave up the push-with-rebase loop and the suspend-around-apply this handle manages. The two are
     * independent; {@code RecorderManagedController} already took the {@code ChangeRecorder} interface and only
     * the factory in {@code build} was fixed.
     *
     * <p>So this asserts both halves together, because either alone is the thing that was already available:
     * three edits in one command arrive as ONE operation, and an incoming span still does not echo back as a
     * local edit.
     */
    @Test void aHandleCanRecordThroughTheCommandStackAndStillManageItsSync() {
        VellumCommandStack stack = new VellumCommandStack();
        EmfWorkspaceProject ada = EmfWorkspace.of(conn(), "ada", java.time.Clock.systemUTC())
                .recordedBy(resource -> new CommandStackChangeRecorder(resource, stack))
                .share(PROJECT, seed("A"), metamodel, "seed");
        EmfWorkspaceProject bob = EmfWorkspace.of(conn(), "bob", java.time.Clock.systemUTC())
                .checkout(PROJECT, metamodel);

        EObject book = ada.eObject("b0");
        stack.execute(new ChangeCommand(ada.resource()) {
            @Override protected void doExecute() {
                book.eSet(feature(book, "title"), "one");
                book.eSet(feature(book, "title"), "two");
                book.eSet(feature(book, "title"), "three");
            }
        });

        assertEquals(1, ada.space().pendingOperations().size(),
                "three edits in one command are one composite, not three operations");

        ada.push("ada retitles");
        bob.update();
        assertEquals("three", titleOf(bob));

        // The half a hand-built spine gives up: the applied incoming span must not echo back as a local edit.
        retitle(bob, "bob");
        bob.push("bob retitles");
        ada.update();
        assertEquals("bob", titleOf(ada));
        assertFalse(ada.dirty(), "an applied incoming span must not be re-recorded as a local edit");

        ada.close();
        bob.close();
    }
}
