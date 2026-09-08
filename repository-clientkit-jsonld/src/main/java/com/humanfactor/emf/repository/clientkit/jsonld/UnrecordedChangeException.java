package com.humanfactor.emf.repository.clientkit.jsonld;

import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.util.List;

/**
 * Raised when the project an editor is recording was changed by something other than that editor.
 *
 * <h2>The gap this closes, and why it is not the one EMF has</h2>
 * {@link JsonLdEditor} records at the API: each edit method mutates the project and appends the exact operation in
 * one step. That is higher fidelity than observing — a move is recorded as a move, because the method knew it was a
 * move — and it has one structural weakness the EMF recorders do not. An EMF model notifies whoever mutates it, so
 * {@code NotificationChangeRecorder} sees an edit made by code it has never heard of. A {@code Project} notifies
 * nobody, so an edit that does not come through the editor is not merely unguarded, it is <b>unseen</b>.
 *
 * <p>What made that dangerous is not the missing guard but the silence. The editor's change package would still be
 * returned, still be well-formed, and still be committed — describing a model that no longer matched the one the
 * author was looking at. Applying it on another replica reproduces the state the editor believed in, not the state
 * on disk. That is the offline-first failure this codebase refuses everywhere else: not a coarser record, a wrong
 * one, arrived at silently.
 *
 * <p>So the editor keeps the project it started from and, when asked for a change package, checks that replaying
 * what it recorded reproduces what is actually there. The check is exact rather than heuristic — it is a diff, and
 * {@link #unrecorded()} carries what it found, so a caller can report precisely which edits went around the editor
 * rather than only that some did.
 *
 * <h2>What the caller can do about it</h2>
 * Fix the code that bypassed the editor, which is the real answer, or call
 * {@link JsonLdEditor#reconciledChangePackage} to fold the reconstruction in. Reconciling is offered rather than
 * done automatically because it is a fidelity downgrade for the bypassing edits — reconstructed by
 * {@link JsonLdSnapshotDiffer}, so a reordered many-valued feature arrives as remove-all-then-add-all and a retyped
 * node as delete-then-create. Correct, coarser, and the caller should know which of the two they are committing.
 */
public class UnrecordedChangeException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    private final transient List<AbstractOperation> unrecorded;

    UnrecordedChangeException(List<AbstractOperation> unrecorded) {
        super("the project was changed outside this editor, so the recorded operations do not describe it: "
                + unrecorded.size() + " unrecorded change(s), first " + Math.min(3, unrecorded.size()) + " — "
                + unrecorded.subList(0, Math.min(3, unrecorded.size()))
                + ". Committing this package would publish a version that does not match the model on disk. Route "
                + "the edit through the editor, or call reconciledChangePackage(..) to fold in a reconstruction of "
                + "it, which is correct but coarser than a recorded edit.");
        this.unrecorded = List.copyOf(unrecorded);
    }

    /** The operations that describe what changed outside the editor, as {@link JsonLdSnapshotDiffer} reconstructs it. */
    public List<AbstractOperation> unrecorded() {
        return unrecorded;
    }
}
