package com.humanfactor.emf.repository.it.build;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The partitioning declaration's fingerprint is built in exactly one place.</b>
 *
 * <h2>The failure this exists for, which is the quiet kind</h2>
 *
 * A snapshot's partitioning is usable only when its stored fingerprint equals the project's current declaration's
 * — {@code SnapshotIndex.partitioningUnder} compares the two and hands out membership only on a match. Both sides
 * must therefore derive that string identically. If a reader were to build its own — a different separator,
 * unsorted features, a kept blank — the comparison would never succeed, <b>every</b> snapshot would read as
 * partitioned under a stale declaration, and every partition-scoped read would fall back to a whole-project one.
 *
 * <p>Nothing would fail. No test would go red, no log would say anything, and the feature would simply stop
 * working while continuing to return correct answers slowly. That is strictly worse than a crash and it is
 * invisible to every other guard in this repository, which is why it gets one of its own.
 *
 * <p>So this scans for the fingerprint's own syntax — the {@code "c="} and {@code ";f="} literals that only a
 * fingerprint builder has a reason to contain — and asserts that the only main-source file holding them is
 * {@link com.humanfactor.emf.repository.server.codec.CurrentPartitioning}, whose {@code fingerprintOf} is the
 * shared method. Tests may name the literal; a second <em>builder</em> is the defect.
 *
 * <p>It is a scan over source text, so it names no document and carries no {@code docs} tag.
 */
class TheDeclarationFingerprintHasOneSpellingTest {

    private static final Path REPO = Path.of("..").toAbsolutePath().normalize();

    /** The one file allowed to spell it. */
    private static final String OWNER = "CurrentPartitioning.java";

    /** Both halves of the syntax, so a partial copy is caught as readily as a whole one. */
    private static final List<String> SYNTAX = List.of("\"c=\"", "\";f=\"", "\";w=\"");

    @Test
    void only_one_main_source_file_builds_a_declaration_fingerprint() throws IOException {
        List<Path> mainSources = mainSources();

        // A scan that found no tree passes vacuously; this package's standing rule after the Windows
        // path-separator bug is to assert the walk before asserting anything about it.
        assertTrue(mainSources.size() > 500,
                "only " + mainSources.size() + " main sources found under " + REPO + ". The walk is looking in "
                        + "the wrong place and a clean result would mean nothing");

        List<String> spellers = new ArrayList<>();
        for (Path source : mainSources) {
            String text = Files.readString(source, StandardCharsets.UTF_8);
            if (SYNTAX.stream().anyMatch(text::contains)) {
                spellers.add(source.getFileName().toString());
            }
        }

        assertEquals(List.of(OWNER), spellers,
                "the declaration fingerprint's syntax appears in " + spellers + ". It belongs to "
                        + OWNER + "'s fingerprintOf and nothing else: a second builder that normalised the "
                        + "feature lists even slightly differently would make every stored assignment read as "
                        + "stale, every partition-scoped read fall back to a whole-project read, and nothing "
                        + "fail. Call the shared method instead of spelling it again");
    }

    /** Every {@code src/main/java} source in the repository, by path segment rather than by substring. */
    private static List<Path> mainSources() throws IOException {
        try (Stream<Path> tree = Files.walk(REPO)) {
            return tree.filter(p -> p.getFileName().toString().endsWith(".java"))
                    .filter(TheDeclarationFingerprintHasOneSpellingTest::isMainSource)
                    .sorted()
                    .toList();
        }
    }

    private static boolean isMainSource(Path path) {
        boolean src = false;
        boolean main = false;
        for (Path segment : path) {
            String name = segment.toString();
            if (name.equals("src")) {
                src = true;
            } else if (src && name.equals("main")) {
                main = true;
            } else if (name.equals("target")) {
                return false;
            }
        }
        return src && main;
    }
}
