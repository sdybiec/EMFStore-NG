package com.humanfactor.emf.repository.security.server;

import com.humanfactor.emf.repository.security.CredentialStore;
import com.humanfactor.emf.repository.security.StoredCredential;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

/**
 * Shared, database-backed {@link CredentialStore} (spec §10, §14.7; ADR&nbsp;0003) for horizontal scale: all
 * server nodes point at one datasource, so a user provisioned on any node authenticates on every node. Uses only
 * {@code java.sql} — any JDBC {@link DataSource} works — and stores only the one-way password verifier, never a
 * recoverable secret. Built exactly like {@link JdbcSessionStore}: DDL on construction, a vendor-neutral
 * delete-then-insert upsert.
 */
public final class JdbcCredentialStore implements CredentialStore {

    private final DataSource dataSource;

    public JdbcCredentialStore(DataSource dataSource) {
        this.dataSource = dataSource;
        exec("CREATE TABLE IF NOT EXISTS credentials (username VARCHAR PRIMARY KEY, verifier VARCHAR, "
                + "enabled BOOLEAN)");
    }

    @Override
    public Optional<StoredCredential> find(String username) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT verifier, enabled FROM credentials WHERE username = ?")) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new StoredCredential(username, rs.getString(1), rs.getBoolean(2)));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc credential find failed", e);
        }
    }

    @Override
    public void put(StoredCredential credential) {
        // Vendor-neutral upsert: delete-then-insert in one transaction (last write wins).
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                try (PreparedStatement del = c.prepareStatement("DELETE FROM credentials WHERE username = ?")) {
                    del.setString(1, credential.username());
                    del.executeUpdate();
                }
                try (PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO credentials (username, verifier, enabled) VALUES (?, ?, ?)")) {
                    ins.setString(1, credential.username());
                    ins.setString(2, credential.verifier());
                    ins.setBoolean(3, credential.enabled());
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
            throw new IllegalStateException("jdbc credential save failed", e);
        }
    }

    @Override
    public void remove(String username) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("DELETE FROM credentials WHERE username = ?")) {
            ps.setString(1, username);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc credential delete failed", e);
        }
    }

    @Override
    public Set<String> usernames() {
        Set<String> out = new HashSet<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT username FROM credentials");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc credential list failed", e);
        }
        return out;
    }

    private void exec(String ddl) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(ddl)) {
            ps.execute();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc credential store DDL failed", e);
        }
    }
}
