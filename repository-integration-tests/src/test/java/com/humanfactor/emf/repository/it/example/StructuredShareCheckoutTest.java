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
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wires resource-per-model serialization into the repository's <b>share/checkout</b>
 * ({@link StructuredEmfRepository}; design note {@code docs/design/reserved-structure-metamodel.md}). A client
 * holds a structured EMF workspace — a {@code structure} resource plus one resource per model — shares it as
 * one versioned project, and checks the head back out into a fresh workspace split the same way. The server
 * versions the single unified {@link Project} (one history), while the client's on-disk view stays per model.
 *
 * <p>And because the folder tree drives the layout, renaming a model in a commit <em>moves its file</em> on
 * the next checkout — structure is versioned like everything else.
 */
class StructuredShareCheckoutTest {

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
    private EmfModelMapper mapper;
    private RepositoryService service;
    private final StructuredEmfRepository repo = new StructuredEmfRepository();
    private final ResourcePerModelMapper perModel = new ResourcePerModelMapper();

    @BeforeEach
    void repository() {
        mapper = new EmfModelMapper();
        service = new RepositoryService(new InMemoryPersistenceProvider());
    }

    @Test
    void aStructuredWorkspaceSharesAndChecksOutSplitByModel() throws Exception {
        // Client builds a structured workspace (structure resource + one resource per model) and shares it.
        Version shared = shareWorkspace();

        // A fresh client checks the head out into its own workspace, split the same way.
        ResourceSet clientRs = catalogResourceSet();
        EPackage structurePkg = structurePkg(clientRs);
        Checkout checkout = repo.checkout(service, "library", clientRs, structurePkg, URI.createURI("vellum:/client"));

        assertEquals(shared.id(), checkout.version()); // head == what we shared (no commits yet)
        assertEquals(URI.createURI("vellum:/client/Fiction/Grimm.xmi"),
                checkout.layout().modelUris().get(id(GRIMM)));
        assertEquals(URI.createURI("vellum:/client/Fiction/Classics/Andersen.xmi"),
                checkout.layout().modelUris().get(id(ANDERSEN)));

        // The checked-out split resources carry the whole model, cross-model author edge included.
        Project restored = perModel.read(clientRs, checkout.layout());
        assertEquals("The Little Mermaid", restored.element(id(MERMAID)).getAttribute("title"));
        assertEquals(List.of(id(HANS)), restored.element(id(COLLAB)).references("author")); // cross-model
        assertEquals(List.of(id(GRIMM_LIB)), restored.element(id(GRIMM)).references("root"));
    }

    @Test
    void renamingAModelInACommitMovesItsFileOnTheNextCheckout() throws Exception {
        Version shared = shareWorkspace();

        // Rename the Grimm model — a versioned edit to the structure tree.
        List<AbstractOperation> rename = List.of(new AttributeOperation(id(GRIMM), "name", "Grimm", "Brothers Grimm"));
        Version renamed = service.commit("library", Branch.DEFAULT, new ChangePackage(rename, log), log);
        assertTrue(!renamed.id().equals(shared.id()));

        // The next checkout writes the Grimm model's domain content to a file named after the new model name.
        ResourceSet clientRs = catalogResourceSet();
        Checkout checkout = repo.checkout(service, "library", clientRs, structurePkg(clientRs), URI.createURI("vellum:/v2"));

        assertEquals(renamed.id(), checkout.version());
        assertEquals(URI.createURI("vellum:/v2/Fiction/Brothers-Grimm.xmi"),
                checkout.layout().modelUris().get(id(GRIMM)));
        assertEquals("Brothers Grimm", perModel.read(clientRs, checkout.layout()).element(id(GRIMM)).getAttribute("name"));
    }

