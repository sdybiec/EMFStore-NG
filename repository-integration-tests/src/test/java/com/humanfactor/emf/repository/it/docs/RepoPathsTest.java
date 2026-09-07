package com.humanfactor.emf.repository.it.docs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;

/**
 * The segment predicates the docs guards filter on, held to the one property that matters: they do not read the
 * separator.
 *
 * <h2>What this can and cannot prove</h2>
 * Every path below is built from its parts — {@code Path.of("src", "main", …)} — so the separator between them is
 * whatever the running platform uses. On Linux that is {@code /} and on Windows {@code \}, and the assertions are
 * identical either way. That is the whole claim: <b>the same expectation holds under both separators</b>, which is
 * exactly what {@code p.toString().contains("/src/main/")} could not manage.
 *
 * <p>What it cannot do is fail here. A Linux run of this class would pass against the old substring implementation
 * too, because on Linux the old implementation was correct — the bug only exists where the separator is not
 * {@code /}. So this is a Windows guard that a Linux build cannot exercise, and it is honest to say so rather than
 * to claim the tree is proven portable because a Linux build is green. Its value is on the machine that found the
 * bug: run there, it fails against the old code and passes against this.
 *
 * <p>The reason such a guard is needed at all is that the failure mode is silent in the wrong direction. A filter
 * that matches nothing yields an empty walk, and every assertion over an empty set passes. The population floors in
 * the scanning tests ({@code theSubjectScanFindsTheSourcesItSearches} and its neighbours) are what turned this into
 * a bug report instead of a dozen guards quietly auditing nothing.
 */
class RepoPathsTest {

    /** A main source, as the walks encounter it: a real relative path assembled from segments. */
    private static final Path MAIN =
            Path.of("repository-core", "src", "main", "java", "com", "humanfactor", "Repo.java");

    /** A test source under the Maven convention. */
    private static final Path TEST =
            Path.of("repository-core", "src", "test", "java", "com", "humanfactor", "RepoTest.java");

    /** Build output, which every scan excludes. */
    private static final Path OUTPUT =
            Path.of("repository-core", "target", "classes", "com", "humanfactor", "Repo.class");

    @Test
    void aMainSourceIsRecognisedByItsSegmentsAndNotBySeparators() {
        assertTrue(RepoPaths.isMainSource(MAIN), "src/main was not recognised on this platform's separator");
        assertTrue(RepoPaths.hasSegments(MAIN, "src", "main", "java"), "the three-segment form disagrees");
        assertFalse(RepoPaths.isTestSource(MAIN), "a main source was classified as a test source");
        assertFalse(RepoPaths.isBuildOutput(MAIN), "a main source was classified as build output");
    }

    @Test
    void aTestSourceIsRecognisedInEveryShapeThisTreeUses() {
        assertTrue(RepoPaths.isTestSource(TEST), "src/test");
        assertTrue(RepoPaths.isTestSource(
                        Path.of("repository-rcp", "com.vellum.workbench.minimal.tests", "src", "A.java")),
                "the RCP bundles are named *.tests and keep sources directly under src/");
        assertTrue(RepoPaths.isTestSource(Path.of("repository-client", "src", "swt-test", "A.java")), "src/swt-test");
        assertFalse(RepoPaths.isMainSource(TEST), "a test source was classified as production source");
    }

    @Test
    void buildOutputIsExcludedWhereverItSits() {
        assertTrue(RepoPaths.isBuildOutput(OUTPUT), "target");
        assertTrue(RepoPaths.isBuildOutput(Path.of("vellum-web", "node_modules", "x", "index.js")), "node_modules");
        assertFalse(RepoPaths.isBuildOutput(MAIN));
    }

    /**
     * A segment named {@code target} is not the same as a segment <em>containing</em> it.
     *
     * <p>The substring forms these predicates replaced would exclude {@code repository-target-audit/} on the
     * strength of the word appearing in it. Segment matching is exact, which is the other half of why it is right.
     */
    @Test
    void aSegmentThatMerelyContainsTheWordIsNotAMatch() {
        assertFalse(RepoPaths.isBuildOutput(Path.of("targeting", "src", "main", "java", "A.java")),
                "a module whose name merely contains \"target\" was excluded as build output");
        assertFalse(RepoPaths.hasSegment(Path.of("mysrc", "main", "A.java"), "src"),
                "segment matching must be exact, not a prefix or substring test");
    }

    /**
     * A path compared against a literal goes through {@code slashed} first.
     *
     * <p>This is the shape that survived the first portability sweep, because it is neither a substring test nor
     * an absolute-path mix-up. {@code DocLinksTest} asked whether its walk had found
     * {@code "docs/design/README.md"} and {@code SchemaSourceOfTruthTest} exempted two files by their literal
     * paths; on Windows both comparisons missed, so a present document was reported missing and the two files a
     * guard exists to permit were reported as violations of it.
     */
    @Test
    void aPathComparedAgainstALiteralIsSpelledWithForwardSlashes() {
        assertEquals("repository-core/src/main/java/com/humanfactor/Repo.java", RepoPaths.slashed(MAIN),
                "a relative path did not come back in the one spelling a literal can be written in");
        assertEquals("README.md", RepoPaths.slashed(Path.of("README.md")), "a single segment has no separator");
        assertEquals("", RepoPaths.slashed(Path.of("")), "an empty path is empty, not a stray slash");
    }

    /**
     * Hidden-segment detection is asked about the <em>relative</em> path, and the callers must keep it that way.
     *
     * <p>This is not a hypothetical. The scans run against a checkout at {@code ~/.cache/vellum-replay/tree} during
     * an isolated replay, and a hidden-segment test applied to the absolute path matches {@code .cache}, filters
     * every file away, and leaves a coverage check passing over nothing. The predicate is correct; asking it the
     * wrong question is the bug, so both facts are pinned here.
     */
    @Test
    void aHiddenSegmentIsFoundInARelativePathAndTheAbsoluteOneIsTheCallersProblem() {
        assertTrue(RepoPaths.hasHiddenSegment(Path.of("docs", ".attic", "old.md")));
        assertFalse(RepoPaths.hasHiddenSegment(MAIN), "no segment of a plain source path is hidden");
        assertTrue(RepoPaths.hasHiddenSegment(Path.of("/root", ".cache", "vellum-replay", "tree").resolve(MAIN)),
                "a checkout under a dotted parent makes the absolute path hidden — which is why the walks "
                        + "relativize before asking, and why this class asserts the trap exists rather than "
                        + "pretending the predicate can tell the two cases apart");
    }
}
