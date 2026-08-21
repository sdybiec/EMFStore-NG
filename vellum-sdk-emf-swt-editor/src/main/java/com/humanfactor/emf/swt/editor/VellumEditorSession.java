package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.host.UiExecutor;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdateManager;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdateReactions;
import com.humanfactor.emf.repository.clientkit.realtime.DeferWhileDirtyGuard;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceManager;
import com.humanfactor.emf.repository.clientkit.realtime.UpdateAdmission;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.emf.ecore.EPackage;

/**
 * The application shell — <b>SWT-free</b> — that replaces the RCP {@code WorkbenchSession} static singleton and its
 * {@code *Service} layer in one plain object: it owns the one {@link WorkspaceView}, holds open editing sessions, and
 * supplies the two things every live kit manager needs — a {@link UiExecutor} and a {@code WorldSource} body
 * ({@link #serverProjects()}) — plus an {@link AutoUpdateReactions} that drives the open editors.
 *
 * <p>Constructing the live managers themselves is left to the caller because their constructors also want the
 * conflict-resolution seams ({@code AutoUpdateManager(world, ui, reactions, ConflictResolution, ConflictStatus)}), and
 * {@link PresenceManager} its own {@code WorldSource}. Wire them like this once you have a connection:
 * <pre>{@code
 *   var autoUpdate = new AutoUpdateManager(
 *       () -> new AutoUpdateManager.World(client, session.serverProjects(), session.admission()),
 *       ui, session.reactions(), myConflictResolution, myConflictStatus);
 * }</pre>
 * The shape — supply a World + a UiExecutor, skip the RCP Service — is the whole pattern; this class is the part of it
 * that has no SWT and no server dependency, so it compiles and is reused as-is.
 */
public final class VellumEditorSession {

    private final WorkspaceView workspace;
    private final UiExecutor ui;
    private final UpdateAdmission admission = new DeferWhileDirtyGuard(); // feature 5 policy
    private final Map<String, VellumEmfEditingSession> openEditors = new ConcurrentHashMap<>();
    private VellumConnection connection = VellumConnection.OFFLINE; // features 1/6: no server until connected
    private VellumPresence presence = VellumPresence.NONE; // feature 3: no "also here" awareness until attached

    public VellumEditorSession(UiExecutor ui, Path workspaceRoot) {
        this.ui = ui;
        // Feature 2 — the local model directory system. atRoot(root) opens the managed store; restore() loads the
        // registry and project nodes. Works with no server (offline-first): no connection needed to edit locally.
        this.workspace = WorkspaceView.atRoot(workspaceRoot);
        this.workspace.restore();
    }

    public WorkspaceView workspace() {
        return workspace;
    }

    public UiExecutor ui() {
        return ui;
    }

    public UpdateAdmission admission() {
        return admission;
    }

    /** The sync connection behind the Vellum menu (Share/Commit/Update); {@link VellumConnection#OFFLINE} until set. */
    public VellumConnection connection() {
        return connection;
    }

    /** Attach a server connection (or an {@link InMemoryVellumConnection} stand-in); enables the Vellum sync actions. */
    public void connect(VellumConnection connection) {
        this.connection = connection == null ? VellumConnection.OFFLINE : connection;
    }

    /** The presence source behind the "also here" decoration (feature 3); {@link VellumPresence#NONE} until set. */
    public VellumPresence presence() {
        return presence;
    }

    /** Attach a presence source (or an {@link InMemoryVellumPresence} stand-in); enables the "also here" decoration. */
    public void presence(VellumPresence presence) {
        this.presence = presence == null ? VellumPresence.NONE : presence;
    }

    /** The WorldSource body: the checked-out/shared projects the live managers watch (not purely LOCAL ones). */
    public List<ProjectSpaceView> serverProjects() {
        return workspace.projects().stream().filter(p -> p.state().isOnServer()).toList();
    }

    /** Open (or return) the editing session for a project, registered so the reactions can reach it. */
    public VellumEmfEditingSession editorFor(ProjectSpaceView project, EPackage metamodel) {
        return openEditors.computeIfAbsent(project.projectId(),
                id -> VellumEmfEditingSession.open(project, metamodel));
    }

    /** Bridge the SDK auto-update reactions to the open editors — the standalone {@code AutoUpdateReactions}. */
    public AutoUpdateReactions reactions() {
        return new AutoUpdateReactions() {
            @Override
            public void reloadEditors(String projectId) {
                ui.async(() -> {
                    VellumEmfEditingSession editor = openEditors.get(projectId);
                    if (editor != null) {
                        editor.applyIncoming(() -> { /* controller.update() for projectId */ });
                    }
                });
            }

            @Override
            public void refreshViews() {
                ui.async(() -> { /* refresh your workspace navigator / history view */ });
            }

            @Override
            public boolean openMergeWizard(String projectId, SyncGateway sync, ProjectSpace space) {
                // Build a MergeSession from ConflictSurface.inbox(...), render your JFace conflict dialog over its
                // rows(), then sync.resolveWith(session.prompt()). Return whether the user resolved it. No UI yet:
                return false; // leaves the project flagged conflicted, exactly as NoUiAutoUpdateReactions does
            }
        };
    }

    public void close() {
        openEditors.values().forEach(VellumEmfEditingSession::close);
        workspace.persist();
    }
}
