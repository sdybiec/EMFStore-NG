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

    private static String statusOf(Path adr) {
        Matcher m = FILE_STATUS.matcher(read(adr));
        return m.find() ? m.group(1).strip() : "";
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
