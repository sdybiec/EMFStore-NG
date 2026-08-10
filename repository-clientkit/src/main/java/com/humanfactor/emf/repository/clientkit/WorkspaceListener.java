package com.humanfactor.emf.repository.clientkit;

/**
 * Notified when the {@link WorkspaceModel} changes (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §6,
 * §7). The Model Explorer and other parts subscribe so they refresh without polling. Listeners run on the
 * thread that caused the change; UI listeners are responsible for marshaling onto the UI thread.
 */
@FunctionalInterface
public interface WorkspaceListener {

    void workspaceChanged(WorkspaceEvent event);
}
