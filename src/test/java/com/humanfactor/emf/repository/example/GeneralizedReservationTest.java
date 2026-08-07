package com.humanfactor.emf.repository.example;

import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.conflict.Reservation;
import com.humanfactor.emf.repository.conflict.ReservationConflictDetector;
import com.humanfactor.emf.repository.conflict.ReservationContributor;
import com.humanfactor.emf.repository.conflict.Severity;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The open reservation vocabulary, exercised from <b>outside</b> the conflict package using only its public API —
 * so this is exactly what a developer writes. Two things the closed design could not do without editing the core:
 * a built-in extra dimension (containment / concurrent-reparent) turned on with one call, and a wholly
 * developer-defined conflict rule registered as a contributor.
 */
class GeneralizedReservationTest {

    private final ModelElementId parentA = ModelElementId.fromString("A");
    private final ModelElementId parentB = ModelElementId.fromString("B");
    private final ModelElementId child = ModelElementId.fromString("child");

    /** Attach {@code child} to {@code parent}.children — a containment reference. */
    private MultiReferenceOperation attachTo(ModelElementId parent) {
        return new MultiReferenceOperation(parent, "children", true, 0, List.of(child));
    }

    // ---- a built-in extra dimension: containment / concurrent reparent ----

    @Test
    void concurrentReparentIsHardWithTheContainerDimension() {
        ReservationConflictDetector detector = new ReservationConflictDetector().withContainers(Set.of("children"));
        // Moving the same child under two different parents: a child has one container, so this contradicts.
        assertEquals(Severity.HARD, detector.severity(attachTo(parentA), attachTo(parentB)));
    }

    @Test
    void theClosedModelAndThePairwiseStrategyBothMissConcurrentReparent() {
        // Two adds on different owner elements → the multi-reference dimension sees no conflict, nor the strategy.
        assertEquals(Severity.NONE, new ReservationConflictDetector().severity(attachTo(parentA), attachTo(parentB)));
        assertEquals(Severity.NONE, new FineGrainedConflictStrategy().conflicts(attachTo(parentA), attachTo(parentB)));
    }

    @Test
    void sameContainerIsNotaReparentConflict() {
        ReservationConflictDetector detector = new ReservationConflictDetector().withContainers(Set.of("children"));
        MultiReferenceOperation attachAgain = new MultiReferenceOperation(parentA, "children", true, 1, List.of(child));
        // Same parent → the container agrees; only the structural index (soft) collision remains.
        assertEquals(Severity.SOFT, detector.severity(attachTo(parentA), attachAgain));
    }

    // ---- a developer-defined rule, registered as a contributor, no core change ----

    /** A domain reservation: any concurrent edit to a document's status conflicts — even to the same value. */
    private record StatusEdit(ModelElementId document) implements Reservation {
        @Override
        public Severity conflictsWith(Reservation other) {
            return other instanceof StatusEdit s && s.document.equals(document) ? Severity.HARD : Severity.NONE;
        }

        @Override
        public List<Object> keys() {
            return List.of(document);
        }
    }

    @Test
    void aCustomContributorAddsaWholeNewRuleWithoutTouchingTheCore() {
        ModelElementId doc = ModelElementId.fromString("doc");
        ReservationContributor statusRule = (primitives, sink) -> {
            for (AbstractOperation p : primitives) {
                if (p instanceof AttributeOperation a && a.featureName().equals("status")) {
                    sink.add(new StatusEdit(a.modelElementId()));
                }
            }
        };
        ReservationConflictDetector detector = new ReservationConflictDetector().withContributor(statusRule);

        // Two concurrent status edits to the SAME new value: the built-in slot rule says none (same value)...
        AttributeOperation edit1 = new AttributeOperation(doc, "status", "draft", "published");
        AttributeOperation edit2 = new AttributeOperation(doc, "status", "draft", "published");
        assertEquals(Severity.NONE, new ReservationConflictDetector().severity(edit1, edit2));
        // ...but the custom rule makes any concurrent status edit a hard conflict.
        assertEquals(Severity.HARD, detector.severity(edit1, edit2));

        // And it flows through detect(): the custom reservation's key makes the pair a candidate.
        assertEquals(1, detector.detect(List.of(edit2), List.of(edit1)).conflicts().size());
    }
}
