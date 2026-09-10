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

/**
 * Every hand-rolled commit-with-rebase loop in the tree waits between rounds.
 *
 * <h2>Why the class needed closing rather than the instances</h2>
 * The optimistic retry loop — commit, and on a rejection update onto the moved head and try again — was written
 * <b>three times</b> in this repository, and all three had the same defect: a fixed number of immediate retries
 * with no delay. Measured with 100 clients on one project, that shape left <b>98 of them landing nothing</b>,
 * because every contender re-asked the instant the winner landed.
 *
 * <p>They were found one at a time, and each time by reading a file for another reason:
 *
 * <ol>
 *   <li>{@code WorkspaceProject.push} — found by asking what the benchmark harness had hand-rolled that adopters
 *       would have to hand-roll too.</li>
 *   <li>{@code EmfWorkspaceProject.push} — found only when the next task happened to open that file. It kept the
 *       defect after the first was fixed, because it owns a separate copy of the loop (it must update through the
 *       managed controller so the recorder is suspended around the apply).</li>
 *   <li>{@code ExtendedLibraryTour.Librarian.syncWithRebase} — found by this scan. The worst of the three to
 *       leave: a sample is the most-copied code in a product, and the SDK javadoc cites this very method as the
 *       loop that {@code push} was promoted from, so the SDK was fixed while the thing people copy was not.</li>
 * </ol>
 *
 * <p>Three instances found by three unrelated readings is the signature of a defect class that needs a scan
 * rather than a fix. This is the scan.
 *
 * <h2>What it looks for, and what it deliberately allows</h2>
 * A loop that contains both a {@code commit} and an {@code update} call is a rebase loop. It must mention
 * {@code SyncRetry}, which is where the waiting lives. That is a coarse test on purpose: it does not attempt to
 * verify the <em>schedule</em> — {@code SyncRetryTest} and the falsification rows do that — only that the loop
 * has a waiting policy at all, which is the property all three defects lacked.
 *
 * <p>Test sources are excluded. A benchmark deliberately drives its own retry policy in order to measure one, and
 * several here do; the line is drawn at {@code src/test} as a rule rather than an exemption list, because a
 * suppression list on a guard is how the guard becomes noise.
 */
class RebaseLoopsWaitTest {

    @Test
    void everyCommitWithRebaseLoopHasAWaitingPolicy() throws IOException {
        Path root = repoRoot();
        List<String> spinning = new ArrayList<>();
        for (Path src : productionSources(root)) {
            List<String> lines = Files.readAllLines(src, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (!line.contains("for (") && !line.contains("while (")) {
                    continue;
                }
                String body = loopBody(lines, i);
                boolean commits = body.contains(".commit(");
                boolean updates = body.contains(".update(");
                // The waiting call itself, not a mention of the type. An earlier version accepted any body
                // containing "budget.", and the injection used to falsify this guard left a budget.attempts() in
                // the throw line — so the guard passed a loop whose pause had been deleted. A guard is only worth
                // what its falsification proves, and that one proved nothing.
                boolean waits = body.contains(".pause()") || body.contains("SyncRetry.");
                if (commits && updates && !waits) {
                    spinning.add(RepoPaths.slashed(root.relativize(src)) + ":" + (i + 1));
                }
            }
        }
        assertEquals(List.of(), spinning,
                "a commit-with-rebase loop retries without a waiting policy. That exact shape — a fixed number of "
                        + "immediate retries — was measured leaving 98 of 100 contending clients landing nothing, "
                        + "and it was written three separate times in this tree before this scan existed. Use "
                        + "SyncRetry, or call WorkspaceProject.push / EmfWorkspaceProject.push, which own the loop "
                        + "for you: " + spinning);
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

    private static List<Path> productionSources(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !RepoPaths.isBuildOutput(p))
                    .filter(p -> !RepoPaths.slashed(root.relativize(p)).contains("/src/test/"))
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
