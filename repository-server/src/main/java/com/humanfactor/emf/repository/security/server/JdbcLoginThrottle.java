package com.humanfactor.emf.repository.security.server;

import com.humanfactor.emf.repository.security.LoginBackoff;
import com.humanfactor.emf.repository.security.LoginThrottle;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.function.LongSupplier;

/**
 * Shared, database-backed {@link LoginThrottle} (spec §10, §14.7; ADR&nbsp;0003 Phase&nbsp;3) for horizontal
 * scale: all nodes count failures against one datasource, so an attacker cannot reset the backoff by rotating
 * nodes — the gap the per-node {@link com.humanfactor.emf.repository.security.InMemoryLoginThrottle
 * InMemoryLoginThrottle} leaves. Uses only {@code java.sql} and the shared {@link LoginBackoff} window math, so a
 * lockout looks identical whichever binding is wired. Built like the other JDBC stores: DDL on construction, a
 * vendor-neutral read-then-upsert.
 *
 * <p>A concurrent failure on two nodes may lose one increment (last-write-wins on the count) — that only slightly
 * <em>under</em>-counts, never spuriously locks a good user, and the lock window itself is authoritative in the
 * shared row.
 */
public final class JdbcLoginThrottle implements LoginThrottle {

    private final DataSource dataSource;
    private final int threshold;
    private final long baseLockoutMillis;
    private final long maxLockoutMillis;
    private final LongSupplier clockMillis;

    public JdbcLoginThrottle(DataSource dataSource, int threshold, long baseLockoutMillis, long maxLockoutMillis,
                             LongSupplier clockMillis) {
        if (threshold < 1) {
            throw new IllegalArgumentException("threshold must be >= 1: " + threshold);
        }
        this.dataSource = dataSource;
        this.threshold = threshold;
        this.baseLockoutMillis = baseLockoutMillis;
        this.maxLockoutMillis = Math.max(baseLockoutMillis, maxLockoutMillis);
        this.clockMillis = clockMillis;
        exec("CREATE TABLE IF NOT EXISTS login_throttle (subject VARCHAR PRIMARY KEY, failures INT, "
                + "locked_until BIGINT)");
    }

    @Override
    public boolean isLocked(String subject) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT locked_until FROM login_throttle WHERE subject = ?")) {
            ps.setString(1, subject);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && clockMillis.getAsLong() < rs.getLong(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc login throttle isLocked failed", e);
        }
    }

    @Override
    public void recordFailure(String subject) {
        long now = clockMillis.getAsLong();
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                int failures = 1;
                try (PreparedStatement sel = c.prepareStatement(
                        "SELECT failures FROM login_throttle WHERE subject = ?")) {
                    sel.setString(1, subject);
                    try (ResultSet rs = sel.executeQuery()) {
                        if (rs.next()) {
                            failures = rs.getInt(1) + 1;
                        }
                    }
                }
                long lockedUntil = LoginBackoff.lockedUntil(failures, threshold, baseLockoutMillis, maxLockoutMillis, now);
                try (PreparedStatement del = c.prepareStatement("DELETE FROM login_throttle WHERE subject = ?")) {
                    del.setString(1, subject);
                    del.executeUpdate();
                }
                try (PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO login_throttle (subject, failures, locked_until) VALUES (?, ?, ?)")) {
                    ins.setString(1, subject);
                    ins.setInt(2, failures);
                    ins.setLong(3, lockedUntil);
                    ins.executeUpdate();
                }
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc login throttle recordFailure failed", e);
        }
    }

    @Override
    public void recordSuccess(String subject) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("DELETE FROM login_throttle WHERE subject = ?")) {
            ps.setString(1, subject);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc login throttle recordSuccess failed", e);
        }
    }

    private void exec(String ddl) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(ddl)) {
            ps.execute();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc login throttle DDL failed", e);
        }
    }
}
