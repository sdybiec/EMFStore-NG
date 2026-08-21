package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.host.UiExecutor;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdateManager;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdateReactions;
import com.humanfactor.emf.repository.clientkit.realtime.DeferWhileDirtyGuard;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceManager;
import com.humanfactor.emf.repository.clientkit.realtime.UpdateAdmission;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.swt.widgets.Display;

/**
 * SKETCH — the application shell that replaces the RCP {@code WorkbenchSession} static singleton and every {@code
 * *Service} (AutoUpdateService, PresenceService, SyncEngineService, ...) in one plain object.
 *
 * <p>It owns the one {@link WorkspaceView} and the connection, constructs each headless kit manager with a {@link
 * SwtUiExecutor} and a {@code WorldSource} that reports the current server projects, and hands editors out. The whole
 * "supply a World + a UiExecutor, skip the Service" pattern lives here — do it once and features 1, 3, 5, 6 come up
 * live for free.
 */
public final class VellumEditorSession implements AutoCloseable {

    private final WorkspaceView workspace;
    private final RepositoryHttpClient client;      // null until connected — offline-first (feature 6)
    private final UiExecutor ui;

    private final ConnectivityMonitor connectivity;
    private final PresenceManager presence;
    private final AutoUpdateManager autoUpdate;
    private final UpdateAdmission admission = new DeferWhileDirtyGuard(); // feature 5 policy

    private final Map<String, VellumModelEditor> openEditors = new ConcurrentHashMap<>();

    public VellumEditorSession(Display display, Path workspaceRoot, ServerConnection connection) {
        this.ui = new SwtUiExecutor(display);

        // Feature 2 — the local model directory system. atRoot(root) opens the managed store; restore() loads the
        // registry and project nodes. Works with no server (offline-first): client stays null until you connect.
        this.workspace = WorkspaceView.atRoot(workspaceRoot);
        this.workspace.restore();

        this.client = connection == null ? null : connection.httpClient();

        // Feature 6 — connectivity: probe /readyz, heartbeat only while offline, drives the outbox drain on reconnect.
        this.connectivity = client == null ? null : ConnectivityMonitor.overReadyz(connection.baseUri());
        if (connectivity != null) {
            connectivity.startHeartbeat(Duration.ofSeconds(30));
        }

        // Feature 3 — presence. One WorldSource that reports the checked-out server projects; announceHere is called
        // from each editor's tree selection.
        this.presence = client == null ? null : new PresenceManager(
                () -> new PresenceManager.World(client, workspace.isLoaded(), serverProjects() /* , + other fields */));

        // Feature 1 + 5 — auto-update over SSE with admission gating. reactions.reloadEditors marshals the tree
        // refresh onto the SWT thread through the same UiExecutor.
        this.autoUpdate = client == null ? null : new AutoUpdateManager(
                () -> new AutoUpdateManager.World(client, serverProjects(), admission),
                ui, editorReactions() /* , + notifier/gateway factory args */);
    }

    /** The checked-out/shared projects the live managers watch (SHARED or CHECKED_OUT, not purely LOCAL). */
    private List<ProjectSpaceView> serverProjects() {
        return workspace.projects().stream().filter(p -> p.state().isOnServer()).toList();
    }

    /** Bridge the SDK auto-update reactions to the open SWT editors — the standalone {@code AutoUpdateReactions}. */
    private AutoUpdateReactions editorReactions() {
        return new AutoUpdateReactions() {
            @Override
            public void reloadEditors(String projectId) {
                ui.async(() -> {
                    VellumModelEditor editor = openEditors.get(projectId);
                    if (editor != null) {
                        editor.applyIncoming(() -> { /* controller.update() for projectId */ });
                        editor.reloadIfShowing(projectId);
                    }
                });
            }

            @Override
            public void refreshViews() {
                ui.async(() -> { /* refresh your workspace navigator / history view */ });
            }
        };
    }

    // --- editor lifecycle ------------------------------------------------------------------------------------------

    public WorkspaceView workspace() {
        return workspace;
    }

    public PresenceManager presence() {
        return presence;
    }

    /** Open (or return) the editor for a project; register it so the auto-update reactions can reach it. */
    public VellumModelEditor editorFor(ProjectSpaceView project,
                                       org.eclipse.emf.ecore.EPackage metamodel) {
        return openEditors.computeIfAbsent(project.projectId(),
                id -> new VellumModelEditor(project, metamodel));
    }

    /** Local commit of pending edits: opens the admission gate, so a deferred remote update can now land. */
    public void afterLocalCommitOrRevert() {
        if (autoUpdate != null) {
            autoUpdate.retryDeferredAll(); // feature 5 — the gate the DeferWhileDirtyGuard was holding
        }
    }

    @Override
    public void close() {
        openEditors.values().forEach(VellumModelEditor::close);
        if (autoUpdate != null) {
            autoUpdate.close();
        }
        if (presence != null) {
            presence.close();
        }
        workspace.persist();
    }
}
