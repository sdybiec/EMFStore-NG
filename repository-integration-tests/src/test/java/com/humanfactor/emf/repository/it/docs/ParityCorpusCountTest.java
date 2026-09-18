package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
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
 * <b>The verification map's merge-parity fixture count is the corpus, not the corpus's floor.</b>
 *
 * <h2>The mistake this exists to stop, which is not "a number went stale"</h2>
 * The map read <em>19 golden fixtures</em> in two places while the gate ran 32. Nineteen was never invented: it is
 * {@code MINIMUM_FIXTURES} in {@code vellum-engine-mergecore/parity/load-bundle.mjs}, the floor below which
 * {@code loadFixtures} refuses to run at all. Both numbers were true. They answer different questions — <em>how
 * small may this corpus get before the gate is meaningless</em> versus <em>how much does the gate actually
 * cover</em> — and a floor quoted where a size belongs reads perfectly, which is why it sat there across at least
 * four recorded gate runs with nobody noticing.
 *
 * <p><b>A floor and a measurement are not interchangeable even when they are equal.</b> They were equal once, and
 * that is presumably how the map came to quote one for the other; the corpus then grew and the floor did not,
 * because a floor that tracks its corpus is not a floor. Equal today is the dangerous case, not the safe one.
 *
 * <h2>Why a canonical spelling and not a regex over prose</h2>
 * This checks every {@code N merge-parity fixtures} in the map, and requires at least two — the two places that
 * carry the figure today. A guard that matched whatever phrasing happened to be there would go quiet the moment
 * somebody rewrote the sentence, which is the same silent decay in a new costume. Giving the number one spelling
 * makes a third mention guarded automatically and a deleted mention loud.
 *
 * <h2>What this does not cover, said rather than implied</h2>
 * Only the merge-parity corpus. The map's browser-tier counts (browser-storage at 42 and 55, multi-process at 22) are outcomes of a live
 * run, not files on disk, and the map's own note records them drifting for exactly this reason. Their runners
 * carry floors, and a floor is not the count — which is the whole subject of this test, so asserting the map's
 * numbers equal those floors would repeat the error it was written to catch.
 */
@Tag("docs")
class ParityCorpusCountTest {

    private static final Path REPO = Path.of("..").toAbsolutePath().normalize();
    private static final Path MAP = REPO.resolve("docs/design/verification-map.md");

    /** Where {@code load-bundle.mjs} reads the corpus from. The gate's fixtures are these files. */
    private static final Path CORPUS = REPO.resolve("vellum-client-web/parity/merge");

    /** The gate's loader, which owns the floor. Read rather than copied: a second copy of a floor is not one. */
    private static final Path LOADER = REPO.resolve("vellum-engine-mergecore/parity/load-bundle.mjs");

    private static final Pattern MINIMUM = Pattern.compile("MINIMUM_FIXTURES\\s*=\\s*(\\d+)");

    /** The one spelling the map states the figure in, so a rewrite that loses it fails rather than passing. */
    private static final Pattern STATED = Pattern.compile("(\\d+) merge-parity fixtures");

    /** Sites carrying the figure today: the tier row and the timing table. Fewer means a mention was lost. */
    private static final int SITES = 2;

    @Test
    void theMapStatesTheCorpusSizeAndNotTheCorpusFloor() {
        int corpus = corpusSize();
        int floor = gateFloor();

        // The anti-vacuity check, and it is the distinction itself rather than a number beside it: a corpus that
        // had moved or emptied reads as 0, and 0 fixtures against a map that also said 0 would be two sides
        // agreeing about nothing. The bound is the gate's own floor, READ from the gate — writing the figure here
        // would put a second copy of a floor in the tree, and two copies of a floor is one of them being wrong
        // later.
        assertTrue(corpus >= floor, "the merge-parity corpus at " + CORPUS + " has " + corpus + " fixture(s), "
                + "below the gate's own MINIMUM_FIXTURES of " + floor + " — either the corpus moved and this "
                + "test is counting an empty directory, or the gate itself would refuse to run");

        List<Integer> stated = new ArrayList<>();
        Matcher m = STATED.matcher(read(MAP));
        while (m.find()) {
            stated.add(Integer.parseInt(m.group(1)));
        }

        assertTrue(stated.size() >= SITES, "the verification map states a merge-parity fixture count in "
                + stated.size() + " place(s), expected at least " + SITES + ". The phrase \"N merge-parity "
                + "fixtures\" is the spelling this guard reads; a rewrite that drops it leaves the figure "
                + "unguarded and this test silently checking nothing");

        for (int said : stated) {
            assertEquals(corpus, said, "the verification map says the merge-parity gate runs " + said
                    + " fixtures; the committed corpus is " + corpus + ". Before changing the map, check which "
                    + "number was meant: MINIMUM_FIXTURES in load-bundle.mjs is the corpus FLOOR and the map "
                    + "wants its SIZE. Quoting the floor here is the exact defect this test was written for, and "
                    + "it reads perfectly on the page");
        }
    }

    /** The gate's declared floor, from the gate. Absent means the loader was restructured and this must be too. */
    private static int gateFloor() {
        Matcher m = MINIMUM.matcher(read(LOADER));
        assertTrue(m.find(), "no MINIMUM_FIXTURES in " + LOADER + ", so this test cannot tell the corpus's floor "
                + "from its size — which is the one distinction it exists to keep");
        return Integer.parseInt(m.group(1));
    }

    private static int corpusSize() {
        if (!Files.isDirectory(CORPUS)) {
            return 0;
        }
        try (Stream<Path> files = Files.list(CORPUS)) {
            return (int) files.filter(p -> p.getFileName().toString().endsWith(".json")).count();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
