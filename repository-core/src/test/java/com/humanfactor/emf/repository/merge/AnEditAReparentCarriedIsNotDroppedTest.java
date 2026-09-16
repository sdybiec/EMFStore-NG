package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A merged package must reproduce the workspace it came from — including when the package deletes an element it
 * edited earlier, and a reparent carried that edit's effect somewhere the delete does not reach.
 *
 * <h2>The safety argument that was false</h2>
 * {@code Merger.dropEditsOfAbsentOwners} drops a kept local edit whose owner the merge deleted, and its own
 * javadoc gives the reason it is safe: <em>"Because the operation was a no-op on the workspace, dropping it
 * preserves workspace == head-after-mergedPending."</em>
 *
 * <p>It asked whether the owner was present in the state the package <b>leaves</b>. The question it needed was
 * whether the owner is present in the state that operation <b>replays onto</b>. Those differ exactly when the
 * package edits an element it later deletes — and until {@link ReparentOperation} existed the difference could not
 * be observed, because the later delete erased the earlier edit either way: the child went down with its parent.
 *
 * <p>A reparent breaks the tie. It carries the edit's effect to a container the delete does not touch, so the add
 * was <b>not</b> a no-op, and dropping it removed an effect the workspace really had. The reparent that fed on it
 * was kept, found nothing to move on replay, and the client — which applied the move at record time, while the
 * parent was alive — held an edge its own committed package could not reproduce.
 *
 * <p>Found by the torture harness, one seed in fifty, and reduced to the shape below so it is pinned by something
 * deterministic rather than by a seed.
 */
class AnEditAReparentCarriedIsNotDroppedTest {

    private static final ModelElementId DOOMED = ModelElementId.fromString("doomed");
    private static final ModelElementId SURVIVOR = ModelElementId.fromString("survivor");
    private static final ModelElementId CHILD = ModelElementId.fromString("child");

    /** Head: the parent that will be deleted, and the one that will inherit the child. */
    private static InMemoryProject base() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(DOOMED, "Node"));
        project.addElement(ModelElement.create(SURVIVOR, "Node"));
        return project;
    }

    /**
     * Put a new child in {@code doomed}, move it to {@code survivor}, then delete {@code doomed} — the sequence the
     * torture generator stumbled into, in the order a user would do it.
     */
    private static List<AbstractOperation> local() {
        return new ArrayList<>(List.of(
                new CompositeOperation(List.of(
                        new CreateDeleteOperation(ModelElement.create(CHILD, "Node"), false),
                        new MultiReferenceOperation(DOOMED, "parts", true, 0, List.of(CHILD)))),
                new ReparentOperation(CHILD, DOOMED, "parts", 0, SURVIVOR, "parts", 0),
                new CreateDeleteOperation(ModelElement.create(DOOMED, "Node"), true)));
    }

    @Test
    void theWorkspaceIsReproducibleFromThePackageItCommits() {
        Project workspace = base();
        List<AbstractOperation> local = local();
        for (AbstractOperation op : local) {
            op.apply(workspace); // the recorder mutates at record time, while the parent is still alive
        }
        assertEquals(List.of(CHILD), workspace.element(SURVIVOR).references("parts"),
                "precondition: the move happened locally, and the surviving parent holds the child");

        MergeResult result = new Merger().merge(workspace, local, List.of(), new PreferLocalPolicy());

        Project replayed = base();
        for (AbstractOperation op : result.mergedPending()) {
            op.apply(replayed);
        }
        assertEquals(List.of(CHILD), replayed.element(SURVIVOR).references("parts"),
                "the package has to put the child where the workspace has it — dropping the add as 'an edit of a "
                        + "deleted element' left the reparent with nothing to move");
        assertEquals(replayed, workspace,
                "and the whole state must agree, which is the invariant the merge promises");
    }
}
