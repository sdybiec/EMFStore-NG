package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Every browser tier the map counts is a tier that checks its own count, and the published total is the sum of
 * what CI runs.</b>
 *
 * <h2>Why this cannot be done the way the parity count was</h2>
 * {@code ParityCorpusCountTest} compares a published number against files on disk, because the merge-parity corpus
 * <em>is</em> files on disk. A browser tier's count is not: it is {@code checks.length} at the end of a run, and
 * nothing short of running it knows the number. So the comparison happens in the runner —
 * {@code declared-count.mjs} reads the map and fails the run on a mismatch — and what is left for this suite is the
 * claim a runtime check cannot make about itself: <b>that it is invoked at all.</b>
 *
 * <p>That split is the same one the give-up counter has. A check nobody calls and a counter nobody writes fail
 * identically: silently, with everything green.
 *
 * <h2>Why not compare the map against the runners' floors</h2>
 * Because a floor is not a count, and four tiers prove it — blob's floor is 8 against 9 checks, endpoint's 30
 * against 33, gateway's 24 against 27, realtime's 10 against 11. The floors are deliberately below the counts so
 * that adding a check never breaks a guard. Asserting the map equals them would be asserting something false about
 * those four and nothing about the rest, and **a guard that is wrong about its subject is worse than absent** —
 * it gets deleted, and takes the idea with it.
 *
 * <h2>The two parsers, and what keeps them honest</h2>
 * This test and {@code declared-count.mjs} both read the same table, in different languages, because the Maven
 * reactor cannot depend on Node being installed and the tiers cannot depend on Maven. Two parsers for one format is
 * ordinarily how one of them silently stops matching — so neither is trusted alone: the set of runner <em>files</em>
 * named by the rows found here must equal the set of runners that call the helper. If this parser loses every row
 * for a runner, that runner still calls the helper and the sets differ. If the Node parser loses a row, that tier's
 * run fails with no row for its invocation.
 *
 * <p>The division is worth stating exactly, because it is not symmetric: <b>this test guards files, the runtime
 * check guards invocations.</b> Losing one of a runner's two rows — the base while the soak survives — is invisible
 * here and caught the moment that variant runs. Nothing catches it before then, and pretending otherwise would be
 * the more comfortable lie.
 */
@Tag("docs")
class BrowserTierCountsTest {

    private static final Path REPO = Path.of("..").toAbsolutePath().normalize();
    private static final Path MAP = REPO.resolve("docs/design/verification-map.md");
    private static final Path WEB = REPO.resolve("vellum-client-web");
    private static final Path WORKFLOW = REPO.resolve(".github/workflows/ci.yml");
    private static final Path SCRIPTS = WEB.resolve("e2e/package.json");

    /** The same shape {@code declared-count.mjs} reads, deliberately spelled the same way. */
    private static final Pattern ROW =
            Pattern.compile("^\\|([^|]*)\\|\\s*`([^`]+)`\\s*\\|\\s*(\\d+)\\s+(checks|scenarios)\\b[^|]*\\|",
                    Pattern.MULTILINE);

    /** The call each runner must make. Named, not counted: one call per runner is the whole claim. */
    private static final String CALL = "assertDeclaredCount(";

    /** Rows carrying a tier count today. Fewer means the table was restructured out from under this test. */
    private static final int DECLARED_TIERS = 19;

    private record Row(String tier, String invocation, Path runner, int count) { }

    @Test
    void everyCountedTierChecksItsOwnCountAtRuntime() {
        List<Row> rows = declaredRows();

        assertTrue(rows.size() >= DECLARED_TIERS, "the cost table declares " + rows.size() + " tier count(s), "
                + "expected at least " + DECLARED_TIERS + ". Either tiers were removed or the table's shape "
                + "changed — and a shape this no longer matches is a shape declared-count.mjs may still match, "
                + "which would leave this test quietly checking a handful of rows");

        List<String> missingFile = new ArrayList<>();
        List<String> unchecked = new ArrayList<>();
        Set<Path> declaredRunners = new TreeSet<>();
        for (Row row : rows) {
            if (!Files.isRegularFile(row.runner())) {
                missingFile.add(row.invocation() + " -> " + REPO.relativize(row.runner()));
                continue;
            }
            declaredRunners.add(row.runner());
            if (!read(row.runner()).contains(CALL)) {
                unchecked.add(row.invocation());
            }
        }

        assertEquals(List.of(), missingFile, "the cost table counts tiers whose runner does not exist: "
                + missingFile + ". A row for a runner nobody can invoke is a count of nothing");

        assertEquals(List.of(), unchecked, "the cost table publishes a count for these tiers and their runners "
                + "never check it: " + unchecked + ". The map's number is then whatever somebody last remembered, "
                + "which is how the browser-storage soak row read 43 for a tier running 55. Add assertDeclaredCount(...) before "
                + "the runner's final exit");

        // The converse, and the reason two parsers are survivable: a runner that checks a row this parser did not
        // find would be invisible above. Set equality makes each parser's blind spot the other's failure.
        Set<Path> checking = runnersCalling();
        assertEquals(declaredRunners, checking, "the runners that check a declared count and the runners the cost "
                + "table declares are not the same set. Declared but not checking, or checking but not declared — "
                + "either way one of the two readers of that table is no longer seeing all of it");
    }

