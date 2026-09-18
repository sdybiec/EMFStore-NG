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
 * Keeps [`deployment-sizing-and-tuning.md`] true, because nothing else would.
 *
 * <h2>Why this test exists at all</h2>
 * {@code docs/design/README.md} says it plainly: of every note in that directory, the one that has stayed exactly
 * true is the SDK cookbook, and <em>"it did so because a test reads it, and that is the only reason"</em>. The
 * sizing guide is the note most likely to be read by someone about to spend money on hardware, and the note whose
 * subject — constants in the server, parameters in a URL, benchmarks that get renamed — moves underneath it.
 * Writing it without a guard would produce a document that is accurate on the day it is written and quietly wrong
 * afterwards, which is worse for an operator than no document.
 *
 * <p>The guide is deliberately written to hold rules rather than numbers, so there is little here to check: the
 * measurements live in the javadoc of the benchmark that produced them. What is checked is the small set of
 * things it does assert about the code, plus one hazard that is a correctness matter rather than a documentation
 * one.
 */
@Tag("docs")
class SizingGuideTest {

    private static final String GUIDE = "docs/design/deployment-sizing-and-tuning.md";
    private static final String SHAPES = "docs/design/benchmark-harness-failure-shapes.md";
    private static final String LOCK_MANAGER =
            "repository-server/src/main/java/com/humanfactor/emf/repository/server/lock/LockManager.java";

    /**
     * Every file-backed H2 URL written anywhere in the documentation carries {@code WRITE_DELAY=0}.
     *
     * <h2>Why a repository-wide scan and not a line in the guide</h2>
     * This is the one item on the page that is not advice. H2's MVStore buffers by default, so a
     * {@code jdbc:h2:file:} URL without the parameter loses acknowledged commits on a hard stop — measured, tens
     * of thousands of them, with a short run reopening as an empty database. A reader who copies a URL out of any
     * note in this repository must not be able to copy a lossy one, and the URL they copy is as likely to come
     * from the RCP local-server note as from the sizing guide.
     *
     * <p>Scanned across all documentation rather than just the guide for exactly that reason: the defect was
     * originally found in {@code vellum-rcp-local-server-and-acl.md}, which is not a performance note and whose
     * author had no reason to think about MVStore's flush policy.
     */
    @Test
    void everyDocumentedFileBackedH2UrlIsDurable() throws IOException {
        Path root = repoRoot();
        // Judged per LINE rather than per URL token, for two reasons the first version of this check got wrong.
        // A URL is often assembled by concatenation — "jdbc:h2:file:" + dir + "/db;WRITE_DELAY=0" — so the token
        // ends at a quote with the parameter three fragments away; and prose legitimately names the bare scheme
        // while discussing it, as the requirement itself does. Asking whether the line carries the parameter
        // answers the first, and exempting a mention with no path after it answers the second.
        Pattern fileUrl = Pattern.compile("jdbc:h2:file:(?<path>[^\\s\"'`)}]*)");
        List<String> lossy = new ArrayList<>();
        for (Path doc : markdownFiles(root)) {
            List<String> lines = Files.readAllLines(doc, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                Matcher m = fileUrl.matcher(line);
                while (m.find()) {
                    boolean bareMention = m.group("path").isEmpty();
                    if (!bareMention && !line.contains("WRITE_DELAY=0")) {
                        lossy.add(RepoPaths.slashed(root.relativize(doc)) + ":" + (i + 1) + " — " + m.group());
                    }
                }
            }
        }
        assertEquals(List.of(), lossy,
                "a file-backed H2 URL in the documentation omits ;WRITE_DELAY=0. H2 buffers by default, so a "
                        + "deployment configured from this URL acknowledges commits and then loses them on a hard "
                        + "stop — measured at tens of thousands of acknowledged commits, with a short run "
                        + "reopening as an empty database. Vellum's client fsyncs its pending log per record, so "
                        + "a server that discards an acknowledged commit undoes that from the other end and "
                        + "nothing in the client can detect it. Add the parameter rather than the exemption: "
                        + lossy);
    }

