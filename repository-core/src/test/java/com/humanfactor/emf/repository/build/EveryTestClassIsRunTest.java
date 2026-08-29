package com.humanfactor.emf.repository.build;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Fails the build when a class declares {@code @Test} methods that Surefire will never run.
 *
 * <p><b>Why this exists.</b> Surefire selects test classes <i>by file name</i> — its default includes are
 * {@code Test*}, {@code *Test}, {@code *Tests} and {@code *TestCase}. A class named anything else is compiled,
 * is never executed, and reports nothing: the build stays green and the checks inside it are simply absent. There
 * is no warning, because from Surefire's side nothing happened.
 *
 * <p>Two classes were in exactly that state when this was written, and they were not incidental. Both
 * {@code MergeParityFixtures} and {@code HarvestParityFixtures} carried a
 * {@code fixturesMatchCommittedGoldens} check — the guard that the committed merge-parity goldens still match what
 * the Java {@code Merger} produces. Everything downstream leans on those goldens: five separate JavaScript parity
 * runners prove the transpiled engine agrees with them, and that argument is only worth anything if the goldens
 * still describe the Java engine. Nothing verified that they did. Had the Java merge behaviour drifted, every JS
 * runner would have kept passing against a stale snapshot, and the parity claim would have been vacuous in
 * precisely the direction it is meant to defend. (The goldens turned out to be current — which was luck, not
 * enforcement, and the distinction is the whole point of this class.)
 *
 * <p><b>Why a test rather than a lint or a convention.</b> Renaming those two classes fixed those two classes. It
 * did nothing about the next one, and the failure is silent by construction, so the next one would be found the
 * same way — by accident, later, or never. A check that can be pointed at nothing needs a check that it is pointed
 * at something.
 *
 * <p>Abstract classes are exempt: a shared contract base legitimately declares {@code @Test} methods that run
 * through its named subclasses, which is a pattern this repository uses deliberately.
 */
class EveryTestClassIsRunTest {

    /** Surefire's default {@code includes}, as file-name patterns. */
    private static final Pattern SUREFIRE_RUNS = Pattern.compile("^(Test.*|.*Test|.*Tests|.*TestCase)$");

    private static final Pattern DECLARES_TEST = Pattern.compile("^\\s*@(Test|ParameterizedTest|RepeatedTest|TestFactory)\\b",
        Pattern.MULTILINE);

    private static final Pattern IS_ABSTRACT = Pattern.compile("^\\s*(public\\s+)?abstract\\s+class\\b", Pattern.MULTILINE);

    @Test
    void noTestClassIsInvisibleToSurefire() throws IOException {
        List<String> orphans = new ArrayList<>();
        for (Path file : testSources()) {
            String source = Files.readString(file);
            if (!DECLARES_TEST.matcher(source).find()) {
                continue;
            }
            if (IS_ABSTRACT.matcher(source).find()) {
                continue; // a contract base; its named subclasses are what Surefire runs
            }
            String name = file.getFileName().toString().replaceFirst("\\.java$", "");
            if (!SUREFIRE_RUNS.matcher(name).matches()) {
                orphans.add(name + "  (" + repoRoot().relativize(file) + ")");
            }
        }
        assertTrue(orphans.isEmpty(),
            "these classes declare tests that Surefire will never run, because their names do not match its "
                + "includes (Test*, *Test, *Tests, *TestCase) — rename them, or make them abstract if they are "
                + "contract bases:\n  " + String.join("\n  ", orphans));
    }

    /** Every {@code .java} file under any {@code src/test/java} tree in the repository. */
    private static List<Path> testSources() throws IOException {
        Path root = repoRoot();
        try (Stream<Path> walk = Files.walk(root)) {
            return walk
                .filter(p -> p.toString().endsWith(".java"))
                .filter(p -> p.toString().replace('\\', '/').contains("/src/test/java/"))
                .filter(p -> !p.toString().contains("/target/"))
                .sorted()
                .toList();
        }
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
