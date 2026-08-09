package com.humanfactor.emf.repository.admin.job;

import com.humanfactor.emf.repository.api.admin.Job;
import com.humanfactor.emf.repository.api.admin.JobStatus;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Shared, database-backed {@link JobStore} (production-readiness PROD-11) for fleet-durable campaigns: all
 * nodes point at one datasource, so a campaign's checkpoint <b>survives a node restart</b> and its lease
 * <b>coordinates the fleet</b>. Uses only {@code java.sql} — any JDBC {@link DataSource} works.
 *
 * <p>{@link #claim} is atomic across nodes: a transaction takes a {@code SELECT … FOR UPDATE} on the job row
 * and then decides (terminal ⇒ no; live lease held by another ⇒ no; otherwise claim as {@code RUNNING}). This
 * mirrors {@code JdbcLockStore}'s lease pattern, so exactly one node ever runs a given job.
 */
public final class JdbcJobStore implements JobStore {

    private final DataSource dataSource;

    public JdbcJobStore(DataSource dataSource) {
        this.dataSource = dataSource;
        exec("CREATE TABLE IF NOT EXISTS jobs (id VARCHAR PRIMARY KEY, type VARCHAR, target VARCHAR, "
                + "status VARCHAR, total INT, completed INT, cancel_requested BOOLEAN, detail VARCHAR, "
                + "owner VARCHAR, lease_expiry BIGINT)");
    }

    @Override
    public void create(Job job) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO jobs (id, type, target, status, total, completed, cancel_requested, detail, "
                             + "owner, lease_expiry) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, job.id());
            ps.setString(2, job.type());
            ps.setString(3, job.target());
            ps.setString(4, job.status().name());
            ps.setInt(5, job.total());
            ps.setInt(6, job.completed());
            ps.setBoolean(7, job.cancelRequested());
            ps.setString(8, job.detail());
            ps.setString(9, job.owner());
            ps.setLong(10, job.leaseExpiry());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc job create failed", e);
        }
    }

    @Override
    public Job find(String id) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM jobs WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? read(rs) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc job find failed", e);
        }
    }

    @Override
    public List<Job> list() {
        List<Job> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM jobs");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(read(rs));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc job list failed", e);
        }
        return out;
    }

    @Override
    public boolean claim(String id, String owner, long leaseMillis, long now) {
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                Job job = selectForUpdate(c, id);
                if (job == null || job.status().terminal()
                        || (job.leaseLive(now) && !owner.equals(job.owner()))) {
                    c.rollback();
                    return false;
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE jobs SET status = 'RUNNING', owner = ?, lease_expiry = ? WHERE id = ?")) {
                    ps.setString(1, owner);
                    ps.setLong(2, now + leaseMillis);
                    ps.setString(3, id);
                    ps.executeUpdate();
                }
                c.commit();
                return true;
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc job claim failed", e);
        }
    }

    @Override
    public void checkpoint(String id, String owner, int completed, long leaseMillis, long now) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE jobs SET completed = ?, lease_expiry = ? "
                             + "WHERE id = ? AND owner = ? AND lease_expiry > ?")) {
            ps.setInt(1, completed);
            ps.setLong(2, now + leaseMillis);
            ps.setString(3, id);
            ps.setString(4, owner);
            ps.setLong(5, now);
            ps.executeUpdate(); // 0 rows if the lease was lost — the caller must stop
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc job checkpoint failed", e);
        }
    }

    @Override
    public void requestCancel(String id) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE jobs SET cancel_requested = TRUE "
                             + "WHERE id = ? AND status NOT IN ('COMPLETED', 'FAILED', 'CANCELLED')")) {
            ps.setString(1, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc job cancel failed", e);
        }
    }

    @Override
    public void finish(String id, JobStatus terminal, String detail) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE jobs SET status = ?, detail = ?, owner = NULL, lease_expiry = 0 WHERE id = ?")) {
            ps.setString(1, terminal.name());
            ps.setString(2, detail);
            ps.setString(3, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc job finish failed", e);
        }
    }

    // ---- helpers ---------------------------------------------------------------

    private static Job selectForUpdate(Connection c, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT * FROM jobs WHERE id = ? FOR UPDATE")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? read(rs) : null;
            }
        }
    }

    private static Job read(ResultSet rs) throws SQLException {
        return new Job(rs.getString("id"), rs.getString("type"), rs.getString("target"),
                JobStatus.valueOf(rs.getString("status")), rs.getInt("total"), rs.getInt("completed"),
                rs.getBoolean("cancel_requested"), rs.getString("detail"), rs.getString("owner"),
                rs.getLong("lease_expiry"));
    }

    private void exec(String ddl) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(ddl)) {
            ps.execute();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc job store DDL failed", e);
        }
    }
}
