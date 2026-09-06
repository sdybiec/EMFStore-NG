package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The falsification manifest stays replayable: every recorded injection still resolves against the tree.
 *
 * <p>{@code docs/design/falsification-manifest.tsv} records, as data, which tests have been watched fail —
 * the part of the audit ledger a machine can replay. Each row says: put {@code replacement} where
 * {@code anchor} is in {@code file}, run {@code subject} in {@code module}, and the run must fail with
 * {@code expect} in its output. {@code tools/replay-falsifications.py} does that; it takes minutes.
 *
 * <p><b>This test is the cheap half, and it is the half that answers the durability objection.</b> An injection
 * expressed against source goes stale — the design note names that as the open question at the centre of the
 * manifest. The answer is not to make anchors immortal, which nothing can, but to make their decay <em>immediate
 * and loud</em>: an anchor either still occurs exactly once in its file or it does not, and that is decidable in
 * milliseconds without compiling or running anything. A row rots the moment the code moves, and the build says so
 * that day rather than months later when someone next runs a replay.
 *
 * <p>What it deliberately does <em>not</em> check is whether the injection still makes the test fail. That needs
 * the replay, and asserting it here would put minutes of build into every commit. The division is the point:
 * <b>integrity is continuous and cheap; reproduction is periodic and expensive.</b>
 */
class FalsificationManifestTest {

    private static final Path REPO = Path.of("..").toAbsolutePath().normalize();
    private static final Path MANIFEST = REPO.resolve("docs/design/falsification-manifest.tsv");

    private record Row(int line, String id, String subject, String module, String install, String file,
                       String anchor, String replacement, String expect, String verified) { }

    private static String unescape(String s) {
        return s.replace("\\t", "\t").replace("\\n", "\n");
    }

