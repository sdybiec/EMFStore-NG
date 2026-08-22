package com.humanfactor.emf.repository.clientkit;

/**
 * A change in the {@link WorkspaceView} (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §8). Carries
 * the {@link Kind} and, where one applies, the {@link ProjectSpaceView} it concerns ({@code null} for workspace-wide
 * events such as {@link Kind#LOADED}).
 */
public record WorkspaceEvent(Kind kind, ProjectSpaceView project) {

    public enum Kind {
        /** The workspace registry was (re)loaded from the store; the whole tree should refresh. */
        LOADED,
        /** A project was added to the workspace. */
        PROJECT_ADDED,
        /** A project's lifecycle {@link ProjectState} changed (e.g. LOCAL → SHARED). */
        PROJECT_STATE_CHANGED,
        /** A project space was materialized (lazily opened). */
        PROJECT_OPENED,
        /** A project was removed from the local workspace (its server copy, if any, is untouched). */
        PROJECT_REMOVED,
        /** A project's local (workspace) name changed; its server identity is unchanged. */
        PROJECT_RENAMED,
        /** The workspace directory tree changed (a directory created/renamed/moved/deleted, or a project moved between
         *  directories); the whole tree should refresh. Project-specific move events also carry the moved project. */
        DIRECTORIES_CHANGED
    }

    public static WorkspaceEvent loaded() {
        return new WorkspaceEvent(Kind.LOADED, null);
    }

    public static WorkspaceEvent added(ProjectSpaceView project) {
        return new WorkspaceEvent(Kind.PROJECT_ADDED, project);
    }

    public static WorkspaceEvent stateChanged(ProjectSpaceView project) {
        return new WorkspaceEvent(Kind.PROJECT_STATE_CHANGED, project);
    }

    public static WorkspaceEvent opened(ProjectSpaceView project) {
        return new WorkspaceEvent(Kind.PROJECT_OPENED, project);
    }

    public static WorkspaceEvent removed(ProjectSpaceView project) {
        return new WorkspaceEvent(Kind.PROJECT_REMOVED, project);
    }

    public static WorkspaceEvent renamed(ProjectSpaceView project) {
        return new WorkspaceEvent(Kind.PROJECT_RENAMED, project);
    }

    /** A directory-tree change; {@code project} is the moved project for a move, or {@code null} for a folder edit. */
    public static WorkspaceEvent directoriesChanged(ProjectSpaceView project) {
        return new WorkspaceEvent(Kind.DIRECTORIES_CHANGED, project);
    }
}
