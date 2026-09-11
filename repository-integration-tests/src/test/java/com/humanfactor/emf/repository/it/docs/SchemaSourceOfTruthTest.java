package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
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
