package com.humanfactor.emf.repository.server.commit;

import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.version.Version;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Single-node, in-memory {@link CommitTokenStore} (spec §14.3) — the default. Idempotent retries
 * are exactly-once within one JVM; a fleet shares a {@link JdbcCommitTokenStore}.
 */
public final class InMemoryCommitTokenStore implements CommitTokenStore {

    private final Map<String, Map<CommitToken, Version>> byProject = new ConcurrentHashMap<>();

    @Override
    public Version find(String projectId, CommitToken token) {
        Map<CommitToken, Version> tokens = byProject.get(projectId);
        return tokens == null ? null : tokens.get(token);
    }

    @Override
    public void record(String projectId, CommitToken token, Version version) {
        byProject.computeIfAbsent(projectId, k -> new ConcurrentHashMap<>()).putIfAbsent(token, version);
    }
}
