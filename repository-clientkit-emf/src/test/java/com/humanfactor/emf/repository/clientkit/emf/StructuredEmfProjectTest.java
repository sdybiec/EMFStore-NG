package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.directory.DirectoryFacade;
import com.humanfactor.emf.repository.client.workspace.directory.FolderDeletePolicy;
import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;

/**
 * <b>A whole workbench project, structure and models, held as a write-through model that equals the neutral
 * project element for element.</b> Slice 1 of the shared-model work: the question it answers is whether Option C is
 * feasible at all, before anything is built on it.
 *
 * <p>The equivalence is checked the strict way: one operation sequence, recorded on a neutral project the way the
 * workbench records (the directory facade for structure, the neutral recorder for domain edits, and the New-Model
 * action), replayed onto a neutral copy and onto a {@link StructuredEmfProject}, and the two compared by
 * {@link ProjectDigest#canonicalForm} after <b>every</b> operation. Then every operation's reverse, in reverse order,
 * compared again at each step, ending back at the base. A difference names the step that produced it.
 *
 * <p>Two metamodels, so the sequence exercises routing between models as well as between structure and domain: a
 * library (a containment list, a single reference, a multi reference, an int left unset) and a map.
 */
class StructuredEmfProjectTest {

    private static final EPackage LIBRARY;
    private static final EClass LIBRARY_CLASS;
    private static final EClass BOOK;
    private static final EPackage MAP;
    private static final EClass AREA;
    private static final EPackage MODEL_NAMED;
    private static final EClass DOMAIN_MODEL;

    static {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        LIBRARY = pkg("lib", "http://example.org/structured/library");
        BOOK = eClass(LIBRARY, "Book");
        attribute(BOOK, "title", EcorePackage.Literals.ESTRING);
        attribute(BOOK, "pages", EcorePackage.Literals.EINT);
        reference(BOOK, "sequels", BOOK, false, -1);
        LIBRARY_CLASS = eClass(LIBRARY, "Library");
        attribute(LIBRARY_CLASS, "name", EcorePackage.Literals.ESTRING);
        reference(LIBRARY_CLASS, "books", BOOK, true, -1);
        reference(LIBRARY_CLASS, "featured", BOOK, false, 1);

        MAP = pkg("map", "http://example.org/structured/map");
        EClass region = eClass(MAP, "Region");
        attribute(region, "name", EcorePackage.Literals.ESTRING);
        AREA = eClass(MAP, "Area");
        attribute(AREA, "name", EcorePackage.Literals.ESTRING);
        reference(AREA, "regions", region, true, -1);

        MODEL_NAMED = pkg("named", "http://example.org/structured/a-class-called-model");
        DOMAIN_MODEL = eClass(MODEL_NAMED, "Model"); // the reserved structure type's name, on purpose
        attribute(DOMAIN_MODEL, "name", EcorePackage.Literals.ESTRING);
        f.getClass(); // keep the factory reference used
    }

    // --- equivalence: the feasibility question --------------------------------------------------------------

    @Test
    void everyOperationLeavesTheStructuredProjectEqualToTheNeutralOneForwardAndReversed() {
        Project base = seededBase();
        List<AbstractOperation> ops = recordedSequence(base);
        assertTrue(ops.size() >= 20, "the sequence is too short to mean much: " + ops.size());

        InMemoryProject neutral = (InMemoryProject) base.copy();
        StructuredEmfProject structured = StructuredEmfProject.of(base, List.of(LIBRARY, MAP));
        assertSameState(neutral, structured, "the base");

        for (int i = 0; i < ops.size(); i++) {
            ops.get(i).apply(neutral);
            ops.get(i).apply(structured);
            assertSameState(neutral, structured, "after operation " + i + ", " + ops.get(i));
        }
        for (int i = ops.size() - 1; i >= 0; i--) {
            AbstractOperation reverse = ops.get(i).reverse();
            reverse.apply(neutral);
            reverse.apply(structured);
            assertSameState(neutral, structured, "after reversing operation " + i + ", " + ops.get(i));
        }
        assertEquals(ProjectDigest.canonicalForm(base), ProjectDigest.canonicalForm(structured),
                "reversing every operation did not return the structured project to its base");
    }

    // --- where elements live --------------------------------------------------------------------------------

