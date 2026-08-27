package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every {@code spec §N.M} citation in the Java source must name a section that exists.
 *
 * <p>There are <b>two</b> specifications and both number their sections independently: this repository's
 * server-and-protocol spec ({@code docs/EMFStore-NG-Specification.md}) and the client-side
 * {@code docs/design/vellum-offline-client.md}. Both have a §4, a §6, a §9 and a §10, so a citation that names no
 * document is ambiguous — and the codebase resolved it the wrong way in <b>61 javadoc citations across 45
 * files</b>, every
 * one of which named a section only the offline-client document has. A reader who followed one landed in a
 * specification that had no such section, with nothing to say so.
 *
 * <p>The fix was to make the citations say which document ({@code offline-client spec §…}); this keeps them
 * that way. A citation is a promise that a reader can check, and this is the cheapest possible way to keep it.
 */
class SpecCitationTest {

    private static final Pattern CITATION =
            Pattern.compile("\\b(offline-client spec|spec)\\s+§\\s?([0-9]+(?:\\.[0-9]+)*)");

    private static final Pattern HEADING = Pattern.compile("(?m)^#{2,6}\\s+([0-9]+(?:\\.[0-9]+)*)");

    @Test void everySpecCitationInTheSourceNamesASectionThatExists() {
        Set<String> serverSpec = sectionsOf(repoRoot().resolve("docs/EMFStore-NG-Specification.md"));
        Set<String> offlineSpec = sectionsOf(repoRoot().resolve("docs/design/vellum-offline-client.md"));
        assertTrue(serverSpec.size() > 20 && offlineSpec.size() > 20,
                "both specifications must parse into sections; got " + serverSpec.size() + " / " + offlineSpec.size());

        List<String> dangling = new ArrayList<>();
        for (Path source : javaSources()) {
            String text = read(source);
            Matcher m = CITATION.matcher(text);
            while (m.find()) {
                boolean offline = m.group(1).startsWith("offline");
                String section = m.group(2);
                if (!(offline ? offlineSpec : serverSpec).contains(section)) {
                    String other = (offline ? serverSpec : offlineSpec).contains(section)
                            ? "  (it exists in the other specification - did you mean "
                              + (offline ? "\"spec S" : "\"offline-client spec S") + section + "\"?)"
                            : "";
                    dangling.add(source.getFileName() + ": \"" + m.group(1) + " S" + section + "\"" + other);
                }
            }
        }
        assertTrue(dangling.isEmpty(),
                dangling.size() + " spec citation(s) name a section their document does not have. Two "
                        + "specifications number their sections independently, so a citation has to say which "
                        + "one it means:\n  " + String.join("\n  ", dangling));
    }

    /** The header that tells a reader the two documents exist must stay in the one they are most likely to open. */
    @Test void theServerSpecWarnsThatASecondSpecificationExists() {
        String spec = read(repoRoot().resolve("docs/EMFStore-NG-Specification.md"));
        assertTrue(spec.contains("There are two specifications"),
                "docs/EMFStore-NG-Specification.md must keep the note explaining that the offline-client "
                        + "specification numbers its own sections — without it, `offline-client spec §6.5` is "
                        + "just as confusing as the bare form it replaced.");
        assertTrue(spec.contains("design/vellum-offline-client.md"),
                "that note must link the other specification");
    }

    // ---- the filesystem -----------------------------------------------------------------------------------------

    private static Set<String> sectionsOf(Path doc) {
        Set<String> sections = new LinkedHashSet<>();
        Matcher m = HEADING.matcher(read(doc));
        while (m.find()) {
            String num = m.group(1);
            sections.add(num);
            String[] parts = num.split("\\.");
            for (int i = 1; i < parts.length; i++) {           // a parent of a declared subsection is addressable
                sections.add(String.join(".", java.util.Arrays.copyOfRange(parts, 0, i)));
            }
        }
        return sections;
    }

    private static List<Path> javaSources() {
        List<Path> sources = new ArrayList<>();
        try (Stream<Path> tree = Files.walk(repoRoot())) {
            tree.filter(p -> p.getFileName().toString().endsWith(".java"))
                    .filter(p -> !p.toString().contains("/target/"))
                    .filter(p -> !p.toString().contains("/node_modules/"))
                    .sorted()
                    .forEach(sources::add);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot walk the repository", e);
        }
        assertTrue(sources.size() > 100, "expected to find the Java sources, found " + sources.size());
        return sources;
    }

    private static Path repoRoot() {
        try {
            // …/repository-integration-tests/target/test-classes → the repo root is three parents up.
            Path testClasses = Path.of(
                    SpecCitationTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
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
