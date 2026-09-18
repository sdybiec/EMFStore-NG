package com.humanfactor.emf.repository.it.docs;

import com.humanfactor.emf.repository.client.progress.SafePoint;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cancellation happens at declared safe points, and nowhere else.
 *
 * <h2>What makes this a guard rather than a comment</h2>
 * {@code client-progress-and-cancellation.md} §4 chooses <em>cancel at declared safe points only</em>, and §6
 * step 5 asks for the safe points to be <b>named in code rather than in a comment</b>. {@code SafePoint} is that
 * naming; on its own it is decoration. Two things have to hold for it to be the design:
 *
 * <ol>
 *   <li><b>Nothing consults cancellation another way.</b> {@code Cancellation.requested()} is abstract because a
 *       binding has to implement it, and a bare boolean is exactly how a closed set becomes an open one: the
 *       next person who wants a responsive button writes {@code if (stop.requested()) return;} halfway through
 *       an apply and the model tears. Java cannot hide a method from the implementations that must override it,
 *       so the rule is enforced by reading the sources.</li>
 *   <li><b>Every declared point is reached.</b> A constant with no call site is a comment with an enum around
 *       it, and it would still sit in this file looking reviewed. This is the same shape as the falsification
 *       manifest's rule that a guard whose injection is not replayed is unproven — a declaration nothing
 *       exercises has not been observed.</li>
 * </ol>
 *
 * <p>Both directions matter and neither implies the other, which is why they are separate assertions with
 * separate messages.
 */
@Tag("docs")
class SafePointsAreDeclaredTest {

    /** The package that owns the seam, and the only place a bare {@code requested()} may be called. */
    private static final String SEAM_PACKAGE = "progress";

    /** The one call that consults cancellation, and it cannot be written without naming where it sits. */
    private static final String CHECK = ".stopIfRequested(";

    /** Reading the flag directly — a check with no safe point attached to it. */
    private static final String BARE_READ = ".requested()";

    @Test
    void everySafePointIsReachedAndNothingConsultsCancellationAnyOtherWay() throws IOException {
        Path root = repoRoot();
        List<Path> sources = productionSources(root);

        // Assert the walk found the tree before asserting anything about it: a filter that stops matching yields
        // nothing, and a check that finds nothing passes. This guard is entirely made of absences, so the floor
        // is not optional here — it is the only thing standing between it and a permanent silent all-clear.
        assertTrue(sources.size() > 200,
                "the scan found only " + sources.size() + " production sources, so it is proving nothing");
        assertTrue(sources.stream().anyMatch(p -> p.getFileName().toString().equals("Cancellation.java")),
                "the scan did not reach the seam it is about");

        Map<String, List<String>> callSites = new LinkedHashMap<>();
        List<String> undeclared = new ArrayList<>();
        List<String> bareReads = new ArrayList<>();

        for (Path src : sources) {
            boolean insideTheSeam = RepoPaths.hasSegment(src.getParent(), SEAM_PACKAGE);
            List<String> lines = Files.readAllLines(src, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                String where = RepoPaths.slashed(root.relativize(src)) + ":" + (i + 1);
                if (isComment(line)) {
                    continue;
                }
                if (line.contains(CHECK) && !insideTheSeam) {
                    String named = safePointNamedOn(line);
                    if (named == null) {
                        undeclared.add(where);
                    } else {
                        callSites.computeIfAbsent(named, unused -> new ArrayList<>()).add(where);
                    }
                }
                // A declaration is "boolean requested()" and has no receiver; a read is "something.requested()".
                // That distinction is what lets a binding implement the method while no producer calls it.
                if (line.contains(BARE_READ) && !insideTheSeam) {
                    bareReads.add(where);
                }
            }
        }

        assertEquals(List.of(), undeclared,
                "a cancellation check that does not name a SafePoint constant. The argument is an enum so that "
                        + "adding a safe point is a diff to SafePoint.java, which is where someone will ask "
                        + "whether stopping there is actually free: " + undeclared);

        assertEquals(List.of(), bareReads,
                "production code read Cancellation.requested() directly instead of calling stopIfRequested(point). "
                        + "A bare boolean is a stop wherever the loop happened to be, which is how a torn model "
                        + "gets shipped with a responsive button in front of it: " + bareReads);

        List<String> unreached = new ArrayList<>();
        for (SafePoint point : SafePoint.values()) {
            if (!callSites.containsKey(point.name())) {
                unreached.add(point.name());
            }
        }
        assertEquals(List.of(), unreached,
                "a declared safe point that no production code stops at. It reads as reviewed and is reached by "
                        + "nothing — the cancellation equivalent of a guard whose falsification is never "
                        + "replayed. Wire it or delete it: " + unreached);
    }

