package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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

    private static List<Path> designNotes() {
        Path dir = repoRoot().resolve("docs/design");
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().endsWith(".md")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list " + dir, e);
        }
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