    /**
     * Production code that builds a file-backed H2 URL includes the durability parameter.
     *
     * <h2>The hole this closes, which the sibling check left open</h2>
     * {@link #everyDocumentedFileBackedH2UrlIsDurable} scans documentation, and it found the
     * {@code ChildProcessLauncher} defect — but only <em>indirectly</em>, because a note happened to describe the
     * URL that launcher builds. A launcher no document mentioned would have passed. The check that matters is on
     * the code, and the doc scan is the weaker half of the pair rather than the strong one.
     *
     * <p>Scoped to production sources: a test or benchmark that wants a different write delay is choosing one
     * deliberately, and several here do, for reasons that have nothing to do with durability. Drawing the line at
     * {@code src/test} is a rule rather than an exemption list, which matters — a suppression list on a guard is
     * how the guard becomes noise, and one was deleted from this suite earlier for exactly that.
     *
     * <p>Note the Workbench is covered through delegation, not separately: {@code ChildProcessServerLauncher} in
     * the RCP app hands a data directory to {@code ChildProcessLauncher} and builds no URL of its own, so the one
     * fix serves both. That is worth knowing before someone adds a second builder.
     */
    @Test
    void everyProductionH2FileUrlBuiltInSourceIsDurable() throws IOException {
        Path root = repoRoot();
        List<String> lossy = new ArrayList<>();
        for (Path src : javaSources(root)) {
            String rel = RepoPaths.slashed(root.relativize(src));
            if (rel.contains("/src/test/")) {
                continue;
            }
            List<String> lines = Files.readAllLines(src, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                if (!lines.get(i).contains("\"jdbc:h2:file:")) {
                    continue;
                }
                // A URL is assembled across several lines, so the parameter is looked for in a window around the
                // literal rather than on its own line.
                String window = String.join("\n", lines.subList(Math.max(0, i - 2), Math.min(lines.size(), i + 6)));
                if (!window.contains("WRITE_DELAY=0")) {
                    lossy.add(rel + ":" + (i + 1));
                }
            }
        }
        assertEquals(List.of(), lossy,
                "production code builds a file-backed H2 URL without ;WRITE_DELAY=0. H2 buffers by default, so "
                        + "the server this configures acknowledges commits and loses them when the process is "
                        + "killed rather than closed — measured at tens of thousands of acknowledged commits. "
                        + "This is the check that matters; the documentation scan beside it found the original "
                        + "instance only because a note happened to describe the URL: " + lossy);
    }

    /**
     * The lease the guide quotes is the lease the server uses.
     *
     * <p>The one number the guide states outright, because a reader deciding whether a long sync is safe needs it
     * in front of them rather than behind a link. A number in prose beside a constant in code is the classic
     * drift, and the audit ledger records several of exactly this shape, so it is checked rather than trusted.
     */
    @Test
    void theGuidesQuotedLockLeaseMatchesTheServer() throws IOException {
        Path root = repoRoot();
        String source = Files.readString(root.resolve(LOCK_MANAGER), StandardCharsets.UTF_8);
        Matcher declared = Pattern.compile("DEFAULT_LEASE_MILLIS\\s*=\\s*([0-9_]+)").matcher(source);
        assertTrue(declared.find(), "LockManager no longer declares DEFAULT_LEASE_MILLIS; the guide's §8 quotes "
                + "a lease that now comes from somewhere else, so re-point this check before trusting the page");
        long millis = Long.parseLong(declared.group(1).replace("_", ""));
        long seconds = millis / 1_000;

        String guide = Files.readString(root.resolve(GUIDE), StandardCharsets.UTF_8);
        assertTrue(guide.contains("leased for **" + seconds + " seconds**"),
                "the sizing guide states a sync-lock lease that does not match LockManager.DEFAULT_LEASE_MILLIS, "
                        + "which is now " + millis + " ms (" + seconds + " s). An operator reads that number to "
                        + "decide whether a long sync is safe. Update the guide, not this test");
    }

