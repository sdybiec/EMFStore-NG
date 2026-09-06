package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Guards the deployable artifacts — {@code deploy/Dockerfile}, its {@code .dockerignore}, the CI step that
 * builds the image, and the reproducible-build property — against the specific ways they have already rotted.
 *
 * <p>The container path broke silently through the multi-module split and stayed broken, because the one CI
 * step that would have caught it was gated on {@code refs/tags/} and so never ran on an ordinary commit. The
 * real fix is that gate being gone (see supply-chain.yml, which now builds and smoke-tests the image on every
 * run); these assertions are the cheap backstop that fails fast, in the ordinary test suite, if any of it is
 * quietly reverted.
 */
class ContainerBuildTest {

    @Test void theImageBuildsTheModuleThatProducesTheServer() {
        String dockerfile = read(repoRoot().resolve("deploy/Dockerfile"));

        assertTrue(dockerfile.contains("-pl repository-dist -am"),
                "the image must build repository-dist (the module that assembles the server distribution); "
                        + "building the whole reactor drags in the RCP/Tycho bundles it does not need");
        assertTrue(dockerfile.contains("/src/repository-dist/target/vellum-server"),
                "the runtime stage must copy repository-dist's assembled tree");

        // The exact shapes that were broken: a single-module source root and a root-level jar glob.
        assertFalse(dockerfile.contains("COPY src ./src"),
                "there is no top-level src/ — the root pom is an aggregator");
        assertFalse(dockerfile.contains("/src/target/repository-"),
                "jars are produced into each module's own target/, and repository-* is ambiguous across a dozen");
    }

    /**
     * The entrypoint must name a file the distribution actually contains. It also has to be executable in the
     * image: repository-dist stages bin/ with maven-resources-plugin, which drops the mode, so the tree this
     * asserts against is genuinely mode 0644 on disk and the Dockerfile chmods it.
     *
     * <h2>Why this reads the pom rather than the packaged tree</h2>
     * It used to assert against {@code repository-dist/target/vellum-server}, which is a <b>build output of a
     * later phase than the one this test runs in</b>. Nothing in a {@code mvn test} run produces it: the reactor
     * reaches {@code test} in every module and {@code package} in none, so the file existed only when a previous
     * build had left it there. On a clean checkout — and in any CI job that runs {@code mvn clean test} — the
     * assertion failed while the Dockerfile and the distribution were both perfectly correct.
     *
     * <p>That is worse than a flake, because of which direction it points. A test that reads another module's
     * build output passes when the output is <em>stale</em> just as readily as when it is current: had the
     * launcher been deleted from the sources, this would have gone on passing against yesterday's {@code target/}
     * for as long as nobody ran {@code clean}. So the fix is not to make the artifact available; it is to assert
     * the chain that <em>determines</em> what the artifact contains, all of which is source:
     *
     * <ol>
     *   <li>the Dockerfile's {@code ENTRYPOINT} lives inside the tree it {@code COPY}s;</li>
     *   <li>repository-dist stages {@code src/main/dist} into that tree — read from its pom, not assumed;</li>
     *   <li>the entrypoint's path exists under {@code src/main/dist};</li>
     *   <li>the Dockerfile chmods it.</li>
     * </ol>
     *
     * <p>The packaged tree is still checked when a packaging build has produced one, because that is free and
     * catches a staging step that silently stopped copying. It is an extra, not the load-bearing assertion.
     */
    @Test void theEntrypointExistsInTheDistributionAndIsMadeExecutable() {
        String dockerfile = read(repoRoot().resolve("deploy/Dockerfile"));

        Matcher m = Pattern.compile("ENTRYPOINT \\[\"([^\"]+)\"").matcher(dockerfile);
        assertTrue(m.find(), "the Dockerfile must declare an exec-form ENTRYPOINT");
        String entrypoint = m.group(1);

        Matcher copy = Pattern.compile("COPY --from=build (\\S+) (\\S+)").matcher(dockerfile);
        assertTrue(copy.find(), "the runtime stage must copy the distribution from the build stage");
        String from = copy.group(1);          // /src/repository-dist/target/vellum-server
        String to = copy.group(2);            // /opt/vellum

        assertTrue(entrypoint.startsWith(to), "the entrypoint must live inside the copied tree, was " + entrypoint);
        String relative = entrypoint.substring(to.length() + 1);   // bin/vellum-server

        Path staged = stagedDistSources(from);
        Path source = staged.resolve(relative);
        assertTrue(Files.exists(source),
                "the entrypoint names " + relative + ", which " + repoRoot().relativize(staged) + " does not "
                        + "contain — the image would build cleanly and have no entrypoint. This is the "
                        + "assertion that holds on a clean checkout; the packaged tree is checked below only "
                        + "when one exists.");

        Path builtRoot = repoRoot().resolve(from.replace("/src/", ""));
        if (Files.isDirectory(builtRoot)) {
            assertTrue(Files.exists(builtRoot.resolve(relative)),
                    "a packaged distribution exists at " + repoRoot().relativize(builtRoot) + " and does not "
                            + "contain " + relative + ", although the sources do — so the staging step that "
                            + "copies src/main/dist into it has stopped copying this file");
        }

        assertTrue(dockerfile.contains("chmod 0755 " + entrypoint),
                "the launcher is staged mode 0644 (copy-resources does not preserve the bit; only the assembly "
                        + "descriptor re-applies 0755, on its way into the tar.gz). Without a chmod the image "
                        + "builds cleanly and dies at start with 'permission denied'.");
    }

