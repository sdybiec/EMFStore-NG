package com.humanfactor.emf.repository.security;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Default authorization (spec §10): per-project ACL mapping users to {@link Role}s.
 * Sharing a project grants its owner {@code ADMIN}; an action is permitted when the
 * user's role on the project satisfies the action's required role.
 */
public final class AclAuthorizationStrategy implements AuthorizationStrategy {

    private final Map<String, Map<String, Role>> acl = new ConcurrentHashMap<>();

    @Override
    public void authorize(Session session, String projectId, Action action) {
        Role role = roleOf(projectId, session.username());
        if (role == null || !role.satisfies(action.requiredRole())) {
            throw new AccessDeniedException(session.username(), projectId, action);
        }
    }

    @Override
    public void grantOwner(String projectId, String username) {
        grant(projectId, username, Role.ADMIN);
    }

    @Override
    public void grant(String projectId, String username, Role role) {
        acl.computeIfAbsent(projectId, k -> new ConcurrentHashMap<>()).put(username, role);
    }

    /** The user's role on a project, or {@code null} if none. */
    public Role roleOf(String projectId, String username) {
        Map<String, Role> project = acl.get(projectId);
        return project == null ? null : project.get(username);
    }
}
