package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A test class that disables itself on a missing environment variable is <b>wired</b> wherever CI runs it.
 *
 * <h2>The hole this closes</h2>
 * {@code InvocationInventoryTest} asks whether a gate is <em>reachable</em> — does a workflow, profile or property
 * name it. That is the right question and it caught real gaps. It does not ask the next one: having been invoked,
 * does the suite actually <em>execute</em>?
 *
 * <p>{@code PostgresStoreIntegrationTest} carries a class-level {@code @EnabledIfEnvironmentVariable} naming
 * {@code POSTGRES_URL}, so with that variable unset JUnit skips the whole class: Surefire reports
 * {@code Tests run: 5 … Skipped: 5}, Maven exits 0 and the workflow is
 * green. Run locally it does exactly that, which is correct — the suite needs a real PostgreSQL. In CI the step
 * sets the variable, and nothing anywhere asserts that it still does. Delete that {@code env:} block, or rename
 * the variable on one side only, and the dialect suite stops running with no signal of any kind.
 *
 * <p>That is the same shape as every other finding in this area: <b>a check that does not run looks exactly like a
 * check that found nothing wrong.</b> The job already survived one version of it — it once provisioned a real
 * PostgreSQL, set the variable, and ran no tests because it passed a property Surefire ignores, which is why
 * {@code SurefirePropertyNamesTest} exists. This is the remaining half of the same job.
 *
 * <h2>What it does not claim</h2>
 * It cannot know a database was actually reachable — that is the suite's own business, and a wrong URL fails
 * loudly rather than skipping. It checks the one thing that fails <em>quietly</em>: the variable the class gates
 * itself on is set in the workflow step that runs it.
 *
 * <p>Suites no workflow runs are not its business either. The benchmark tiers gate on {@code vellum.bench} by
 * design and CI never invokes them; that they are declared and findable is {@code InvocationInventoryTest}'s
 * claim, and it would be wrong to demand a workflow wire something no workflow is supposed to run.
 */
@Tag("docs")
class EnvGatedSuitesAreWiredTest {

    /**
     * The two self-disabling gates JUnit offers, and this tree uses both.
     *
     * <p>{@code @EnabledIfEnvironmentVariable} naming {@code POSTGRES_URL} and {@code @EnabledIfSystemProperty}
     * naming {@code vellum.bench} skip identically — the class does not run and nothing reports a failure — so
     * they are one population, not two.
     *
     * <p>Written without the annotations' full {@code named = "…"} syntax on purpose. {@code InvocationInventoryTest}
     * counts gated tests by matching exactly that text, so a file that <em>documents</em> the annotations reads to
     * it as a file that <em>uses</em> them, and its reconciliation against the verification map breaks. That is the
     * scanner-matches-its-own-vocabulary problem {@code RebaseLoopsWaitTest} solves by excluding itself; keeping the
     * needle out of the prose is the cheaper half of the same fix, and costs a reader nothing.
     */
    private static final Pattern SELF_DISABLING_GATE = Pattern.compile(
            "@EnabledIf(EnvironmentVariable|SystemProperty)\\s*\\(\\s*named\\s*=\\s*\"([A-Za-z0-9_.]+)\"");

    /**
     * {@code -Dtest=SomeTest} in a workflow's {@code run:} line, or a comma-separated list of them.
     *
     * <p>The list form was added because a step that runs two env-gated suites used to be read as running
     * only the first: this captured one identifier and stopped at the comma, so the second class was invisible
     * to the wiring check while looking wired to a reader. The alternative the step tried first was a glob
     * ({@code -Dtest=Postgres*IntegrationTest}), which this cannot expand at all — it matched up to the
     * {@code *}, resolved to no class, and dropped the step's suites entirely, which is what made the floor
     * below fail with "the scan has drifted". It had.
     */
    private static final Pattern SELECTS_TEST = Pattern.compile("-Dtest=([A-Za-z0-9_$,]+)");

    /** A workflow step boundary, so a step's own {@code env:} can be told from a neighbour's. */
    private static final Pattern STEP_START = Pattern.compile("^\\s*-\\s+(name|uses):");

