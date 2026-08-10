package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.EmfValidationConstraint;
import com.humanfactor.emf.repository.integrity.IntegrityChecker;
import com.humanfactor.emf.repository.integrity.IntegrityViolation;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's validation & integrity story (spec §8.5, §14.1): the two guards that keep a shared model
 * well-formed. <b>EMF Validation</b> — an {@link EmfValidationConstraint} run by an {@link IntegrityChecker}
 * — surfaces <em>model-level</em> integrity violations from the metamodel's own constraints (here a
 * {@code Book}'s required {@code author}, {@code lowerBound=1}) as soft conflicts. And <b>trust-boundary
 * validation</b> — the server-side {@code CommitValidator} — rejects a structurally malformed change
 * package before it is ever appended, so a hostile or buggy client cannot corrupt the repository.
 *
 * <p>Uses a small {@code library220} instance (Grimm + a fairy-tale book) so both guards are shown on the
 * real metamodel without the full corpus.
 */
class ValidationAndIntegritySyncTest {

    private static final String PROJECT = "library";
    private final ModelElementId library = ModelElementId.fromString("library");
    private final ModelElementId writer = ModelElementId.fromString("w0");
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final ModelElementId orphanBook = ModelElementId.fromString("bx");
    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    private EmfModelMapper mapper;
    private EPackage pkg;

    @BeforeEach
    void loadMetamodel() throws Exception {
        mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet();
        pkg = GutenbergLibrary.metamodel(mapper, rs); // the library220 schema (no instance needed)
    }

    @Test
    void emfValidationSurfacesAModelConstraintViolation() {
        IntegrityChecker checker = new IntegrityChecker(new EmfValidationConstraint(mapper, pkg));

        // A well-formed library — every book has its required author — has no integrity violations.
        assertTrue(checker.check(libraryWith(false)).isEmpty());

        // Add a book with no author (violating Book.author lowerBound=1): EMF Validation flags it.
        List<IntegrityViolation> violations = checker.check(libraryWith(true));
        assertFalse(violations.isEmpty());
        IntegrityViolation violation = violations.get(0);
        assertEquals("emf-validation", violation.constraint());
        assertTrue(violation.message().contains("author"), violation.message());
        assertTrue(violation.elements().contains(orphanBook)); // the offending book is named
    }

    @Test
    void theServerRejectsAStructurallyMalformedCommit() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        VersionId base = service.share(PROJECT, libraryWith(false), log).id();

        // A well-formed commit — editing an existing book — is accepted.
        Version ok = service.commit(PROJECT, Branch.DEFAULT, base,
                new ChangePackage(List.of(new AttributeOperation(book, "title", null, "Grimms' Fairy Tales (rev)")), log), log);
        assertEquals("Grimms' Fairy Tales (rev)",
                service.checkout(PROJECT).project().element(book).getAttribute("title"));

        // A malformed commit — an operation on an element that does not exist (use-before-create) — is
        // rejected at the trust boundary before any state changes.
        ModelElementId ghost = ModelElementId.fromString("ghost");
        assertThrows(ValidationException.class, () -> service.commit(PROJECT, Branch.DEFAULT, ok.id(),
                new ChangePackage(List.of(new AttributeOperation(ghost, "title", null, "corrupt")), log), log));

        // The repository is untouched: head is still the last good version, its state intact.
        assertEquals(ok.id(), service.headOf(PROJECT, Branch.DEFAULT));
        assertEquals("Grimms' Fairy Tales (rev)",
                service.checkout(PROJECT).project().element(book).getAttribute("title"));
    }

    /** A small library220 project: Jacob Grimm and one of his tales, optionally plus an authorless book. */
    private Project libraryWith(boolean authorlessBook) {
        InMemoryProject project = new InMemoryProject();

        ModelElement lib = ModelElement.create(library, "Library");
        lib.setAttribute("name", "Demonstration Library");
        ModelElement grimm = ModelElement.create(writer, "Writer");
        grimm.setAttribute("firstName", "Jacob");
        grimm.setAttribute("lastName", "Grimm");
        ModelElement tale = ModelElement.create(book, "Book");
        tale.setAttribute("title", "Grimms' Fairy Tales");
        tale.references("author").add(writer);

        lib.references("writers").add(writer);
        lib.references("borrowedBooks").add(book);
        project.addElement(lib);
        project.addElement(grimm);
        project.addElement(tale);

        if (authorlessBook) {
            ModelElement orphan = ModelElement.create(orphanBook, "Book");
            orphan.setAttribute("title", "A Tale With No Teller"); // required 'author' left unset
            lib.references("borrowedBooks").add(orphanBook);
            project.addElement(orphan);
        }
        return project;
    }
}
