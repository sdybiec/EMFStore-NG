package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.clientkit.history.HistoryGateway;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;

/**
 * The one genuine gap the SDK leaves (feature 9). The kit ships invertible operations and change-set access but no
 * packaged "materialize the model as of version N". This is the ~20 lines that close it, built purely on neutral
 * primitives — so it lives in the SDK layer, SWT-free, not the editor. A read-only "as of vN" viewer wraps the returned
 * {@link Project} with {@code EmfModelMapper.toResource(...)}.
 *
 * <p>Direction matters: to go from a later {@code known} version back to an earlier {@code target}, reverse each
 * operation in the change set and apply newest-first — the same unwind {@code WorkspaceLocator.baseStateOf} does for
 * pending edits, and it works because every {@link AbstractOperation} guarantees {@code reverse().reverse()} equals the
 * original.
 */
public final class TimeTravel {

    private final HistoryGateway history;
    private final String projectId;

    public TimeTravel(HistoryGateway history, String projectId) {
        this.history = history;
        this.projectId = projectId;
    }

    /**
     * Reconstruct the model as it stood at {@code target}, given a {@code known} version whose {@link Project} you
     * already hold (typically HEAD or the checkout base). Non-mutating: works on a copy.
     */
    public Project stateAt(Project known, VersionId knownVersion, VersionId target) {
        Project reconstructed = known.copy(); // never mutate the live model
        List<AbstractOperation> ops = history.changesBetween(projectId, target, knownVersion); // target -> known
        for (int i = ops.size() - 1; i >= 0; i--) { // undo newest-first to walk known -> target
            ops.get(i).reverse().apply(reconstructed);
        }
        return reconstructed;
    }

    /** Forward variant: apply a change set to walk an earlier {@code base} up to a later version. */
    public Project applyForward(Project base, VersionId from, VersionId to) {
        Project result = base.copy();
        for (AbstractOperation op : history.changesBetween(projectId, from, to)) {
            op.apply(result);
        }
        return result;
    }
}
