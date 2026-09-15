package com.humanfactor.emf.repository.client.workspace.directory;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Two actors moving one file into two different folders are graded as <b>one decision</b> — and always were, with
 * no {@link com.humanfactor.emf.repository.operation.ReparentOperation} anywhere near it.
 *
 * <h2>Why this file exists, when nothing here changed</h2>
 * The move-vs-move defect was never about moving. It was about the <b>direction the containment edge is stored
 * in</b>. EMF and Rubric both put the edge on the <em>parent</em> — a list of children — so a move writes two
 * different owner elements and the pairwise detector has no shared key to pair on. That is what
 * {@code ReparentOperation} was built to supply.
 *
 * <p>The directory structure stores it the other way round: {@code container} is a <b>single-valued reference on
 * the child</b>, pointing up. So a move is one {@link SingleReferenceOperation} on the child, two actors moving one
 * file write the same element and the same feature, and the rule the detector has always had pairs them. The child
 * is the shared key by construction rather than by design.
 *
 * <h2>And the invariant does not apply here either, for the same reason</h2>
 * {@code SingleContainerConstraint} counts how many elements point <em>at</em> a given one through a containment
 * feature, so it reads the parent&rarr;child direction. Pointed at {@code container} it reports the root as
 * "contained 2 times" by its two folders — measured, by asserting it here first and watching it fail.
 *
 * <p>That is not a gap in the constraint. A child&rarr;parent edge held in a <b>single-valued</b> reference makes
 * double containment <em>unrepresentable</em>, so there is nothing for a state invariant to catch. The invariant
 * exists precisely for the other direction, where two parents can each list the same child and the model has no
 * way to say that is wrong. One direction needs a runtime check and a new operation; the other needs neither.
 *
 * <p>So the honest answer for this model was to add <b>nothing</b>. This test is the evidence for that answer,
 * because "it already works" is a claim, and an unverified claim is exactly how a gap survives an audit that went
 * looking for it. Written when the browser client's file move was added, and deliberately asserting the property
 * rather than the implementation: if someone later re-models {@code container} as a list on the folder, this goes
 * red and says why.
 */
class ConcurrentDirectoryMovesAreGradedTest {

    private record Seeded(DirectoryFacade dir, ProjectSpace space, ModelElementId file) {
    }

    /** Two folders and one file in the first, shared by both actors as their common base. */
    private static Seeded seeded() {
        ProjectSpace space = new ProjectSpace("proj", new InMemoryProject());
        DirectoryFacade dir = new DirectoryFacade(space);
        dir.createFolder("", "Inbox");
        dir.createFolder("", "Archive");
        ModelElementId file = dir.createFile("Inbox", "notes.txt", "blob-1", 12L, "text/plain");
        return new Seeded(dir, space, file);
    }

    /** The operations one actor records by moving {@code file} to {@code destination}, from the shared base. */
    private static List<AbstractOperation> moveTo(Project base, ModelElementId file, String destination) {
        ProjectSpace actor = new ProjectSpace("proj", base.copy());
        new DirectoryFacade(actor).move(file, destination);
        return List.copyOf(actor.pendingOperations());
    }

    @Test
    void aMoveIsOneOperationKeyedOnTheFileItself() {
        Seeded seeded = seeded();

        List<AbstractOperation> ops = moveTo(seeded.space().project(), seeded.file(), "Archive");

        assertEquals(1, ops.size(), "a move writes the child's container reference and nothing else: " + ops);
        SingleReferenceOperation move = assertInstanceOf(SingleReferenceOperation.class, ops.get(0));
        assertEquals(seeded.file(), move.modelElementId(),
                "keyed on the file, not on either folder — which is what makes two of these pairable");
        assertEquals("container", move.featureName());
    }

    @Test
    void twoActorsMovingOneFileAreAskedOnce() {
        Seeded seeded = seeded();
        Project base = seeded.space().project().copy();
        ModelElementId archive = seeded.dir().resolve("Archive");

        List<AbstractOperation> mine = moveTo(base, seeded.file(), "Archive");
        List<AbstractOperation> theirs = moveTo(base, seeded.file(), "");

        Project workspace = base.copy();
        for (AbstractOperation op : mine) {
            op.apply(workspace);
        }
        MergeResult result = new Merger().merge(workspace, new ArrayList<>(mine), theirs, new PreferLocalPolicy());

        assertTrue(result.isMerged());
        assertEquals(1, result.decisions().size(),
                "one disagreement about where the file lives, asked once — no reparent involved, because the "
                        + "edge already lives on the child: " + result.decisions());
        assertEquals(List.of(archive), workspace.element(seeded.file()).references("container"),
                "the policy kept the local side, and the file has exactly one container — which a single-valued "
                        + "reference cannot fail to have, and that is the point rather than a weak assertion");
    }

    @Test
    void twoActorsMovingOneFileToTheSamePlaceAgree() {
        Seeded seeded = seeded();
        Project base = seeded.space().project().copy();

        List<AbstractOperation> mine = moveTo(base, seeded.file(), "Archive");
        List<AbstractOperation> theirs = moveTo(base, seeded.file(), "Archive");

        Project workspace = base.copy();
        for (AbstractOperation op : mine) {
            op.apply(workspace);
        }
        MergeResult result = new Merger().merge(workspace, new ArrayList<>(mine), theirs, new PreferLocalPolicy());

        assertEquals(0, result.decisions().size(),
                "both moved it to the same folder, which is not a disagreement: " + result.decisions());
    }
}
