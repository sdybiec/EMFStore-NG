package com.humanfactor.emf.repository.security;

/**
 * Pluggable authorization (spec §10). Every guarded service call resolves to a
 * {@code (session, project, action)} triple checked here. The shipped default is
 * {@link AclAuthorizationStrategy}.
 */
public interface AuthorizationStrategy {

    /** Authorizes an action, or throws {@link AccessDeniedException}. */
    void authorize(Session session, String projectId, Action action);

    /** Grants the project owner full rights when a project is shared (spec §6.1). */
    default void grantOwner(String projectId, String username) {
        // no-op by default; the ACL strategy grants ADMIN
    }

    /** Assigns a role to a user on a project (permission administration, spec §13.2). */
    default void grant(String projectId, String username, Role role) {
        throw new UnsupportedOperationException("this strategy does not support ACL administration");
    }

    /** Removes a user's grant on a project (permission administration, spec §13.2). */
    default void revoke(String projectId, String username) {
        throw new UnsupportedOperationException("this strategy does not support ACL administration");
    }

    /** Every grant on a project ({@code username → role}), for permission administration (spec §13.2). */
    default java.util.Map<String, Role> grantsFor(String projectId) {
        throw new UnsupportedOperationException("this strategy does not support ACL administration");
    }
}
