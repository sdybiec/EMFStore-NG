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
 * The audit ledger's claim about its own coverage is arithmetic, so this recomputes it.
 *
 * <p>The ledger's header advertises how many design notes it has audited, and shows its working — <i>N files
 * in {@code docs/design/}, minus the named non-notes, equals the audited count</i> — precisely so the claim
 * stays checkable. It did not stay checked. The number was honest when it was computed, the directory then grew
 * from 53 files to 86, and the header went on asserting that <b>all</b> of them were audited while 31 notes were
 * not mentioned in the file at all.
 *
 * <p><b>The failure was not a wrong number.</b> It was a derived claim standing next to unrelated guards whose
 * green read as cover for it. {@link DocLinksTest} proves every note is reachable from an index and
 * {@link RenderedTwinsTest} proves the rendered twin matches its source; both pass whether a note has ever been
 * audited or not. Publishing a derivation makes a claim checkable and does nothing to make it checked, and in a
 * document the two are indistinguishable.
 *
 * <p>So the header now states three numbers — the directory's size, the audited count, and the count outside the
 * table — and this test recomputes all three from the tree. A note added tomorrow fails it until the ledger says
 * where that note stands, which is the only arrangement under which "coverage is checked, not asserted" survives
 * the next thing anybody writes.
 *
 * <p><b>Both directions.</b> Auditing a note without moving it out of the outstanding count fails here too: the
 * outstanding figure is asserted to equal the notes genuinely absent from the file, not merely to be an upper
 * bound on them. An over-claim and an under-claim are the same defect wearing different signs.
 */
@Tag("docs")
class LedgerCoverageTest {

    private static final Path REPO = Path.of("..").toAbsolutePath().normalize();
    private static final Path DESIGN = REPO.resolve("docs/design");
    private static final Path LEDGER = DESIGN.resolve("design-note-audit-ledger.md");

    /**
     * Files in {@code docs/design/} that are not design notes. The ledger names these in its header for the same
     * reason this test repeats them: a count derived from a subtraction is only checkable if both sides are
     * written down.
     */
    private static final List<String> NOT_NOTES =
            List.of("README.md", "design-note-audit-ledger.md", "verification-map.md");

    private static List<String> designNotes() throws IOException {
        try (Stream<Path> files = Files.list(DESIGN)) {
            return files.filter(p -> p.getFileName().toString().endsWith(".md"))
                    .map(p -> p.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    /** Notes the ledger does not mention anywhere — by link, by code span, or in prose. */
    private static List<String> unaudited(String ledger) throws IOException {
        List<String> missing = new ArrayList<>();
        for (String note : designNotes()) {
            if (NOT_NOTES.contains(note)) {
                continue;
            }
            if (!ledger.contains(note)) {
                missing.add(note);
            }
        }
        return missing;
    }

    private static int quoted(String ledger, String pattern, String what) {
        Matcher m = Pattern.compile(pattern).matcher(ledger);
        assertTrue(m.find(), "the ledger header no longer states " + what);
        return Integer.parseInt(m.group(1));
    }

    @Test
    void theLedgerQuotesTheRealSizeOfTheDesignDirectory() throws IOException {
        String ledger = Files.readString(LEDGER, StandardCharsets.UTF_8);
        assertEquals(designNotes().size(), quoted(ledger, "holds (\\d+) `\\.md` files", "the directory's size"),
                "the ledger states a docs/design/ file count that is out of date");
    }

    @Test
    void theAuditedCountIsTheSubtractionTheHeaderShows() throws IOException {
        String ledger = Files.readString(LEDGER, StandardCharsets.UTF_8);
        int audited = quoted(ledger, "all (\\d+) are audited", "an audited count");
        int outstanding = quoted(ledger, "(\\d+) notes? outstanding", "an outstanding count");
        int notes = designNotes().size() - NOT_NOTES.size();
        assertEquals(notes, audited + outstanding,
                "audited + outstanding no longer accounts for every design note: " + notes
                        + " notes, but the header adds up to " + (audited + outstanding));
    }

    @Test
    void theOutstandingCountIsExactlyTheNotesTheLedgerDoesNotMention() throws IOException {
        String ledger = Files.readString(LEDGER, StandardCharsets.UTF_8);
        List<String> missing = unaudited(ledger);
        assertEquals(missing.size(), quoted(ledger, "(\\d+) notes? outstanding", "an outstanding count"),
                "the ledger's outstanding count does not match the notes it fails to mention: " + missing);
    }

    /**
     * The subtraction is only meaningful if its right-hand side is real. A named non-note that stopped existing
     * would silently inflate the audited count by one, and every other assertion here would still pass.
     */
    @Test
    void everyNamedNonNoteStillExists() throws IOException {
        String ledger = Files.readString(LEDGER, StandardCharsets.UTF_8);
        for (String file : NOT_NOTES) {
            assertTrue(Files.exists(DESIGN.resolve(file)), "named non-note no longer exists: " + file);
            assertTrue(ledger.contains(file), "the ledger header no longer names the non-note " + file);
        }
        assertTrue(designNotes().size() > NOT_NOTES.size(),
                "the scan found no design notes at all, so it is proving nothing about them");
    }
}
