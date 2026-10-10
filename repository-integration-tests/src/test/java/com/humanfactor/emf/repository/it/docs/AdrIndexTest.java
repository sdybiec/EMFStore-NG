package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Keeps {@code docs/adr/README.md} honest about the ADRs it indexes.
 *
 * <p>An ADR's status is stated twice — once in the record, once in the index — so the two drift. When the audit
 * sweep first compared them, <b>three of sixteen disagreed</b>: the module split and the {@code ModelMapper}
 * seam were both listed as Proposed long after they shipped, and the offline-first runtime was listed as
 * Proposed with all six of its roadmap phases built. A reader scanning the index for "what did we decide" got
 * the wrong answer for the three decisions most likely to matter.
 *
 * <p>Comparing only the <em>leading word</em> is deliberate. "Accepted — implemented (phases 0–5)" and
 * "Accepted" agree on the thing an index column is for; requiring the whole cell to match would force every
 * detail edit through two files and make the guard the reason people stop writing detail.
 */
@Tag("docs")
class AdrIndexTest {

    private static final Set<String> KNOWN_STATUSES = new TreeSet<>(
            Set.of("proposed", "accepted", "implemented", "superseded", "rejected", "deprecated"));

    private static final Pattern INDEX_ROW =
            Pattern.compile("(?m)^\\|\\s*\\[(\\d{4})]\\([^)]*\\)\\s*\\|[^|]*\\|([^|]*)\\|");

    private static final Pattern FILE_STATUS = Pattern.compile("-\\s*\\*\\*Status:\\*\\*\\s*(.+)");

    @Test void everyAdrIsInTheIndex() {
        Map<String, String> index = indexStatuses();
        List<String> missing = adrFiles().stream()
                .map(AdrIndexTest::number)
                .filter(n -> !index.containsKey(n))
                .toList();
        assertTrue(missing.isEmpty(), "ADR(s) not listed in docs/adr/README.md: " + missing);

        Set<String> onDisk = new TreeSet<>(adrFiles().stream().map(AdrIndexTest::number).toList());
        assertEquals(onDisk, new TreeSet<>(index.keySet()),
                "the index must list exactly the ADRs on disk");
    }

    @Test void theIndexAgreesWithEachRecordsOwnStatus() {
        Map<String, String> index = indexStatuses();
        List<String> disagreements = new ArrayList<>();
        for (Path adr : adrFiles()) {
            String num = number(adr);
            String declared = statusOf(adr);
            String listed = index.get(num);
            if (listed != null && !leadWord(listed).equals(leadWord(declared))) {
                disagreements.add(num + ": index says \"" + leadWord(listed)
                        + "\", the record says \"" + leadWord(declared) + "\"");
            }
        }
        assertTrue(disagreements.isEmpty(),
                "docs/adr/README.md contradicts the ADRs it indexes. The record is authoritative — fix the "
                        + "index row, or the record if the record is what went stale:\n  "
                        + String.join("\n  ", disagreements));
    }

    @Test void everyRecordDeclaresARecognisableStatus() {
        List<String> bad = new ArrayList<>();
        for (Path adr : adrFiles()) {
            String status = statusOf(adr);
            if (status.isEmpty()) {
                bad.add(number(adr) + ": no `- **Status:**` line");
            } else if (!KNOWN_STATUSES.contains(leadWord(status))) {
                bad.add(number(adr) + ": status starts \"" + leadWord(status) + "\", not one of " + KNOWN_STATUSES);
            }
        }
        assertTrue(bad.isEmpty(), "ADR status lines must be parseable and use a known vocabulary:\n  "
                + String.join("\n  ", bad));
    }