    @Test
    void everyEnvGatedSuiteAWorkflowRunsHasThatVariableSetInTheStepThatRunsIt() throws IOException {
        Path repo = repoRoot();
        Map<String, String> gatedByClass = selfDisablingSuites(repo);
        assertTrue(gatedByClass.size() >= 10,
                "found " + gatedByClass.size() + " self-disabling test class(es); the annotation scan has "
                        + "probably drifted, and a scan that finds nothing proves nothing");

        List<Path> workflows = workflows(repo);
        assertTrue(!workflows.isEmpty(), "no workflows found under .github/workflows, so this proves nothing");

        List<String> unwired = new ArrayList<>();
        int wired = 0;
        for (Path workflow : workflows) {
            List<String> lines = Files.readAllLines(workflow, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                Matcher selects = SELECTS_TEST.matcher(lines.get(i));
                while (selects.find()) {
                    for (String selected : selects.group(1).split(",")) {
                        String variable = gatedByClass.get(selected);
                        if (variable == null) {
                            continue; // not an env-gated suite; nothing to wire
                        }
                        if (step(lines, i).contains(variable)) {
                            wired++;
                        } else {
                            unwired.add(RepoPaths.slashed(repo.relativize(workflow)) + ":" + (i + 1) + " runs "
                                    + selected + ", which disables itself unless " + variable + " is set");
                        }
                    }
                }
            }
        }

        assertEquals(List.of(), unwired,
                "a workflow runs a test class that disables itself unless an environment variable is set, and the "
                        + "step running it does not set that variable. JUnit will skip the class, Surefire will "
                        + "report it as skipped rather than failed, and the job will pass green having tested "
                        + "nothing. Set the variable in that step's env:, or stop invoking the suite there: "
                        + unwired);

        // Checked *after* the finding above, deliberately. Unwiring the only wired suite also drops `wired` to
        // zero, so a floor tested first would blame the scan for exactly the defect this exists to report.
        assertTrue(wired > 0,
                "no workflow was found running any self-disabling suite, so this check verified nothing — and with "
                        + "nothing reported unwired above, the -Dtest= scan or the annotation scan has drifted "
                        + "rather than CI having changed");
    }

    /** Every test class that disables itself on a missing condition, mapped to that condition's name. */
    private static Map<String, String> selfDisablingSuites(Path repo) throws IOException {
        Map<String, String> gated = new LinkedHashMap<>();
        try (Stream<Path> paths = Files.walk(repo)) {
            for (Path java : paths.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !RepoPaths.isBuildOutput(p))
                    .filter(p -> !p.getFileName().toString().equals("EnvGatedSuitesAreWiredTest.java"))
                    .toList()) {
                Matcher m = SELF_DISABLING_GATE.matcher(Files.readString(java, StandardCharsets.UTF_8));
                if (m.find()) {
                    String simpleName = java.getFileName().toString();
                    gated.put(simpleName.substring(0, simpleName.length() - ".java".length()), m.group(2));
                }
            }
        }
        return gated;
    }

    /**
     * The workflow step containing line {@code at} — back to the previous step boundary.
     *
     * <p>The step rather than the job or the file, because that is the scope a reader would check: a
     * {@code POSTGRES_URL} in a neighbouring step, or in a comment at the top of the file, is not what makes this
     * suite run. YAML permits job-level {@code env:} too, and a step that inherited one this way would be reported
     * here as unwired — a false positive, and the right one to have: it is answered by moving the variable onto
     * the step, which is where the next reader will look for it.
     */
    private static String step(List<String> lines, int at) {
        int from = at;
        while (from > 0 && !STEP_START.matcher(lines.get(from)).find()) {
            from--;
        }
        return String.join("\n", lines.subList(from, at + 1));
    }

    private static List<Path> workflows(Path repo) throws IOException {
        Path dir = repo.resolve(".github").resolve("workflows");
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.list(dir)) {
            return paths.filter(p -> p.toString().endsWith(".yml") || p.toString().endsWith(".yaml")).toList();
        }
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("docs/design/README.md"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new UncheckedIOException(new IOException("cannot locate the repository root"));
        }
        return dir;
    }
}
