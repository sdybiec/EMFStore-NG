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
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * The working tree's text files end their lines with {@code \n}, and this is the test that says so out loud.
 *
 * <h2>Why a whole test for line endings</h2>
 * A large part of this suite treats committed files as data and compares them byte for byte: {@code ConfigTest}
 * asserts {@code docs/config-reference.md} contains the exact table {@code ConfigSchema.toMarkdown()} builds with
 * {@code '\n'}; {@code RenderedTwinsTest} locks each design note to a SHA-256 of its bytes; {@code CookbookTest}
 * extracts regions with regexes that spell {@code '\n'} literally. Under Git for Windows' default
 * {@code core.autocrlf=true} a checkout rewrites all of those to CRLF and every one of them fails at once.
 *
 * <p>None of their failures says "line endings". They say the configuration reference has drifted from the schema,
 * that a design note's rendering changed, that a cookbook region cannot be found — three different and entirely
 * false stories, on a tree where nothing has drifted at all. Worse, they fail in different modules, so the first
 * one halts the reactor and the rest are invisible until it is dealt with. Someone chasing that report edits
 * documents to match, and the edits are wrong.
 *
 * <p>So this check exists to fail <em>first</em> and to name the cause. It lives in {@code repository-core}, the
 * first module in the reactor, for exactly that reason: it is the report a Windows contributor should get, instead
 * of a drift report about a file nobody touched.
 *
 * <h2>What it does not do</h2>
 * It does not check what Git has stored — {@code .gitattributes} settles that with {@code text=auto eol=lf}, and
 * the object store is LF regardless. It checks what is <em>on disk right now</em>, because that is what the tests
 * read and what a stale clone gets wrong. A clone made before {@code .gitattributes} landed keeps its CRLF files
 * until they are renormalised, and no amount of correct configuration fixes a checkout retroactively.
 *
 * @see com.humanfactor.emf.repository.config.ConfigTest
 */
class WorkingTreeLineEndingsTest {

    /** Extensions whose bytes some test in this suite compares, plus the ordinary sources around them. */
    private static final Set<String> TEXT = Set.of(
            ".java", ".ts", ".tsx", ".js", ".md", ".xml", ".yml", ".yaml", ".json", ".properties", ".ecore",
            ".tsv", ".py", ".sh", ".css", ".html", ".txt");

    /**
     * Directories holding build output, dependencies or vendored code rather than sources.
     *
     * <p>{@code third-party} is pruned for a reason worth stating: it is where artifacts vendored byte for byte
     * from elsewhere live, pinned by SHA-256, so "must end in LF" is not a rule that can apply to them —
     * normalising one would break the pin. It is empty now, since the codegen plugin it held is on Maven Central,
     * and stays pruned so that anything vendored there again is not read as a source.
     */
    private static final Set<String> PRUNED =
            Set.of("target", "node_modules", "dist", "installers", ".git", "build", ".idea", "third-party");

    @Test
    void noTextFileInTheWorkingTreeHasCrlfLineEndings() throws IOException {
        List<Path> files = textFiles();

        /*
         * Anti-vacuity floor. "No file has CRLF" is trivially true of no files, and a pruning mistake or a
         * misplaced repository root would produce exactly that — a green build asserting nothing, in a class whose
         * whole purpose is to be the one report that arrives before the misleading ones.
         */
        assertTrue(files.size() > 500,
                "only " + files.size() + " text files found; the walk is not seeing the repository, so this check "
                        + "is vacuous");

        List<String> crlf = new ArrayList<>();
        for (Path file : files) {
            if (hasCrlf(file)) {
                crlf.add(REPO.relativize(file).toString());
            }
        }

        assertTrue(crlf.isEmpty(), () -> crlf.size() + " file(s) in the working tree have CRLF line endings.\n\n"
                + "Nothing is wrong with their content and nothing has drifted. This is a checkout that predates "
                + ".gitattributes, or one made with core.autocrlf=true: Git does not re-convert files it already "
                + "has, so everything untouched since keeps the endings it was first written with.\n\n"
                + "COMMIT OR STASH ANYTHING YOU CARE ABOUT FIRST — the second command discards uncommitted work:\n\n"
                + "    git rm --cached -r .\n"
                + "    git reset --hard\n\n"
                + "That empties the index and re-checks-out every file through the .gitattributes filter, which is "
                + "what rewrites them to LF.\n\n"
                + "DO NOT reach for `git add --renormalize .` first. It is the natural thing to try and it makes "
                + "the problem HARDER, which is why the long form above is the one given. Right now Git lists these "
                + "files as modified (` M`, with a \"CRLF will be replaced by LF\" warning), so it knows they are "
                + "wrong and will rewrite them — a plain `git reset --hard` is enough on its own, or in Eclipse, "
                + "Team > Reset... with the Hard option against HEAD (then F5 to refresh, since Eclipse caches "
                + "file contents). Renormalising stages the fixed content in the INDEX while "
                + "leaving every file on disk exactly as it was: `git status` then goes clean, Git concludes there "
                + "is nothing to restore, and `git checkout -- .` becomes a no-op. The two commands above work "
                + "from either state, which is the only reason they are spelled the long way. All of this was "
                + "measured in throwaway clones, not reasoned about.\n\n"
                + "Until the tree is LF the byte-exact checks — ConfigTest, RenderedTwinsTest, CookbookTest — will "
                + "report drift that did not happen, in three different modules, about files nobody edited. That is "
                + "why this check runs first and stops the build here. First "
                + Math.min(10, crlf.size()) + " of " + crlf.size() + ":\n  "
                + String.join("\n  ", crlf.subList(0, Math.min(10, crlf.size()))));
    }

    // ---- the filesystem -----------------------------------------------------------------------------------------

    private static final Path REPO = repoRoot();

    /**
     * Whether the file contains a CRLF, read as bytes.
     *
     * <p>Bytes rather than characters, and streamed rather than slurped: this walks the entire repository, and a
     * decoder would both cost more and raise on the handful of files that are not valid UTF-8. A lone {@code \r}
     * (classic Mac) is not what Git for Windows produces and is not what the byte-exact tests trip over, so the
     * check is for the pair.
     */
    private static boolean hasCrlf(Path file) {
        try (var in = new java.io.BufferedInputStream(Files.newInputStream(file), 1 << 16)) {
            int previous = -1;
            int current;
            while ((current = in.read()) != -1) {
                if (previous == '\r' && current == '\n') {
                    return true;
                }
                previous = current;
            }
            return false;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file, e);
        }
    }

    private static List<Path> textFiles() throws IOException {
        List<Path> files = new ArrayList<>();
        Files.walkFileTree(REPO, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                // By directory name, never by a substring of the whole path: the latter is a bug wherever the
                // separator is not '/', which is the same platform this class exists to serve.
                return PRUNED.contains(dir.getFileName().toString())
                        ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                String name = file.getFileName().toString();
                int dot = name.lastIndexOf('.');
                if (dot > 0 && TEXT.contains(name.substring(dot))) {
                    files.add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        files.sort(null);
        return files;
    }

    private static Path repoRoot() {
        try {
            // …/repository-core/target/test-classes → the repository root is three parents up.
            Path testClasses = Path.of(
                    WorkingTreeLineEndingsTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return testClasses.getParent().getParent().getParent();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException("cannot locate the test-classes directory", e);
        }
    }
}
