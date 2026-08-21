package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.clientkit.history.HistoryGateway;
import com.humanfactor.emf.repository.clientkit.history.VersionDiff;
import com.humanfactor.emf.repository.core.model.Project;
import com.humanfactor.emf.repository.core.operation.AbstractOperation;
import com.humanfactor.emf.repository.core.model.VersionId;

import java.util.List;

/**
 * SKETCH — the one genuine gap (feature 9). The kit ships invertible operations and change-set access but no packaged
 * "materialize the model as of version N". This is the ~20 lines that close it, built purely on neutral primitives, so
 * it belongs in the SDK (or the EMF bridge) rather than an editor. A read-only "as of vN" viewer wraps the returned
 * {@link Project} with {@code EmfModelMapper.toResource(...)}.
 *
 * <p>Direction matters: to go from a later {@code head} back to an earlier {@code target}, reverse each operation in
 * the change set, applied newest-first — the same unwind {@code WorkspaceLocator.baseStateOf} already does for pending.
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
        VersionDiff diff = history.changesBetween(projectId, target, knownVersion); // ops that took target -> known
        List<AbstractOperation> ops = diff.operations();
        // Undo them newest-first to walk known -> target.
        for (int i = ops.size() - 1; i >= 0; i--) {
            ops.get(i).reverse().apply(reconstructed);
        }
        return reconstructed;
    }

    /** Forward variant: apply a change set to walk an earlier {@code base} up to a later version. */
    public Project applyForward(Project base, VersionId from, VersionId to) {
        Project result = base.copy();
        for (AbstractOperation op : history.changesBetween(projectId, from, to).operations()) {
            op.apply(result);
        }
        return result;
    }
}
