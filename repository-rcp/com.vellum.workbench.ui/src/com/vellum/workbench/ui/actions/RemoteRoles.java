package com.vellum.workbench.ui.actions;

import com.humanfactor.emf.repository.security.Role;
import com.vellum.workbench.ui.testers.RemoteProjectRoleTester;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A small cache of the caller's role per remote project, populated in the background after the Model Repositories
 * view lists a server (a per-project ACL read is too costly to do while building the tree, and would block the UI).
 * The role-based enablement of the M4 commands ({@link RemoteProjectRoleTester}) reads it synchronously — never the
 * network — so the menus never stall.
 *
 * <p>Unknown projects default to {@link Role#READER}: every project the server lists is one the caller may READ, so
 * read-only actions (Project Properties) enable immediately, while stronger actions (Delete-on-server) stay disabled
 * until the resolver confirms a higher role. Cleared whenever the view rebinds to a different session.
 */
final public class RemoteRoles {

    private static final Map<String, Role> CACHE = new ConcurrentHashMap<>();

    private RemoteRoles() {
    }

    /** Records the resolved role for a project ({@code null} removes any cached value, restoring the READER default). */
    public static void put(String projectId, Role role) {
        if (role == null) {
            CACHE.remove(projectId);
        } else {
            CACHE.put(projectId, role);
        }
    }

    /** The cached role for a project, or {@link Role#READER} when unresolved — every listed project is readable. */
    public static Role of(String projectId) {
        return CACHE.getOrDefault(projectId, Role.READER);
    }

    /** Drops all cached roles (on disconnect or a session change). */
    public static void clear() {
        CACHE.clear();
    }
}