    /**
     * The regression that caused all of this. A tag-gated image build is untested on every ordinary commit and
     * fails at the moment it matters most.
     */
    @Test void theImageBuildIsNotGatedOnAReleaseTag() {
        String workflow = read(repoRoot().resolve(".github/workflows/supply-chain.yml"));

        int step = workflow.indexOf("- name: Build image");
        assertTrue(step > 0, "supply-chain.yml must still build the image");

        // Everything up to the next step declaration is this step's body.
        int next = workflow.indexOf("      - name:", step + 10);
        String body = next > 0 ? workflow.substring(step, next) : workflow.substring(step);

        assertFalse(body.contains("refs/tags/"),
                "the `Build image` step is gated on a release tag again. That gate is exactly why the "
                        + "Dockerfile could rot through the reactor split unnoticed — build on every run and "
                        + "gate only publishing.");
        assertTrue(workflow.contains("- name: Smoke-test image"),
                "building an image that cannot start is the next failure mode after one that cannot build");
    }

    /** The trap this nearly shipped with: a blanket `**&#47;dist` rule eats the launcher scripts. */
    @Test void theDockerignoreKeepsTheDistributionSources() {
        List<String> offending = new ArrayList<>();
        for (String rule : dockerignoreRules()) {
            if (rule.equals("**/dist") || rule.equals("dist") || rule.startsWith("repository-dist")) {
                offending.add(rule);
            }
        }
        assertTrue(offending.isEmpty(),
                "these rules exclude repository-dist/src/main/dist, which holds bin/vellum-server and the "
                        + "README the image ships — the build would succeed and produce an image with no "
                        + "entrypoint: " + offending);
    }

