package com.vellum.codegen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The sample editor bundle is what the Vellum templates generate: regenerating it in place, through JMerge, the way
 * {@code -Pemf-regen} does, changes no Java file by a byte.
 *
 * <p>This is phase 5's invariant ({@code vellum-aware-generated-editor.md}). The editor's Vellum members are
 * {@code @generated}, so the templates own them: a template change that is not regenerated into the sample, or a hand
 * edit to a generated member, fails here rather than surviving until the next regeneration silently reverts it.
 * {@code TheSwitchOnGeneratesTheSampleEditorTest} compares a fresh generation with the sample; this one is stronger,
 * since it also covers the user-doc text and {@code @generated NOT} members that JMerge carries over.
 *
 * <p>It regenerates over a copy, never the bundle itself, with the switch as the genmodel sets it.
 */
class RegeneratingTheSampleChangesNothingTest {

    private static final Path EDITOR_SRC = Path.of("../org.eclipse.emf.examples.library.editor/src");

    @Test
    void regeneratingTheEditorBundleInPlaceChangesNoJavaFile(@TempDir Path project) throws IOException {
        Map<String, String> committed = javaUnder(EDITOR_SRC);
        assertTrue(committed.size() >= 4, "found only " + committed.keySet() + " under " + EDITOR_SRC);
        copy(EDITOR_SRC, project.resolve("src"));

        Map<String, String> regenerated = new TreeMap<>();
        EditorGeneration.withVellum(EditorGeneration::switchOn, project).forEach((file, content) -> {
            if (file.startsWith("src/") && file.endsWith(".java")) {
                regenerated.put(file.substring("src/".length()), content);
            }
        });

        assertEquals(committed.keySet(), regenerated.keySet(), "the generator and the bundle disagree on the files");
        List<String> changed = committed.keySet().stream()
                .filter(file -> !committed.get(file).equals(regenerated.get(file))).toList();
        assertEquals(List.of(), changed, "regenerating the sample in place changes these files; regenerate it with\n"
                + "  mvn -f repository-rcp/emf-codegen/pom.xml -Pemf-regen process-classes -Demf.checkStaleness=false\n"
                + "or, for a hand edit, mark the member @generated NOT");
    }

    private static Map<String, String> javaUnder(Path root) {
        Map<String, String> files = new TreeMap<>();
        EditorGeneration.read(root).forEach((file, content) -> {
            if (file.endsWith(".java")) {
                files.put(file, content);
            }
        });
        return files;
    }

    private static void copy(Path from, Path to) throws IOException {
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path source : walk.toList()) {
                Path target = to.resolve(from.relativize(source).toString());
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(source, target);
                }
            }
        }
    }
}
