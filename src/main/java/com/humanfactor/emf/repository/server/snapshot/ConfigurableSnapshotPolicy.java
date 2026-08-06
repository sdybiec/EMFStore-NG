package com.humanfactor.emf.repository.server.snapshot;

/**
 * A {@link SnapshotPolicy} whose per-project overrides an operator can manage at runtime (via the admin API):
 * set a project's snapshot interval, clear it back to the default, or read the current effective/override
 * values. {@link InMemorySnapshotPolicy} is the per-node reference; {@link JdbcSnapshotPolicy} makes overrides
 * fleet-durable.
 */
public interface ConfigurableSnapshotPolicy extends SnapshotPolicy {

    /** The global default used for any project without an override. */
    int defaultInterval();

    /** The project's override, or {@code null} if it uses the default. */
    Integer overrideFor(String projectId);

    /** Sets a project's snapshot interval override ({@code interval >= 1}). */
    void setInterval(String projectId, int interval);

    /** Removes a project's override, reverting it to the default. */
    void clear(String projectId);
}
