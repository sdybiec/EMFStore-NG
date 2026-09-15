package com.humanfactor.emf.repository.it.integrity;

import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.validation.CommitValidator;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>A known defect, pinned as a record rather than as a guarantee.</b> When a policy keeps a local edit of an
 * element the incoming span deleted, the merged package still carries that edit — and the server refuses the
 * <em>whole batch</em>, stranding every other edit in it.
 *
 * <h2>The two halves that disagree</h2>
 * {@code DeleteMergeHarvestTest} — harvested from EMFStore's {@code DeleteMergeTest} — documents the merge half
 * as deliberate: "the policy decides only whether the local edit is <i>kept as pending</i> (and it is inert once
 * the element is gone)". That is true of <b>applying</b> the operation, which does nothing once the element is
 * absent. It is not true of <b>committing</b> it: {@code CommitValidator} walks the package and refuses an
 * operation on an element it does not know, so an "inert" edit takes every unrelated edit in the same commit
 * down with it. This test asserts both halves in one place so the contradiction is visible rather than split
 * across two files that each look right.
 *
 * <h2>How it was found, and why it was hidden for so long</h2>
 * The torture generator edits only <b>stable seed</b> elements — ones it never deletes — so no workload it ever
 * produced had an operation whose owner a concurrent actor could remove. Giving a deletable element containment
 * children was the first workload to reach the shape, and it failed within a few seeds on the first tier that
 * ran, with {@code operation on unknown element (use before create)}.
 *
 * <p><b>Reproduction of the wider failure:</b> declare a containment feature in {@code EditGenerator}, parent
 * created elements under it, build every actor's {@code ApiChangeRecorder} with that policy, and run
 * {@code TierATortureTest} with {@code -Dvellum.torture=true}.
 *
 * <h2>Why this is a record and not a fix</h2>
 * The fix is a Phase-2b reconciliation in {@code Merger} — drop a kept local operation whose owner the merge
 * deleted, the sibling of the dangling-reference scrub and the redundant-delete drop already there. It was
 * written and verified: it makes the containment torture workload pass 52/52 with {@code -Dvellum.torture=true}.
 * It also makes {@code DeleteMergeHarvestTest.localEditVsRemoteDeleteIsOneDecision} fail, because that test
 * asserts the edit <em>is</em> kept. Changing what an existing check asserts is a decision to raise rather than
 * a fix to apply, so the fix is not in the tree and this record is.
 *
 * <p><b>When that decision is taken, this test is expected to fail.</b> That is its job.
 */
class EditOfADeletedOwnerIsUnsayableTest {

    private static final ModelElementId DOOMED = ModelElementId.fromString("doomed");
    private static final ModelElementId BYSTANDER = ModelElementId.fromString("bystander");
    private static final LogMessage LOG = new LogMessage("u", Instant.EPOCH, "m");

    private static InMemoryProject seeded() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(DOOMED, "Node"));
        project.addElement(ModelElement.create(BYSTANDER, "Node"));
        return project;
    }

    private static AbstractOperation deleteDoomed() {
        return new CreateDeleteOperation(ModelElement.create(DOOMED, "Node"), true);
    }

    /** Today's behaviour: the edit survives into the package the client will commit. */
    @Test
    void theMergeKeepsAnEditOfTheElementTheIncomingSpanDeleted() {
        InMemoryProject workspace = seeded();
        List<AbstractOperation> local = new ArrayList<>(List.of(
                new AttributeOperation(DOOMED, "title", null, "edited")));
        local.get(0).apply(workspace);

        MergeResult result = new Merger().merge(workspace, local, List.of(deleteDoomed()),
                new PreferLocalPolicy());

        assertEquals(1, result.decisions().size(), "the pair is graded, so a human was asked");
        assertTrue(result.mergedPending().toString().contains("doomed"),
                "if this no longer holds, the merge has learned to drop the edit and this record is obsolete: "
                        + result.mergedPending());
    }

    /**
     * And the consequence: the server refuses it. The bystander edit in the same package is collateral — it is
     * unrelated to the deleted element and is lost with it, which is what makes this worse than a dropped edit.
     */
    @Test
    void andTheServerRefusesTheWholeBatchIncludingUnrelatedEdits() {
        InMemoryProject workspace = seeded();
        List<AbstractOperation> local = new ArrayList<>(List.of(
                new AttributeOperation(DOOMED, "title", null, "edited"),
                new AttributeOperation(BYSTANDER, "title", null, "untouched by any conflict")));
        for (AbstractOperation op : local) {
            op.apply(workspace);
        }

        MergeResult result = new Merger().merge(workspace, local, List.of(deleteDoomed()),
                new PreferLocalPolicy());

        // Head is the server: the base plus the incoming delete, and nothing of the local side.
        InMemoryProject head = seeded();
        deleteDoomed().apply(head);

        ValidationException refused = assertThrows(ValidationException.class,
                () -> new CommitValidator().validate(head, new ChangePackage(result.mergedPending(), LOG)),
                "if the package is now accepted, the merge drops the unsayable edit and this record is obsolete");
        assertTrue(refused.getMessage().contains("doomed"), refused.getMessage());
    }
}
