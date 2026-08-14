package com.vellum.workbench.ui.actions;

import com.humanfactor.emf.repository.clientkit.WorkspaceModel;

/** Small shared helpers for the New Project / New Local Project actions (id validation). */
final public class LocalProjects {

    private LocalProjects() {
    }

    /**
     * Validates a proposed new project id for an {@code InputDialog}: returns an error message when it is blank or
     * already names a workspace project, or {@code null} when it is acceptable.
     */
    public static String validateNewId(WorkspaceModel workspace, String id) {
        if (id == null || id.isBlank()) {
            return "A project id is required";
        }
        String trimmed = id.trim();
        boolean taken = workspace.projects().stream().anyMatch(node -> node.projectId().equals(trimmed));
        return taken ? "A project named '" + trimmed + "' already exists in the workspace" : null;
    }
}
