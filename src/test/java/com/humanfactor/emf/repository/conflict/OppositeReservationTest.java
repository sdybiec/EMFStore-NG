package com.humanfactor.emf.repository.conflict;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The opt-in opposite reservation dimension ({@code ReservationConflictDetector.withOpposites}, EMFStore's
 * {@code OppositeReservationMap}): two operations that force the same single-valued opposite endpoint to
 * different owners contradict — a conflict neither operation names, so the structural pass and the pairwise
 * strategy miss it (the case where the opposite operation was not itself recorded). Off by default.
 */
class OppositeReservationTest {

    private final ModelElementId authorA = ModelElementId.fromString("A");
    private final ModelElementId authorC = ModelElementId.fromString("C");
    private final ModelElementId book = ModelElementId.fromString("book");
    private final Set<String> authorIsSingleValued = Set.of("author");

    /** Add {@code book} to {@code owner}.books — a bidirectional multi-ref whose opposite is Book.author. */
    private MultiReferenceOperation addBookTo(ModelElementId owner) {
        return new MultiReferenceOperation(owner, "books", true, "author", true, 0, List.of(book));
    }

    @Test
    void crossOwnerAttachToaSingleValuedOppositeIsHard() {
        // book.author can be only one author: adding book to A.books and to C.books contradicts on book.author.
        ReservationConflictDetector detector = new ReservationConflictDetector().withOpposites(authorIsSingleValued);
        assertEquals(Severity.HARD, detector.severity(addBookTo(authorA), addBookTo(authorC)));
    }

    @Test
    void withoutTheOppositeDimensionItMatchesTheStructuralPassAndThePairwiseStrategy() {
        // Different owner elements → the structural multi-ref pass sees no conflict, and neither does the strategy.
        assertEquals(Severity.NONE,
                new ReservationConflictDetector().severity(addBookTo(authorA), addBookTo(authorC)));
        assertEquals(Severity.NONE,
                new FineGrainedConflictStrategy().conflicts(addBookTo(authorA), addBookTo(authorC)));
    }

    @Test
    void singleReferenceOneToOneContradiction() {
        ModelElementId personA = ModelElementId.fromString("pa");
        ModelElementId personB = ModelElementId.fromString("pb");
        ModelElementId personC = ModelElementId.fromString("pc");
        ReservationConflictDetector detector = new ReservationConflictDetector().withOpposites(Set.of("spouse"));
        // A.spouse = B (so B.spouse = A) versus C.spouse = B (so B.spouse = C) → contradiction on B.spouse.
        AbstractOperation setAtoB = new SingleReferenceOperation(personA, "spouse", true, "spouse", null, personB);
        AbstractOperation setCtoB = new SingleReferenceOperation(personC, "spouse", true, "spouse", null, personB);
        assertEquals(Severity.HARD, detector.severity(setAtoB, setCtoB));
    }

    @Test
    void sameOwnerIsNotaContradiction() {
        // Both sides add book to the SAME author's books → the opposite endpoint agrees; only the structural
        // index (soft) collision remains.
        ReservationConflictDetector detector = new ReservationConflictDetector().withOpposites(authorIsSingleValued);
        assertEquals(Severity.SOFT, detector.severity(addBookTo(authorA), addBookTo(authorA)));
    }

    @Test
    void attachVersusDetachOnTheSameEndpointContradicts() {
        ReservationConflictDetector detector = new ReservationConflictDetector().withOpposites(authorIsSingleValued);
        AbstractOperation attach = addBookTo(authorA);                                       // book.author := A
        AbstractOperation detach = new MultiReferenceOperation(authorC, "books", true, "author", false, 0,
                List.of(book));                                                              // book.author detached
        assertEquals(Severity.HARD, detector.severity(attach, detach));
    }

    @Test
    void anOppositeThatIsNotSingleValuedIsInert() {
        // "author" is not declared single-valued here → no opposite claim, so the endpoint contradiction is not
        // raised (a many-valued opposite accumulates rather than contradicts).
        ReservationConflictDetector detector = new ReservationConflictDetector().withOpposites(Set.of("elsewhere"));
        assertEquals(Severity.NONE, detector.severity(addBookTo(authorA), addBookTo(authorC)));
    }
}