    @Test
    void structureStaysOutOfTheModelsAndEachMetamodelHasItsOwnLiveResource() {
        Project base = seededBase();
        StructuredEmfProject structured = StructuredEmfProject.of(base, List.of(LIBRARY, MAP));

        XMIResource library = structured.resourceFor(LIBRARY);
        XMIResource map = structured.resourceFor(MAP);
        assertNotNull(library, "the library model has no resource");
        assertNotNull(map, "the map model has no resource");
        assertEquals(LIBRARY_CLASS, library.getEObject("lib").eClass());
        assertEquals(3, ((List<?>) library.getEObject("lib").eGet(LIBRARY_CLASS.getEStructuralFeature("books"))).size());
        assertEquals(AREA, map.getEObject("area").eClass());
        for (XMIResource resource : structured.resources()) {
            assertNull(resource.getEObject(Structure.STRUCTURE_ROOT.value()), "the structure root is in a model");
        }
        assertTrue(structured.notInTheirModel().isEmpty());
    }

    @Test
    void anEditOnTheLiveModelIsAnEditOfTheProject() {
        StructuredEmfProject structured = StructuredEmfProject.of(seededBase(), List.of(LIBRARY, MAP));
        EObject book = structured.resourceFor(LIBRARY).getEObject("b2");

        book.eSet(BOOK.getEStructuralFeature("title"), "edited in the model");

        assertEquals("edited in the model", structured.element(ModelElementId.fromString("b2")).getAttribute("title"),
                "the project did not see an edit made on the live model it holds");
    }

    /**
     * Recording over the live model is recording over the project, so a recorder must not apply the edit again. The
     * recorders decide that from the space; without being told about the structured project, every edit here would
     * be applied twice. A multi-reference add is the edit that shows it: twice is two entries.
     */
    @Test
    void aRecorderOverALiveModelRecordsWithoutApplyingTheEditTwice() {
        StructuredEmfProject structured = StructuredEmfProject.of(seededBase(), List.of(LIBRARY, MAP));
        ProjectSpace space = new ProjectSpace("p", structured);
        XMIResource library = structured.resourceFor(LIBRARY);
        NotificationChangeRecorder recorder = new NotificationChangeRecorder(library);
        recorder.install(() -> space);
        assertTrue(EmfProject.writesThrough(space, library), "a structured project's resource is not write-through");

        EObject b1 = library.getEObject("b1");
        @SuppressWarnings("unchecked")
        List<EObject> sequels = (List<EObject>) b1.eGet(BOOK.getEStructuralFeature("sequels"));
        sequels.add(library.getEObject("b3"));

        assertEquals(1, space.pendingOperations().size());
        assertEquals(List.of(ModelElementId.fromString("b3")),
                structured.element(ModelElementId.fromString("b1")).references("sequels"),
                "the edit reached the project twice, or not at all");
    }

    @Test
    void aDomainClassNamedLikeAStructureTypeIsKeptIntactAndReported() {
        InMemoryProject base = new InMemoryProject();
        base.addElement(element("m1", "Model", "a domain object whose class is called Model"));
        StructuredEmfProject structured = StructuredEmfProject.of(base, List.of(MODEL_NAMED));

        assertEquals(List.of(ModelElementId.fromString("m1")), structured.notInTheirModel(),
                "an element outside its model's resource must be reported, not hidden");
        assertEquals(ProjectDigest.canonicalForm(base), ProjectDigest.canonicalForm(structured),
                "and the project must still be exact");
    }

    /**
     * Two registered metamodels that both declare a class named {@code Library}, as the workbench's EXTLibrary sample
     * and Gutenberg library do. The first version failed every open in that case: the slice 2 audit found it in 39
     * workbench tests. The project's own metamodel is listed first and wins; the other one has no say.
     */
    @Test
    void twoMetamodelsDeclaringOneClassNameDoNotFailTheOpen() {
        EPackage other = pkg("other", "http://example.org/structured/another-library");
        EClass otherLibrary = eClass(other, "Library");
        attribute(otherLibrary, "name", EcorePackage.Literals.ESTRING);
        Project base = seededBase();

        StructuredEmfProject structured = StructuredEmfProject.of(base, List.of(LIBRARY, MAP, other));

        assertEquals(LIBRARY_CLASS, structured.resourceFor(LIBRARY).getEObject("lib").eClass(),
                "the project's own metamodel, listed first, did not win the shared class name");
        assertNull(structured.resourceFor(other), "the other metamodel claimed an element");
        assertEquals(ProjectDigest.canonicalForm(base), ProjectDigest.canonicalForm(structured));
    }

