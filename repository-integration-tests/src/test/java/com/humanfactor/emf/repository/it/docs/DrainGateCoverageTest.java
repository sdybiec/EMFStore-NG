package com.humanfactor.emf.repository.it.docs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * Every call that appends to a project's version log refuses while the node is draining (PROD-04).
 *
 * <h2>Why this is a scan and not three assertions</h2>
 * PROD-04's rule is one sentence — a draining node accepts no new versions — and it has now been implemented
 * three times as a hand-written list, each of which was as complete as whoever wrote it.
 *
 * <ol>
 *   <li>First as a <b>route table</b> in {@code RepositoryHttpServer}: {@code POST /projects/…/share|commit}.
 *       Exactly as complete as that table, so the Hessian port, which appends versions without going near it,
 *       went on accepting commits from a node pulled out of rotation.</li>
 *   <li>Then, repairing that, as a gate on the <b>guarded service</b> — with the note that a rule needing no
 *       route table should not have one. True, and it acquired a <b>method list</b> instead: {@code share} and
 *       {@code commit}, and nothing else.</li>
 *   <li>{@code importHistory} was on neither list, on any port. It re-materialises an <em>entire version
 *       graph</em>, so of the three it is the call that lands the most versions — and it sat one line away from
 *       {@code share}, which has the gate, differing from it by exactly that line.</li>
 * </ol>
 *
 * <p>Three lists, three omissions, one rule. So the check is derived from the code rather than restated: a
 * method of {@code SecuredRepositoryService} whose body reaches a delegate call that <b>appends to the version
 * log</b> must also call {@code refuseWhileDraining()}. Add a fourth such call tomorrow and forget the gate, and
 * this fails on that commit rather than in whatever incident finds it later.
 *
 * <p><b>What this deliberately does not require.</b> {@code createBranch} and {@code tag} write to the
 * repository and are not gated: a branch is a ref onto an existing version and a tag is a name for one, so
 * neither appends to the log, and PROD-04 says new <em>versions</em> rather than no writes. That is a decision,
 * and it is recorded in {@link #APPENDS_TO_THE_LOG} by which delegate calls are listed rather than left to a
 * reader to infer from the absence of a gate.
 */
class DrainGateCoverageTest {

    private static final String GUARDED_SERVICE = "repository-server/src/main/java/com/humanfactor/emf/"
            + "repository/server/SecuredRepositoryService.java";

    /**
     * The delegate calls that append to a project's version log, and so must be behind the drain gate.
     *
     * <p>Not "every delegate call that writes": see the class note. This list is the decision about what
     * PROD-04's "new versions" means, in one place, instead of implicitly in which methods happen to call the
     * gate.
     */
    private static final Set<String> APPENDS_TO_THE_LOG =
            Set.of("delegate.share(", "delegate.commit(", "delegate.importHistory(");

    private static final String GATE = "refuseWhileDraining()";

    @Test
    void everyCallThatAppendsAVersionRefusesWhileDraining() {
        Map<String, String> methods = methodBodies(read(GUARDED_SERVICE));
        List<String> ungated = new ArrayList<>();
        int appending = 0;
        for (Map.Entry<String, String> method : methods.entrySet()) {
            if (APPENDS_TO_THE_LOG.stream().noneMatch(call -> method.getValue().contains(call))) {
                continue;
            }
            appending++;
            if (!method.getValue().contains(GATE)) {
                ungated.add(method.getKey() + " appends to the version log and never calls " + GATE);
            }
        }

        assertTrue(ungated.isEmpty(),
                ungated.size() + " call(s) can append a version to a draining node. PROD-04 is one rule, and "
                        + "this is the fourth chance to implement it as a list that is complete until it is "
                        + "not:\n  " + String.join("\n  ", ungated));
        assertEquals(3, appending,
                "expected exactly the three appending calls (share, commit, importHistory) to be found; got "
                        + appending + ". A different number means this scan is reading the file wrongly, and a "
                        + "scan that finds nothing would pass the assertion above without checking anything.");
    }

    /**
     * Method name → body text, for the top-level members of one Java source file.
     *
     * <p>Brace-depth walked rather than line-matched. The first cut keyed on a header line ending in {@code {},
     * which silently skipped every method whose signature wraps — {@code share} and {@code commit}, both of
     * them — and left the scan reading one method where it should read three. The floor in the test caught it;
     * without that floor it would have passed, having checked the one method that was already correct.
     */
    private static Map<String, String> methodBodies(String source) {
        Map<String, String> bodies = new LinkedHashMap<>();
        String[] lines = source.split("\n", -1);
        int depth = 0;
        StringBuilder member = null;
        String name = null;
        for (String line : lines) {
            if (depth == 1 && member == null && isMemberStart(line)) {
                member = new StringBuilder();
                name = nameOf(line);
            }
            if (member != null) {
                member.append(line).append('\n');
            }
            depth += count(line, '{') - count(line, '}');
            if (member != null && depth <= 1 && line.contains("}")) {
                bodies.merge(name, member.toString(), (a, b) -> a + b); // overloads share an entry
                member = null;
                name = null;
            }
        }
        return bodies;
    }

    /** A four-space-indented declaration that opens a member — the first line of a method, wrapped or not. */
    private static boolean isMemberStart(String line) {
        return line.startsWith("    ") && !line.startsWith("     ") && line.contains("(")
                && !line.trim().startsWith("*") && !line.trim().startsWith("//");
    }

    /** The identifier immediately before the first {@code (} — the method's name. */
    private static String nameOf(String line) {
        String beforeParen = line.substring(0, line.indexOf('(')).trim();
        int lastSpace = beforeParen.lastIndexOf(' ');
        return lastSpace < 0 ? beforeParen : beforeParen.substring(lastSpace + 1);
    }

    private static int count(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == c) {
                n++;
            }
        }
        return n;
    }

    private static String read(String relativePath) {
        try {
            return Files.readString(repoRoot().resolve(relativePath), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + relativePath, e);
        }
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("repository-server/pom.xml"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("cannot locate the repository root from " + Path.of("").toAbsolutePath());
        }
        return dir;
    }
}
