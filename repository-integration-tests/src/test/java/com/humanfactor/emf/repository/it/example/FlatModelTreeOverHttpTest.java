package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.LazyTreeModel;
import com.humanfactor.emf.repository.clientkit.emf.ShowMore;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * The reflective editor's tree structure, shown over a real HTTP server. A Gutenberg library with thousands of
 * writers is shared and checked out <em>over the wire</em>, reconstituted into an EMF {@link XMIResource} exactly as
 * Open Model does ({@link EmfModelMapper#toResource}), and then walked with the same {@link LazyTreeModel} the
 * editor's virtualized tree uses. The rendered tree mirrors the model: the library's children are its real writers,
 * all direct children at their natural indices — no nesting. A branch far larger than the reveal window shows one
 * window of real children capped by a single flat {@code ShowMore} leaf sibling; revealing more widens that same
 * container's window in place until every writer is a direct child. The SWT.VIRTUAL viewer materializes only the
 * on-screen rows, so a huge flat branch stays cheap without distorting the structure.
 */
class FlatModelTreeOverHttpTest {

    private static final String PROJECT = "gutenberg-library";
    private static final int WRITERS = 6_000;
    private static final int WINDOW = 1_000;
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");

    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();
        baseUri = URI.create("http://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void aHugeCheckedOutBranchRendersFlatWithAWindowedShowMore() {
        EmfModelMapper mapper = new EmfModelMapper();
        EPackage library = libraryMetamodel();

        // Build a big instance, share it and check it out over the wire.
        XMIResource authored = (XMIResource) mapper.newResourceSet(library)
                .createResource(org.eclipse.emf.common.util.URI.createURI("gutenberg.library"));
        newLibraryWithWriters(library, authored);
        Project structured = mapper.toStructuredProject(authored, "Gutenberg Library", library.getNsURI());
        RepositoryHttpClient alice = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        alice.login("alice", "pw");
        alice.share(PROJECT, structured, LOG);
        CheckoutResult checkout = alice.checkout(PROJECT, Branch.DEFAULT);
        say("checked out " + PROJECT + " over HTTP");

        // Reconstitute the checked-out project into an EMF resource — the Open Model path.
        ResourceSet clientSide = mapper.newResourceSet(library);
        XMIResource served = mapper.toResource(EmfModelMapper.domainOnly(checkout.project()), library, clientSide,
                org.eclipse.emf.common.util.URI.createURI("Gutenberg Library"));
        EObject servedLibrary = served.getContents().get(0);
        assertEquals(WRITERS, servedLibrary.eContents().size(), "all writers round-tripped over the wire");

        // The editor's lazy tree model renders the structure the model has: one root library, and its writers as
        // direct children at their real indices. The huge writer branch reveals one window at a time behind a single
        // flat ShowMore leaf — never nested — until every writer is a direct child.
        LazyTreeModel tree = new LazyTreeModel(served, WINDOW);
        assertEquals(1, tree.childCount(served), "the resource roots at the one library");
        assertSame(servedLibrary, tree.child(served, 0));

        List<?> writers = (List<?>) servedLibrary.eGet(booksLikeRef(servedLibrary));

        // First page: one window of real writers as direct children, then a single flat ShowMore leaf sibling.
        assertEquals(WINDOW + 1, tree.childCount(servedLibrary), "one window of writers plus the ShowMore slot");
        assertSame(writers.get(0), tree.child(servedLibrary, 0), "first writer at index 0");
        assertSame(writers.get(WINDOW - 1), tree.child(servedLibrary, WINDOW - 1), "last writer of the window");
        assertSame(servedLibrary, tree.parent(writers.get(WINDOW - 1)), "a revealed writer is a direct child");
        ShowMore more = assertInstanceOf(ShowMore.class, tree.child(servedLibrary, WINDOW), "trailing slot is ShowMore");
        assertEquals(WRITERS - WINDOW, more.remaining(), "the ShowMore counts the still-hidden writers");
        assertFalse(tree.hasChildren(more), "the ShowMore is a flat leaf, not a nested branch");
        assertSame(servedLibrary, tree.parent(more), "and its tree parent is the library it continues");

        // Reveal the whole branch a window at a time — every newly revealed writer is a direct child of the library.
        while (tree.childCount(servedLibrary) > 0 && tree.child(servedLibrary, tree.childCount(servedLibrary) - 1)
                instanceof ShowMore) {
            tree.revealMore(servedLibrary);
        }
        assertEquals(WRITERS, tree.childCount(servedLibrary), "fully revealed: exactly the writers, no ShowMore");
        assertSame(writers.get(WRITERS / 2), tree.child(servedLibrary, WRITERS / 2), "a middle writer at its index");
        assertSame(writers.get(WRITERS - 1), tree.child(servedLibrary, WRITERS - 1), "last writer at the final index");
        assertNull(tree.child(servedLibrary, WRITERS), "nothing past the last real writer once fully revealed");
        for (Object writer : writers) {
            assertSame(servedLibrary, tree.parent(writer), "every writer's tree parent is the library itself");
        }
        say(String.format("library reveals %,d writers as flat direct children behind a windowed ShowMore", WRITERS));
    }

    // ---- fixtures ----

    private static EReference booksLikeRef(EObject library) {
        return (EReference) library.eClass().getEStructuralFeature("writers");
    }

    private static EPackage libraryMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EClass writer = f.createEClass();
        writer.setName("Writer");
        EAttribute writerName = f.createEAttribute();
        writerName.setName("name");
        writerName.setEType(EcorePackage.Literals.ESTRING);
        writer.getEStructuralFeatures().add(writerName);
        EClass libraryClass = f.createEClass();
        libraryClass.setName("Library");
        EReference writers = f.createEReference();
        writers.setName("writers");
        writers.setContainment(true);
        writers.setUpperBound(-1);
        writers.setEType(writer);
        libraryClass.getEStructuralFeatures().add(writers);
        EPackage pkg = f.createEPackage();
        pkg.setName("lib");
        pkg.setNsPrefix("lib");
        pkg.setNsURI("http://example.com/lib/1.0.0");
        pkg.getEClassifiers().add(writer);
        pkg.getEClassifiers().add(libraryClass);
        return pkg;
    }

    private static void newLibraryWithWriters(EPackage library, XMIResource resource) {
        EClass libraryClass = (EClass) library.getEClassifier("Library");
        EClass writerClass = (EClass) library.getEClassifier("Writer");
        EAttribute writerName = (EAttribute) writerClass.getEStructuralFeature("name");
        EReference writers = (EReference) libraryClass.getEStructuralFeature("writers");
        EObject libraryRoot = EcoreUtil.create(libraryClass);
        resource.getContents().add(libraryRoot);
        resource.setID(libraryRoot, "library");
        @SuppressWarnings("unchecked")
        List<EObject> writerList = (List<EObject>) libraryRoot.eGet(writers);
        for (int i = 0; i < WRITERS; i++) {
            EObject w = EcoreUtil.create(writerClass);
            w.eSet(writerName, "Writer " + i);
            writerList.add(w);
            resource.setID(w, "w" + i);
        }
    }

    private static void say(String line) {
        System.out.println("[flat-tree] " + line);
    }
}
