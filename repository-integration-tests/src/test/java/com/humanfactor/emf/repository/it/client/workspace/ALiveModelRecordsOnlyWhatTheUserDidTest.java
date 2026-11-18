package com.humanfactor.emf.repository.it.client.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.StructuredEmfProject;
import com.humanfactor.emf.repository.clientkit.emf.VellumCommandStack;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import java.time.Instant;
import java.util.List;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;

/**
 * <b>A recorder over a live model records the user's edits and nothing that sync applies to it</b> (the shared-model
 * work's slice 3), with nobody suspending it.
 *
 * <p>Until slice 3 an editor's recorder watched a copy, and sync applied updates to the space's own project, which the
 * copy never saw: nothing could echo. Once an editor edits the live model, an applied update, a merge and a revert all
 * change the very resource its recorder watches, and a recorder records whatever changes. Each of those would come back
 * as a local edit, and be committed as one. {@code RecorderManagedController} suspends its recorder around such
 * calls, which works for a caller that goes through it and for nobody else; the workbench never has. So the space
 * says when its own model work is running ({@code ProjectSpace#isInModelWork}), and the recorder asks.
 *
 * <p>The sequence never calls {@code suspend}: a peer's commit is applied by a plain update, a conflicting one by a
 * merge, and a local edit is reverted. After each, the pending log holds exactly what this user did.
 */
class ALiveModelRecordsOnlyWhatTheUserDidTest {

    private static final LogMessage LOG = new LogMessage("live", Instant.ofEpochSecond(4_000), "edit");
    private static final String PROJECT = "live-recording";
    private static final EPackage LIBRARY;
    private static final EClass LIBRARY_CLASS;
    private static final EClass BOOK;
    private static final EAttribute TITLE;
    private static final EReference BOOKS;

    static {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        LIBRARY = f.createEPackage();
        LIBRARY.setName("lib");
        LIBRARY.setNsURI("http://example.org/live-recording/library");
        LIBRARY.setNsPrefix("lib");
        BOOK = f.createEClass();
        BOOK.setName("Book");
        TITLE = f.createEAttribute();
        TITLE.setName("title");
        TITLE.setEType(EcorePackage.Literals.ESTRING);
        BOOK.getEStructuralFeatures().add(TITLE);
        LIBRARY_CLASS = f.createEClass();
        LIBRARY_CLASS.setName("Library");
        BOOKS = f.createEReference();
        BOOKS.setName("books");
        BOOKS.setEType(BOOK);
        BOOKS.setContainment(true);
        BOOKS.setUpperBound(-1);
        LIBRARY_CLASS.getEStructuralFeatures().add(BOOKS);
        LIBRARY.getEClassifiers().add(BOOK);
        LIBRARY.getEClassifiers().add(LIBRARY_CLASS);
    }

