package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Database-backed {@link PersistenceProvider} (spec §12 extension point). Uses only
 * {@code java.sql} — no vendor lock-in; any JDBC {@link DataSource} works. Each version
 * is stored as a serialized blob keyed by {@code (project, id)}; branch heads live in a
 * separate table. (Version {@code next}-links are derivable from {@code previous} and are
 * not persisted.)
 *
 * <p>Validates that persistence is a genuine extension point: the same
 * {@link VersioningEngine} runs unchanged over this provider or the in-memory one.
 */
public final class JdbcPersistenceProvider implements PersistenceProvider {

    private final DataSource dataSource;

    public JdbcPersistenceProvider(DataSource dataSource) {
        this.dataSource = dataSource;
        init();
    }

    private void init() {
        exec("CREATE TABLE IF NOT EXISTS projects (id VARCHAR PRIMARY KEY)");
        exec("CREATE TABLE IF NOT EXISTS versions (project VARCHAR, id VARCHAR, data BLOB, "
                + "PRIMARY KEY (project, id))");
        exec("CREATE TABLE IF NOT EXISTS branches (project VARCHAR, name VARCHAR, head VARCHAR, "
                + "PRIMARY KEY (project, name))");
    }

    @Override
    public boolean hasProject(String projectId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT 1 FROM projects WHERE id = ?")) {
            ps.setString(1, projectId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw fail("hasProject", e);
        }
    }

    @Override
    public List<String> projectIds() {
        List<String> ids = new ArrayList<>();
        query("SELECT id FROM projects", ps -> {
        }, rs -> ids.add(rs.getString(1)));
        return ids;
    }

    @Override
    public void createProject(String projectId, Version root) {
        if (hasProject(projectId)) {
            throw new IllegalStateException("project already exists: " + projectId);
        }
        try (Connection c = dataSource.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO projects (id) VALUES (?)")) {
                ps.setString(1, projectId);
                ps.executeUpdate();
            }
            insertVersion(c, projectId, root);
            insertBranch(c, projectId, root.branch(), root.id().value());
        } catch (SQLException e) {
            throw fail("createProject", e);
        }
    }

    @Override
    public void append(String projectId, Version version) {
        try (Connection c = dataSource.getConnection()) {
            insertVersion(c, projectId, version);
        } catch (SQLException e) {
            throw fail("append", e);
        }
    }

    @Override
    public Version version(String projectId, VersionId id) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT data FROM versions WHERE project = ? AND id = ?")) {
            ps.setString(1, projectId);
            ps.setString(2, id.value());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalArgumentException("no such version: " + id + " in " + projectId);
                }
                return deserialize(rs.getBytes(1));
            }
        } catch (SQLException e) {
            throw fail("version", e);
        }
    }

    @Override
    public List<Version> versions(String projectId) {
        List<Version> out = new ArrayList<>();
        query("SELECT data FROM versions WHERE project = ?",
                ps -> ps.setString(1, projectId),
                rs -> out.add(deserialize(rs.getBytes(1))));
        return out;
    }

    @Override
    public int versionCount(String projectId) {
        int[] count = {0};
        query("SELECT COUNT(*) FROM versions WHERE project = ?",
                ps -> ps.setString(1, projectId),
                rs -> count[0] = rs.getInt(1));
        return count[0];
    }

    @Override
    public List<Branch> branches(String projectId) {
        List<Branch> out = new ArrayList<>();
        query("SELECT name, head FROM branches WHERE project = ?",
                ps -> ps.setString(1, projectId),
                rs -> out.add(new Branch(rs.getString(1), VersionId.of(rs.getString(2)))));
        return out;
    }

    @Override
    public Branch branch(String projectId, String name) {
        List<Branch> out = new ArrayList<>();
        query("SELECT name, head FROM branches WHERE project = ? AND name = ?",
                ps -> {
                    ps.setString(1, projectId);
                    ps.setString(2, name);
                },
                rs -> out.add(new Branch(rs.getString(1), VersionId.of(rs.getString(2)))));
        return out.isEmpty() ? null : out.get(0);
    }

    @Override
    public void addBranch(String projectId, Branch branch) {
        try (Connection c = dataSource.getConnection()) {
            insertBranch(c, projectId, branch.name(), branch.head().value());
        } catch (SQLException e) {
            throw fail("addBranch", e);
        }
    }

    @Override
    public void setBranchHead(String projectId, String branchName, VersionId head) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE branches SET head = ? WHERE project = ? AND name = ?")) {
            ps.setString(1, head.value());
            ps.setString(2, projectId);
            ps.setString(3, branchName);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw fail("setBranchHead", e);
        }
    }

    // ---- helpers ---------------------------------------------------------------

    private void insertVersion(Connection c, String projectId, Version version) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO versions (project, id, data) VALUES (?, ?, ?)")) {
            ps.setString(1, projectId);
            ps.setString(2, version.id().value());
            ps.setBytes(3, serialize(version));
            ps.executeUpdate();
        }
    }

    private void insertBranch(Connection c, String projectId, String name, String head) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO branches (project, name, head) VALUES (?, ?, ?)")) {
            ps.setString(1, projectId);
            ps.setString(2, name);
            ps.setString(3, head);
            ps.executeUpdate();
        }
    }

    private interface Binder {
        void bind(PreparedStatement ps) throws SQLException;
    }

    private interface RowReader {
        void read(ResultSet rs) throws SQLException;
    }

    private void query(String sql, Binder binder, RowReader reader) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            binder.bind(ps);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    reader.read(rs);
                }
            }
        } catch (SQLException e) {
            throw fail("query", e);
        }
    }

    private void exec(String ddl) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(ddl)) {
            ps.execute();
        } catch (SQLException e) {
            throw fail("ddl", e);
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
            throw new PersistenceException("serialize version", e);
        }
    }

    private static Version deserialize(byte[] data) {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(data))) {
            return (Version) in.readObject();
        } catch (Exception e) {
            throw new PersistenceException("deserialize version", e);
        }
    }

    private static PersistenceException fail(String op, SQLException e) {
        return new PersistenceException("jdbc " + op + " failed", e);
    }
}
