package com.humanfactor.emf.repository.it.integrity;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.conflict.Severity;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.server.SoftConflictService;
import com.humanfactor.emf.repository.integrity.IntegrityChecker;
import com.humanfactor.emf.repository.integrity.IntegrityViolation;
import com.humanfactor.emf.repository.integrity.KeyedUniquenessConstraint;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The server-side keyed-uniqueness net (spec §8.5): {@link KeyedUniquenessConstraint} flags duplicate keys in a
 * materialized project state, catching the case the client-side merge rule cannot — a duplicate introduced
 * across separate commits, with no operation pair to compare — driven by the same {@link FeatureConflictPolicy}.
 */
class KeyedUniquenessConstraintTest {

    private final FeatureConflictPolicy policy = FeatureConflictPolicy.builder().keyedBy("books", "isbn").build();
    private final ModelElementId library = ModelElementId.fromString("library");
    private final LogMessage log = new LogMessage("scott", Instant.EPOCH, "m");

    @Test
    void flagsTwoElementsSharingAKey() {
        InMemoryProject project = libraryWith(book("b1", "978-X"), book("b2", "978-X"));
        List<IntegrityViolation> violations = new KeyedUniquenessConstraint(policy).check(project);

        assertEquals(1, violations.size());
        assertEquals("keyed-uniqueness", violations.get(0).constraint());
        assertTrue(violations.get(0).elements()
                .containsAll(List.of(ModelElementId.fromString("b1"), ModelElementId.fromString("b2"))));
    }

    @Test
    void distinctKeysAreClean() {
        InMemoryProject project = libraryWith(book("b1", "978-X"), book("b2", "978-Y"));
        assertTrue(new KeyedUniquenessConstraint(policy).check(project).isEmpty());
    }

    @Test
    void anUnkeyedFeatureIsIgnored() {
        FeatureConflictPolicy noKeys = FeatureConflictPolicy.defaults();
        InMemoryProject project = libraryWith(book("b1", "978-X"), book("b2", "978-X"));
        assertTrue(new KeyedUniquenessConstraint(noKeys).check(project).isEmpty());
    }

    @Test
    void catchesADuplicateIntroducedAcrossSeparateCommits() {
        // The gap the client-side merge rule cannot cover: no concurrency, so no operation pair to compare.
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider());
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(library, "Library"));
        engine.share("proj", initial, log);

        engine.commit("proj", changes(book("b1", "978-X"), 0), log);           // commit 1: first book
        Version v2 = engine.commit("proj", changes(book("b2", "978-X"), 1), log); // commit 2: duplicate ISBN

        SoftConflictService service = new SoftConflictService(engine,
                new IntegrityChecker(new KeyedUniquenessConstraint(policy)));
        List<IntegrityViolation> atHead = service.checkVersion("proj", v2.id());
        assertEquals(1, atHead.size(), "the materialized head carries two books with the same ISBN");
        assertEquals(1, service.checkBranchHead("proj", Branch.DEFAULT).size());
    }

    @Test
    void onePolicyDrivesBothTheMergeRuleAndTheIntegrityNet() {
        // Concurrent duplicate → the client-side pair rule raises it at merge time.
        FineGrainedConflictStrategy strategy = new FineGrainedConflictStrategy(policy);
        assertEquals(Severity.HARD, strategy.conflicts(addBookOp("b1", "978-X"), addBookOp("b2", "978-X")));

        // Already-committed duplicate → the server-side constraint raises it post-hoc. Same policy, both venues.
        InMemoryProject state = libraryWith(book("b1", "978-X"), book("b2", "978-X"));
        assertEquals(1, new KeyedUniquenessConstraint(policy).check(state).size());
    }

    // ---- helpers ---------------------------------------------------------------

    private ModelElement book(String id, String isbn) {
        ModelElement book = ModelElement.create(ModelElementId.fromString(id), "Book");
        book.setAttribute("isbn", isbn);
        return book;
    }

    private InMemoryProject libraryWith(ModelElement... books) {
        InMemoryProject project = new InMemoryProject();
        ModelElement lib = ModelElement.create(library, "Library");
        for (ModelElement book : books) {
            project.addElement(book);
            lib.references("books").add(book.id());
        }
        project.addElement(lib);
        return project;
    }

    /** A containment add as recorded: the child's create + the reference add, grouped in one composite. */
    private AbstractOperation addBookOp(String id, String isbn) {
        ModelElement book = book(id, isbn);
        return new CompositeOperation(List.of(
                new CreateDeleteOperation(book, false),
                new MultiReferenceOperation(library, "books", true, 0, List.of(book.id()))));
    }

    private ChangePackage changes(ModelElement book, int index) {
        return new ChangePackage(List.of(
                new CreateDeleteOperation(book, false),
                new MultiReferenceOperation(library, "books", true, index, List.of(book.id()))), log);
    }
}
