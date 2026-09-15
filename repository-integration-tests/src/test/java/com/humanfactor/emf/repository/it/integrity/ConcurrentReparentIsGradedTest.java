package com.humanfactor.emf.repository.it.integrity;

import com.humanfactor.emf.repository.integrity.IntegrityViolation;
import com.humanfactor.emf.repository.integrity.SingleContainerConstraint;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Two actors moving one element to two different parents now merge as <b>one graded decision</b>, and the merged
 * state leaves the child in exactly one container.
 *
 * <h2>What this file used to say</h2>
 * It was {@code ConcurrentReparentIsNotGradedTest}: a record of the move-vs-move gap, asserting <em>zero</em>
 * decisions and a child contained twice, and carrying the instruction that when the fix landed the record should be
 * replaced by the guarantee. This is that replacement. The reasoning is worth keeping, because it is the reason the
 * fix has the shape it has.
 *
 * <p>A reparent used to be <b>two</b> operations — remove the child from the old parent's list, add it to the new
 * parent's — and each was well formed. {@code FineGrainedConflictStrategy} pairs two feature operations only when
 * they name the same element <em>and</em> the same feature, and the two adds name two different owners. So the
 * defect was never in the detector's rule: the two-operation form simply <b>has no shared key</b>. There is no
 * element both sides edit, so there is nothing to pair on, and set-union dutifully applied each add to its own
 * owner. {@code SingleContainerConstraint} could see the resulting state; nothing could see the conflict.
 *
 * <p>{@link ReparentOperation} gives the move a key by naming it once and keying it on the <b>child</b>. Two
 * reparents of one child then pair on the rule the detector already had, with no new pairing axis.
 *
 * <h2>The old shape still behaves the old way, and that is asserted below</h2>
 * The fix is in the operation, not in the merge, so a history already recorded as remove-plus-add is unchanged —
 * {@link #theTwoOperationFormIsStillUngraded()} pins that, so nobody reads the guarantee above as a claim about
 * commits that are already in a repository. Migrating those is a separate question and is not answered here.
 */
class ConcurrentReparentIsGradedTest {

    private static final ModelElementId OLD_PARENT = ModelElementId.fromString("old");
    private static final ModelElementId MINE = ModelElementId.fromString("mine");
    private static final ModelElementId THEIRS = ModelElementId.fromString("theirs");
    private static final ModelElementId CHILD = ModelElementId.fromString("child");
    private static final ContainmentPolicy OWNS = ContainmentPolicy.of(Set.of("parts"));

    /** The move as one operation: what a recorder emits today. */
    private static List<AbstractOperation> reparentTo(ModelElementId newParent) {
        return List.of(new ReparentOperation(CHILD, OLD_PARENT, "parts", 0, newParent, "parts", 0));
    }

    /** The move as two operations: what histories recorded before {@link ReparentOperation} existed still hold. */
    private static List<AbstractOperation> legacyReparentTo(ModelElementId newParent) {
        return List.of(
                new MultiReferenceOperation(OLD_PARENT, "parts", false, 0, List.of(CHILD)),
                new MultiReferenceOperation(newParent, "parts", true, 0, List.of(CHILD)));
    }

    private static InMemoryProject seeded() {
        InMemoryProject project = new InMemoryProject();
        ModelElement old = ModelElement.create(OLD_PARENT, "Node");
        old.references("parts").add(CHILD);
        project.addElement(old);
        project.addElement(ModelElement.create(MINE, "Node"));
        project.addElement(ModelElement.create(THEIRS, "Node"));
        project.addElement(ModelElement.create(CHILD, "Node"));
        return project;
    }

    private static MergeResult mergeLocalAgainst(InMemoryProject workspace,
                                                 List<AbstractOperation> local, List<AbstractOperation> incoming) {
        for (AbstractOperation op : local) {
            op.apply(workspace);
        }
        return new Merger().merge(workspace, new ArrayList<>(local), incoming, new PreferLocalPolicy());
    }

    @Test
    void twoReparentsOfOneChildAreOneDecision() {
        MergeResult result = mergeLocalAgainst(seeded(), reparentTo(MINE), reparentTo(THEIRS));

        assertTrue(result.isMerged(), "the merge does not abort");
        assertEquals(1, result.decisions().size(),
                "the two sides disagree about where the child goes, and a human is asked once: " + result.decisions());
    }

    @Test
    void theMergedStateLeavesTheChildInExactlyOneContainer() {
        InMemoryProject workspace = seeded();
        mergeLocalAgainst(workspace, reparentTo(MINE), reparentTo(THEIRS));

        assertEquals(List.of(CHILD), workspace.element(MINE).references("parts"),
                "the policy kept the local side");
        assertEquals(List.of(), workspace.element(THEIRS).references("parts"),
                "and the rejected side did not also get it");
        assertEquals(List.of(), workspace.element(OLD_PARENT).references("parts"),
                "the child did leave the container it started in — the decision picks a destination, it does not "
                        + "cancel the move");

        assertEquals(List.of(), new SingleContainerConstraint(OWNS).check(workspace),
                "and the state invariant that used to catch this now has nothing to report");
    }

    @Test
    void agreeingReparentsAreNotADecision() {
        MergeResult result = mergeLocalAgainst(seeded(), reparentTo(MINE), reparentTo(MINE));

        assertEquals(0, result.decisions().size(),
                "both sides moved the child to the same place, which is not a disagreement: " + result.decisions());
    }

    /**
     * The gap as it was, still there in the shape the fix does not reach. {@link ReparentOperation} changed what a
     * recorder <em>emits</em>; it did not rewrite operations already written down. A stream recorded as
     * remove-plus-add has no shared key, and no amount of detector work can give it one.
     */
    @Test
    void theTwoOperationFormIsStillUngraded() {
        InMemoryProject workspace = seeded();
        MergeResult result = mergeLocalAgainst(workspace, legacyReparentTo(MINE), legacyReparentTo(THEIRS));

        assertTrue(result.isMerged(), "the merge does not abort");
        assertEquals(0, result.decisions().size(),
                "no human is asked anything: the two adds are on different owner elements, so the pairwise "
                        + "detector never pairs them");

        assertEquals(List.of(CHILD), workspace.element(MINE).references("parts"));
        assertEquals(List.of(CHILD), workspace.element(THEIRS).references("parts"),
                "both parents kept the child — the removes agreed, the adds did not conflict, and set-union "
                        + "applied each to its own owner");

        List<IntegrityViolation> violations = new SingleContainerConstraint(OWNS).check(workspace);
        assertEquals(1, violations.size(),
                "the state invariant is what still catches the legacy form: " + violations);
        assertTrue(violations.get(0).message().contains("contained 2 times"), violations.get(0).message());
    }
}
