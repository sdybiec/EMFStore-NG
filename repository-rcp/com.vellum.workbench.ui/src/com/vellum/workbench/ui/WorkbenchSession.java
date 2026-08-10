package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Holds the session-wide singletons for the running workbench (drill-down
 * {@code vellum-rcp-scaffolding-and-shell.md} §8, §10): the local {@link WorkspaceModel} the application advisor
 * restores at startup, and the {@link RepositorySession} the Connect flow publishes once a user logs in. UI parts
 * (Model Explorer, Model Repositories, History Browser) read them, and observe {@link #addSessionListener session
 * changes} so they populate when a connection appears and clear when it goes away. Kept in the UI bundle so the app
 * bundle (which depends on UI) can set the workspace model without the UI depending back on the app.
 *
 * <p>Session-change listeners may be notified off the UI thread; a listener that touches widgets must marshal onto
 * its display (as the views do).
 */
public final class WorkbenchSession {

    private static volatile WorkspaceModel workspaceModel;
    private static volatile RepositorySession repositorySession;
    private static final List<Runnable> sessionListeners = new CopyOnWriteArrayList<>();

    private WorkbenchSession() {
    }

    public static void setWorkspaceModel(WorkspaceModel model) {
        workspaceModel = model;
    }

    /** The active model, or {@code null} before {@code postStartup} has restored it. */
    public static WorkspaceModel workspaceModel() {
        return workspaceModel;
    }

    /** Publishes (or clears, with {@code null}) the connected repository session and notifies observers. */
    public static void setRepositorySession(RepositorySession session) {
        repositorySession = session;
        for (Runnable listener : sessionListeners) {
            listener.run();
        }
    }

    /** The connected session, or {@code null} when no user is logged in. */
    public static RepositorySession repositorySession() {
        return repositorySession;
    }

    /** Registers a listener fired whenever the repository session is published or cleared. */
    public static void addSessionListener(Runnable listener) {
        sessionListeners.add(listener);
    }

    public static void removeSessionListener(Runnable listener) {
        sessionListeners.remove(listener);
    }
}
