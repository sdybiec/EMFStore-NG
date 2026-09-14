package com.humanfactor.emf.repository.it.integrity;

import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.conflict.ConflictDetector;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.conflict.Severity;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.Canonization;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.validation.CommitValidator;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Two actors delete the same element. That is <b>not</b> a conflict, and this pins the decision.
 *
 * <h2>Why it needs pinning</h2>
 * {@code Reservations.Existence} returns {@code Severity.NONE} when both sides carry {@code ExistenceRole.DELETE},
 * and {@code FineGrainedConflictStrategy} never matches a delete against another delete. Neither says so out
 * loud: the verdict is the <em>absence</em> of a rule, so nothing distinguishes "we decided double-delete
 * converges" from "nobody thought about it". A rule that exists only as a gap is one refactor away from becoming
 * a different rule by accident.
 *
 * <h2>What makes NONE the right answer, and where that is proven</h2>
 * Not here, deliberately — it is already proven elsewhere and re-proving it would be a second definition of the
 * same contract:
 * <ul>
 *   <li>{@code MergeIntegrityReconciliationTest} — the {@code Merger} drops a local delete the incoming span
 *       already applied, including one nested inside a composite.</li>
 *   <li>{@code CanonizationTest} and {@code PendingDeleteCommitRegressionTest} — a duplicate delete in the
 *       pending log is dropped, so the commit is not rejected with "delete of unknown element".</li>
 *   <li>{@code merge/double-delete-converges.json} — the same scenario in the Java/JS parity corpus.</li>
 * </ul>
 * This test covers the one link none of those touch: <b>the detector's own verdict</b>.
 *
 * <h2>The discriminator is the point</h2>
 * Asserting {@code NONE} alone is nearly vacuous — {@code NONE} is also what two entirely unrelated operations
 * get. What makes the assertion mean something is the trio: on the <em>same element</em>, delete-vs-delete is
 * {@code NONE} while delete-vs-edit is {@code HARD}. That pair says the verdict is a decision about the pair
 * rather than an accident of the element being untouched, and it is the thing that would change if the rule were
 * refactored away.
 */
class DeleteVsDeleteConvergesTest {

    private static final String TYPE = "TestElement";
    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final ModelElementId OTHER = ModelElementId.fromString("other");
    private static final ModelElementId PARENT = ModelElementId.fromString("parent");
    private static final ModelElementId CHILD = ModelElementId.fromString("child");
    private static final LogMessage LOG = new LogMessage("u", Instant.EPOCH, "m");

    private static AbstractOperation delete(ModelElementId id) {
        return new CreateDeleteOperation(ModelElement.create(id, TYPE), true);
    }

    private static AbstractOperation deleteSubtree(ModelElementId... ids) {
        List<ModelElement> elements = new ArrayList<>();
        for (ModelElementId id : ids) {
            elements.add(ModelElement.create(id, TYPE));
        }
        return new CreateDeleteOperation(elements, true);
    }

    private static Severity fineGrained(AbstractOperation a, AbstractOperation b) {
        return new ConflictDetector(new FineGrainedConflictStrategy()).conflicts(a, b);
    }

    private static boolean reservationBackedFindsHard(AbstractOperation incoming, AbstractOperation local) {
        return ConflictDetector.reservationBacked(FeatureConflictPolicy.defaults())
                .detect(List.of(incoming), List.of(local)).hasHardConflict();
    }

    @Test
    void twoDeletesOfTheSameElementConvergeRatherThanConflict() {
        assertEquals(Severity.NONE, fineGrained(delete(BOOK), delete(BOOK)),
                "two deletes of the same element agree about the outcome — the element is gone either way — so "
                        + "there is nothing for a human to decide and grading it HARD would stop a sync that has "
                        + "no disagreement in it");
        assertFalse(reservationBackedFindsHard(delete(BOOK), delete(BOOK)),
                "the reservation engine must agree; two Existence(book, DELETE) reservations are the same claim "
                        + "made twice, not a contested one");
    }

    @Test
    void theSameElementDeletedAgainstAnEditIsStillHard() {
        // The discriminator. Without this, the NONE above is indistinguishable from "this pair was never graded".
        assertEquals(Severity.HARD, fineGrained(delete(BOOK), new AttributeOperation(BOOK, "title", null, "x")),
                "delete-vs-edit of the SAME element must stay HARD, or the NONE above is not a decision about "
                        + "double-delete but a hole that swallows every delete pairing");
        assertEquals(Severity.NONE, fineGrained(delete(BOOK), delete(OTHER)),
                "and deletes of different elements are simply unrelated");
    }

