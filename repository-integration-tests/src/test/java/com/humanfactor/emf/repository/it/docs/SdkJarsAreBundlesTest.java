package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The SDK jars carry OSGi manifests, and the two places that believe so agree about which jars those are.
 *
 * <h2>What this is for</h2>
 * Vellum's jars used to be plain, and {@code com.vellum.workbench.target.target} made them resolvable with
 * {@code missingManifest="generate"} plus a block of bnd instructions naming the exports. That put the rule about
 * which packages this project publishes in the file of whoever <em>consumes</em> it — so every consumer kept a
 * copy, and a package moved here told none of them. The instructions now live in the modules that own the
 * packages, and the target file reads the result.
 *
 * <p>Which leaves one thing to keep true: <b>the set of modules that generate a manifest and the set the target
 * file demands one from have to be the same set.</b> They are maintained in different files, in different
 * languages, by people doing different tasks. Add an SDK module and wire only one of them and the mismatch is
 * silent in whichever direction you got wrong.
 *
 * <h2>The failure mode that makes the second assertion worth its seconds</h2>
 * bnd writes its manifest to {@code target/classes/META-INF/MANIFEST.MF}. <b>maven-jar-plugin does not use it
 * unless told to</b> — it generates its own and overwrites. So a module can run bnd, produce a perfectly correct
 * manifest, and ship a jar with the three-line default, <em>with a green build and no warning anywhere</em>. The
 * `default-jar` execution below is the line that prevents it, and it is easy to drop while editing a pom for
 * unrelated reasons.
 *
 * <p>Both mistakes are caught a second time, later and more expensively, by {@code missingManifest="error"} in the
 * target file — but only under the Tycho profile, which is off by default and runs in its own CI tier. This check
 * costs milliseconds in the ordinary build, which is where the pom was edited.
 *
 * <h2>Why a source scan rather than reading the jars</h2>
 * Reading the built jars would prove more — that the manifest is correct, not merely configured — but it can only
 * run after a full install, and it reports a stale answer whenever one has not happened. The Tycho tier resolves
 * against the real jars and is the check that the manifests are <em>right</em>; this one is the check that every
 * SDK module is still asking for one.
 */
@Tag("docs")
class SdkJarsAreBundlesTest {

    /**
     * The plugin that generates the manifests, as a declaration rather than a mention.
     *
     * <p>Spelled with its element because the bare name also appears as {@code <bnd-maven-plugin.version>} in the
     * reactor parent — before any {@code <pluginManagement>} opens, so the nesting rule below could not exclude
     * it, and the parent was reported as an SDK module. A needle that matches a version property matches
     * prose next.
     */
    private static final String BND = "<artifactId>bnd-maven-plugin</artifactId>";

    /** The plugin that attaches a {@code -sources.jar} beside the bundle. */
    private static final String SOURCE = "<artifactId>maven-source-plugin</artifactId>";

    /** The wiring that makes maven-jar-plugin ship bnd's manifest rather than its own. */
    private static final String SHIPS_BND_MANIFEST = "${project.build.outputDirectory}/META-INF/MANIFEST.MF";

    private static final Path TARGET_FILE =
            Path.of("repository-rcp", "com.vellum.workbench.target", "com.vellum.workbench.target.target");

    /** An artifactId inside the target file's owned-jars location. */
    private static final Pattern ARTIFACT = Pattern.compile("<artifactId>([^<]+)</artifactId>");

    @Test
    void everySdkModuleGeneratesAManifestAndShipsIt() throws IOException {
        Path root = repoRoot();
        List<String> bndModules = new ArrayList<>();
        List<String> generatedButNotShipped = new ArrayList<>();

        for (Path pom : modulePoms(root)) {
            String text = Files.readString(pom, StandardCharsets.UTF_8);
            if (!declaresPlugin(text, BND)) {
                continue;
            }
            String module = RepoPaths.slashed(root.relativize(pom.getParent()));
            bndModules.add(module);
            if (!text.contains(SHIPS_BND_MANIFEST)) {
                generatedButNotShipped.add(module);
            }
        }

        assertTrue(bndModules.size() >= 6,
                "found only " + bndModules + " modules generating a manifest, so this check is proving nothing");

        assertEquals(List.of(), generatedButNotShipped,
                "a module runs bnd and then ships the manifest maven-jar-plugin invents instead. bnd writes to "
                        + "target/classes/META-INF/MANIFEST.MF and the jar plugin overwrites it unless the "
                        + "default-jar execution names it, so this fails silently with a green build: "
                        + generatedButNotShipped);
    }

