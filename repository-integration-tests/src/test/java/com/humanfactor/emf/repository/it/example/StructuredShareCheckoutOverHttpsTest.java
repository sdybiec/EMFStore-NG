package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.ResourcePerModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.ResourcePerModelMapper.ProjectLayout;
import com.humanfactor.emf.repository.emf.StructuredEmfRepository;
import com.humanfactor.emf.repository.emf.StructuredEmfRepository.Checkout;
import com.humanfactor.emf.repository.emf.StructuredEmfRepository.IncrementalCheckout;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;

import javax.net.ssl.SSLContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The structured share/checkout flow ({@link StructuredEmfRepository}) run <b>over the network</b>: a client
 * shares its resource-per-model workspace and checks it back out through the JSON/HTTPS transport, the same
 * per-model split arriving on the far side. Because both the in-process service and the remote client share
 * the share/checkout contract, the structured bridge runs unchanged over the wire — the point of the
 * {@code RepositoryHttpClient} overload.
 */
class StructuredShareCheckoutOverHttpsTest {

    private static final String CATALOG_NS = "http://www.humanfactor.com/Catalog/1.0.0";
    private static final String ROOT = "structure-root";
    private static final String FICTION = "folder-fiction";
    private static final String CLASSICS = "folder-classics";
    private static final String GRIMM = "model-grimm";
    private static final String ANDERSEN = "model-andersen";
    private static final String GRIMM_LIB = "grimm-lib";
    private static final String JACOB = "grimm-jacob";
    private static final String TALES = "grimm-tales";
    private static final String COLLAB = "grimm-collab";
    private static final String ANDERSEN_LIB = "andersen-lib";
    private static final String HANS = "andersen-hans";
    private static final String MERMAID = "andersen-mermaid";

    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");
    private final StructuredEmfRepository repo = new StructuredEmfRepository();
    private final ResourcePerModelMapper perModel = new ResourcePerModelMapper();
    private EmfModelMapper mapper;
    private SSLContext tls;
    private RepositoryHttpServer server;
    private RepositoryHttpClient client;

    @BeforeEach
    void securedHttpsServer() throws Exception {
        mapper = new EmfModelMapper();
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0, tls).start();
        client = RepositoryHttpClient.https(java.net.URI.create("https://localhost:" + server.port()), tls);
        client.login("alice", "pw");
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void aStructuredWorkspaceSharesAndChecksOutOverTheWire() throws Exception {
        // Client builds its structured workspace and shares it over HTTPS (alice becomes the owner).
        ResourceSet workspace = catalogResourceSet();
        ProjectLayout layout = perModel.write(unifiedProject(), workspace, structurePkg(workspace), URI.createURI("vellum:/ws"));
        VersionId shared = repo.share(client, "library", workspace, layout.structureUri(), log);

        // A fresh checkout over the wire lands split the same way, cross-model author edge included.
        ResourceSet checkoutRs = catalogResourceSet();
        Checkout checkout = repo.checkout(client, "library", checkoutRs, structurePkg(checkoutRs), URI.createURI("vellum:/client"));

        assertEquals(shared, checkout.version());
        assertEquals(URI.createURI("vellum:/client/Fiction/Grimm.xmi"), checkout.layout().modelUris().get(id(GRIMM)));
        assertEquals(URI.createURI("vellum:/client/Fiction/Classics/Andersen.xmi"),
                checkout.layout().modelUris().get(id(ANDERSEN)));

        Project restored = perModel.read(checkoutRs, checkout.layout());
        assertEquals("The Little Mermaid", restored.element(id(MERMAID)).getAttribute("title"));
        assertEquals(List.of(id(HANS)), restored.element(id(COLLAB)).references("author")); // cross-model over the wire
    }

    @Test
    void anIncrementalCheckoutRewritesOnlyTheChangedModelOverTheWire() throws Exception {
        // Share and take a baseline checkout over HTTPS.
        ResourceSet workspace = catalogResourceSet();
        ProjectLayout layout = perModel.write(unifiedProject(), workspace, structurePkg(workspace), URI.createURI("vellum:/ws"));
        repo.share(client, "library", workspace, layout.structureUri(), log);

        ResourceSet v0Rs = catalogResourceSet();
        Checkout v0 = repo.checkout(client, "library", v0Rs, structurePkg(v0Rs), URI.createURI("vellum:/ws"));

        // Edit one book — the Mermaid, in the Andersen model — and commit over the wire.
        List<AbstractOperation> edit = List.of(
                new AttributeOperation(id(MERMAID), "title", "The Little Mermaid", "Den lille Havfrue"));
        VersionId edited = client.commit("library", Branch.DEFAULT, v0.version(),
                new ChangePackage(edit, log), log);

        // Incremental checkout over HTTPS: only the Andersen resource is rewritten; the diff is fetched remotely.
        ResourceSet v1Rs = catalogResourceSet();
        IncrementalCheckout inc = repo.incrementalCheckout(
                client, "library", v1Rs, structurePkg(v1Rs), URI.createURI("vellum:/ws"), v0.version(), v0.layout());

        assertEquals(edited, inc.version());
        assertEquals(Set.of(URI.createURI("vellum:/ws/Fiction/Classics/Andersen.xmi")), inc.rewritten());
        assertEquals(Set.of(URI.createURI("vellum:/ws/project.structure"),
                URI.createURI("vellum:/ws/Fiction/Grimm.xmi")), inc.reused());
        assertTrue(inc.removed().isEmpty());
        assertEquals("Den lille Havfrue",
                perModel.read(v1Rs, inc.layout()).element(id(MERMAID)).getAttribute("title"));
    }

