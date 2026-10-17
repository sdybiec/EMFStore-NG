package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A relativized path's <b>spelling</b> never reaches a string operation — the Windows bug this repository keeps
 * rediscovering, made visible on Linux.
 *
 * <h2>Why a sweep and not another paragraph</h2>
 * {@link RepoPaths} already carries the prose: its predicates read paths by segment because
 * {@code p.toString().contains("/src/main/")} matches nothing wherever the separator is not {@code /}, and
 * {@code slashed} exists because a path's string sometimes genuinely has to meet a literal. The class note ends
 * with the rule — <em>never let a path's spelling reach a comparison</em> — and nothing checked it.
 *
 * <p>So it happened again, in a test written after that note. {@code WhichPathAResolveTakesTest} built a binary
 * name with {@code main.relativize(source).toString().replace('/', '.')}; on Windows the replace is a no-op and
 * {@code Class.forName} was handed {@code com\humanfactor\…\FaultInjectingPersistenceProvider}. The report was a
 * {@code mvn clean install} that failed {@code repository-server} and skipped the twenty modules behind it, from a
 * guard that is green on every Linux and CI run there has ever been. That is the fourth variant of one bug, and
 * three of the four were found by somebody's workstation rather than by this build.
 *
 * <p>A rule that only a careful reader applies is a rule the next test will miss. This one is decidable from the
 * source text in milliseconds, so it may as well be the build's job.
 *
 * <h2>The rule</h2>
 * In any method that calls {@code relativize(}, it is a failure to also
 * <ul>
 *   <li>call {@code replace('/', …)} — on Windows there are no forward slashes to replace, so the call is a
 *       no-op and whatever reads its result gets the platform's separator; or
 *   <li>pass a literal containing {@code /} to {@code contains}, {@code startsWith}, {@code endsWith},
 *       {@code equals}, {@code indexOf}, {@code split} or {@code matches} — the comparison that cannot match.
 * </ul>
 *
 * <p>…unless the same method normalises first: {@code RepoPaths.slashed(…)}, {@code replace('\\', '/')} or
 * {@code replace(File.separatorChar, '/')}. Those are the three spellings in the tree today, and each makes the
 * platform's separator stop mattering, which is the whole of what is being asked for. Six methods in the tree
 * relativize and then read the string; five normalise and pass, and the sixth was the bug.
 *
 * <h2>What it reads, and what it deliberately does not</h2>
 * <p><b>Comments are stripped first</b>, and not as a nicety: the fix in {@code WhichPathAResolveTakesTest} quotes
 * the defect verbatim in its javadoc so the next reader can recognise the shape, and a detector that read comments
 * would fail the file for explaining itself. The stripper is a real scanner over string and char literals rather
 * than a {@code //} search, because {@code "http://host"} would otherwise swallow the rest of its line — which
 * errs toward a quieter sweep, exactly the direction a guard must not drift in silently.
 *
 * <p>The trigger is {@code relativize(} alone. {@code toAbsolutePath()} was measured rather than argued: adding it
 * widens the sweep to one further method and that method is a false positive — {@code FileArchiveSinkTest} checks
 * a path-traversal rejection and {@code "../escape"} is the literal under test, not a comparison against the
 * filesystem. One hand-written exemption to catch nothing is a worse trade than a stated limit, so the limit is
 * stated: a path built by {@code resolve} or taken absolute and then matched against a literal is not seen here.
 * {@link RepoPaths}'s segment predicates are how that shape is meant to be written, and
 * {@link SourceIsTextTest#noTextFileContainsARawControlByte()} and its neighbours now carry population floors so
 * the other direction of the bug — a walk that silently finds nothing and passes — is loud too.
 *
 * <p><b>No falsification-manifest row.</b> A row earns its place by recording an injection somebody watched fail,
 * and this sweep carries its own: {@link #theSweepSeesTheBugItWasWrittenFor()} runs the detector over the defect
 * as it was written, the two correct spellings of the same method, and a comment quoting the defect. An injection
 * against the tree would be testing the same three lines through a slower path.
 */
class NoPathSpellingReachesALiteralTest {

    /** Directory names holding build output or vendored code rather than sources — names, not path fragments. */
    private static final Set<String> NOT_SOURCE =
            Set.of("target", "node_modules", "dist", "installers", ".git", "build", "third-party");

    /**
     * The one file the sweep does not read: this one.
     *
     * <p>Its text blocks hold the defect as it was written, on purpose, so that the self-test below can watch the
     * detector catch it. Scanning them would make the specimen a violation. The exemption is a file
     * name rather than a path so a move does not quietly re-arm it, and it is the only one — see the class note on
     * why {@code FileArchiveSinkTest} was left out of the trigger instead of exempted here.
     */
    private static final String OWN_SPECIMENS = "NoPathSpellingReachesALiteralTest.java";

    /** The call that hands a method a relative path, and so the question of how it is spelled. */
    private static final String TRIGGER = "relativize(";

    /** Replacing a forward slash in a string the platform may not have spelled with one. */
    private static final Pattern REPLACES_A_FORWARD_SLASH = Pattern.compile("replace\\(\\s*(?:'/'|\"/\")");

    /** A literal containing {@code /} meeting a string comparison. */
    private static final Pattern COMPARES_A_SLASHED_LITERAL = Pattern.compile(
            "\\.(?:contains|startsWith|endsWith|equals|indexOf|split|matches)\\(\\s*\"[^\"\\n]*/[^\"\\n]*\"");

    /** The spellings that make the separator stop mattering. Any one of them clears the method. */
    private static final List<Pattern> NORMALISERS = List.of(
            Pattern.compile("slashed\\("),
            Pattern.compile("replace\\(\\s*'\\\\\\\\'\\s*,\\s*'/'\\s*\\)"),
            Pattern.compile("replace\\(\\s*\"\\\\\\\\\"\\s*,\\s*\"/\"\\s*\\)"),
            Pattern.compile("separatorChar\\s*,\\s*'/'"));

    /**
     * Methods that relativize, in files this sweep must actually have read.
     *
     * <p>Both floors matter, and for the reason {@link RepoPaths} gives: a scan that finds nothing passes. The
     * second is the one that would catch a broken walk, since the file count can be healthy while the trigger
     * never matches.
     */
    private static final int FEWEST_FILES_EXPECTED = 500;

    private static final int FEWEST_RELATIVIZING_METHODS_EXPECTED = 10;

    @Test void noMethodReadsARelativizedPathAsAString() {
        List<String> offenders = new ArrayList<>();
        int files = 0;
        int relativizing = 0;
        for (Path file : javaSources()) {
            files++;
            String source = withoutComments(read(file));
            relativizing += methodsThatRelativize(source).size();
            for (String offence : offencesIn(source)) {
                offenders.add(RepoPaths.slashed(repoRoot().relativize(file)) + offence);
            }
        }

        assertTrue(files > FEWEST_FILES_EXPECTED, "expected to find the source tree, read " + files + " files");
        assertTrue(relativizing > FEWEST_RELATIVIZING_METHODS_EXPECTED,
                "found " + relativizing + " methods calling " + TRIGGER + " — the detector is looking at nothing, "
                        + "so re-point it before trusting the result above");

        assertTrue(offenders.isEmpty(),
                offenders.size() + " method(s) read a relativized path's spelling. On Windows that string is "
                        + "separated by '\\', so replace('/', …) does nothing and a comparison against a '/' "
                        + "literal never matches — the guard then passes over an empty result, or hands a "
                        + "backslashed name to something that needs dots. Walk the path's segments, or put it "
                        + "through RepoPaths.slashed first:\n  " + String.join("\n  ", offenders));
    }

    /**
     * The sweep against the defect it was written for, the two correct spellings of the same method, and the
     * javadoc that quotes the defect.
     *
     * <p>Without the last case this test would have failed the file carrying its own fix.
     */
    @Test void theSweepSeesTheBugItWasWrittenFor() {
        String asItWasWritten = """
                class X {
                    private String fullyQualified(Path source) {
                        String relative = main.relativize(source).toString();
                        return relative.substring(0, relative.length() - 5).replace('/', '.');
                    }
                }
                """;
        assertEquals(1, offencesIn(withoutComments(asItWasWritten)).size(),
                "the detector does not see the defect this sweep exists for");

        String bySegment = """
                class X {
                    private String fullyQualified(Path source) {
                        StringBuilder name = new StringBuilder();
                        for (Path segment : main.relativize(source)) {
                            name.append(name.length() > 0 ? "." : "").append(segment);
                        }
                        return name.toString();
                    }
                }
                """;
        assertEquals(List.of(), offencesIn(withoutComments(bySegment)), "walking the segments is the correct fix");

        String normalisedFirst = """
                class X {
                    private String typeNameOf(Path repo, Path file) {
                        String slashed = RepoPaths.slashed(repo.relativize(file));
                        return slashed.substring(slashed.indexOf("src/main/java/")).replace('/', '.');
                    }
                }
                """;
        assertEquals(List.of(), offencesIn(withoutComments(normalisedFirst)),
                "normalising first is the other correct fix, and it is how the tree already does this");

        String onlyInAComment = """
                class X {
                    /** This read relativize(source).toString().replace('/', '.'), which is a no-op on Windows. */
                    private String fullyQualified(Path source) {
                        return nameOf(main.relativize(source));
                    }
                }
                """;
        assertEquals(List.of(), offencesIn(withoutComments(onlyInAComment)),
                "a comment describing the defect is documentation, not the defect");
    }

    /**
     * A clean method does not cover for the one after it.
     *
     * <p>The skip that stops one method being reported twice was bounded by {@code call + body.length()}, which
     * is past the body's end by however far into the body the call sat — so a method that relativized safely
     * could hide the next one entirely. The detector under-reports when it is wrong, which is the direction that
     * looks like success.
     */
    @Test void aNormalisedMethodDoesNotCoverForTheOneAfterIt() {
        String twoMethods = """
                class X {
                    String safe(Path repo, Path file) {
                        String name = file.getFileName().toString();
                        if (name.isEmpty()) {
                            return "";
                        }
                        if (name.startsWith("package-info")) {
                            return "";
                        }
                        String slashed = RepoPaths.slashed(repo.relativize(file));
                        return slashed.startsWith("src/main/") ? slashed : "";
                    }

                    String unsafe(Path repo, Path file) {
                        return repo.relativize(file).toString().replace('/', '.');
                    }
                }
                """;
        assertEquals(1, offencesIn(withoutComments(twoMethods)).size(),
                "the second method is a separate answer and has to be read as one");
        assertEquals(2, methodsThatRelativize(withoutComments(twoMethods)).size(),
                "both methods relativize, and the clean one's body is long enough that an overshooting skip "
                        + "reaches past the other — which is what made this worth a case rather than a comment");
    }

    /** That the comment stripper keeps line numbers and does not mistake a URL for a comment. */
    @Test void strippingCommentsKeepsThePositionsAndTheLiterals() {
        String source = """
                class X {
                    // relativize(a).toString().replace('/', '.')
                    String url = "http://host/path";
                    /* relativize */
                }
                """;
        String stripped = withoutComments(source);
        assertEquals(source.length(), stripped.length(), "the stripper must preserve offsets, so lines stay true");
        assertTrue(stripped.contains("\"http://host/path\""), "a // inside a literal is not a comment");
        assertTrue(!stripped.contains(TRIGGER), "neither comment survived");
    }

    // ---- the detector -------------------------------------------------------------------------------------------

    /** Each offence in {@code source}, already comment-free, as {@code ":<line>  <what>"}. */
    private static List<String> offencesIn(String source) {
        List<String> offences = new ArrayList<>();
        for (int start : methodsThatRelativize(source)) {
            String body = enclosingBlockOf(source, start).textIn(source);
            if (NORMALISERS.stream().anyMatch(n -> n.matcher(body).find())) {
                continue;
            }
            Matcher replaces = REPLACES_A_FORWARD_SLASH.matcher(body);
            if (replaces.find()) {
                offences.add(":" + lineOf(source, start) + "  relativizes and then calls "
                        + body.substring(replaces.start(), Math.min(body.length(), replaces.end() + 8)).trim());
                continue;
            }
            Matcher compares = COMPARES_A_SLASHED_LITERAL.matcher(body);
            if (compares.find()) {
                offences.add(":" + lineOf(source, start) + "  relativizes and then matches "
                        + compares.group().trim());
            }
        }
        return offences;
    }

    /**
     * The offset of each {@code relativize(} call, one per enclosing block rather than per call.
     *
     * <p>The second call in a method is the same method, so reporting it twice would say the same thing twice.
     * The skip is bounded by the block's <b>own</b> end and not by {@code at + length}, which overshoots by
     * however far into the block the call sat and would then swallow the method after it.
     */
    private static List<Integer> methodsThatRelativize(String source) {
        List<Integer> starts = new ArrayList<>();
        int reported = -1;
        for (int at = source.indexOf(TRIGGER); at >= 0; at = source.indexOf(TRIGGER, at + 1)) {
            if (at <= reported) {
                continue;
            }
            starts.add(at);
            reported = enclosingBlockOf(source, at).end();
        }
        return starts;
    }

    /** A braced region of the source, and the text in it. */
    private record Block(int start, int end) {

        String textIn(String source) {
            return source.substring(start, Math.min(source.length(), end + 1));
        }
    }

    /**
     * The innermost braced block containing {@code at} — a method body, or a lambda inside one.
     *
     * <p>Either is the right unit: what matters is that the normaliser and the read be in the same place, and a
     * lambda that relativizes and compares is the same bug written smaller.
     */
    private static Block enclosingBlockOf(String source, int at) {
        int depth = 0;
        int open = at;
        while (open > 0) {
            char c = source.charAt(open);
            if (c == '}') {
                depth++;
            } else if (c == '{') {
                if (depth == 0) {
                    break;
                }
                depth--;
            }
            open--;
        }
        depth = 0;
        for (int close = open; close < source.length(); close++) {
            char c = source.charAt(close);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return new Block(open, close);
            }
        }
        return new Block(open, source.length() - 1);
    }

    /**
     * {@code source} with every comment replaced by spaces, keeping its length and its newlines.
     *
     * <p>A scanner rather than a search for {@code //}, so a literal holding {@code http://} is left alone and
     * nothing after it is quietly dropped from the sweep.
     */
    private static String withoutComments(String source) {
        char[] out = source.toCharArray();
        for (int i = 0; i < out.length; i++) {
            char c = out[i];
            if (c == '"' || c == '\'') {
                i = endOfLiteral(out, i);
            } else if (c == '/' && i + 1 < out.length && out[i + 1] == '/') {
                while (i < out.length && out[i] != '\n') {
                    out[i++] = ' ';
                }
            } else if (c == '/' && i + 1 < out.length && out[i + 1] == '*') {
                int end = source.indexOf("*/", i + 2);
                int last = end < 0 ? out.length - 1 : end + 1;
                for (; i <= last; i++) {
                    if (out[i] != '\n') {
                        out[i] = ' ';
                    }
                }
                i--;
            }
        }
        return new String(out);
    }

    /** The index of the quote closing the literal that opens at {@code open}, or the last index if unterminated. */
    private static int endOfLiteral(char[] source, int open) {
        char quote = source[open];
        // A text block: its content ends at the next """, and a lone " inside it opens nothing.
        if (quote == '"' && open + 2 < source.length && source[open + 1] == '"' && source[open + 2] == '"') {
            for (int i = open + 3; i + 2 < source.length; i++) {
                if (source[i] == '"' && source[i + 1] == '"' && source[i + 2] == '"') {
                    return i + 2;
                }
            }
            return source.length - 1;
        }
        for (int i = open + 1; i < source.length; i++) {
            if (source[i] == '\\') {
                i++;
            } else if (source[i] == quote || source[i] == '\n') {
                return i;
            }
        }
        return source.length - 1;
    }

    private static int lineOf(String source, int at) {
        return (int) source.substring(0, at).chars().filter(c -> c == '\n').count() + 1;
    }

    // ---- the filesystem -----------------------------------------------------------------------------------------

    private static List<Path> javaSources() {
        List<Path> files = new ArrayList<>();
        Path root = repoRoot();
        try (Stream<Path> tree = Files.walk(root)) {
            tree.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".java"))
                    .filter(p -> !p.getFileName().toString().equals(OWN_SPECIMENS))
                    // Relativized first: an absolute path would exclude the whole checkout whenever it happens to
                    // sit under a directory named "build" or "target".
                    .filter(p -> {
                        Path relative = root.relativize(p);
                        return NOT_SOURCE.stream().noneMatch(name -> RepoPaths.hasSegment(relative, name));
                    })
                    .sorted()
                    .forEach(files::add);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot walk the repository", e);
        }
        return files;
    }

    private static Path repoRoot() {
        try {
            // …/repository-integration-tests/target/test-classes → the repo root is three parents up.
            Path testClasses = Path.of(
                    NoPathSpellingReachesALiteralTest.class.getProtectionDomain().getCodeSource()
                            .getLocation().toURI());
            return testClasses.getParent().getParent().getParent();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException("cannot locate the test-classes directory", e);
        }
    }

    private static String read(Path file) {
        try {
            // Decoded with replacement rather than readString, which throws on a malformed byte: a sweep must not
            // be stoppable by one file's encoding.
            return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file, e);
        }
    }
}
