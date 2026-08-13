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
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.net.http.HttpResponse.PushPromiseHandler;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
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
 * Shows the reflective editor's flat <em>"show more"</em> reveal working against a model that arrived <b>over the
 * wire</b>. A Gutenberg library with thousands of writers is shared and checked out through a real
 * {@link RepositoryHttpServer} (every request logged as it crosses the wire), reconstituted into an EMF
 * {@link XMIResource} exactly as Open Model does, then walked with the same {@link LazyTreeModel} the editor's
 * virtualized tree uses.
 *
 * <p>The reveal itself is a client-side operation — the whole project is checked out up front, so paging through a
 * huge branch never touches the network again; it only bounds how many rows the SWT tree realizes at once. Each
 * {@code revealMore} widens the <em>same</em> container's window in place: the next window of writers appears as
 * direct children (flat, at their natural indices) and the single {@code ShowMore} leaf slides to the new end until
 * every writer is a direct child. This test narrates that progression window by window.
 */
class ShowMoreRevealOverHttpTest {

    private static final String PROJECT = "gutenberg-library";
    private static final int WRITERS = 4_500;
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
    void aHugeBranchCheckedOutOverHttpRevealsAWindowAtATime() {
        EmfModelMapper mapper = new EmfModelMapper();
        EPackage library = libraryMetamodel();

        // 1) Author a big library, share it and check it out over real HTTP — the wire logger shows the round-trips.
        XMIResource authored = (XMIResource) mapper.newResourceSet(library)
                .createResource(org.eclipse.emf.common.util.URI.createURI("gutenberg.library"));
        newLibraryWithWriters(library, authored);
        Project structured = mapper.toStructuredProject(authored, "Gutenberg Library", library.getNsURI());
        RepositoryHttpClient alice = new RepositoryHttpClient(baseUri, new WireLoggingHttpClient(HttpClient.newHttpClient()));
        alice.login("alice", "pw");
        say(String.format("sharing a library of %,d writers over HTTP…", WRITERS));
        alice.share(PROJECT, structured, LOG);
        say("checking it out over HTTP…");
        CheckoutResult checkout = alice.checkout(PROJECT, Branch.DEFAULT);

        // 2) Reconstitute the checked-out project into an EMF resource — the Open Model path — then drive the editor's
        //    lazy tree model over it. From here on nothing touches the network: the reveal is entirely client-side.
        ResourceSet clientSide = mapper.newResourceSet(library);
        XMIResource served = mapper.toResource(EmfModelMapper.domainOnly(checkout.project()), library, clientSide,
                org.eclipse.emf.common.util.URI.createURI("Gutenberg Library"));
        EObject servedLibrary = served.getContents().get(0);
        List<?> writers = (List<?>) servedLibrary.eGet(booksLikeRef(servedLibrary));
        assertEquals(WRITERS, writers.size(), "all writers round-tripped over the wire");
        LazyTreeModel tree = new LazyTreeModel(served, WINDOW);

        // 3) First page: one window of real writers as direct children, capped by a single flat "N more…" leaf.
        say("");
        say(String.format("tree opens the library: window of %,d, then a flat 'show more' leaf", WINDOW));
        report(tree, servedLibrary, writers.size());
        assertSame(writers.get(0), tree.child(servedLibrary, 0), "first writer at index 0");
        assertSame(writers.get(WINDOW - 1), tree.child(servedLibrary, WINDOW - 1), "last writer of the first window");
        ShowMore more = assertInstanceOf(ShowMore.class, tree.child(servedLibrary, WINDOW), "trailing slot is ShowMore");
        assertEquals(WRITERS - WINDOW, more.remaining());
        assertFalse(tree.hasChildren(more), "the 'show more' is a flat leaf, not a nested branch");
        assertSame(servedLibrary, tree.parent(more), "and its tree parent is the library it continues");

        // 4) Double-click "show more" repeatedly — each widens the SAME container's window in place. The newly
        //    revealed writers are direct children; no nesting is ever introduced.
        int step = 0;
        while (trailingShowMore(tree, servedLibrary) != null) {
            tree.revealMore(servedLibrary);
            say(String.format("↳ double-clicked 'show more' (%d): revealed another window", ++step));
            report(tree, servedLibrary, writers.size());
        }

        // 5) Fully revealed: exactly the writers, all flat direct children, and the ShowMore is gone.
        assertEquals(WRITERS, tree.childCount(servedLibrary), "fully revealed: exactly the writers, no 'show more'");
        assertNull(tree.child(servedLibrary, WRITERS), "nothing past the last real writer");
        for (Object writer : writers) {
            assertSame(servedLibrary, tree.parent(writer), "every writer's tree parent is the library itself — flat");
        }
        say("");
        say(String.format("done: %,d writers, all direct children of the library, revealed in %d windows", WRITERS, step + 1));
    }

