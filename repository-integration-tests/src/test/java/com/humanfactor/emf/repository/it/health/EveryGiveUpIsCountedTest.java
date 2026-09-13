package com.humanfactor.emf.repository.it.health;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Every retry loop that gives up reports that it gave up.</b>
 *
 * <p>{@code retriesExhausted} is the one counter an operator should alert on: every other failure the client
 * counts is a condition it handles, and this is the client stopping. A counter like that is only as good as its
 * least-wired call site, and this tree has four separate retry loops — the SDK's locked sync, the neutral handle's
 * push, the EMF handle's push and sync — because each must own a loop for a real reason.
 *
 * <h2>Why a scan and not four tests</h2>
 * The duplicated-loop defect is already in this tree's history: {@code EmfWorkspaceProject.push} kept its own
 * fixed-attempt retry after {@code WorkspaceProject.push} was fixed, and survived precisely because <b>two copies
 * of a loop are two chances to hold a defect and one place people remember to fix.</b> A behavioural test per site
 * has the same shape as the defect: it covers the loops somebody thought of.
 *
 * <p>This covers the loops that exist, including ones written after it. A fifth loop added tomorrow fails here
 * until it reports, which is the property four tests cannot have.
 *
 * <p>It proves wiring, not correctness — that each give-up site has a report beside it, not that the report is the
 * right one. {@code EveryClientCounterHasAProductionWriterTest} makes the neighbouring claim about the counter's
 * existence, and {@code ClientHealthTest} about what the events mean.
 */
class EveryGiveUpIsCountedTest {

    /** How far above the throw a report may sit and still plainly belong to it. */
    private static final int WINDOW = 6;

    /**
     * The call, with its open paren and without its arguments.
     *
     * <p>Matching {@code recordRetriesExhausted()} — empty parens and all — is what this test did first, and it
     * named two sites that do report. A loop reaches the counter by whatever route its owner has: a handle for one
     * project calls the controller directly, while an SDK holding several must say <em>which</em> project gave up,
     * so its overload takes a name. Both are reports. <b>A scan that pins the argument list is asserting a calling
     * convention, not the property it set out to check</b> — and it fails on correct code, which is the shape of
     * defect that gets a guard deleted rather than fixed.
     */
    private static final String REPORT = "recordRetriesExhausted(";

    /** The declaration is not a call. Excluded so a method defined just above a throw cannot answer for it. */
    private static final String DECLARATION = "void " + REPORT;

    @Test
    void everySyncNotConvergedThrowReportsRetriesExhaustedFirst() {
        List<Path> sources = productionSources();
        assertTrue(sources.size() >= 100,
                "the scan read only " + sources.size() + " production sources, too few to be this tree — it is "
                        + "looking in the wrong place, and a clean result would mean nothing");

        List<String> sites = new ArrayList<>();
        List<String> unreported = new ArrayList<>();
        for (Path source : sources) {
            List<String> lines = read(source);
            for (int i = 0; i < lines.size(); i++) {
                if (!lines.get(i).contains("new SyncNotConvergedException(")) {
                    continue;
                }
                String site = source.getFileName() + ":" + (i + 1);
                sites.add(site);
                boolean reported = false;
                for (int back = Math.max(0, i - WINDOW); back < i; back++) {
                    String above = lines.get(back);
                    if (above.contains(REPORT) && !above.contains(DECLARATION)) {
                        reported = true;
                        break;
                    }
                }
                if (!reported) {
                    unreported.add(site);
                }
            }
        }

        // The population floor matters as much as the emptiness assertion: "no unreported site" is trivially true
        // of no sites at all, and a scan whose regex stopped matching would report exactly that.
        assertTrue(sites.size() >= 4,
                "found only " + sites.size() + " give-up site(s); this tree has at least four separate retry "
                        + "loops, so the scan is no longer finding them and its clean result is meaningless");
        assertEquals(List.of(), unreported,
                "retry loop(s) that give up without counting it. Owning a loop means owning the duty to report "
                        + "its exhaustion — the counter an operator alerts on is only as good as its least-wired "
                        + "site: " + unreported);
    }

    private static List<String> read(Path file) {
        try {
            return Files.readAllLines(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Every production Java file in the tree — the loops are not confined to one module. */
    private static List<Path> productionSources() {
        List<Path> sources = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(repoRoot())) {
            walk.filter(p -> p.getFileName().toString().endsWith(".java"))
                    .filter(p -> segments(p).contains("main"))
                    .filter(p -> !segments(p).contains("target"))
                    .forEach(sources::add);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return sources;
    }

    /** Segment-wise, not {@code contains("/src/main/")}: that substring never matches where the separator is not /. */
    private static List<String> segments(Path path) {
        List<String> names = new ArrayList<>();
        for (Path segment : path) {
            names.add(segment.toString());
        }
        return names;
    }

    private static Path repoRoot() {
        Path here = Paths.get("").toAbsolutePath();
        for (Path candidate = here; candidate != null; candidate = candidate.getParent()) {
            if (Files.isRegularFile(candidate.resolve("pom.xml"))
                    && Files.isDirectory(candidate.resolve("repository-client"))) {
                return candidate;
            }
        }
        throw new IllegalStateException("repository root not found from " + here);
    }
}
