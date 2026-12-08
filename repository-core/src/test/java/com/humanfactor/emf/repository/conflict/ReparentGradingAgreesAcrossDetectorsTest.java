package com.humanfactor.emf.repository.conflict;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * The reservation vocabulary and the pairwise strategy grade a reparent <b>the same way</b>.
 *
 * <h2>The contract this defends</h2>
 * {@code ReservationContributors}' own javadoc says {@code standard()} "reproduces the pairwise
 * {@link FineGrainedConflictStrategy} exactly". That was false for {@link ReparentOperation} in two
 * independent ways, and both were silent:
 *
 * <ul>
 *   <li>No contributor produced a reservation for a reparent, so two actors moving one child to two different
 *       parents raised <b>zero</b> conflicts in the reservation engine while the pairwise strategy graded them
 *       {@code HARD}. That is the move-vs-move class, which {@code ReparentOperation} exists to make gradable.</li>
 *   <li>{@code uses()} read only {@code modelElementId()}, which for this operation is the <em>pairing key</em>
 *       (the child) rather than the elements it writes, so a delete of either parent reserved nothing against
 *       the move. Third independent copy of "what ids does this operation name" to need teaching.</li>
 * </ul>
 *
 * <h2>Why the torture harness could not find this</h2>
 * {@code ConvergenceOracle.assertDetectorSelfAgreement} already compares the two detectors on every pair of a
 * prefix of the accepted history, on every torture run, and it stayed green throughout. The workload is the
 * reason: the generator reparents an actor's <b>own</b> creations between that actor's <b>own</b> parents, so
 * two actors can never move the same child and the disagreeing pair is unreachable by construction.
 *
 * <p>That is the general shape worth keeping: <b>an agreement oracle is only as strong as the pairs the
 * workload can put in front of it</b>. Widening the generator to move shared elements would reach this, and
 * when this was written would also have dragged in the known-defect shapes the generator then avoided — so the
 * property is asserted directly here instead, where it costs four operations and no seed. (The generator has
 * since gained a shared grove fixture for move-vs-move, and both known-defect shapes are fixed; the direct
 * assertion stays because it is the cheap one.)
 */
class ReparentGradingAgreesAcrossDetectorsTest {

    private static final ModelElementId CHILD = ModelElementId.fromString("child");
    private static final ModelElementId FROM = ModelElementId.fromString("from");
    private static final ModelElementId TO_A = ModelElementId.fromString("toA");
    private static final ModelElementId TO_B = ModelElementId.fromString("toB");
    private static final String PARTS = "parts";

    private final FeatureConflictPolicy policy = FeatureConflictPolicy.defaults();
    private final FineGrainedConflictStrategy pairwise = new FineGrainedConflictStrategy(policy);
    private final ReservationConflictDetector reservation = new ReservationConflictDetector(policy);

    private static ReparentOperation moveTo(ModelElementId newParent) {
        return new ReparentOperation(CHILD, FROM, PARTS, 0, newParent, PARTS, 0);
    }

    /** Both detectors must answer identically — the assertion, stated once and reused. */
    private void assertAgree(AbstractOperation a, AbstractOperation b, String what) {
        Severity expected = pairwise.conflicts(a, b);
        assertEquals(expected, reservation.severity(a, b),
                "the reservation detector must match the pairwise strategy on " + what + ": " + a + " vs " + b);
        assertEquals(expected, reservation.severity(b, a), "and it must be symmetric: " + what);
    }

    @Test
    void twoActorsMovingOneChildToDifferentParentsConflictInBothDetectors() {
        ReparentOperation a = moveTo(TO_A);
        ReparentOperation b = moveTo(TO_B);

        assertNotEquals(Severity.NONE, pairwise.conflicts(a, b),
                "precondition: the pairwise strategy grades move-vs-move, which is why ReparentOperation exists");
        assertAgree(a, b, "two reparents of one child to different parents");
    }

    @Test
    void twoActorsMovingOneChildToTheSameParentAgreeInBothDetectors() {
        assertEquals(Severity.NONE, pairwise.conflicts(moveTo(TO_A), moveTo(TO_A)),
                "precondition: the two sides doing the same thing is not a conflict");
        assertAgree(moveTo(TO_A), moveTo(TO_A), "two reparents that agree");
    }

    /**
     * The same element but a different containment feature is still a disagreement — which is why the
     * reservation's value is the pair {@code (newParent, newFeature)} and not the parent alone.
     */
    @Test
    void theDestinationFeatureIsPartOfTheDisagreement() {
        ReparentOperation intoParts = new ReparentOperation(CHILD, FROM, PARTS, 0, TO_A, PARTS, 0);
        ReparentOperation intoSections = new ReparentOperation(CHILD, FROM, PARTS, 0, TO_A, "sections", 0);
        assertAgree(intoParts, intoSections, "one destination element, two destination features");
    }

    @Test
    void deletingEitherParentIsGradedByBothDetectors() {
        assertAgree(deleteOf(FROM), moveTo(TO_A), "delete of the old parent vs the move");
        assertAgree(deleteOf(TO_A), moveTo(TO_A), "delete of the new parent vs the move");
        assertAgree(deleteOf(CHILD), moveTo(TO_A), "delete of the moved child vs the move");
    }

    /**
     * The whole-list path as well as the pairwise one: the inverted index must find the same conflicts the
     * brute-force pairing does. A reservation with the wrong {@code keys()} passes the pair check and fails
     * here, because the index would never bring the two operations together to be compared at all.
     */
    @Test
    void theInvertedIndexFindsItToo() {
        List<AbstractOperation> incoming = List.of(moveTo(TO_A));
        List<AbstractOperation> local = List.of(moveTo(TO_B));

        ConflictResult indexed = reservation.detect(incoming, local);
        ConflictResult paired = new ConflictDetector(pairwise).detect(incoming, local);

        assertEquals(paired.conflicts().size(), indexed.conflicts().size(),
                "the index and the brute-force pairing must find the same conflicts; got indexed="
                        + indexed.conflicts() + " paired=" + paired.conflicts());
        assertNotEquals(0, indexed.conflicts().size(),
                "and it must be a real finding rather than two empty lists agreeing");
    }

    private static CreateDeleteOperation deleteOf(ModelElementId id) {
        return new CreateDeleteOperation(ModelElement.create(id, "Node"), true);
    }
}
