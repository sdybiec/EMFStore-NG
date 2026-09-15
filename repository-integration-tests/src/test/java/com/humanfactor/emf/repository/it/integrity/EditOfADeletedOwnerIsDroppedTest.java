package com.humanfactor.emf.repository.it.integrity;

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
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.validation.CommitValidator;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A kept local edit of an element the merge deleted is dropped, so the package the client re-commits is one the
 * server will take.
 *
 * <h2>The join this asserts, which neither side asserts alone</h2>
 * {@code DeleteMergeHarvestTest} pins the merge's output — the operation does not survive into the merged
 * pending. This pins the <em>consequence</em>: the resulting package is accepted by the real
 * {@link CommitValidator}, and the unrelated edit committed alongside it survives. That collateral is what makes
 * the defect worse than a dropped edit, and it only exists in the join. Before the fix, the merge's behaviour
 * looked defensible in isolation ("the edit is inert once the element is gone") and the validator's refusal
 * looked correct in isolation; each file read as right and the system lost a whole commit.
 *
 * <h2>How it was found</h2>
 * The torture generator edits only <em>stable seed</em> elements, which it never deletes, so no workload it ever
 * produced had an operation whose owner a concurrent actor could remove. Giving a deletable element containment
 * children was the first workload to reach the shape, and it failed within a few seeds on the first tier that
 * ran, with {@code operation on unknown element (use before create)}.
 */
class EditOfADeletedOwnerIsDroppedTest {

    private static final ModelElementId DOOMED = ModelElementId.fromString("doomed");
    private static final ModelElementId BYSTANDER = ModelElementId.fromString("bystander");
    private static final ModelElementId CHILD = ModelElementId.fromString("child");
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

    /** Head is the server: the base plus the incoming delete, and nothing of the local side. */
    private static InMemoryProject head() {
        InMemoryProject head = seeded();
        deleteDoomed().apply(head);
        return head;
    }

    @Test
    void theRecommittedPackageIsAcceptedAndTheUnrelatedEditSurvives() {
        InMemoryProject workspace = seeded();
        List<AbstractOperation> local = new ArrayList<>(List.of(
                new AttributeOperation(DOOMED, "title", null, "edited"),
                new AttributeOperation(BYSTANDER, "title", null, "untouched by any conflict")));
        for (AbstractOperation op : local) {
            op.apply(workspace);
        }

        MergeResult result = new Merger().merge(workspace, local, List.of(deleteDoomed()),
                new PreferLocalPolicy());

        assertDoesNotThrow(
                () -> new CommitValidator().validate(head(), new ChangePackage(result.mergedPending(), LOG)),
                "the merged package must be sayable against head; a surviving edit of the deleted element is "
                        + "refused as use-before-create and takes the whole batch with it");
        assertEquals(1, result.mergedPending().size(),
                "exactly the bystander's edit remains — the collateral that used to be lost: "
                        + result.mergedPending());
        assertTrue(result.mergedPending().toString().contains("bystander"), result.mergedPending().toString());
    }

    /**
     * A create in the same composite survives; only the link into the vanished parent goes.
     *
     * <p>The create-into-a-deleted-parent shape: the element the actor made is real work and becomes a root,
     * which is the same outcome a delete produces for any child it leaves behind (see
     * {@code ContainmentAcyclicConstraint} on why an uncontained element is legal).
     */
    @Test
    void aCreateInTheSameCompositeSurvivesWhileTheLinkIntoTheDeletedParentGoes() {
        InMemoryProject workspace = seeded();
        List<AbstractOperation> local = new ArrayList<>(List.of(new CompositeOperation(List.of(
                new CreateDeleteOperation(ModelElement.create(CHILD, "Node"), false),
                new MultiReferenceOperation(DOOMED, "parts", true, 0, List.of(CHILD))))));
        for (AbstractOperation op : local) {
            op.apply(workspace);
        }

        MergeResult result = new Merger().merge(workspace, local, List.of(deleteDoomed()),
                new PreferLocalPolicy());

        assertTrue(workspace.contains(CHILD), "the creation is real work and survives as a root");
        assertFalse(workspace.contains(DOOMED));
        assertDoesNotThrow(
                () -> new CommitValidator().validate(head(), new ChangePackage(result.mergedPending(), LOG)),
                "the create must still be committable on its own: " + result.mergedPending());
    }
}
