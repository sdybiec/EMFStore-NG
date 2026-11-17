package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.Project;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * <b>A project space holds what its editor shows</b>: after each edit, after undoing them and after a redo.
 *
 * <h2>Why this exists</h2>
 * An editor records its edits into a {@link ProjectSpace}, and {@code ProjectSpace.record} expects the edit to be in
 * the space's project already, so that the project stays "base plus pending". An editor whose model <em>is</em> the
 * project gets that for free. One that edits a <b>copy</b>, materialized from the project into a model of its own,
 * has to apply each edit to the space as well. Three editors in this repository edit a copy, and none did:
 *
 * <ul>
 *   <li>the workbench's live resource and its reflective editor,</li>
 *   <li>and the SDK's {@code VellumEmfEditingSession}.</li>
 * </ul>
 *
 * The edits reached the pending list and the commit, so the server and every other client were right, while the
 * author's own space kept the old content under the new version. Anything rebuilt from it showed the edits undone.
 * It was reported as a drag-and-drop reorder that a second workbench checked out correctly and the author's own
 * editor reverted.
 *
 * <p>Every test those editors had checked what was <em>recorded</em> or <em>committed</em>, so all of them passed.
 * The SDK's thirteen SWT tests, sync included, passed with the defect present. This contract checks the one thing
 * none of them did, the space against the editor, for any editor that supplies an {@link Editing}.
 *
 * <h2>What an implementation supplies</h2>
 * A fresh {@link Editing}: an editor over a fresh space, before any edit, driven through the editor's
 * <b>own</b> edit and undo path (its command stack, its notifications), never by writing to the space directly. A
 * contract the test can satisfy by doing the editor's job for it proves nothing about the editor.
 *
 * <h2>Compared how</h2>
 * By {@link ProjectDigest#differences}, the one definition of "same model" the server and the torture oracle use.
 * It keeps the order of multi-valued features, which is what the reported defect was about, and a mismatch names
 * the element and facet that differ.
 *
 * <p>Two edits rather than one, and the first should <b>reorder</b> a multi-valued feature, the shape of the
 * reported defect.
 *
 * <h2>Which check guards which direction</h2>
 * Over a <b>copy</b>, the failure is a space that lags the editor, and the agreement checks see it at every step.
 * Over a <b>write-through</b> model the space's project is the editor's model, so the two always agree and the
 * agreement checks cannot fail. The failure there is an edit applied <em>twice</em>, and it shows only as a wrong
 * model. The <b>round trips</b> catch it: two undos must restore the original, and a redo must reproduce the
 * post-edit model. Measured, not assumed. With the recorders forced to apply over a write-through model, the
 * forward edits were idempotent and passed, and only the undo round trip failed. It was the only test of the
 * module's 320 that noticed.
 */
public abstract class EditedModelReachesTheSpaceContract {

    /** One editor over one space, before any edit. */
    public interface Editing extends AutoCloseable {

        /** The space the editor records into. */
        ProjectSpace space();

        /**
         * What the editor shows now, as a {@link Project}: what a commit of the space ought to carry. For an EMF
         * editor, its resource mapped back with {@code EmfModelMapper.toProject}.
         */
        Project shown();

        /**
         * The space's project in the form {@link #shown()} is in. By default the project itself; an editor whose
         * space carries structure its model never shows (EMF's reserved {@code Model} node) strips it here.
         */
        default Project spaceAsShown() {
            return space().project();
        }

        /** Makes edit {@code n} (0, then 1) through the editor. Each must change what is shown. */
        void edit(int n);

        /** Undoes the editor's most recent edit through its own undo. */
        void undo();

        /** Redoes the editor's most recently undone edit through its own redo. */
        void redo();

        @Override
        default void close() {
        }
    }

    /** A fresh editor over a fresh space. Called once per test. */
    protected abstract Editing open();

    @Test
    void eachEditChangesWhatTheEditorShows() {
        try (Editing editing = open()) {
            String before = ProjectDigest.of(editing.shown());
            editing.edit(0);
            String afterFirst = ProjectDigest.of(editing.shown());
            editing.edit(1);
            assertNotEquals(before, afterFirst, "edit 0 changed nothing the editor shows, so every other check in "
                    + "this contract would pass over an editor that never edits");
            assertNotEquals(afterFirst, ProjectDigest.of(editing.shown()), "edit 1 changed nothing the editor shows");
        }
    }

    @Test
    void afterTheEditsTheSpaceHoldsWhatTheEditorShows() {
        try (Editing editing = open()) {
            agree(editing, "before any edit");
            editing.edit(0);
            agree(editing, "after edit 0");
            editing.edit(1);
            agree(editing, "after edit 1");
        }
    }

    @Test
    void undoingTheEditsTakesTheSpaceBackWithTheEditor() {
        try (Editing editing = open()) {
            String original = ProjectDigest.of(editing.shown());
            editing.edit(0);
            editing.edit(1);
            editing.undo();
            agree(editing, "after undoing edit 1");
            editing.undo();
            agree(editing, "after undoing edit 0");
            assertEquals(original, ProjectDigest.of(editing.shown()), "two undos did not restore the editor's "
                    + "model. Either its undo is broken, or edits are being applied twice to a model that is the "
                    + "project itself (write-through), where the space and the editor are one object, so they "
                    + "always agree and a double apply shows only as the wrong model");
        }
    }

    @Test
    void aRedoTakesTheSpaceForwardWithTheEditor() {
        try (Editing editing = open()) {
            editing.edit(0);
            String edited = ProjectDigest.of(editing.shown());
            editing.undo();
            editing.redo();
            agree(editing, "after redoing edit 0");
            assertEquals(edited, ProjectDigest.of(editing.shown()), "a redo did not reproduce the edited model. "
                    + "Either its redo is broken, or the edit is applied twice to a write-through model (see the "
                    + "undo test)");
        }
    }

    private static void agree(Editing editing, String when) {
        List<String> differences = ProjectDigest.differences(editing.shown(), editing.spaceAsShown(), 5);
        if (!differences.isEmpty()) {
            fail(when + ", the space does not hold what the editor shows (expected: the editor, actual: the space): "
                    + differences + ". A commit would label the space's content with the new version, and anything "
                    + "rebuilt from the space would show the edits undone.");
        }
    }
}
