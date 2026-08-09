package com.humanfactor.emf.repository.server.quota;

import com.humanfactor.emf.repository.api.quota.QuotaUsage;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.function.Function;

/**
 * The shared, database-backed reservation engine behind the identity- and tenant-scoped commit
 * quotas (spec §13.2, §14.7) for horizontal scale: every node points at one datasource, so a
 * subject's budget is enforced fleet-wide. Uses only {@code java.sql}, no vendor lock-in. Each
 * scope gets its own table ({@code identity_quota} / {@code tenant_quota}) so an identity key and a
 * tenant key never collide, and a scope-specific {@code onExceeded} factory makes the thrown
 * exception identity- or tenant-typed without duplicating this logic.
 *
 * <p>{@link #reserve} runs in a short {@code SELECT … FOR UPDATE} transaction that atomically reads
 * the subject's row (creating it if absent, with the primary key as the mutual-exclusion gate),
 * checks the incoming commit against the budget, and increments the reserved counters — so
 * concurrent reservations across nodes serialize on the row and cannot together overrun the limit.
 * {@code confirm}/{@code cancel} are single atomic {@code UPDATE}s; no lock is held across the
 * actual model commit.
 */
final class JdbcKeyedQuota implements CommitQuota {

    static final long UNLIMITED = -1;

    private static final int MAX_INSERT_RETRIES = 5;

    private final DataSource dataSource;
    private volatile long maxCommits;      // runtime-mutable budget
    private volatile long maxOperations;   // runtime-mutable budget
    private final String table;
    private final String subjectNoun;
    private final Function<String, RuntimeException> onExceeded;

    JdbcKeyedQuota(DataSource dataSource, long maxCommits, long maxOperations, String table,
                   String subjectNoun, Function<String, RuntimeException> onExceeded) {
        this.dataSource = dataSource;
        this.maxCommits = maxCommits;
        this.maxOperations = maxOperations;
        this.table = table;
        this.subjectNoun = subjectNoun;
        this.onExceeded = onExceeded;
        exec("CREATE TABLE IF NOT EXISTS " + table + " (subject VARCHAR PRIMARY KEY, "
                + "committed_commits BIGINT, committed_ops BIGINT, reserved_commits BIGINT, reserved_ops BIGINT)");
    }

    /**
     * Retunes the budget at runtime. The cap is enforced in-process against these limits (only the usage counts
     * live in the shared table), so this changes the ceiling this node applies to the next reservation; run it
     * on every node to change the fleet-wide cap uniformly. {@link #UNLIMITED} (-1) disables a dimension.
     */
    @Override
    public void reconfigure(long maxCommits, long maxOperations) {
        if (maxCommits < UNLIMITED || maxOperations < UNLIMITED) {
            throw new IllegalArgumentException("budget must be >= 0 or UNLIMITED (-1)");
        }
        this.maxCommits = maxCommits;
        this.maxOperations = maxOperations;
    }

