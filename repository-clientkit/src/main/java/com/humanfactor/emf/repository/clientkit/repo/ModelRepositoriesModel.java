package com.humanfactor.emf.repository.clientkit.repo;

import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The view-model behind the Model Repositories view for one server (drill-down
 * {@code vellum-rcp-share-checkout.md} §7). It lists the server's projects through the {@link RepositoryGateway},
 * cross-references the local {@link WorkspaceModel} so already-checked-out projects are marked, and deletes
 * projects on the server. Login is required for every server call; the guard surfaces a clear error.
 *
 * <p>SWT-free and headless-testable. Share and checkout — which materialize EMF resources — live in the EMF/UI
 * layer and update the {@link WorkspaceModel}; this model owns the server-catalog side of M4.
 */
public final class ModelRepositoriesModel {

    private final ServerConnection connection;
    private final RepositoryGateway gateway;
    private final WorkspaceModel workspace;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    private List<RemoteProjectEntry> entries = List.of();

    public ModelRepositoriesModel(ServerConnection connection, RepositoryGateway gateway, WorkspaceModel workspace) {
        this.connection = Objects.requireNonNull(connection, "connection");
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.workspace = Objects.requireNonNull(workspace, "workspace");
    }

    public ServerConnection connection() {
        return connection;
    }

    /** The last-listed rows (immutable). Empty until {@link #refresh()}. */
    public List<RemoteProjectEntry> entries() {
        return entries;
    }

    /** List the server's projects, marking those already checked out locally. Requires login. */
    public void refresh() {
        SessionId session = requireSession();
        entries = gateway.listProjects(session).stream()
                .map(remote -> new RemoteProjectEntry(remote, findLocal(remote.projectId())))
                .toList();
        fire();
    }

    /** Branch names for a project (for Checkout Branch…). Requires login. */
    public List<String> branches(String projectId) {
        return gateway.branches(requireSession(), projectId);
    }

    /** Full properties of one project (for the Project properties dialog) — a lazy per-project fetch. Requires login. */
    public RemoteProjectDetails details(String projectId) {
        return gateway.details(requireSession(), projectId);
    }

    /** The logged-in user's name (for resolving "your role" against a project's ACL), or {@code null} if none. */
    public String currentUser() {
        return connection.session().map(session -> session.username()).orElse(null);
    }

    /**
     * The logged-in user's role on a project (for gating role-sensitive actions), or {@code null} when it cannot be
     * determined. Requires login; a lighter per-project fetch than {@link #details}.
     */
    public Role roleOf(String projectId) {
        String user = currentUser();
        return user == null ? null : gateway.roleOf(requireSession(), projectId, user);
    }

    /**
     * Delete a project on the server (owner action). Requires login, ADMINISTER on the server, and a typed
     * confirmation equal to {@code projectId}. Re-lists afterwards; any local checked-out copy is left in place
     * and becomes orphaned (drill-down §6, §9 — Keep-local vs Remove is a later UI choice).
     */
    public void deleteProject(String projectId, String confirmation) {
        gateway.deleteProject(requireSession(), projectId, confirmation);
        refresh();
    }

    public void addChangeListener(Runnable listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void removeChangeListener(Runnable listener) {
        listeners.remove(listener);
    }

    private ProjectNode findLocal(String projectId) {
        return workspace.projects().stream()
                .filter(node -> node.projectId().equals(projectId))
                .findFirst()
                .orElse(null);
    }

    private SessionId requireSession() {
        // Require only that a session is present — that we connected and have not logged out — NOT that its local
        // lease is still active. The wrapped RepositoryHttpClient authorizes every call with its own session and now
        // transparently re-authenticates when the server session has expired after an idle period (and the gateway
        // ignores this SessionId anyway). Gating on the locally-elapsed UserSession TTL would preemptively fail a
        // call that would otherwise succeed — surfacing "not logged in" the first time the view refreshes after a
        // period of inactivity. A truly absent session (never logged in / logged out) is the real error.
        return connection.session()
                .orElseThrow(() ->
                        new IllegalStateException("not logged in to server '" + connection.server().id() + "'"))
                .session();
    }

    private void fire() {
        for (Runnable listener : listeners) {
            listener.run();
        }
    }
}