    /**
     * A bundle without a source jar beside it gives an adopter a decompiler.
     *
     * <p>The target platform's Maven locations carry {@code includeSource="true"}, and Tycho turns a
     * {@code -sources.jar} sitting beside a jar into an {@code Eclipse-SourceBundle}. <b>Only if one is
     * there</b> — the flag is honoured, finds nothing, and says nothing. Nothing fails, nothing warns, and the
     * p2 repository publishes a binary-only bundle that looks complete.
     *
     * <p>So the two wirings are one feature and are checked as one: every module that produces a bundle also
     * produces its sources. They are separate plugins in separate blocks, which is exactly how one gets added
     * without the other.
     */
    @Test
    void everySdkModuleAlsoPublishesItsSources() throws IOException {
        Path root = repoRoot();
        List<String> binaryOnly = new ArrayList<>();
        int bundles = 0;
        for (Path pom : modulePoms(root)) {
            String text = Files.readString(pom, StandardCharsets.UTF_8);
            if (!declaresPlugin(text, BND)) {
                continue;
            }
            bundles++;
            if (!declaresPlugin(text, SOURCE)) {
                binaryOnly.add(RepoPaths.slashed(root.relativize(pom.getParent())));
            }
        }

        assertTrue(bundles >= 6, "found only " + bundles + " bundle modules, so this check is proving nothing");
        assertEquals(List.of(), binaryOnly,
                "a module publishes an OSGi bundle and no source jar, so the target platform's includeSource "
                        + "finds nothing to make a source bundle from and an adopter gets a decompiler. Nothing "
                        + "else in this build will mention it: " + binaryOnly);
    }

    @Test
    void theTargetPlatformDemandsAManifestFromExactlyThoseModules() throws IOException {
        Path root = repoRoot();
        List<String> bndArtifacts = new ArrayList<>();
        for (Path pom : modulePoms(root)) {
            if (declaresPlugin(Files.readString(pom, StandardCharsets.UTF_8), BND)) {
                bndArtifacts.add(pom.getParent().getFileName().toString());
            }
        }

        List<String> demanded = ownedJarsInTargetPlatform(root);
        assertTrue(!demanded.isEmpty(),
                "no missingManifest=\"error\" Maven location found in " + TARGET_FILE + " — either it was removed, "
                        + "in which case nothing checks that these jars are really bundles, or this scan stopped "
                        + "matching, in which case it agrees with anything");

        bndArtifacts.sort(String::compareTo);
        demanded.sort(String::compareTo);
        assertEquals(bndArtifacts, demanded,
                "the modules that generate an OSGi manifest and the ones the target platform refuses to wrap are "
                        + "different sets. Wire both or neither: a module in the first list only is a bundle "
                        + "nobody checks, and one in the second list only fails Tycho resolution by name.");
    }

    /**
     * The {@code com.humanfactor.emf} artifacts inside the {@code missingManifest="error"} location.
     *
     * <p>Bounded to that one location deliberately: the file has a second Maven location for third-party jars that
     * are <em>still</em> wrapped here, because they are not ours to change. Reading both would compare this
     * project's modules against a list that includes slf4j.
     */
    private static List<String> ownedJarsInTargetPlatform(Path root) throws IOException {
        String text = Files.readString(root.resolve(TARGET_FILE), StandardCharsets.UTF_8);
        int start = text.indexOf("missingManifest=\"error\"");
        if (start < 0) {
            return List.of();
        }
        int end = text.indexOf("</location>", start);
        Matcher artifacts = ARTIFACT.matcher(text.substring(start, end < 0 ? text.length() : end));
        List<String> found = new ArrayList<>();
        while (artifacts.find()) {
            found.add(artifacts.group(1));
        }
        return found;
    }

    /**
     * Whether {@code text} declares {@code plugin} somewhere it will actually run.
     *
     * <p>The {@code pluginManagement} exclusion is not tidiness — it is the mistake this was written after making.
     * A {@code <plugin>} block that lands inside {@code <pluginManagement>} configures a version and runs nothing,
     * the build stays green, and the jar quietly has no manifest. Counting the open and close tags before the
     * match answers "is this inside pluginManagement" without parsing the XML.
     */
    private static boolean declaresPlugin(String text, String plugin) {
        int at = text.indexOf(plugin);
        while (at >= 0) {
            String before = text.substring(0, at);
            if (count(before, "<pluginManagement>") <= count(before, "</pluginManagement>")) {
                return true;
            }
            at = text.indexOf(plugin, at + plugin.length());
        }
        return false;
    }

    private static int count(String haystack, String needle) {
        int n = 0;
        for (int at = haystack.indexOf(needle); at >= 0; at = haystack.indexOf(needle, at + needle.length())) {
            n++;
        }
        return n;
    }

