package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Keeps {@code File.java:NN} citations out of the design notes.
 *
 * <p>A line number is a claim with a half-life. It is invalidated by edits that have nothing to do with it —
 * code inserted <em>above</em> the target — and, worse, it resolves silently to the wrong thing rather than to
 * nothing, so no grep can catch it. The audit sweep found six of fourteen drifted in one note, one of them onto
 * the very mechanism the sentence was contrasting against; another had been correct at its first audit and was
 * broken by the commits that audit produced; and one cited as verified pointed at a {@code serialVersionUID}.
 * {@code Type.method} costs nothing and cannot rot this way.
 *
 * <p><b>What this does not catch.</b> Three notes are exempt because their subject <em>is</em> citation drift —
 * they quote the stale citations they replaced, as evidence. A newly-written live citation inside one of those
 * three would pass. That is the honest limit of a file-level exemption; the alternative was a regex tuned to
 * the current prose, which is a false failure waiting to happen.
 */
@Tag("docs")
class CitationStyleTest {

    /** Notes whose subject is citation drift, so they quote line numbers as the evidence of a finding. */
    private static final Set<String> QUOTE_CITATIONS_AS_EVIDENCE = Set.of(
            "design-note-audit-ledger.md",
            "persistence-and-fleet-coordination.md",
            "realtime-pubsub-notifications.md");

    private static final Pattern CITATION = Pattern.compile("\\b[A-Za-z][A-Za-z0-9_]*\\.java:\\d+");

    @Test void noDesignNoteCitesALineNumber() {
        List<String> offenders = new ArrayList<>();
        for (Path note : designNotes()) {
            if (QUOTE_CITATIONS_AS_EVIDENCE.contains(note.getFileName().toString())) {
                continue;
            }
            String text = read(note);
            int lineNo = 0;
            for (String line : text.split("\n")) {
                lineNo++;
                Matcher m = CITATION.matcher(line);
                while (m.find()) {
                    offenders.add(note.getFileName() + ":" + lineNo + " -> " + m.group());
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "design notes must cite Type.method, not File.java:NN — a line number resolves silently to the "
                        + "wrong thing when code is inserted above it, so nothing detects the drift:\n  "
                        + String.join("\n  ", offenders));
    }

    /** An exemption is only honest while the file it exempts is still about citation drift. */
    @Test void theExemptNotesAreStillAboutCitationDrift() {
        for (String name : QUOTE_CITATIONS_AS_EVIDENCE) {
            Path note = repoRoot().resolve("docs/design").resolve(name);
            assertTrue(Files.exists(note), "exempt note no longer exists — drop it from the list: " + name);
            String text = read(note).toLowerCase();
            assertTrue(text.contains("citation") || text.contains("cited"),
                    name + " no longer discusses citations, so its exemption is now just a hole. Remove the "
                            + "exemption, or the line numbers it was covering.");
        }
    }

    // ---- the filesystem -----------------------------------------------------------------------------------------

    /**
     * The notes this test scans, with the corpus asserted non-trivial at the point it is loaded.
     *
     * <p>Proven necessary: narrowing this filter to a suffix no file has made both tests above pass <b>2/2</b>.
     * "No note cites a line number" is trivially true of no notes, and neither assertion could tell the two
     * states apart — the guard against a claim nothing detects was itself a claim nothing detected.
     *
     * <p>The count floor is the weak half. The strong half is the second assertion: the three notes this test
     * exempts by name must be <em>found by the walk</em>, which is a comparison between two independently
     * derived sets rather than a threshold a padded corpus could satisfy.
     */
    private static List<Path> designNotes() {
        Path dir = repoRoot().resolve("docs/design");
        List<Path> notes;
        try (Stream<Path> files = Files.list(dir)) {
            notes = files.filter(p -> p.getFileName().toString().endsWith(".md")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list " + dir, e);
        }
        assertTrue(notes.size() >= 50,
                "only " + notes.size() + " design note(s) discovered in " + dir + " (expected at least 50, there "
                        + "were 55 when this floor was written). Notes are added, not deleted, so a shrinking "
                        + "corpus means the walk has stopped finding them — and every check here passes on nothing.");

        Set<String> found = notes.stream().map(p -> p.getFileName().toString()).collect(Collectors.toSet());
        Set<String> lost = new TreeSet<>(QUOTE_CITATIONS_AS_EVIDENCE);
        lost.removeAll(found);
        assertTrue(lost.isEmpty(),
                "the walk did not find the note(s) this test exempts by name: " + lost + ". Either they moved, or "
                        + "the walk is no longer discovering " + dir + " — and an exemption for a note the scan "
                        + "cannot see is the shape of a scan that sees nothing at all.");
        return notes;
    }

    private static Path repoRoot() {
        try {
            // …/repository-integration-tests/target/test-classes → the repo root is three parents up.
            Path testClasses = Path.of(
                    CitationStyleTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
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
