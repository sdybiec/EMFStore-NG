package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.acl.AclGateway;
import com.humanfactor.emf.repository.security.Role;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A reusable in-memory {@link AclGateway} for tests and offline development: per-project {@code username → role}
 * grants. Verified against {@link AclGatewayContract}, so it behaves like the real {@code HttpAclGateway}.
 */
public final class InMemoryAclGateway implements AclGateway {

    private final Map<String, Map<String, Role>> byProject = new ConcurrentHashMap<>();

    @Override
    public Map<String, Role> listGrants(String projectId) {
        return new LinkedHashMap<>(byProject.getOrDefault(projectId, Map.of()));
    }

    @Override
    public void grantRole(String projectId, String username, Role role) {
        byProject.computeIfAbsent(projectId, k -> new LinkedHashMap<>()).put(username, role); // replaces any existing
    }

    @Override
    public void revokeRole(String projectId, String username) {
        Map<String, Role> grants = byProject.get(projectId);
        if (grants != null) {
            grants.remove(username);
        }
    }
}
