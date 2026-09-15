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

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>A known gap, pinned as a record rather than as a guarantee.</b> Two actors reparenting one element to two
 * different parents merge with <em>no decision at all</em>, and the element ends up in two containers.
 *
 * <h2>Why it happens</h2>
 * A reparent is two operations: remove the child from the old parent's containment list, add it to the new
 * parent's. Each side alone is well formed. The two adds are {@code MultiReferenceOperation}s on
 * <em>different owner elements</em>, and {@code FineGrainedConflictStrategy} grades a feature-operation pair as
 * conflicting only when they share an element and a feature — so two adds naming the same child on two different
 * parents look, to the detector, exactly like two unrelated edits. Nothing in the pairwise view is wrong; the
 * damage is a property of the resulting <em>state</em>, which is why {@code SingleContainerConstraint} sees it
 * and the merge does not.
 *
 * <h2>Why this test exists in this shape</h2>
 * This is the move-vs-move class the containment options list called stage D. It is not fixed, and the torture
 * generator therefore does not emit concurrent reparents: if it did, {@code ConvergenceOracle}'s containment
 * check would fail on essentially every adversarial run, and the tempting repair would be to weaken the oracle —
 * turning a real defect into a missing assertion. Recording it here instead keeps the oracle honest about what
 * the system guarantees and keeps the gap visible.
 *
 * <p><b>When stage D lands, this test is expected to fail.</b> That is its job: the assertions below describe
 * today's behaviour, so a fix forces whoever makes it to come here, see the reasoning, and replace the record
 * with the guarantee.
 */
class ConcurrentReparentIsNotGradedTest {

    private static final ModelElementId OLD_PARENT = ModelElementId.fromString("old");
    private static final ModelElementId MINE = ModelElementId.fromString("mine");
    private static final ModelElementId THEIRS = ModelElementId.fromString("theirs");
    private static final ModelElementId CHILD = ModelElementId.fromString("child");
    private static final ContainmentPolicy OWNS = ContainmentPolicy.of(Set.of("parts"));

    /** Moving {@code child} out of {@code old} and into {@code newParent} — what a reparent records. */
    private static List<AbstractOperation> reparentTo(ModelElementId newParent) {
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

    @Test
    void twoReparentsOfOneChildMergeWithoutAnyDecision() {
        InMemoryProject workspace = seeded();
        List<AbstractOperation> local = new ArrayList<>(reparentTo(MINE));
        for (AbstractOperation op : local) {
            op.apply(workspace);
        }

        MergeResult result = new Merger().merge(workspace, local, reparentTo(THEIRS), new PreferLocalPolicy());

        assertTrue(result.isMerged(), "the merge does not abort");
        assertEquals(0, result.decisions().size(),
                "no human is asked anything: the two adds are on different owner elements, so the pairwise "
                        + "detector never pairs them. If this is now non-zero, move-vs-move has been graded and "
                        + "this whole test should be replaced by the guarantee");
    }

    @Test
    void theMergedStateLeavesTheChildInTwoContainers() {
        InMemoryProject workspace = seeded();
        List<AbstractOperation> local = new ArrayList<>(reparentTo(MINE));
        for (AbstractOperation op : local) {
            op.apply(workspace);
        }
        new Merger().merge(workspace, local, reparentTo(THEIRS), new PreferLocalPolicy());

        assertEquals(List.of(CHILD), workspace.element(MINE).references("parts"));
        assertEquals(List.of(CHILD), workspace.element(THEIRS).references("parts"),
                "both parents kept the child — the removes agreed, the adds did not conflict, and set-union "
                        + "applied each to its own owner");

        List<IntegrityViolation> violations = new SingleContainerConstraint(OWNS).check(workspace);
        assertEquals(1, violations.size(),
                "the state invariant catches what the operation-pair detector cannot. If this is now empty, the "
                        + "merge has learned to reconcile a reparent and this record is obsolete: " + violations);
        assertTrue(violations.get(0).message().contains("contained 2 times"), violations.get(0).message());
    }
}
