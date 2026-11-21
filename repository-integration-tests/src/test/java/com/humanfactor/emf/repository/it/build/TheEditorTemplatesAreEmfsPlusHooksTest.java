package com.humanfactor.emf.repository.it.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The Vellum editor templates in {@code repository-rcp/emf-codegen/templates/} are EMF's own plus hook lines, and
 * nothing else. All Vellum code lives in the include files the hooks name.
 *
 * <p><b>Why it matters.</b> A copy that drifts from EMF's original by anything but its hooks stops being EMF's editor
 * with the switch off, and an EMF upgrade would then silently keep the old editor's code. Held to this, a re-sync is
 * mechanical (copy the new original, put the hook lines back) and the hooks are exactly the patch to offer EMF.
 *
 * <p><b>How.</b> Strip the hooks, hash, and compare with {@code templates/UPSTREAM.sha256}, which records EMF 2.43's
 * originals. The codegen module's own {@code TheRecordedUpstreamIsTheEmfOnTheClasspathTest} holds those hashes to the
 * EMF jar it builds against; between the two, a stripped copy is byte-identical to EMF's. This half runs here, in
 * CI, because the codegen module is run on demand and needs nothing but files.
 *
 * <p>A hook line is, alone on its line, an include of one of this directory's own files with {@code fail="silent"}
 * (an insert), or with {@code fail="alternative"} followed by {@code <%@ start%>}, EMF's lines, and {@code <%@ end%>}
 * (an override). An include of a file this directory does not hold is EMF's own hook and stays.
 */
class TheEditorTemplatesAreEmfsPlusHooksTest {

    private static final Pattern INCLUDE =
            Pattern.compile("<%@ include file=\"([^\"]+)\" fail=\"(silent|alternative)\"%>");

    /** How far an override's {@code <%@ end%>} may be from its {@code <%@ start%>}: a few of EMF's lines, never more. */
    private static final int LONGEST_OVERRIDE = 8;

    @Test
    void eachCopyIsItsOriginalOnceTheHooksAreTakenOut() throws IOException {
        Path templates = templates();
        Map<String, String> recorded = recorded(templates);
        assertFalse(recorded.isEmpty(), "UPSTREAM.sha256 records no templates, so this compares nothing");

        Map<String, String> stripped = new TreeMap<>();
        for (String template : recorded.keySet()) {
            stripped.put(template, sha256(strip(templates, template).getBytes(StandardCharsets.UTF_8)));
        }
        assertEquals(recorded, stripped, "a Vellum template copy differs from EMF's original by more than its hook "
                + "lines. Move the change into an include file, or, after an EMF upgrade, re-sync the copy and record "
                + "the new original in templates/UPSTREAM.sha256");
    }

    @Test
    void everyIncludeFileIsNamedByAHookAndEveryHookNamesOne() throws IOException {
        Path templates = templates();
        Set<String> named = new TreeSet<>();
        for (String template : recorded(templates).keySet()) {
            Path dir = templates.resolve(template).getParent();
            for (String line : Files.readAllLines(templates.resolve(template), StandardCharsets.UTF_8)) {
                Matcher include = INCLUDE.matcher(line);
                if (include.matches() && Files.isRegularFile(dir.resolve(include.group(1)))) {
                    named.add(templates.relativize(dir.resolve(include.group(1)).normalize()).toString()
                            .replace('\\', '/'));
                }
            }
        }
        Set<String> present = new TreeSet<>();
        try (Stream<Path> files = Files.walk(templates)) {
            files.filter(Files::isRegularFile)
                    .map(file -> templates.relativize(file).toString().replace('\\', '/'))
                    .filter(file -> file.endsWith("jetinc"))
                    .forEach(present::add);
        }
        assertTrue(present.size() >= 10, "found only " + present + "; the walk is not reaching the include files");
        assertEquals(present, named, "include files no hook names, or hooks naming no file");
    }

    /** {@code template}'s text with this directory's hook lines removed. */
    private static String strip(Path templates, String template) throws IOException {
        Path file = templates.resolve(template);
        String text = Files.readString(file, StandardCharsets.UTF_8);
        List<String> lines = new ArrayList<>(List.of(text.split("\n", -1)));
        List<String> kept = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            Matcher include = INCLUDE.matcher(lines.get(i));
            if (!include.matches() || !Files.isRegularFile(file.getParent().resolve(include.group(1)))) {
                kept.add(lines.get(i));
                continue;
            }
            if (include.group(2).equals("silent")) {
                continue;
            }
            assertEquals("<%@ start%>", lines.get(i + 1), template + ":" + (i + 2) + ": an override hook opens with "
                    + "<%@ start%> on the next line");
            int end = i + 2;
            while (end < lines.size() && !lines.get(end).equals("<%@ end%>")) {
                end++;
            }
            assertTrue(end < lines.size() && end - (i + 2) <= LONGEST_OVERRIDE, template + ":" + (i + 1)
                    + ": an override hook closes with <%@ end%> within " + LONGEST_OVERRIDE + " lines");
            kept.addAll(lines.subList(i + 2, end));
            i = end;
        }
        return String.join("\n", kept);
    }

    private static Map<String, String> recorded(Path templates) throws IOException {
        Map<String, String> recorded = new TreeMap<>();
        for (String line : Files.readAllLines(templates.resolve("UPSTREAM.sha256"), StandardCharsets.UTF_8)) {
            if (!line.isBlank() && !line.startsWith("#")) {
                String[] parts = line.split("\\s+", 2);
                recorded.put(parts[1], parts[0]);
            }
        }
        return recorded;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Path templates() {
        Path here = Paths.get("").toAbsolutePath();
        for (Path candidate = here; candidate != null; candidate = candidate.getParent()) {
            if (Files.isRegularFile(candidate.resolve("pom.xml"))
                    && Files.isDirectory(candidate.resolve("repository-client"))) {
                return candidate.resolve("repository-rcp/emf-codegen/templates");
            }
        }
        throw new IllegalStateException("repository root not found from " + here);
    }
}
