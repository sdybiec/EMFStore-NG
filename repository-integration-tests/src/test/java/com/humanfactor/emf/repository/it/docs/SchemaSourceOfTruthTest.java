package com.humanfactor.emf.repository.it.docs;

import com.humanfactor.emf.repository.server.persistence.SchemaMigrator;
import com.humanfactor.emf.repository.server.persistence.VellumSchema;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Exactly one production file may contain a {@code CREATE TABLE}.</b>
 *
 * <p>PROD-02 says the schema has a single source of truth. It said that while fourteen {@code Jdbc*} stores
 * each carried their own {@code CREATE TABLE IF NOT EXISTS} and {@code VellumSchema.MIGRATIONS} described
 * eight fewer tables than the server writes to — so the sentence was true of neither definition. Nothing
 * caught it, because a store creating its own table works perfectly on every ordinary boot; the incomplete
 * migration set only matters on the {@code vellum.db.migrate=verify} path the row exists to support, and
 * {@code SchemaMigrator.verify()} compares a ledger version number without looking at a single table.
 *
 * <p>Both definitions now come from {@code VellumSchema}: the migrator runs them in order, and a store calls
 * {@code VellumSchema.ensure} for the table it owns. That is a property of the source, so it is checked
 * against the source. A store that grows a new {@code CREATE TABLE} — the exact regression, and the natural
 * thing to write — fails here on the day it is written rather than at the next out-of-band migration.
 *
 * <p>This is the cheap half of the guard. The expensive half is
 * {@code WiredProductionControlsTest#aMigratedSchemaNeedsNothingFurtherFromTheStores}, which boots a node
 * against a migrator-built schema and names any table a store still creates that the migrator did not — it
 * catches DDL that this text scan cannot see, such as a table name assembled at runtime.
 *
 * <h2>And the half that was missing: columns</h2>
 *
 * <p>Both halves above check <b>tables</b>. Neither looks at a column, and the two definitions can disagree
 * about one just as easily — more easily, in fact, because adding a column to {@code TABLE_DDL} is one line and
 * the matching {@code Migration} is three. <b>Found by a falsification mutant, not by reasoning:</b> ADR 0017
 * phase 8's {@code versions.has_snapshot} was gutted out of {@code MIGRATIONS} while left in {@code TABLE_DDL},
 * and the whole suite stayed green — 42 tests including the expensive half. A {@code vellum.db.migrate=verify}
 * deployment would then have had a {@code versions} table with no {@code has_snapshot}, and every resolve would
 * have failed on the {@code SELECT}. Loud rather than silent, and still a broken deployment that the guard
 * written for exactly this was blind to.
 *
 * <p>{@link #everyColumnAMigratedSchemaLacksIsNamed} closes it by building the schema both ways and comparing
 * {@code INFORMATION_SCHEMA} — which is the only comparison that cannot be fooled by how the DDL is written.
 */
class SchemaSourceOfTruthTest {

    /** The one file that owns DDL. */
    private static final String SCHEMA =
            "repository-server/src/main/java/com/humanfactor/emf/repository/server/persistence/VellumSchema.java";

    /**
     * {@code SchemaMigrator} creates its own ledger table before any migration can be recorded — it cannot
     * source that from the schema it is the runner for, since reading the schema version needs the table to
     * already exist. Declared here rather than silently skipped.
     */
    private static final String LEDGER =
            "repository-server/src/main/java/com/humanfactor/emf/repository/server/persistence/SchemaMigrator.java";

    /**
     * A schema built by migration alone has every column a schema built by the stores has.
     *
     * <p>Both are built, for real, against two fresh H2 databases, and compared through
     * {@code INFORMATION_SCHEMA} rather than by reading the source: a text comparison would have to parse SQL
     * and would still miss a column added by a statement assembled at runtime. What the database ended up with
     * is the only answer that counts.
     *
     * <p>The comparison is one-directional on purpose. A column the migrations create and the current
     * {@code TABLE_DDL} no longer mentions is legitimate — {@code commit_tokens.version_data} is exactly that,
     * created by the frozen V1 baseline and written by nothing since — so the claim is that migration is not
     * <em>behind</em>, not that the two are identical.
     */
    @Test
    void everyColumnAMigratedSchemaLacksIsNamed() throws SQLException {
        Map<String, Set<String>> byMigration = columnsOf(migrated());
        Map<String, Set<String>> byTheStores = columnsOf(ensured());

        // The same claim-of-absence trap as below: an empty `missing` list means nothing until both schemas are
        // known to have been built. A typo in a URL, or an `ensure` that threw and was swallowed, gives two
        // empty maps and a green test.
        assertTrue(byTheStores.size() >= VellumSchema.TABLES.size(),
                "the stores' schema has " + byTheStores.size() + " tables for "
                        + VellumSchema.TABLES.size() + " defined, so this comparison was not built");
        assertTrue(byMigration.containsKey("VERSIONS") && byMigration.get("VERSIONS").contains("DATA"),
                "the migrated schema has no versions.data, so the migrations did not run");

        List<String> missing = new ArrayList<>();
        for (Map.Entry<String, Set<String>> table : byTheStores.entrySet()) {
            for (String column : table.getValue()) {
                if (!byMigration.getOrDefault(table.getKey(), Set.of()).contains(column)) {
                    missing.add(table.getKey().toLowerCase() + "." + column.toLowerCase());
                }
            }
        }
        Collections.sort(missing);

        assertEquals(List.of(), missing,
                "these columns exist in a schema the stores built and not in one the migrations built, so a "
                        + "deployment on the vellum.db.migrate=verify path would not have them: " + missing
                        + ". Add the ALTER to a new numbered Migration in VellumSchema.MIGRATIONS -- never to "
                        + "an applied one.");
    }

    private static DataSource migrated() {
        DataSource ds = freshDatabase("migrated");
        new SchemaMigrator(ds).migrate();
        return ds;
    }

    private static DataSource ensured() {
        DataSource ds = freshDatabase("ensured");
        VellumSchema.ensure(ds, VellumSchema.TABLES.toArray(new String[0]));
        return ds;
    }

    /** Table name to column names, as the database reports them, uppercase because H2 reports them so. */
    private static Map<String, Set<String>> columnsOf(DataSource dataSource) throws SQLException {
        Map<String, Set<String>> columns = new TreeMap<>();
        try (Connection c = dataSource.getConnection();
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery(
                     "SELECT TABLE_NAME, COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS "
                             + "WHERE TABLE_SCHEMA = 'PUBLIC'")) {
            while (rs.next()) {
                columns.computeIfAbsent(rs.getString(1).toUpperCase(java.util.Locale.ROOT),
                        k -> new TreeSet<>()).add(rs.getString(2).toUpperCase(java.util.Locale.ROOT));
            }
        }
        return columns;
    }

    private static int dbSeq;

    private static DataSource freshDatabase(String name) {
        org.h2.jdbcx.JdbcDataSource ds = new org.h2.jdbcx.JdbcDataSource();
        ds.setURL("jdbc:h2:mem:schema-" + name + "-" + (++dbSeq) + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    @Test
    void onlyVellumSchemaContainsTableDdl() throws IOException {
        Path root = repoRoot();
        List<Path> sources = productionSources(root);
        // This whole check is a claim of ABSENCE — "no other file declares CREATE TABLE" — and a claim of absence
        // cannot fail on its own. Two things have to be true before the empty `offenders` list below means
        // anything, and neither was asserted.
        //
        // First, the scan has to have found the tree. Changing one filter in productionSources from "java" to
        // "kotlin" was tried: zero files walked, zero offenders, `Tests run: 1, Failures: 0`. A moved module, a
        // renamed directory or a build layout change does that for real, and nothing would have said so.
        assertTrue(sources.size() > 500,
                "only " + sources.size() + " production sources were walked, so this guard read almost nothing "
                        + "before concluding no file declares its own CREATE TABLE — check productionSources's "
                        + "filters and repoRoot() before believing the result");
        // Second, the DDL has to still be somewhere. The loop below `continue`s past SCHEMA without opening it,
        // so a tree that had lost the table definitions entirely would satisfy "no OTHER file declares them" just
        // as happily as a correct one. The exemption is only worth granting to a file that is actually the source
        // of truth, so assert that it is.
        Path schema = root.resolve(SCHEMA);
        assertTrue(Files.exists(schema), SCHEMA + " does not exist, so the file this guard exempts as the single "
                + "source of truth is not there — the absence check below would pass over a tree with no DDL at all");
        assertTrue(withoutComments(Files.readString(schema, StandardCharsets.UTF_8)).contains("CREATE TABLE"),
                SCHEMA + " no longer contains CREATE TABLE, so there is no single source of truth left for this "
                        + "guard to protect and its silence means only that nobody declares tables anywhere");
        List<String> offenders = new ArrayList<>();
        for (Path java : sources) {
            // Spelled with '/', because the two exemptions below are literals: on a '\'-separated path the
            // equals() misses, both files report themselves as offenders, and the guard names as violations the
            // exact two files it exists to permit.
            String rel = RepoPaths.slashed(root.relativize(java));
            if (rel.equals(SCHEMA) || rel.equals(LEDGER)) {
                continue;
            }
            String code = withoutComments(Files.readString(java, StandardCharsets.UTF_8));
            if (code.contains("CREATE TABLE")) {
                offenders.add(rel);
            }
        }
        assertEquals(List.of(), offenders,
                "these production files declare their own CREATE TABLE, so the schema has as many sources of "
                        + "truth as it has files that create tables. Move the definition into VellumSchema's "
                        + "TABLE_DDL, add a numbered migration for it, and call VellumSchema.ensure instead");
    }

    /**
     * Strips comments, keeping string literals — the DDL <em>is</em> a literal, so unlike the reachability
     * scan this one must not blank them. Comments do have to go: {@code ServerLauncher} explains the defect
     * this test exists for by quoting {@code CREATE TABLE IF NOT EXISTS}, and prose about a rule is not a
     * violation of it. (That is the same correction the reachability guard needed, in the other direction.)
     */
    static String withoutComments(String source) {
        StringBuilder out = new StringBuilder(source.length());
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '"' || c == '\'') {
                int end = endOfLiteral(source, i);
                out.append(source, i, end);
                i = end - 1;
            } else if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '/') {
                while (i < source.length() && source.charAt(i) != '\n') {
                    i++;
                }
                out.append('\n');
            } else if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '*') {
                int end = source.indexOf("*/", i + 2);
                i = end < 0 ? source.length() : end + 1;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /** Index just past the literal opening at {@code start}, honouring backslash escapes. */
    private static int endOfLiteral(String source, int start) {
        char quote = source.charAt(start);
        for (int i = start + 1; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == quote || c == '\n') {
                return i + 1;
            }
        }
        return source.length();
    }

    /** Every source under a module's {@code src/main/java}. */
    private static List<Path> productionSources(Path root) throws IOException {
        List<Path> sources = new ArrayList<>();
        try (Stream<Path> tree = Files.walk(root)) {
            tree.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> RepoPaths.hasSegments(p, "src", "main", "java"))
                    .filter(p -> !RepoPaths.isBuildOutput(p))
                    .forEach(sources::add);
        }
        return sources;
    }

    private static Path repoRoot() {
        return Path.of(System.getProperty("user.dir")).toAbsolutePath().getParent();
    }
}