    /**
     * <b>An index row may not claim work the record says is finished.</b> Comparing lead words leaves the clause a
     * reader actually reads unchecked, and four rows on this branch drifted in exactly that gap — 0006 said "only
     * the speculative-shadow transport remains open" after the transport and its display shipped, 0014 said
     * "follow-on features pending" after all three were built. "Accepted" stayed green through both.
     *
     * <p>One-directional on purpose: the <em>record</em> may name outstanding work the index does not, which is the
     * same argument {@link #theIndexAgreesWithEachRecordsOwnStatus} makes for detail in general. It is the reverse —
     * the summary promising work the record has retired — that sends a reader to schedule something that exists.
     */
    @Test void theIndexDoesNotClaimWorkTheRecordSaysIsDone() {
        Map<String, String> index = indexStatuses();
        List<String> drifted = new ArrayList<>();
        for (Path adr : adrFiles()) {
            String listed = index.get(number(adr));
            if (listed == null) {
                continue;
            }
            List<String> only = openWorkClaimedOnlyByTheIndex(listed, statusOf(adr));
            if (!only.isEmpty()) {
                drifted.add(number(adr) + ": the index row says " + only + " and the record's own status does not");
            }
        }
        assertTrue(drifted.isEmpty(),
                "docs/adr/README.md advertises outstanding work its own records have retired. Fix the row — or the "
                        + "record, if the record is what went stale:\n  " + String.join("\n  ", drifted));
    }

    /**
     * <b>When an index row enumerates phase or step numbers, it must name every one its record names.</b> ADR 0017's
     * row listed phases 1, 2, 3, 5, 6, 7, 8, 9 while the record had 10 and 11 as well — a row a phase behind, which
     * no lead-word comparison can see and which reads as a roadmap with work left in it.
     *
     * <p><b>Mention-level, not built-level, and that is a deliberate ceiling.</b> Deciding which numbers a status
     * claims as <em>built</em> means parsing English: 0017's status says built, dropped and half-closed of different
     * phases in one sentence. Requiring only that the index <em>mention</em> what the record mentions needs no
     * grammar and catches the defect that actually occurred. It fires on the two rows that enumerate today and is
     * dormant on the rest, so a row that summarises with "all four phases built" is not forced to itemise.
     */
    @Test void theIndexNamesEveryPhaseItsRecordNames() {
        Map<String, String> index = indexStatuses();
        List<String> drifted = new ArrayList<>();
        int compared = 0;
        for (Path adr : adrFiles()) {
            String listed = index.get(number(adr));
            if (listed == null) {
                continue;
            }
            Set<Integer> rowPhases = phaseNumbers(listed);
            Set<Integer> recordPhases = phaseNumbers(statusOf(adr));
            if (rowPhases.isEmpty() || recordPhases.isEmpty()) {
                continue; // the row does not enumerate, so it is not claiming a list to be behind on
            }
            compared++;
            Set<Integer> missing = new TreeSet<>(recordPhases);
            missing.removeAll(rowPhases);
            if (!missing.isEmpty()) {
                drifted.add(number(adr) + ": the record's status names phase(s) " + missing
                        + " that the index row does not (row: " + rowPhases + ", record: " + recordPhases + ")");
            }
        }
        assertTrue(compared >= 1,
                "no index row enumerates phase numbers alongside a record that does, so this check compared nothing "
                        + "— the extractor has gone blind, or every row has stopped itemising");
        assertTrue(drifted.isEmpty(),
                "docs/adr/README.md lists fewer phases than the ADR it indexes:\n  " + String.join("\n  ", drifted));
    }

    // ---- the comparisons, as functions so AdrIndexGuardDriftTest can falsify them -------------------------------

    /** Phrases that assert work still outstanding. Deliberately phrases: a bare "remain" matches prose like "the divergences that remain by design". */
    private static final List<String> OPEN_WORK_MARKERS = List.of(
            "pending", "remains open", "remain open", "still open", "outstanding", "not yet", "still owed",
            "unbuilt", "not implemented", "yet to be", "to be built", "remains to");

    /** The markers {@code listed} asserts and {@code declared} does not — empty when the two agree. */
    static List<String> openWorkClaimedOnlyByTheIndex(String listed, String declared) {
        String row = flatten(listed);
        String record = flatten(declared);
        return OPEN_WORK_MARKERS.stream().filter(marker -> row.contains(marker) && !record.contains(marker)).toList();
    }

