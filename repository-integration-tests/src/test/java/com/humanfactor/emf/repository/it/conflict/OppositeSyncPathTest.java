package com.humanfactor.emf.repository.it.conflict;

import com.humanfactor.emf.repository.client.FineGrainedConflictDetection;
import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.conflict.ConflictDetector;
import com.humanfactor.emf.repository.conflict.ConflictResult;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.conflict.ReservationConflictDetector;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Surfacing opposite conflicts in the sync path: {@code ConflictDetector.reservationBacked(policy, singleValued)}
 * carries the opposite overlay on the grading strategy, and the reservation index already makes the candidate
 * (opposite operations share the target element), so the update gate and the {@code Merger} — which grade through
 * the strategy — surface the bidirectional-endpoint contradiction. Off unless the single-valued set is supplied.
 */
class OppositeSyncPathTest {

    private final ModelElementId authorA = ModelElementId.fromString("A");
    private final ModelElementId authorC = ModelElementId.fromString("C");
    private final ModelElementId book = ModelElementId.fromString("book");
    private final Set<String> authorIsSingleValued = Set.of("author");

    /** Add {@code book} to {@code owner}.books — bidirectional, opposite Book.author (single-valued). */
    private MultiReferenceOperation addBookTo(ModelElementId owner) {
        return new MultiReferenceOperation(owner, "books", true, "author", true, 0, List.of(book));
    }

    @Test
    void theGateAndMergerSurfaceTheOppositeConflictWhenConfigured() {
        ConflictDetector detector = ConflictDetector.reservationBacked(
                FeatureConflictPolicy.defaults(), authorIsSingleValued);
        List<AbstractOperation> local = List.of(addBookTo(authorA));
        List<AbstractOperation> incoming = List.of(addBookTo(authorC)); // same book, different author → contradiction

        assertTrue(new FineGrainedConflictDetection(detector).hasConflict(incoming, local),
                "the update gate must block: book.author cannot be both A and C");
        assertTrue(new Merger(detector)
                .merge(new InMemoryProject(), local, incoming, new AbortOnHardConflictPolicy()).isAborted(),
                "the merger must turn it into an aborting hard decision");

        // The reservation index still finds the candidate — the two adds share the target element 'book'.
        assertEquals(1, detector.detect(incoming, local).conflicts().size());
    }

    @Test
    void withoutTheSingleValuedSetTheSyncPathDoesNotSurfaceIt() {
        ConflictDetector detector = ConflictDetector.reservationBacked(FeatureConflictPolicy.defaults());
        List<AbstractOperation> local = List.of(addBookTo(authorA));
        List<AbstractOperation> incoming = List.of(addBookTo(authorC));

        assertFalse(new FineGrainedConflictDetection(detector).hasConflict(incoming, local),
                "no opposite awareness → the structural pass sees two adds on different owners → no conflict");
        assertFalse(new Merger(detector)
                .merge(new InMemoryProject(), local, incoming, new AbortOnHardConflictPolicy()).isAborted());
    }

    @Test
    void reservationBackedWithOppositesEqualsThePairwiseStrategyWithOpposites() {
        // Same grading (the opposite overlay lives on the strategy), reached via the index vs the double loop.
        List<AbstractOperation> local = List.of(addBookTo(authorA));
        List<AbstractOperation> incoming = List.of(addBookTo(authorC));

        ConflictResult indexed = ConflictDetector.reservationBacked(
                FeatureConflictPolicy.defaults(), authorIsSingleValued).detect(incoming, local);
        ConflictResult pairwise = new ConflictDetector(
                new FineGrainedConflictStrategy(FeatureConflictPolicy.defaults(), authorIsSingleValued))
                .detect(incoming, local);

        assertEquals(Set.copyOf(pairwise.conflicts()), Set.copyOf(indexed.conflicts()));

        // And the footprint detector agrees with the strategy on the opposite verdict (shared logic).
        assertEquals(
                new FineGrainedConflictStrategy(FeatureConflictPolicy.defaults(), authorIsSingleValued)
                        .conflicts(addBookTo(authorA), addBookTo(authorC)),
                new ReservationConflictDetector().withOpposites(authorIsSingleValued)
                        .severity(addBookTo(authorA), addBookTo(authorC)));
    }
}
