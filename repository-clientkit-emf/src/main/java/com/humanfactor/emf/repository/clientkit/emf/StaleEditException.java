package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.util.List;

/**
 * <b>An edit refused because the model it was made against has changed underneath it.</b>
 *
 * <p>An editor that edits a copy of a project, materialized when it opened, records each edit from the copy's
 * point of view: an attribute change carries the value the copy showed as the one it replaced. When a remote commit
 * has since been applied to the project and the copy was not refreshed, that recorded old value is no longer what
 * the project holds. Applying the edit anyway (an attribute operation does not check the value it replaces)
 * overwrote the remote change in the project, the commit carried the overwrite to the server, and the peer's change
 * was lost without either user being told. That was measured in the workbench with the generated EXTLibrary editor,
 * whose copy is never refreshed.
 *
 * <p>So a recorder working over a copy checks each edit against the project before applying it (see
 * {@code StaleEdits}), and refuses one that does not fit: nothing is applied, nothing is recorded, and this is
 * raised in its place. How it reaches the user depends on the recorder: {@link NotificationChangeRecorder} and
 * {@link TransactionalChangeRecorder} throw it to their caller, and {@link CommandStackChangeRecorder}, which must
 * never throw at its command stack, hands it to its {@link CommandStackChangeRecorder#onRecordingFailure recording
 * failure sink}.
 *
 * <p>The copy the editor shows is not changed by the refusal: it still shows the edit, which is now in neither the
 * project nor the commit. Undo reverts it there. Reopening the editor shows the project as it is.
 */
public final class StaleEditException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    private final transient AbstractOperation edit;
    private final List<String> differences;

    StaleEditException(AbstractOperation edit, List<String> differences) {
        super("This edit was made against a view of the model that is out of date: the project has changed since "
                + "that view was taken, and recording the edit would overwrite a change its author never saw. It was "
                + "not recorded and will not be committed. Where the edit and the project disagree:\n  "
                + String.join("\n  ", differences));
        this.edit = edit;
        this.differences = List.copyOf(differences);
    }

    /** The edit that was refused, as the recorder made it. */
    public AbstractOperation edit() {
        return edit;
    }

    /**
     * Where the edit and the project disagree: one line per element facet, naming what the project holds and what
     * the edit assumed it held.
     */
    public List<String> differences() {
        return differences;
    }
}