    /**
     * Every benchmark the guide cites exists, and every gate it names is a real gate.
     *
     * <p>A guide is only as useful as its pointers: it holds rules and defers all its numbers to named
     * benchmarks, so a citation that no longer resolves takes the evidence with it. Class renames are ordinary —
     * several happened while this work was in progress — and this makes the rename cost visible in the same
     * commit rather than months later to whoever followed the pointer.
     */
    @Test
    void everyBenchmarkAndGateTheGuideCitesStillExists() throws IOException {
        Path root = repoRoot();
        String guide = Files.readString(root.resolve(GUIDE), StandardCharsets.UTF_8);
        List<String> missing = new ArrayList<>();

        Matcher cited = Pattern.compile("`([A-Z][A-Za-z0-9]*Test)(#[A-Za-z0-9]+)?`").matcher(guide);
        List<Path> sources = javaSources(root);
        while (cited.find()) {
            String type = cited.group(1);
            boolean found = sources.stream().anyMatch(p -> p.getFileName().toString().equals(type + ".java"));
            if (!found) {
                missing.add("benchmark " + type + " is cited but no such class exists");
            } else if (cited.group(2) != null) {
                String method = cited.group(2).substring(1);
                boolean hasMethod = sources.stream()
                        .filter(p -> p.getFileName().toString().equals(type + ".java"))
                        .anyMatch(p -> readQuietly(p).contains(" " + method + "("));
                if (!hasMethod) {
                    missing.add(type + "#" + method + " is cited but that class has no such method");
                }
            }
        }
        for (String gate : List.of("vellum.bench", "vellum.pg.url")) {
            if (guide.contains(gate) && !anySourceGatesOn(sources, gate)) {
                missing.add("gate -D" + gate + " is named but nothing in the tree gates on it");
            }
        }
        assertEquals(List.of(), missing,
                "the sizing guide points at evidence that has moved. It holds rules and defers every number to a "
                        + "named benchmark, so a citation that does not resolve takes the evidence with it and "
                        + "leaves an assertion an operator cannot check: " + missing);
    }

    /** The two notes reference each other; a reader who lands on either should be able to reach the other. */
    @Test
    void theGuideAndTheFailureShapesNoteReferenceEachOther() throws IOException {
        Path root = repoRoot();
        assertTrue(Files.readString(root.resolve(GUIDE), StandardCharsets.UTF_8)
                        .contains("benchmark-harness-failure-shapes.md"),
                "the sizing guide should send a reader who distrusts a benchmark to the failure-shapes note — "
                        + "every wrong conclusion this suite produced came from the harness, not the system");
        assertTrue(Files.readString(root.resolve(SHAPES), StandardCharsets.UTF_8)
                        .contains("deployment-sizing-and-tuning.md"),
                "the failure-shapes note should point back at the guide, which is what the corrected numbers "
                        + "were eventually used for");
    }

    private static boolean anySourceGatesOn(List<Path> sources, String gate) {
        return sources.stream().anyMatch(p -> readQuietly(p).contains("\"" + gate + "\""));
    }

    private static String readQuietly(Path p) {
        try {
            return Files.readString(p, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static List<Path> markdownFiles(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root.resolve("docs"))) {
            return paths.filter(p -> p.toString().endsWith(".md"))
                    .filter(p -> !RepoPaths.isBuildOutput(p))
                    .toList();
        }
    }

    private static List<Path> javaSources(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !RepoPaths.isBuildOutput(p))
                    .toList();
        }
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve(GUIDE))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("cannot locate the repository root from " + Path.of("").toAbsolutePath());
        }
        return dir;
    }
}
