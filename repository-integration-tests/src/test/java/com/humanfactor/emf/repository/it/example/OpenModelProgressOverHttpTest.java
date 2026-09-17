package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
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
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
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
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.provider.ITreeItemContentProvider;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.eclipse.emf.edit.provider.resource.ResourceItemProviderAdapterFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Open Model's off-UI-thread materialization, shown over a real HTTP server. A large Gutenberg library is shared and
 * checked out <em>over the wire</em> into a durable workspace, then "opened" the way the reflective editor now does:
 * the expensive work — reading the checked-out snapshot and building the EMF resource ({@code
 * ReflectiveModelEditor.materialize}) — runs on a background thread, exactly as the Open Model handler runs it under
 * {@code IProgressService.busyCursorWhile} (which forks off the UI thread). This test stands in for the SWT progress
 * dialog: it proves the materialization runs off the caller ("UI") thread, that the caller stays free while it runs,
 * and that the built resource is then adopted with the tree rooted at the model — the editor's createPartControl step.
 */
class OpenModelProgressOverHttpTest {

    private static final String PROJECT = "gutenberg-library";
    private static final int WRITERS = 12_000; // large enough that materializing is real work, not instant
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
    void openModelMaterializesOffTheUiThreadWhileTheCallerStaysFree(@TempDir Path root) throws Exception {
        EmfModelMapper mapper = new EmfModelMapper();
        EPackage library = libraryMetamodel();

        // 1) Build a large library, share it and check it out over HTTP into a durable workspace, then "restart".
        XMIResource authored = (XMIResource) mapper.newResourceSet(library)
                .createResource(org.eclipse.emf.common.util.URI.createURI("gutenberg.library"));
        buildLibrary(library, authored, WRITERS);
        Project structured = mapper.toStructuredProject(authored, PROJECT, library.getNsURI());
        RepositoryHttpClient alice = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        alice.login("alice", "pw");
        alice.share(PROJECT, structured, LOG);

        WorkspaceView workspace = WorkspaceView.atRoot(root);
        workspace.restore();
        CheckoutResult checkout = alice.checkout(PROJECT, Branch.DEFAULT);
        workspace.checkout(PROJECT, PROJECT, checkout, new ServerRef("srv"));
        workspace.persist();
        WorkspaceView restarted = WorkspaceView.atRoot(root);
        restarted.restore();
        ProjectSpaceView node = restarted.project(PROJECT).orElseThrow();
        assertFalse(node.isOpen(), "a restored checkout starts unopened, like a project at launch");
        say("checked out " + PROJECT + " over HTTP; node unopened");

        // 2) Open Model: materialize (open the snapshot + build the EMF resource) OFF the caller thread — exactly what
        //    ReflectiveModelEditor.materialize does inside busyCursorWhile's forked runnable.
        Thread uiThread = Thread.currentThread();
        AtomicReference<String> workerThread = new AtomicReference<>();
        CountDownLatch materializing = new CountDownLatch(1);
        ExecutorService progress = Executors.newSingleThreadExecutor(r -> new Thread(r, "open-model-progress"));
        Future<XMIResource> built = progress.submit(() -> {
            workerThread.set(Thread.currentThread().getName());
            say("[progress] Opening " + PROJECT + "… on thread \"" + Thread.currentThread().getName() + "\"");
            materializing.countDown();
            ProjectSpace space = node.open(); // the snapshot read (durable, from the over-the-wire checkout)
            XMIResource resource = mapper.toResource(EmfModelMapper.domainOnly(space.project()), library,
                    mapper.newResourceSet(library), org.eclipse.emf.common.util.URI.createURI(PROJECT));
            say("[progress] built the model resource (" + resource.getContents().get(0).eContents().size() + " writers)");
            return resource;
        });
        progress.shutdown();

        // 3) The caller ("UI") thread is free while the model materializes off-thread — it keeps doing work.
        materializing.await();
        long pumped = 0;
        while (!built.isDone()) {
            pumped++; // stands in for the UI thread dispatching events instead of being blocked in open()
        }
        say("caller thread ran " + pumped + " iterations while materializing off-thread — never blocked");

        // 4) Adopt on the caller thread — the editor's wireLiveResource + createPartControl: the tree roots at the model.
        XMIResource resource = built.get();
        assertNotEquals(uiThread.getName(), workerThread.get(), "materialize ran off the UI thread");
        EObject domainRoot = resource.getContents().get(0);
        assertEquals(WRITERS, domainRoot.eContents().size(), "every writer materialized from the over-the-wire checkout");
        assertEquals(library, domainRoot.eClass().getEPackage(), "the root is an instance of the checked-out metamodel");

        ComposedAdapterFactory adapterFactory = new ComposedAdapterFactory();
        adapterFactory.addAdapterFactory(new ResourceItemProviderAdapterFactory());
        adapterFactory.addAdapterFactory(new ReflectiveItemProviderAdapterFactory());
        try {
            ITreeItemContentProvider provider =
                    (ITreeItemContentProvider) adapterFactory.adapt(resource, ITreeItemContentProvider.class);
            assertEquals(List.of(domainRoot), new ArrayList<>(provider.getElements(resource)),
                    "the adopted resource roots the editor tree at the model — no work left on the UI thread");
        } finally {
            adapterFactory.dispose();
        }
        assertTrue(node.isOpen(), "the project space stayed open for the editor to edit");
        say("adopted on the caller thread — tree roots at the library; Open Model complete");
        node.close();
    }

    // ---- fixtures ----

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

    private static void say(String line) {
        System.out.println("[open-model] " + line);
    }
}
