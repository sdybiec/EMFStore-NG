package com.humanfactor.emf.repository.it.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * <b>Every Tycho bundle must commit its {@code .project}, or it cannot be imported into Eclipse.</b>
 *
 * <h2>The defect this pins, and why nothing else could</h2>
 * {@code .gitignore} ignores {@code .project} and {@code .classpath} globally and re-includes bundles by name
 * with {@code !} negations. A new bundle whose entries are not added there has its Eclipse metadata <b>silently
 * ignored</b> — {@code git add} says nothing and the file simply never arrives in the repository.
 *
 * <p>Two bundles were in that state. {@code com.vellum.rcp.platform} had no metadata at all, and the symptom
 * reached a developer as
 * <i>"Neither an available bundle nor the associated JRE export package 'com.vellum.rcp.platform'"</i> — raised
 * on the three bundles that <em>import</em> it rather than on the bundle that was missing, with a cascade of
 * {@code EquinoxSecureCredentialStore cannot be resolved} behind that. {@code com.vellum.emf.ui} had the same
 * omission.
 *
 * <p><b>No command-line check can see this.</b> Tycho builds a bundle from the reactor and has no interest in
 * Eclipse metadata, so the whole {@code -Ptycho} tier is green either way; this test is the only thing in the
 * build that reads these files at all. And it is invisible to the author too, because the file exists on
 * <em>their</em> disk — which is why the assertion below is about what git <b>tracks</b> and not about what is
 * present.
 *
 * <h2>Derived, in both halves</h2>
 * The set of bundles comes from {@code <packaging>eclipse-plugin</packaging>} and
 * {@code eclipse-test-plugin} in the poms, so a bundle added tomorrow is covered by existing. What must be
 * committed is read from {@code git ls-files}, which is the actual condition — a path can be present, correct,
 * and still absent from the repository.
 *
 * <h2>What it deliberately does not require</h2>
 * {@code .classpath} is <b>not</b> demanded of every bundle, because two of them do without it
 * ({@code com.vellum.workbench.app.tests} and {@code com.vellum.workbench.minimal.tests}, both test fragments)
 * and have done for a long time. Demanding it would be inventing a rule rather than pinning one. What <em>is</em>
 * asserted is the narrower thing that closes the same trap: a {@code .classpath} that exists on disk has to be
 * tracked, so the ignore rules cannot hide one that somebody meant to commit.
 */
class EveryTychoBundleCommitsItsEclipseProjectTest {

    /** Floor, so a scan that finds no bundles fails loudly rather than passing vacuously. */
    private static final int FEWEST_PLAUSIBLE_BUNDLES = 10;

    @Test
    void everyTychoBundleCommitsItsProjectFile() throws Exception {
        List<Path> bundles = tychoBundles();
        assertTrue(bundles.size() >= FEWEST_PLAUSIBLE_BUNDLES,
                "found only " + bundles.size() + " Tycho-packaged modules, under the floor of "
                        + FEWEST_PLAUSIBLE_BUNDLES + "; the scan is looking in the wrong place and an empty list "
                        + "makes this check pass by examining nothing");

        TreeSet<String> tracked = trackedFiles();
        List<String> missing = new ArrayList<>();
        for (Path bundle : bundles) {
            String path = slashed(bundle) + "/.project";
            if (!tracked.contains(path)) {
                missing.add(path + (Files.exists(repoRoot().resolve(path))
                        ? "   (present on disk and NOT committed — add a `!` negation to .gitignore)"
                        : "   (absent — copy a sibling's and add a `!` negation to .gitignore)"));
            }
        }

        assertEquals(List.of(), missing,
                "these Tycho bundles do not commit a .project, so nobody else can import them into Eclipse as "
                        + "plug-in projects. The failure does not appear on the bundle itself — it appears in a "
                        + "colleague's workspace as \"Neither an available bundle nor the associated JRE export "
                        + "package\", on every bundle that imports this one. .gitignore ignores .project "
                        + "globally and re-includes bundles by name, so the file can exist on your disk and "
                        + "never reach the repository:\n  " + String.join("\n  ", missing));
    }

