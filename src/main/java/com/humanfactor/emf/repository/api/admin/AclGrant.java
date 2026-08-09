package com.humanfactor.emf.repository.api.admin;

import com.humanfactor.emf.repository.security.Role;

/**
 * One project ACL grant: the user and the {@link Role} they hold. An admin-surface DTO — reconstructed by the
 * operator client — so it lives in {@code api.admin} rather than nested in the server-side {@code AdminControlApi}.
 */
public record AclGrant(String username, Role role) {
}
