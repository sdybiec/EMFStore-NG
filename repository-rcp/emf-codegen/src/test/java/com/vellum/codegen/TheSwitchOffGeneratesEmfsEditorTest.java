package com.vellum.codegen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * With the genmodel switch off, the Vellum templates generate EMF 2.43's editor plug-in exactly: every file, every
 * byte. This is what lets a genmodel use these templates and turn the Vellum parts on later, or never.
 */
class TheSwitchOffGeneratesEmfsEditorTest {

    @Test
    void everyGeneratedFileIsByteIdenticalToEmfs(@TempDir Path emf, @TempDir Path vellum) {
        Map<String, String> expected = EditorGeneration.withEmf(emf);
        Map<String, String> actual = EditorGeneration.withVellum(false, vellum);

        assertTrue(expected.keySet().stream().anyMatch(f -> f.endsWith("presentation/EXTLibraryEditor.java")),
                "EMF generated no editor, so the comparison would mean nothing: " + expected.keySet());
        assertEquals(expected.keySet(), actual.keySet());
        List<String> differing = expected.keySet().stream()
                .filter(file -> !expected.get(file).equals(actual.get(file))).toList();
        assertEquals(List.of(), differing, "files the switched-off Vellum templates generate differently from EMF's");
    }
}
