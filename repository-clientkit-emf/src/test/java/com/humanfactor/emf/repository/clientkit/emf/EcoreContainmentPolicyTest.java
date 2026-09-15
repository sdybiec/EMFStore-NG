package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.model.ContainmentPolicy;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link EcoreContainmentPolicy} — the metamodel scan that answers "does this feature hold children", separated
 * from the fragmenting decision it used to be welded to inside {@link TesseraPartitioningStrategy}.
 *
 * <p>{@code TesseraMetamodelScanTest} covers the same metamodel from the fragmenting side. The two halves
 * collapse per-reference facts into per-name facts in <em>opposite</em> directions — fragmenting wins for
 * disjointness, containment wins for ownership — so each needs its own statement; asserting one and inferring
 * the other would be asserting a rule nothing checks.
 */
class EcoreContainmentPolicyTest {

    /**
     * {@code Book --parts(containment)--> Chapter}, {@code Chapter --author(cross-ref)--> Writer}, plus an
     * {@code EEnum} that is not an {@link EClass} at all.
     */
    private EPackage library() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/lib");

        EClass writer = f.createEClass();
        writer.setName("Writer");

        EClass chapter = f.createEClass();
        chapter.setName("Chapter");
        EReference author = f.createEReference();
        author.setName("author");
        author.setEType(writer);
        author.setContainment(false);
        chapter.getEStructuralFeatures().add(author);

        EClass book = f.createEClass();
        book.setName("Book");
        EReference parts = f.createEReference();
        parts.setName("parts");
        parts.setEType(chapter);
        parts.setContainment(true);
        parts.setUpperBound(-1);
        book.getEStructuralFeatures().add(parts);
        EAttribute title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        book.getEStructuralFeatures().add(title);

        EEnum genre = f.createEEnum();
        genre.setName("Genre");

        lib.getEClassifiers().add(book);
        lib.getEClassifiers().add(chapter);
        lib.getEClassifiers().add(writer);
        lib.getEClassifiers().add(genre); // the scan must step over it rather than treat it as a class
        return lib;
    }

    @Test
    void containmentReferencesAreDeclaredAndCrossReferencesAreNot() {
        ContainmentPolicy policy = EcoreContainmentPolicy.of(library());

        assertTrue(policy.isContainment("parts"), "Book.parts is a containment reference");
        assertFalse(policy.isContainment("author"),
                "Chapter.author is a cross-reference — treating it as containment would put an element inside a "
                        + "partition, and later a delete closure, that does not own it");
        assertFalse(policy.isContainment("title"), "an attribute is not an edge at all");
        assertFalse(policy.isContainment("nosuchfeature"), "an undeclared feature is not containment");
    }

    /**
     * The lossy collapse, asserted rather than left to the reader. Ecore declares containment per reference on a
     * class; the engine keys on the name alone, so two classes declaring one name must resolve to one answer.
     * Containment wins — the safe side, because treating an owned edge as unowned is what strands a child.
     */
    @Test
    void aNameThatIsContainmentAnywhereIsContainmentEverywhere() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = library();

        EClass anthology = f.createEClass();
        anthology.setName("Anthology");
        EReference borrowed = f.createEReference();
        borrowed.setName("parts");           // the same NAME as Book.parts...
        borrowed.setEType((EClass) lib.getEClassifier("Chapter"));
        borrowed.setContainment(false);      // ...but a cross-reference here
        anthology.getEStructuralFeatures().add(borrowed);
        lib.getEClassifiers().add(anthology);

        assertTrue(EcoreContainmentPolicy.of(lib).isContainment("parts"),
                "'parts' is containment on Book, so it is containment for the engine, which sees only the name");
    }

    @Test
    void aMetamodelWithNoContainmentDeclaresNothing() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage flat = f.createEPackage();
        flat.setName("flat");
        flat.setNsURI("http://example.org/flat");
        EEnum genre = f.createEEnum();
        genre.setName("Genre");
        flat.getEClassifiers().add(genre);

        assertFalse(EcoreContainmentPolicy.of(flat).isContainment("parts"));
    }
}
