package com.humanfactor.emf.repository.build;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Fails the build when a class declares tests that its runner will never execute.
 *
 * <p><b>Why this exists.</b> Both of this repository's Java test runners select classes <i>by file name</i>. A
 * class named outside the pattern is compiled, is never executed, and reports nothing — the build stays green and
 * the checks inside it are simply absent, with no warning, because from the runner's side nothing happened.
 *
 * <p>Two classes were in that state when this was written, and they were not incidental. Both
 * {@code MergeParityFixtures} and {@code HarvestParityFixtures} carried a {@code fixturesMatchCommittedGoldens}
 * check — the guard that the committed merge-parity goldens still match what the Java {@code Merger} produces.
 * Everything downstream leans on those goldens: five separate JavaScript parity runners prove the transpiled
 * engine agrees with them, and that argument holds only while the goldens still describe the Java engine. Nothing
 * verified that they did. Had the Java merge behaviour drifted, every JS runner would have kept passing against a
 * stale snapshot, and the parity claim would have been vacuous in precisely the direction it defends. (The goldens
 * turned out to be current — which was luck, not enforcement, and that distinction is the point of this class.)
 *
 * <p><b>Two runners, two patterns, read from the build rather than assumed.</b> Plain Surefire, which runs the
 * {@code src/test/java} trees, defaults to {@code Test*} / {@code *Test} / {@code *Tests} / {@code *TestCase}. The
 * Tycho bundles under {@code repository-rcp} use the OSGi layout — sources in {@code src/}, not
 * {@code src/test/java} — and each configures {@code tycho-surefire-plugin} with its own, narrower
 * {@code <includes>}. Those are parsed out of each bundle's {@code pom.xml} here instead of being hardcoded: a
 * guard that carried its own copy of the include list would drift from the build it is checking, which is this
 * same failure one level up.
 *
 * <p>Abstract classes are exempt: a shared contract base legitimately declares tests that run through its named
 * subclasses, a pattern this repository uses deliberately.
 */
class EveryTestClassIsRunTest {

    /** Surefire's default {@code includes}, as file-name patterns, for the {@code src/test/java} trees. */
    private static final List<String> SUREFIRE_DEFAULTS = List.of("Test*", "*Test", "*Tests", "*TestCase");

    /** tycho-surefire's defaults, used only for a {@code .tests} bundle that configures no includes of its own. */
    private static final List<String> TYCHO_DEFAULTS = List.of("Test*", "*Test", "*TestCase");