    @Test
    void theSecuredOverloadEnforcesAuthorization() throws Exception {
        // A secured server: alice and bob authenticate, but only the sharer owns the project.
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("bob", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        SessionId alice = sessions.login(new Credentials("alice", "pw")).id();
        SessionId bob = sessions.login(new Credentials("bob", "pw")).id();

        // Alice shares the structured workspace under her session — she becomes the project's owner.
        ResourceSet workspace = catalogResourceSet();
        ProjectLayout layout = perModel.write(unifiedProject(), workspace, structurePkg(workspace), URI.createURI("vellum:/ws"));
        Version shared = repo.share(secured, alice, "library", workspace, layout.structureUri(), log);

        // Alice checks out under her session — split resources, content intact.
        ResourceSet aliceRs = catalogResourceSet();
        Checkout checkout = repo.checkout(secured, alice, "library", aliceRs, structurePkg(aliceRs), URI.createURI("vellum:/alice"));
        assertEquals(shared.id(), checkout.version());
        assertEquals("The Little Mermaid", perModel.read(aliceRs, checkout.layout()).element(id(MERMAID)).getAttribute("title"));

        // Bob has no role on the project — the secured checkout is refused before any resource is written.
        ResourceSet bobRs = catalogResourceSet();
        EPackage bobStructure = structurePkg(bobRs);
        assertThrows(AccessDeniedException.class,
                () -> repo.checkout(secured, bob, "library", bobRs, bobStructure, URI.createURI("vellum:/bob")));
    }

    @Test
    void theSecuredIncrementalOverloadClassifiesUnderAuthorization() throws Exception {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("bob", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        SessionId alice = sessions.login(new Credentials("alice", "pw")).id();
        SessionId bob = sessions.login(new Credentials("bob", "pw")).id();

        // Alice shares and takes a baseline checkout under her session.
        ResourceSet workspace = catalogResourceSet();
        ProjectLayout layout = perModel.write(unifiedProject(), workspace, structurePkg(workspace), URI.createURI("vellum:/ws"));
        repo.share(secured, alice, "library", workspace, layout.structureUri(), log);

        ResourceSet v0Rs = catalogResourceSet();
        Checkout v0 = repo.checkout(secured, alice, "library", v0Rs, structurePkg(v0Rs), URI.createURI("vellum:/ws"));

        // Edit the Mermaid (Andersen model) and commit.
        List<AbstractOperation> edit = List.of(
                new AttributeOperation(id(MERMAID), "title", "The Little Mermaid", "Den lille Havfrue"));
        Version edited = secured.commit(alice, "library", Branch.DEFAULT, v0.version(),
                new ChangePackage(edit, log), log);

        // The secured incremental checkout rewrites only the edited model — the diff read is authorized too.
        ResourceSet v1Rs = catalogResourceSet();
        IncrementalCheckout inc = repo.incrementalCheckout(
                secured, alice, "library", v1Rs, structurePkg(v1Rs), URI.createURI("vellum:/ws"), v0.version(), v0.layout());

        assertEquals(edited.id(), inc.version());
        assertEquals(Set.of(URI.createURI("vellum:/ws/Fiction/Classics/Andersen.xmi")), inc.rewritten());
        assertEquals(Set.of(URI.createURI("vellum:/ws/project.structure"),
                URI.createURI("vellum:/ws/Fiction/Grimm.xmi")), inc.reused());
        assertTrue(inc.removed().isEmpty());

        // Bob, with no role, is refused before any resource is written.
        ResourceSet bobRs = catalogResourceSet();
        EPackage bobStructure = structurePkg(bobRs);
        assertThrows(AccessDeniedException.class, () -> repo.incrementalCheckout(
                secured, bob, "library", bobRs, bobStructure, URI.createURI("vellum:/bob"), v0.version(), v0.layout()));
    }

    // ---- flow helpers ----------------------------------------------------------

    /** Build a structured workspace, share it as project "library", and return the initial version. */
    private Version shareWorkspace() throws Exception {
        ResourceSet workspace = catalogResourceSet();
        EPackage structurePkg = structurePkg(workspace);
        ProjectLayout layout = perModel.write(unifiedProject(), workspace, structurePkg, URI.createURI("vellum:/ws"));
        return repo.share(service, "library", workspace, layout.structureUri(), log);
    }

    private ResourceSet catalogResourceSet() throws Exception {
        ResourceSet rs = mapper.newResourceSet();
        mapper.loadMetamodel(rs, ecore("catalog.ecore")); // domain package registered
        return rs;
    }

    private EPackage structurePkg(ResourceSet rs) throws Exception {
        return mapper.loadMetamodel(rs, ecore("structure.ecore")).get(0);
    }

    // ---- fixture ---------------------------------------------------------------

    /** Two catalog models in a nested folder tree, with a Grimm book co-authored by Andersen's writer. */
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
        book(p, COLLAB, "A Collaboration", HANS);   // cross-model author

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
        return URI.createFileURI(Path.of(StructuredShareCheckoutTest.class.getResource("/models/" + name)
                .toURI()).toAbsolutePath().toString());
    }
}
