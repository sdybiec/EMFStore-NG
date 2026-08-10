package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferIncomingPolicy;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.resource.ResourceSet;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Spike for <a href="../../../../../../../../docs/design/reserved-structure-metamodel.md">the reserved
 * structure metamodel design note</a>: proves that naming and hierarchically organizing the models within a
 * project can ride the existing operation algebra and merge machinery, with no new concurrency code.
 *
 * <p>The {@code structure} metamodel ({@code ProjectStructure} / {@code Folder} / {@code Model}) loads as a
 * well-formed EMF package, and its instances live in an ordinary {@link Project} as ordinary
 * {@link ModelElement}s. So <b>create</b> is a {@link CreateDeleteOperation} (+ a link), <b>rename</b> is an
 * {@link AttributeOperation} on {@code name}, and <b>move</b> is a {@link SingleReferenceOperation} on the
 * conflict-clean {@code container} edge — and concurrent structural edits go through the real {@link Merger}:
 * a rename and a move of the same model <em>coexist</em> (different features), while two renames of the same
 * model <em>collide</em> and are resolved by a merge policy.
 *
 * <p>The tree edge driven here is the child's single-valued {@code container} pointer (the design note's
 * conflict-clean choice); a folder's children are derived by scanning it. At the EMF boundary {@code container}
 * is the eOpposite of {@code Folder.contents}, so EMF keeps the containment consistent there.
 */
class StructureManipulationSpikeTest {

    private static final ModelElementId ROOT = ModelElementId.fromString("structure:root");
    private static final ModelElementId FICTION = ModelElementId.fromString("folder:fiction");
    private static final ModelElementId CLASSICS = ModelElementId.fromString("folder:classics");
    private static final ModelElementId GRIMM = ModelElementId.fromString("model:grimm");
    private static final ModelElementId GRIMM_ROOT = ModelElementId.fromString("domain:grimm-root");
    private static final String LIBRARY_NS = "http://www.humanfactor.com/Library/2.2.0";

    @Test
    void theStructureMetamodelLoadsAndIsWellFormed() throws Exception {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet();
        EPackage pkg = mapper.loadMetamodel(rs, URI.createFileURI(resource("structure.ecore"))).get(0);

        assertEquals("http://www.humanfactor.com/ProjectStructure/1.0.0", pkg.getNsURI());
        EClass folder = (EClass) pkg.getEClassifier("Folder");
        EClass model = (EClass) pkg.getEClassifier("Model");
        EClass structure = (EClass) pkg.getEClassifier("ProjectStructure");
        assertNotNull(folder);
        assertNotNull(model);
        assertNotNull(structure);

        // A Model carries name (inherited from StructureNode), its metamodel, and a non-containment root ref.
        assertNotNull(model.getEStructuralFeature("name"));
        assertNotNull(model.getEStructuralFeature("metamodelNsUri"));
        EReference root = (EReference) model.getEStructuralFeature("root");
        assertNotNull(root);
        assertTrue(!root.isContainment());

        // contents ⇄ container is a bidirectional containment; ProjectStructure is a Folder (so it can contain).
        EReference contents = (EReference) folder.getEStructuralFeature("contents");
        EReference container = (EReference) folder.getEStructuralFeature("container"); // inherited
        assertTrue(contents.isContainment());
        assertEquals(container, contents.getEOpposite());
        assertEquals(contents, container.getEOpposite());
        assertTrue(folder.isSuperTypeOf(structure));
    }

    @Test
    void createFoldersAndModels() {
        InMemoryProject project = rootOnly();

        createFolder(FICTION, "Fiction", ROOT).apply(project);
        ModelElement grimmRoot = domainRoot();
        createModel(GRIMM, "Grimm", FICTION, grimmRoot).apply(project);

        // The folder and model exist, linked into the tree; the model labels a live domain root.
        assertEquals("Fiction", project.element(FICTION).getAttribute("name"));
        assertEquals(List.of(ROOT), project.element(FICTION).references("container"));
        assertEquals("Grimm", project.element(GRIMM).getAttribute("name"));
        assertEquals(LIBRARY_NS, project.element(GRIMM).getAttribute("metamodelNsUri"));
        assertEquals(List.of(GRIMM_ROOT), project.element(GRIMM).references("root"));
        assertTrue(project.contains(GRIMM_ROOT)); // the domain tree came into being atomically

        // The derived children view walks the tree from the root.
        assertEquals(List.of(FICTION), childrenOf(project, ROOT));
        assertEquals(List.of(GRIMM), childrenOf(project, FICTION));
    }

    @Test
    void renameAndMoveAcrossFolders() {
        InMemoryProject project = library(false);

        // Rename is one attribute operation.
        new AttributeOperation(GRIMM, "name", "Grimm", "Grimms' Fairy Tales").apply(project);
        assertEquals("Grimms' Fairy Tales", project.element(GRIMM).getAttribute("name"));

        // Move is one operation on the container edge; the derived children view follows.
        createFolder(CLASSICS, "Classics", ROOT).apply(project);
        new SingleReferenceOperation(GRIMM, "container", true, "contents", FICTION, CLASSICS).apply(project);

        assertEquals(List.of(CLASSICS), project.element(GRIMM).references("container"));
        assertEquals(List.of(), childrenOf(project, FICTION));
        assertEquals(List.of(GRIMM), childrenOf(project, CLASSICS));
    }

