package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.mapping.ProjectMetamodel;
import com.humanfactor.emf.repository.clientkit.samples.SampleLibrary;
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

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.provider.ITreeItemContentProvider;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.eclipse.emf.edit.provider.resource.ResourceItemProviderAdapterFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end verification that a model's metamodel actually loads on <b>Open Model</b>, over a real HTTP server.
 * Reproduces the production Open Model path headlessly, step for step:
 *
 * <ol>
 *   <li>register the bundled sample metamodels — the Library metamodel and the Person metamodel it references —
 *       exactly as {@code MetamodelStartup} does at launch ({@link SampleLibrary#register});</li>
 *   <li>map the {@code gutenberg.library} instance to a structured {@link Project} whose {@code Model} node records
 *       its metamodel URI ({@link Structure#METAMODEL_NS_URI}), then share it and check it out <em>over the wire</em>
 *       into a durable workspace, and "restart" so the {@link ProjectSpaceView} is unopened;</li>
 *   <li>read the recorded metamodel URI off the {@code Model} node — {@code OpenModelHandler.recordedMetamodelNsUri};</li>
 *   <li>resolve it through the registry — {@code RegistryMetamodelResolver} — proving the metamodel is loaded and
 *       resolvable (no prompt, no "Metamodel is not registered");</li>
 *   <li>materialize the domain into an EMF {@link XMIResource} against the resolved {@link EPackage} —
 *       {@code ReflectiveModelEditor.buildLiveResource} — proving the model loads with real content;</li>
 *   <li>drive the editor's Resource-aware adapter factory over that resource — {@code createPartControl} — proving
 *       the tree roots at the model rather than crashing.</li>
 * </ol>
 */
class OpenModelMetamodelOverHttpTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");

    private RepositoryHttpServer server;
    private java.net.URI baseUri;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();
        baseUri = java.net.URI.create("http://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void metamodelResolvesAndModelMaterializesOnOpenModelOverTheWire(@TempDir Path root) {
        // (1) Register the sample metamodels — the launch-time registrar's job.
        MetamodelRegistry registry = new MetamodelRegistry();
        Set<String> registered = new SampleLibrary().register(registry);
        assertTrue(registered.contains(SampleLibrary.LIBRARY_NS), "the Library metamodel registered");
        assertTrue(registry.isRegistered(SampleLibrary.LIBRARY_NS), "and resolves by its nsURI");

        // (2) Map → share → check out over HTTP into a durable workspace, then "restart" (node unopened).
        RepositoryHttpClient alice = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        alice.login("alice", "pw");
        Project sample = new SampleLibrary().toProject(registry);
        alice.share(SampleLibrary.DEFAULT_PROJECT_ID, sample, LOG);

        WorkspaceView workspace = WorkspaceView.atRoot(root);
        workspace.restore();
        CheckoutResult checkout = alice.checkout(SampleLibrary.DEFAULT_PROJECT_ID, Branch.DEFAULT);
        workspace.checkout(SampleLibrary.DEFAULT_PROJECT_ID, SampleLibrary.DEFAULT_PROJECT_ID, checkout,
                new ServerRef("srv"));
        workspace.persist();

        WorkspaceView restarted = WorkspaceView.atRoot(root);
        restarted.restore();
        ProjectSpaceView node = restarted.project(SampleLibrary.DEFAULT_PROJECT_ID).orElseThrow();

        // (3) OpenModelHandler.recordedMetamodelNsUri: read the metamodel URI off the Model node.
        DirNode model = node.list("").stream()
                .filter(n -> n.kind() == NodeKind.MODEL).findFirst().orElseThrow();
        assertEquals(SampleLibrary.MODEL_NAME, model.name());
        Project checkedOut = node.open().project();
        Object recorded = checkedOut.element(model.id()).getAttribute(Structure.METAMODEL_NS_URI);
        assertEquals(SampleLibrary.LIBRARY_NS, recorded,
                "the recorded metamodel URI survived share + checkout over the wire");

        // (4) RegistryMetamodelResolver: the recorded metamodel actually loads (opens with no prompt).
        EPackage metamodel = registry.resolve((String) recorded)
                .orElseThrow(() -> new AssertionError("Metamodel is not registered: " + recorded));
        assertEquals(SampleLibrary.LIBRARY_NS, metamodel.getNsURI());

        // (5) ReflectiveModelEditor.buildLiveResource: materialize the domain against the resolved metamodel.
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(metamodel);
        XMIResource resource = mapper.toResource(
                EmfModelMapper.domainOnly(checkedOut), metamodel, resourceSet, URI.createURI(SampleLibrary.MODEL_NAME));
        assertFalse(resource.getContents().isEmpty(), "the model materialized with real domain content");
        EObject domainRoot = resource.getContents().get(0);
        assertEquals(metamodel, domainRoot.eClass().getEPackage(),
                "the domain root is an instance of the loaded metamodel");

        // (6) createPartControl: the Resource-aware adapter factory roots the tree at the model (no ClassCastException).
        ComposedAdapterFactory adapterFactory = new ComposedAdapterFactory();
        adapterFactory.addAdapterFactory(new ResourceItemProviderAdapterFactory());
        adapterFactory.addAdapterFactory(new ReflectiveItemProviderAdapterFactory());
        try {
            ITreeItemContentProvider provider =
                    (ITreeItemContentProvider) adapterFactory.adapt(resource, ITreeItemContentProvider.class);
            assertEquals(List.of(domainRoot), new ArrayList<>(provider.getElements(resource)),
                    "the editor tree roots at the materialized model");
        } finally {
            adapterFactory.dispose();
        }
        node.close();
    }

    @Test
    void shareRecordsTheProjectMetamodelIdSoOpenVersionNeedsNoPrompt() {
        // Regression for the Open Version prompt (ADR 0008): sharing the mapped sample must persist its metamodel id,
        // so the History Browser's Open Version resolves it with no prompt. Drives the exact Share sequence: derive the
        // id from the project structure (ProjectMetamodel.idOf, as ShareActions does) and pass it to client.share.
        MetamodelRegistry registry = new MetamodelRegistry();
        new SampleLibrary().register(registry);
        Project sample = new SampleLibrary().toProject(registry);

        RepositoryHttpClient alice = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        alice.login("alice", "pw");
        String derived = ProjectMetamodel.idOf(sample);
        assertEquals(SampleLibrary.LIBRARY_NS, derived, "the sample's metamodel id is derivable from its structure");

        alice.share(SampleLibrary.DEFAULT_PROJECT_ID, sample, LOG, derived);

        assertEquals(SampleLibrary.LIBRARY_NS, alice.metamodelOf(SampleLibrary.DEFAULT_PROJECT_ID),
                "the metamodel id persisted at share time reads back — Open Version resolves it, no prompt");
    }
}