    /** Every module pom in the reactor; the aggregators carry no code and simply never declare bnd. */
    private static List<Path> modulePoms(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(p -> p.getFileName().toString().equals("pom.xml"))
                    .filter(p -> !RepoPaths.isBuildOutput(p))
                    .filter(p -> !RepoPaths.hasSegment(p, "third-party"))
                    .toList();
        }
    }

    /**
     * <b>And the freshness guard watches exactly those jars — a third set, in a fourth file.</b>
     *
     * <h2>What this found</h2>
     *
     * {@code repository-rcp/pom.xml} runs an antrun {@code <uptodate>} per module in its {@code validate} phase,
     * refusing the Tycho build when a module's {@code src/main} is newer than the jar installed in
     * {@code ~/.m2}. Its own message says why that matters: *"The RCP bundles resolve it from there, not from the
     * reactor, so this build would test the installed copy and pass."* It listed <b>five</b> modules. The target
     * platform's owned-jars location wraps <b>six</b>, and the sixth —
     * {@code repository-clientkit-samples}, whose {@code com.humanfactor.emf.repository.clientkit.samples}
     * package {@code com.vellum.workbench.emf} imports — was unguarded for as long as it has been in that
     * location. Edit that module, run the Tycho tier, and the tier resolves the installed jar and passes.
     *
     * <h2>Why the target file is the authority and the manifests are not</h2>
     *
     * The pom's comment said the list was "every {@code com.humanfactor.emf.*} bundle named by a
     * {@code Require-Bundle} header under {@code repository-rcp}", which describes neither the rule nor the tree.
     * The RCP bundles name Vellum by {@code Import-Package} almost throughout — 36 packages, and resolving them
     * to owning modules yields <em>nine</em>, because {@code com.humanfactor.emf.repository.clientkit} is a
     * six-way split package and directory ownership over-attributes it. Exactly two {@code Require-Bundle}
     * headers mention Vellum at all.
     *
     * <p>So the derivation is from the target definition, which is the file that decides which jars exist as
     * bundles in the first place — the same source the test above already reconciles against, read with the same
     * helper rather than a second copy of it.
     *
     * <h2>Which direction this catches</h2>
     *
     * The pom already defends removal: a module whose {@code src/main} has gone fails with *"Update the module
     * list in repository-rcp/pom.xml"*. Nothing defended <b>addition</b>, which is the direction that goes
     * silent — a new SDK module added to the target platform and not to the guard leaves the Tycho tier
     * resolving an installed copy of it, green. An equality rather than a containment, so a stale entry left
     * behind after a module is dropped fails too.
     *
     * <p>The floor's <b>5</b> is hand-maintained and does one job: catch the scan matching nothing, which would
     * otherwise compare the wrapped jars against an empty list and read as "the guard was deleted". It is not a
     * claim about the population — the equality is, and it is what catches a single entry going missing, which
     * is the realistic drift and the historical defect. Ordered floor-first here rather than finding-first
     * because removing one entry leaves five and reaches the equality, so the floor cannot steal the blame the
     * way {@code EnvGatedSuitesAreWiredTest}'s did.
     */
    @Test
    void theFreshnessGuardWatchesEveryJarTheTargetPlatformWraps() throws IOException {
        Path root = repoRoot();
        List<String> wrapped = ownedJarsInTargetPlatform(root);
        assertTrue(!wrapped.isEmpty(),
                "no missingManifest=\"error\" location found, so this comparison has nothing on one side");

        String rcpPom = Files.readString(root.resolve(Path.of("repository-rcp", "pom.xml")), StandardCharsets.UTF_8);
        // Not anchored on "/>" any more. It was, and that quietly coupled this scan to the macro taking
        // exactly ONE attribute: com.vellum.rcp.ui passes a second (its sources are at `src`, not
        // `src/main`, because it lives inside repository-rcp -- ADR 0020), and the entry became invisible
        // here while reading perfectly well in the POM. The failure was this test's own "the bad direction
        // and it is silent", reported against a guard that was in fact watching. What this asserts is
        // unchanged; it just no longer depends on how many attributes the entry happens to carry.
        Matcher guarded = Pattern.compile("<requireFresh module=\"([^\"]+)\"").matcher(rcpPom);
        List<String> watched = new ArrayList<>();
        while (guarded.find()) {
            watched.add(guarded.group(1));
        }
        assertTrue(watched.size() >= 5,
                "found only " + watched + " requireFresh entries in repository-rcp/pom.xml — either the guard was "
                        + "removed, in which case the Tycho tier can test installed jars and pass, or this scan "
                        + "stopped matching its spelling, in which case it agrees with anything");

        wrapped.sort(String::compareTo);
        watched.sort(String::compareTo);
        assertEquals(wrapped, watched,
                "the jars the target platform wraps as our own bundles and the modules repository-rcp checks for "
                        + "freshness are different sets. A jar wrapped but unwatched is the bad direction and it "
                        + "is silent: the RCP bundles resolve that module from ~/.m2, so an edit to it leaves the "
                        + "Tycho tier testing the installed copy and reporting a pass. Wrapped: " + wrapped
                        + ", watched: " + watched);
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("docs/design/README.md"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("cannot locate the repository root from " + Path.of("").toAbsolutePath());
        }
        return dir;
    }
}
