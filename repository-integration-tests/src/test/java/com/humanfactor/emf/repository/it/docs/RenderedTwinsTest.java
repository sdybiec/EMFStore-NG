package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Guards the one-page HTML twins in {@code docs/design/rendered/} against their Markdown sources.
 *
 * <p>The twins are hand-authored <em>adaptations</em>, not generated output — they carry deks, kickers and
 * bespoke SVG diagrams that appear nowhere in the notes — so nothing can regenerate them, and for years nothing
 * detected a note moving ahead of one. This test is that detector: {@code rendered.lock} records the SHA-256 each
 * source note had when the pair was last reviewed together, and a mismatch fails the build naming both files.
 *
 * <p>It proves drift, not correctness. Clearing a failure means reading the note's diff and bringing the
 * rendering into line before re-locking the row; re-locking alone defeats the guard, because a hash in that file
 * is a claim that a human compared the two.
 */
@Tag("docs")
class RenderedTwinsTest {

    @Test void everyRenderingIsLockedToItsSource() {
        Map<String, Lock> locks = readLock();
        Set<String> rendered = renderedPages();

        List<String> unlocked = rendered.stream().filter(p -> !locks.containsKey(p)).sorted().toList();
        assertTrue(unlocked.isEmpty(),
                "rendered page(s) with no row in rendered.lock: " + unlocked
                        + " - add a row (page\\tsource\\tsha256) so the page is guarded.");

        List<String> orphans = locks.keySet().stream().filter(p -> !rendered.contains(p)).sorted().toList();
        assertTrue(orphans.isEmpty(),
                "rendered.lock rows with no page on disk: " + orphans + " - delete the stale row(s).");
    }

    @Test void noSourceHasMovedAheadOfItsRendering() {
        List<String> drifted = new ArrayList<>();
        readLock().forEach((page, lock) -> {
            Path source = repoRoot().resolve(lock.source());
            if (!Files.exists(source)) {
                drifted.add(page + " -> " + lock.source() + " (source is missing)");
                return;
            }
            String actual = sha256(source);
            if (!actual.equals(lock.sha256())) {
                drifted.add(page + " -> " + lock.source() + "\n"
                        + "        locked at " + lock.sha256() + "\n"
                        + "        now       " + actual);
            }
        });
        if (!drifted.isEmpty()) {
            fail("""
                    %d design note(s) have changed since their rendered twin was last reviewed against them:

                    %s

                    The twins are hand-authored adaptations, so nothing regenerates them. For each pair:
                      1. read the note's diff since the rendering's last commit;
                      2. correct anything in docs/design/rendered/<page> that the note now contradicts;
                      3. re-lock that row in docs/design/rendered/rendered.lock to the note's new hash.
                    Re-locking without step 2 defeats this guard.
                    """.formatted(drifted.size(), String.join("\n\n", drifted)));
        }
    }

    @Test void theIndexListsExactlyThePagesOnDisk() {
        String readme = read(renderedDir().resolve("README.md"));
        Set<String> linked = new TreeSet<>();
        Matcher m = Pattern.compile("\\(([a-z0-9-]+\\.html)\\)").matcher(readme);
        while (m.find()) {
            linked.add(m.group(1));
        }
        assertEquals(new TreeSet<>(renderedPages()), linked,
                "docs/design/rendered/README.md must link every page in the directory and no others");
    }

    /**
     * The guard is only worth its build time if it actually fails — so watch it fail. Corrupting one locked hash
     * must be reported, and the report must name the page a reader has to go and fix.
     */
    @Test void aSourceThatMovedIsReportedAgainstItsPage() {
        Map<String, Lock> locks = readLock();
        String page = "vellum-sdk.html";
        Lock real = locks.get(page);
        assertTrue(real != null, "expected " + page + " in rendered.lock");

        Map<String, Lock> tampered = new LinkedHashMap<>(locks);
        tampered.put(page, new Lock(real.source(), "0".repeat(64)));

        String report = driftReport(tampered);
        assertTrue(report.contains(page), "the report must name the drifted page, was: " + report);
        assertTrue(report.contains(real.source()), "the report must name the source note, was: " + report);
        assertTrue(report.contains(sha256(repoRoot().resolve(real.source()))),
                "the report must show the hash to re-lock to, was: " + report);

        assertEquals("", driftReport(locks), "the real lock file must be clean");
    }

