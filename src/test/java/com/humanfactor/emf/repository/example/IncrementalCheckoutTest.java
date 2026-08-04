package com.humanfactor.emf.repository.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.emf.EmfModelMapper;
import com.humanfactor.emf.repository.emf.ResourcePerModelMapper;
import com.humanfactor.emf.repository.emf.ResourcePerModelMapper.ProjectLayout;
import com.humanfactor.emf.repository.emf.StructuredEmfRepository;
import com.humanfactor.emf.repository.emf.StructuredEmfRepository.Checkout;
import com.humanfactor.emf.repository.emf.StructuredEmfRepository.IncrementalCheckout;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryEndpoint;
import com.humanfactor.emf.repository.server.RepositoryService;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Incremental checkout</b> ({@link StructuredEmfRepository#incrementalCheckout}; design note
 * {@code docs/design/reserved-structure-metamodel.md}). Once a client holds a resource-per-model workspace at
 * some version, re-checking out the head classifies each file against the diff: a content edit that touches
 * one model marks only that model's resource as {@code rewritten}, leaving the structure resource and every
 * other model {@code reused} — the client persists one file, not the whole tree.
 *
 * <p>A structural change (renaming a model, which moves its file) is the conservative case: the layout itself
 * moved, so every current resource is rewritten and the vanished file is reported {@code removed}.
 */
class IncrementalCheckoutTest {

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
    private RepositoryService service;

    @BeforeEach
    void repository() {
        mapper = new EmfModelMapper();
        service = new RepositoryService(new InMemoryPersistenceProvider());
    }

    @Test
    void aContentEditRewritesOnlyThatModelsResource() throws Exception {
        Version shared = shareWorkspace();

        // First checkout at v0 — the client's baseline layout.
        ResourceSet v0Rs = catalogResourceSet();
        Checkout v0 = repo.checkout(service, "library", v0Rs, structurePkg(v0Rs), URI.createURI("vellum:/ws"));
        assertEquals(shared.id(), v0.version());

        // Edit one book's title — the Mermaid, which lives in the Andersen model.
        List<AbstractOperation> edit = List.of(
                new AttributeOperation(id(MERMAID), "title", "The Little Mermaid", "Den lille Havfrue"));
        Version edited = service.commit("library", Branch.DEFAULT, new ChangePackage(edit, log), log);

        // Incremental checkout from v0: only the Andersen resource changed.
        ResourceSet v1Rs = catalogResourceSet();
        IncrementalCheckout inc = repo.incrementalCheckout(
                service, "library", v1Rs, structurePkg(v1Rs), URI.createURI("vellum:/ws"), v0.version(), v0.layout());

        assertEquals(edited.id(), inc.version());
        URI structureUri = URI.createURI("vellum:/ws/project.structure");
        URI grimmUri = URI.createURI("vellum:/ws/Fiction/Grimm.xmi");
        URI andersenUri = URI.createURI("vellum:/ws/Fiction/Classics/Andersen.xmi");

        assertEquals(Set.of(andersenUri), inc.rewritten());   // only the edited model's file
        assertEquals(Set.of(structureUri, grimmUri), inc.reused()); // structure + untouched model left alone
        assertTrue(inc.removed().isEmpty());

        // The materialized workspace is still complete and correct.
        assertEquals("Den lille Havfrue",
                perModel.read(v1Rs, inc.layout()).element(id(MERMAID)).getAttribute("title"));
    }

    @Test
    void renamingAModelIsAStructuralChangeThatRewritesEverything() throws Exception {
        Version shared = shareWorkspace();

        ResourceSet v0Rs = catalogResourceSet();
        Checkout v0 = repo.checkout(service, "library", v0Rs, structurePkg(v0Rs), URI.createURI("vellum:/ws"));

        // Rename the Grimm model — its file moves from Grimm.xmi to Brothers-Grimm.xmi.
        List<AbstractOperation> rename = List.of(new AttributeOperation(id(GRIMM), "name", "Grimm", "Brothers Grimm"));
        Version renamed = service.commit("library", Branch.DEFAULT, new ChangePackage(rename, log), log);

        ResourceSet v1Rs = catalogResourceSet();
        IncrementalCheckout inc = repo.incrementalCheckout(
                service, "library", v1Rs, structurePkg(v1Rs), URI.createURI("vellum:/ws"), v0.version(), v0.layout());

        assertEquals(renamed.id(), inc.version());
        URI structureUri = URI.createURI("vellum:/ws/project.structure");
        URI oldGrimmUri = URI.createURI("vellum:/ws/Fiction/Grimm.xmi");
        URI newGrimmUri = URI.createURI("vellum:/ws/Fiction/Brothers-Grimm.xmi");
        URI andersenUri = URI.createURI("vellum:/ws/Fiction/Classics/Andersen.xmi");

        // The layout moved: every current resource is rewritten conservatively...
        assertEquals(Set.of(structureUri, newGrimmUri, andersenUri), inc.rewritten());
        assertTrue(inc.reused().isEmpty());
        // ...and the file the Grimm model used to live in is now stale.
        assertEquals(Set.of(oldGrimmUri), inc.removed());
    }

    @Test
    void anIncrementalUpdateReplaysTheDeltaInPlaceWithoutACheckout() throws Exception {
        // A working checkout at v0, updated in place through the endpoint (no re-fetch of the snapshot).
        shareWorkspace();
        ResourceSet workspace = catalogResourceSet();
        EPackage structurePkg = structurePkg(workspace);
        Checkout v0 = repo.checkout(service, "library", workspace, structurePkg, URI.createURI("vellum:/ws"));

        // Rename the Grimm model — its file moves.
        List<AbstractOperation> rename = List.of(new AttributeOperation(id(GRIMM), "name", "Grimm", "Brothers Grimm"));
        Version renamed = service.commit("library", Branch.DEFAULT, new ChangePackage(rename, log), log);

        // RepositoryService is itself a RepositoryEndpoint: the same update runs in-process, delta-replayed.
        RepositoryEndpoint endpoint = service;
        IncrementalCheckout inc = repo.incrementalUpdate(
                endpoint, "library", workspace, structurePkg, URI.createURI("vellum:/ws"), v0.version(), v0.layout());

        assertEquals(renamed.id(), inc.version());
        URI structureUri = URI.createURI("vellum:/ws/project.structure");
        URI oldGrimmUri = URI.createURI("vellum:/ws/Fiction/Grimm.xmi");
        URI newGrimmUri = URI.createURI("vellum:/ws/Fiction/Brothers-Grimm.xmi");
        URI andersenUri = URI.createURI("vellum:/ws/Fiction/Classics/Andersen.xmi");

        assertEquals(Set.of(structureUri, newGrimmUri, andersenUri), inc.rewritten());
        assertTrue(inc.reused().isEmpty());
        assertEquals(Set.of(oldGrimmUri), inc.removed());
        // The in-place workspace carries the rename, at the new file.
        assertEquals("Brothers Grimm",
                perModel.read(workspace, inc.layout()).element(id(GRIMM)).getAttribute("name"));
    }

    // ---- flow helpers ----------------------------------------------------------

    private Version shareWorkspace() throws Exception {
        ResourceSet workspace = catalogResourceSet();
        EPackage structurePkg = structurePkg(workspace);
        ProjectLayout layout = perModel.write(unifiedProject(), workspace, structurePkg, URI.createURI("vellum:/src"));
        return repo.share(service, "library", workspace, layout.structureUri(), log);
    }

    private ResourceSet catalogResourceSet() throws Exception {
        ResourceSet rs = mapper.newResourceSet();
        mapper.loadMetamodel(rs, ecore("catalog.ecore"));
        return rs;
    }

    private EPackage structurePkg(ResourceSet rs) throws Exception {
        return mapper.loadMetamodel(rs, ecore("structure.ecore")).get(0);
    }

    // ---- fixture ---------------------------------------------------------------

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
        book(p, COLLAB, "A Collaboration", HANS);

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
        return URI.createFileURI(Path.of(IncrementalCheckoutTest.class.getResource("/models/" + name)
                .toURI()).toAbsolutePath().toString());
    }
}