    /**
     * The same trap, for the file this test does not demand: an existing {@code .classpath} has to be committed.
     *
     * <p>A bundle may legitimately have no {@code .classpath} — two here do not. What it may not do is have one
     * that only its author can see, because that is the state the ignore rules produce by default and it reads
     * as working right up until somebody else clones.
     */
    @Test
    void noBundleKeepsAClasspathThatOnlyItsAuthorCanSee() throws Exception {
        TreeSet<String> tracked = trackedFiles();
        List<String> untracked = new ArrayList<>();
        for (Path bundle : tychoBundles()) {
            String path = slashed(bundle) + "/.classpath";
            if (Files.exists(repoRoot().resolve(path)) && !tracked.contains(path)) {
                untracked.add(path);
            }
        }

        assertEquals(List.of(), untracked,
                "these bundles have a .classpath on disk that git does not track, so it is doing nothing for "
                        + "anybody but you. Either commit it — .gitignore needs a `!` negation per path — or "
                        + "delete it, but do not leave it, because an uncommitted build path is the difference "
                        + "between a workspace that resolves and one that does not:\n  "
                        + String.join("\n  ", untracked));
    }

    // -------------------------------------------------------------------------------------------------------------

    /** Module directories whose pom declares a Tycho bundle packaging. */
    private static List<Path> tychoBundles() throws IOException {
        Path rcp = repoRoot().resolve("repository-rcp");
        List<Path> bundles = new ArrayList<>();
        try (Stream<Path> poms = Files.walk(rcp, 2)) {
            for (Path pom : poms.filter(p -> p.getFileName().toString().equals("pom.xml")).sorted().toList()) {
                String text = Files.readString(pom, StandardCharsets.UTF_8);
                if (text.contains("<packaging>eclipse-plugin</packaging>")
                        || text.contains("<packaging>eclipse-test-plugin</packaging>")) {
                    bundles.add(pom.getParent());
                }
            }
        }
        return bundles;
    }

    /**
     * Every path git tracks under {@code repository-rcp}, which is the condition that matters.
     *
     * <p>Spawned rather than inferred: whether a path is tracked depends on the ignore rules <em>and</em> on
     * what was already tracked before those rules existed (most bundles here are in neither the negation list
     * nor in violation, because their files predate it). Re-implementing that from {@code .gitignore} would be
     * a replica of git's own logic, and the one thing this test must not do is disagree with git about what is
     * in the repository.
     */
    private static TreeSet<String> trackedFiles() throws IOException, InterruptedException {
        assumeTrue(Files.isDirectory(repoRoot().resolve(".git")),
                "not a git checkout, so there is nothing to ask about what is committed");

        ProcessBuilder git = new ProcessBuilder("git", "ls-files", "--", "repository-rcp")
                .directory(repoRoot().toFile()).redirectErrorStream(true);
        Process process;
        try {
            process = git.start();
        } catch (IOException noGit) {
            assumeTrue(false, "no git on PATH: " + noGit.getMessage());
            throw noGit;
        }
        TreeSet<String> tracked = new TreeSet<>();
        try (var reader = new java.io.BufferedReader(
                new java.io.InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                tracked.add(line.strip());
            }
        }
        assumeTrue(process.waitFor(60, TimeUnit.SECONDS), "git ls-files did not finish");
        assumeTrue(process.exitValue() == 0, "git ls-files failed with exit " + process.exitValue());
        assertTrue(tracked.size() > 100,
                "git tracks only " + tracked.size() + " paths under repository-rcp, which cannot be right — the "
                        + "listing failed quietly and every assertion here would report everything as missing");
        return tracked;
    }

    private static String slashed(Path module) {
        return repoRoot().relativize(module).toString().replace('\\', '/');
    }

    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        return here.getFileName().toString().equals("repository-integration-tests") ? here.getParent() : here;
    }
}
