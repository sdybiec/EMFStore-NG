package com.humanfactor.emf.repository.it.cookbook;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Runs every cookbook recipe end to end (so each is genuinely compiled + tested) and asserts the doc's quoted code
 * blocks are byte-for-byte the recipe regions in {@link Cookbook} — the "quote the compiled source" discipline made
 * mechanical, so prose and code cannot drift (golden-paths note §Option 5).
 */
class CookbookTest {

    @Test void singleUserEdit(@TempDir Path root) {
        assertNotNull(Cookbook.singleUserEdit(root));
    }

    @Test void twoUserCollaboration(@TempDir Path a, @TempDir Path b) {
        assertEquals("a modern translation", Cookbook.twoUserCollaboration(a, b));
    }

    @Test void resolveAConflict(@TempDir Path a, @TempDir Path b) {
        assertEquals("Bob's title", Cookbook.resolveAConflict(a, b));
    }

    @Test void onboardEmfModel() {
        assertEquals("Dune", Cookbook.onboardEmfModel(bookMetamodel()));
    }

    @Test void liveCoEditing() throws InterruptedException {
        assertEquals("live edit", Cookbook.liveCoEditing("live-doc"));
    }

    @Test void attachAFile() {
        assertArrayEquals("…pretend cover-image bytes…".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                Cookbook.attachAFile("blob-doc"));
    }

    @Test void browseAndRevertHistory() {
        assertEquals("first edition", Cookbook.browseAndRevertHistory("history-doc"));
    }

    /** The anti-drift guard: each doc code block equals its source region verbatim. */
    @Test void docBlocksMatchTheCompiledRecipes() {
        Map<String, String> source = regionsOf(read(cookbookSource()));
        Map<String, String> doc = docBlocks(read(cookbookDoc()));
        assertEquals(source.keySet(), doc.keySet(),
                "every recipe region must appear in the cookbook doc, and vice versa");
        for (String id : source.keySet()) {
            assertEquals(source.get(id), doc.get(id),
                    "cookbook doc block '" + id + "' has drifted from Cookbook.java — re-quote the region");
        }
    }

    // ---- metamodel for the EMF recipe ---------------------------------------------------------------------------

    private static EPackage bookMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/cookbook");
        lib.setNsPrefix("lib");
        EClass book = f.createEClass();
        book.setName("Book");
        EAttribute title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        book.getEStructuralFeatures().add(title);
        lib.getEClassifiers().add(book);
        return lib;
    }

    // ---- region / doc-block extraction --------------------------------------------------------------------------

    private static final Pattern REGION =
            Pattern.compile("// #region (\\S+)\\n(.*?)\\n\\s*// #endregion \\1", Pattern.DOTALL);
    private static final Pattern DOC_BLOCK =
            Pattern.compile("<!-- recipe: (\\S+) -->\\s*\\n```java\\n(.*?)\\n```", Pattern.DOTALL);

    /** Extract each {@code // #region id … // #endregion id} body, dedented to its minimal indentation. */
    private static Map<String, String> regionsOf(String java) {
        Map<String, String> out = new LinkedHashMap<>();
        Matcher m = REGION.matcher(java);
        while (m.find()) {
            out.put(m.group(1), dedent(m.group(2)));
        }
        return out;
    }

    private static Map<String, String> docBlocks(String markdown) {
        Map<String, String> out = new LinkedHashMap<>();
        Matcher m = DOC_BLOCK.matcher(markdown);
        while (m.find()) {
            out.put(m.group(1), stripTrailing(m.group(2)));
        }
        return out;
    }

    /** Remove the common leading indentation from every non-blank line, and trailing whitespace. */
    private static String dedent(String block) {
        List<String> lines = block.lines().toList();
        int min = Integer.MAX_VALUE;
        for (String line : lines) {
            if (!line.isBlank()) {
                min = Math.min(min, line.length() - line.stripLeading().length());
            }
        }
        int indent = min == Integer.MAX_VALUE ? 0 : min;
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            out.add(line.isBlank() ? "" : stripTrailingWhitespace(line.substring(indent)));
        }
        return String.join("\n", out).strip();
    }

    private static String stripTrailing(String block) {
        List<String> out = new ArrayList<>();
        for (String line : block.lines().toList()) {
            out.add(line.isBlank() ? "" : stripTrailingWhitespace(line));
        }
        return String.join("\n", out).strip();
    }

    private static String stripTrailingWhitespace(String s) {
        int end = s.length();
        while (end > 0 && Character.isWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(0, end);
    }

    // ---- locate the source + doc from the compiled class location -----------------------------------------------

    private static Path moduleRoot() {
        try {
            // …/repository-integration-tests/target/test-classes → module root is two parents up.
            Path testClasses = Path.of(Cookbook.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return testClasses.getParent().getParent();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException("cannot locate the test-classes directory", e);
        }
    }

    private static Path cookbookSource() {
        return moduleRoot().resolve("src/test/java/com/humanfactor/emf/repository/it/cookbook/Cookbook.java");
    }

    private static Path cookbookDoc() {
        return moduleRoot().getParent().resolve("docs/design/vellum-sdk-cookbook.md");
    }

    private static String read(Path p) {
        try {
            return Files.readString(p);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + p, e);
        }
    }
}