    /** Where the browser tier declares its half of the same closed set. */
    private static final String BROWSER_SAFE_POINTS = "vellum-client-web/src/progress/safe-points.ts";

    /** One entry of the browser's {@code SAFE_POINTS} object. */
    private static final Pattern BROWSER_ENTRY = Pattern.compile(
            "(\\w+):\\s*\\{\\s*where:\\s*\"([^\"]*)\",\\s*consequence:\\s*\"([^\"]*)\",?\\s*\\}");

    /**
     * The browser names the same safe points in the same words, or none.
     *
     * <h2>Why the tiers are checked against each other rather than each against itself</h2>
     * The browser deliberately does <em>not</em> share the Java seam: it binds cancellation to {@code AbortSignal},
     * because that is what every fetch-based API in that client already takes and a transliterated
     * {@code Cancellation} beside it would give an app two ways to stop things, only one of which composes with
     * {@code AbortSignal.any} and {@code fetch}. The mechanism is rightly different.
     *
     * <p>The <em>vocabulary</em> is not allowed to be. §5 says not to grow a second progress vocabulary, and a
     * support engineer reading a browser message and a workbench message about the same situation must not have
     * to learn that "the rest stay pending" and some paraphrase of it are the same claim. Two independently
     * maintained sentences drift silently and neither one looks wrong on its own, so they are compared here.
     *
     * <h2>The asymmetry is deliberate and is not a hole</h2>
     * Every browser point must exist in the Java enum; the reverse is not required. The browser has no
     * {@code SyncRetry} and so no retry loop to stop between attempts, and demanding it declare a safe point it
     * cannot reach would be asking for exactly the decoration the sibling assertions forbid.
     */
    @Test
    void theBrowserTierNamesTheSameSafePointsInTheSameWords() throws IOException {
        Path declaration = repoRoot().resolve(BROWSER_SAFE_POINTS);
        assertTrue(Files.exists(declaration), BROWSER_SAFE_POINTS + " is gone — this check is proving nothing");

        Matcher entries = BROWSER_ENTRY.matcher(Files.readString(declaration, StandardCharsets.UTF_8));
        Map<String, String[]> browser = new LinkedHashMap<>();
        while (entries.find()) {
            browser.put(entries.group(1), new String[] {entries.group(2), entries.group(3)});
        }
        // The floor: a regex that stops matching finds nothing, and nothing agrees with everything.
        assertFalse(browser.isEmpty(),
                "no SAFE_POINTS entry parsed out of " + BROWSER_SAFE_POINTS + ", so the two tiers were compared "
                        + "on an empty set and agreed vacuously");

        List<String> disagreements = new ArrayList<>();
        for (Map.Entry<String, String[]> declared : browser.entrySet()) {
            SafePoint java;
            try {
                java = SafePoint.valueOf(declared.getKey());
            } catch (IllegalArgumentException noSuchConstant) {
                disagreements.add(declared.getKey() + " is declared in the browser and is not a SafePoint at all");
                continue;
            }
            if (!java.where().equals(declared.getValue()[0])) {
                disagreements.add(declared.getKey() + ".where: java='" + java.where()
                        + "' browser='" + declared.getValue()[0] + "'");
            }
            if (!java.consequence().equals(declared.getValue()[1])) {
                disagreements.add(declared.getKey() + ".consequence: java='" + java.consequence()
                        + "' browser='" + declared.getValue()[1] + "'");
            }
        }

        assertEquals(List.of(), disagreements,
                "the two tiers describe the same safe point differently. One wording, or a support engineer "
                        + "reading a browser message and a workbench message has to work out that they mean the "
                        + "same thing. Change both, in SafePoint.java and " + BROWSER_SAFE_POINTS + ": "
                        + disagreements);
    }

