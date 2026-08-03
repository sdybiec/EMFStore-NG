package com.humanfactor.emf.repository.server;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Shared, database-backed {@link IdentityQuota} (spec §13.2, §14.7) for horizontal scale: every
 * node points at one datasource, so an identity's budget is enforced fleet-wide — a principal
 * cannot dodge its cap by spreading commits across server instances. Uses only {@code java.sql}, no
 * vendor lock-in.
 *
 * <p>{@link #reserve} runs in a short {@code SELECT … FOR UPDATE} transaction that atomically reads
 * the identity's row (creating it if absent, with the primary key as the mutual-exclusion gate),
 * checks the incoming commit against the budget, and increments the reserved counters — so
 * concurrent reservations across nodes serialize on the row and cannot together overrun the limit.
 * {@linkplain Reservation#confirm() confirm} and {@linkplain Reservation#cancel() cancel} are
 * single atomic {@code UPDATE}s that move or release the reservation; no lock is held across the
 * actual model commit.
 */
public final class JdbcIdentityQuota implements IdentityQuota {

    /** Sentinel: no cap on that dimension. */
    public static final long UNLIMITED = -1;

    private static final int MAX_INSERT_RETRIES = 5;

    private final DataSource dataSource;
    private final long maxCommits;
    private final long maxOperations;

    public JdbcIdentityQuota(DataSource dataSource, long maxCommits, long maxOperations) {
        this.dataSource = dataSource;
        this.maxCommits = maxCommits;
        this.maxOperations = maxOperations;
        exec("CREATE TABLE IF NOT EXISTS identity_quota (identity VARCHAR PRIMARY KEY, "
                + "committed_commits BIGINT, committed_ops BIGINT, reserved_commits BIGINT, reserved_ops BIGINT)");
    }

    public static JdbcIdentityQuota ofMaxOperations(DataSource dataSource, long maxOperations) {
        return new JdbcIdentityQuota(dataSource, UNLIMITED, maxOperations);
    }

    public static JdbcIdentityQuota ofMaxCommits(DataSource dataSource, long maxCommits) {
        return new JdbcIdentityQuota(dataSource, maxCommits, UNLIMITED);
    }

    @Override
    public Reservation reserve(String identity, int operations) {
        if (operations < 0) {
            throw new IllegalArgumentException("operations must be >= 0: " + operations);
        }
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                for (int attempt = 0; attempt < MAX_INSERT_RETRIES; attempt++) {
                    Row held = selectForUpdate(c, identity);
                    if (held == null) {
                        if (!insertZero(c, identity)) {
                            c.rollback(); // lost the INSERT race — another node created the row; retry
                            continue;
                        }
                        held = new Row(0, 0, 0, 0);
                    }
                    long projectedCommits = held.committedCommits + held.reservedCommits + 1;
                    long projectedOperations = held.committedOps + held.reservedOps + operations;
                    if (maxCommits != UNLIMITED && projectedCommits > maxCommits) {
                        c.rollback();
                        throw new IdentityQuotaExceededException(
                                "commit quota exceeded for '" + identity + "': limit " + maxCommits + " commits");
                    }
                    if (maxOperations != UNLIMITED && projectedOperations > maxOperations) {
                        c.rollback();
                        throw new IdentityQuotaExceededException(
                                "operation quota exceeded for '" + identity + "': limit " + maxOperations
                                        + " operations");
                    }
                    reserveOnRow(c, identity, operations);
                    c.commit();
                    return jdbcReservation(identity, operations);
                }
                c.rollback();
                throw new IllegalStateException(
                        "identity quota reserve contended out after " + MAX_INSERT_RETRIES + " tries");
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc identity quota reserve failed", e);
        }
    }

    @Override
    public QuotaUsage usage(String identity) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT committed_commits, committed_ops FROM identity_quota WHERE identity = ?")) {
            ps.setString(1, identity);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new QuotaUsage(rs.getLong(1), rs.getLong(2)) : new QuotaUsage(0, 0);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc identity quota usage failed", e);
        }
    }

    private Reservation jdbcReservation(String identity, int operations) {
        return new Reservation() {
            private boolean settled;

            @Override
            public synchronized void confirm() {
                if (settled) {
                    return;
                }
                settled = true;
                // Move the reservation into committed usage, atomically.
                settle("UPDATE identity_quota SET committed_commits = committed_commits + 1, "
                        + "committed_ops = committed_ops + ?, reserved_commits = reserved_commits - 1, "
                        + "reserved_ops = reserved_ops - ? WHERE identity = ?", identity, operations, true);
            }

            @Override
            public synchronized void cancel() {
                if (settled) {
                    return;
                }
                settled = true;
                // Release the reservation without booking any usage.
                settle("UPDATE identity_quota SET reserved_commits = reserved_commits - 1, "
                        + "reserved_ops = reserved_ops - ? WHERE identity = ?", identity, operations, false);
            }
        };
    }

    // ---- helpers ---------------------------------------------------------------

    private record Row(long committedCommits, long committedOps, long reservedCommits, long reservedOps) {
    }

    private static Row selectForUpdate(Connection c, String identity) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT committed_commits, committed_ops, reserved_commits, reserved_ops "
                        + "FROM identity_quota WHERE identity = ? FOR UPDATE")) {
            ps.setString(1, identity);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? new Row(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4))
                        : null;
            }
        }
    }

    private static boolean insertZero(Connection c, String identity) {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO identity_quota (identity, committed_commits, committed_ops, "
                        + "reserved_commits, reserved_ops) VALUES (?, 0, 0, 0, 0)")) {
            ps.setString(1, identity);
            ps.executeUpdate();
            return true;
        } catch (SQLException duplicateKey) {
            return false; // another node inserted first
        }
    }

    private static void reserveOnRow(Connection c, String identity, int operations) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE identity_quota SET reserved_commits = reserved_commits + 1, "
                        + "reserved_ops = reserved_ops + ? WHERE identity = ?")) {
            ps.setLong(1, operations);
            ps.setString(2, identity);
            ps.executeUpdate();
        }
    }

    /**
     * Applies a single atomic settlement UPDATE. The {@code confirm} statement carries
     * {@code operations} twice (committed +?, reserved -?) then {@code identity}; the {@code cancel}
     * statement carries {@code operations} once (reserved -?) then {@code identity}.
     */
    private void settle(String sql, String identity, int operations, boolean confirm) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            int p = 1;
            ps.setLong(p++, operations);
            if (confirm) {
                ps.setLong(p++, operations);
            }
            ps.setString(p, identity);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc identity quota settlement failed", e);
        }
    }

    private void exec(String ddl) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(ddl)) {
            ps.execute();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc identity quota DDL failed", e);
        }
    }
}
