package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code docs} tag names exactly the tests that read a file under {@code docs/} — checked in both directions,
 * so the set is <b>derived</b> rather than maintained.
 *
 * <h2>Why the tag exists</h2>
 * Adding a design note runs the doc guards, and the only selector that reached them was the module: 1240 tests and
 * 396 seconds of {@code repository-integration-tests}, of which 1093 tests taking 360 seconds cannot see a markdown
 * file. {@code -Dgroups=docs} is the narrow selector that was missing. The tests that read {@code docs/} are also
 * not one package — {@code it/cookbook}, {@code it/launch}, {@code config} in {@code repository-core} and
 * {@code clientkit/jsonld/rubric} all hold one — which is why a tag beats a package or a module list.
 *
 * <h2>Why it is checked in both directions</h2>
 * A tag is a list, and this repository's standing lesson about lists is that a hand-maintained one
 * <em>was wrong in both directions</em>. So: every test file that names a {@code docs/} path must carry the tag,
 * or the fast pass silently skips a guard that a doc change can break — the expensive failure, because it turns
 * a green {@code -Dgroups=docs} into a claim it cannot support. And every tagged file must still name one, or the
 * tag accretes tests that have nothing to do with documents and the fast pass drifts back toward the full module.
 * Two tests were dropped from the first tagging pass by the reverse direction: {@code RepoPathsTest}, which
 * exercises the path predicates against synthetic paths and never touches the tree, and
 * {@code StructureManipulationSpikeTest}, which only <em>cites</em> a design note from its javadoc.
 *
 * <h2>The detector, and what it deliberately over-approximates</h2>
 * A string literal containing {@code docs/}, in a line that is not a comment. It over-approximates: a
 * {@code docs/} path in an assertion message counts, and so does one in a path that is built but never read. That
 * asymmetry is on purpose — an extra tagged test costs a second in the fast pass, a missing one costs the pass its
 * meaning.
 *
 * <p>Comment lines are excluded because a citation is not a read. Half the tree's javadoc links to a design note;
 * the first detector counted those and produced 69 files, most of which have never opened a file.
 *
 * <h2>What it cannot see</h2>
 * A test that reads {@code docs/} through a helper holding the literal. The scan is textual and per-file, so the
 * caller would look clean. That hole is closed from the other side rather than guessed at:
 * {@link #noHelperHidesADocsPathFromTheScan()} fails on any test-scope file that names a {@code docs/} path
 * without declaring a test of its own, which is what such a helper is. There are none today, and the day one
 * appears is the day the tag needs a rule about it.
 *
 * <p>The other blind spot is a path <b>assembled from segments</b> — {@code repoRoot().resolve("docs")} names the
 * same directory and contains no {@code docs/}. Widening the detector to the bare literal {@code "docs"} was
 * measured rather than argued: it finds four files, and all four are false positives — {@code "docs"} is a model
 * folder in two RCP live tests, a project name in {@code EditSessionHostTest}, and a synthetic path in
 * {@code RepoPathsTest}, which tests the predicates and never touches the tree. So the wider detector would buy
 * nothing today and cost four hand-written exemptions, which is the list this tag exists to not have. The narrow
 * detector plus this paragraph is the honest trade: the scan is stated to miss that shape, and the shape does not
 * currently exist.
 */
@Tag("docs")
class DocReadingTestsAreTaggedTest {

    /** A string literal mentioning a {@code docs/} path. Deliberately loose — see the class note. */
    private static final Pattern NAMES_A_DOCS_PATH = Pattern.compile("\"[^\"\\n]*docs/");

    private static final Pattern DOCS_TAG = Pattern.compile("@Tag\\(\\s*\"docs\"\\s*\\)");

    private static final Pattern DECLARES_A_TEST = Pattern.compile("@(Test|ParameterizedTest|TestFactory)\\b");

    private static final Pattern TYPE_DECLARATION =
            Pattern.compile("(?m)^\\s*(?:(?:public|final|abstract|sealed|non-sealed|static)\\s+)*"
                    + "(?:class|interface|enum|record)\\s+\\w");

    /** Floors, so a walk that finds nothing cannot pass. Well under the counts at the time of writing. */
    private static final int FEWEST_TEST_SOURCES = 500;
    private static final int FEWEST_TEST_CLASSES = 400;
    private static final int FEWEST_DOC_READERS = 20;

    private record Source(String path, String code, boolean declaresATest, boolean tagged) {
    }

    @Test
    void theScanFoundTheTestTreeBeforeAssertingAnythingAboutIt() {
        List<Source> sources = testSources();
        assertTrue(sources.size() >= FEWEST_TEST_SOURCES,
                "found only " + sources.size() + " test-scope .java files; the walk did not reach the tree");
        long withTests = sources.stream().filter(Source::declaresATest).count();
        assertTrue(withTests >= FEWEST_TEST_CLASSES,
                "found only " + withTests + " files declaring a test; the detector is not reading source");
        long docReaders = sources.stream().filter(s -> NAMES_A_DOCS_PATH.matcher(s.code()).find()).count();
        assertTrue(docReaders >= FEWEST_DOC_READERS,
                "found only " + docReaders + " files naming a docs/ path; both directions below would be vacuous");
    }

    @Test
    void everyTestThatNamesADocsPathCarriesTheTag() {
        List<String> untagged = new ArrayList<>();
        for (Source source : testSources()) {
            if (source.declaresATest() && NAMES_A_DOCS_PATH.matcher(source.code()).find() && !source.tagged()) {
                untagged.add(source.path());
            }
        }
        assertEquals(List.of(), untagged,
                "these tests name a docs/ path but are not @Tag(\"docs\"), so -Dgroups=docs would not run them "
                        + "and a green fast pass would mean less than it looks like: " + untagged);
    }

    @Test
    void everyTaggedTestStillNamesADocsPath() {
        List<String> stale = new ArrayList<>();
        for (Source source : testSources()) {
            if (source.tagged() && !NAMES_A_DOCS_PATH.matcher(source.code()).find()) {
                stale.add(source.path());
            }
        }
        assertEquals(List.of(), stale,
                "these carry @Tag(\"docs\") but read no document; drop the tag rather than letting the fast pass "
                        + "grow back into the full module: " + stale);
    }

    @Test
    void theTagIsOnTheClassSoTheWholeFileRunsInTheFastPass() {
        List<String> notAtClassLevel = new ArrayList<>();
        for (Source source : testSources()) {
            Matcher tag = DOCS_TAG.matcher(source.code());
            if (!tag.find()) {
                continue;
            }
            Matcher type = TYPE_DECLARATION.matcher(source.code());
            if (!type.find() || tag.start() > type.start()) {
                notAtClassLevel.add(source.path());
            }
        }
        assertEquals(List.of(), notAtClassLevel,
                "@Tag(\"docs\") sits on a method here, so -Dgroups=docs selects that method and quietly leaves the "
                        + "file's other tests out of a pass that claims to cover the file: " + notAtClassLevel);
    }

    @Test
    void noHelperHidesADocsPathFromTheScan() {
        List<String> helpers = new ArrayList<>();
        for (Source source : testSources()) {
            if (!source.declaresATest() && NAMES_A_DOCS_PATH.matcher(source.code()).find()) {
                helpers.add(source.path());
            }
        }
        assertEquals(List.of(), helpers,
                "these name a docs/ path but declare no test, so they are helpers — and a test reading a document "
                        + "through one is invisible to a per-file scan. Either inline the path into the tests that "
                        + "use it, or tag those callers and say here why: " + helpers);
    }

    private static List<Source> testSources() {
        Path root = repoRoot();
        List<Source> sources = new ArrayList<>();
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                    boolean prune = !dir.equals(root)
                            && (name.startsWith(".") || name.equals("target") || name.equals("node_modules"));
                    return prune ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (file.getFileName().toString().endsWith(".java") && RepoPaths.isTestSource(file)) {
                        String code = withoutCommentLines(read(file));
                        sources.add(new Source(
                                RepoPaths.slashed(root.relativize(file)),
                                code,
                                DECLARES_A_TEST.matcher(code).find(),
                                DOCS_TAG.matcher(code).find()));
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException("cannot walk " + root, e);
        }
        return sources;
    }

    /**
     * Drops whole-line comments, which is enough here and does not pretend to be a Java lexer: the detector looks
     * for a string literal, and the false positive being removed is a javadoc line citing a design note.
     */
    private static String withoutCommentLines(String source) {
        StringBuilder code = new StringBuilder(source.length());
        for (String line : source.split("\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("*") || trimmed.startsWith("//") || trimmed.startsWith("/*")) {
                continue;
            }
            code.append(line).append('\n');
        }
        return code.toString();
    }

    private static String read(Path p) {
        try {
            return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + p, e);
        }
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("docs/design/README.md"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new UncheckedIOException(new IOException(
                    "cannot locate the repository root from " + Path.of("").toAbsolutePath()));
        }
        return dir;
    }
}
