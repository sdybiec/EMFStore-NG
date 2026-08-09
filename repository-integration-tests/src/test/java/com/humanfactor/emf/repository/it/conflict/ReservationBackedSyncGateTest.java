package com.humanfactor.emf.repository.it.conflict;

import com.humanfactor.emf.repository.client.FineGrainedConflictDetection;
import com.humanfactor.emf.repository.conflict.ConflictDetector;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The client-tier half of the reservation-backed detector story (the core-white-box half is
 * {@code conflict.ReservationBackedDetectorTest} in repository-core): the sync update gate
 * ({@link FineGrainedConflictDetection}) and the {@link Merger} see the same conflict whether the detector is
 * pairwise or reservation-backed — so {@link ConflictDetector#reservationBacked} is a transparent drop-in across
 * the client sync path. Lives in the integration module because it spans the client gate and the core detector.
 */
class ReservationBackedSyncGateTest {

    private final ModelElementId owner = ModelElementId.fromString("owner");

    @Test
    void theSyncGateAndMergerSeeTheSameConflictThroughReservationBacking() {
        FeatureConflictPolicy policy = FeatureConflictPolicy.builder().keyedBy("books", "isbn").build();
        ConflictDetector reservationBacked = ConflictDetector.reservationBacked(policy);
        ConflictDetector pairwise = new ConflictDetector(new FineGrainedConflictStrategy(policy));

        List<AbstractOperation> local = List.of(addBook("b1", "978-X"));
        List<AbstractOperation> incoming = List.of(addBook("b2", "978-X")); // same ISBN, different book → hard

        // The update gate: both detectors block, identically.
        assertEquals(
                new FineGrainedConflictDetection(pairwise).hasConflict(incoming, local),
                new FineGrainedConflictDetection(reservationBacked).hasConflict(incoming, local));
        assertTrue(new FineGrainedConflictDetection(reservationBacked).hasConflict(incoming, local),
                "reservation-backed gate must block on the hard keyed conflict");

        // The merger: both turn it into an aborting hard decision.
        assertTrue(new Merger(reservationBacked)
                .merge(new InMemoryProject(), local, incoming, new AbortOnHardConflictPolicy()).isAborted());
        assertTrue(new Merger(pairwise)
                .merge(new InMemoryProject(), local, incoming, new AbortOnHardConflictPolicy()).isAborted());
    }

    private AbstractOperation addBook(String id, String isbn) {
        ModelElementId bookId = ModelElementId.fromString(id);
        ModelElement book = ModelElement.create(bookId, "Book");
        book.setAttribute("isbn", isbn);
        return new CompositeOperation(List.of(
                new CreateDeleteOperation(book, false),
                new MultiReferenceOperation(owner, "books", true, 0, List.of(bookId))));
    }
}
