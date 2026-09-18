package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Tag;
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
 * Every hand-rolled commit-with-rebase loop in the tree states its retry policy.
 *
 * <h2>Why the class needed closing rather than the instances</h2>
 * The optimistic retry loop — commit, and on a rejection update onto the moved head and try again — was written
 * <b>seven times</b> in this repository, and most had the same defect: a fixed number of immediate retries with no
 * delay. Measured with 100 clients on one project, that shape left <b>98 of them landing nothing</b>, because every
 * contender re-asked the instant the winner landed.
 *
 * <p>They were found in three separate passes, and every pass believed it was the last:
 *
 * <ol>
 *   <li>{@code WorkspaceProject.push} — found by asking what the benchmark harness had hand-rolled that adopters
 *       would have to hand-roll too.</li>
 *   <li>{@code EmfWorkspaceProject.push} — found only when the next task happened to open that file.</li>
 *   <li>{@code ExtendedLibraryTour.Librarian.syncWithRebase} — found by the first version of this scan. The worst
 *       of the three to leave: a sample is the most-copied code in a product.</li>
 *   <li>{@code ClientActor.trySync} and {@code EditSessionHostTest}'s concurrent commit — found only when someone
 *       asked whether the test harness had been refactored too, because the first version of this guard
 *       <b>excluded test sources by rule</b> and therefore could not see them.</li>
 * </ol>
 *
 * <h2>The exemption that hid the last two</h2>
 * That exclusion was written with a rationale — <i>"a benchmark deliberately drives its own retry policy in order
 * to measure one"</i> — which is true of {@code FleetConnectionPoolBenchmarkTest} and false of
 * {@code OrderedListConvergenceTest}. It was a generalization from the files that had been read to the files that
 * had not, and writing it into the guard as a rule made it worse than an oversight: the exemption <em>documented</em>
 * that everything beneath it had been considered and cleared, when nothing beneath it had been looked at.
 *
 * <p>So the scope is now the whole tree, and the question changed with it. Asking "does this loop wait?" cannot be
 * answered statically, because the honest answer depends on whether the loop can race — and several here genuinely
 * cannot ({@code OrderedListConvergenceTest} interleaves its clients on one thread, so head cannot move underneath
 * the loop, and a backoff there would multiply across 30,000 scenarios to buy nothing). What a guard <em>can</em>
 * require is that the question was asked. Every rebase loop must either use {@code SyncRetry}, or carry a
 * {@code RETRY-POLICY:} note saying why it does not.
 *
 * <p>The marker is cheap to write and hard to write by accident, which is the point. Its real value is later: when
 * someone makes an "uncontended" loop concurrent, the note sitting above it becomes a visible lie rather than a
 * silent one.
 *
 * <h2>The fourth exemption, and the eighth instance</h2>
 * The scope above says "the whole tree". It meant <b>the whole tree of {@code .java} files</b>, and that unwritten
 * qualifier hid an eighth instance: {@code WorkspaceHost.commitWithRebase} in the browser client retried a refused
 * commit sixty-four times with no delay between attempts — the same shape, in the tier where an adopter's app runs.
 *
 * <p>This is the third time the same mistake has been made in this one guard, and the shape is identical each time:
 * a scope written from the files that had been read. Test sources were excluded by rule and hid two; a file
 * extension was assumed and hid one more. Neither exclusion was ever stated as a decision — the first was a
 * rationale that happened to be false, and the second was never written down at all, which is worse, because an
 * unwritten scope cannot be argued with.
 *
 * <p>So the scan is now by language rather than by one language, and the needles are the ones both spell the same
 * way: a loop containing a commit and a re-read of head, waiting via {@code .pause()} or declaring why it need not.
 * The population floor below is the other half — a guard whose filter stops matching finds nothing, and finding
 * nothing passes.
 *
 * <h2>The fifth exemption, which was the needle</h2>
 * Sweeping the tiers the widened scan reached turned up a tenth instance it <em>still</em> could not see:
 * {@code FleetThroughputBenchmarkTest} retries a refused commit in a {@code while (true)} with no wait, and
 * reconciles by calling {@code headOf} rather than {@code update}. The needle was as much a scope as the file
 * extension had been, and had been chosen the same way — from the loops that had been read.
 *
 * <p>Both spellings now count. Widening it costs six more markers on loops that are not retry loops at all — a
 * crash-point walker, an invariant test where a refusal <em>is</em> the recorded outcome — and that cost is
 * accepted rather than engineered around. The alternative was a rule that reads the {@code catch} body for a
 * {@code return}, which is a guard whose own correctness needs a guard. What the marker asserts is now one of
 * two things, and both are worth a reader's eye:
 *
 * <ul>
 *   <li><b>this loop cannot race</b> — nothing can move head underneath it; or</li>
 *   <li><b>this is not a retry loop</b> — it commits once per iteration over a list of scenarios.</li>
 * </ul>
 *
 * <p>A third answer exists and is legitimate: <b>the loop measures contention and a backoff would change what it
 * measures</b>. That is the benchmarks, and it is the reason the exemption in the heading above was written as a
 * rule in the first place. It is fine as a note on a loop; it was never fine as a rule over a directory.
 */
@Tag("docs")
class RebaseLoopsWaitTest {

    /** The token that makes a non-{@code SyncRetry} rebase loop's policy explicit. */
    private static final String MARKER = "RETRY-POLICY:";

    /** How far above a loop to look for its note, so a javadoc on the enclosing method counts. */
    private static final int PREAMBLE_LINES = 14;

