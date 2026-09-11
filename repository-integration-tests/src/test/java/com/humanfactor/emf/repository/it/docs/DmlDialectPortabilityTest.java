package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The queries Vellum runs must be spelled in SQL every supported engine accepts — the half
 * {@link SchemaDialectPortabilityTest} cannot see.
 *
 * <h2>Why a second scan</h2>
 * That test reads {@code VellumSchema.java} and looks for unportable <b>types</b>, because DDL is funnelled
 * through one file by {@code SchemaSourceOfTruthTest} and types were where the PostgreSQL breakage lived. Its
 * scope is therefore DDL, in one file. It was never going to see a statement.
 *
 * <p>And there was one. The server-wide metamodel catalog wrote through {@code MERGE INTO … KEY (…)}, which is
 * <b>H2-only</b>: PostgreSQL's {@code MERGE} requires {@code USING … ON …} and has no {@code KEY} clause. So
 * publishing a metamodel to the catalog, and resolving one by namespace, could not work on a PostgreSQL
 * deployment — for a repository that ships a PostgreSQL driver and a {@code postgres-it} profile. Two
 * statements, in a file the type scan does not read, in the one code path whose own javadoc already records
 * having been broken on JDBC once before because "every catalog test ran against
 * {@code InMemoryPersistenceProvider}, the one substrate where the feature worked".
 *
 * <p><b>The shape is the finding.</b> A guard's scope is a claim, and this one's scope said <i>types in the
 * schema file</i> while the sentence everybody read off it was <i>Vellum's SQL is portable</i>. The gap between
 * those two is not visible from inside the guard, because a passing scan of the wrong population looks exactly
 * like a passing scan of the right one.
 *
 * <h2>Why a denylist, and why these entries</h2>
 * Same reasoning as the DDL scan: an allowlist gets edited to make builds pass. Each row below is an upsert or
 * paging spelling at least one supported engine rejects, and the comment says which. The portable upsert is
 * deliberately <em>not</em> a fourth syntax — there is no upsert statement H2, PostgreSQL and SQLite all
 * accept, which is why {@code JdbcPersistenceProvider} does it as {@code UPDATE}-then-{@code INSERT}.
 *
 * <p><b>A text scan is the cheap half.</b> The expensive half is running the statements against a live server
 * of each engine, which needs a server and so cannot gate the default build — precisely the condition that let
 * this open. See {@code docs/design/adding-a-backend-database.md}.
 */
class DmlDialectPortabilityTest {

    /** Production sources that talk SQL. Test sources are excluded: a test may target one engine on purpose. */
    private static final List<String> ROOTS = List.of(
            "repository-server/src/main/java",
            "repository-core/src/main/java");

    /**
     * The one file allowed to contain DDL, which the type scan owns. Its {@code CREATE TABLE} text would trip
     * nothing here, but excluding it keeps the two scans' populations disjoint and stated.
     */
    private static final String SCHEMA_FILE = "VellumSchema.java";

    /** Statement spellings at least one supported engine rejects, with the portable alternative and the reason. */
    private static final String[][] UNPORTABLE = {
            {"MERGE INTO", "UPDATE then INSERT",
             "H2's MERGE ... KEY (...) is H2-only; PostgreSQL's MERGE needs USING ... ON ...; SQLite has no MERGE"},
            {"ON DUPLICATE KEY", "UPDATE then INSERT", "ON DUPLICATE KEY UPDATE is MySQL-only"},
            {"ON CONFLICT", "UPDATE then INSERT",
             "ON CONFLICT ... DO UPDATE is PostgreSQL and SQLite; H2 2.x accepts only DO NOTHING"},
            {"INSERT OR REPLACE", "UPDATE then INSERT", "INSERT OR REPLACE is SQLite-only"},
            {"REPLACE INTO", "UPDATE then INSERT", "REPLACE INTO is MySQL/SQLite-only"},
            {"SELECT TOP ", "LIMIT", "SELECT TOP is SQL Server/H2-only"},
            {"ROWNUM", "LIMIT", "ROWNUM is Oracle-only"},
            {"NVL(", "COALESCE(", "NVL is Oracle-only"},
            {"IFNULL(", "COALESCE(", "IFNULL is MySQL/SQLite-only"},
            {"GROUP_CONCAT(", "application-side joining", "GROUP_CONCAT is MySQL/SQLite; PostgreSQL wants STRING_AGG"},
            {"LISTAGG(", "application-side joining", "LISTAGG is Oracle/H2; PostgreSQL wants STRING_AGG"},
            {"STRING_AGG(", "application-side joining", "STRING_AGG is PostgreSQL/SQL Server; SQLite wants GROUP_CONCAT"},
    };

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve(ROOTS.get(0)))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("cannot locate the repository root from " + Path.of("").toAbsolutePath());
        }
        return dir;
    }

    private static List<Path> sqlBearingSources() throws IOException {
        List<Path> sources = new ArrayList<>();
        Path root = repoRoot();
        for (String r : ROOTS) {
            Path dir = root.resolve(r);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(dir)) {
                walk.filter(p -> p.getFileName().toString().endsWith(".java"))
                        .filter(p -> !p.getFileName().toString().equals(SCHEMA_FILE))
                        .forEach(sources::add);
            }
        }
        return sources;
    }

    @Test
    void everyStatementIsSpelledInSqlEverySupportedEngineAccepts() throws IOException {
        List<String> offences = new ArrayList<>();
        Path root = repoRoot();
        for (Path source : sqlBearingSources()) {
            List<String> lines = Files.readAllLines(source, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                // String literals only, so the denylist words can still be discussed in prose — this class and
                // JdbcPersistenceProvider's own javadoc both have to name MERGE and ON CONFLICT to explain the fix.
                if (!line.contains("\"")) {
                    continue;
                }
                String upper = line.toUpperCase(Locale.ROOT);
                for (String[] rule : UNPORTABLE) {
                    if (upper.contains(rule[0])) {
                        offences.add(root.relativize(source) + ":" + (i + 1) + " uses " + rule[0].trim()
                                + " (" + rule[2] + ") — use " + rule[1]);
                    }
                }
            }
        }
        assertEquals(List.of(), offences,
                "production SQL only one supported engine accepts. A deployment on another engine does not fail "
                        + "at boot the way unportable DDL does — it fails on the one request that runs the "
                        + "statement, which is how the metamodel catalog came to be unusable on PostgreSQL while "
                        + "every test passed. Fix the statement, not this assertion. Offences: " + offences);
    }

    /**
     * The scan found sources, and found ones that actually contain SQL.
     *
     * <p>Without this the test passes on an empty walk — a wrong root, a module rename, a {@code .java} filter
     * that stops matching — and a green scan of nothing is indistinguishable from a green scan of everything.
     * That is the failure this whole package exists to prevent, and it applies to the guard as much as to what
     * it guards.
     */
    @Test
    void theScanActuallyReadsTheSqlBearingSources() throws IOException {
        List<Path> sources = sqlBearingSources();
        assertTrue(sources.size() > 100,
                "the scan found only " + sources.size() + " sources, so it is proving almost nothing");
        long withSql = 0;
        for (Path source : sources) {
            String text = Files.readString(source, StandardCharsets.UTF_8).toUpperCase(Locale.ROOT);
            if (text.contains("SELECT ") && text.contains("FROM ")) {
                withSql++;
            }
        }
        assertTrue(withSql >= 10,
                "the scan reached only " + withSql + " sources containing SQL, so it cannot be checking the "
                        + "statements this repository runs");
    }
}
