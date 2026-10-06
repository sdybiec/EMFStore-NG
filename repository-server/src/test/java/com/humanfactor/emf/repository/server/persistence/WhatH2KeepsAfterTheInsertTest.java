package com.humanfactor.emf.repository.server.persistence;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>{@code versions.data} is stored out of row on H2 — the third quantity in this sequence, and the one a
 * statement-only window cannot see.</b>
 *
 * <p>D-216 measured bytes allocated. D-219 corrected it — the symptom was peak residency, "different quantities,
 * and only one exhausts a heap" — and verified its fix in a window that is <em>the statement alone</em>, stated
 * outright in {@link TheBlobGoesInAsAnArrayTest} for the good reason that putting the encode inside the window
 * measures the wrong thing. Both were right about what they measured. Neither could see this one: a
 * {@code BINARY VARYING} value stays in the MVStore row, so H2 holds it in the {@code ValueVarbinary}, the
 * {@code DefaultRow}, the transaction map's {@code VersionedValue} and the page cache <em>after</em> the statement
 * has returned. A user's first import died on it: 2.1 GB heap, a 215 MB snapshot, 1.28 GB of the dump in exactly
 * those four. Migration V13 makes the column a {@code BLOB} on H2, and {@code insertVersion} streams into it.
 *
 * <h2>Why this asserts structure and not megabytes, which the first version of it got wrong</h2>
 *
 * The first version of this class compared retained heap between a {@code BYTEA} arm and a {@code BLOB} arm and
 * asserted a threefold difference. It <b>failed</b>, and it deserved to: at 6 MB rows the inline arm retained
 * 10 MB against the out-of-row arm's 13 MB, because H2's page cache and write buffer absorb a row that small.
 * The effect is real but <b>size-dependent</b> — measured on this machine at 6 rows: 8 MB against 13 MB at 6 MB
 * per row, 56 against 40 at 12 MB, and <b>418 against 54 at 48 MB</b> — so an assertion at a size a unit test can
 * afford is an assertion about an effect that is not there yet. That is the same error D-216 and D-219 each made
 * once: measuring in a window where the thing being claimed does not appear.
 *
 * <p>So the magnitudes live in the decision register, where measurements belong, and this class asserts the
 * things that are true at every size and cannot be flaky: <b>the column is a BLOB, the migration converts an
 * existing one without losing a row, and the production round trip is byte-identical.</b> If any of those breaks,
 * the retention comes back whatever a megabyte counter says.
 */
class WhatH2KeepsAfterTheInsertTest {

    @Test
    void the_column_type_is_chosen_from_the_connection(@TempDir Path dir) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:h2:" + dir.resolve("which"), "sa", "")) {
            assertEquals("BLOB", VellumSchema.snapshotBytes(c),
                    "H2 keeps a BINARY VARYING value inside the MVStore row, so H2 is the engine that needs the "
                            + "BLOB; PostgreSQL TOASTs a large BYTEA out of line already and has no BLOB type");
            assertEquals("CREATE TABLE t (data BLOB)", VellumSchema.resolve(
                            "CREATE TABLE t (data " + VellumSchema.SNAPSHOT_BYTES + ")", c),
                    "the placeholder exists so no literal BLOB appears in the shared DDL, which "
                            + "SchemaDialectPortabilityTest forbids because PostgreSQL would reject it");
        }
    }

    @Test
    void the_table_this_schema_creates_holds_its_blob_out_of_row(@TempDir Path dir) throws Exception {
        // Through ensure(), the entry point every store actually calls, rather than through TABLE_DDL: the
        // placeholder is resolved there, so going round it would test a substitution nobody performs.
        org.h2.jdbcx.JdbcDataSource dataSource = new org.h2.jdbcx.JdbcDataSource();
        dataSource.setURL("jdbc:h2:" + dir.resolve("created"));
        dataSource.setUser("sa");
        VellumSchema.ensure(dataSource, "versions");

        try (Connection c = dataSource.getConnection()) {
            assertEquals("BINARY LARGE OBJECT", columnType(c),
                    "a freshly created versions table must hold its snapshot out of row, or a large library's "
                            + "first import exhausts the heap on the insert rather than on the model");
        }
    }

    /**
     * The upgrade path, because every existing database has the inline column and none of them may lose a byte.
     *
     * <p>Idempotent on purpose: V13 re-applies harmlessly, which is what lets a partially applied migration be
     * retried. Asserted here rather than assumed, because "the ALTER converts the stored values" is the sort of
     * claim a schema change is believed to satisfy right up until a digest drifts months later.
     */
    @Test
    void the_migration_converts_an_existing_inline_column_and_keeps_every_byte(@TempDir Path dir) throws Exception {
        byte[] payload = new byte[4 * 1024 * 1024];
        new Random(11).nextBytes(payload);
        String expected = sha256(payload);
        String url = "jdbc:h2:" + dir.resolve("upgraded");

        try (Connection c = DriverManager.getConnection(url, "sa", "")) {
            try (Statement s = c.createStatement()) {
                s.execute("CREATE TABLE versions (project VARCHAR, id VARCHAR, data BYTEA, "
                        + "PRIMARY KEY (project, id))");
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO versions VALUES (?, ?, ?)")) {
                ps.setString(1, "p");
                ps.setString(2, "written-before-the-migration");
                ps.setBytes(3, payload);
                ps.executeUpdate();
            }
            assertEquals("BINARY VARYING", columnType(c), "the arrangement under test is the old one");
        }

        try (Connection c = DriverManager.getConnection(url, "sa", "")) {
            v13().apply(c);
            assertEquals("BINARY LARGE OBJECT", columnType(c), "V13 should have moved the column out of row");
            v13().apply(c);
            assertEquals("BINARY LARGE OBJECT", columnType(c), "and should be safe to apply twice");
        }

        try (Connection c = DriverManager.getConnection(url, "sa", "")) {
            // A new row written the new way, beside the old row written the old way.
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO versions VALUES (?, ?, ?)")) {
                ps.setString(1, "p");
                ps.setString(2, "written-after");
                ps.setBinaryStream(3, new ByteArrayInputStream(payload), payload.length);
                ps.executeUpdate();
            }
            for (String id : new String[] {"written-before-the-migration", "written-after"}) {
                try (PreparedStatement ps =
                             c.prepareStatement("SELECT data FROM versions WHERE id = ?")) {
                    ps.setString(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        assertTrue(rs.next(), "row '" + id + "' should still be there");
                        assertEquals(expected, sha256(rs.getBytes(1)),
                                "row '" + id + "' must read back byte for byte through the unchanged getBytes "
                                        + "path, or an upgraded node answers differently from the one that wrote it");
                    }
                }
            }
        }
    }

    /** V13 by its version number, so this test cannot drift onto a different migration. */
    private static Migration v13() {
        return VellumSchema.MIGRATIONS.stream()
                .filter(m -> m.version() == 13)
                .findFirst()
                .orElseThrow(() -> new AssertionError("V13 is gone; this test is about it"));
    }

    private static String columnType(Connection c) throws Exception {
        try (ResultSet rs = c.getMetaData().getColumns(null, null, "VERSIONS", "DATA")) {
            return rs.next() ? rs.getString("TYPE_NAME") : "(absent)";
        }
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
