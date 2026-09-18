package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The sources copied into the browser build are a <b>closed set</b>: nothing they import is left outside.
 *
 * <h2>What went wrong without this</h2>
 * {@code vellum-engine-mergecore}'s {@code web-engine-mergecore} profile copies a hand-picked closure of
 * {@code repository-core} and {@code repository-client} into {@code target/browser-src} and hands it to J2CL. One
 * of those picks is a <b>wildcard</b> — {@code com/humanfactor/emf/repository/api/*.java} — so a new type added to
 * that package joins the browser build without anyone choosing it.
 *
 * <p>{@code ProjectManagementEndpoint} was added there, and it imports
 * {@code com.humanfactor.emf.repository.security.Role}, which is deliberately not copied. The transpile stopped
 * compiling. Three GitHub workflows build that bundle as their first step — {@code transpiled-engine},
 * {@code browser-e2e} and {@code starter-template} — so all three failed at it, and everything behind it stopped
 * running: five parity harnesses, the engine-soak torture soak and its shrinker self-test, the browser-storage/multi-process browser
 * exercises, and the starter template's verify. That is the tier which decides whether the transpiled engine still
 * agrees with the Java one, and it was dark for <b>184 commits</b>.
 *
 * <h2>Why the guard is here rather than in the profile</h2>
 * The build already catches this — that is precisely how it was found — but only in a profile that
 * {@code mvn verify} does not run and that needs the J2CL toolchain, a network fetch and about twenty minutes.
 * A check nobody runs locally is a check that reports days late, through a red workflow, in a repository where a
 * green {@code mvn verify} is what a contributor believes.
 *
 * <p>So the same question is asked here, in milliseconds, with no toolchain: read the profile's include and
 * exclude lists, resolve them to the file set, and require every {@code com.humanfactor.emf.repository} import
 * inside that set to land in it. It cannot prove the transpile succeeds — J2CL has its own reasons to refuse, and
 * the JRE emulation is not modelled here. It proves the <em>one</em> thing that broke, in the same commit that
 * would break it.
 *
 * <h2>The floor</h2>
 * A guard that parses a POM can stop finding the block it parses, and a scan that resolves nothing passes. So the
 * file set is asserted to be populated and to draw on both source roots before anything is concluded from it.
 */
@Tag("docs")
class BrowserSourceClosureTest {

    private static final String MODULE = "vellum-engine-mergecore";
    private static final String EXECUTION = "<id>copy-browser-closure</id>";

    /**
     * JDK packages J2CL does not emulate: threads and executors, the filesystem, crypto, sockets, reflection.
     *
     * <p>{@code java.io} is absent on purpose — {@code Serializable} is emulated while the streams are not, so a
     * blanket entry would report a dozen perfectly fine records and teach a reader to skim the real one.
     */
    private static final Pattern HOST_ONLY_IMPORT = Pattern.compile(
            "^import\\s+(java\\.(?:util\\.concurrent|nio\\.file|security|net|lang\\.reflect)[\\w.]*"
                    + "|java\\.lang\\.Thread);", Pattern.MULTILINE);

    /** {@code import com.humanfactor.emf.repository.foo.Bar;} — the imports whose resolution this owns. */
    private static final Pattern OWN_IMPORT = Pattern.compile(
            "^import\\s+(?:static\\s+)?(com\\.humanfactor\\.emf\\.repository\\.[\\w.]+);", Pattern.MULTILINE);

    /** One {@code <resource>} of the copy execution: a source root plus its include/exclude lists. */
    private record Resource(Path root, List<String> includes, List<String> excludes) { }

    @Test
    void everySourceCopiedIntoTheBrowserBuildResolvesInsideIt() throws IOException {
        Path repo = repoRoot();
        List<Resource> resources = copyResources(repo);
        assertEquals(2, resources.size(),
                "expected the two source roots the browser closure draws on (core, client); the POM's "
                        + EXECUTION + " block may have moved or been reshaped");

        List<Path> copied = new ArrayList<>();
        for (Resource resource : resources) {
            List<Path> fromThisRoot = filesUnder(resource);
            assertTrue(!fromThisRoot.isEmpty(),
                    "no sources resolved under " + RepoPaths.slashed(repo.relativize(resource.root()))
                            + ", so this check is proving nothing about them");
            copied.addAll(fromThisRoot);
        }
        // A floor on the whole set as well as on each root: the closure is ~110 files, and a parse that silently
        // collapsed to a handful would otherwise report a clean bill over almost nothing.
        assertTrue(copied.size() >= 80, "only " + copied.size() + " sources resolved into the browser closure; "
                + "the POM's include lists may no longer be parsed correctly");

        Set<String> present = new LinkedHashSet<>();
        for (Path file : copied) {
            present.add(typeNameOf(repo, file));
        }

        List<String> dangling = new ArrayList<>();
        for (Path file : copied) {
            Matcher m = OWN_IMPORT.matcher(Files.readString(file, StandardCharsets.UTF_8));
            while (m.find()) {
                if (!resolves(m.group(1), present)) {
                    dangling.add(typeNameOf(repo, file) + " imports " + m.group(1));
                }
            }
        }

        assertEquals(List.of(), dangling,
                "a source copied into the browser build imports a Vellum type that is NOT copied with it, so the "
                        + "J2CL transpile cannot compile it. That build runs only under -Pweb-engine-mergecore, "
                        + "which mvn verify does not, and it gates three workflows — transpiled-engine, "
                        + "browser-e2e, starter-template — so the failure surfaces as those going red rather than "
                        + "as this commit failing. Either add the missing type to the copy list in " + MODULE
                        + "/pom.xml (" + EXECUTION + "), or exclude the importing file from it if it is not "
                        + "browser-safe: " + dangling);
    }

    /**
     * A copied source may reach a host-only JRE type only if something in it is {@code @GwtIncompatible}.
     *
     * <h2>The second way this build broke</h2>
     * The import check above catches a Vellum type left outside the closure. It cannot catch the other half:
     * a copied file reaching a *JDK* type J2CL does not emulate. {@code SynchronizationController} grew a lease
     * heartbeat on a {@code ScheduledExecutorService} — a daemon thread — and the transpile stopped compiling for
     * a completely different reason than {@code ProjectManagementEndpoint} had. Same tier, same silence.
     *
     * <p>The rule is the one the POM already describes for the filesystem durability impls: they import
     * {@code java.nio.file} and are {@code @GwtIncompatible}, so javac compiles them and J2CL strips them. A copied
     * file that reaches threads, files, crypto, sockets or reflection with <em>no</em> such marker anywhere in it
     * has not made that arrangement, and will fail the transpile.
     *
     * <p>Deliberately coarse — file-level, not member-level. Whether the right member carries the annotation is a
     * question for javac and J2CL, which do answer it; what nothing cheap was asking is whether the author had
     * considered the browser at all. {@code java.io} is left out of the list because it is mixed:
     * {@code Serializable} is emulated and the streams are not, so including it would report a dozen records that
     * are fine.
     */
    @Test
    void noBrowserSourceReachesAHostOnlyJdkTypeUnguarded() throws IOException {
        Path repo = repoRoot();
        List<Path> copied = new ArrayList<>();
        for (Resource resource : copyResources(repo)) {
            copied.addAll(filesUnder(resource));
        }
        assertTrue(copied.size() >= 80, "only " + copied.size() + " sources resolved; see the sibling check");

        List<String> unguarded = new ArrayList<>();
        int guarded = 0;
        for (Path file : copied) {
            String source = Files.readString(file, StandardCharsets.UTF_8);
            Matcher m = HOST_ONLY_IMPORT.matcher(source);
            if (!m.find()) {
                continue;
            }
            if (source.contains("GwtIncompatible")) {
                guarded++;
                continue;
            }
            unguarded.add(typeNameOf(repo, file) + " imports " + m.group(1));
        }

        // The four filesystem-durability sources are the standing example of the arrangement being made properly.
        // If they stop being found, the needle has drifted and a clean result means nothing.
        assertTrue(guarded >= 3, "no copied source was found reaching a host-only JDK type *with* a "
                + "@GwtIncompatible marker; the import needle has probably drifted, so a clean result here would "
                + "be a scan finding nothing rather than finding nothing wrong");

        assertEquals(List.of(), unguarded,
                "a source copied into the browser build reaches a JDK type J2CL does not emulate — threads, files, "
                        + "crypto, sockets or reflection — and carries no @GwtIncompatible anywhere, so the "
                        + "transpile cannot compile it. Either mark the host-only member @GwtIncompatible (as the "
                        + "filesystem PendingLog impls do) and give the browser a portable seam, or exclude the "
                        + "file from the copy list in " + MODULE + "/pom.xml if it is host-shaped outright, as "
                        + "RealtimeSynchronizer and SynchronizationController are: " + unguarded);
    }

    /**
     * JRE <em>methods</em> the emulation does not carry — a different axis from {@link #HOST_ONLY_IMPORT}, which
     * can only see imports. One entry per gap actually observed, never a guess: a banned call that never bit is
     * a rule someone will meet as an unexplained failure.
     */
    private record JreGap(String name, Pattern call, String since, String instead) {
    }

    private static final List<JreGap> JRE_GAPS = List.of(
            // Bit on 2026-09-14: FineGrainedConflictStrategy grew a subtree-delete helper ending in .toList().
            // `mvn verify` was green — the reactor compiles against the real JDK and never runs the transpiler —
            // and three gate workflows went red on `cannot find symbol`, each reporting it as a STALE bundle
            // because the build that refreshes the bundle is what had failed.
            new JreGap("Stream.toList()", Pattern.compile("(?<!Collectors)\\.toList\\(\\)"), "Java 16",
                    "collect(java.util.stream.Collectors.toList())"));

    /**
     * Does any source copied into the browser build call a JRE method J2CL cannot emulate?
     *
     * <p>The sibling check above reads <em>imports</em>, and that is why this one exists: {@code Stream.toList()}
     * is a method on an already-imported type, so nothing about the import list is wrong and the transpile still
     * refuses. The class javadoc says "the JRE emulation is not modelled here" — this models the part of it that
     * has actually cost a red workflow, and no more.
     */
    @Test
    void noBrowserSourceCallsAJreMethodTheEmulationLacks() throws IOException {
        Path repo = repoRoot();
        List<Path> copied = new ArrayList<>();
        for (Resource resource : copyResources(repo)) {
            copied.addAll(filesUnder(resource));
        }
        assertTrue(copied.size() >= 80, "only " + copied.size() + " sources resolved; see the sibling check");
        assertTrue(!JRE_GAPS.isEmpty(), "the gap roster is empty, so this check iterates nothing and passes");

        List<String> calls = new ArrayList<>();
        int legalForms = 0;
        for (Path file : copied) {
            String code = codeOnly(Files.readString(file, StandardCharsets.UTF_8));
            if (code.contains("Collectors.toList()")) {
                legalForms++;
            }
            for (JreGap gap : JRE_GAPS) {
                if (gap.call().matcher(code).find()) {
                    calls.add(typeNameOf(repo, file) + " calls " + gap.name() + " (" + gap.since()
                            + "), so the transpile fails with `cannot find symbol`; write "
                            + gap.instead() + " instead");
                }
            }
        }

        // The anchor, same device as `guarded >= 3` above: the closure is full of the LEGAL form, so finding none
        // of it means the scan is reading something other than code — blanked-out comments, the wrong files, a
        // stripper that ate the source — and a clean result would be a scan finding nothing rather than finding
        // nothing wrong.
        assertTrue(legalForms >= 3, "no copied source was found using Collectors.toList() either, so this scan is "
                + "not reading code it can see; a clean verdict from it would mean nothing");

        assertEquals(List.of(), calls,
                "a source copied into the browser build calls a JRE method J2CL's emulation lacks. `mvn verify` "
                        + "cannot see this — it compiles against the real JDK and never runs the transpiler — so "
                        + "the first report is three red gate workflows, each blaming a STALE bundle because the "
                        + "build that refreshes it is the step that failed: " + calls);
    }

    /**
     * The source with comments and literals blanked out, so a banned call is reported where it is <b>called</b>
     * and not where it is discussed.
     *
     * <p>Not fastidiousness: the commit that added the first roster entry also added a javadoc containing the
     * literal text {@code .toList()} to explain why not to write it. A guard that reads its own documentation as
     * a violation is the instrument-not-subject error this repository keeps finding, and it would have arrived as
     * a failure nobody could act on. Stripping is safe in the one direction that matters — anything removed was
     * not code, so the scan can only lose sightings it should not have had.
     */
    private static String codeOnly(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '/') {
                while (i < source.length() && source.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < source.length() && !(source.charAt(i) == '*' && source.charAt(i + 1) == '/')) {
                    i++;
                }
                i = Math.min(i + 2, source.length());
            } else if (c == '"' && source.startsWith("\"\"\"", i)) {
                int end = source.indexOf("\"\"\"", i + 3);
                i = end < 0 ? source.length() : end + 3;
            } else if (c == '"' || c == '\'') {
                char quote = c;
                i++;
                while (i < source.length() && source.charAt(i) != quote) {
                    i += source.charAt(i) == '\\' ? 2 : 1;
                }
                i++;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    /**
     * Whether {@code imported} names a copied type, allowing a nested one.
     *
     * <p>{@code ...client.SyncResults.CommitResult} is an import of a record nested in {@code SyncResults}, which
     * is a copied file; there is no {@code CommitResult.java} to match. So enclosing names are tried by dropping
     * trailing segments, stopping before the import could no longer name a type at all.
     */
    private static boolean resolves(String imported, Set<String> present) {
        String candidate = imported;
        while (candidate.chars().filter(c -> c == '.').count() >= 3) {
            if (present.contains(candidate)) {
                return true;
            }
            int lastDot = candidate.lastIndexOf('.');
            candidate = candidate.substring(0, lastDot);
        }
        return false;
    }

    /** {@code com.humanfactor.emf.repository.merge.Merge} for a file under a source root. */
    private static String typeNameOf(Path repo, Path file) {
        String slashed = RepoPaths.slashed(repo.relativize(file));
        int javaRoot = slashed.indexOf("src/main/java/");
        String path = slashed.substring(javaRoot + "src/main/java/".length());
        return path.substring(0, path.length() - ".java".length()).replace('/', '.');
    }

    /** The files one {@code <resource>} contributes, after its excludes. */
    private static List<Path> filesUnder(Resource resource) throws IOException {
        List<Path> files = new ArrayList<>();
        for (String include : resource.includes()) {
            try (Stream<Path> walk = Files.walk(resource.root())) {
                walk.filter(Files::isRegularFile)
                        .filter(p -> matches(RepoPaths.slashed(resource.root().relativize(p)), include))
                        .filter(p -> !resource.excludes().contains(RepoPaths.slashed(resource.root().relativize(p))))
                        .forEach(files::add);
            }
        }
        return files;
    }

    /**
     * Ant-style matching for the two shapes the POM actually uses: {@code pkg/**}{@code /*.java} and an exact path.
     *
     * <p>Deliberately not a general glob engine. The POM is a file in this repository, not an input, and a
     * matcher that quietly accepted a pattern it did not implement would under-resolve the file set — which the
     * population floor exists to catch, but is better not to rely on.
     */
    private static boolean matches(String relative, String include) {
        if (include.endsWith("/**/*.java")) {
            String prefix = include.substring(0, include.length() - "**/*.java".length());
            return relative.startsWith(prefix) && relative.endsWith(".java");
        }
        if (include.endsWith("/*.java")) {
            String prefix = include.substring(0, include.length() - "*.java".length());
            return relative.startsWith(prefix)
                    && relative.endsWith(".java")
                    && relative.indexOf('/', prefix.length()) < 0; // this package only, not below it
        }
        return relative.equals(include);
    }

    /** The {@code <resource>} entries of the browser-closure copy, with their roots resolved. */
    private static List<Resource> copyResources(Path repo) throws IOException {
        String pom = Files.readString(repo.resolve(MODULE).resolve("pom.xml"), StandardCharsets.UTF_8);
        int from = pom.indexOf(EXECUTION);
        assertTrue(from >= 0, "the browser-closure copy execution " + EXECUTION + " is no longer in " + MODULE
                + "/pom.xml, so this check has nothing to read");
        String block = pom.substring(from, pom.indexOf("</execution>", from));

        List<Resource> resources = new ArrayList<>();
        Matcher m = Pattern.compile("<resource>(.*?)</resource>", Pattern.DOTALL).matcher(block);
        while (m.find()) {
            String body = m.group(1);
            Matcher dir = Pattern.compile("<directory>(.*?)</directory>").matcher(body);
            assertTrue(dir.find(), "a <resource> in " + EXECUTION + " has no <directory>");
            resources.add(new Resource(sourceRoot(repo, dir.group(1)), all(body, "include"), all(body, "exclude")));
        }
        return resources;
    }

    /** {@code ${core.src}} / {@code ${client.src}} as the POM defines them — the only two the block uses. */
    private static Path sourceRoot(Path repo, String property) {
        return switch (property) {
            case "${core.src}" -> repo.resolve("repository-core/src/main/java");
            case "${client.src}" -> repo.resolve("repository-client/src/main/java");
            default -> throw new IllegalStateException(
                    "the browser closure now copies from " + property + ", which this check does not know how to "
                            + "resolve. Add it here rather than letting the file set silently shrink.");
        };
    }

    private static List<String> all(String body, String tag) {
        List<String> values = new ArrayList<>();
        Matcher m = Pattern.compile("<" + tag + ">(.*?)</" + tag + ">").matcher(body);
        while (m.find()) {
            values.add(m.group(1).trim());
        }
        return values;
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