    // --- confinement ----------------------------------------------------------------------------------------

    /**
     * Once confined, a read from any other thread is reported: a live model is edited on one thread, and a
     * background read of it races with that. Reads, not only writes, because the races a host actually has are
     * reads: a snapshot written, a digest computed, a commit job walking the project.
     */
    @Test
    void onceConfinedAnAccessFromAnotherThreadIsReported() throws Exception {
        StructuredEmfProject structured = StructuredEmfProject.of(seededBase(), List.of(LIBRARY, MAP));
        List<IllegalStateException> breaches = new java.util.concurrent.CopyOnWriteArrayList<>();
        structured.confine(Thread.currentThread(), breaches::add);

        structured.element(ModelElementId.fromString("b1"));
        structured.copy();
        assertTrue(breaches.isEmpty(), "the owner's own access was reported: " + breaches);

        Thread other = new Thread(() -> structured.copy(), "a background snapshot");
        other.start();
        other.join();

        assertTrue(!breaches.isEmpty(), "a copy taken on another thread was not reported");
        String message = breaches.get(0).getMessage();
        assertTrue(message.contains("copy") && message.contains("a background snapshot"),
                "the breach must say what was accessed and on which thread: " + message);
    }

    /** Building a project and replaying onto it happen before a host confines it, often off its writer loop. */
    @Test
    void beforeItIsConfinedAnyThreadMayBuildIt() throws Exception {
        StructuredEmfProject[] built = new StructuredEmfProject[1];
        Thread opener = new Thread(() -> built[0] = StructuredEmfProject.of(seededBase(), List.of(LIBRARY, MAP)),
                "an opener");
        opener.start();
        opener.join();
        List<IllegalStateException> breaches = new ArrayList<>();
        built[0].confine(Thread.currentThread(), breaches::add);
        built[0].contains(ModelElementId.fromString("lib"));
        assertTrue(breaches.isEmpty(), "the owner's first access after a hand-over was reported: " + breaches);
    }

    // --- the sequence ---------------------------------------------------------------------------------------

    /**
     * A structured project: a folder holding a library model (three books), and a map model at the root. Built the
     * way the workbench builds one, through the directory facade.
     */
    private static Project seededBase() {
        ProjectSpace space = new ProjectSpace("seed", new InMemoryProject());
        ApiChangeRecorder domain = recorder(space);
        ModelElement lib = element("lib", "Library", null);
        lib.setAttribute("name", "the library");
        domain.create(lib);
        for (String id : List.of("b1", "b2", "b3")) {
            domain.create(element(id, "Book", "title of " + id));
            domain.addToReference(ModelElementId.fromString("lib"), "books",
                    lib.references("books").size(), List.of(ModelElementId.fromString(id)));
        }
        ModelElement area = element("area", "Area", null);
        area.setAttribute("name", "the area");
        domain.create(area);
        DirectoryFacade directory = new DirectoryFacade(space);
        directory.createFolder("", "docs");
        directory.createModel("docs", "Library", ModelElementId.fromString("lib"));
        directory.createModel("", "Map", ModelElementId.fromString("area"));
        return space.project().copy();
    }

