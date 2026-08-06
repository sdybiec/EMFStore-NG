package com.humanfactor.emf.repository.server.commit;

import com.humanfactor.emf.repository.server.persistence.PersistenceException;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.version.Version;

import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Shared, database-backed {@link CommitTokenStore} (spec §14.3) for horizontal scale: all nodes
 * point at one datasource, so a retried commit that lands on any node finds the token and returns
 * the original version — exactly-once fleet-wide. Uses only {@code java.sql}, no vendor lock-in;
 * the committed version is stored as a serialized blob (as {@link JdbcPersistenceProvider} does).
 */
public final class JdbcCommitTokenStore implements CommitTokenStore {

    private final DataSource dataSource;

    public JdbcCommitTokenStore(DataSource dataSource) {
        this.dataSource = dataSource;
        exec("CREATE TABLE IF NOT EXISTS commit_tokens (project VARCHAR, token VARCHAR, "
                + "version_data BLOB, PRIMARY KEY (project, token))");
    }

    @Override
    public Version find(String projectId, CommitToken token) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT version_data FROM commit_tokens WHERE project = ? AND token = ?")) {
            ps.setString(1, projectId);
            ps.setString(2, token.value());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? deserialize(rs.getBytes(1)) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc commit-token find failed", e);
        }
    }

    @Override
    public void record(String projectId, CommitToken token, Version version) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO commit_tokens (project, token, version_data) VALUES (?, ?, ?)")) {
            ps.setString(1, projectId);
            ps.setString(2, token.value());
            ps.setBytes(3, serialize(version));
            ps.executeUpdate();
        } catch (SQLException duplicate) {
            // First record wins — a duplicate (project, token) means the version is already stored.
        }
    }

    private static byte[] serialize(Version version) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
                out.writeObject(version);
            }
            return bytes.toByteArray();
        } catch (Exception e) {
            throw new PersistenceException("serialize commit-token version", e);
        }
    }

    private static Version deserialize(byte[] data) {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(data))) {
            return (Version) in.readObject();
        } catch (Exception e) {
            throw new PersistenceException("deserialize commit-token version", e);
        }
    }

    private void exec(String ddl) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(ddl)) {
            ps.execute();
        } catch (SQLException e) {
            throw new IllegalStateException("jdbc commit-token store DDL failed", e);
        }
    }
}
