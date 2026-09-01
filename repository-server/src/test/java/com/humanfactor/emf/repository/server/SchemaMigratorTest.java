package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.SchemaMigrationException;
import com.humanfactor.emf.repository.server.persistence.SchemaMigrator;
import com.humanfactor.emf.repository.server.persistence.VellumSchema;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Versioned schema migrations (PROD-02): ordered, tracked, idempotent, and fail-fast. */
class SchemaMigratorTest {

    /**
     * The highest known schema version, read from the schema rather than restated here. Every one of these
     * assertions was a literal 3, so adding the PROD-10 tenant_key_salts migration turned four green tests red
     * without any of them being about the thing that changed -- a pin on a number nobody meant to freeze.
     */
    private static final int LATEST =
            VellumSchema.MIGRATIONS.get(VellumSchema.MIGRATIONS.size() - 1).version();

    private static final AtomicInteger DB = new AtomicInteger();
    private JdbcDataSource ds;

    @BeforeEach
    void setUp() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:schema-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
    }

    @Test
    void migrateCreatesEveryTableAndRecordsTheVersion() throws Exception {
        SchemaMigrator migrator = new SchemaMigrator(ds);
        int applied = migrator.migrate();

        assertEquals(VellumSchema.MIGRATIONS.size(), applied);
        assertEquals(LATEST, migrator.currentVersion());
        for (String table : SchemaMigrator.tables()) {
            assertTrue(tableExists(table), "missing table: " + table);
        }
        assertTrue(columnExists("versions", "seq"), "V2 additive column not applied");
        migrator.verify(); // exactly current — no throw
    }

    @Test
    void migrationIsIdempotent() {
        SchemaMigrator migrator = new SchemaMigrator(ds);
        assertEquals(VellumSchema.MIGRATIONS.size(), migrator.migrate()); // every version, in order
        assertEquals(0, migrator.migrate()); // nothing left to apply
        assertEquals(LATEST, migrator.currentVersion());
    }

    @Test
    void anAdditiveMigrationAppliesOnTopOfAnEarlierSchema() throws Exception {
        // A store that only knows V1...
        SchemaMigrator v1Only = new SchemaMigrator(ds, List.of(VellumSchema.MIGRATIONS.get(0)));
        assertEquals(1, v1Only.migrate());
        assertEquals(1, v1Only.currentVersion());

        // ...then a newer build applies just the additive migrations above V1.
        SchemaMigrator full = new SchemaMigrator(ds);
        assertEquals(VellumSchema.MIGRATIONS.size() - 1, full.migrate());
        assertEquals(LATEST, full.currentVersion());
        assertTrue(columnExists("versions", "seq"));
    }

    @Test
    void aSchemaNewerThanTheBuildIsRefused() {
        new SchemaMigrator(ds).migrate(); // schema at v3

        // An older build that only knows up to v1 must refuse to run against the v2 store.
        SchemaMigrator olderBuild = new SchemaMigrator(ds, List.of(VellumSchema.MIGRATIONS.get(0)));
        assertThrows(SchemaMigrationException.class, olderBuild::migrate);
        assertThrows(SchemaMigrationException.class, olderBuild::verify);
    }

    @Test
    void verifyFailsFastOnAnUnmigratedSchema() {
        SchemaMigrator migrator = new SchemaMigrator(ds);
        SchemaMigrationException e = assertThrows(SchemaMigrationException.class, migrator::verify);
        assertTrue(e.getMessage().contains("run migrations"));
    }

    @Test
    void migrateToleratesTablesAStoreAlreadyCreated() {
        // A store creates its table via CREATE TABLE IF NOT EXISTS; migrate must not choke on it.
        new JdbcPersistenceProvider(ds); // creates projects/versions/branches
        SchemaMigrator migrator = new SchemaMigrator(ds);
        assertEquals(VellumSchema.MIGRATIONS.size(), migrator.migrate()); // every version; DDL is idempotent
        migrator.verify();
    }

    // ---- helpers ---------------------------------------------------------------

    private boolean tableExists(String table) throws SQLException {
        try (Connection c = ds.getConnection();
             ResultSet rs = c.getMetaData().getTables(null, null, table.toUpperCase(), null)) {
            return rs.next();
        }
    }

    private boolean columnExists(String table, String column) throws SQLException {
        try (Connection c = ds.getConnection();
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT * FROM " + table + " WHERE 1=0")) {
            var md = rs.getMetaData();
            for (int i = 1; i <= md.getColumnCount(); i++) {
                if (md.getColumnName(i).equalsIgnoreCase(column)) {
                    return true;
                }
            }
            return false;
        }
    }
}
