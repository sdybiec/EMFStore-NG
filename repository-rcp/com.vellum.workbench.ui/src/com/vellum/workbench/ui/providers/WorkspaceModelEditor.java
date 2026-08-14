package com.vellum.workbench.ui.providers;

import com.vellum.workbench.ui.services.AutoUpdateService;

/**
 * A workbench editor that materializes a live workspace project and can re-materialize it on demand. Lets the
 * {@link AutoUpdateService} refresh open editors after a realtime auto-update advances a project — without the UI
 * bundle depending on the EMF bundle that provides the concrete editor (the emf bundle implements this; ui only
 * calls it). Implementations no-op unless they are live-editing the named project.
 */
public interface WorkspaceModelEditor {

    /** If this editor is live-editing {@code projectId}, re-materialize it from the current workspace state. */
    void reloadIfShowing(String projectId);

    /**
     * The id of the project this editor is showing, or {@code null} if it is not tied to a workspace project. Lets the
     * Model Explorer's Link-with-Editor affordance select the project of the active editor without depending on the
     * concrete editor input type. Defaults to {@code null}; concrete editors override.
     */
    default String editingProjectId() {
        return null;
    }
}
