package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Keeps {@code docs/design/tour-scene-browser-matrix.md} enumerating exactly the scenes the tours contain.
 *
 * <p>That matrix is a <b>product-completeness</b> view: one row per tour scene, asking whether a browser user can
 * do the thing. Its value depends entirely on the row set being complete — a scene added to a tour and not to the
 * matrix is a feature nobody asked the browser question about, and it is invisible precisely because the document
 * still looks full.
 *
 * <p>Only the <em>enumeration</em> is guarded, not the status column. Status is a judgement made by reading the
 * code and cannot be mechanically checked; what can be checked is that a judgement was made at all, for every
 * scene that exists. This is the same division the ADR index guard draws — compare the thing that must be
 * complete, leave the thing that must be considered to a person.
 */
@Tag("docs")
class TourSceneMatrixTest {

    /** {@code // ---- Scene 12: …} in the golden-paths tour, and {@code // Scene 4b — …} in the core tour. */
    private static final Pattern TOUR_SCENE = Pattern.compile("//\\s*(?:----\\s*)?Scene (\\d+b?)\\s*[:—-]");
    /** A matrix row opens with the scene id in its first cell: {@code | 4b | …}. */
    private static final Pattern MATRIX_ROW = Pattern.compile("(?m)^\\|\\s*(\\d+b?)\\s*\\|");

    @Test
    void everyTourSceneHasAMatrixRow() {
        Set<String> tour = scenesInTours();
        Set<String> matrix = scenesInMatrix();

        Set<String> missing = new TreeSet<>(tour);
        missing.removeAll(matrix);
        assertTrue(missing.isEmpty(),
                "these tour scenes have no row in the tour-scene ↔ browser matrix, so nobody has asked whether a "
                        + "browser user can do them: " + missing);
    }

    @Test
    void theMatrixInventsNoScenes() {
        Set<String> tour = scenesInTours();
        Set<String> matrix = scenesInMatrix();

        Set<String> extra = new TreeSet<>(matrix);
        extra.removeAll(tour);
        assertTrue(extra.isEmpty(),
                "the matrix has rows for scenes no tour defines — a renamed or deleted scene leaves a row that "
                        + "describes nothing: " + extra);
    }

    /**
     * The guard would pass trivially against an empty corpus on either side: no scenes and no rows agree. Both
     * sides are asserted non-trivial, with the floor at the count that existed when this was written.
     */
    @Test
    void neitherSideIsEmpty() {
        assertFalse(scenesInTours().isEmpty(), "no scenes parsed from the tours — the banner format changed");
        assertTrue(scenesInTours().size() >= 25,
                "only " + scenesInTours().size() + " scenes parsed; the tours had 30 when this guard was written, "
                        + "so the banner pattern has probably stopped matching rather than the tours having shrunk");
    }

    private static Set<String> scenesInTours() {
        Set<String> scenes = new LinkedHashSet<>();
        for (Path tour : new Path[] {
                repoRoot().resolve("vellum-sdk-emf-sample/src/main/java/com/humanfactor/emf/repository/sample/"
                        + "extlibrary/ExtendedLibraryTour.java"),
                repoRoot().resolve("vellum-sdk-emf-goldenpaths-sample/src/main/java/com/humanfactor/emf/repository/"
                        + "sample/extlibrary/goldenpaths/ExtendedLibraryGoldenPathsTour.java") }) {
            assertTrue(Files.exists(tour), "tour source moved: " + tour + " — update this guard's paths");
            Matcher m = TOUR_SCENE.matcher(read(tour));
            while (m.find()) {
                scenes.add(m.group(1));
            }
        }
        return scenes;
    }

    private static Set<String> scenesInMatrix() {
        Set<String> rows = new LinkedHashSet<>();
        Matcher m = MATRIX_ROW.matcher(read(matrix()));
        while (m.find()) {
            rows.add(m.group(1));
        }
        return rows;
    }

    @Test
    void theMatrixLinksBackToBothTours() {
        String text = read(matrix());
        assertTrue(text.contains("ExtendedLibraryTour.java"), "the matrix must name the core tour it enumerates");
        assertTrue(text.contains("ExtendedLibraryGoldenPathsTour.java"),
                "the matrix must name the golden-paths tour it enumerates");
        // The legend is what makes a mark readable; a matrix whose marks are undefined is a table of glyphs.
        for (String mark : new String[] {"✅", "◐", "⬜", "🚫"}) {
            assertTrue(text.contains(mark), "the status legend must define " + mark);
        }
    }

    private static Path matrix() {
        return repoRoot().resolve("docs/design/tour-scene-browser-matrix.md");
    }

    private static Path repoRoot() {
        try {
            // …/repository-integration-tests/target/test-classes → the repo root is three parents up.
            Path testClasses = Path.of(
                    TourSceneMatrixTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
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
