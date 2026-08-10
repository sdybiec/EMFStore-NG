package com.humanfactor.emf.repository.clientkit.acl;

import com.humanfactor.emf.repository.security.Role;
import java.util.Map;

/**
 * The project-scoped ACL seam behind the Permissions dialog (drill-down
 * {@code vellum-rcp-local-server-and-acl.md}, Part B). Keeps the {@link PermissionsModel} headless-testable; the
 * production binding wraps the additive, ADMINISTER-gated project ACL API the drill-down flags — the one
 * server/wire extension M8 needs — reusing the server's {@code Role}/{@code AclStore} model:
 *
 * <ul>
 *   <li>{@link #listGrants} → {@code GET /projects/&#123;id&#125;/acl} (ADMINISTER);</li>
 *   <li>{@link #grantRole} → {@code PUT /projects/&#123;id&#125;/acl/&#123;user&#125;} (ADMINISTER);</li>
 *   <li>{@link #revokeRole} → {@code DELETE /projects/&#123;id&#125;/acl/&#123;user&#125;} (ADMINISTER).</li>
 * </ul>
 *
 * <p>The server enforces the same last-admin invariant the {@link PermissionsModel} checks client-side.
 */
public interface AclGateway {

    /** Every grant on the project — {@code username → role}. */
    Map<String, Role> listGrants(String projectId);

    /** Grant (or change) a user's role on the project, replacing any existing grant. */
    void grantRole(String projectId, String username, Role role);

    /** Remove a user's grant on the project. */
    void revokeRole(String projectId, String username);
}
