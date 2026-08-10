package com.humanfactor.emf.repository.clientkit.acl;

import com.humanfactor.emf.repository.security.Role;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.List;

/**
 * Backs the project Permissions dialog (drill-down {@code vellum-rcp-local-server-and-acl.md}, Part B): lists the
 * project's role grants, grants/changes/revokes them through the {@link AclGateway}, and enforces the
 * <b>last-admin invariant</b> — a project must always keep at least one ADMIN, so the sole admin can be neither
 * revoked nor demoted. The check runs here (so the UI can disable the action) and again on the server.
 *
 * <p>SWT-free and headless-testable. All actions require the caller to hold ADMINISTER on the project, which the
 * gateway/server enforce.
 */
public final class PermissionsModel {

    private final AclGateway gateway;
    private final String projectId;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    private final Map<String, Role> grants = new LinkedHashMap<>();

    public PermissionsModel(AclGateway gateway, String projectId) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.projectId = Objects.requireNonNull(projectId, "projectId");
    }

    /** Reload the grants from the server. */
    public void refresh() {
        grants.clear();
        grants.putAll(gateway.listGrants(projectId));
        fire();
    }

    /** The current grants ({@code username → role}), in a stable order (immutable copy). */
    public Map<String, Role> grants() {
        return Map.copyOf(grants);
    }

    public int adminCount() {
        return (int) grants.values().stream().filter(role -> role == Role.ADMIN).count();
    }

    /**
     * Grant or change {@code username}'s role. Rejects a change that would demote the project's only ADMIN
     * (the last-admin invariant); granting ADMIN, or any change to a non-sole-admin, is allowed.
     */
    public void grant(String username, Role role) {
        Objects.requireNonNull(username, "username");
        Objects.requireNonNull(role, "role");
        if (role != Role.ADMIN && isSoleAdmin(username)) {
            throw new LastAdminException("cannot demote the last ADMIN of project '" + projectId + "'");
        }
        gateway.grantRole(projectId, username, role);
        grants.put(username, role);
        fire();
    }

    /** Revoke {@code username}'s grant. Rejects revoking the project's only ADMIN (last-admin invariant). */
    public void revoke(String username) {
        Objects.requireNonNull(username, "username");
        if (isSoleAdmin(username)) {
            throw new LastAdminException("cannot revoke the last ADMIN of project '" + projectId + "'");
        }
        gateway.revokeRole(projectId, username);
        grants.remove(username);
        fire();
    }

    /** False when revoking would remove the last ADMIN — the UI disables Revoke for that row. */
    public boolean canRevoke(String username) {
        return !isSoleAdmin(username);
    }

    /** False when changing to {@code role} would demote the last ADMIN — the UI disables that choice. */
    public boolean canChangeTo(String username, Role role) {
        return role == Role.ADMIN || !isSoleAdmin(username);
    }

    private boolean isSoleAdmin(String username) {
        return grants.get(username) == Role.ADMIN && adminCount() == 1;
    }

    public void addChangeListener(Runnable listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void removeChangeListener(Runnable listener) {
        listeners.remove(listener);
    }

    private void fire() {
        for (Runnable listener : listeners) {
            listener.run();
        }
    }
}
