package com.humanfactor.emf.repository.it.torture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.directory.DirectoryFacade;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.StructuredEmfProject;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Version;
import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;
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
 * <b>Clients whose whole project is a write-through model converge, and their live models show each other's
 * edits.</b> The convergence harness of {@link EmfDrivenConvergenceTest}, with each client's project a
 * {@link StructuredEmfProject}: the reserved structure and a library model in one project, the library in a live EMF
 * resource. Slice 1 of the shared-model work asks whether that composite survives the operation algebra's whole
 * correctness argument (commits, rebases, a conflicting merge, serial replay and history reversal), not only a
 * replay of a recorded sequence.
 *
 * <p>Each client edits the library by plain EMF on the composite's resource, recorded by a
 * {@link NotificationChangeRecorder} that must see the resource as write-through, and edits the structure through
 * the directory facade, as the workbench does. Both retitle the same book, so a merge resolves a real conflict on
 * the composite.
 *
 * <p>The assertion Option C exists for is the last one: after the drain, each client's <b>live {@code EObject}s</b>
 * show the other client's edits. Nothing reloaded or rebuilt them; the update was applied to the model the client
 * edits, and it is the same objects.
 */
class StructuredEmfConvergenceTest {

    private static final LogMessage LOG = new LogMessage("structured", Instant.ofEpochSecond(2_000), "edit");
    private static final String PROJECT = "structured-library";
    private static final EPackage LIBRARY;
    private static final EClass LIBRARY_CLASS;
    private static final EClass BOOK;
    private static final EAttribute TITLE;
    private static final EReference BOOKS;
    private static final EReference FEATURED;

    static {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        LIBRARY = f.createEPackage();
        LIBRARY.setName("lib");
        LIBRARY.setNsURI("http://example.org/structured-convergence/library");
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
        FEATURED = f.createEReference();
        FEATURED.setName("featured");
        FEATURED.setEType(BOOK);
        LIBRARY_CLASS.getEStructuralFeatures().add(FEATURED);
        LIBRARY.getEClassifiers().add(BOOK);
        LIBRARY.getEClassifiers().add(LIBRARY_CLASS);
    }

    /** One client: a structured project as its space, its library resource recorded over, and a sync controller. */
    private static final class Client {
        final String name;
        final StructuredEmfProject project;
        final XMIResource library;
        final ProjectSpace space;
        final NotificationChangeRecorder recorder;
        final SynchronizationController controller;
        final DirectoryFacade directory;

        Client(String name, RepositoryService service) {
            this.name = name;
            CheckoutResult checkout = service.checkout(PROJECT);
            this.project = StructuredEmfProject.of(checkout.project(), List.of(LIBRARY));
            this.library = project.resourceFor(LIBRARY);
            this.space = new ProjectSpace(PROJECT, project, checkout.version());
            this.recorder = new NotificationChangeRecorder(library);
            recorder.install(() -> space);
            this.controller = new SynchronizationController(service, space);
            this.directory = new DirectoryFacade(space);
        }

        EObject object(String id) {
            return library.getEObject(id);
        }

        void retitle(String book, String title) {
            object(book).eSet(TITLE, title);
        }

        void addBook(String id, String title) {
            EObject book = EcoreUtil.create(BOOK);
            library.setID(book, id); // the id first, so the create notification carries it
            book.eSet(TITLE, title);
            books().add(book);
        }

        void feature(String book) {
            object("lib").eSet(FEATURED, object(book));
        }

        @SuppressWarnings("unchecked")
        EList<EObject> books() {
            return (EList<EObject>) object("lib").eGet(BOOKS);
        }