    @Override
    public Reservation reserve(String subject, int operations) {
        if (operations < 0) {
            throw new IllegalArgumentException("operations must be >= 0: " + operations);
        }
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                for (int attempt = 0; attempt < MAX_INSERT_RETRIES; attempt++) {
                    Row held = selectForUpdate(c, subject);
                    if (held == null) {
                        if (!insertZero(c, subject)) {
                            c.rollback(); // lost the INSERT race — another node created the row; retry
                            continue;
                        }
                        held = new Row(0, 0, 0, 0);
                    }
                    long projectedCommits = held.committedCommits + held.reservedCommits + 1;
                    long projectedOperations = held.committedOps + held.reservedOps + operations;
                    if (maxCommits != UNLIMITED && projectedCommits > maxCommits) {
                        c.rollback();
                        throw onExceeded.apply("commit quota exceeded for " + subjectNoun + " '" + subject
                                + "': limit " + maxCommits + " commits");
                    }
                    if (maxOperations != UNLIMITED && projectedOperations > maxOperations) {
                        c.rollback();
                        throw onExceeded.apply("operation quota exceeded for " + subjectNoun + " '" + subject
                                + "': limit " + maxOperations + " operations");
                    }
                    reserveOnRow(c, subject, operations);
                    c.commit();
                    return jdbcReservation(subject, operations);
                }
                c.rollback();
                throw new IllegalStateException(
                        "identity quota reserve contended out after " + MAX_INSERT_RETRIES + " tries");
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc quota reserve failed", e);
        }
    }

    @Override
    public QuotaUsage usage(String subject) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT committed_commits, committed_ops FROM " + table + " WHERE subject = ?")) {
            ps.setString(1, subject);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new QuotaUsage(rs.getLong(1), rs.getLong(2)) : new QuotaUsage(0, 0);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc quota usage failed", e);
        }
    }

    @Override
    public QuotaUsage reconcile(String subject) {
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                // Take the same row lock reserve uses, so a concurrent reserve on this subject can't
                // interleave with the reset: the reconcile happens strictly before or after it.
                Row held = selectForUpdate(c, subject);
                if (held == null || (held.reservedCommits == 0 && held.reservedOps == 0)) {
                    c.rollback();
                    return new QuotaUsage(0, 0); // nothing held — no stale reservation to reclaim
                }
                QuotaUsage released = new QuotaUsage(held.reservedCommits, held.reservedOps);
                clearReservations(c, subject);
                c.commit();
                return released;
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc quota reconcile failed", e);
        }
    }

    private Reservation jdbcReservation(String subject, int operations) {
        return new Reservation() {
            private boolean settled;

            @Override
            public synchronized void confirm() {
                if (settled) {
                    return;
                }
                settled = true;
                // Move the reservation into committed usage, atomically.
                settle("UPDATE " + table + " SET committed_commits = committed_commits + 1, "
                        + "committed_ops = committed_ops + ?, reserved_commits = reserved_commits - 1, "
                        + "reserved_ops = reserved_ops - ? WHERE subject = ?", subject, operations, true);
            }

            @Override
            public synchronized void cancel() {
                if (settled) {
                    return;
                }
                settled = true;
                // Release the reservation without booking any usage.
                settle("UPDATE " + table + " SET reserved_commits = reserved_commits - 1, "
                        + "reserved_ops = reserved_ops - ? WHERE subject = ?", subject, operations, false);
            }
        };
    }

    // ---- helpers ---------------------------------------------------------------

    private record Row(long committedCommits, long committedOps, long reservedCommits, long reservedOps) {
    }

    private Row selectForUpdate(Connection c, String subject) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT committed_commits, committed_ops, reserved_commits, reserved_ops "
                        + "FROM " + table + " WHERE subject = ? FOR UPDATE")) {
            ps.setString(1, subject);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? new Row(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4))
                        : null;
            }
        }
    }

    private boolean insertZero(Connection c, String subject) {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO " + table + " (subject, committed_commits, committed_ops, "
                        + "reserved_commits, reserved_ops) VALUES (?, 0, 0, 0, 0)")) {
            ps.setString(1, subject);
            ps.executeUpdate();
            return true;
        } catch (SQLException duplicateKey) {
            return false; // another node inserted first
        }
    }

    private void clearReservations(Connection c, String subject) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE " + table + " SET reserved_commits = 0, reserved_ops = 0 WHERE subject = ?")) {
            ps.setString(1, subject);
            ps.executeUpdate();
        }
    }

    private void reserveOnRow(Connection c, String subject, int operations) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE " + table + " SET reserved_commits = reserved_commits + 1, "
                        + "reserved_ops = reserved_ops + ? WHERE subject = ?")) {
            ps.setLong(1, operations);
            ps.setString(2, subject);
            ps.executeUpdate();
        }
    }

    /**
     * Applies a single atomic settlement UPDATE. The {@code confirm} statement carries
     * {@code operations} twice (committed +?, reserved -?) then {@code subject}; the {@code cancel}
     * statement carries {@code operations} once (reserved -?) then {@code subject}.
     */
    private void settle(String sql, String subject, int operations, boolean confirm) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            int p = 1;
            ps.setLong(p++, operations);
            if (confirm) {
                ps.setLong(p++, operations);
            }
            ps.setString(p, subject);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc quota settlement failed", e);
        }
    }

    private void exec(String ddl) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(ddl)) {
            ps.execute();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc quota DDL failed", e);
        }
    }
}
