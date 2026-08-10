package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.conflict.Severity;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;

import org.eclipse.emf.ecore.EAnnotation;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deriving a {@link FeatureConflictPolicy} from the metamodel (spec §8.3, §8.5): {@code EmfModelMapper}
 * reads {@code isOrdered()} and an {@code isID()} key attribute — plus explicit {@code EAnnotation} overrides —
 * so the conflict detector gets the per-feature semantics the operation algebra erases at the EMF boundary,
 * with no hand-written policy.
 */
class EmfModelMapperConflictPolicyTest {

    private final EmfModelMapper mapper = new EmfModelMapper();

    private EClass bookClass;
    private EPackage library;

    @BeforeEach
    void setUp() {
        library = buildMetamodel();
    }

    @Test
    void derivesUnorderedFromIsOrderedFalse() {
        FeatureConflictPolicy policy = mapper.conflictPolicy(library);
        assertFalse(policy.isOrdered("tags"), "tags is ordered=false in the metamodel");
        assertTrue(policy.isOrdered("chapters"), "chapters is ordered (the EMF default)");
    }

    @Test
    void derivesKeyFromAnIdAttributeOnTheContainedType() {
        FeatureConflictPolicy policy = mapper.conflictPolicy(library);
        assertEquals("isbn", policy.uniqueKey("books").orElse(null),
                "Book.isbn is the id attribute → books is keyed by isbn");
        assertTrue(policy.uniqueKey("chapters").isEmpty(), "Chapter has no id attribute → chapters is unkeyed");
    }

    @Test
    void derivesContainmentFeatures() {
        Set<String> containment = mapper.containmentFeatures(library);
        assertTrue(containment.contains("books"), "Library.books is containment");
        assertTrue(containment.contains("sections"), "Library.sections is containment");
        assertFalse(containment.contains("tags"), "Library.tags is a cross-reference");
    }

    @Test
    void annotationOverridesTheStructuralDerivation() {
        // 'sections' is a containment reference that is ordered by default and whose target has no id attribute,
        // but an override annotation declares it unordered and keyed by 'code'.
        FeatureConflictPolicy policy = mapper.conflictPolicy(library);
        assertFalse(policy.isOrdered("sections"), "order=ignore annotation wins over the default (ordered)");
        assertEquals("code", policy.uniqueKey("sections").orElse(null), "key=code annotation declares the key");
    }

    @Test
    void unknownFeaturesKeepSafeDefaults() {
        FeatureConflictPolicy policy = mapper.conflictPolicy(library);
        assertTrue(policy.isOrdered("not-a-feature"), "unknown feature: ordered (never silently relaxed)");
        assertTrue(policy.uniqueKey("not-a-feature").isEmpty(), "unknown feature: unkeyed");
    }

    @Test
    void derivedPolicyDrivesTheStrategyEndToEnd() {
        FineGrainedConflictStrategy strategy = new FineGrainedConflictStrategy(mapper.conflictPolicy(library));
        ModelElementId parent = ModelElementId.fromString("lib");

        // order-relax: two concurrent inserts into the unordered 'tags' → no conflict.
        MultiReferenceOperation tagA = new MultiReferenceOperation(parent, "tags", true, 0,
                List.of(ModelElementId.fromString("t1")));
        MultiReferenceOperation tagB = new MultiReferenceOperation(parent, "tags", true, 1,
                List.of(ModelElementId.fromString("t2")));
        assertEquals(Severity.NONE, strategy.conflicts(tagA, tagB));

        // keyed uniqueness: two different books sharing an isbn added to 'books' → hard.
        AbstractOperation localBook = addBook(parent, "b1", "978-X");
        AbstractOperation incomingBook = addBook(parent, "b2", "978-X");
        assertEquals(Severity.HARD, strategy.conflicts(localBook, incomingBook));
    }

    // ---- helpers ---------------------------------------------------------------

    private AbstractOperation addBook(ModelElementId parent, String id, String isbn) {
        ModelElementId bookId = ModelElementId.fromString(id);
        ModelElement book = ModelElement.create(bookId, bookClass.getName());
        book.setAttribute("isbn", isbn);
        return new CompositeOperation(List.of(
                new CreateDeleteOperation(book, false),
                new MultiReferenceOperation(parent, "books", true, 0, List.of(bookId))));
    }

    private EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/lib-conflict-policy");
        lib.setNsPrefix("lib");

        // Book { isbn : EString [id] }
        bookClass = f.createEClass();
        bookClass.setName("Book");
        EAttribute isbn = f.createEAttribute();
        isbn.setName("isbn");
        isbn.setEType(EcorePackage.Literals.ESTRING);
        isbn.setID(true);
        bookClass.getEStructuralFeatures().add(isbn);

        // Chapter { title : EString } — no id
        EClass chapterClass = f.createEClass();
        chapterClass.setName("Chapter");
        EAttribute chapterTitle = f.createEAttribute();
        chapterTitle.setName("title");
        chapterTitle.setEType(EcorePackage.Literals.ESTRING);
        chapterClass.getEStructuralFeatures().add(chapterTitle);

        // Section { code : EString } — no id; keyed only via annotation on the reference
        EClass sectionClass = f.createEClass();
        sectionClass.setName("Section");
        EAttribute code = f.createEAttribute();
        code.setName("code");
        code.setEType(EcorePackage.Literals.ESTRING);
        sectionClass.getEStructuralFeatures().add(code);

        // Tag {}
        EClass tagClass = f.createEClass();
        tagClass.setName("Tag");

        EClass libraryClass = f.createEClass();
        libraryClass.setName("Library");

        // books : Book [*] containment, ordered (default) — keyed via Book.isbn (id)
        libraryClass.getEStructuralFeatures().add(
                reference("books", bookClass, true, true, false, null));
        // chapters : Chapter [*] containment, ordered (default) — no key
        libraryClass.getEStructuralFeatures().add(
                reference("chapters", chapterClass, true, true, false, null));
        // tags : Tag [*] non-containment, ordered=false → unordered
        libraryClass.getEStructuralFeatures().add(
                reference("tags", tagClass, true, false, true, null));
        // sections : Section [*] containment, ordered by default and no id — overridden by annotation
        EAnnotation override = f.createEAnnotation();
        override.setSource(EmfModelMapper.CONFLICT_ANNOTATION_SOURCE);
        override.getDetails().put("order", "ignore");
        override.getDetails().put("key", "code");
        libraryClass.getEStructuralFeatures().add(
                reference("sections", sectionClass, true, true, false, override));

        lib.getEClassifiers().add(bookClass);
        lib.getEClassifiers().add(chapterClass);
        lib.getEClassifiers().add(sectionClass);
        lib.getEClassifiers().add(tagClass);
        lib.getEClassifiers().add(libraryClass);
        return lib;
    }

    private EReference reference(String name, EClass type, boolean many, boolean containment,
                                boolean unordered, EAnnotation annotation) {
        EReference ref = EcoreFactory.eINSTANCE.createEReference();
        ref.setName(name);
        ref.setEType(type);
        ref.setContainment(containment);
        ref.setUpperBound(many ? -1 : 1);
        if (unordered) {
            ref.setOrdered(false);
        }
        if (annotation != null) {
            ref.getEAnnotations().add(annotation);
        }
        return ref;
    }
}
