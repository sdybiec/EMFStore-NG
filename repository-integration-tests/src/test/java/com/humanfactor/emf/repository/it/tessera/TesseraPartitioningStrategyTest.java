package com.humanfactor.emf.repository.it.tessera;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.partition.Partition;
import com.humanfactor.emf.repository.tessera.FragmentationPolicy;
import com.humanfactor.emf.repository.tessera.TesseraPartitioningStrategy;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The Tessera partitioning adapter (spec §14.4): a {@link FragmentationPolicy} over real
 * Ecore {@link EReference}s drives the metamodel-agnostic core split. The metamodel below
 * has two containment references — {@code Book.chapters} and {@code Chapter.sections} — and
 * the policy decides which of them fragments.
 */
class TesseraPartitioningStrategyTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId ch1 = ModelElementId.fromString("ch1");
    private final ModelElementId ch2 = ModelElementId.fromString("ch2");
    private final ModelElementId sec = ModelElementId.fromString("sec");

    private EPackage library;

    @BeforeEach
    void setUp() {
        library = buildMetamodel();
    }

    /** Book --chapters(containment,*)--> Chapter --sections(containment,*)--> Section */
    private EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/lib");
        lib.setNsPrefix("lib");

        EClass section = f.createEClass();
        section.setName("Section");
        EAttribute title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        section.getEStructuralFeatures().add(title);

        EClass chapter = f.createEClass();
        chapter.setName("Chapter");
        EReference sections = f.createEReference();
        sections.setName("sections");
        sections.setEType(section);
        sections.setContainment(true);
        sections.setUpperBound(-1);
        chapter.getEStructuralFeatures().add(sections);

        EClass bookClass = f.createEClass();
        bookClass.setName("Book");
        EReference chapters = f.createEReference();
        chapters.setName("chapters");
        chapters.setEType(chapter);
        chapters.setContainment(true);
        chapters.setUpperBound(-1);
        bookClass.getEStructuralFeatures().add(chapters);

        lib.getEClassifiers().add(bookClass);
        lib.getEClassifiers().add(chapter);
        lib.getEClassifiers().add(section);
        return lib;
    }

    /** book --chapters--> ch1, ch2 ; ch1 --sections--> sec */
    private InMemoryProject library() {
        InMemoryProject p = new InMemoryProject();
        ModelElement b = ModelElement.create(book, "Book");
        b.references("chapters").add(ch1);
        b.references("chapters").add(ch2);
        p.addElement(b);
        ModelElement c1 = ModelElement.create(ch1, "Chapter");
        c1.references("sections").add(sec);
        p.addElement(c1);
        p.addElement(ModelElement.create(ch2, "Chapter"));
        p.addElement(ModelElement.create(sec, "Section"));
        return p;
    }

    @Test
    void fragmentingOnChaptersSplitsAtChapterBoundaries() {
        FragmentationPolicy policy = ref -> ref.getName().equals("chapters");
        List<Partition> parts = new TesseraPartitioningStrategy(policy, library).partition(library());

        // three partitions: {book}, {ch1, sec}, {ch2} — sections stays inside its chapter
        assertEquals(3, parts.size());
        assertEquals(Set.of(book), find(parts, book).members());
        assertEquals(Set.of(ch1, sec), find(parts, ch1).members());
        assertEquals(Set.of(ch2), find(parts, ch2).members());
    }

    @Test
    void fragmentingOnNothingYieldsOneWholeProjectPartition() {
        FragmentationPolicy none = ref -> false;
        List<Partition> parts = new TesseraPartitioningStrategy(none, library).partition(library());

        assertEquals(1, parts.size());
        assertEquals(Set.of(book, ch1, ch2, sec), parts.get(0).members());
    }

    @Test
    void fragmentingOnEveryContainmentGivesTotalPartitioning() {
        FragmentationPolicy all = EReference::isContainment; // every containment ref fragments
        List<Partition> parts = new TesseraPartitioningStrategy(all, library).partition(library());

        // each element is its own partition: {book}, {ch1}, {ch2}, {sec}
        assertEquals(4, parts.size());
        assertEquals(Set.of(book), find(parts, book).members());
        assertEquals(Set.of(ch1), find(parts, ch1).members());
        assertEquals(Set.of(ch2), find(parts, ch2).members());
        assertEquals(Set.of(sec), find(parts, sec).members());
    }

    private Partition find(List<Partition> parts, ModelElementId root) {
        return parts.stream().filter(p -> p.root().equals(root)).findFirst().orElseThrow();
    }
}
