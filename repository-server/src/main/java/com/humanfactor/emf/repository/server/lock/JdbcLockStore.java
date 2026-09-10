package com.humanfactor.emf.repository.server.lock;

import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.server.persistence.VellumSchema;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Shared, database-backed {@link LockStore} (spec §7.3, §14.8) for horizontal scale: all server
 * nodes point at one datasource, so a {@code sync} lock is honored fleet-wide. Uses only
 * {@code java.sql} — no vendor lock-in; any JDBC {@link DataSource} works.
 *
 * <p>Acquisition is atomic across nodes: a transaction takes a {@code SELECT … FOR UPDATE} row
 * lock on the project's row and then decides (free/expired/self ⇒ claim; live-and-other ⇒ deny).
 * When the row does not yet exist the primary key on {@code project} is the mutual-exclusion
 * gate — a losing {@code INSERT} retries and finds the winner's row under the lock. Token ids are
 * random 64-bit values so a stale token from any node cannot release a newer lease.
 */
public final class JdbcLockStore implements LockStore {

    private static final int MAX_INSERT_RETRIES = 5;

    private final DataSource dataSource;

    public JdbcLockStore(DataSource dataSource) {
        this.dataSource = dataSource;
        VellumSchema.ensure(dataSource, "locks");
    }

    @Override
    public LockToken tryAcquire(String projectId, String owner, long leaseMillis, long now) {
        long expiresAt = now + leaseMillis;
        long tokenId = ThreadLocalRandom.current().nextLong();
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                for (int attempt = 0; attempt < MAX_INSERT_RETRIES; attempt++) {
                    Held held = selectForUpdate(c, projectId);
                    if (held == null) {
                        if (insert(c, projectId, owner, expiresAt, tokenId)) {
                            c.commit();
                            return new LockToken(projectId, owner, expiresAt, tokenId);
                        }
                        c.rollback(); // lost the INSERT race — another node created the row; retry
                        continue;
                    }
                    if (held.expiresAt > now && !held.owner.equals(owner)) {
                        c.rollback();
                        return null; // a live lease held by someone else
                    }
                    update(c, projectId, owner, expiresAt, tokenId); // free/expired/self ⇒ (re)claim
                    c.commit();
                    return new LockToken(projectId, owner, expiresAt, tokenId);
                }
                c.rollback();
                throw new IllegalStateException("lock acquire contended out after " + MAX_INSERT_RETRIES + " tries");
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc lock acquire failed", e);
        }
    }

    @Override
    public LockToken renew(String projectId, long tokenId, String owner, long leaseMillis, long now) {
        long expiresAt = now + leaseMillis;
        // One conditional UPDATE, so the check and the extension cannot interleave across nodes: the WHERE clause
        // carries the whole precondition. Matching the token id — not just the owner — is what makes this a
        // continuation of one tenure rather than a fresh claim; see LockStore.renew for why that distinction is
        // the safety property. expires_at > ? refuses to revive a lease that has already lapsed, because another
        // client may have owned and released the project in the gap.
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE locks SET expires_at = ? WHERE project = ? AND token_id = ? AND owner = ? "
                             + "AND expires_at > ?")) {
            ps.setLong(1, expiresAt);
            ps.setString(2, projectId);
            ps.setLong(3, tokenId);
            ps.setString(4, owner);
            ps.setLong(5, now);
            return ps.executeUpdate() == 1 ? new LockToken(projectId, owner, expiresAt, tokenId) : null;
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc lock renew failed", e);
        }
    }

    @Override
    public void release(String projectId, long tokenId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM locks WHERE project = ? AND token_id = ?")) {
            ps.setString(1, projectId);
            ps.setLong(2, tokenId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc lock release failed", e);
        }
    }

    @Override
    public LockToken current(String projectId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT owner, expires_at, token_id FROM locks WHERE project = ?")) {
            ps.setString(1, projectId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new LockToken(projectId, rs.getString(1), rs.getLong(2), rs.getLong(3));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc lock current failed", e);
        }
    }

    // ---- helpers ---------------------------------------------------------------

    private record Held(String owner, long expiresAt) {
    }

    private static Held selectForUpdate(Connection c, String projectId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT owner, expires_at FROM locks WHERE project = ? FOR UPDATE")) {
            ps.setString(1, projectId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Held(rs.getString(1), rs.getLong(2)) : null;
            }
        }
    }

    private static boolean insert(Connection c, String projectId, String owner, long expiresAt, long tokenId) {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO locks (project, owner, expires_at, token_id) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, projectId);
            ps.setString(2, owner);
            ps.setLong(3, expiresAt);
            ps.setLong(4, tokenId);
            ps.executeUpdate();
            return true;
        } catch (SQLException duplicateKey) {
            return false; // another node inserted first
        }
    }

    private static void update(Connection c, String projectId, String owner, long expiresAt, long tokenId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE locks SET owner = ?, expires_at = ?, token_id = ? WHERE project = ?")) {
            ps.setString(1, owner);
            ps.setLong(2, expiresAt);
            ps.setLong(3, tokenId);
            ps.setString(4, projectId);
            ps.executeUpdate();
        }
    }
}
