package com.humanfactor.emf.repository.server.persistence;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Versioned schema migration runner (production-readiness PROD-02). Replaces the scattered
 * {@code CREATE TABLE IF NOT EXISTS} in the {@code Jdbc*} stores with an <b>ordered, tracked</b> set of
 * {@link Migration}s recorded in a {@code schema_migrations} ledger, so the schema evolves deterministically
 * across releases and a node <b>fails fast</b> rather than run against a schema it does not understand.
 *
 * <ul>
 *   <li>{@link #migrate()} applies every migration newer than the recorded version, in order, and is
 *       idempotent (a second run applies nothing);</li>
 *   <li>a store recorded at a version <em>newer</em> than this build knows is refused — an older node must not
 *       run against a schema a newer node migrated;</li>
 *   <li>{@link #verify()} asserts the schema is exactly current — for a boot that runs migrations out of band.</li>
 * </ul>
 *
 * <p>Concurrent migration is safe: the DDL is idempotent and the per-version ledger row is primary-keyed, so
 * if two booting nodes race, one records the version and the other treats the duplicate as already-applied.
 */
public final class SchemaMigrator {

    private final DataSource dataSource;
    private final List<Migration> migrations;

    public SchemaMigrator(DataSource dataSource, List<Migration> migrations) {
        this.dataSource = dataSource;
        this.migrations = migrations.stream().sorted(Comparator.comparingInt(Migration::version)).toList();
    }

    /** The default Vellum schema. */
    public SchemaMigrator(DataSource dataSource) {
        this(dataSource, VellumSchema.MIGRATIONS);
    }

    /** Applies all pending migrations in order; returns how many were applied. Idempotent. */
    public int migrate() {
        ensureLedger();
        int current = currentVersion();
        int latest = latestKnown();
        if (current > latest) {
            throw new SchemaMigrationException("database schema is at version " + current
                    + ", newer than this build knows (max " + latest + "); deploy a newer build");
        }
        int applied = 0;
        for (Migration m : migrations) {
            if (m.version() > current) {
                apply(m);
                applied++;
            }
        }
        return applied;
    }

    /** Fails fast unless the schema is exactly at the latest known version (unmigrated or newer both throw). */
    public void verify() {
        ensureLedger();
        int current = currentVersion();
        int latest = latestKnown();
        if (current < latest) {
            throw new SchemaMigrationException("database schema is at version " + current
                    + ", behind this build (expected " + latest + "); run migrations before starting");
        }
        if (current > latest) {
            throw new SchemaMigrationException("database schema is at version " + current
                    + ", newer than this build knows (max " + latest + "); deploy a newer build");
        }
    }

    /** The highest applied migration version, or 0 if none. */
    public int currentVersion() {
        ensureLedger();
        try (Connection c = dataSource.getConnection();
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT COALESCE(MAX(version), 0) FROM schema_migrations")) {
            return rs.next() ? rs.getInt(1) : 0;
        } catch (SQLException e) {
            throw new SchemaMigrationException("cannot read schema version", e);
        }
    }

    private int latestKnown() {
        return migrations.stream().mapToInt(Migration::version).max().orElse(0);
    }

    private void apply(Migration m) {
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                m.apply(c);
                if (!record(c, m)) {
                    c.rollback();       // another node recorded this version first — its DDL ran too
                    return;
                }
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw new SchemaMigrationException("migration v" + m.version() + " (" + m.description()
                        + ") failed", e);
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new SchemaMigrationException("migration v" + m.version() + " connection failed", e);
        }
    }

    /** Records the applied version; returns false if the row already exists (a concurrent applier won). */
    private boolean record(Connection c, Migration m) throws SQLException {
        if (isApplied(c, m.version())) {
            return false;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO schema_migrations (version, description, applied_at) VALUES (?, ?, ?)")) {
            ps.setInt(1, m.version());
            ps.setString(2, m.description());
            ps.setLong(3, System.currentTimeMillis());
            ps.executeUpdate();
            return true;
        } catch (SQLException duplicate) {
            return isApplied(c, m.version()) ? false : rethrow(duplicate);
        }
    }

    private static boolean rethrow(SQLException e) throws SQLException {
        throw e;
    }

    private boolean isApplied(Connection c, int version) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM schema_migrations WHERE version = ?")) {
            ps.setInt(1, version);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private void ensureLedger() {
        try (Connection c = dataSource.getConnection();
             Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS schema_migrations "
                    + "(version INT PRIMARY KEY, description VARCHAR, applied_at BIGINT)");
        } catch (SQLException e) {
            throw new SchemaMigrationException("cannot create schema_migrations ledger", e);
        }
    }

    /** The tables a fully-migrated schema contains (for diagnostics/verification). */
    public static List<String> tables() {
        return new ArrayList<>(VellumSchema.TABLES);
    }
}
