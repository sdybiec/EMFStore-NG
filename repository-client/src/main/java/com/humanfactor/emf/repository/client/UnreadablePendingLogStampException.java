package com.humanfactor.emf.repository.client;

import java.nio.file.Path;

/**
 * Thrown when a workspace's pending log carries a <b>live base-version stamp that cannot be read</b>: torn, or failing
 * its checksum.
 *
 * <h2>Why recovery stops instead of carrying on</h2>
 * A rebase writes the merged batch and the base version it now belongs to into one file and renames it into place,
 * then updates the header sidecar. The stamp is live only between those two steps, and in that window the sidecar
 * still names the base from before the merge. There is no second copy of the new base to fall back to: reading past a
 * damaged stamp pairs the rebased batch with the pre-merge base, and the next sync merges the same incoming changes a
 * second time — the duplicated operation in permanent history that finding&nbsp;#5 traced to exactly this pairing.
 *
 * <p>So the workspace refuses to open, and the pending operations stay on disk untouched. Nothing has been lost yet,
 * and nothing wrong has reached the server.
 *
 * <h2>When it is repaired instead</h2>
 * A live stamp means the crash came inside a rebase — between its rename and the retirement of the stamp at its end
 * — and the filesystem workspace store stages the new base snapshot, with the same version and commit token, just
 * before that rename. So {@code FilesystemWorkspaceStore.open} repairs a damaged stamp from the stage whenever the
 * stage was written for the batch now in the log, and this exception reaches a caller only when no such stage exists:
 * a log opened outside that store, or a stage that belongs to some other batch.
 *
 * <h2>What to do about it then</h2>
 * The batch is intact — each record carries its own checksum — and what is missing is which version it was rebased
 * onto. Discarding the local workspace and checking out again is always safe and loses the pending edits; recovering
 * them means re-recording them against a fresh checkout.
 *
 * <p>Host-only, like the store that throws it: it names a {@link Path}, and the browser's store has no stamp.
 */
@com.humanfactor.emf.repository.GwtIncompatible // filesystem impl — stripped from the browser transpile
public final class UnreadablePendingLogStampException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    /** Transient because a {@code Path} is not serializable; {@link #getMessage()} already names it. */
    private final transient Path log;

    UnreadablePendingLogStampException(Path log, String why) {
        super("cannot recover the pending log " + log + ": its base-version stamp is unreadable — " + why + ".\n"
                + "The stamp says which version a rebase moved the pending operations onto, and the header file "
                + "may still name the version from before that rebase. Opening with it would pair the operations "
                + "with the wrong base and duplicate changes on the next sync, so the workspace is not opened.\n"
                + "No staged base snapshot written for this batch was found to repair it from. The pending operations "
                + "are untouched on disk. Checking the project out again is safe and discards them; to keep them, "
                + "re-record them against a fresh checkout.");
        this.log = log;
    }

    /** The pending log whose stamp could not be read. Null on an instance that came back over a wire. */
    public Path log() {
        return log;
    }
}
