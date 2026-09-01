package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The dead-public-API sweep must not read the audit ledger as documentation of the system.
 *
 * <p><b>Why this guard exists.</b> The scan twice mistook writing about a finding for evidence about the code.
 * First it counted {@code .md} files in the same corpus as source, so a method named {@code foo()} in any document
 * scored as <em>called</em> — which is how {@code ResidencyRegistry.requireServable} stayed off the candidate list
 * while {@code governance.md} carried a {@code residency.requireServable(...)} sample above the sentence claiming
 * the check ran, and how naming {@code maxSessions()} and {@code suggestedName()} in the ledger's triage table
 * silently removed them from the next run. Then, with docs correctly demoted from call sites to a reported
 * {@code [documented]} flag, the ledger dominated <em>that</em> instead: 7 of the first 9 flagged candidates were
 * flagged only by the ledger's own triage prose, so the headline count described that file rather than the product.
 *
 * <p><b>What it asserts, and why not the obvious thing.</b> Not that the exclusion line is present in the script —
 * a guard that retypes the fix cannot tell a working fix from a broken one. It runs the tool and checks the
 * <em>property</em>: every candidate the tool calls {@code [documented]} is named by some Markdown file that is not
 * the ledger. Remove the exclusion and ledger-only names start carrying the flag, and this fails naming them.
 *
 * <p>The second test is the anti-vacuity half, and it is the one that matters. If no candidate were named in the
 * ledger at all, the first assertion would hold no matter what the tool did with the ledger, and this guard would
 * pass against the very defect it exists to catch.
 *
 * <p><b>Writing this class found the third instance of the same bug.</b> The javadoc above names
 * {@code maxSessions()} and {@code suggestedName()}, and the scan promptly stopped reporting them — it regex-scanned
 * raw source, so a {@code {@code foo()}} or {@code {@link #foo()\}} in any comment counted as a call site. That is
 * not a quirk of this file: javadoc naming methods is everywhere, so the sweep had been under-reporting across the
 * whole tree, invisibly, with the earlier docs-corpus bug masking it. Comments are now blanked before counting, which
 * is also why the sentence you are reading costs nothing.
 */
class DeadApiScanLedgerExclusionTest {

    private static final Path REPO = Path.of("..").toAbsolutePath().normalize();
    private static final Path SCAN = REPO.resolve("docs/design/tools/dead-public-api.py");
    private static final Path LEDGER = REPO.resolve("docs/design/design-note-audit-ledger.md");

    /** A row of {@code --list} output: path, method name, and the optional flag. */
    private record Candidate(String file, String name, boolean documented) { }

    private static List<Candidate> runScan() throws IOException, InterruptedException {
        Assumptions.assumeTrue(Files.exists(SCAN), "the scan is not in this checkout: " + SCAN);

        Process python = new ProcessBuilder("python3", SCAN.toString(), "--list")
                .redirectErrorStream(true)
                .start();
        String output;
        try (var in = python.getInputStream()) {
            output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        // A tool that fails to launch must not read as "no candidates" — that is the shape of the swallowed build
        // failure this audit already recorded once, where a broken run printed a clean result.
        Assumptions.assumeTrue(python.waitFor(2, TimeUnit.MINUTES), "the scan did not finish within two minutes");
        assertEquals(0, python.exitValue(), "the scan exited non-zero:\n" + output);

        List<Candidate> rows = new ArrayList<>();
        boolean inList = false;
        for (String line : output.split("\n")) {
            if (line.startsWith("=== candidates")) {
                inList = true;
                continue;
            }
            if (!inList || line.isBlank()) {
                continue;
            }
            String[] parts = line.trim().split("\\s+");
            if (parts.length >= 2) {
                rows.add(new Candidate(parts[0], parts[1], line.contains("[documented]")));
            }
        }
        assertTrue(rows.size() >= 10, "expected the scan's candidate list to parse, got " + rows.size() + " row(s) "
                + "— if the output format changed, this guard is reading nothing:\n" + output);
        return rows;
    }

    /** Every name in some Markdown file other than the ledger, as the scan itself scores "documented". */
    private static boolean namedInDocsOutsideTheLedger(String name) throws IOException {
        Pattern mention = Pattern.compile("\\b" + Pattern.quote(name) + "\\s*\\(|`" + Pattern.quote(name) + "`");
        try (Stream<Path> tree = Files.walk(REPO)) {
            for (Path md : tree.filter(p -> p.toString().endsWith(".md"))
                    .filter(p -> !p.equals(LEDGER))
                    .filter(p -> !p.toString().contains("/target/") && !p.toString().contains("/node_modules/"))
                    .toList()) {
                if (mention.matcher(Files.readString(md, StandardCharsets.UTF_8)).find()) {
                    return true;
                }
            }
        }
        return false;
    }

    @Test
    void nothingIsCalledDocumentedOnTheStrengthOfTheLedgerAlone() throws Exception {
        List<String> flaggedByTheLedgerOnly = new ArrayList<>();
        for (Candidate c : runScan()) {
            if (c.documented() && !namedInDocsOutsideTheLedger(c.name())) {
                flaggedByTheLedgerOnly.add(c.name() + " (" + c.file() + ")");
            }
        }

        assertEquals(List.of(), flaggedByTheLedgerOnly,
                "the scan marked these [documented] but no Markdown outside the audit ledger names them — the ledger "
                        + "is a record about the scan, not documentation of the system, so it must be excluded from "
                        + "doc scoring (see the script's module docstring)");
    }

    /**
     * The exclusion can only be doing work while the ledger actually names candidates. It names many today, in the
     * triage table; if it ever named none, the assertion above would pass with the exclusion deleted, and this guard
     * would be reporting on nothing.
     */
    @Test
    void theLedgerStillNamesCandidates() throws Exception {
        String ledger = Files.readString(LEDGER, StandardCharsets.UTF_8);
        List<String> named = new ArrayList<>();
        for (Candidate c : runScan()) {
            Matcher m = Pattern.compile("\\b" + Pattern.quote(c.name()) + "\\s*\\(|`" + Pattern.quote(c.name()) + "`")
                    .matcher(ledger);
            if (m.find()) {
                named.add(c.name());
            }
        }

        assertTrue(named.size() >= 3,
                "the audit ledger names " + named.size() + " current candidate(s) " + named + "; below that the "
                        + "exclusion is untested by the sibling assertion, which would then hold trivially");
    }
}
