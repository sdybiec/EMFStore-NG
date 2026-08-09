package com.humanfactor.emf.repository.server.snapshot;

import com.humanfactor.emf.repository.server.persistence.PersistenceException;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Fleet-durable {@link ConfigurableSnapshotPolicy}: per-project overrides live in a shared table, so an
 * override an operator sets is honored on <b>whichever node</b> commits the project. Reads on the hot commit
 * path are served from a short-TTL cache so a busy project does not hit the database on every commit; local
 * writes invalidate the cache immediately, and a change made on another node is picked up within the TTL.
 * Because the snapshot cadence is a performance/storage setting (never correctness), that small staleness is
 * harmless.
 */
public final class JdbcSnapshotPolicy implements ConfigurableSnapshotPolicy {

    private record CacheEntry(int interval, long expiresAt) {
    }

    private final DataSource dataSource;
    private final int defaultInterval;
    private final long cacheTtlMillis;
    private final LongSupplier clock;
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    public JdbcSnapshotPolicy(DataSource dataSource, int defaultInterval) {
        this(dataSource, defaultInterval, 5_000, System::currentTimeMillis);
    }

    public JdbcSnapshotPolicy(DataSource dataSource, int defaultInterval, long cacheTtlMillis, LongSupplier clock) {
        this.dataSource = dataSource;
        this.defaultInterval = Math.max(1, defaultInterval);
        this.cacheTtlMillis = Math.max(0, cacheTtlMillis);
        this.clock = clock;
        exec("CREATE TABLE IF NOT EXISTS project_snapshot_interval (project VARCHAR PRIMARY KEY, interval_n INT)");
    }

    @Override
    public int intervalFor(String projectId) {
        long now = clock.getAsLong();
        CacheEntry cached = cache.get(projectId);
        if (cached != null && cached.expiresAt() > now) {
            return cached.interval();
        }
        Integer override = readOverride(projectId);
        int effective = override != null ? override : defaultInterval;
        cache.put(projectId, new CacheEntry(effective, now + cacheTtlMillis));
        return effective;
    }

    @Override
    public int defaultInterval() {
        return defaultInterval;
    }

    @Override
    public Integer overrideFor(String projectId) {
        return readOverride(projectId); // uncached — admin reads want the authoritative value
    }

    @Override
    public void setInterval(String projectId, int interval) {
        if (interval < 1) {
            throw new IllegalArgumentException("snapshot interval must be >= 1: " + interval);
        }
        try (Connection c = dataSource.getConnection()) {
            // Upsert without relying on a vendor-specific MERGE: update, else insert.
            try (PreparedStatement up = c.prepareStatement(
                    "UPDATE project_snapshot_interval SET interval_n = ? WHERE project = ?")) {
                up.setInt(1, interval);
                up.setString(2, projectId);
                if (up.executeUpdate() == 0) {
                    try (PreparedStatement ins = c.prepareStatement(
                            "INSERT INTO project_snapshot_interval (project, interval_n) VALUES (?, ?)")) {
                        ins.setString(1, projectId);
                        ins.setInt(2, interval);
                        ins.executeUpdate();
                    }
                }
            }
        } catch (SQLException e) {
            throw new PersistenceException("jdbc snapshot-interval set failed", e);
        }
        cache.remove(projectId); // local write takes effect immediately
    }

    @Override
    public void clear(String projectId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("DELETE FROM project_snapshot_interval WHERE project = ?")) {
            ps.setString(1, projectId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new PersistenceException("jdbc snapshot-interval clear failed", e);
        }
        cache.remove(projectId);
    }

    private Integer readOverride(String projectId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT interval_n FROM project_snapshot_interval WHERE project = ?")) {
            ps.setString(1, projectId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : null;
            }
        } catch (SQLException e) {
            throw new PersistenceException("jdbc snapshot-interval read failed", e);
        }
    }

    private void exec(String ddl) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(ddl)) {
            ps.execute();
        } catch (SQLException e) {
            throw new PersistenceException("jdbc snapshot-policy DDL failed", e);
        }
    }
}