    @Test
    void anUpdateAMergeAndARevertOnALiveModelAreNotRecordedAsTheUsersEdits() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, seed(), LOG);
        Client mine = new Client(service);
        Client peer = new Client(service);

        // A peer's commit, applied by a plain update: nothing of it is mine to record.
        peer.retitle("b0", "the peer's first title");
        assertEquals(CommitResult.Status.COMMITTED, peer.controller.commit(LOG).status());
        assertEquals(UpdateResult.Status.UPDATED, mine.controller.update().status());
        assertEquals("the peer's first title", mine.title("b0"), "the update did not reach my live model");
        assertEquals(List.of(), mine.space.pendingOperations(),
                "an applied update was recorded as my edit, and would be committed as one");

        // A conflicting edit, merged: the pending log holds my edit, re-expressed, and nothing the merge applied.
        mine.retitle("b1", "my title");
        peer.retitle("b1", "the peer's title");
        peer.retitle("b2", "the peer's other title");
        assertEquals(CommitResult.Status.COMMITTED, peer.controller.commit(LOG).status());
        assertEquals(UpdateResult.Status.MERGED, mine.controller.update(new PreferLocalPolicy()).status());
        assertEquals("the peer's other title", mine.title("b2"), "the merge did not reach my live model");
        assertEquals(1, mine.space.pendingOperations().size(),
                "after the merge my pending log should hold my one edit, not the merge's: "
                        + mine.space.pendingOperations());
        assertTrue(mentionsOnly(mine.space.pendingOperations().get(0), "b1"),
                "the one pending edit is not mine: " + mine.space.pendingOperations().get(0));

        // A revert undoes my edit on the live model, and the undoing is not recorded as a new edit.
        mine.space.revert();
        assertEquals(List.of(), mine.space.pendingOperations(), "the revert was recorded as new edits");
        assertEquals("the peer's title", mine.title("b1"), "the revert did not restore the merged head's title");
        assertTrue(mine.recorder.droppedWhileSuspended() > 0,
                "vacuous: the recorder saw none of the space's own work, so it was never asked to drop any");
    }

    /**
     * An editor's recorder groups by command, and keeps an undo history that an update applied under it makes wrong:
     * undoing a command whose base has moved is a merge dressed as an undo. A suspension used to be the only signal
     * that an update had landed, and the recorder discarded the history when it ended; an update the space marks as
     * its own work arrives without one, so the recorder discards it then instead.
     */
    @Test
    void anUpdateAppliedUnderAnEditorsCommandStackEndsItsUndo() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, seed(), LOG);
        CheckoutResult checkout = service.checkout(PROJECT);
        StructuredEmfProject project = StructuredEmfProject.of(checkout.project(), List.of(LIBRARY));
        XMIResource library = project.resourceFor(LIBRARY);
        ProjectSpace space = new ProjectSpace(PROJECT, project, checkout.version());
        VellumCommandStack commands = new VellumCommandStack();
        CommandStackChangeRecorder recorder = new CommandStackChangeRecorder(library, commands);
        recorder.install(() -> space);
        SynchronizationController controller = new SynchronizationController(service, space);

        commands.execute(retitle(library.getEObject("b0"), "my title"));
        assertEquals(1, space.pendingOperations().size(), "the command was not recorded");
        assertEquals(CommitResult.Status.COMMITTED, controller.commit(LOG).status());
        assertTrue(commands.canUndo(), "the ground: the committed command is still offered for undo");

        Client peer = new Client(service); // after my commit, so its own lands on top of it
        peer.retitle("b1", "the peer's title");
        assertEquals(CommitResult.Status.COMMITTED, peer.controller.commit(LOG).status());
        assertEquals(UpdateResult.Status.UPDATED, controller.update().status());

        assertEquals("the peer's title", library.getEObject("b1").eGet(TITLE), "the update did not reach the model");
        assertEquals(List.of(), space.pendingOperations(), "the applied update was recorded through the editor");
        assertTrue(!commands.canUndo(), "undo is still offered across an update applied under the command stack");
    }

    /** A command that retitles {@code book}, undoably, as an editor's SetCommand would. */
    private static org.eclipse.emf.common.command.Command retitle(EObject book, String title) {
        return new org.eclipse.emf.common.command.AbstractCommand("retitle") {
            private Object before;

            @Override
            protected boolean prepare() {
                return true;
            }

            @Override
            public void execute() {
                before = book.eGet(TITLE);
                book.eSet(TITLE, title);
            }

            @Override
            public void undo() {
                book.eSet(TITLE, before);
            }

            @Override
            public void redo() {
                book.eSet(TITLE, title);
            }
        };
    }

    private static boolean mentionsOnly(AbstractOperation operation, String id) {
        return operation.involvedModelElements().stream().allMatch(involved -> involved.value().equals(id));
    }

    /** One client: a live project, a recorder installed and never suspended, and a controller. */
    private static final class Client {
        final StructuredEmfProject project;
        final XMIResource library;
        final ProjectSpace space;
        final NotificationChangeRecorder recorder;
        final SynchronizationController controller;

        Client(RepositoryService service) {
            CheckoutResult checkout = service.checkout(PROJECT);
            project = StructuredEmfProject.of(checkout.project(), List.of(LIBRARY));
            library = project.resourceFor(LIBRARY);
            space = new ProjectSpace(PROJECT, project, checkout.version());
            recorder = new NotificationChangeRecorder(library);
            recorder.install(() -> space);
            controller = new SynchronizationController(service, space);
        }

        void retitle(String book, String title) {
            library.getEObject(book).eSet(TITLE, title);
        }

        Object title(String book) {
            return library.getEObject(book).eGet(TITLE);
        }
    }

    /** A library of three books, in a structure with one Model node, as the workbench shares one. */
    private static Project seed() {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource resource = (XMIResource) mapper.newResourceSet(LIBRARY).createResource(URI.createURI("seed.xmi"));
        EObject library = EcoreUtil.create(LIBRARY_CLASS);
        resource.setID(library, "lib");
        resource.getContents().add(library);
        for (String id : List.of("b0", "b1", "b2")) {
            EObject book = EcoreUtil.create(BOOK);
            book.eSet(TITLE, "title of " + id);
            @SuppressWarnings("unchecked")
            EList<EObject> books = (EList<EObject>) library.eGet(BOOKS);
            books.add(book);
            resource.setID(book, id);
        }
        return mapper.toStructuredProject(resource, "Library", LIBRARY.getNsURI());
    }
}
