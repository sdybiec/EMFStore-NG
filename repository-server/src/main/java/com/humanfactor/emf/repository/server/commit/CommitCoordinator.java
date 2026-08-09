package com.humanfactor.emf.repository.server.commit;

import java.util.function.Supplier;

/**
 * Serializes the commit critical section per project (spec §7.1, §14.8). A commit must read the
 * branch head, verify the {@code sync} lock, and append the new version <em>atomically</em> —
 * otherwise two callers could both observe the same head and both advance it (a lost update).
 *
 * <p>On a single node an in-process monitor suffices ({@link LocalCommitCoordinator}). On a
 * fleet of nodes sharing one datastore the section must be serialized <em>across</em> nodes:
 * {@link JdbcCommitCoordinator} holds a database row lock for its duration, so only one node at a
 * time runs the commit-under-lock for a given project — the distributed equivalent of the
 * in-process critical section. The commit body inside is identical either way.
 */
public interface CommitCoordinator {

    /** Runs {@code action} as the sole commit for {@code projectId} (fleet-wide, if shared). */
    <T> T inCriticalSection(String projectId, Supplier<T> action);
}