    /**
     * The published total is the sum of what CI actually invokes.
     *
     * <p>Resolved through the workflow rather than assumed: the map says these counts are "counted as CI runs
     * them", so the set to sum is the set of npm scripts {@code browser-e2e} runs, each resolved to its runner and
     * flags through {@code e2e/package.json}. A tier added to CI without being added to the total fails here, and
     * so does a total nobody recomputed — which is the arithmetic half of the same claim the test above makes
     * structurally.
     *
     * <p>It does not check the 142/77 split beyond its addition. Which tiers are "torture" is a judgement about
     * what the tiers <em>are</em>, and encoding that as a name prefix would be a guard over spelling.
     */
    @Test
    void thePublishedTotalIsWhatTheWorkflowActuallyRuns() {
        Map<String, Row> byInvocation = new LinkedHashMap<>();
        for (Row row : declaredRows()) {
            byInvocation.put(row.invocation(), row);
        }

        Map<String, String> scripts = npmScripts();
        assertTrue(scripts.size() >= 15, "read only " + scripts.size() + " npm script(s) from " + SCRIPTS
                + "; the scripts block is the only route from a workflow step to a runner, so a sum built without "
                + "it is a sum over nothing");

        List<String> ran = new ArrayList<>();
        List<String> unresolved = new ArrayList<>();
        int total = 0;
        for (String script : workflowScripts()) {
            String command = scripts.get(script);
            if (command == null) {
                unresolved.add(script);
                continue;
            }
            String invocation = invocationOf(command);
            Row row = byInvocation.get(invocation);
            if (row == null) {
                unresolved.add(script + " -> " + invocation);
                continue;
            }
            ran.add(invocation);
            total += row.count();
        }

        assertEquals(List.of(), unresolved, "browser-e2e runs npm script(s) this test cannot resolve to a counted "
                + "tier: " + unresolved + ". Either the script is gone, or CI runs a tier the map does not count");

        assertTrue(ran.size() >= 15, "resolved only " + ran.size() + " tier(s) from the workflow, expected the "
                + "fifteen it runs — a total summed over a handful of them would be wrong and green");

        Matcher stated = Pattern.compile("(\\d+) \\+ (\\d+) torture = (\\d+)").matcher(read(MAP));
        assertTrue(stated.find(), "the live-browser row no longer states its total as \"N + M torture = T\", which "
                + "is the spelling this reads. The number is unguarded until it is written that way again");
        int live = Integer.parseInt(stated.group(1));
        int torture = Integer.parseInt(stated.group(2));
        int published = Integer.parseInt(stated.group(3));

        assertEquals(published, live + torture, "the map's own addition does not hold: " + live + " + " + torture
                + " is not " + published);
        assertEquals(total, published, "the map publishes " + published + " checks across the live browser tiers; "
                + "the tiers browser-e2e actually runs declare " + total + " between them (" + ran.size()
                + " tiers). The total is downstream of the rows and the rows are downstream of the runs");
    }

    private static List<Row> declaredRows() {
        List<Row> rows = new ArrayList<>();
        Matcher m = ROW.matcher(read(MAP));
        while (m.find()) {
            String cell = m.group(2).trim();
            String command = cell.split("\\s+")[0];
            if (!command.endsWith(".mjs")) {
                continue; // the Maven and npm tiers in the same table are counted by other means
            }
            rows.add(new Row(m.group(1).trim(), invocationOf(cell), WEB.resolve(command),
                    Integer.parseInt(m.group(3))));
        }
        return rows;
    }

    /** Basename plus the flags that change what runs — the key {@code declared-count.mjs} derives from argv. */
    private static String invocationOf(String cell) {
        String[] parts = cell.trim().split("\\s+");
        StringBuilder key = new StringBuilder(Path.of(parts[0]).getFileName().toString());
        for (String part : parts) {
            if (part.equals("--soak")) {
                key.append(' ').append(part);
            }
        }
        return key.toString();
    }

    /** Every runner under the web package that performs the runtime check. */
    private static Set<Path> runnersCalling() {
        Set<Path> calling = new TreeSet<>();
        for (String dir : List.of("e2e", "torture")) {
            Path root = WEB.resolve(dir);
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (var files = Files.list(root)) {
                files.filter(p -> p.getFileName().toString().endsWith(".mjs"))
                        .filter(p -> read(p).contains(CALL))
                        .forEach(calling::add);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return calling;
    }

    /** The npm scripts CI runs against the e2e package (the {@code browser} job of {@code ci.yml}), in workflow order. */
    private static List<String> workflowScripts() {
        List<String> scripts = new ArrayList<>();
        Pattern named = Pattern.compile("npm --prefix vellum-client-web/e2e run ([\\w:.-]+)");
        Pattern bare = Pattern.compile("npm --prefix vellum-client-web/e2e test\\s*$", Pattern.MULTILINE);
        String text = read(WORKFLOW);
        Matcher m = named.matcher(text);
        while (m.find()) {
            scripts.add(m.group(1));
        }
        Matcher b = bare.matcher(text);
        while (b.find()) {
            scripts.add("test");
        }
        return scripts;
    }

    /** Script name to command, for the entries that invoke a runner. */
    private static Map<String, String> npmScripts() {
        Map<String, String> scripts = new LinkedHashMap<>();
        Matcher m = Pattern.compile("\"([\\w:.-]+)\"\\s*:\\s*\"node ([^\"]+)\"").matcher(read(SCRIPTS));
        while (m.find()) {
            scripts.put(m.group(1), m.group(2));
        }
        return scripts;
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
