package com.humanfactor.emf.repository.security.server;

import com.humanfactor.emf.repository.security.Session;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionStore;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Shared, database-backed {@link SessionStore} (spec §14.7) for horizontal scale: all server
 * nodes point at one datasource, so a session opened on any node resolves on every node. Uses
 * only {@code java.sql} — no vendor lock-in; any JDBC {@link DataSource} works.
 *
 * <p>Sessions are stored as plain columns (no serialization). {@link #save} is an upsert so
 * login and refresh both write the current lease.
 */
public final class JdbcSessionStore implements SessionStore {

    private final DataSource dataSource;

    public JdbcSessionStore(DataSource dataSource) {
        this.dataSource = dataSource;
        exec("CREATE TABLE IF NOT EXISTS sessions (id VARCHAR PRIMARY KEY, username VARCHAR, "
                + "issued_at BIGINT, expires_at BIGINT)");
    }

    @Override
    public void save(Session session) {
        // Vendor-neutral upsert: delete-then-insert in one transaction (last write wins).
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                try (PreparedStatement del = c.prepareStatement("DELETE FROM sessions WHERE id = ?")) {
                    del.setString(1, session.id().value());
                    del.executeUpdate();
                }
                try (PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO sessions (id, username, issued_at, expires_at) VALUES (?, ?, ?, ?)")) {
                    ins.setString(1, session.id().value());
                    ins.setString(2, session.username());
                    ins.setLong(3, session.issuedAt());
                    ins.setLong(4, session.expiresAt());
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
            throw new IllegalStateException("jdbc session save failed", e);
        }
    }

    @Override
    public Session find(SessionId id) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT username, issued_at, expires_at FROM sessions WHERE id = ?")) {
            ps.setString(1, id.value());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new Session(id, rs.getString(1), rs.getLong(2), rs.getLong(3));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc session find failed", e);
        }
    }

    @Override
    public void delete(SessionId id) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("DELETE FROM sessions WHERE id = ?")) {
            ps.setString(1, id.value());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc session delete failed", e);
        }
    }

    @Override
    public void deleteByUser(String username) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("DELETE FROM sessions WHERE username = ?")) {
            ps.setString(1, username);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc session deleteByUser failed", e);
        }
    }

    private void exec(String ddl) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(ddl)) {
            ps.execute();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc session store DDL failed", e);
        }
    }
}