    /** Every integer a status names as a phase or step, expanding {@code 1–5} / {@code 1-5} ranges. */
    static Set<Integer> phaseNumbers(String status) {
        Set<Integer> found = new TreeSet<>();
        Matcher clause = Pattern.compile("(?:phases?|steps?)\\s+([0-9][0-9,\\s\\u2013\\u2014+and-]*)")
                .matcher(flatten(status));
        while (clause.find()) {
            String list = clause.group(1);
            Matcher range = Pattern.compile("(\\d+)\\s*[\\u2013\\u2014-]\\s*(\\d+)").matcher(list);
            while (range.find()) {
                int from = Integer.parseInt(range.group(1));
                int to = Integer.parseInt(range.group(2));
                for (int n = Math.min(from, to); n <= Math.max(from, to); n++) {
                    found.add(n);
                }
            }
            Matcher single = Pattern.compile("\\d+").matcher(list);
            while (single.find()) {
                found.add(Integer.parseInt(single.group()));
            }
        }
        return found;
    }

    /** Lowercased, emphasis stripped, whitespace collapsed — so a phrase split across a wrapped line still reads as one. */
    private static String flatten(String text) {
        return text.replace("*", " ").replace("\n", " ").replaceAll("\\s+", " ").toLowerCase().strip();
    }

    // ---- parsing ------------------------------------------------------------------------------------------------

    /** The first word, lowercased and stripped of emphasis — what an index column is actually asserting. */
    private static String leadWord(String status) {
        String s = status.replace("*", "").strip();
        int cut = s.length();
        for (String sep : new String[] {" ", ",", "—", "–", "-", "("}) {
            int i = s.indexOf(sep);
            if (i > 0) {
                cut = Math.min(cut, i);
            }
        }
        return s.substring(0, cut).toLowerCase();
    }

    private static Map<String, String> indexStatuses() {
        Map<String, String> rows = new LinkedHashMap<>();
        Matcher m = INDEX_ROW.matcher(read(adrDir().resolve("README.md")));
        while (m.find()) {
            rows.put(m.group(1), m.group(2).strip());
        }
        assertTrue(rows.size() >= 5, "expected the ADR index to have rows, parsed " + rows.size());
        return rows;
    }

    /**
     * The record's whole declared status — the {@code - **Status:**} line <em>and its continuation lines</em>, up to
     * the next bullet or the end of the front matter.
     *
     * <p>It used to be the first line only, which was enough for {@link #leadWord} and wrong for everything else: a
     * long status wraps, so "still owed for the embedder's figure" sits on line two and a check reading line one
     * would have called an index row that said the same thing a contradiction. Joined with single spaces, so a
     * phrase that happens to straddle a line break reads as one phrase.
     */
    private static String statusOf(Path adr) {
        List<String> lines = List.of(read(adr).split("\n", -1));
        StringBuilder status = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (!FILE_STATUS.matcher(lines.get(i)).find()) {
                continue;
            }
            Matcher m = FILE_STATUS.matcher(lines.get(i));
            m.find();
            status.append(m.group(1).strip());
            for (int j = i + 1; j < lines.size(); j++) {
                String line = lines.get(j).strip();
                if (line.isEmpty() || line.startsWith("- ") || line.startsWith("#") || line.startsWith("---")) {
                    break;
                }
                status.append(' ').append(line);
            }
            return status.toString();
        }
        return "";
    }

    private static String number(Path adr) {
        return adr.getFileName().toString().substring(0, 4);
    }

    // ---- the filesystem -----------------------------------------------------------------------------------------

    private static List<Path> adrFiles() {
        try (Stream<Path> files = Files.list(adrDir())) {
            return files.filter(p -> p.getFileName().toString().matches("\\d{4}-.*\\.md")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list " + adrDir(), e);
        }
    }

    private static Path adrDir() {
        return repoRoot().resolve("docs/adr");
    }

    private static Path repoRoot() {
        try {
            // …/repository-integration-tests/target/test-classes → the repo root is three parents up.
            Path testClasses = Path.of(
                    AdrIndexTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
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