    @Test
    void aRenameAndAMoveOfTheSameModelCoexist() {
        InMemoryProject base = library(true); // root + Fiction + Classics + Grimm under Fiction

        List<AbstractOperation> local = List.of(   // alice renames
                new AttributeOperation(GRIMM, "name", "Grimm", "renamed-by-alice"));
        List<AbstractOperation> incoming = List.of( // bob moves
                new SingleReferenceOperation(GRIMM, "container", true, "contents", FICTION, CLASSICS));

        Project workspace = base.copy();
        local.forEach(op -> op.apply(workspace)); // alice's local view

        MergeResult result = new Merger().merge(workspace, mutable(local), mutable(incoming), new PreferLocalPolicy());

        // Different features (name vs container) → no decision, both survive.
        assertTrue(result.isMerged());
        assertTrue(result.decisions().isEmpty());
        assertEquals("renamed-by-alice", workspace.element(GRIMM).getAttribute("name"));
        assertEquals(List.of(CLASSICS), workspace.element(GRIMM).references("container"));
    }

    @Test
    void twoRenamesOfTheSameModelCollideAndResolveByPolicy() {
        InMemoryProject base = library(false);

        List<AbstractOperation> local = List.of(new AttributeOperation(GRIMM, "name", "Grimm", "alice-name"));
        List<AbstractOperation> incoming = List.of(new AttributeOperation(GRIMM, "name", "Grimm", "bob-name"));

        // Keep local: alice's rename wins, over exactly one decision.
        Project preferLocal = base.copy();
        local.forEach(op -> op.apply(preferLocal));
        MergeResult kept = new Merger().merge(preferLocal, mutable(local), mutable(incoming), new PreferLocalPolicy());
        assertEquals(1, kept.decisions().size());
        assertEquals("alice-name", preferLocal.element(GRIMM).getAttribute("name"));

        // Take incoming: bob's rename wins.
        Project preferIncoming = base.copy();
        local.forEach(op -> op.apply(preferIncoming));
        new Merger().merge(preferIncoming, mutable(local), mutable(incoming), new PreferIncomingPolicy());
        assertEquals("bob-name", preferIncoming.element(GRIMM).getAttribute("name"));
    }

    // ---- structure operations (design-note flows) ------------------------------

    /** Create a folder and link it under {@code parent} — one atomic, reversible unit. */
    private CompositeOperation createFolder(ModelElementId id, String name, ModelElementId parent) {
        ModelElement folder = ModelElement.create(id, "Folder");
        folder.setAttribute("name", name);
        return new CompositeOperation(List.of(
                new CreateDeleteOperation(folder, false),
                new SingleReferenceOperation(id, "container", true, "contents", null, parent)));
    }

    /** Create a model node plus its domain root, link the node under {@code parent}, and label the root. */
    private CompositeOperation createModel(ModelElementId id, String name, ModelElementId parent, ModelElement domainRoot) {
        ModelElement model = ModelElement.create(id, "Model");
        model.setAttribute("name", name);
        model.setAttribute("metamodelNsUri", LIBRARY_NS);
        return new CompositeOperation(List.of(
                new CreateDeleteOperation(domainRoot, false),
                new CreateDeleteOperation(model, false),
                new SingleReferenceOperation(id, "container", true, "contents", null, parent),
                new SingleReferenceOperation(id, "root", null, domainRoot.id())));
    }

    // ---- fixtures --------------------------------------------------------------

    private InMemoryProject rootOnly() {
        InMemoryProject project = new InMemoryProject();
        ModelElement root = ModelElement.create(ROOT, "ProjectStructure");
        root.setAttribute("name", "/");
        root.setAttribute("schemaVersion", "1.0.0");
        project.addElement(root);
        return project;
    }

    private ModelElement domainRoot() {
        ModelElement library = ModelElement.create(GRIMM_ROOT, "Library");
        library.setAttribute("name", "Grimm collection");
        return library;
    }

    /** Root + Fiction (+ optionally Classics) with the Grimm model under Fiction. */
    private InMemoryProject library(boolean withClassics) {
        InMemoryProject project = rootOnly();
        createFolder(FICTION, "Fiction", ROOT).apply(project);
        if (withClassics) {
            createFolder(CLASSICS, "Classics", ROOT).apply(project);
        }
        createModel(GRIMM, "Grimm", FICTION, domainRoot()).apply(project);
        return project;
    }

    /** A folder's children, derived by scanning the container edge (the design note's browse). */
    private List<ModelElementId> childrenOf(Project project, ModelElementId folder) {
        List<ModelElementId> children = new ArrayList<>();
        for (ModelElementId id : project.elementIds()) {
            List<ModelElementId> container = project.element(id).references("container");
            if (!container.isEmpty() && container.get(0).equals(folder)) {
                children.add(id);
            }
        }
        return children;
    }

    private static List<AbstractOperation> mutable(List<AbstractOperation> ops) {
        return new ArrayList<>(ops);
    }

    private static String resource(String name) throws Exception {
        return Path.of(StructureManipulationSpikeTest.class.getResource("/models/" + name).toURI())
                .toAbsolutePath().toString();
    }
}