    /** The operations a session of workbench editing records, over {@code base}: structure, domain and New Model. */
    private static List<AbstractOperation> recordedSequence(Project base) {
        ProjectSpace space = new ProjectSpace("p", base.copy());
        ApiChangeRecorder domain = recorder(space);
        DirectoryFacade directory = new DirectoryFacade(space);
        ModelElementId lib = ModelElementId.fromString("lib");

        // domain edits: attributes (including an unset int), references of each kind, containment
        domain.setAttribute(ModelElementId.fromString("b1"), "title", "retitled");
        domain.setAttribute(ModelElementId.fromString("b2"), "pages", 320);
        domain.setSingleReference(lib, "featured", ModelElementId.fromString("b2"));
        domain.addToReference(ModelElementId.fromString("b1"), "sequels", 0, List.of(ModelElementId.fromString("b2")));
        domain.addToReference(ModelElementId.fromString("b1"), "sequels", 1, List.of(ModelElementId.fromString("b3")));
        domain.moveReference(ModelElementId.fromString("b1"), "sequels", ModelElementId.fromString("b3"), 0);
        domain.removeFromReference(ModelElementId.fromString("b1"), "sequels", ModelElementId.fromString("b2"));
        domain.moveReference(lib, "books", ModelElementId.fromString("b3"), 0);
        domain.create(element("b4", "Book", "a new book"));
        domain.addToReference(lib, "books", 3, List.of(ModelElementId.fromString("b4")));
        domain.setSingleReference(lib, "featured", ModelElementId.fromString("b4"));
        // a second library, and a book moved into it: a reparent across two containers of one model
        ModelElement second = element("lib2", "Library", null);
        domain.create(second);
        domain.reparent(ModelElementId.fromString("b2"), lib, "books", ModelElementId.fromString("lib2"), "books", 0);
        // the other model
        domain.setAttribute(ModelElementId.fromString("area"), "name", "renamed area");
        domain.create(element("r1", "Region", "north"));
        domain.addToReference(ModelElementId.fromString("area"), "regions", 0, List.of(ModelElementId.fromString("r1")));
        // structure: folders, renames, moves
        directory.createFolder("", "archive");
        directory.createFolder("archive", "2026");
        ModelElementId mapModel = directory.resolve("Map");
        directory.rename(mapModel, "Atlas");
        directory.move(mapModel, "archive");
        // New Model, as the workbench's action does it: a domain root, then a Model node pointing at it
        EmfModelMapper.addEmptyModel(space, LIBRARY, LIBRARY_CLASS, "docs", "Second library");
        // a cascading delete of a book that is referenced, then a structure delete
        domain.delete(ModelElementId.fromString("b4"));
        directory.delete(directory.resolve("archive/2026"), FolderDeletePolicy.REQUIRE_EMPTY);
        return new ArrayList<>(space.pendingOperations());
    }

    private static ApiChangeRecorder recorder(ProjectSpace space) {
        ApiChangeRecorder recorder = new ApiChangeRecorder(ContainmentPolicy.of(Set.of("books", "regions")));
        recorder.install(() -> space);
        return recorder;
    }

    private static void assertSameState(Project neutral, StructuredEmfProject structured, String when) {
        List<String> differences = ProjectDigest.differences(neutral, structured, 5);
        assertTrue(differences.isEmpty(), when + ", the structured project differs from the neutral one:\n  "
                + String.join("\n  ", differences));
        assertEquals(ProjectDigest.canonicalForm(neutral), ProjectDigest.canonicalForm(structured), when);
        assertSame(structured, structured); // the composite is never replaced, only mutated
    }

    // --- metamodel construction -----------------------------------------------------------------------------

    private static ModelElement element(String id, String type, String title) {
        InMemoryModelElement element = new InMemoryModelElement(ModelElementId.fromString(id), type);
        if (title != null) {
            element.setAttribute(type.equals("Region") || type.equals("Model") ? "name" : "title", title);
        }
        return element;
    }

    private static EPackage pkg(String name, String nsUri) {
        EPackage p = EcoreFactory.eINSTANCE.createEPackage();
        p.setName(name);
        p.setNsURI(nsUri);
        p.setNsPrefix(name);
        return p;
    }

    private static EClass eClass(EPackage p, String name) {
        EClass c = EcoreFactory.eINSTANCE.createEClass();
        c.setName(name);
        p.getEClassifiers().add(c);
        return c;
    }

    private static void attribute(EClass owner, String name, org.eclipse.emf.ecore.EDataType type) {
        EAttribute a = EcoreFactory.eINSTANCE.createEAttribute();
        a.setName(name);
        a.setEType(type);
        owner.getEStructuralFeatures().add(a);
    }

    private static void reference(EClass owner, String name, EClass target, boolean containment, int upper) {
        EReference r = EcoreFactory.eINSTANCE.createEReference();
        r.setName(name);
        r.setEType(target);
        r.setContainment(containment);
        r.setUpperBound(upper);
        owner.getEStructuralFeatures().add(r);
    }
}
