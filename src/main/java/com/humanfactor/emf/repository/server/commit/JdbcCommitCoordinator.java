package com.humanfactor.emf.repository.server.commit;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.function.Supplier;

/**
 * Shared, database-backed {@link CommitCoordinator} (spec §7.1, §14.8) for horizontal scale: it
 * serializes the commit-under-lock critical section <em>across</em> nodes so concurrent commits
 * cannot interleave into a lost update. All nodes point at one datasource; {@code java.sql} only,
 * no vendor lock-in.
 *
 * <p>For the duration of the section it holds a {@code SELECT … FOR UPDATE} row lock on a
 * per-project latch row — a distributed mutex — and releases it (commits the latch transaction)
 * only after the commit body's writes are durable. A second node's section blocks on that row
 * until the first releases, then observes the advanced head and is correctly rejected as stale.
 * Because the persistence writes are already atomic per statement, this row-lock discipline gives
 * the commit the same isolation a single distributed transaction would.
 */
public final class JdbcCommitCoordinator implements CommitCoordinator {

    private final DataSource dataSource;

    public JdbcCommitCoordinator(DataSource dataSource) {
        this.dataSource = dataSource;
        exec("CREATE TABLE IF NOT EXISTS commit_latch (project VARCHAR PRIMARY KEY)");
    }

    @Override
    public <T> T inCriticalSection(String projectId, Supplier<T> action) {
        ensureLatchRow(projectId);
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                lockLatchRow(c, projectId);   // distributed mutex: only one node in the section
                T result = action.get();      // the commit-under-lock body, serialized fleet-wide
                c.commit();                   // release the row lock — after the commit is durable
                return result;
            } catch (RuntimeException | Error e) {
                c.rollback();                 // release the latch; the body's own writes autocommit
                throw e;
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc commit coordinator failed for " + projectId, e);
        }
    }

    private static void lockLatchRow(Connection c, String projectId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT project FROM commit_latch WHERE project = ? FOR UPDATE")) {
            ps.setString(1, projectId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next(); // acquiring the row lock is the point; the value is irrelevant
            }
        }
    }

    /** Ensures the per-project latch row exists (idempotent, tolerant of a concurrent creator). */
    private void ensureLatchRow(String projectId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("INSERT INTO commit_latch (project) VALUES (?)")) {
            ps.setString(1, projectId);
            ps.executeUpdate();
        } catch (SQLException e) {
            if (!latchExists(projectId)) { // a concurrent node may have created it — that is fine
                throw new IllegalStateException("cannot create commit latch for " + projectId, e);
            }
        }
    }

    private boolean latchExists(String projectId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT 1 FROM commit_latch WHERE project = ?")) {
            ps.setString(1, projectId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("commit latch check failed for " + projectId, e);
        }
    }

    private void exec(String ddl) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(ddl)) {
            ps.execute();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc commit coordinator DDL failed", e);
        }
    }
}
