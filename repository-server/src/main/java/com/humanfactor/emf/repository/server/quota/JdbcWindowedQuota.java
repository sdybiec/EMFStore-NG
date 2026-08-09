package com.humanfactor.emf.repository.server.quota;

import com.humanfactor.emf.repository.api.quota.WindowedQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Calendar;
import java.util.TimeZone;

/**
 * Shared, database-backed time-window {@link CommitQuota} (spec §13.2, §14.7) for horizontal scale:
 * every node points at one datasource, so a windowed throughput ceiling is enforced fleet-wide — the
 * whole fleet shares one "N per window" budget that resets when the window advances. Uses only
 * {@code java.sql}; its own {@code windowed_quota} table keeps subjects from colliding with the
 * other scopes.
 *
 * <p>{@link #reserve} runs in a short {@code SELECT … FOR UPDATE} transaction that reads the
 * subject's row (creating it if absent), rolls it to a fresh window if the stored one has elapsed,
 * checks the incoming commit against the cap, and increments the reserved counters — so concurrent
 * reservations across nodes serialize on the row and cannot together overrun the window. A
 * reservation captures the window it was taken in; {@code confirm}/{@code cancel} are single
 * {@code UPDATE}s gated on that {@code window_start}, so if the window has since rolled they affect
 * no rows (the reservation belonged to a window that is gone).
 *
 * <p><b>The window clock is the database's, not the node's</b> (default {@code SELECT
 * CURRENT_TIMESTAMP}, read on the reserve transaction's own connection). All nodes therefore share
 * one monotonic clock, so the window boundary is the same fleet-wide and cannot drift with node
 * wall-clock skew. A {@link DbClock} can be injected to drive time deterministically in tests.
 */
public final class JdbcWindowedQuota implements CommitQuota {

    /** Sentinel: no cap on that dimension. */
    public static final long UNLIMITED = -1;

    private static final int MAX_INSERT_RETRIES = 5;

    /**
     * Reads "now" (epoch millis) from a live database connection, so every node in the fleet shares the one
     * database clock rather than its own wall clock (spec §14.7). The default is {@link #databaseNow}; tests
     * inject a controllable one.
     */
    @FunctionalInterface
    public interface DbClock {
        long nowMillis(Connection c) throws SQLException;
    }

    private final DataSource dataSource;
    private final long maxCommits;
    private final long maxOperations;
    private final long windowMillis;
    private final DbClock clock;

    public JdbcWindowedQuota(DataSource dataSource, long maxCommits, long maxOperations, long windowMillis) {
        this(dataSource, maxCommits, maxOperations, windowMillis, JdbcWindowedQuota::databaseNow);
    }

    public JdbcWindowedQuota(DataSource dataSource, long maxCommits, long maxOperations, long windowMillis,
                            DbClock clock) {
        if (windowMillis <= 0) {
            throw new IllegalArgumentException("windowMillis must be > 0: " + windowMillis);
        }
        this.dataSource = dataSource;
        this.maxCommits = maxCommits;
        this.maxOperations = maxOperations;
        this.windowMillis = windowMillis;
        this.clock = clock;
        exec("CREATE TABLE IF NOT EXISTS windowed_quota (subject VARCHAR PRIMARY KEY, window_start BIGINT, "
                + "committed_commits BIGINT, committed_ops BIGINT, reserved_commits BIGINT, reserved_ops BIGINT)");
    }

    public static JdbcWindowedQuota ofMaxOperationsPerWindow(DataSource ds, long maxOperations, long windowMillis) {
        return new JdbcWindowedQuota(ds, UNLIMITED, maxOperations, windowMillis);
    }