        /** Commit, rebasing onto head on rejection, as {@link EmfDrivenConvergenceTest} does. */
        void syncWithRebase() {
            // RETRY-POLICY: none, for the reason EmfDrivenConvergenceTest gives. The clients sync one after another on
            // this thread, so head cannot move while the loop runs: a rejection is answered by one rebase and the
            // retry lands. The cap is a stuck-detector, not a retry budget, which is why exhausting it throws.
            for (int attempt = 0; attempt < 16; attempt++) {
                CommitResult result = controller.commit(LOG);
                if (result.status() == CommitResult.Status.COMMITTED
                        || result.status() == CommitResult.Status.NOTHING_TO_COMMIT) {
                    return;
                }
                suspended(() -> controller.update(new PreferLocalPolicy()));
            }
            throw new IllegalStateException(name + " did not converge its commit");
        }

        void drain() {
            for (int attempt = 0; attempt < 16; attempt++) {
                if (suspended(controller::update).status() == UpdateResult.Status.UP_TO_DATE) {
                    return;
                }
            }
            throw new IllegalStateException(name + " did not reach head");
        }

        /** An update applies an incoming span to the live model; the recorder must not echo it as local edits. */
        private UpdateResult suspended(Supplier<UpdateResult> update) {
            recorder.suspend();
            try {
                return update.get();
            } finally {
                recorder.resume();
            }
        }
    }

    @Test
    void clientsOnAStructuredWriteThroughProjectConvergeAndTheirLiveModelsShowEachOther() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        Version base = service.share(PROJECT, seed(), LOG);

        Client a = new Client("a", service);
        Client b = new Client("b", service);
        EObject aViewOfB1 = a.object("b1"); // held across everything below: the live object, never replaced

        a.retitle("b0", "a's title");      // conflicts with b's retitle of the same book
        a.retitle("b1", "a retitled b1");
        a.addBook("ba", "added by a");
        a.directory.createFolder("", "a-folder");

        b.retitle("b0", "b's title");
        b.retitle("b2", "b retitled b2");
        b.feature("b2");
        b.addBook("bb", "added by b");
        b.directory.createFolder("", "b-folder");

        a.syncWithRebase();
        b.syncWithRebase();
        a.drain();
        b.drain();

        Project head = service.checkout(PROJECT).project();
        ConvergenceOracle.assertEqualByValue(head, a.project, "client a's structured project did not converge to head");
        ConvergenceOracle.assertEqualByValue(head, b.project, "client b's structured project did not converge to head");
        ConvergenceOracle.assertReferentiallyConsistent(head);
        ConvergenceOracle.assertSerialReplayReproducesHead(service, PROJECT, base.id(), head);
        ConvergenceOracle.assertHistoryReversesToBase(service, PROJECT, base.id());

        // Option C's claim: the live models show the other client's edits, on the same objects, with no reload.
        assertEquals("b retitled b2", a.object("b2").eGet(TITLE), "a's live model does not show b's retitle");
        assertSame(a.object("b2"), a.object("lib").eGet(FEATURED), "a's live model does not show b's featured book");
        assertEquals("added by b", a.object("bb").eGet(TITLE), "a's live model does not hold b's new book");
        assertTrue(a.books().contains(a.object("bb")), "b's new book is not inside a's library");
        assertEquals("a retitled b1", b.object("b1").eGet(TITLE), "b's live model does not show a's retitle");
        assertEquals("added by a", b.object("ba").eGet(TITLE), "b's live model does not hold a's new book");
        assertSame(aViewOfB1, a.object("b1"), "a's object for b1 was replaced: something rebuilt the model");
        assertEquals(head.element(ModelElementId.fromString("b0")).getAttribute("title"), a.object("b0").eGet(TITLE),
                "the merged title of the contested book is not what a's live model shows");
        assertTrue(a.directory.resolve("b-folder") != null && b.directory.resolve("a-folder") != null,
                "each client's structure holds the other's folder");
        assertTrue(a.project.notInTheirModel().isEmpty() && b.project.notInTheirModel().isEmpty());
    }

    /** A library of three books, in a folder-less structure with one Model node, as the workbench shares one. */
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