    @Test
    void everyCommitWithRebaseLoopDeclaresItsRetryPolicy() throws IOException {
        Path root = repoRoot();
        List<Path> sources = scannedSources(root);
        // Assert the walk found the tree before asserting anything about it: a filter that stops matching yields
        // nothing, and a check that finds nothing passes. Per language, because that is the axis that just moved.
        for (String extension : SCANNED_EXTENSIONS) {
            assertTrue(sources.stream().anyMatch(p -> p.toString().endsWith(extension)),
                    "the scan found no " + extension + " sources at all, so it is proving nothing about them");
        }
        List<String> undeclared = new ArrayList<>();
        for (Path src : sources) {
            List<String> lines = Files.readAllLines(src, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (!line.contains("for (") && !line.contains("while (")) {
                    continue;
                }
                String body = loopBody(lines, i);
                boolean commits = body.contains(".commit(");
                // Reconciling is either verb: a loop that re-reads head by hand is rebasing just as much as one
                // that calls update, and reading only the second spelling is what hid FleetThroughputBenchmarkTest.
                boolean reconciles = body.contains(".update(") || body.contains("headOf(");
                if (!commits || !reconciles) {
                    continue;
                }
                // The waiting call itself — nothing else counts, and this is the second time that has had to be
                // narrowed. The first version accepted any body containing "budget.", and the injection used to
                // falsify it left a budget.attempts() in the throw line, so the guard passed a loop whose pause
                // had been deleted. The replacement accepted "SyncRetry." too, which is the identical hole one
                // step along: "SyncRetry.Budget budget = ..." satisfies it while the loop still never waits.
                // Any exemption broader than the call is an exemption for code that declares an intention to wait
                // and then does not.
                // ".pause(" and not ".pause()": the waiting call now carries the reason it is waiting, so the
                // exact-arity spelling stopped matching a loop that does wait. This is NOT the broadening the
                // paragraph above warns about. Those two holes — "budget." and "SyncRetry." — matched a
                // DECLARATION, so a loop could satisfy them while never calling anything; there is no way to
                // write ".pause(" without calling pause. The guard still accepts exactly one thing: the call.
                boolean waits = body.contains(".pause(");
                boolean declared = body.contains(MARKER) || preamble(lines, i).contains(MARKER);
                if (!waits && !declared) {
                    undeclared.add(RepoPaths.slashed(root.relativize(src)) + ":" + (i + 1));
                }
            }
        }
        assertEquals(List.of(), undeclared,
                "a commit-with-rebase loop neither uses SyncRetry nor declares why it does not. That exact shape — "
                        + "a fixed number of immediate retries — was measured leaving 98 of 100 contending clients "
                        + "landing nothing, and it was written seven times in this tree. Either call "
                        + "WorkspaceProject.push / EmfWorkspaceProject.push (which own the loop for you), drive it "
                        + "with SyncRetry, or write a '" + MARKER + " ...' note on the loop explaining why it "
                        + "cannot race: " + undeclared);
    }

    /**
     * The body of the loop starting at {@code from}, bounded by matching braces.
     *
     * <p>Counted rather than guessed. The first version took a fixed forty-line window and stopped at the first
     * four-space-indented closing brace, which never matches inside a nested class or a lambda — so the window ran
     * past the loop and swallowed unrelated calls below it, reporting an ordinary recorder loop in
     * {@code FollowerDelayProbe} as a rebase loop. A guard whose first finding is a false positive teaches its
     * reader to skim the next one.
     */
    private static String loopBody(List<String> lines, int from) {
        StringBuilder body = new StringBuilder();
        int depth = 0;
        boolean opened = false;
        for (int i = from; i < lines.size(); i++) {
            String line = lines.get(i);
            body.append(line).append('\n');
            for (char c : line.toCharArray()) {
                if (c == '{') {
                    depth++;
                    opened = true;
                } else if (c == '}') {
                    depth--;
                }
            }
            if (opened && depth <= 0) {
                break;
            }
        }
        return body.toString();
    }

    /** The lines just above a loop, where a javadoc or comment explaining it would sit. */
    private static String preamble(List<String> lines, int from) {
        return String.join("\n", lines.subList(Math.max(0, from - PREAMBLE_LINES), from));
    }

    /** The languages a rebase loop is written in here. Braces and the two needles are spelled the same in both. */
    private static final List<String> SCANNED_EXTENSIONS =
            List.of(".java", ".ts", ".tsx", ".mjs", ".js", ".svelte", ".vue");

    /**
     * Every source in the tree in a scanned language, tests included.
     *
     * <p>This file is the one exclusion, because it carries the marker token and the {@code .commit(} /
     * {@code .update(} needles as data — a scanner that matches itself reports on its own vocabulary. Compiled
     * output is skipped for both languages: {@code target} and {@code node_modules} by {@link RepoPaths}, and
     * {@code dist} here, since a bundled copy of a source is not a second place the defect can be fixed.
     */
    private static List<Path> scannedSources(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(p -> SCANNED_EXTENSIONS.stream().anyMatch(e -> p.toString().endsWith(e)))
                    .filter(p -> !RepoPaths.isBuildOutput(p))
                    .filter(p -> !RepoPaths.hasSegment(p, "dist"))
                    .filter(p -> !p.getFileName().toString().equals("RebaseLoopsWaitTest.java"))
                    .toList();
        }
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("docs/design/README.md"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("cannot locate the repository root from " + Path.of("").toAbsolutePath());
        }
        return dir;
    }
}
