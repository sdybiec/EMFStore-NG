package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * No source or documentation file may contain a raw control byte, because a single one makes the whole file
 * invisible to every text tool.
 *
 * <p>Three files here held a literal {@code NUL}, used deliberately as a key separator
 * ({@code origin + '\0' + username}). {@code file(1)} called them {@code data}; {@code grep} called them
 * <em>binary</em> and printed "binary file matches" instead of the line. The consequence is not theoretical:
 * during this audit a repo-wide name index silently skipped {@code PresenceHub} <b>twice</b>, and both times
 * the conclusion drawn was "this type does not exist". Code search, linters, review tools and diff viewers
 * take the same shortcut.
 *
 * <p>The fix costs nothing and keeps the behaviour exactly: write the escape ({@code '\}{@code u0000'}) rather
 * than the byte. javac produces the same char; every tool can now read the file.
 */
class SourceIsTextTest {

    /** Extensions whose files a human reads and a text tool is expected to search. */
    private static final Set<String> TEXT = Set.of(
            ".java", ".ts", ".tsx", ".js", ".md", ".xml", ".yml", ".yaml", ".json", ".properties", ".ecore");

    /** Directories that hold build output, dependencies or packaged binaries rather than sources. */
    private static final List<String> NOT_SOURCE = List.of(
            "/target/", "/node_modules/", "/dist/", "/installers/", "/.git/", "/build/");

    @Test void noTextFileContainsARawControlByte() {
        List<String> offenders = new ArrayList<>();
        for (Path file : textFiles()) {
            byte[] bytes = readBytes(file);
            for (int i = 0; i < bytes.length; i++) {
                int b = bytes[i] & 0xFF;
                // Everything below 0x20 except tab (9), LF (10) and CR (13) makes grep call the file binary.
                if (b < 9 || (b > 13 && b < 32) || (b > 10 && b < 13)) {
                    offenders.add(repoRoot().relativize(file) + " holds byte 0x%02X at offset %d".formatted(b, i));
                    break;
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                offenders.size() + " file(s) contain a raw control byte, which makes grep, code search, linters "
                        + "and review tools treat the whole file as binary and skip it silently. Write the "
                        + "escape instead — for NUL, '\\u0000' compiles to the same char:\n  "
                        + String.join("\n  ", offenders));
    }

    // ---- the filesystem -----------------------------------------------------------------------------------------

    private static List<Path> textFiles() {
        List<Path> files = new ArrayList<>();
        try (Stream<Path> tree = Files.walk(repoRoot())) {
            tree.filter(Files::isRegularFile)
                    .filter(p -> {
                        String s = p.toString();
                        return NOT_SOURCE.stream().noneMatch(s::contains);
                    })
                    .filter(p -> {
                        String n = p.getFileName().toString();
                        int dot = n.lastIndexOf('.');
                        return dot > 0 && TEXT.contains(n.substring(dot));
                    })
                    .sorted()
                    .forEach(files::add);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot walk the repository", e);
        }
        assertTrue(files.size() > 500, "expected to find the source tree, found " + files.size() + " files");
        return files;
    }

    private static Path repoRoot() {
        try {
            // …/repository-integration-tests/target/test-classes → the repo root is three parents up.
            Path testClasses = Path.of(
                    SourceIsTextTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return testClasses.getParent().getParent().getParent();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException("cannot locate the test-classes directory", e);
        }
    }

    private static byte[] readBytes(Path p) {
        try {
            return Files.readAllBytes(p);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + p, e);
        }
    }
}