    @Test
    void aSubtreeDeletedTwiceConvergesTheSameWay() {
        // The rule is per-element, so it must hold for the multi-element form too — including when the two sides
        // overlap only partly, which is a delete of a child by one actor and of the whole subtree by the other.
        assertEquals(Severity.NONE, fineGrained(deleteSubtree(PARENT, CHILD), deleteSubtree(PARENT, CHILD)),
                "the same subtree deleted twice is the same claim twice");
        assertEquals(Severity.NONE, fineGrained(deleteSubtree(PARENT, CHILD), delete(CHILD)),
                "one actor deleting the subtree and another deleting a member of it still agree about every "
                        + "element either of them names");
    }

    /**
     * The consequence the NONE verdict is cashed against: the merged package the client re-commits must be
     * acceptable to the server. A redundant delete left in it is refused with "delete of unknown element", and
     * {@code Canonization}'s javadoc says that refusal strands every other edit in the batch.
     *
     * <p>Run through the real {@code Merger} and the real {@code CommitValidator} rather than either in
     * isolation, because the failure only exists in the join: the merger decides what to keep, and the validator
     * decides whether what it kept is sayable against head.
     */
    @Test
    void whatTheMergerKeepsAfterADoubleDeleteIsAcceptedByTheServer() {
        for (Overlap overlap : List.of(
                new Overlap("identical deletes", delete(BOOK), delete(BOOK), List.of(BOOK)),
                new Overlap("identical subtree deletes", deleteSubtree(PARENT, CHILD),
                        deleteSubtree(PARENT, CHILD), List.of(PARENT, CHILD)),
                new Overlap("local deletes the subtree, incoming deletes one member",
                        deleteSubtree(PARENT, CHILD), delete(CHILD), List.of(PARENT, CHILD)))) {

            InMemoryProject workspace = seeded(overlap.present());
            List<AbstractOperation> local = new ArrayList<>(List.of(overlap.local()));
            overlap.local().apply(workspace);

            MergeResult result = new Merger()
                    .merge(workspace, local, List.of(overlap.incoming()), new PreferLocalPolicy());
            assertTrue(result.isMerged(), overlap.name() + ": a double delete must merge, not conflict");

            // Head is the server: base plus the incoming span, and nothing of the local one.
            InMemoryProject head = seeded(overlap.present());
            overlap.incoming().apply(head);

            try {
                new CommitValidator().validate(head, new ChangePackage(result.mergedPending(), LOG));
            } catch (ValidationException rejected) {
                fail(overlap.name() + ": the merge kept an operation the server refuses — " + rejected.getMessage()
                        + ". A double delete converges precisely BECAUSE the redundant delete is dropped; keeping "
                        + "one makes the re-commit unsayable and strands every other edit in the batch");
            }
        }
    }

    /**
     * The same question one layer over: a single pending SEQUENCE that deletes the same element twice.
     * {@code Canonization.dropRedundantDeletes} exists for exactly this and tracks {@code cd.modelElementId()},
     * so the partial-overlap shape is worth asking about rather than assuming.
     */
    @Test
    void aCanonizedSequenceNeverDeletesAnElementTwice() {
        List<AbstractOperation> canonized =
                Canonization.canonize(List.of(deleteSubtree(PARENT, CHILD), delete(CHILD)));
        try {
            new CommitValidator().validate(seeded(List.of(PARENT, CHILD)), new ChangePackage(canonized, LOG));
        } catch (ValidationException rejected) {
            fail("a pending sequence deleting a subtree and then one of its members canonized to something the "
                    + "server refuses — " + rejected.getMessage() + " — which is the refusal Canonization's own "
                    + "javadoc says strands every other edit in the batch");
        }
    }

    private record Overlap(String name, AbstractOperation local, AbstractOperation incoming,
                           List<ModelElementId> present) {
    }

    private static InMemoryProject seeded(List<ModelElementId> ids) {
        InMemoryProject project = new InMemoryProject();
        for (ModelElementId id : ids) {
            project.addElement(ModelElement.create(id, TYPE));
        }
        return project;
    }
}