    /**
     * Nothing in the browser's production sources reads a signal's {@code aborted} outside the seam.
     *
     * <p>The {@code requested()} rule, in the tier's own spelling: a bare boolean read is a stop wherever the loop
     * happened to be, and the whole design is that it is a stop where somebody declared one to be free.
     *
     * <p><b>One exclusion, stated rather than assumed.</b> {@code this.aborted} does not count, because
     * {@code vellum-testkit-web}'s memory engine has a field of that name holding an <em>aborted merge</em> —
     * nothing to do with cancellation. It is named here because {@code RebaseLoopsWaitTest} records what an
     * unwritten exclusion costs twice over, and because a guard whose first finding is a false positive teaches
     * its reader to skim the next one.
     */
    @Test
    void theBrowserConsultsASignalOnlyThroughTheSeam() throws IOException {
        Path root = repoRoot();
        List<Path> sources = browserSources(root);
        assertTrue(sources.size() > 50,
                "the scan found only " + sources.size() + " browser sources, so it is proving nothing");

        List<String> bareReads = new ArrayList<>();
        for (Path src : sources) {
            if (RepoPaths.hasSegment(src.getParent(), SEAM_PACKAGE)) {
                continue;
            }
            List<String> lines = Files.readAllLines(src, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (isComment(line)) {
                    continue;
                }
                if (line.replace("this.aborted", "").contains(".aborted")) {
                    bareReads.add(RepoPaths.slashed(root.relativize(src)) + ":" + (i + 1));
                }
            }
        }

        assertEquals(List.of(), bareReads,
                "browser production code read a signal's `aborted` directly instead of calling "
                        + "abandonIfAborted(signal, point). The point is the argument that cannot be omitted, "
                        + "which is what keeps the set of places a stop can happen closed: " + bareReads);
    }

    /**
     * Every browser-tier production source, in the languages this client is written in.
     *
     * <p>Scoped to {@code src/} directories: a test may read a signal's flag in order to assert on it, and the
     * example apps' own {@code AbortController} use is theirs. Written down because an unstated scope cannot be
     * argued with.
     */
    private static List<Path> browserSources(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(p -> BROWSER_EXTENSIONS.stream().anyMatch(e -> p.toString().endsWith(e)))
                    .filter(p -> !RepoPaths.isBuildOutput(p))
                    .filter(p -> !RepoPaths.hasSegment(p, "dist"))
                    .filter(p -> RepoPaths.hasSegment(p, "src"))
                    .filter(p -> !RepoPaths.hasSegment(p, "test"))
                    .toList();
        }
    }

    /** The languages the browser tier is written in. */
    private static final List<String> BROWSER_EXTENSIONS = List.of(".ts", ".tsx", ".svelte", ".vue", ".mjs");

    /** The {@code SafePoint.X} named on a check line, or null if it names none. */
    private static String safePointNamedOn(String line) {
        for (SafePoint point : SafePoint.values()) {
            if (line.contains("SafePoint." + point.name())) {
                return point.name();
            }
        }
        return null;
    }

    /** Comment lines carry the vocabulary as prose — a scanner that matches them reports on its own explanations. */
    private static boolean isComment(String line) {
        String trimmed = line.trim();
        return trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*");
    }

    /**
     * Every production Java source in the tree.
     *
     * <p>Main sources only, and that <b>is</b> the scope rather than an oversight: a test may legitimately read
     * a stop flag directly in order to assert on it, and {@code CancellationTest} does. Written down here
     * because {@code RebaseLoopsWaitTest} records what an unstated exclusion costs — twice.
     *
     * <p>The RCP bundles are included, and have to be: they hold the one binding that implements
     * {@code requested()}, so a scope that stopped at the Maven modules would be proving the rule over the tier
     * least able to break it.
     */
    private static List<Path> productionSources(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !RepoPaths.isBuildOutput(p))
                    .filter(p -> !RepoPaths.hasSegments(p, "src", "test"))
                    .filter(p -> !RepoPaths.hasSegmentEndingWith(p, ".tests"))
                    .toList();
        }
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
