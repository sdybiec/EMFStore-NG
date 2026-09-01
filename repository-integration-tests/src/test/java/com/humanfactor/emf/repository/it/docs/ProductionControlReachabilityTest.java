package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The reachability tier.</b> Every production class the production-readiness checklist names as evidence for a
 * "done" row must be reached by the rest of the production tree — or be listed below with a reason.
 *
 * <p>This exists because of a defect class this repository has produced repeatedly and cannot see any other way. A
 * control is written; a unit test constructs it directly and passes; a checklist row cites both and is ticked. The
 * control is never wired into the shipped server. <b>The passing test and the unreachable component are the same
 * observation</b> — a unit test brings its own subject, so it is green whether or not anything else in the system
 * ever calls the class. No amount of testing the control detects that the control is not installed.
 * {@code ResidencyRegistry.requireServable} was exactly this: documented as "called before serving a tenant",
 * with a sample call in the prose, and called by nothing.
 *
 * <h2>The rule</h2>
 * For each {@code ### PROD-nn} section, the {@code **Refs:**} line names classes. Those that resolve to a
 * {@code src/main} Java class must be named, <em>as code</em>, by at least one other production file.
 *
 * <p>Three exclusions are deliberate, and each was forced by a false pass or a false finding:
 * <ul>
 *   <li><b>Comments are not references.</b> A {@code {@link CircuitBreaker}} in a sibling's javadoc is a
 *       description, not a wire. All five of the classes this check found beyond the first measurement were
 *       mentioned in production files <em>only</em> from javadoc.</li>
 *   <li><b>String literals are not references.</b> {@code Retry} passed until literals were blanked, on the
 *       strength of the HTTP header {@code "Retry-After"} — a coincidence of spelling.</li>
 *   <li><b>Imports are not references.</b> An import exists to satisfy a {@code {@link}} as readily as a call.</li>
 * </ul>
 *
 * <h2>What this decides, and what it does not</h2>
 * It decides <b>non-isolation</b>, not reachability from {@code main}. A class two other unreached classes talk to
 * passes. That is a weaker claim than "the shipped system runs this", and it is stated here rather than implied
 * because a check whose limits are unwritten gets trusted past them. It is nevertheless the exact shape that caught
 * residency, and the measurement below says it earns its place: <b>12 of 52 checklist-cited production classes are
 * isolated — 23%</b>. A rule that fired on most of them would be reporting a category error, the way "every check
 * entry point must appear in a workflow" did at 55%; one that fired on none would be decorative.
 *
 * <h2>Why the list is pinned rather than filtered</h2>
 * Every isolated class is enumerated below with its reason, and the assertion is set equality. Both directions
 * matter. A <em>new</em> isolated class fails the build the day it is written, which is the point. And <em>paying
 * off</em> an entry also fails, forcing its removal — so the list can only shrink, and cannot quietly become the
 * place findings go to be forgotten. That is the failure mode the dead-API sweep already demonstrated one level up:
 * writing a finding into the audit ledger's triage table removed it from the next scan, so documenting a finding
 * un-found it.
 *
 * <p>The two kinds are held apart on purpose. {@link Kind#BY_DESIGN} is an answer: the class is a seam default, a
 * reference implementation, or an operator tool, and production calling it would be wrong. {@link Kind#UNWIRED} is
 * a debt: the checklist claims the behaviour and the code does not deliver it. Collapsing them into one "excluded"
 * list is how a finding becomes an exemption.
 */
class ProductionControlReachabilityTest {

    private static final Path REPO = Path.of("..").toAbsolutePath().normalize();
    private static final Path CHECKLIST = REPO.resolve("docs/design/production-readiness-checklist.md");

    private enum Kind {
        /** Isolated on purpose: production calling it would be a defect, not a fix. */
        BY_DESIGN,
        /** Isolated as a defect: a checklist row claims behaviour the shipped system does not install. */
        UNWIRED
    }

    private record Exclusion(Kind kind, String reason) { }

    /**
     * The isolated classes, each with the claim it does or does not contradict. Ordered by PROD row.
     *
     * <p>Removing an entry is how a debt is paid; adding one requires the same standard of evidence as these,
     * which is a reading of the checklist row against the code, not "the build was red".
     */
    private static final Map<String, Exclusion> EXPECTED = new LinkedHashMap<>();

    static {
        EXPECTED.put("SchemaMigrator", new Exclusion(Kind.UNWIRED,
                "PROD-02 calls it \"the single source of truth ... replacing the per-store CREATE TABLE IF NOT "
                        + "EXISTS\". Fourteen Jdbc* stores still issue their own DDL, nothing calls migrate(), and "
                        + "the schema_migrations ledger is written by no one but SchemaMigrator itself"));
        EXPECTED.put("EscrowRecoveryAgent", new Exclusion(Kind.BY_DESIGN,
                "the escrow custodian, holding the private key. Run out of band during recovery; a server that "
                        + "could call it would defeat the split-custody property escrow exists to provide"));
        EXPECTED.put("RecordingTracer", new Exclusion(Kind.BY_DESIGN,
                "PROD-07 ships a no-op tracer by default and expects the deployer to supply an OpenTelemetry "
                        + "adapter. This is the recording tracer tests assert against, and the template that "
                        + "adapter is written from"));
        EXPECTED.put("SecurityEventShipper", new Exclusion(Kind.UNWIRED,
                "PROD-08 claims \"security events shipped to a SIEM ... forwards denied key-opens and auth "
                        + "failures\". Its own javadoc says \"Wire it where those events originate\" — an "
                        + "instruction, not a description. Neither onKeyUsage nor onAuthFailure has a caller"));
        EXPECTED.put("RetentionExecutor", new Exclusion(Kind.UNWIRED,
                "PROD-09 and PROD-16 claim an archive-then-delete executor with a retention floor. Nothing "
                        + "constructs or schedules it, so no version is ever pruned by the shipped server"));
        EXPECTED.put("InMemoryArchiveSink", new Exclusion(Kind.BY_DESIGN,
                "ArchiveSink's javadoc names it \"the reference\"; a deployment supplies object storage or a WORM "
                        + "bucket. Keeping archived versions in the server's heap is not a production sink"));
        EXPECTED.put("CampaignRunner", new Exclusion(Kind.UNWIRED,
                "PROD-11 claims campaign orchestration, and PROD-18 that AdminControlApi ties campaign jobs "
                        + "together. The API reads and cancels jobs through JobStore; nothing runs one, so a "
                        + "campaign can be created and cancelled but never executes"));
        EXPECTED.put("Retry", new Exclusion(Kind.UNWIRED,
                "PROD-12 claims \"retry/backoff ... on DB and keyring/HSM calls\". No DB or keyring call is "
                        + "wrapped in it"));
        EXPECTED.put("CircuitBreaker", new Exclusion(Kind.UNWIRED,
                "PROD-12 claims circuit-breakers on the same calls. CircuitOpenException is likewise thrown by "
                        + "nothing, so no caller can be shed"));
        EXPECTED.put("FaultInjectingPersistenceProvider", new Exclusion(Kind.BY_DESIGN,
                "the PROD-15 chaos instrument. It is a decorator a test installs; a production path that reached "
                        + "it would be injecting faults into a live store"));
        EXPECTED.put("WormAuditLog", new Exclusion(Kind.UNWIRED,
                "PROD-16 claims a tamper-evident append-only audit trail with a retention floor. ServerLauncher "
                        + "wires JdbcAuditLog or InMemoryAuditLog; the WORM log is never the AuditLog in use, so "
                        + "the compliance guarantee holds only in its own unit test"));
        EXPECTED.put("AdminCli", new Exclusion(Kind.UNWIRED,
                "PROD-18 ships it as \"CLI over the admin API\". It has no main and no caller: execute() is a "
                        + "library method, and there is no way to run the CLI the row describes"));
    }

    // ---- corpus -----------------------------------------------------------------------------------------

    private static boolean isTest(Path p) {
        String s = p.toString();
        return s.contains("/src/test") || s.contains("/src/swt-test") || s.contains("-test/") || s.contains(".tests/");
    }

    private static final Set<String> SKIP_DIRS = Set.of("target", "node_modules", ".git", "dist", "installers");

    /** Every {@code src/main} Java file outside the skipped build/vendor trees. */
    private static List<Path> productionSources() throws IOException {
        try (var tree = Files.walk(REPO)) {
            return tree.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> {
                        for (Path part : REPO.relativize(p)) {
                            if (SKIP_DIRS.contains(part.toString())) {
                                return false;
                            }
                        }
                        return true;
                    })
                    .filter(p -> p.toString().contains("/src/main/"))
                    .filter(p -> !isTest(p))
                    .toList();
        }
    }

    /**
     * Strings first so a {@code //} inside {@code "http://…"} is not read as a line comment; both quote forms are
     * bounded to one line, because unbounded, a lone apostrophe in an English comment opens a char-literal match
     * that runs to the next apostrophe and swallows real declarations. That is not hypothetical — it is how the
     * dead-API sweep silently lost a method, and it was found by diffing the result sets, not by reading.
     */
    private static final Pattern COMMENT_OR_STRING = Pattern.compile(
            "\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'|/\\*.*?\\*/|//[^\\n]*", Pattern.DOTALL);

    private static String codeOnly(String text) {
        String blanked = COMMENT_OR_STRING.matcher(text).replaceAll(" ");
        StringBuilder out = new StringBuilder(blanked.length());
        for (String line : blanked.split("\n", -1)) {
            out.append(line.stripLeading().startsWith("import ") ? "" : line).append('\n');
        }
        return out.toString();
    }

    // ---- the checklist ----------------------------------------------------------------------------------

    private static final Pattern SECTION = Pattern.compile("^### (PROD-\\d+)");
    private static final Pattern BRACES = Pattern.compile("\\{([^}]*)}");
    private static final Pattern DOT_JAVA = Pattern.compile("(\\w+)\\.java");
    private static final Pattern BACKTICKED = Pattern.compile("`([^`]+)`");

    /**
     * Class names cited by each row's {@code Refs}, which are written either plainly ({@code chaos/Foo.java}) or
     * brace-expanded ({@code admin/{A,B,C}.java}). A Refs bullet wraps onto indented continuation lines.
     */
    private static Map<String, Set<String>> citedClasses() throws IOException {
        Map<String, Set<String>> cited = new TreeMap<>();
        String current = null;
        List<String> refs = new ArrayList<>();
        List<String> pending = new ArrayList<>();
        for (String line : Files.readString(CHECKLIST, StandardCharsets.UTF_8).split("\n", -1)) {
            Matcher header = SECTION.matcher(line);
            if (header.find()) {
                flush(cited, current, refs);
                current = header.group(1);
                refs = new ArrayList<>();
                pending = new ArrayList<>();
                continue;
            }
            if (current == null) {
                continue;
            }
            int marker = line.indexOf("Refs:**");
            if (marker >= 0) {
                pending = new ArrayList<>(List.of(line.substring(marker + "Refs:**".length())));
            } else if (!pending.isEmpty() && line.startsWith("  ") && !line.strip().startsWith("- ")) {
                pending.add(line);
            } else if (!pending.isEmpty()) {
                refs.add(String.join(" ", pending));
                pending = new ArrayList<>();
            }
        }
        if (!pending.isEmpty()) {
            refs.add(String.join(" ", pending));
        }
        flush(cited, current, refs);
        return cited;
    }

    private static void flush(Map<String, Set<String>> cited, String row, List<String> refs) {
        if (row == null) {
            return;
        }
        Set<String> names = cited.computeIfAbsent(row, k -> new LinkedHashSet<>());
        for (String chunk : refs) {
            Matcher lit = BACKTICKED.matcher(chunk);
            while (lit.find()) {
                String path = lit.group(1);
                Matcher group = BRACES.matcher(path);
                while (group.find()) {
                    for (String name : group.group(1).split(",")) {
                        if (name.strip().matches("\\w+")) {
                            names.add(name.strip());
                        }
                    }
                }
                Matcher plain = DOT_JAVA.matcher(BRACES.matcher(path).replaceAll(""));
                while (plain.find()) {
                    names.add(plain.group(1));
                }
            }
        }
    }

    // ---- the checks -------------------------------------------------------------------------------------

    @Test
    void everyCheckedRowsControlIsReachedByTheProductionTree() throws IOException {
        Map<String, Set<String>> cited = citedClasses();
        List<Path> sources = productionSources();

        Map<String, List<Path>> declaring = new LinkedHashMap<>();
        for (Path p : sources) {
            String file = p.getFileName().toString();
            declaring.computeIfAbsent(file.substring(0, file.length() - ".java".length()), k -> new ArrayList<>())
                    .add(p);
        }

        // Only names that resolve to a production class are in scope. A Refs line also cites test classes,
        // openapi.yaml, Dockerfile and prose, and none of those are subject to this rule.
        Map<String, Set<String>> inScope = new TreeMap<>();
        for (var row : cited.entrySet()) {
            for (String name : row.getValue()) {
                if (declaring.containsKey(name)) {
                    inScope.computeIfAbsent(name, k -> new LinkedHashSet<>()).add(row.getKey());
                }
            }
        }

        // Anti-vacuity, and the reason it is spelled out: every assertion below is satisfied by an empty scope.
        // A Refs format change, a renamed heading, or a broken brace expansion would silently retire this check,
        // and the build would stay green while the tier stopped existing. The tell is not that a check failed;
        // it is that a check said nothing.
        assertTrue(inScope.size() >= 40,
                "expected the checklist's Refs to resolve to production classes, found " + inScope.size()
                        + " — the parser, not the tree, is the likely defect");
        assertTrue(sources.size() >= 300,
                "expected to find the production sources, found " + sources.size());

        Map<Path, String> bodies = new LinkedHashMap<>();
        for (Path p : sources) {
            try {
                bodies.put(p, codeOnly(Files.readString(p, StandardCharsets.UTF_8)));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        Map<String, Set<String>> isolated = new TreeMap<>();
        int reached = 0;
        for (var entry : inScope.entrySet()) {
            String name = entry.getKey();
            Set<Path> own = Set.copyOf(declaring.get(name));
            Pattern use = Pattern.compile("\\b" + Pattern.quote(name) + "\\b");
            boolean found = bodies.entrySet().stream()
                    .anyMatch(b -> !own.contains(b.getKey()) && use.matcher(b.getValue()).find());
            if (found) {
                reached++;
            } else {
                isolated.put(name, entry.getValue());
            }
        }

        // The other half of the anti-vacuity pair. The check above proves the scope is populated; this proves the
        // referrer scan resolves something, so that "nothing is isolated" cannot be produced by a scan that
        // matches everything.
        assertTrue(reached >= 20,
                "expected most checklist-cited classes to be reached, found " + reached + " of " + inScope.size()
                        + " — the referrer scan, not the tree, is the likely defect");

        List<String> unexpected = new ArrayList<>();
        for (var found : isolated.entrySet()) {
            if (!EXPECTED.containsKey(found.getKey())) {
                unexpected.add(found.getKey() + " (" + String.join(", ", found.getValue()) + ") is cited as "
                        + "evidence for a done row and is named by no other production file");
            }
        }
        List<String> stale = new ArrayList<>();
        for (var expected : EXPECTED.entrySet()) {
            if (!isolated.containsKey(expected.getKey())) {
                stale.add(expected.getKey() + " is now reached by the production tree — delete its entry from "
                        + "EXPECTED, and if its kind was UNWIRED, say so in the checklist row");
            }
        }

        List<String> problems = new ArrayList<>(unexpected);
        problems.addAll(stale);
        assertEquals(List.of(), problems,
                "the production-readiness checklist cites a control the shipped system does not reach. A unit "
                        + "test on that control passes either way — that is the defect this tier exists to see. "
                        + "Wire it, or add it to EXPECTED with the claim it contradicts");
    }

    /**
     * The debt can only shrink. Without this, an {@code UNWIRED} entry could be added as readily as removed, and
     * the pinned list would be a place to put findings rather than a record of them.
     */
    @Test
    void theUnwiredDebtDoesNotGrow() {
        long unwired = EXPECTED.values().stream().filter(e -> e.kind() == Kind.UNWIRED).count();
        assertTrue(unwired <= 8,
                "the unwired-control debt is " + unwired + ", above the recorded high-water mark of 8. Adding a "
                        + "control the shipped system does not reach is the defect; lowering this number as each "
                        + "is wired is the ratchet");
        assertTrue(EXPECTED.values().stream().anyMatch(e -> e.kind() == Kind.BY_DESIGN),
                "expected the by-design exclusions to be distinguishable from the debt");
    }

    /** Every entry carries a reason a reader can check, so the list cannot decay into a list of names. */
    @Test
    void everyExclusionExplainsItself() {
        List<String> problems = new ArrayList<>();
        EXPECTED.forEach((name, exclusion) -> {
            if (exclusion.reason().length() < 60) {
                problems.add(name + ": the reason is too short to be a reason");
            }
            if (exclusion.kind() == Kind.UNWIRED && !exclusion.reason().contains("PROD-")) {
                problems.add(name + ": an unwired control must name the checklist row that claims it");
            }
        });
        assertEquals(List.of(), problems, "exclusions without a checkable justification");
    }
}