    /**
     * Reproducibility, asserted where it is real: the root pom declares the property Maven actually reads, and
     * the jar it produced carries that instant on every entry. Setting {@code SOURCE_DATE_EPOCH} in the
     * environment does none of this, which an earlier Dockerfile header wrongly claimed it did.
     */
    @Test void jarsAreTimestampNormalisedByThePropertyMavenReads() {
        String rootPom = read(repoRoot().resolve("pom.xml"));
        Matcher m = Pattern.compile(
                "<project\\.build\\.outputTimestamp>([^<]+)</project\\.build\\.outputTimestamp>").matcher(rootPom);
        assertTrue(m.find(),
                "the root pom must declare <project.build.outputTimestamp>; without it `mvn package` stamps "
                        + "every jar entry with the wall clock and no two builds agree");

        Instant expected = parse(m.group(1).strip());

        Path jar = jarUnder(repoRoot().resolve("repository-core/target"), "repository-core-");
        if (jar == null) {
            return; // not packaged in this invocation; the property assertion above still holds.
        }
        // A zip entry stores a DOS timestamp — a bare wall-clock with no zone — so ZipEntry.getTime() reads it
        // back through the JVM's default zone and returns a different instant on every runner. Comparing that
        // instant to the configured one passes only under TZ=UTC. Recover the stored wall clock instead, which
        // is what maven-archiver actually normalised and is the same on every machine.
        LocalDateTime expectedWallClock = LocalDateTime.ofInstant(expected, ZoneOffset.UTC);
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            List<String> wrong = new ArrayList<>();
            for (Enumeration<? extends ZipEntry> e = zip.entries(); e.hasMoreElements(); ) {
                ZipEntry entry = e.nextElement();
                LocalDateTime stored =
                        LocalDateTime.ofInstant(Instant.ofEpochMilli(entry.getTime()), ZoneId.systemDefault());
                if (!stored.equals(expectedWallClock) && wrong.size() < 5) {
                    wrong.add(entry.getName() + " @ " + stored);
                }
            }
            assertTrue(wrong.isEmpty(),
                    "entries in " + jar.getFileName() + " are not normalised to " + expectedWallClock
                            + " — every entry must carry the same stamp or no two builds produce the same bytes: "
                            + wrong);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + jar, e);
        }
    }

    // ---- helpers ------------------------------------------------------------------------------------------

    /**
     * The directory repository-dist stages into the tree the Dockerfile copies, read from its own pom.
     *
     * <p>Read rather than hardcoded, and the reason is the failure this whole test guards against: the container
     * path rotted through the module split because every party to it named a path independently. A test that
     * hardcodes {@code src/main/dist} has done the same thing — it would keep passing after the pom started
     * staging from somewhere else, asserting about a directory the build no longer reads.
     *
     * @param copiedFrom the Dockerfile's source path, e.g. {@code /src/repository-dist/target/vellum-server}
     */
    private static Path stagedDistSources(String copiedFrom) {
        String module = copiedFrom.replace("/src/", "").split("/")[0];   // repository-dist
        Path pom = repoRoot().resolve(module).resolve("pom.xml");
        assertTrue(Files.exists(pom), "the Dockerfile copies from " + module + ", which has no pom: " + pom);

        String text = read(pom);
        // The copy-resources execution that assembles the distribution tree: its outputDirectory is the tree the
        // Dockerfile copies, and its resource directory is where those files come from.
        Matcher output = Pattern.compile(
                "<outputDirectory>\\$\\{project\\.build\\.directory\\}/([\\w.-]+)</outputDirectory>\\s*"
                        + "<resources>\\s*<resource>\\s*"
                        + "<directory>\\$\\{project\\.basedir\\}/([\\w./-]+)</directory>").matcher(text);
        assertTrue(output.find(),
                module + "/pom.xml no longer stages a distribution tree with copy-resources in the shape this "
                        + "test reads. Point it at the new one — until then the entrypoint check below is "
                        + "asserting about a directory nothing copies from.");

        String tree = output.group(1);           // vellum-server
        String sources = output.group(2);        // src/main/dist
        assertTrue(copiedFrom.endsWith("/" + tree),
                "the Dockerfile copies " + copiedFrom + " but " + module + " assembles target/" + tree
                        + " — the image would ship a tree the build does not produce");
        return repoRoot().resolve(module).resolve(sources);
    }

    /**
     * The build-context exclusions, with the corpus asserted non-trivial where it is parsed.
     *
     * <p>Proven necessary: making the skip branch above swallow every line — the shape of a parse that stops
     * recognising the file's syntax — left this class passing <b>5/5</b>. "No rule excludes the distribution
     * sources" is trivially true of no rules, so a {@code .dockerignore} that had become unreadable read exactly
     * like one that was correct.
     *
     * <p>The count is the weak half; the two named rules are the strong half. They are what the file exists for
     * — a context carrying {@code .git} and every {@code target/} is the state this file was added to prevent —
     * so a corpus padded back up to the floor still has to contain them.
     */
    private static List<String> dockerignoreRules() {
        Path ignore = repoRoot().resolve(".dockerignore");
        assertTrue(Files.exists(ignore), ".dockerignore must exist — the context otherwise carries target/ and .git");

        List<String> rules = new ArrayList<>();
        for (String line : read(ignore).split("\n")) {
            String rule = line.strip();
            if (!rule.isEmpty() && !rule.startsWith("#")) {
                rules.add(rule);
            }
        }
        assertTrue(rules.size() >= 12,
                "only " + rules.size() + " rule(s) parsed out of .dockerignore (expected at least 12; there were "
                        + "18 when this floor was written) — the rule checks below cannot see what they are not "
                        + "given, and pass on an empty list");
        for (String required : new String[] {".git", "**/target"}) {
            assertTrue(rules.contains(required),
                    ".dockerignore no longer excludes \"" + required + "\", which is what it is for: the build "
                            + "context otherwise ships the whole history and every module's build output");
        }
        return rules;
    }

    /** Maven accepts ISO-8601 or epoch seconds here, and the container build forwards the latter. */
    private static Instant parse(String timestamp) {
        try {
            return Instant.parse(timestamp);
        } catch (DateTimeParseException notIso) {
            try {
                return Instant.ofEpochSecond(Long.parseLong(timestamp));
            } catch (NumberFormatException notEpoch) {
                return fail("project.build.outputTimestamp must be ISO-8601 or epoch seconds, was: " + timestamp);
            }
        }
    }

    private static Path jarUnder(Path dir, String prefix) {
        if (!Files.isDirectory(dir)) {
            return null;
        }
        try (var files = Files.list(dir)) {
            return files.filter(p -> {
                String n = p.getFileName().toString();
                return n.startsWith(prefix) && n.endsWith(".jar") && !n.contains("-sources") && !n.contains("-javadoc");
            }).findFirst().orElse(null);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list " + dir, e);
        }
    }

    private static Path repoRoot() {
        try {
            // …/repository-integration-tests/target/test-classes → the repo root is three parents up.
            Path testClasses = Path.of(
                    ContainerBuildTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return testClasses.getParent().getParent().getParent();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException("cannot locate the test-classes directory", e);
        }
    }

    private static String read(Path p) {
        try {
            return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + p, e);
        }
    }
}
