package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.LazyTreeModel;
import com.humanfactor.emf.repository.clientkit.emf.MoreNode;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The reflective editor's chunked paging, shown over a real HTTP server. A Gutenberg library with thousands of
 * writers is shared and checked out <em>over the wire</em>, reconstituted into an EMF {@link XMIResource} exactly as
 * Open Model does ({@link EmfModelMapper#toResource}), and then paged with the same {@link LazyTreeModel} the editor's
 * virtualized tree uses. The point of the fix: the "N more…" tail is a <b>chain of chunks</b>, each bounded to one
 * window — so descending to the end of a huge child list keeps every node small (flat native cost, no quadratic
 * blow-up) while still reaching every writer.
 */
class ChunkedPagingOverHttpTest {

    private static final String PROJECT = "gutenberg-library";
    private static final int WRITERS = 6_000; // spans several default windows → a visible chunk chain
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
    void pagingAHugeCheckedOutBranchDescendsBoundedChunks() {
        EmfModelMapper mapper = new EmfModelMapper();
        EPackage library = libraryMetamodel();

        // Build a big instance: one Library containing WRITERS writers, then map it to a structured project.
        XMIResource authored = (XMIResource) mapper.newResourceSet(library)
                .createResource(org.eclipse.emf.common.util.URI.createURI("gutenberg.library"));
        newLibraryWithWriters(library, authored);
        Project structured = mapper.toStructuredProject(authored, "Gutenberg Library", library.getNsURI());

        // Share + check out over the wire.
        RepositoryHttpClient alice = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        alice.login("alice", "pw");
        alice.share(PROJECT, structured, LOG);
        CheckoutResult checkout = alice.checkout(PROJECT, Branch.DEFAULT);
        say("checked out " + PROJECT + " over HTTP");

        // Reconstitute the checked-out project into an EMF resource — the Open Model path — and page it.
        ResourceSet clientSide = mapper.newResourceSet(library);
        XMIResource served = mapper.toResource(EmfModelMapper.domainOnly(checkout.project()), library, clientSide,
                org.eclipse.emf.common.util.URI.createURI("Gutenberg Library"));
        EObject servedLibrary = served.getContents().get(0);
        assertEquals(WRITERS, servedLibrary.eContents().size(), "all writers round-tripped over the wire");

        // Drive the editor's lazy tree model over the checked-out resource (default 1000-per-window).
        LazyTreeModel tree = new LazyTreeModel(served);
        int window = LazyTreeModel.DEFAULT_WINDOW;
        assertEquals(1, tree.childCount(served), "the resource roots at the one library");
        assertEquals(servedLibrary, tree.child(served, 0));

        // The first page: a window of real writers, then a "N more…" chunk.
        int firstPageCount = tree.childCount(servedLibrary);
        assertEquals(window + 1, firstPageCount, "first page = one window of writers + a 'more' chunk");
        assertTrue(tree.child(servedLibrary, 0) instanceof EObject, "the first slot is a real writer");

        // Descend the chunk chain to the end, the way expanding each "N more…" node does — asserting the fix's
        // invariant: every node stays bounded to one window, the hidden count shrinks, and every writer is reached.
        int seen = 0;
        int previousRemaining = Integer.MAX_VALUE;
        int chunks = 0;
        Object node = servedLibrary;
        while (true) {
            int count = tree.childCount(node);
            assertTrue(count <= window + 1, "no node ever holds more than one window (+ its 'more'): " + count);
            Object last = tree.child(node, count - 1);
            if (last instanceof MoreNode more) {
                seen += count - 1; // the real writers on this page (the last slot is the chunk)
                assertTrue(more.remaining() < previousRemaining, "the hidden count shrinks down the chain");
                say(String.format("page %2d: %,d writers shown, %,d more… (node holds %d rows)",
                        chunks, seen, more.remaining(), count));
                previousRemaining = more.remaining();
                chunks++;
                node = more; // "expand" the chunk — its children are the next window + a deeper chunk
            } else {
                seen += count; // the tail chunk: the remaining writers, no further 'more'
                say(String.format("tail   : %,d writers total, no more (node holds %d rows)", seen, count));
                break;
            }
        }
        assertEquals(WRITERS, seen, "descending the chunk chain reached every writer exactly once");
        say(chunks + " chunk pages, each node ≤ " + (window + 1) + " rows — flat native cost, no quadratic blow-up");
    }

    // ---- fixtures ----

    /** A Library → Writer containment metamodel (writers unbounded), like the Gutenberg sample's shape. */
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

    private static EObject newLibraryWithWriters(EPackage library, XMIResource resource) {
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
        return libraryRoot;
    }

    private static void say(String line) {
        System.out.println("[chunked-paging] " + line);
    }
}
