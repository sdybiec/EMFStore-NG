package com.vellum.codegen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * With the genmodel switch on, the templates generate the editor the sample carries by hand: the phase 2 shape of
 * {@code EXTLibraryEditor}, {@code EXTLibraryActionBarContributor} and the editor's manifest, which the workbench
 * suite's {@code VellumEditorContract} holds to what "Vellum-aware" means.
 *
 * <p>The two Java files are compared without comments, which is where the hand edits explain themselves and the
 * template does not, and with imports and members compared as sets, because JMerge keeps a hand-added member where it
 * was added. Everything else, every statement of every member, has to match. The manifest has to match byte for byte.
 */
class TheSwitchOnGeneratesTheSampleEditorTest {

    private static final Path SAMPLE = Path.of("../org.eclipse.emf.examples.library.editor");
    private static final String PRESENTATION = "src/org/eclipse/emf/examples/extlibrary/presentation/";

    @Test
    void theEditorIsTheSamplesHandEditedOne(@TempDir Path out) throws IOException {
        Map<String, String> generated = EditorGeneration.withVellum(true, out);
        for (String file : List.of("EXTLibraryEditor.java", "EXTLibraryActionBarContributor.java")) {
            String committed = Files.readString(SAMPLE.resolve(PRESENTATION + file), StandardCharsets.ISO_8859_1);
            JavaShape expected = JavaShape.of(committed);
            JavaShape actual = JavaShape.of(generated.get(PRESENTATION + file));
            assertTrue(expected.members().size() >= 15 && expected.imports().size() >= 15,
                    file + ": parsed only " + expected.members().size() + " members and " + expected.imports().size()
                            + " imports from the sample, so the comparison would look at almost nothing");
            assertEquals(expected.imports(), actual.imports(), file + ": imports");
            assertEquals(expected.members(), actual.members(), file + ": members");
        }
    }

    @Test
    void theManifestIsTheSamplesByteForByte(@TempDir Path out) throws IOException {
        Map<String, String> generated = EditorGeneration.withVellum(true, out);
        assertEquals(Files.readString(SAMPLE.resolve("META-INF/MANIFEST.MF"), StandardCharsets.ISO_8859_1),
                generated.get("META-INF/MANIFEST.MF"));
    }

    /** A Java file's imports and top-level members, without comments or blank lines. */
    record JavaShape(TreeSet<String> imports, TreeSet<String> members) {

        static JavaShape of(String source) {
            String code = source.replaceAll("(?s)/\\*.*?\\*/", "");
            TreeSet<String> imports = new TreeSet<>();
            TreeSet<String> members = new TreeSet<>();
            List<String> member = new ArrayList<>();
            int depth = 0;
            for (String raw : code.split("\r?\n")) {
                String line = raw.strip();
                if (line.isEmpty() || line.startsWith("//")) {
                    continue;
                }
                if (depth == 0) {
                    if (line.startsWith("import ")) {
                        imports.add(line);
                    }
                    depth += braces(line);
                    continue;
                }
                member.add(line);
                depth += braces(line);
                if (depth == 1 && (line.endsWith("}") || line.endsWith(";"))) {
                    members.add(String.join("\n", member));
                    member.clear();
                }
            }
            return new JavaShape(imports, members);
        }

        private static int braces(String line) {
            String code = line.replaceAll("\"(\\\\.|[^\"\\\\])*\"", "\"\"").replaceAll("'(\\\\.|[^'\\\\])'", "''");
            return (int) code.chars().filter(c -> c == '{').count() - (int) code.chars().filter(c -> c == '}').count();
        }
    }
}
