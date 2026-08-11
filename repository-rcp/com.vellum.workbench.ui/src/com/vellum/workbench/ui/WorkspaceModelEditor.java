package com.vellum.workbench.ui;

/**
 * A workbench editor that materializes a live workspace project and can re-materialize it on demand. Lets the
 * {@link AutoUpdateService} refresh open editors after a realtime auto-update advances a project — without the UI
 * bundle depending on the EMF bundle that provides the concrete editor (the emf bundle implements this; ui only
 * calls it). Implementations no-op unless they are live-editing the named project.
 */
public interface WorkspaceModelEditor {

    /** If this editor is live-editing {@code projectId}, re-materialize it from the current workspace state. */
    void reloadIfShowing(String projectId);
}
