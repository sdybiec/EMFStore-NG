package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;

/**
 * The workbench-facing reactions to a realtime auto-update, behind an SWT-free seam (ADR&nbsp;0011 phase 2). The
 * headless {@link AutoUpdateService} orchestration decides <em>what</em> happened (applied / conflict) and calls these
 * to make the workbench show it — refresh the views, re-materialize open editors, or hand a hard conflict to the
 * interactive Merge Wizard. The workbench binds {@link WorkbenchAutoUpdateReactions} (all the {@code PlatformUI}/JFace
 * code lives there); a headless embedder or test binds {@link NoUiAutoUpdateReactions}. Every method is invoked on the
 * UI loop (the service marshals via its {@link UiExecutor} first).
 */
public interface AutoUpdateReactions {

    /** Refresh the History Browser and Model Explorer after a project advanced (or its head moved). */
    void refreshViews();

    /** Re-materialize any open editor that is live-editing {@code projectId} from its current project space. */
    void reloadEditors(String projectId);

    /**
     * Hand a hard conflict on {@code projectId} to the interactive Merge Wizard (the same one the manual Update uses),
     * over the project's {@code sync} gateway and open {@code space}. Returns {@code true} when the user resolved and
     * applied the merge, so the caller can clear the conflict badge; {@code false} if there was no UI to host it or the
     * user dismissed it (the project stays flagged).
     */
    boolean openMergeWizard(String projectId, SyncGateway sync, ProjectSpace space);
}
