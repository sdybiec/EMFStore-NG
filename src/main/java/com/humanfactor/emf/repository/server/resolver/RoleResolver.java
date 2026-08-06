package com.humanfactor.emf.repository.server.resolver;
import com.humanfactor.emf.repository.server.quota.CommitQuota;

/**
 * Resolves the role an identity acts in on a project (spec §10, §13.2), so the role-scoped
 * {@link CommitQuota} can charge every commit to the right role budget. Roles are granted
 * per-project by the authorization layer, so resolution takes both the identity and the project.
 * Pluggable: the shipped default is {@link AclRoleResolver} (backed by the ACL authorization
 * strategy); a claims- or directory-backed resolver drops in behind the same seam.
 */
@FunctionalInterface
public interface RoleResolver {

    /** The role subject key {@code identity} holds on {@code projectId}; never {@code null}. */
    String roleOf(String identity, String projectId);
}
