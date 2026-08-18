package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;

/**
 * The host-facing reactions to a realtime auto-update, behind a toolkit-free seam (ADR&nbsp;0011). The headless
 * {@link AutoUpdateManager} decides <em>what</em> happened (applied / conflict) and calls these to make the host show
 * it — refresh its views, re-materialize open editors, or hand a hard conflict to an interactive merge UI. A GUI
 * integrator binds the real reactions (the RCP workbench binds one over {@code PlatformUI}/JFace + the Merge Wizard);
 * a headless embedder or test binds {@link NoUiAutoUpdateReactions}. Every method is invoked on the writer loop (the
 * manager marshals via its {@link com.humanfactor.emf.repository.clientkit.host.UiExecutor} first).
 */
public interface AutoUpdateReactions {

    /** Refresh whatever the host shows of a project after it advanced (or its head moved). */
    void refreshViews();

    /** Re-materialize any open editor that is live-editing {@code projectId} from its current project space. */
    void reloadEditors(String projectId);

    /**
     * Hand a hard conflict on {@code projectId} to the host's interactive merge UI, over the project's {@code sync}
     * gateway and open {@code space}. Returns {@code true} when the user resolved and applied the merge, so the caller
     * can clear the conflict badge; {@code false} if there was no UI to host it or the user dismissed it (the project
     * stays flagged).
     */
    boolean openMergeWizard(String projectId, SyncGateway sync, ProjectSpace space);
}