    @Test
    void anIncrementalUpdateReplaysTheDeltaOverTheRemoteEndpoint() throws Exception {
        // Share, then materialize a working checkout at v0.
        ResourceSet src = catalogResourceSet();
        ProjectLayout srcLayout = perModel.write(unifiedProject(), src, structurePkg(src), URI.createURI("vellum:/src"));
        repo.share(client, "library", src, srcLayout.structureUri(), log);

        ResourceSet workspace = catalogResourceSet();
        EPackage structurePkg = structurePkg(workspace);
        Checkout v0 = repo.checkout(client, "library", workspace, structurePkg, URI.createURI("vellum:/ws"));

        // Someone commits an edit to the Mermaid (Andersen model) over the wire.
        List<AbstractOperation> edit = List.of(
                new AttributeOperation(id(MERMAID), "title", "The Little Mermaid", "Den lille Havfrue"));
        VersionId edited = client.commit("library", Branch.DEFAULT, v0.version(), new ChangePackage(edit, log), log);

        // Update the workspace IN PLACE through the RepositoryEndpoint — no checkout, just headOf + getChanges:
        // the delta is replayed onto the local project and only the Andersen resource is rewritten.
        RepositoryEndpoint endpoint = client;
        IncrementalCheckout inc = repo.incrementalUpdate(
                endpoint, "library", workspace, structurePkg, URI.createURI("vellum:/ws"), v0.version(), v0.layout());

        assertEquals(edited, inc.version());
        assertEquals(Set.of(URI.createURI("vellum:/ws/Fiction/Classics/Andersen.xmi")), inc.rewritten());
        assertEquals(Set.of(URI.createURI("vellum:/ws/project.structure"),
                URI.createURI("vellum:/ws/Fiction/Grimm.xmi")), inc.reused());
        assertTrue(inc.removed().isEmpty());

        // The in-place workspace now carries the delta.
        assertEquals("Den lille Havfrue",
                perModel.read(workspace, inc.layout()).element(id(MERMAID)).getAttribute("title"));
    }

    // ---- fixture ---------------------------------------------------------------

    private ResourceSet catalogResourceSet() throws Exception {
        ResourceSet rs = mapper.newResourceSet();
        mapper.loadMetamodel(rs, ecore("catalog.ecore"));
        return rs;
    }

    private EPackage structurePkg(ResourceSet rs) throws Exception {
        return mapper.loadMetamodel(rs, ecore("structure.ecore")).get(0);
    }

    private Project unifiedProject() {
        InMemoryProject p = new InMemoryProject();
        node(p, ROOT, "ProjectStructure", "name", "/", "schemaVersion", "1.0.0");
        folder(p, FICTION, "Fiction", ROOT);
        folder(p, CLASSICS, "Classics", FICTION);
        model(p, GRIMM, "Grimm", FICTION, GRIMM_LIB);
        model(p, ANDERSEN, "Andersen", CLASSICS, ANDERSEN_LIB);

        library(p, GRIMM_LIB, "Grimm Library", List.of(JACOB), List.of(TALES, COLLAB));
        node(p, JACOB, "Writer", "name", "Jacob Grimm");
        book(p, TALES, "Fairy Tales", JACOB);
        book(p, COLLAB, "A Collaboration", HANS); // cross-model author

        library(p, ANDERSEN_LIB, "Andersen Library", List.of(HANS), List.of(MERMAID));
        node(p, HANS, "Writer", "name", "Hans Andersen");
        book(p, MERMAID, "The Little Mermaid", HANS);
        return p;
    }

    private ModelElement node(Project p, String id, String type, String... attrs) {
        ModelElement e = ModelElement.create(id(id), type);
        for (int i = 0; i < attrs.length; i += 2) {
            e.setAttribute(attrs[i], attrs[i + 1]);
        }
        p.addElement(e);
        return e;
    }

    private void folder(Project p, String id, String name, String parent) {
        node(p, id, "Folder", "name", name).references("container").add(id(parent));
    }

    private void model(Project p, String id, String name, String parent, String root) {
        ModelElement m = node(p, id, "Model", "name", name, "metamodelNsUri", CATALOG_NS);
        m.references("container").add(id(parent));
        m.references("root").add(id(root));
    }

    private void library(Project p, String id, String name, List<String> writers, List<String> books) {
        ModelElement lib = node(p, id, "Library", "name", name);
        writers.forEach(w -> lib.references("writers").add(id(w)));
        books.forEach(b -> lib.references("books").add(id(b)));
    }

    private void book(Project p, String id, String title, String author) {
        node(p, id, "Book", "title", title).references("author").add(id(author));
    }

    private static ModelElementId id(String value) {
        return ModelElementId.fromString(value);
    }

    private static URI ecore(String name) throws Exception {
        return URI.createFileURI(Path.of(StructuredShareCheckoutOverHttpsTest.class.getResource("/models/" + name)
                .toURI()).toAbsolutePath().toString());
    }
}
