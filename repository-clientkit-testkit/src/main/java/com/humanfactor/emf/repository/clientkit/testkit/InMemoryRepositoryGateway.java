package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.repo.RemoteProject;
import com.humanfactor.emf.repository.clientkit.repo.RepositoryGateway;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A reusable in-memory {@link RepositoryGateway} for tests and offline development: a small project catalog seeded
 * via {@link #add}. Verified against {@link RepositoryGatewayContract}, so it behaves like the real
 * {@code HttpRepositoryGateway} — including the typed-confirmation guard on delete.
 */
public final class InMemoryRepositoryGateway implements RepositoryGateway {

    private final Map<String, RemoteProject> catalog = new LinkedHashMap<>();
    private final Map<String, List<String>> branches = new LinkedHashMap<>();

    /** Seed a project into the catalog (defaults to the trunk branch when none are given). Fluent. */
    public InMemoryRepositoryGateway add(String projectId, VersionId head, String... branchNames) {
        catalog.put(projectId, new RemoteProject(projectId, head));
        branches.put(projectId, branchNames.length == 0 ? List.of(Branch.DEFAULT) : List.of(branchNames));
        return this;
    }

    @Override
    public List<RemoteProject> listProjects(SessionId session) {
        return new ArrayList<>(catalog.values());
    }

    @Override
    public List<String> branches(SessionId session, String projectId) {
        return branches.getOrDefault(projectId, List.of());
    }

    @Override
    public void deleteProject(SessionId session, String projectId, String confirmation) {
        if (!projectId.equals(confirmation)) {
            throw new IllegalArgumentException("confirmation must equal the project id");
        }
        catalog.remove(projectId);
        branches.remove(projectId);
    }
}
