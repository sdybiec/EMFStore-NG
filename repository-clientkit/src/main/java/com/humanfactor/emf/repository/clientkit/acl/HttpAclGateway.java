package com.humanfactor.emf.repository.clientkit.acl;

import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import java.util.Map;
import java.util.Objects;

/**
 * Production {@link AclGateway} over a logged-in {@link RepositoryHttpClient} (drill-down
 * {@code vellum-rcp-local-server-and-acl.md}, Part B). Backs the Permissions dialog with the M8 project ACL
 * extensions ({@code listGrants} / {@code grantRole} / {@code revokeRole}). The server enforces the same
 * last-admin invariant the {@link PermissionsModel} checks client-side.
 */
public final class HttpAclGateway implements AclGateway {

    private final RepositoryHttpClient client;

    public HttpAclGateway(RepositoryHttpClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    @Override
    public Map<String, Role> listGrants(String projectId) {
        return client.listGrants(projectId);
    }

    @Override
    public void grantRole(String projectId, String username, Role role) {
        client.grantRole(projectId, username, role);
    }

    @Override
    public void revokeRole(String projectId, String username) {
        client.revokeRole(projectId, username);
    }
}
