package com.humanfactor.emf.repository.it.emf;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.emf.EcoreConformance;
import com.humanfactor.emf.repository.emf.EcoreModelValidator;
import com.humanfactor.emf.repository.it.example.GutenbergLibrary;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.codec.BlobBackedProject;
import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Ecore conformance validator against <b>real</b> models, in the one module that can see both halves: the
 * validator and the mapper are the client/EMF side, {@code BlobBackedProject} is the server's, and the claims
 * below are about what one does to the other.
 *
 * <h2>The three things this proves that a unit test cannot</h2>
 *
 * <ol>
 *   <li><b>It accepts a real model.</b> The vendored Project Gutenberg library — ~30,000 elements on the full
 *       {@code library220} metamodel, with a {@code BookCategory} enum, a {@code books} feature-map group whose
 *       members are derived containment subsets, and a {@code patrons} reference into a <em>separate</em>
 *       metamodel — mapped by the production mapper and validated against the artifact
 *       {@code EmfMetamodels.toEcoreBundle} produces, which is exactly what a client uploads at share. Zero
 *       violations, or governance refuses a conformant library.</li>
 *   <li><b>It leaves a lazy project lazy.</b> {@code residentElements()} before and after, in the pattern
 *       {@code WhoLeavesALazyProjectLazyTest} established — because every whole-state walker in this repository
 *       read through the promoting accessor when that test was written, and a validator is a whole-state walker
 *       that runs on the commit path.</li>
 *   <li><b>What the structural referrer scan costs</b>, printed rather than assumed. The scoping note's §5 picks
 *       the non-promoting scan over a client-side rule and over a reverse-reference index <em>on the condition
 *       that it is measured first</em>, and §6 says to measure the cheap thing before choosing anything
 *       cleverer.</li>
 * </ol>
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EcoreConformanceOnARealModelTest {

    private static final LogMessage LOG = new LogMessage("tester", Instant.EPOCH, "conformance");

    /** 500 books + 25 writers + 50 borrowers + 1 library, on {@code library.ecore} — the fast fixture. */
    private static final int BOOKS = 500;

    private final EmfModelMapper mapper = new EmfModelMapper();

    // ---- 1. it accepts a real model -------------------------------------------------------------------------

    @Test
    void the_real_gutenberg_library_conforms_to_the_metamodel_it_shipped_with() throws Exception {
        ResourceSet rs = mapper.newResourceSet();
        EPackage library220 = GutenbergLibrary.metamodel(mapper, rs);
        Project project = mapper.toProject(GutenbergLibrary.load(mapper, rs));

        // The artifact the client's share-time upload really publishes: one blob carrying every reachable
        // package, so the external Person metamodel travels with the library's own.
        byte[] artifact = EmfMetamodels.toEcoreBundle(library220);
        EcoreModelValidator validator = new EcoreConformance().validatorFor(library220.getNsURI(), artifact);

        List<Violation> violations = validator.validate(project);

        assertTrue(validator.knownTypes().contains("Person"),
                "the external Person metamodel has to travel in the bundle or every patron is unverifiable: "
                        + validator.knownTypes());
        assertEquals(List.of(), violations.size() > 8 ? violations.subList(0, 8) : violations,
                "a conformant 30k-element library on its own metamodel must produce nothing. Under the REJECT "
                        + "posture each of these would refuse a commit; under FLAG each is a finding filed "
                        + "against an innocent writer");
        assertTrue(count(project.elementIds()) > 25_000,
                "the point of this fixture is its size and its advanced features: "
                        + count(project.elementIds()) + " elements");
    }

    @Test
    void and_the_same_library_carrying_vellums_own_structure_nodes_still_conforms() throws Exception {
        ResourceSet rs = mapper.newResourceSet();
        EPackage library = libraryMetamodel();
        XMIResource generated =
                GutenbergModel.generate(library, mapper.newResourceSet(library), URI.createURI("g.xmi"), BOOKS);
        Project structured = mapper.toStructuredProject(generated, "Gutenberg Library", library.getNsURI());
        assertTrue(structured.contains(Structure.STRUCTURE_ROOT), "the fixture must carry the reserved structure");

        List<Violation> violations = validatorFor(library).validate(structured);

        assertEquals(List.of(), violations,
                "a project shared through the client kit carries a ProjectStructure root and Folder/Model nodes "
                        + "that the DOMAIN metamodel does not declare. Reported naively that is an unknown-type "
                        + "per node on every single commit");
        assertTrue(rs != null);
    }

    // ---- 2. it leaves a lazy project lazy -------------------------------------------------------------------

    @Test
    void a_full_validation_leaves_a_lazy_project_lazy() throws Exception {
        EPackage library = libraryMetamodel();
        BlobBackedProject lazily = lazily(library);
        assertEquals(0, lazily.residentElements(), "the fixture must start lazy, or this proves nothing");

        List<Violation> violations = validatorFor(library).validate(lazily);

        assertEquals(0, lazily.residentElements(),
                "the validator promoted the project it was validating. Every whole-state walker in this "
                        + "repository did that when WhoLeavesALazyProjectLazyTest was written, and this one runs "
                        + "on the commit path");
        assertEquals(List.of(), violations, "and it still validated the model");
    }

    @Test
    void an_incremental_validation_of_a_structural_change_leaves_it_lazy_too() throws Exception {
        EPackage library = libraryMetamodel();
        BlobBackedProject lazily = lazily(library);
        ModelElementId victim = firstWriter(lazily);
        int residentAfterLookingUpTheVictim = lazily.residentElements();

        // A delete is the expensive shape: the referrer scan reads every element in the project.
        ChangePackage delete = new ChangePackage(List.<AbstractOperation>of(
                new CreateDeleteOperation(List.of(lazily.elementForReading(victim).deepCopy()), true)), LOG);
        validatorFor(library).validate(lazily, delete);

        assertEquals(residentAfterLookingUpTheVictim, lazily.residentElements(),
                "the referrer scan is the one O(library) walk this design keeps; keeping it non-promoting is "
                        + "the whole reason it is acceptable");
    }

    // ---- 3. the incremental contract, on a real model ------------------------------------------------------

    @Test
    void an_incremental_result_equals_the_full_one_for_an_attribute_edit() throws Exception {
        EPackage library = libraryMetamodel();
        Project project = eagerly(library);
        ModelElementId book = firstBook(project);
        project.element(book).setAttribute("title", "Retitled");
        ChangePackage change = new ChangePackage(List.<AbstractOperation>of(
                new AttributeOperation(book, "title", "whatever", "Retitled")), LOG);

        EcoreModelValidator validator = validatorFor(library);

        assertEquals(codes(validator.validate(project)), codes(validator.validate(project, change)),
                "ADR 0013's contract: given a conformant base, the incremental result equals the full one");
    }

    @Test
    void and_for_a_delete_that_dangles_a_referrer() throws Exception {
        EPackage library = libraryMetamodel();
        Project project = eagerly(library);
        ModelElementId writer = firstWriter(project);
        ModelElement removed = project.element(writer).deepCopy();
        project.removeElement(writer);
        ChangePackage change = new ChangePackage(List.<AbstractOperation>of(
                new CreateDeleteOperation(List.of(removed), true)), LOG);

        EcoreModelValidator validator = validatorFor(library);
        List<String> incremental = codes(validator.validate(project, change));

        assertEquals(codes(validator.validate(project)), incremental,
                "the deleted element is gone from the resulting state, so its referrers have to carry the "
                        + "check -- which is the only reason a structural change needs the scan at all");
        assertTrue(incremental.contains("dangling-reference"),
                "deleting a Writer should dangle its books' author reference: " + incremental);
    }

    // ---- 4. what the scan costs ---------------------------------------------------------------------------

    /**
     * The §5/§7 measurement, printed rather than asserted as a threshold.
     *
     * <p>Three figures, because the question the design turns on is the ratio between them rather than any one
     * of them: a full validation, an incremental validation of an attribute edit (no scan), and an incremental
     * validation of a delete (the scan). A byte or millisecond count is machine-specific and a threshold on one
     * is a number pretending to be a claim, so what is asserted is the <b>shape</b> — an attribute edit must be
     * far cheaper than a full pass, and a structural change must not be dramatically worse than one.
     *
     * <p><b>Two runs on this machine, for provenance:</b> full 37.3 then 31.5 ms; attribute edit 0.002 then
     * 0.001 ms; structural scan 6.9 then 6.2 ms. They differ by ~15%, which is why the numbers are printed here
     * and quoted nowhere as a single fact — the ratio (the scan at roughly a fifth of a full pass) is what ADR
     * 0019 and the scoping note's §6 decision rule actually rest on, and it held across both.
     */
    @Test
    void what_the_structural_referrer_scan_costs_on_the_real_library() throws Exception {
        ResourceSet rs = mapper.newResourceSet();
        EPackage library220 = GutenbergLibrary.metamodel(mapper, rs);
        Project project = mapper.toProject(GutenbergLibrary.load(mapper, rs));
        EcoreModelValidator validator =
                new EcoreConformance().validatorFor(library220.getNsURI(), EmfMetamodels.toEcoreBundle(library220));
        int elements = count(project.elementIds());

        ModelElementId book = firstOfType(project, "Book");
        ChangePackage edit = new ChangePackage(List.<AbstractOperation>of(
                new AttributeOperation(book, "title", "a", "b")), LOG);
        ModelElement writer = project.element(firstOfType(project, "Writer")).deepCopy();
        ChangePackage structural = new ChangePackage(List.<AbstractOperation>of(
                new CreateDeleteOperation(List.of(writer), false)), LOG); // a create: same scan, no dangling

        for (int warm = 0; warm < 3; warm++) {
            validator.validate(project);
            validator.validate(project, edit);
            validator.validate(project, structural);
        }

        double full = millis(() -> validator.validate(project));
        double incrementalEdit = millis(() -> validator.validate(project, edit));
        double incrementalStructural = millis(() -> validator.validate(project, structural));

        System.out.printf("%n==== what an Ecore conformance validation costs (ADR 0019 slice 2) ====%n");
        System.out.printf("     %s, %,d elements, best of 5%n%n", library220.getNsURI(), elements);
        System.out.printf("  %-34s %9s %14s%n", "validation", "ms", "us/element");
        System.out.printf("  %-34s %9.1f %14.2f%n", "full", full, full * 1000 / elements);
        System.out.printf("  %-34s %9.3f %14s%n", "incremental, attribute edit", incrementalEdit, "-");
        System.out.printf("  %-34s %9.1f %14.2f%n", "incremental, create or delete",
                incrementalStructural, incrementalStructural * 1000 / elements);
        System.out.printf("%n  The middle row is the common commit: work proportional to the change.%n");
        System.out.printf("  The last row is the scoping note's §5 option 1 -- an O(library) referrer scan,%n");
        System.out.printf("  kept because it is non-promoting (see the residency tests above) and because the%n");
        System.out.printf("  §6 decision rule says to measure it before reaching for a client-side rule or a%n");
        System.out.printf("  reverse-reference index in the blob.%n%n");

        assertTrue(incrementalEdit < full / 10,
                "an attribute edit must not cost a full pass: " + incrementalEdit + " vs " + full);
        assertTrue(incrementalStructural < full * 3,
                "the referrer scan reads every element but validates few, so it should be at worst the same "
                        + "order as a full pass: " + incrementalStructural + " vs " + full);
    }

    // ---- fixtures -------------------------------------------------------------------------------------------

    private EcoreModelValidator validatorFor(EPackage metamodel) {
        return new EcoreConformance()
                .validatorFor(metamodel.getNsURI(), EmfMetamodels.toEcoreBundle(metamodel));
    }

    private Project eagerly(EPackage library) {
        XMIResource generated =
                GutenbergModel.generate(library, mapper.newResourceSet(library), URI.createURI("g.xmi"), BOOKS);
        return mapper.toProject(generated);
    }

    private BlobBackedProject lazily(EPackage library) {
        BinaryVersionCodec codec = new BinaryVersionCodec();
        byte[] blob = codec.encode("library", versionOf(eagerly(library)));
        return assertInstanceOf(BlobBackedProject.class,
                codec.lazySnapshot("library", blob).orElseThrow().stateOwned());
    }

    private static Version versionOf(Project state) {
        return new Version(VersionId.of("v0"), "trunk", 0, null, null,
                new ChangePackage(List.of(), LOG), Snapshot.restored(state, null));
    }

    private EPackage libraryMetamodel() throws Exception {
        URI ecoreUri = URI.createFileURI(Path.of(getClass().getResource("/models/library.ecore").toURI())
                .toAbsolutePath().toString());
        return mapper.loadMetamodel(mapper.newResourceSet(), ecoreUri).get(0);
    }

    private static ModelElementId firstBook(Project project) {
        return firstOfType(project, "Book");
    }

    private static ModelElementId firstWriter(Project project) {
        return firstOfType(project, "Writer");
    }

    private static ModelElementId firstOfType(Project project, String type) {
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.elementForReading(id);
            if (element != null && type.equals(element.type())) {
                return id;
            }
        }
        throw new IllegalStateException("no " + type + " in the fixture");
    }

    private static List<String> codes(List<Violation> violations) {
        return violations.stream().map(Violation::code).distinct().sorted().toList();
    }

    private static int count(Iterable<ModelElementId> ids) {
        int n = 0;
        for (ModelElementId ignored : ids) {
            n++;
        }
        return n;
    }

    private static double millis(Runnable work) {
        double best = Double.MAX_VALUE;
        for (int i = 0; i < 5; i++) {
            long start = System.nanoTime();
            work.run();
            best = Math.min(best, (System.nanoTime() - start) / 1_000_000.0);
        }
        return best;
    }
}
