package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The notification translator now stamps opposite metadata onto the reference operations it mints, read from the
 * metamodel via {@link EmfModelMapper#oppositeFeatureName} — the prerequisite for reserving both ends of a
 * bidirectional edit (spec §8.5). A bidirectional edit's single- and multi-reference operations carry their
 * opposite feature; a unidirectional edit's do not.
 */
class OppositeMetadataTest {

    private final EmfModelMapper mapper = new EmfModelMapper();

    private EClass bookClass;
    private EClass authorClass;
    private EReference bookAuthor;   // Book.author  <-> Author.books   (bidirectional)
    private EReference authorBooks;  // Author.books <-> Book.author    (bidirectional)
    private EReference bookEditor;   // Book.editor  ->  Author         (unidirectional)

    private EPackage library;
    private XMIResource resource;
    private ProjectSpace ps;

    @BeforeEach
    void setUp() {
        library = buildMetamodel();
        ResourceSet rs = mapper.newResourceSet(library);
        resource = (XMIResource) rs.createResource(URI.createURI("live.xmi"));
        ps = new ProjectSpace("p", new InMemoryProject());
        new NotificationChangeRecorder(resource).install(ps);
    }

    @Test
    void theHelperReadsTheOppositeFromTheMetamodel() {
        assertEquals("books", EmfModelMapper.oppositeFeatureName(bookAuthor));
        assertEquals("author", EmfModelMapper.oppositeFeatureName(authorBooks));
        assertNull(EmfModelMapper.oppositeFeatureName(bookEditor));
    }

    @Test
    void derivesSingleValuedReferenceFeatures() {
        Set<String> single = mapper.singleValuedReferenceFeatures(library);
        assertTrue(single.contains("author"), "Book.author is single-valued");
        assertTrue(single.contains("editor"), "Book.editor is single-valued");
        assertFalse(single.contains("books"), "Author.books is many-valued");
    }

    /**
     * The kit seam, which is what turns the derivation above from a helper nobody calls into a dimension that is
     * on. {@code MetamodelBinding.singleValuedOpposites()} answers empty by default; the EMF binding answers with
     * the metamodel's own derivation, and a conflict surface installs it through
     * {@code ControllerSyncGateway.withOpposites}.
     *
     * <p>Asserted as equality with the mapper rather than by naming features, so the binding cannot drift into
     * its own second derivation of the same question — the failure this repository keeps recording whenever two
     * readers answer one question independently.
     */
    @Test
    void theBindingAnswersWithTheMetamodelsOwnDerivation() {
        assertEquals(mapper.singleValuedReferenceFeatures(library),
                new EmfMetamodelBinding(library).singleValuedOpposites());
    }

    @Test
    void bidirectionalEditMintsOpsCarryingTheOpposite() {
        EObject author = EcoreUtil.create(authorClass);
        EObject book = EcoreUtil.create(bookClass);
        resource.getContents().add(author);
        resource.getContents().add(book);

        book.eSet(bookAuthor, author); // bidirectional → sets Book.author AND adds to Author.books

        // The single-reference edit on Book.author carries its opposite, Author.books.
        SingleReferenceOperation authorSet = firstOf(SingleReferenceOperation.class, "author");
        assertTrue(authorSet.bidirectional());
        assertEquals("books", authorSet.oppositeFeature());

        // The auto-maintained multi-reference add on Author.books carries its opposite, Book.author.
        MultiReferenceOperation booksAdd = ps.pendingOperations().stream()
                .filter(o -> o instanceof MultiReferenceOperation m && !(o instanceof MReferenceMoveOperation)
                        && m.featureName().equals("books") && m.isAdd())
                .map(MultiReferenceOperation.class::cast)
                .findFirst().orElseThrow();
        assertTrue(booksAdd.bidirectional());
        assertEquals("author", booksAdd.oppositeFeature());
    }

    @Test
    void unidirectionalEditMintsOpsWithNoOpposite() {
        EObject author = EcoreUtil.create(authorClass);
        EObject book = EcoreUtil.create(bookClass);
        resource.getContents().add(author);
        resource.getContents().add(book);

        book.eSet(bookEditor, author); // unidirectional → only Book.editor

        SingleReferenceOperation editorSet = firstOf(SingleReferenceOperation.class, "editor");
        assertFalse(editorSet.bidirectional());
        assertNull(editorSet.oppositeFeature());
    }

    private <T extends AbstractOperation> T firstOf(Class<T> type, String feature) {
        List<AbstractOperation> pending = ps.pendingOperations();
        return pending.stream()
                .filter(type::isInstance).map(type::cast)
                .filter(o -> o instanceof SingleReferenceOperation s && s.featureName().equals(feature))
                .findFirst().orElseThrow();
    }

    private EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/lib-opposite");
        lib.setNsPrefix("lib");

        authorClass = f.createEClass();
        authorClass.setName("Author");
        EAttribute authorName = f.createEAttribute();
        authorName.setName("name");
        authorName.setEType(EcorePackage.Literals.ESTRING);
        authorClass.getEStructuralFeatures().add(authorName);

        bookClass = f.createEClass();
        bookClass.setName("Book");
        EAttribute bookTitle = f.createEAttribute();
        bookTitle.setName("title");
        bookTitle.setEType(EcorePackage.Literals.ESTRING);
        bookClass.getEStructuralFeatures().add(bookTitle);

        // Book.author [0..1] <-> Author.books [*] — a bidirectional pair.
        bookAuthor = f.createEReference();
        bookAuthor.setName("author");
        bookAuthor.setEType(authorClass);
        authorBooks = f.createEReference();
        authorBooks.setName("books");
        authorBooks.setEType(bookClass);
        authorBooks.setUpperBound(-1);
        bookAuthor.setEOpposite(authorBooks);
        authorBooks.setEOpposite(bookAuthor);
        bookClass.getEStructuralFeatures().add(bookAuthor);
        authorClass.getEStructuralFeatures().add(authorBooks);

        // Book.editor -> Author — unidirectional (no opposite).
        bookEditor = f.createEReference();
        bookEditor.setName("editor");
        bookEditor.setEType(authorClass);
        bookClass.getEStructuralFeatures().add(bookEditor);

        lib.getEClassifiers().add(authorClass);
        lib.getEClassifiers().add(bookClass);
        return lib;
    }
}