    public static JdbcWindowedQuota ofMaxCommitsPerWindow(DataSource ds, long maxCommits, long windowMillis) {
        return new JdbcWindowedQuota(ds, maxCommits, UNLIMITED, windowMillis);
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
                long now = clock.nowMillis(c); // the shared database clock, read inside the transaction
                for (int attempt = 0; attempt < MAX_INSERT_RETRIES; attempt++) {
                    Row held = selectForUpdate(c, subject);
                    long windowStart;
                    long committedCommits;
                    long committedOps;
                    long reservedCommits;
                    long reservedOps;
                    if (held == null) {
                        if (!insertFreshWindow(c, subject, now)) {
                            c.rollback(); // lost the INSERT race — another node created the row; retry
                            continue;
                        }
                        windowStart = now;
                        committedCommits = committedOps = reservedCommits = reservedOps = 0;
                    } else if (now - held.windowStart >= windowMillis) {
                        resetWindow(c, subject, now); // the stored window elapsed — start a fresh one
                        windowStart = now;
                        committedCommits = committedOps = reservedCommits = reservedOps = 0;
                    } else {
                        windowStart = held.windowStart;
                        committedCommits = held.committedCommits;
                        committedOps = held.committedOps;
                        reservedCommits = held.reservedCommits;
                        reservedOps = held.reservedOps;
                    }
                    if (maxCommits != UNLIMITED && committedCommits + reservedCommits + 1 > maxCommits) {
                        c.rollback();
                        throw new WindowedQuotaExceededException("commit quota exceeded: limit " + maxCommits
                                + " commits per " + windowMillis + "ms window");
                    }
                    if (maxOperations != UNLIMITED && committedOps + reservedOps + operations > maxOperations) {
                        c.rollback();
                        throw new WindowedQuotaExceededException("operation quota exceeded: limit " + maxOperations
                                + " operations per " + windowMillis + "ms window");
                    }
                    reserveOnRow(c, subject, operations);
                    c.commit();
                    return jdbcReservation(subject, operations, windowStart);
                }
                c.rollback();
                throw new IllegalStateException(
                        "windowed quota reserve contended out after " + MAX_INSERT_RETRIES + " tries");
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc windowed quota reserve failed", e);
        }
    }

    @Override
    public QuotaUsage usage(String subject) {
        try (Connection c = dataSource.getConnection()) {
            long windowStart;
            long committedCommits;
            long committedOps;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT window_start, committed_commits, committed_ops FROM windowed_quota WHERE subject = ?")) {
                ps.setString(1, subject);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return new QuotaUsage(0, 0);
                    }
                    windowStart = rs.getLong(1);
                    committedCommits = rs.getLong(2);
                    committedOps = rs.getLong(3);
                }
            }
            if (clock.nowMillis(c) - windowStart >= windowMillis) {
                return new QuotaUsage(0, 0); // the window has elapsed
            }
            return new QuotaUsage(committedCommits, committedOps);
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc windowed quota usage failed", e);
        }
    }

    /** The default {@link DbClock}: the database server's own time, so all nodes agree. */
    private static long databaseNow(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT CURRENT_TIMESTAMP");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            // Read in a fixed zone so nodes with different JVM default time zones still agree on the instant.
            return rs.getTimestamp(1, Calendar.getInstance(TimeZone.getTimeZone("UTC"))).getTime();
        }
    }

    private Reservation jdbcReservation(String subject, int operations, long windowStart) {
        return new Reservation() {
            private boolean settled;

            @Override
            public synchronized void confirm() {
                if (settled) {
                    return;
                }
                settled = true;
                settle("UPDATE windowed_quota SET committed_commits = committed_commits + 1, "
                        + "committed_ops = committed_ops + ?, reserved_commits = reserved_commits - 1, "
                        + "reserved_ops = reserved_ops - ? WHERE subject = ? AND window_start = ?",
                        subject, operations, windowStart, true);
            }

            @Override
            public synchronized void cancel() {
                if (settled) {
                    return;
                }
                settled = true;
                settle("UPDATE windowed_quota SET reserved_commits = reserved_commits - 1, "
                        + "reserved_ops = reserved_ops - ? WHERE subject = ? AND window_start = ?",
                        subject, operations, windowStart, false);
            }
        };
    }

    // ---- helpers ---------------------------------------------------------------

    private record Row(long windowStart, long committedCommits, long committedOps,
                       long reservedCommits, long reservedOps) {
    }

    private static Row selectForUpdate(Connection c, String subject) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT window_start, committed_commits, committed_ops, reserved_commits, reserved_ops "
                        + "FROM windowed_quota WHERE subject = ? FOR UPDATE")) {
            ps.setString(1, subject);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? new Row(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5))
                        : null;
            }
        }
    }

    private static boolean insertFreshWindow(Connection c, String subject, long now) {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO windowed_quota (subject, window_start, committed_commits, committed_ops, "
                        + "reserved_commits, reserved_ops) VALUES (?, ?, 0, 0, 0, 0)")) {
            ps.setString(1, subject);
            ps.setLong(2, now);
            ps.executeUpdate();
            return true;
        } catch (SQLException duplicateKey) {
            return false; // another node inserted first
        }
    }

    private static void resetWindow(Connection c, String subject, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE windowed_quota SET window_start = ?, committed_commits = 0, committed_ops = 0, "
                        + "reserved_commits = 0, reserved_ops = 0 WHERE subject = ?")) {
            ps.setLong(1, now);
            ps.setString(2, subject);
            ps.executeUpdate();
        }
    }

    private static void reserveOnRow(Connection c, String subject, int operations) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE windowed_quota SET reserved_commits = reserved_commits + 1, "
                        + "reserved_ops = reserved_ops + ? WHERE subject = ?")) {
            ps.setLong(1, operations);
            ps.setString(2, subject);
            ps.executeUpdate();
        }
    }

    /** Applies a settlement UPDATE gated on the window start; a rolled window matches no row. */
    private void settle(String sql, String subject, int operations, long windowStart, boolean confirm) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            int p = 1;
            ps.setLong(p++, operations);
            if (confirm) {
                ps.setLong(p++, operations);
            }
            ps.setString(p++, subject);
            ps.setLong(p, windowStart);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc windowed quota settlement failed", e);
        }
    }

    private void exec(String ddl) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(ddl)) {
            ps.execute();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc windowed quota DDL failed", e);
        }
    }
}
