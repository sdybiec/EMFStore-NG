package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.client.workspace.directory.DirectoryFacade;
import com.humanfactor.emf.repository.client.workspace.directory.FolderDeletePolicy;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.samples.SampleLibrary;
import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.model.ModelElementId;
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
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end check of the Workbench onboarding the user drives: <b>import the bundled sample library, then share it
 * to a server</b>. Uses the shipped {@link SampleLibrary} provisioner to register the metamodels and build the
 * structured project (the Import step), then shares it over a real HTTP server through {@link RepositoryHttpClient}
 * — exactly the {@code client.share} call the RCP's {@code ShareActions.shareLocal} makes. Verifies v0 is minted and
 * a checkout round-trips a browsable model node (the reserved structure survives the wire) with its domain intact.
 */
class SampleLibraryShareOverHttpTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share sample");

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
    void importsTheSampleLibraryAndSharesItToTheServer() {
        // 1) Import the sample: register the bundled metamodels and build the structured local project.
        SampleLibrary sample = new SampleLibrary();
        MetamodelRegistry registry = new MetamodelRegistry();
        sample.register(registry);
        Project local = sample.toProject(registry);

        // 2) Share it — the exact client.share the RCP's ShareActions.shareLocal makes.
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        client.login("alice", "pw");
        VersionId root = client.share(SampleLibrary.DEFAULT_PROJECT_ID, local, LOG);
        assertNotNull(root, "share mints a root version");

        // 3) It is on the server: history has the shared version.
        List<?> history = client.history(SampleLibrary.DEFAULT_PROJECT_ID, Branch.DEFAULT);
        assertFalse(history.isEmpty(), "the shared project has history on the server");

        // 4) A checkout round-trips a browsable model node (reserved structure survived the wire) + domain intact.
        CheckoutResult checkout = client.checkout(SampleLibrary.DEFAULT_PROJECT_ID, Branch.DEFAULT);
        Project served = checkout.project();
        DirectoryFacade directory = new DirectoryFacade(new ProjectSpace(SampleLibrary.DEFAULT_PROJECT_ID, served));
        List<DirNode> top = directory.list("");
        assertEquals(1, top.size(), "one browsable model node under the shared project");
        assertEquals(NodeKind.MODEL, top.get(0).kind());
        assertEquals(SampleLibrary.MODEL_NAME, top.get(0).name());
        assertTrue(served.contains(ModelElementId.fromString("library")), "the Gutenberg library root round-trips");
    }

    @Test
    void deletingTheModelAndCommittingRemovesItForAFreshCheckout() {
        // Import + share the sample library.
        SampleLibrary sample = new SampleLibrary();
        MetamodelRegistry registry = new MetamodelRegistry();
        sample.register(registry);
        Project local = sample.toProject(registry);
        RepositoryHttpClient author = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        author.login("alice", "pw");
        author.share(SampleLibrary.DEFAULT_PROJECT_ID, local, LOG);

        // The author checks out a committable space; the model node is browsable.
        CheckoutResult checkout = author.checkout(SampleLibrary.DEFAULT_PROJECT_ID, Branch.DEFAULT);
        ProjectSpace space = new ProjectSpace(
                SampleLibrary.DEFAULT_PROJECT_ID, checkout.project(), checkout.version());
        DirectoryFacade directory = new DirectoryFacade(space);
        List<DirNode> before = directory.list("");
        assertEquals(1, before.size(), "the model node is present before deletion");
        ModelElementId modelNode = before.get(0).id();

        // Delete Model (DeleteModelHandler's op) then Commit (CommitHandler's path over the wire).
        directory.delete(modelNode, FolderDeletePolicy.REQUIRE_EMPTY);
        CommitViewModel commit = new CommitViewModel(
                SampleLibrary.DEFAULT_PROJECT_ID, new ControllerSyncGateway(author, space));
        CommitResult result = commit.commit("alice", "delete the model");
        assertEquals(CommitResult.Status.COMMITTED, result.status(), "the deletion commits");

        // A fresh checkout elsewhere no longer sees the model — the deletion propagated over the wire.
        RepositoryHttpClient other = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        other.login("alice", "pw");
        CheckoutResult fresh = other.checkout(SampleLibrary.DEFAULT_PROJECT_ID, Branch.DEFAULT);
        DirectoryFacade freshDirectory = new DirectoryFacade(new ProjectSpace(
                SampleLibrary.DEFAULT_PROJECT_ID, fresh.project(), fresh.version()));
        assertTrue(freshDirectory.list("").isEmpty(), "the deleted model is gone for a fresh checkout");
        space.close();
    }

    @Test
    void addingANewModelAndCommittingShowsItForAFreshCheckout() {
        // Import + share the sample library (starts with one model node).
        SampleLibrary sample = new SampleLibrary();
        MetamodelRegistry registry = new MetamodelRegistry();
        sample.register(registry);
        Project local = sample.toProject(registry);
        RepositoryHttpClient author = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        author.login("alice", "pw");
        author.share(SampleLibrary.DEFAULT_PROJECT_ID, local, LOG);

        // The author checks out a committable space and adds a NEW empty model of the Library metamodel.
        CheckoutResult checkout = author.checkout(SampleLibrary.DEFAULT_PROJECT_ID, Branch.DEFAULT);
        ProjectSpace space = new ProjectSpace(
                SampleLibrary.DEFAULT_PROJECT_ID, checkout.project(), checkout.version());
        assertEquals(1, new DirectoryFacade(space).list("").size(), "the sample starts with one model");

        EPackage library = registry.resolve(SampleLibrary.LIBRARY_NS).orElseThrow();
        EClass libraryClass = (EClass) library.getEClassifier("Library");
        EmfModelMapper.addEmptyModel(space, library, libraryClass, "", "Second Library"); // NewModelHandler's op

        CommitViewModel commit = new CommitViewModel(
                SampleLibrary.DEFAULT_PROJECT_ID, new ControllerSyncGateway(author, space));
        CommitResult result = commit.commit("alice", "add a second model");
        assertEquals(CommitResult.Status.COMMITTED, result.status(), "the new model commits");

        // A fresh checkout elsewhere sees both models — the addition propagated over the wire.
        RepositoryHttpClient other = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        other.login("alice", "pw");
        CheckoutResult fresh = other.checkout(SampleLibrary.DEFAULT_PROJECT_ID, Branch.DEFAULT);
        List<DirNode> models = new DirectoryFacade(new ProjectSpace(
                SampleLibrary.DEFAULT_PROJECT_ID, fresh.project(), fresh.version())).list("");
        assertEquals(2, models.size(), "both models are present for a fresh checkout");
        assertTrue(models.stream().anyMatch(n -> n.name().equals("Second Library")),
                "the newly-created model is visible after a fresh checkout");
        space.close();
    }
}
