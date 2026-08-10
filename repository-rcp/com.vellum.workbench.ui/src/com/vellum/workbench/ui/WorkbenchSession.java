package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.WorkspaceModel;

/**
 * Holds the single {@link WorkspaceModel} for the running workbench (drill-down
 * {@code vellum-rcp-scaffolding-and-shell.md} §8, §10). The application advisor creates and restores the model at
 * startup and publishes it here; UI parts (e.g. the Model Explorer) read it. Kept in the UI bundle so the app
 * bundle (which depends on UI) can set it without the UI depending back on the app.
 */
public final class WorkbenchSession {

    private static volatile WorkspaceModel workspaceModel;

    private WorkbenchSession() {
    }

    public static void setWorkspaceModel(WorkspaceModel model) {
        workspaceModel = model;
    }

    /** The active model, or {@code null} before {@code postStartup} has restored it. */
    public static WorkspaceModel workspaceModel() {
        return workspaceModel;
    }
}
