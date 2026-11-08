package com.humanfactor.emf.repository.it.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * No test in this tree asserts something that is true of every possible run.
 *
 * <h2>Why this exists, and what it is the mechanical form of</h2>
 * This repository argues against vacuous assertions everywhere — eight test classes say "would pass vacuously"
 * in prose, and {@code DisplayThreadTransportCallsTest} carries a positive control for exactly that reason. All
 * of it was by hand. In one session the same author wrote
 * {@code assertTrue(x.isEmpty() || !x.isEmpty())} <b>twice</b>, in the same file, and caught both by
 * re-reading — which is luck rather than a process. The second time was after writing a ledger entry whose own
 * conclusion was that *what saves you is mechanical, not remembered*.
 *
 * <p>So this is that conclusion applied to itself. It is a source scan, not a style rule: it refuses only
 * shapes that are true under every input, where the assertion cannot fail and therefore proves nothing.
 *
 * <h2>What it refuses, and what it deliberately does not</h2>
 * Three shapes, chosen because none has a legitimate use:
 * <ul>
 *   <li>{@code assertTrue(true)} and {@code assertFalse(false)} — a no-op wearing an assertion's name. The one
 *       instance in the tree when this was written was a filler inside a deliberately-empty
 *       try-with-resources block, with the real assertion after it: harmless, and still a line that reads as a
 *       check and is not one.</li>
 *   <li>{@code assertTrue(A || !A)} — the law of excluded middle, which holds whatever {@code A} does.</li>
 *   <li>{@code assertFalse(A && !A)} — the same thing inverted.</li>
 * </ul>
 *
 * <p><b>{@code assertEquals(e, e)} is NOT covered, and that is a choice rather than an oversight.</b> Textually
 * identical arguments are usually vacuous, but asserting reflexivity is a real thing a test of {@code equals}
 * does, and a guard that cannot tell them apart would either need an acknowledgement list — which this project
 * avoids — or would train people to work around it. Named here so a reader knows the boundary was drawn, not
 * missed.
 *
 * <h2>Why the recogniser is separate from the walk</h2>
 * Because a clean tree makes the scan assert over an empty set, which is the very failure this class is about.
 * {@link #tautologiesIn} is fed synthetic source by {@link #theRecogniserFindsEveryShapeItClaimsTo}, so the
 * empty result from the real walk means "none present" rather than "nothing looked". The third case puts a floor
 * under the walk itself, for the same reason {@code DisplayThreadTransportCallsTest} does: a scan that found no
 * files reports a clean tree just as confidently.
 *
 * <h2>It scans itself, which is why the literal-blanking is load-bearing</h2>
 * This file lives under {@code src/test/java}, so the walk reads it like any other — and it contains six
 * tautologies on purpose. They are invisible to the scan only because they sit inside a text block, and
 * {@link #blankCommentsAndLiterals} blanks those. That is not a trick: it is the same reason an assertion
 * <em>message</em> is allowed to contain {@code ||}. Anyone moving the planted fixture out of a literal and into
 * real code will find this class failing on itself, which is the correct outcome and worth knowing before it is
 * mistaken for a bug.
 */
class NoTestAssertsATautologyTest {

    /** A tree this small is not this repository; the walk is looking in the wrong place. */
    private static final int FEWEST_PLAUSIBLE_TEST_FILES = 300;

    @Test
    void noTestInThisTreeAssertsATautology() throws IOException {
        List<String> found = new ArrayList<>();
        for (Path file : testSources()) {
            found.addAll(tautologiesIn(repoRoot().relativize(file).toString(), Files.readString(file)));
        }

        assertEquals(List.of(), found,
                "these assertions are true under every possible input, so they cannot fail and prove nothing. "
                        + "An assertion that cannot fail is worse than no assertion: it occupies the place where "
                        + "a reader expects a check and reports success for every run, including the runs that "
                        + "should have been red. Replace each with the claim it was standing in for, or delete "
                        + "it — a deliberately-empty block is legal Java and needs no filler.");
    }

    /**
     * The positive control: every shape this class claims to refuse, planted and found.
     *
     * <p>Without this, the case above is one regex away from being permanently green. The planted source also
     * records the two spellings that cost something real — the one written twice this session is the second —
     * and the forms that must <b>not</b> match, so a tightening of the recogniser that starts matching ordinary
     * assertions fails here rather than in somebody's unrelated build.
     */
    @Test
    void theRecogniserFindsEveryShapeItClaimsTo() {
        String planted = """
                class Planted {
                    void cases() {
                        assertTrue(true);
                        assertFalse(false);
                        assertTrue(pending.isEmpty() || !pending.isEmpty(), "the one written twice");
                        assertTrue(!ready || ready);
                        assertFalse(ready && !ready);
                        assertTrue(
                                gateway.pendingCanonized().isEmpty()
                                        || !gateway.pendingCanonized().isEmpty(),
                                "spread over lines, which is how it was actually written");
                    }
                }
                """;
        assertEquals(6, tautologiesIn("Planted.java", planted).size(),
                "the recogniser missed a shape this class promises to catch: "
                        + tautologiesIn("Planted.java", planted));

        String innocent = """
                class Innocent {
                    void cases() {
                        assertTrue(ready);
                        assertFalse(ready);
                        assertTrue(a.isEmpty() || b.isEmpty());
                        assertTrue(ready || !other);
                        assertFalse(ready && !other);
                        assertTrue(ready, "a message mentioning || and !ready and true");
                        assertEquals(expected, expected); // deliberately not covered -- see the class note
                        // assertTrue(x || !x) in a comment is not code
                    }
                }
                """;
        assertEquals(List.of(), tautologiesIn("Innocent.java", innocent),
                "the recogniser matched an assertion that can fail. Over-matching is the worse direction here: "
                        + "it would make this guard something people route around rather than obey.");
    }

    @Test
    void theWalkFoundEnoughFilesForAnEmptyResultToMeanAnything() throws IOException {
        List<Path> files = testSources();
        assertTrue(files.size() >= FEWEST_PLAUSIBLE_TEST_FILES,
                "the walk found only " + files.size() + " test source files, under the floor of "
                        + FEWEST_PLAUSIBLE_TEST_FILES + ". A scan that found nothing reports a clean tree with "
                        + "exactly the confidence of one that found everything, so the floor is the difference "
                        + "between a result and a shrug. Either the layout moved or this ran outside the repo.");
    }

    // -------------------------------------------------------------------------------------------------------------

    /**
     * Every tautological assertion in {@code source}, each as {@code label:line: text}.
     *
     * <p>Comments and string literals are blanked first, because an assertion <em>message</em> is free to
     * contain {@code ||} and {@code !} and the word {@code true} — the {@code Innocent} fixture above has one
     * that does, and an earlier version of this method reported it.
     */
    static List<String> tautologiesIn(String label, String source) {
        String code = blankCommentsAndLiterals(source);
        List<String> found = new ArrayList<>();
        for (String method : List.of("assertTrue", "assertFalse")) {
            int from = 0;
            while (true) {
                int at = code.indexOf(method + "(", from);
                if (at < 0) {
                    break;
                }
                int open = at + method.length();
                int close = matchingParen(code, open);
                from = close < 0 ? open + 1 : close + 1;
                if (close < 0) {
                    continue;
                }
                boolean positive = method.equals("assertTrue");
                for (String argument : topLevelArguments(code.substring(open + 1, close))) {
                    if (isTautology(argument, positive)) {
                        int line = 1 + (int) code.substring(0, at).chars().filter(c -> c == '\n').count();
                        found.add(label + ":" + line + ": " + method + "(" + squash(argument) + ")");
                        break;
                    }
                }
            }
        }
        return found;
    }

    /** True when {@code argument} holds under every input, for an {@code assertTrue} / {@code assertFalse}. */
    private static boolean isTautology(String argument, boolean positive) {
        String text = strip(argument);
        if (text.equals(positive ? "true" : "false")) {
            return true;
        }
        // A || !A for assertTrue; A && !A for assertFalse. Split on the TOP-LEVEL operator only, so that a
        // nested one inside a call's arguments cannot be mistaken for the join.
        String operator = positive ? "||" : "&&";
        int at = topLevelOperator(text, operator);
        if (at < 0) {
            return false;
        }
        String left = strip(text.substring(0, at));
        String right = strip(text.substring(at + 2));
        return negates(left, right) || negates(right, left);
    }

    /** True when {@code negated} is exactly {@code plain} with a {@code !} in front of it. */
    private static boolean negates(String plain, String negated) {
        if (!negated.startsWith("!")) {
            return false;
        }
        return strip(negated.substring(1)).equals(plain) && !plain.isEmpty();
    }

    /** Trim, collapse whitespace, and drop one layer of redundant surrounding parentheses, repeatedly. */
    private static String strip(String text) {
        String result = squash(text);
        while (result.startsWith("(") && matchingParen(result, 0) == result.length() - 1) {
            result = squash(result.substring(1, result.length() - 1));
        }
        return result;
    }

    private static String squash(String text) {
        return text.replaceAll("\\s+", " ").trim();
    }

    /** The index of {@code operator} at nesting depth zero, or {@code -1}. */
    private static int topLevelOperator(String text, String operator) {
        int depth = 0;
        for (int i = 0; i + 1 < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(' || c == '[') {
                depth++;
            } else if (c == ')' || c == ']') {
                depth--;
            } else if (depth == 0 && text.startsWith(operator, i)) {
                return i;
            }
        }
        return -1;
    }

    /** Split an argument list on top-level commas. */
    private static List<String> topLevelArguments(String arguments) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < arguments.length(); i++) {
            char c = arguments.charAt(i);
            if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                depth--;
            } else if (c == ',' && depth == 0) {
                parts.add(arguments.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(arguments.substring(start));
        return parts;
    }

    /** The index of the {@code )} matching the {@code (} at {@code open}, or {@code -1}. */
    private static int matchingParen(String text, int open) {
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Replace the contents of comments and string/char literals with spaces, keeping every newline so reported
     * line numbers stay true.
     */
    private static String blankCommentsAndLiterals(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (source.startsWith("//", i)) {
                while (i < source.length() && source.charAt(i) != '\n') {
                    out.append(' ');
                    i++;
                }
            } else if (source.startsWith("/*", i)) {
                while (i < source.length() && !source.startsWith("*/", i)) {
                    out.append(source.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                for (int k = 0; k < 2 && i < source.length(); k++, i++) {
                    out.append(' ');
                }
            } else if (source.startsWith("\"\"\"", i)) {
                out.append("   ");
                i += 3;
                while (i < source.length() && !source.startsWith("\"\"\"", i)) {
                    out.append(source.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                for (int k = 0; k < 3 && i < source.length(); k++, i++) {
                    out.append(' ');
                }
            } else if (c == '"' || c == '\'') {
                out.append(' ');
                i++;
                while (i < source.length() && source.charAt(i) != c) {
                    if (source.charAt(i) == '\\') {
                        out.append(' ');
                        i++;
                    }
                    if (i < source.length()) {
                        out.append(source.charAt(i) == '\n' ? '\n' : ' ');
                        i++;
                    }
                }
                if (i < source.length()) {
                    out.append(' ');
                    i++;
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    /**
     * Every Java test source in the tree.
     *
     * <p>Derived from the layout rather than listed: Maven's {@code src/test/java} wherever it appears, plus the
     * Tycho test bundles, whose sources live in {@code src} because an OSGi test plugin has no main source set.
     * A new module or test bundle is therefore covered by existing.
     */
    private static List<Path> testSources() throws IOException {
        List<Path> roots = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(repoRoot(), 4)) {
            walk.filter(Files::isDirectory).forEach(dir -> {
                if (dir.endsWith(Path.of("src", "test", "java"))) {
                    roots.add(dir);
                } else if (dir.getFileName().toString().equals("src")
                        && dir.getParent() != null
                        && dir.getParent().getFileName().toString().contains(".tests")) {
                    roots.add(dir);
                }
            });
        }
        List<Path> files = new ArrayList<>();
        for (Path root : roots) {
            try (Stream<Path> walk = Files.walk(root)) {
                walk.filter(path -> path.toString().endsWith(".java")).forEach(files::add);
            }
        }
        return files;
    }

    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        return here.getFileName().toString().equals("repository-integration-tests") ? here.getParent() : here;
    }
}