    /** A lock row naming a note that no longer exists is drift too, not a silent pass. */
    @Test void aVanishedSourceIsDriftNotASilentPass() {
        Map<String, Lock> tampered = new LinkedHashMap<>(readLock());
        tampered.put("ghost.html", new Lock("docs/design/no-such-note.md", "0".repeat(64)));
        assertTrue(driftReport(tampered).contains("source is missing"),
                "a missing source must be reported");
    }

    @Test void theLockFileIsWellFormed() {
        readLock().forEach((page, lock) -> {
            assertTrue(page.endsWith(".html"), "not a rendering: " + page);
            assertTrue(lock.source().startsWith("docs/") && lock.source().endsWith(".md"),
                    "source must be a repo-relative Markdown path, was: " + lock.source());
            assertTrue(lock.sha256().matches("[0-9a-f]{64}"), "not a sha256: " + lock.sha256());
        });
        assertThrows(IllegalStateException.class, () -> parseLock("only-two\tcolumns"),
                "a malformed row must fail loudly rather than be skipped");
    }

    // ---- the drift check itself, shared by the guard and its fault injection ------------------------------------

    private static String driftReport(Map<String, Lock> locks) {
        List<String> drifted = new ArrayList<>();
        locks.forEach((page, lock) -> {
            Path source = repoRoot().resolve(lock.source());
            if (!Files.exists(source)) {
                drifted.add(page + " -> " + lock.source() + " (source is missing)");
            } else if (!sha256(source).equals(lock.sha256())) {
                drifted.add(page + " -> " + lock.source() + " - now " + sha256(source));
            }
        });
        return String.join("\n", drifted);
    }

    // ---- the lock file ------------------------------------------------------------------------------------------

    private record Lock(String source, String sha256) {}

    private static Map<String, Lock> readLock() {
        return parseLock(read(renderedDir().resolve("rendered.lock")));
    }

    private static Map<String, Lock> parseLock(String text) {
        Map<String, Lock> locks = new LinkedHashMap<>();
        for (String line : text.split("\n")) {
            String row = line.strip();
            if (row.isEmpty() || row.startsWith("#")) {
                continue;
            }
            String[] cols = row.split("\t");
            if (cols.length != 3) {
                throw new IllegalStateException("rendered.lock row must be page<TAB>source<TAB>sha256, was: " + row);
            }
            locks.put(cols[0], new Lock(cols[1], cols[2]));
        }
        return locks;
    }

    // ---- the filesystem -----------------------------------------------------------------------------------------

    private static Set<String> renderedPages() {
        try (Stream<Path> files = Files.list(renderedDir())) {
            Set<String> pages = new LinkedHashSet<>();
            files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".html")).sorted().forEach(pages::add);
            return pages;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list " + renderedDir(), e);
        }
    }

    private static Path renderedDir() {
        return repoRoot().resolve("docs/design/rendered");
    }

    private static Path repoRoot() {
        try {
            // …/repository-integration-tests/target/test-classes → the module root is two parents up.
            Path testClasses = Path.of(
                    RenderedTwinsTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return testClasses.getParent().getParent().getParent();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException("cannot locate the test-classes directory", e);
        }
    }

    /**
     * The note's content hash, with line endings normalised to LF first.
     *
     * <p>The lock exists to catch a note whose <em>prose</em> moved ahead of its rendered twin, and a newline
     * convention is not prose. Hashing raw bytes made the guard report every locked row as drifted on any checkout
     * that rewrote the files — Git for Windows does that by default, and the repository now pins LF in
     * {@code .gitattributes} for exactly this reason. On an LF tree the normalised bytes <em>are</em> the raw bytes,
     * so no row needed re-locking and the guard is no weaker: two notes differing by anything but line endings still
     * hash apart.
     */
    private static String sha256(Path file) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            String source = new String(Files.readAllBytes(file), StandardCharsets.UTF_8).replace("\r\n", "\n");
            byte[] digest = sha.digest(source.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the JDK", e);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file, e);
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
