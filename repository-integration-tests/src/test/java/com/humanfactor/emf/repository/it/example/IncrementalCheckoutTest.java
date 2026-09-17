package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.ResourcePerModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.ResourcePerModelMapper.ProjectLayout;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.emf.StructuredEmfRepository;
import com.humanfactor.emf.repository.emf.StructuredEmfRepository.Checkout;
import com.humanfactor.emf.repository.emf.StructuredEmfRepository.IncrementalCheckout;
import com.humanfactor.emf.repository.emf.StructuredEmfRepository.ConflictResolution;
import com.humanfactor.emf.repository.emf.StructuredEmfRepository.StructuredSync;
import com.humanfactor.emf.repository.merge.InMemoryMergeAuditLog;
import com.humanfactor.emf.repository.merge.MergeAuditEvent;
import com.humanfactor.emf.repository.merge.MergeAuditExport;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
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

    @Test
    void theSyncLoopReMaterializesOnlyThePulledModel() throws Exception {
        Version shared = shareWorkspace();

        // A structured client B checks out and wraps its workspace in a sync-driven project space.
        ResourceSet workspace = catalogResourceSet();
        EPackage structurePkg = structurePkg(workspace);
        Checkout co = repo.checkout(service, "library", workspace, structurePkg, URI.createURI("vellum:/ws"));
        Project local = perModel.read(workspace, co.layout());
        ProjectSpace space = new ProjectSpace("library", local, shared.id());
        SynchronizationController controller = new SynchronizationController(service, space);

        // Another client commits an edit to the Mermaid (Andersen model).
        service.commit("library", Branch.DEFAULT, new ChangePackage(List.of(
                new AttributeOperation(id(MERMAID), "title", "The Little Mermaid", "Den lille Havfrue")), log), log);

        // B runs the sync loop: pull integrates the change, and only the Andersen resource is re-materialized.
        StructuredSync sync = repo.update(
                controller, workspace, structurePkg, URI.createURI("vellum:/ws"), co.layout(), new PreferLocalPolicy());

        assertEquals(UpdateResult.Status.UPDATED, sync.result().status());
        assertEquals(Set.of(URI.createURI("vellum:/ws/Fiction/Classics/Andersen.xmi")), sync.rewritten());
        assertEquals(Set.of(URI.createURI("vellum:/ws/project.structure"),
                URI.createURI("vellum:/ws/Fiction/Grimm.xmi")), sync.reused());
        assertTrue(sync.removed().isEmpty());
        assertEquals("Den lille Havfrue",
                perModel.read(workspace, sync.layout()).element(id(MERMAID)).getAttribute("title"));
        space.close();
    }

    @Test
    void theSyncLoopReportsTheStaleFileWhenAPulledRenameMovesAModel() throws Exception {
        Version shared = shareWorkspace();

        ResourceSet workspace = catalogResourceSet();
        EPackage structurePkg = structurePkg(workspace);
        Checkout co = repo.checkout(service, "library", workspace, structurePkg, URI.createURI("vellum:/ws"));
        Project local = perModel.read(workspace, co.layout());
        ProjectSpace space = new ProjectSpace("library", local, shared.id());
        SynchronizationController controller = new SynchronizationController(service, space);

        // Another client renames the Grimm model — pulling that moves B's file, it does not merely rewrite it.
        service.commit("library", Branch.DEFAULT, new ChangePackage(List.of(
                new AttributeOperation(id(GRIMM), "name", "Grimm", "Brothers Grimm")), log), log);

        StructuredSync sync = repo.update(
                controller, workspace, structurePkg, URI.createURI("vellum:/ws"), co.layout(), new PreferLocalPolicy());

        URI structureUri = URI.createURI("vellum:/ws/project.structure");
        URI oldGrimmUri = URI.createURI("vellum:/ws/Fiction/Grimm.xmi");
        URI newGrimmUri = URI.createURI("vellum:/ws/Fiction/Brothers-Grimm.xmi");
        URI andersenUri = URI.createURI("vellum:/ws/Fiction/Classics/Andersen.xmi");

        assertEquals(UpdateResult.Status.UPDATED, sync.result().status());
        // The layout moved, so the sync path is conservative in the same way incrementalCheckout is...
        assertEquals(Set.of(structureUri, newGrimmUri, andersenUri), sync.rewritten());
        assertTrue(sync.reused().isEmpty());
        // ...and it must report the file the model vacated, or the client leaves a stale resource behind.
        assertEquals(Set.of(oldGrimmUri), sync.removed());

        assertEquals("Brothers Grimm",
                perModel.read(workspace, sync.layout()).element(id(GRIMM)).getAttribute("name"));
        space.close();
    }

    @Test
    void aMergeInTheSyncLoopReMaterializesBothTheLocalAndRemoteModels() throws Exception {
        Version shared = shareWorkspace();

        ResourceSet workspace = catalogResourceSet();
        EPackage structurePkg = structurePkg(workspace);
        Checkout co = repo.checkout(service, "library", workspace, structurePkg, URI.createURI("vellum:/ws"));
        Project local = perModel.read(workspace, co.layout());
        ProjectSpace space = new ProjectSpace("library", local, shared.id());
        SynchronizationController controller = new SynchronizationController(service, space);

        // B makes a local (uncommitted) edit to a Grimm book — recorded as pending and applied locally,
        // but NOT yet re-materialized to disk.
        AbstractOperation localEdit = new AttributeOperation(id(TALES), "title", "Fairy Tales", "Household Tales");
        localEdit.apply(local);
        space.record(localEdit);

        // Meanwhile another client commits an edit to the Mermaid (Andersen model) — no conflict (different models).
        service.commit("library", Branch.DEFAULT, new ChangePackage(List.of(
                new AttributeOperation(id(MERMAID), "title", "The Little Mermaid", "Den lille Havfrue")), log), log);

        // The sync loop merges both edits; re-materialization must rewrite BOTH models — the remote one and the
        // locally-edited one — since the diff is against what the resources actually hold, not the server delta.
        StructuredSync sync = repo.update(
                controller, workspace, structurePkg, URI.createURI("vellum:/ws"), co.layout(), new PreferLocalPolicy());

        assertEquals(UpdateResult.Status.MERGED, sync.result().status());
        assertEquals(Set.of(URI.createURI("vellum:/ws/Fiction/Grimm.xmi"),
                URI.createURI("vellum:/ws/Fiction/Classics/Andersen.xmi")), sync.rewritten());
        assertEquals(Set.of(URI.createURI("vellum:/ws/project.structure")), sync.reused());
        assertTrue(sync.removed().isEmpty());

        Project onDisk = perModel.read(workspace, sync.layout());
        assertEquals("Household Tales", onDisk.element(id(TALES)).getAttribute("title"));   // local edit persisted
        assertEquals("Den lille Havfrue", onDisk.element(id(MERMAID)).getAttribute("title")); // remote edit persisted
        space.close();
    }

    @Test
    void resolvingAHardConflictKeepsTheChosenSideAndReMaterializes() throws Exception {
        Version shared = shareWorkspace();

        ResourceSet workspace = catalogResourceSet();
        EPackage structurePkg = structurePkg(workspace);
        Checkout co = repo.checkout(service, "library", workspace, structurePkg, URI.createURI("vellum:/ws"));
        Project local = perModel.read(workspace, co.layout());
        ProjectSpace space = new ProjectSpace("library", local, shared.id());
        SynchronizationController controller = new SynchronizationController(service, space);

        // B and A edit the SAME attribute of the SAME element — a hard conflict on Mermaid.title.
        AbstractOperation bEdit = new AttributeOperation(id(MERMAID), "title", "The Little Mermaid", "B's Mermaid");
        bEdit.apply(local);
        space.record(bEdit);
        service.commit("library", Branch.DEFAULT, new ChangePackage(List.of(
                new AttributeOperation(id(MERMAID), "title", "The Little Mermaid", "A's Mermaid")), log), log);

        // Resolve each conflict interactively — keep the local side.
        ConflictResolution resolution = repo.resolve(controller, workspace, structurePkg,
                URI.createURI("vellum:/ws"), co.layout(), decision -> MergeChoice.ACCEPT_LOCAL);

        assertEquals(UpdateResult.Status.MERGED, resolution.sync().result().status());
        assertEquals(1, resolution.decisions().size()); // exactly one hard conflict was put to the resolver
        assertEquals(Set.of(URI.createURI("vellum:/ws/Fiction/Classics/Andersen.xmi")), resolution.sync().rewritten());
        assertEquals("B's Mermaid",
                perModel.read(workspace, resolution.sync().layout()).element(id(MERMAID)).getAttribute("title"));
        space.close();
    }

    @Test
    void abortingResolutionLeavesTheWorkspaceUntouched() throws Exception {
        Version shared = shareWorkspace();

        ResourceSet workspace = catalogResourceSet();
        EPackage structurePkg = structurePkg(workspace);
        Checkout co = repo.checkout(service, "library", workspace, structurePkg, URI.createURI("vellum:/ws"));
        Project local = perModel.read(workspace, co.layout());
        ProjectSpace space = new ProjectSpace("library", local, shared.id());
        SynchronizationController controller = new SynchronizationController(service, space);

        AbstractOperation bEdit = new AttributeOperation(id(MERMAID), "title", "The Little Mermaid", "B's Mermaid");
        bEdit.apply(local);
        space.record(bEdit);
        service.commit("library", Branch.DEFAULT, new ChangePackage(List.of(
                new AttributeOperation(id(MERMAID), "title", "The Little Mermaid", "A's Mermaid")), log), log);

        // The resolver returns null on the first conflict — the whole merge aborts.
        ConflictResolution resolution = repo.resolve(controller, workspace, structurePkg,
                URI.createURI("vellum:/ws"), co.layout(), decision -> null);

        assertEquals(UpdateResult.Status.CONFLICT, resolution.sync().result().status());
        assertTrue(resolution.sync().rewritten().isEmpty());
        assertTrue(resolution.sync().removed().isEmpty());
        // The split resources on disk still hold the original v0 content — nothing was written.
        assertEquals("The Little Mermaid",
                perModel.read(workspace, resolution.sync().layout()).element(id(MERMAID)).getAttribute("title"));
        space.close();
    }

    @Test
    void theMergeAuditLogRecordsWhichSideEachConflictKept() throws Exception {
        Version shared = shareWorkspace();

        ResourceSet workspace = catalogResourceSet();
        EPackage structurePkg = structurePkg(workspace);
        Checkout co = repo.checkout(service, "library", workspace, structurePkg, URI.createURI("vellum:/ws"));
        Project local = perModel.read(workspace, co.layout());
        ProjectSpace space = new ProjectSpace("library", local, shared.id());
        SynchronizationController controller = new SynchronizationController(service, space);

        AbstractOperation bEdit = new AttributeOperation(id(MERMAID), "title", "The Little Mermaid", "B's Mermaid");
        bEdit.apply(local);
        space.record(bEdit);
        Version remote = service.commit("library", Branch.DEFAULT, new ChangePackage(List.of(
                new AttributeOperation(id(MERMAID), "title", "The Little Mermaid", "A's Mermaid")), log), log);

        InMemoryMergeAuditLog audit = new InMemoryMergeAuditLog();
        Clock clock = Clock.fixed(Instant.ofEpochMilli(9_000), ZoneOffset.UTC);
        repo.resolve(controller, workspace, structurePkg, URI.createURI("vellum:/ws"), co.layout(),
                decision -> MergeChoice.ACCEPT_INCOMING, audit, clock);

        // One merged event is recorded, carrying the conflict, the side kept, and the file rewritten.
        assertEquals(1, audit.events().size());
        MergeAuditEvent event = audit.events().get(0);
        assertEquals("merged", event.outcome());
        assertEquals(9_000L, event.timestamp());
        assertEquals(shared.id().value(), event.fromVersion());
        assertEquals(remote.id().value(), event.toVersion());
        assertEquals(List.of("vellum:/ws/Fiction/Classics/Andersen.xmi"), event.rewritten());
        assertEquals(1, event.conflicts().size());
        MergeAuditEvent.ConflictRecord conflict = event.conflicts().get(0);
        assertEquals("ACCEPT_INCOMING", conflict.choice());
        assertEquals(List.of(MERMAID), conflict.localElements());
        assertEquals(List.of(MERMAID), conflict.incomingElements());
        assertTrue(audit.aborted().isEmpty());

        // The trail exports to a portable, digest-sealed bundle that verifies against its own seal.
        MergeAuditExport export = audit.export();
        assertEquals(1, export.events().size());
        assertTrue(export.isIntact());
        assertTrue(export.verify(export.digest()));
        space.close();
    }

    @Test
    void theMergeAuditLogRecordsAnAbortedMerge() throws Exception {
        Version shared = shareWorkspace();

        ResourceSet workspace = catalogResourceSet();
        EPackage structurePkg = structurePkg(workspace);
        Checkout co = repo.checkout(service, "library", workspace, structurePkg, URI.createURI("vellum:/ws"));
        Project local = perModel.read(workspace, co.layout());
        ProjectSpace space = new ProjectSpace("library", local, shared.id());
        SynchronizationController controller = new SynchronizationController(service, space);

        AbstractOperation bEdit = new AttributeOperation(id(MERMAID), "title", "The Little Mermaid", "B's Mermaid");
        bEdit.apply(local);
        space.record(bEdit);
        service.commit("library", Branch.DEFAULT, new ChangePackage(List.of(
                new AttributeOperation(id(MERMAID), "title", "The Little Mermaid", "A's Mermaid")), log), log);

        InMemoryMergeAuditLog audit = new InMemoryMergeAuditLog();
        repo.resolve(controller, workspace, structurePkg, URI.createURI("vellum:/ws"), co.layout(),
                decision -> null, audit); // abort at the first conflict

        assertEquals(1, audit.aborted().size());
        MergeAuditEvent event = audit.aborted().get(0);
        assertEquals("conflict", event.outcome());
        assertTrue(event.rewritten().isEmpty());
        assertEquals("ABORT", event.conflicts().get(0).choice());
        assertEquals(shared.id().value(), event.toVersion()); // base unchanged — the merge was aborted
        space.close();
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
