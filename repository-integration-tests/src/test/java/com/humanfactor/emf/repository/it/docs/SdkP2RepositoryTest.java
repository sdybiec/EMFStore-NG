package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The SDK p2 repository publishes every bundle this project expects an adopter to consume.
 *
 * <h2>The mistake this exists to catch</h2>
 * A third-party Eclipse RCP application cannot resolve a Maven jar and cannot resolve an {@code eclipse-plugin}
 * at all without a p2 repository, so {@code com.vellum.sdk.feature} is the list that decides what Vellum is, from
 * outside. It is maintained by hand, in XML, in a module that only builds under a profile that is off by default.
 *
 * <p>Add an SDK module and the ordinary build stays green, the Tycho tier stays green, the p2 repository builds
 * and publishes — <b>and simply does not contain it</b>. Nothing here fails. The adopter finds out.
 *
 * <h2>Why an exclusion list rather than "every bundle must be published"</h2>
 * Two SDK modules are deliberately absent and both would be wrong to publish, so a rule with no exemptions would
 * be false and a rule with a silent exemption would be worse. They are named below with their reasons, in the
 * test rather than in a comment on the feature, so that adding a third requires answering the question rather
 * than editing prose. {@code RebaseLoopsWaitTest} records at length what an unstated exclusion costs here.
 */
class SdkP2RepositoryTest {

    private static final Path SDK_FEATURE =
            Path.of("repository-rcp", "com.vellum.sdk.feature", "feature.xml");

    /** The declaration that makes a module produce an OSGi bundle — the same needle {@code SdkJarsAreBundlesTest} uses. */
    private static final String BND = "<artifactId>bnd-maven-plugin</artifactId>";

    private static final Pattern PLUGIN_ID = Pattern.compile("<plugin\\s+id=\"([^\"]+)\"");

    /**
     * SDK bundles the p2 repository deliberately does not carry, and why.
     *
     * <p>Both are real artifacts an adopter could name, which is exactly why the answer has to be written down
     * rather than left to whoever next compares the two lists.
     */
    private static final Map<String, String> NOT_PUBLISHED = Map.of(
            "com.humanfactor.emf.repository-server",
            "an adopter's client never links the server (ADR 0001). The workbench runs one as a child process "
                    + "from a plain-Maven dist; it is in the target platform only so a UI test can boot one.",
            "com.humanfactor.emf.repository-clientkit-samples",
            "the Gutenberg evaluation content — useful for exploring Vellum, noise in a product that has its "
                    + "own domain model.");

    /** Bundle ids in the feature that this project does not build as a Maven module. */
    private static final Set<String> FROM_ELSEWHERE = Set.of(
            "com.vellum.emf.ui",   // an eclipse-plugin module, which is the whole reason this repository exists
            "slf4j.api");          // third-party, and not supplied by the Eclipse platform

    @Test
    void everySdkBundleIsPublishedOrNamedAsAnException() throws IOException {
        Path root = repoRoot();
        Set<String> published = pluginIds(root.resolve(SDK_FEATURE));
        assertTrue(published.size() >= 5,
                "the SDK feature lists " + published + " — too few to be the SDK, so this check is comparing "
                        + "against something that has stopped being the list it reads");

        List<String> unpublished = new ArrayList<>();
        for (String bundle : sdkBundleIds(root)) {
            if (!published.contains(bundle) && !NOT_PUBLISHED.containsKey(bundle)) {
                unpublished.add(bundle);
            }
        }

        assertEquals(List.of(), unpublished,
                "a module builds an OSGi bundle that the SDK p2 repository does not publish, and is not named as "
                        + "a deliberate exception. An adopter's target platform cannot see it, and nothing else "
                        + "in this build will say so: add it to com.vellum.sdk.feature/feature.xml, or add it to "
                        + "NOT_PUBLISHED here with the reason: " + unpublished);
    }

    /**
     * Nothing in the feature is a name for something that does not exist.
     *
     * <p>The other direction, and it fails differently: a typo here does not shrink the repository, it fails the
     * Tycho build at feature resolution — loudly, but only in a tier that runs under a profile that is off by
     * default and needs a network and a display. Catching it in the ordinary build is seconds instead of minutes.
     */
    @Test
    void theFeatureNamesNothingThatDoesNotExist() throws IOException {
        Path root = repoRoot();
        Set<String> real = new LinkedHashSet<>(sdkBundleIds(root));
        real.addAll(FROM_ELSEWHERE);

        List<String> unknown = new ArrayList<>();
        for (String listed : pluginIds(root.resolve(SDK_FEATURE))) {
            if (!real.contains(listed)) {
                unknown.add(listed);
            }
        }

        assertEquals(List.of(), unknown,
                "the SDK feature lists a bundle no module here produces. Either it is a typo, or it comes from "
                        + "outside this reactor and belongs in FROM_ELSEWHERE with the reason: " + unknown);
    }

    /** The OSGi bundle ids this reactor's Maven modules produce — {@code groupId.artifactId}, per the bnd wiring. */
    private static List<String> sdkBundleIds(Path root) throws IOException {
        List<String> ids = new ArrayList<>();
        try (Stream<Path> poms = Files.walk(root)) {
            for (Path pom : poms.filter(p -> p.getFileName().toString().equals("pom.xml"))
                    .filter(p -> !RepoPaths.isBuildOutput(p))
                    .filter(p -> !RepoPaths.hasSegment(p, "third-party"))
                    .toList()) {
                String text = Files.readString(pom, StandardCharsets.UTF_8);
                if (declaresPlugin(text)) {
                    ids.add("com.humanfactor.emf." + pom.getParent().getFileName());
                }
            }
        }
        assertTrue(ids.size() >= 6, "found only " + ids + " bundle-producing modules, so this proves nothing");
        return ids;
    }

    private static Set<String> pluginIds(Path featureXml) throws IOException {
        Matcher plugins = PLUGIN_ID.matcher(Files.readString(featureXml, StandardCharsets.UTF_8));
        Set<String> ids = new LinkedHashSet<>();
        while (plugins.find()) {
            ids.add(plugins.group(1));
        }
        return ids;
    }

    /** Whether the bnd plugin is declared somewhere it runs — see {@code SdkJarsAreBundlesTest} for the why. */
    private static boolean declaresPlugin(String text) {
        int at = text.indexOf(BND);
        while (at >= 0) {
            String before = text.substring(0, at);
            if (count(before, "<pluginManagement>") <= count(before, "</pluginManagement>")) {
                return true;
            }
            at = text.indexOf(BND, at + BND.length());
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
