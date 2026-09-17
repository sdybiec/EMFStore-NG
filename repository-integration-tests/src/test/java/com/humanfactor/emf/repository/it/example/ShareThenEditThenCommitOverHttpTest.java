package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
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
import com.humanfactor.emf.repository.version.VersionId;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.net.http.HttpResponse.PushPromiseHandler;
import java.nio.file.Path;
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
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reproduces — and pins the fix for — the "Nothing to commit" report, end to end over real HTTP through the actual
 * reflective-editor machinery. The sequence the user hit: a model is opened in the editor (the {@link
 * NotificationChangeRecorder} installs on the project's live {@link ProjectSpace}), the project is <b>Shared</b> to the
 * server, then the user edits (adds/removes writers) and Commits.
 *
 * <p>The bug was that Share used to swap the project's live space out from under the open editor for a brand-new one:
 * the recorder kept writing to the discarded space while Commit resolved a fresh, empty one, so the just-made edits
 * were invisible ("Nothing to commit"). {@link WorkspaceView#share} now promotes an existing LOCAL project <em>in
 * place</em> — same node, same space — so an edit recorded after the Share is committed over the wire. Every share,
 * commit and checkout below is a real request to a {@link RepositoryHttpServer}.
 */
class ShareThenEditThenCommitOverHttpTest {

    private static final String PROJECT = "gutenberg-library";
    private static final int WRITERS = 200;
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
    void editsMadeInAnOpenEditorAfterSharingAreCommittedOverTheWire(@TempDir Path root) {
        EmfModelMapper mapper = new EmfModelMapper();
        EPackage library = libraryMetamodel();

        // 1) Import a Gutenberg library as a LOCAL project in a durable workspace.
        XMIResource authored = (XMIResource) mapper.newResourceSet(library)
                .createResource(org.eclipse.emf.common.util.URI.createURI("gutenberg.library"));
        buildLibrary(library, authored, WRITERS);
        Project structured = mapper.toStructuredProject(authored, PROJECT, library.getNsURI());

        WorkspaceView workspace = WorkspaceView.atRoot(root);
        workspace.restore();
        ProjectSpaceView local = workspace.createLocal(PROJECT, PROJECT, structured);
        say("imported a LOCAL project with " + WRITERS + " writers: " + local);

        // 2) Open Model: materialize the live resource off the local space and install the change recorder on it —
        //    exactly what the reflective editor does. The recorder is now bound to THIS ProjectSpace instance.
        ProjectSpace editorSpace = local.open();
        XMIResource live = mapper.toResource(EmfModelMapper.domainOnly(editorSpace.project()), library,
                mapper.newResourceSet(library), org.eclipse.emf.common.util.URI.createURI(PROJECT));
        NotificationChangeRecorder recorder = new NotificationChangeRecorder(live);
        recorder.install(editorSpace);
        assertFalse(editorSpace.hasPendingOperations(), "a freshly opened editor starts with nothing pending");
        say("opened the editor; recorder installed on the live space");

        // 3) Share over HTTP while the editor is open — the order that stranded edits before the fix.
        RepositoryHttpClient alice = login("alice");
        VersionId root0 = alice.share(PROJECT, editorSpace.project(), LOG);
        ProjectSpaceView shared = workspace.share(PROJECT, PROJECT, editorSpace.project(), root0, new ServerRef("srv"));
        say("shared to the server at " + root0.value() + " → " + shared.state());
        assertTrue(shared.state() == ProjectState.SHARED, "the project is now SHARED");
        assertSame(editorSpace, shared.open(),
                "Share kept the editor's live space — it was NOT orphaned onto a new one");

        // 4) Edit in the still-open editor: add a writer + rename one. The EContentAdapter turns each EMF change into
        //    a recorded operation on the SAME space the editor was opened against.
        EObject libraryRoot = live.getContents().get(0);
        addWriter(library, libraryRoot, "Ada Lovelace");
        renameFirstWriter(library, libraryRoot, "Renamed Writer");
        assertTrue(editorSpace.hasPendingOperations(),
                "edits made in the open editor after the Share were recorded onto its live space");
        say("edited in the editor → pending ops: " + editorSpace.pendingOperations().size());

        // 5) Commit over the wire, resolving the node exactly as CommitHandler does (project.open()) — and it sees the
        //    edits. Before the fix this reported NOTHING_TO_COMMIT because Commit read a different, empty space.
        CommitResult committed = new CommitViewModel(PROJECT, new ControllerSyncGateway(alice, shared.open()))
                .commit("alice", "add and rename a writer");
        say("commit over HTTP: " + committed.status() + " → " + committed.newVersion().value());
        assertTrue(committed.isCommitted(), "the editor's edits are committed — not reported as 'nothing to commit'");
        assertNotEquals(root0, committed.newVersion(), "the commit advanced the version past the shared root");

        // 6) A fresh checkout from the server proves the added writer really landed on the wire.
        CheckoutResult fresh = login("alice").checkout(PROJECT, Branch.DEFAULT);
        long writersOnServer = countWriters(fresh.project());
        say("fresh checkout sees " + writersOnServer + " writers on the server");
        assertTrue(writersOnServer == WRITERS + 1, "the writer added in the editor after Share is on the server");
        editorSpace.close();
        local.close();
        shared.close();
    }

    private static long countWriters(Project project) {
        long writers = 0;
        for (com.humanfactor.emf.repository.model.ModelElementId id : project.elementIds()) {
            if ("Writer".equals(project.element(id).type())) {
                writers++;
            }
        }
        return writers;
    }

    // ---- editor-style mutations that drive the recorder through the EContentAdapter ----

    private static void addWriter(EPackage library, EObject libraryRoot, String name) {
        EClass writerClass = (EClass) library.getEClassifier("Writer");
        EAttribute writerName = (EAttribute) writerClass.getEStructuralFeature("name");
        EReference writersRef = (EReference) ((EClass) library.getEClassifier("Library")).getEStructuralFeature("writers");
        EObject writer = EcoreUtil.create(writerClass);
        writer.eSet(writerName, name);
        @SuppressWarnings("unchecked")
        List<EObject> writers = (List<EObject>) libraryRoot.eGet(writersRef);
        writers.add(writer);
    }

    private static void renameFirstWriter(EPackage library, EObject libraryRoot, String name) {
        EClass writerClass = (EClass) library.getEClassifier("Writer");
        EAttribute writerName = (EAttribute) writerClass.getEStructuralFeature("name");
        EReference writersRef = (EReference) ((EClass) library.getEClassifier("Library")).getEStructuralFeature("writers");
        @SuppressWarnings("unchecked")
        List<EObject> writers = (List<EObject>) libraryRoot.eGet(writersRef);
        writers.get(0).eSet(writerName, name);
    }

    // ---- fixtures (a small library metamodel + instance) ----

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

    private static void buildLibrary(EPackage library, XMIResource resource, int writers) {
        EClass libraryClass = (EClass) library.getEClassifier("Library");
        EClass writerClass = (EClass) library.getEClassifier("Writer");
        EAttribute writerName = (EAttribute) writerClass.getEStructuralFeature("name");
        EReference writersRef = (EReference) libraryClass.getEStructuralFeature("writers");
        EObject libraryRoot = EcoreUtil.create(libraryClass);
        resource.getContents().add(libraryRoot);
        resource.setID(libraryRoot, "library");
        @SuppressWarnings("unchecked")
        List<EObject> list = (List<EObject>) libraryRoot.eGet(writersRef);
        for (int i = 0; i < writers; i++) {
            EObject w = EcoreUtil.create(writerClass);
            w.eSet(writerName, "Writer " + i);
            list.add(w);
            resource.setID(w, "w" + i);
        }
    }

    private RepositoryHttpClient login(String user) {
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, new WireLoggingHttpClient(HttpClient.newHttpClient()));
        client.login(user, "pw");
        return client;
    }

    /**
     * A transparent {@link HttpClient} that prints each request's method + path (+ request body size) and the response
     * status as it crosses the wire, then delegates to a real client. It exists only to make the HTTP round-trips of
     * share / commit / checkout visible in the test log — the traffic is genuinely going over TCP to the embedded
     * {@link RepositoryHttpServer}, not stubbed.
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

    private static void say(String line) {
        System.out.println("[share-edit-commit] " + line);
    }
}
