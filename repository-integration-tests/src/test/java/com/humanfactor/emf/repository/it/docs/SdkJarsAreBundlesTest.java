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
 * <p>Both mistakes are caught a second time, later and more expensively, by {@code workbench-sdk-jars}' guard, which
 * refuses a jar with no {@code Bundle-SymbolicName} by name — but only under the Tycho profile, which is off by
 * default and runs in its own CI tier. This check costs milliseconds in the ordinary build, which is where the pom
 * was edited. (That second catch was {@code missingManifest="error"} in the build's target file until the workbench
 * began taking the jars from its reactor; the IDE's target file still carries it.)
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

    /**
     * The IDE's target platform, which still wraps the Vellum jars as a {@code missingManifest="error"} Maven
     * location. The build's own target file stopped doing so when the workbench began taking them from the reactor.
     */
    private static final Path TARGET_FILE =
            Path.of("repository-rcp", "com.vellum.workbench.target", "com.vellum.workbench.ide.target");

    /** The build's target platform: the IDE's, less the Vellum jars. */
    private static final Path BUILD_TARGET_FILE =
            Path.of("repository-rcp", "com.vellum.workbench.target", "com.vellum.workbench.target.target");

    /** Where the workbench's Maven build declares the Vellum jars, once, for every workbench module but one. */
    private static final Path WORKBENCH_JARS = Path.of("repository-rcp", "workbench-sdk-jars", "pom.xml");

    /** The one workbench module that declares them itself. See its pom for why. */
    private static final Path EDITOR_SAMPLE = Path.of("repository-rcp", "org.eclipse.emf.examples.library.editor", "pom.xml");

    /** A com.humanfactor.emf dependency, read as groupId-then-artifactId so a parent block is not one. */
    private static final Pattern OWN_DEPENDENCY = Pattern.compile(
            "(?s)<dependency>\\s*<groupId>com\\.humanfactor\\.emf</groupId>\\s*<artifactId>([^<]+)</artifactId>");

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
                "the modules that generate an OSGi manifest and the ones the IDE's target platform refuses to wrap "
                        + "are different sets. Wire both or neither: a module in the first list only is a bundle the "
                        + "IDE never resolves, and one in the second list only fails the IDE's resolution by name.");
    }

    /**
     * <b>The workbench's Maven build is built on exactly those modules</b>, in both places it names them.
     *
     * <p>The build takes the Vellum jars from its own reactor: every workbench module depends on
     * {@code workbench-sdk-jars}, whose dependencies are the jars, and {@code pomDependencies=consider} turns them into
     * bundles in the target platform. One module cannot go through that pom, the EMF example editor, because Tycho
     * maps an indirectly found bundle to the requiring module's version and that module's is 1.0.0. So the list exists
     * twice, and two lists in two poms is the drift this class was written for.
     *
     * <p>A bnd module missing from the pom is a bundle the workbench no longer receives from the reactor; an extra
     * entry is a jar the guard would refuse for having no manifest. Either way an equality, not a containment.
     */
    @Test
    void theWorkbenchIsBuiltOnExactlyThoseModules() throws IOException {
        Path root = repoRoot();
        List<String> bndArtifacts = new ArrayList<>();
        for (Path pom : modulePoms(root)) {
            if (declaresPlugin(Files.readString(pom, StandardCharsets.UTF_8), BND)) {
                bndArtifacts.add(pom.getParent().getFileName().toString());
            }
        }
        bndArtifacts.sort(String::compareTo);

        List<String> shared = ownDependencies(root.resolve(WORKBENCH_JARS));
        List<String> editor = ownDependencies(root.resolve(EDITOR_SAMPLE));
        assertTrue(shared.size() >= 5 && editor.size() >= 5,
                "found only " + shared + " in " + WORKBENCH_JARS + " and " + editor + " in " + EDITOR_SAMPLE
                        + "; the scan stopped matching and would agree with anything");
        assertEquals(bndArtifacts, shared,
                "the modules that generate an OSGi manifest and the jars " + WORKBENCH_JARS + " gives the workbench "
                        + "are different sets. Wire both or neither.");
        assertEquals(shared, editor,
                EDITOR_SAMPLE + " declares a different set of Vellum jars from " + WORKBENCH_JARS + ". It keeps its "
                        + "own copy only because Tycho cannot map them for a module at another version; the two must "
                        + "say the same thing.");
    }

    /**
     * <b>The IDE's target platform is the build's plus the Vellum jars, and nothing else.</b>
     *
     * <p>Two files, because two consumers. The build resolves the Vellum jars from its reactor and must not read
     * {@code ~/.m2} for them, which is what a target-definition location does; PDE has no reactor and needs exactly
     * that location. Every other location must be the same, or the IDE resolves a different platform from the one
     * the build tests. Compared location by location with comments and whitespace removed, and the build's file must
     * carry no {@code missingManifest="error"} location at all, because that is the one this split took out.
     */
    @Test
    void theIdeTargetIsTheBuildTargetPlusTheVellumJars() throws IOException {
        Path root = repoRoot();
        String build = Files.readString(root.resolve(BUILD_TARGET_FILE), StandardCharsets.UTF_8);
        String ide = Files.readString(root.resolve(TARGET_FILE), StandardCharsets.UTF_8);
        assertTrue(!build.contains("missingManifest=\"error\""),
                BUILD_TARGET_FILE + " has a missingManifest=\"error\" location again. The build would read the Vellum "
                        + "jars from ~/.m2 instead of its own reactor, and fail on a machine that has never installed.");

        List<String> buildLocations = locations(build);
        List<String> ideLocations = new ArrayList<>(locations(ide));
        ideLocations.removeIf(location -> location.contains("missingManifest=\"error\""));
        assertTrue(buildLocations.size() >= 3, "read only " + buildLocations.size() + " locations from "
                + BUILD_TARGET_FILE + "; the scan stopped matching");
        assertEquals(buildLocations, ideLocations,
                TARGET_FILE + " and " + BUILD_TARGET_FILE + " differ in a location other than the Vellum jars, so the "
                        + "IDE resolves a different platform from the one the build tests. Make the change in both.");
    }

    /** Each {@code <location>} element, comments removed and whitespace collapsed, in order. */
    private static List<String> locations(String target) {
        String bare = target.replaceAll("(?s)<!--.*?-->", "");
        Matcher location = Pattern.compile("(?s)<location\\b.*?</location>").matcher(bare);
        List<String> found = new ArrayList<>();
        while (location.find()) {
            found.add(location.group().replaceAll("\\s+", " ").trim());
        }
        return found;
    }

    /** The com.humanfactor.emf artifacts {@code pom} declares as dependencies, sorted. */
    private static List<String> ownDependencies(Path pom) throws IOException {
        Matcher dependency = OWN_DEPENDENCY.matcher(Files.readString(pom, StandardCharsets.UTF_8));
        List<String> found = new ArrayList<>();
        while (dependency.find()) {
            found.add(dependency.group(1));
        }
        found.sort(String::compareTo);
        return found;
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
     * <b>And the freshness guard watches exactly those jars.</b>
     *
     * <h2>What this found, when the guard lived elsewhere</h2>
     *
     * The guard was {@code require-fresh-vellum-jars} in {@code repository-rcp/pom.xml}, refusing the Tycho build
     * when a module's sources were newer than its jar in {@code ~/.m2}, because the bundles resolved the jars from
     * there through the target definition. It listed <b>five</b> modules while the target platform wrapped <b>six</b>,
     * and the sixth, {@code repository-clientkit-samples}, was unguarded for as long as it had been there: edit it,
     * run the Tycho tier, and the tier resolved the installed jar and passed.
     *
     * <h2>Where it is now, and why it still matters</h2>
     *
     * The guard moved to {@code workbench-sdk-jars} with the jars, and checks the file Maven <em>resolved</em>
     * rather than a fixed path. In the one-command build that is the reactor's own output and passes by
     * construction; in the partial build ({@code -f repository-rcp/pom.xml}, which CI and release run after an
     * install) it is the {@code ~/.m2} copy, and the old failure is exactly as possible as it was. It also checks
     * each jar is a bundle, which {@code missingManifest="error"} used to do by name.
     *
     * <p>The pom already defends removal: a module whose sources have gone fails with <i>"Update the list"</i>.
     * Nothing else defends <b>addition</b>, the direction that goes silent, so this is an equality against the
     * dependencies beside it. The floor's <b>5</b> catches the scan matching nothing and is no claim about the
     * population.
     */
    @Test
    void theFreshnessGuardWatchesEveryJarTheWorkbenchIsBuiltOn() throws IOException {
        Path root = repoRoot();
        List<String> declared = ownDependencies(root.resolve(WORKBENCH_JARS));
        assertTrue(!declared.isEmpty(), "no Vellum dependency found in " + WORKBENCH_JARS
                + ", so this comparison has nothing on one side");

        String pom = Files.readString(root.resolve(WORKBENCH_JARS), StandardCharsets.UTF_8);
        // Not anchored on "/>": com.vellum.rcp.ui's entry carries a second attribute (its sources are at `src`,
        // ADR 0020), and an entry with two attributes once became invisible here while reading perfectly well in
        // the POM.
        Matcher guarded = Pattern.compile("<requireFresh module=\"([^\"]+)\"").matcher(pom);
        List<String> watched = new ArrayList<>();
        while (guarded.find()) {
            watched.add(guarded.group(1));
        }
        assertTrue(watched.size() >= 5,
                "found only " + watched + " requireFresh entries in " + WORKBENCH_JARS + " — either the guard was "
                        + "removed, in which case the partial workbench build can test installed jars and pass, or "
                        + "this scan stopped matching its spelling, in which case it agrees with anything");

        watched.sort(String::compareTo);
        assertEquals(declared, watched,
                "the jars the workbench is built on and the modules " + WORKBENCH_JARS + " checks for freshness are "
                        + "different sets. A jar declared but unwatched is the bad direction and it is silent: the "
                        + "partial build resolves it from ~/.m2, so an edit to it leaves the workbench testing the "
                        + "installed copy and reporting a pass. Declared: " + declared + ", watched: " + watched);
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