    private static List<Row> rows() throws IOException {
        List<Row> rows = new ArrayList<>();
        String[] lines = Files.readString(MANIFEST, StandardCharsets.UTF_8).split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            // split(-1) keeps empty fields. A deletion has an empty `replacement`, and losing it silently
            // shifts every later column -- which is exactly how the first (bash) replay driver misread this
            // file, since tab is IFS whitespace and `read` collapses runs of it.
            String[] f = line.split("\t", -1);
            assertEquals(9, f.length, "manifest line " + (i + 1) + " has " + f.length + " fields, expected 9");
            rows.add(new Row(i + 1, f[0], f[1], f[2], f[3], f[4],
                    unescape(f[5]), unescape(f[6]), unescape(f[7]), f[8]));
        }
        return rows;
    }

    @Test
    void everyRowStillResolvesAgainstTheTree() throws IOException {
        List<Row> rows = rows();
        // Anti-vacuity: an empty or unparsed manifest would satisfy every assertion below.
        assertTrue(rows.size() >= 5, "expected the manifest to parse, found " + rows.size() + " row(s)");

        List<String> problems = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        for (Row r : rows) {
            if (!ids.add(r.id())) {
                problems.add(r.id() + " (line " + r.line() + "): duplicate id");
            }
            Path subject = REPO.resolve(r.file());
            if (!Files.exists(subject)) {
                problems.add(r.id() + ": no such file — " + r.file());
                continue;
            }
            String body = Files.readString(subject, StandardCharsets.UTF_8);
            long hits = body.split(Pattern_quote(r.anchor()), -1).length - 1;
            if (hits != 1) {
                problems.add(r.id() + ": the anchor occurs " + hits + " time(s) in " + r.file()
                        + " — the code moved, so this row can no longer be replayed as written");
            }
            if (r.anchor().equals(r.replacement())) {
                problems.add(r.id() + ": the replacement equals the anchor, so the injection changes nothing");
            }
            if (r.expect().isBlank()) {
                problems.add(r.id() + ": no expected failure signature, so a red proves only that it went red");
            }
            if (!Files.exists(REPO.resolve(r.module()))) {
                problems.add(r.id() + ": no such module — " + r.module());
            }
        }

        assertEquals(List.of(), problems,
                "docs/design/falsification-manifest.tsv no longer describes this tree. Each row is a claim that "
                        + "someone watched this test fail for this reason; re-establish it with "
                        + "tools/replay-falsifications.py and update the row, rather than deleting it");
    }

    /**
     * The row count the readiness checklist advertises is the count this file holds.
     *
     * <p>A small thing that had already gone wrong twice. The checklist says "N rows, all reproducing" as
     * evidence for its own claims, and a number written by hand drifts silently the moment a row is added — it
     * had been three behind before this check existed. It is the same failure the manifest itself is built
     * against, one level up: a claim about the evidence, asserted in prose, that nothing verifies.
     */
    @Test
    void theReadinessChecklistQuotesTheRealRowCount() throws IOException {
        String checklist = Files.readString(
                REPO.resolve("docs/design/production-readiness-checklist.md"), StandardCharsets.UTF_8);
        Matcher quoted = Pattern.compile("\\*\\*(\\d+) rows, all reproducing\\*\\*").matcher(checklist);
        assertTrue(quoted.find(), "the checklist no longer states a manifest row count");
        assertEquals(rows().size(), Integer.parseInt(quoted.group(1)),
                "docs/design/production-readiness-checklist.md quotes a manifest row count that is out of date");
    }

    /** {@link java.util.regex.Pattern#quote} without importing the class name into the assertions above. */
    private static String Pattern_quote(String literal) {
        return java.util.regex.Pattern.quote(literal);
    }

    // ---- the replay budget ---------------------------------------------------------------------------------

    /**
     * Seconds a row costs in a full replay, measured rather than assumed.
     *
     * <p>2026-09-06: 191 rows in 48 minutes, isolated, against a warm worktree — 15.1 s a row. The cost is
     * dominated by Maven rather than by the tests, so it moves when the install strategy moves and not when a
     * test gets slower. Re-measure it after any change to how a row is built, and say so below.
     */
    private static final double SECONDS_PER_ROW = 15.1;

    /** A ceiling on what a full replay may cost, the date it was set, and the argument for setting it there. */
    private record Budget(int minutes, String since, String why) { }

    /**
     * The ceiling, and every ceiling before it. The last entry is in force.
     *
     * <p>Raising it is a legitimate move and deliberately a visible one: append an entry saying what the extra
     * minutes buy. What this exists to stop is not growth but <em>drift</em> — 107 rows to 191 in two days, each
     * one added because adding one is easy, none of them weighed against the twelve minutes a day they were
     * putting onto every later full replay.
     */
    private static final List<Budget> BUDGET = List.of(
            new Budget(60, "2026-09-06",
                    "the first ceiling, set at 191 rows and 48 measured minutes. An hour is what a periodic "
                            + "audit can cost without anyone scheduling around it, and the headroom is about a "
                            + "day of yesterday's pace — which is the point. A budget that never binds is "
                            + "theatre, and this one is meant to be reached and then argued with."));

    /**
     * A full replay stays inside the budget.
     *
     * <p><b>What a row actually costs, since retiring one for the wrong reason is the risk here.</b> Since the
     * incremental rule keys on a row's own subject, a row in a quiet part of the tree is skipped by every
     * ordinary run and costs nothing day to day. Its cost lands on a <em>full</em> replay — a verdict-engine
     * change, or the periodic audit that licenses the checklist's "all reproducing". So this budget is a bound on
     * that audit, not on the working day, and the row to retire is not the one that runs most often.
     *
     * <p><b>What earns a row its place.</b> A row is worth its seconds when the test could stop catching its
     * defect <em>silently</em>. This manifest's own history is one real decay in 191 rows —
     * {@code clientkit-validator-join}, where a subject was rewired onto a different production path and the
     * injection stopped reaching the code it was aimed at. A test whose assertion names the defect directly, over
     * a subject nothing is moving, decays slowly; a row on a seam that several callers reach by different routes
     * decays quickly. That is the question to ask when this fails, and the row count is only what forces it to be
     * asked.
     */
    @Test
    void aFullReplayStaysWithinItsBudget() throws IOException {
        Budget budget = BUDGET.get(BUDGET.size() - 1);
        int rows = rows().size();
        double minutes = rows * SECONDS_PER_ROW / 60.0;
        int capacity = (int) (budget.minutes() * 60 / SECONDS_PER_ROW);

        assertTrue(minutes <= budget.minutes(), String.format(
                "the manifest is %d rows, which is %.0f minutes of full replay against a %d-minute ceiling set on "
                        + "%s. Three moves are legitimate and one is not.%n"
                        + "  RETIRE a row whose test could not plausibly stop catching its defect without anyone "
                        + "noticing — see this method's javadoc for the criterion, which is not 'the one that "
                        + "looks least interesting'.%n"
                        + "  RAISE the ceiling by appending to BUDGET with what the extra minutes buy.%n"
                        + "  MAKE ROWS CHEAPER and re-measure SECONDS_PER_ROW; the ceiling is in minutes, so the "
                        + "capacity moves on its own.%n"
                        + "  What is not legitimate is deleting the row you were about to add and calling the "
                        + "claim covered, which is how a manifest quietly stops describing the system.%n"
                        + "Capacity at the current cost is %d rows; you are %d over.",
                rows, minutes, budget.minutes(), budget.since(), capacity, rows - capacity));
    }

    /**
     * The budget log is a log: dates ascending, ceilings never quietly lowered, and every entry arguing.
     *
     * <p>The same rule the other declared lists in this suite carry, for the same reason. An entry that does not
     * say what it bought is a number someone raised, and the next reader cannot tell whether it was ever weighed.
     */
    @Test
    void everyBudgetEntryArguesForItself() {
        assertTrue(!BUDGET.isEmpty(), "no budget is declared, so the cap above is vacuous");
        List<String> problems = new ArrayList<>();
        for (int i = 0; i < BUDGET.size(); i++) {
            Budget b = BUDGET.get(i);
            try {
                LocalDate.parse(b.since());
            } catch (DateTimeParseException e) {
                problems.add(b.since() + " is not an ISO date");
            }
            if (b.why().length() <= 60) {
                problems.add(b.since() + "'s reason is too short to be a reason");
            }
            if (b.minutes() <= 0) {
                problems.add(b.since() + " sets a ceiling of " + b.minutes() + " minutes");
            }
            if (i > 0) {
                Budget previous = BUDGET.get(i - 1);
                if (b.since().compareTo(previous.since()) < 0) {
                    problems.add(b.since() + " is dated before the entry it follows (" + previous.since() + ")");
                }
                if (b.minutes() < previous.minutes()) {
                    // Lowering is allowed — it is how a budget gets paid back — but not silently, so it has to
                    // be the thing the entry argues for rather than a number that drifted down.
                    if (!b.why().toLowerCase(java.util.Locale.ROOT).contains("lower")) {
                        problems.add(b.since() + " lowers the ceiling from " + previous.minutes() + " to "
                                + b.minutes() + " without its reason saying so");
                    }
                }
            }
        }
        assertEquals(List.of(), problems, "the budget log has entries that cannot be read as decisions");
    }

    /**
     * Every subject names a test class that exists, and names it the way Surefire resolves — {@code Class} or
     * {@code Class#method}. Recorded because a selector of a bare <em>method</em> name matches nothing, and with
     * {@code -Dsurefire.failIfNoSpecifiedTests=false} that is a clean exit 0: three falsifications written during
     * this work printed no failure and proved nothing for exactly that reason.
     */
    @Test
    void everySubjectNamesATestClassThatExists() throws IOException {
        List<Row> rows = rows();
        assertTrue(rows.size() >= 5, "expected the manifest to parse, found " + rows.size() + " row(s)");

        List<Path> tests;
        try (var tree = Files.walk(REPO)) {
            tests = tree.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> p.toString().contains("/src/test/") || p.toString().contains(".tests/"))
                    .toList();
        }
        assertTrue(tests.size() >= 100, "expected to find the test sources, found " + tests.size());

        List<String> problems = new ArrayList<>();
        for (Row r : rows) {
            String cls = r.subject().split("#")[0];
            if (tests.stream().noneMatch(p -> p.getFileName().toString().equals(cls + ".java"))) {
                problems.add(r.id() + ": no test class named " + cls);
            }
            if (r.subject().contains("#") && r.subject().endsWith("#")) {
                problems.add(r.id() + ": subject ends in '#' — Surefire needs Class#method");
            }
            try {
                LocalDate.parse(r.verified());
            } catch (DateTimeParseException e) {
                problems.add(r.id() + ": 'verified' is not an ISO date — " + r.verified());
            }
        }
        assertEquals(List.of(), problems, "manifest rows that cannot be replayed as written");
    }
}
