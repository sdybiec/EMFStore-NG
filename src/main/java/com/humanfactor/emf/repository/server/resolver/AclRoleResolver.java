package com.humanfactor.emf.repository.server.resolver;

import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Role;

/**
 * The default {@link RoleResolver} (spec §10, §13.2): reads the caller's per-project {@link Role}
 * from the {@link AclAuthorizationStrategy} and returns its name (e.g. {@code "WRITER"},
 * {@code "ADMIN"}) as the role-quota subject, so a role budget meters commits by the role the writer
 * acts in. An identity with no grant on the project resolves to a configurable sentinel
 * (default {@code "none"}).
 */
public final class AclRoleResolver implements RoleResolver {

    /** Subject returned when the identity holds no role on the project. */
    public static final String NO_ROLE = "none";

    private final AclAuthorizationStrategy acl;
    private final String noRole;

    public AclRoleResolver(AclAuthorizationStrategy acl) {
        this(acl, NO_ROLE);
    }

    public AclRoleResolver(AclAuthorizationStrategy acl, String noRole) {
        this.acl = acl;
        this.noRole = noRole;
    }

    @Override
    public String roleOf(String identity, String projectId) {
        Role role = acl.roleOf(projectId, identity);
        return role == null ? noRole : role.name();
    }
}
