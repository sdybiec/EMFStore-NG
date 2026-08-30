package com.humanfactor.emf.repository.tessera;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.partition.Partition;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The <b>metamodel scan</b> inside {@link TesseraPartitioningStrategy} (spec §14.4), as opposed to the
 * partitioning it delegates. The adapter's job is lossy by construction: Tessera decides fragmentation per
 * Ecore {@link EReference}, but the core {@link com.humanfactor.emf.repository.partition.PartitioningStrategy}
 * it delegates to is metamodel-agnostic and keyed on <em>feature names</em>. Two classes may declare the same
 * reference name, so the scan must collapse per-reference decisions into a single per-name decision, and must
 * only ever offer the policy references the core can act on.
 *
 * <p>The metamodel here is built for exactly that: {@code Book.parts} and {@code Chapter.parts} share a name,
 * {@code Chapter.author} is a cross-reference rather than containment, and {@code Genre} is a classifier that
 * is not an {@link EClass} at all.
 */
class TesseraMetamodelScanTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId chapter = ModelElementId.fromString("chapter");
    private final ModelElementId section = ModelElementId.fromString("section");
    private final ModelElementId writer = ModelElementId.fromString("writer");

    private EPackage library;

    @BeforeEach
    void setUp() {
        library = buildMetamodel();
    }

    @Test
    void aNameThatFragmentsOnOneClassFragmentsEverywhereItAppears() {
        // Tessera fragments 'parts' where Book declares it, but not where Chapter declares the same name.
        // The core cannot honour that split — it sees one name — so the fragmenting decision must win globally.
        FragmentationPolicy onlyUnderBook = ref ->
                ref.getName().equals("parts") && ref.getEContainingClass().getName().equals("Book");

        List<Partition> parts = new TesseraPartitioningStrategy(onlyUnderBook, library).partition(nested());

        // 'parts' fragments at every occurrence, so nothing is held together: four singleton partitions.
        assertEquals(Set.of(book, chapter, section, writer),
                parts.stream().map(Partition::root).collect(java.util.stream.Collectors.toSet()));
        for (Partition partition : parts) {
            assertEquals(1, partition.members().size(), "expected a singleton partition at " + partition.root());
        }

        // The guarantee that would break if the name were left in BOTH sets: partitions are disjoint. A name
        // present as containment *and* fragmenting is traversed as containment, so a fragment target would be
        // pulled into its parent's partition as well and the partitions would overlap.
        assertDisjoint(parts);
    }

    @Test
    void theScanOffersThePolicyEveryContainmentReferenceAndNothingElse() {
        List<String> offered = new ArrayList<>();
        FragmentationPolicy recording = ref -> {
            offered.add(ref.getEContainingClass().getName() + "." + ref.getName());
            return false;
        };

        new TesseraPartitioningStrategy(recording, library).partition(nested());

        // Only containment references can fragment, so the cross-reference is never put to the policy — and the
        // EEnum in the package is skipped rather than scanned as a class.
        assertEquals(Set.of("Book.parts", "Chapter.parts"), new LinkedHashSet<>(offered));
    }

    @Test
    void aMetamodelWithNoContainmentAtAllLeavesTheProjectWhole() {
        // Every classifier is skipped or contributes nothing, so neither feature set gets a name and the core
        // strategy sees a flat project: every element is a top-level root.
        EPackage flat = EcoreFactory.eINSTANCE.createEPackage();
        flat.setName("flat");
        flat.setNsURI("http://example.org/flat");
        flat.getEClassifiers().add(genre());

        List<Partition> parts = new TesseraPartitioningStrategy(ref -> true, flat).partition(nested());

        assertEquals(4, parts.size());
        for (Partition partition : parts) {
            assertEquals(1, partition.members().size());
        }
    }

    // ---- fixture ---------------------------------------------------------------

    /**
     * {@code Book --parts(containment)--> Chapter --parts(containment)--> Section}, plus the non-containment
     * {@code Chapter --author--> Writer} and a non-class classifier.
     */
    private EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/lib");
        lib.setNsPrefix("lib");

        EClass sectionClass = f.createEClass();
        sectionClass.setName("Section");
        EAttribute title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        sectionClass.getEStructuralFeatures().add(title);

        EClass writerClass = f.createEClass();
        writerClass.setName("Writer");

        EClass chapterClass = f.createEClass();
        chapterClass.setName("Chapter");
        chapterClass.getEStructuralFeatures().add(containment(f, "parts", sectionClass));
        EReference author = f.createEReference();
        author.setName("author");
        author.setEType(writerClass);
        author.setContainment(false); // a cross-reference: it may never fragment
        chapterClass.getEStructuralFeatures().add(author);

        EClass bookClass = f.createEClass();
        bookClass.setName("Book");
        // Deliberately the same reference NAME as Chapter.parts, on a different class.
        bookClass.getEStructuralFeatures().add(containment(f, "parts", chapterClass));

        lib.getEClassifiers().add(bookClass);
        lib.getEClassifiers().add(chapterClass);
        lib.getEClassifiers().add(sectionClass);
        lib.getEClassifiers().add(writerClass);
        lib.getEClassifiers().add(genre()); // not an EClass — the scan must step over it
        return lib;
    }

    private EReference containment(EcoreFactory f, String name, EClass type) {
        EReference ref = f.createEReference();
        ref.setName(name);
        ref.setEType(type);
        ref.setContainment(true);
        ref.setUpperBound(-1);
        return ref;
    }

    private EEnum genre() {
        EEnum genre = EcoreFactory.eINSTANCE.createEEnum();
        genre.setName("Genre");
        return genre;
    }

    /** {@code book --parts--> chapter --parts--> section}, and {@code chapter --author--> writer}. */
    private InMemoryProject nested() {
        InMemoryProject p = new InMemoryProject();
        ModelElement b = ModelElement.create(book, "Book");
        b.references("parts").add(chapter);
        p.addElement(b);
        ModelElement c = ModelElement.create(chapter, "Chapter");
        c.references("parts").add(section);
        c.references("author").add(writer);
        p.addElement(c);
        p.addElement(ModelElement.create(section, "Section"));
        p.addElement(ModelElement.create(writer, "Writer"));
        return p;
    }

    private static void assertDisjoint(List<Partition> parts) {
        Set<ModelElementId> seen = new LinkedHashSet<>();
        for (Partition partition : parts) {
            for (ModelElementId member : partition.members()) {
                assertTrue(seen.add(member),
                        member + " appears in more than one partition — partitions must be disjoint");
            }
        }
    }
}