    /**
     * A test annotation, anywhere a real one can appear — at the start of a line, or inline as in
     * {@code class X { @Test void y() {} }}. An earlier draft anchored this to the start of a line, which is how
     * every test in this repository happens to be formatted; that made the check quietly unable to see a class
     * written any other way, which is the wrong failure for a class whose whole subject is silent absence.
     * Comments are stripped before matching, so a javadoc mentioning the annotation is not mistaken for one.
     */
    private static final Pattern DECLARES_TEST =
        Pattern.compile("(^|[\\s{])@(Test|ParameterizedTest|RepeatedTest|TestFactory)\\b", Pattern.MULTILINE);

    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);

    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");

    private static final Pattern IS_ABSTRACT =
        Pattern.compile("^\\s*(public\\s+)?abstract\\s+class\\b", Pattern.MULTILINE);

    /** {@code <include>} entries in a pom, e.g. {@code **}{@code /*Test.java}. */
    private static final Pattern POM_INCLUDE = Pattern.compile("<include>\\s*([^<]+?)\\s*</include>");

    /**
     * Build output to skip. Deliberately only what this repository actually generates: {@code target} for Maven,
     * {@code node_modules} for npm, and {@code .git}. It is tempting to add the usual {@code build} and
     * {@code dist} — and the first draft of this class did, which silently pruned
     * {@code .../emf/repository/build/}, the package this very class lives in, so it could not see its own
     * neighbours. A prune list is an exclude list, and an exclude list is the same hazard this class exists to
     * catch; it stays as small as the facts require.
     */
    private static final Set<String> PRUNED = Set.of("node_modules", "target", ".git");

    @Test
    void noTestClassIsInvisibleToItsRunner() throws IOException {
        /*
         * Anti-vacuity floor, for the same reason as the seam canary: "no class is invisible to its runner" is
         * trivially true when no classes were discovered. Proven by adding "src" to PRUNED — the walk then found
         * nothing and this class passed 1/1, while claiming to have audited every test in the repository.
         *
         * This one matters more than most: it is the guard that catches tests the build never runs. A vacuous
         * version of it is a guard against unrun tests that is itself, in effect, not running.
         */
        int discovered = javaFilesUnder(repoRoot(), path -> path.contains("/src/test/")).size();
        assertTrue(discovered >= 400,
            "only " + discovered + " test sources discovered (expected at least 400) — the walk or its prune list "
                + "has stopped seeing the tree, and every assertion in this class is vacuous over an empty scan");

        List<String> orphans = new ArrayList<>();
        orphans.addAll(orphansUnderSurefire());
        orphans.addAll(orphansUnderTycho());
        assertTrue(orphans.isEmpty(),
            "these classes declare tests their runner will never execute, because their names do not match its "
                + "includes — rename them, or make them abstract if they are contract bases:\n  "
                + String.join("\n  ", orphans));
    }

    /** The {@code src/test/java} trees, held to Surefire's default includes. */
    private List<String> orphansUnderSurefire() throws IOException {
        List<String> orphans = new ArrayList<>();
        for (Path file : javaFilesUnder(repoRoot(), p -> p.contains("/src/test/java/"))) {
            check(file, SUREFIRE_DEFAULTS, orphans);
        }
        return orphans;
    }

    /**
     * The Tycho test bundles, each held to the includes its own {@code pom.xml} configures. A bundle directory is
     * recognised by the {@code .tests} suffix Eclipse convention gives it, which is also how this repository names
     * them; each keeps its sources directly under {@code src/}.
     */
    private List<String> orphansUnderTycho() throws IOException {
        List<String> orphans = new ArrayList<>();
        Path rcp = repoRoot().resolve("repository-rcp");
        if (!Files.isDirectory(rcp)) {
            return orphans;
        }
        try (var bundles = Files.list(rcp)) {
            for (Path bundle : bundles.filter(Files::isDirectory).sorted().toList()) {
                if (!bundle.getFileName().toString().endsWith(".tests")) {
                    continue;
                }
                Path src = bundle.resolve("src");
                if (!Files.isDirectory(src)) {
                    continue;
                }
                List<String> includes = includesConfiguredIn(bundle.resolve("pom.xml"));
                for (Path file : javaFilesUnder(src, p -> true)) {
                    check(file, includes, orphans);
                }
            }
        }
        return orphans;
    }

    /**
     * The class-name patterns a bundle's {@code pom.xml} configures, reduced from Ant globs
     * ({@code **}{@code /*Test.java}) to bare file-name patterns ({@code *Test}). Falls back to tycho-surefire's
     * own defaults when the pom configures none.
     */
    private static List<String> includesConfiguredIn(Path pom) throws IOException {
        if (!Files.isRegularFile(pom)) {
            return TYCHO_DEFAULTS;
        }
        List<String> found = new ArrayList<>();
        Matcher m = POM_INCLUDE.matcher(Files.readString(pom));
        while (m.find()) {
            String glob = m.group(1);
            String name = glob.substring(glob.lastIndexOf('/') + 1).replaceFirst("\\.(java|class)$", "");
            found.add(name);
        }
        return found.isEmpty() ? TYCHO_DEFAULTS : List.copyOf(new LinkedHashSet<>(found));
    }

    private void check(Path file, List<String> includes, List<String> orphans) throws IOException {
        String source = withoutComments(Files.readString(file));
        if (!DECLARES_TEST.matcher(source).find() || IS_ABSTRACT.matcher(source).find()) {
            return;
        }
        String name = file.getFileName().toString().replaceFirst("\\.java$", "");
        if (includes.stream().noneMatch(pattern -> matches(name, pattern))) {
            orphans.add(name + "  (" + repoRoot().relativize(file) + ")  — includes here are " + includes);
        }
    }

    /** Strips comments, so prose about an annotation is never read as the annotation. */
    private static String withoutComments(String source) {
        return LINE_COMMENT.matcher(BLOCK_COMMENT.matcher(source).replaceAll(" ")).replaceAll(" ");
    }

    /** Ant-style {@code *} matching against a bare class name. */
    private static boolean matches(String name, String pattern) {
        StringBuilder regex = new StringBuilder("^");
        for (char c : pattern.toCharArray()) {
            regex.append(c == '*' ? ".*" : Pattern.quote(String.valueOf(c)));
        }
        return name.matches(regex.append("$").toString());
    }

    /** Every {@code .java} file under {@code root} whose path satisfies {@code where}, pruning build output. */
    private static List<Path> javaFilesUnder(Path root, java.util.function.Predicate<String> where)
        throws IOException {
        List<Path> found = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                return PRUNED.contains(dir.getFileName().toString())
                    ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                String path = file.toString().replace('\\', '/');
                if (path.endsWith(".java") && where.test(path)) {
                    found.add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        found.sort(null);
        return found;
    }

    /**
     * The repository root, found by walking up from the module's working directory until a known top-level
     * directory appears. The parity fixture tests locate the golden corpus the same way.
     */
    private static Path repoRoot() {
        Path p = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (p != null && !Files.isDirectory(p.resolve("vellum-client-web"))) {
            p = p.getParent();
        }
        if (p == null) {
            throw new UncheckedIOException(new IOException(
                "could not locate the repository root above " + System.getProperty("user.dir")));
        }
        return p;
    }
}