    /** Print the container's current row shape: how many real children are shown, and the trailing "N more…" if any. */
    private static void report(LazyTreeModel tree, Object container, int total) {
        ShowMore more = trailingShowMore(tree, container);
        int shown = more != null ? tree.childCount(container) - 1 : tree.childCount(container);
        String tail = more != null ? String.format(" + [ %s ]", showMoreLabel(more)) : " (no 'show more' — fully revealed)";
        say(String.format("   rows: %,d of %,d writers shown as direct children%s", shown, total, tail));
    }

    /** The ShowMore in the container's last slot, or {@code null} once everything is revealed. */
    private static ShowMore trailingShowMore(LazyTreeModel tree, Object container) {
        int count = tree.childCount(container);
        return count > 0 && tree.child(container, count - 1) instanceof ShowMore more ? more : null;
    }

    /** Exactly what the RCP label provider renders for a ShowMore row, mirrored here for the demo narration. */
    private static String showMoreLabel(ShowMore more) {
        return String.format("%,d more…", more.remaining());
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
        System.out.println(line.isEmpty() ? "" : "[show-more] " + line);
    }

    /**
     * A transparent {@link HttpClient} that prints each request's method + path (+ request body size) and the response
     * status as it crosses the wire, then delegates to a real client — so the share/checkout round-trips are visibly
     * going over TCP to the embedded {@link RepositoryHttpServer}, not stubbed.
     */
    private static final class WireLoggingHttpClient extends HttpClient {
        private final HttpClient delegate;

        WireLoggingHttpClient(HttpClient delegate) {
            this.delegate = delegate;
        }

        @Override
        public <T> HttpResponse<T> send(HttpRequest request, BodyHandler<T> responseBodyHandler)
                throws java.io.IOException, InterruptedException {
            long bytes = request.bodyPublisher().map(HttpRequest.BodyPublisher::contentLength).orElse(0L);
            System.out.printf("[wire]  >> %-4s %s%s%n", request.method(), request.uri().getPath(),
                    bytes > 0 ? " (" + bytes + " bytes)" : "");
            HttpResponse<T> response = delegate.send(request, responseBodyHandler);
            System.out.printf("[wire]  << %d  %s %s%n", response.statusCode(), request.method(), request.uri().getPath());
            return response;
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, BodyHandler<T> handler) {
            return delegate.sendAsync(request, handler);
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, BodyHandler<T> handler,
                PushPromiseHandler<T> pushPromiseHandler) {
            return delegate.sendAsync(request, handler, pushPromiseHandler);
        }

        @Override public Optional<CookieHandler> cookieHandler() { return delegate.cookieHandler(); }
        @Override public Optional<Duration> connectTimeout() { return delegate.connectTimeout(); }
        @Override public Redirect followRedirects() { return delegate.followRedirects(); }
        @Override public Optional<ProxySelector> proxy() { return delegate.proxy(); }
        @Override public SSLContext sslContext() { return delegate.sslContext(); }
        @Override public SSLParameters sslParameters() { return delegate.sslParameters(); }
        @Override public Optional<Authenticator> authenticator() { return delegate.authenticator(); }
        @Override public Version version() { return delegate.version(); }
        @Override public Optional<Executor> executor() { return delegate.executor(); }
    }
}
