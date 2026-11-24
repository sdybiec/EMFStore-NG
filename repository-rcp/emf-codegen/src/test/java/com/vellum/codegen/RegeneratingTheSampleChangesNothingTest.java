package com.vellum.codegen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.codegen.maven.GenerationEngine;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The sample bundles are what their genmodel generates: regenerating all three in place, through the plugin's own
 * engine and JMerge, exactly as {@code -Pemf-regen} does, changes no Java file by a byte.
 *
 * <p>This is phase 5's invariant ({@code vellum-aware-generated-editor.md}). The genmodel sets {@code dynamicTemplates}
 * with {@code templateDirectory="/emf-codegen/templates"}, so the editor comes from this module's Vellum templates,
 * compiled by the plugin, and the model and edit tiers from EMF's own. The editor's Vellum members are
 * {@code @generated}, so the templates own them: a template change that is not regenerated into the sample, or a hand
 * edit to a generated member, fails here rather than surviving until the next regeneration silently reverts it. The
 * {@code @generated NOT} members of the model tier are what JMerge must carry over.
 *
 * <p>{@code TheSwitchOnGeneratesTheSampleEditorTest} holds the other route, the precompiled classes this module also
 * ships, to the same editor.
 *
 * <p>It regenerates over copies, never the bundles themselves.
 */
class RegeneratingTheSampleChangesNothingTest {

    private static final Map<String, Path> BUNDLES = new LinkedHashMap<>();

    static {
        BUNDLES.put(GenerationEngine.MODEL, Path.of("../org.eclipse.emf.examples.library/src"));
        BUNDLES.put(GenerationEngine.EDIT, Path.of("../org.eclipse.emf.examples.library.edit/src"));
        BUNDLES.put(GenerationEngine.EDITOR, Path.of("../org.eclipse.emf.examples.library.editor/src"));
    }

    @Test
    void regeneratingTheBundlesInPlaceChangesNoJavaFile(@TempDir Path copies) throws Exception {
        Map<String, String> outputs = new TreeMap<>();
        Map<String, Map<String, String>> committed = new TreeMap<>();
        for (Map.Entry<String, Path> bundle : BUNDLES.entrySet()) {
            Map<String, String> java = javaUnder(bundle.getValue());
            assertTrue(java.size() >= 4, "found only " + java.keySet() + " under " + bundle.getValue());
            committed.put(bundle.getKey(), java);
            Path copy = copies.resolve(bundle.getKey().toLowerCase());
            copy(bundle.getValue(), copy);
            outputs.put(bundle.getKey(), copy.toString());
        }

        // As -Pemf-regen maps it: the genmodel's templateDirectory is a workspace path, /emf-codegen/templates.
        Map<String, String> uriMappings = new TreeMap<>();
        uriMappings.put("platform:/resource/emf-codegen/", Path.of("").toAbsolutePath().toUri().toString());
        List<String> warnings = new ArrayList<>();
        GenerationEngine.run(EditorGeneration.GENMODEL.toAbsolutePath().normalize().toString(), outputs, false,
                uriMappings, null, null, false, warnings::add);
        assertEquals(List.of(), warnings);

        List<String> changed = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> tier : committed.entrySet()) {
            Map<String, String> regenerated = javaUnder(Path.of(outputs.get(tier.getKey())));
            assertEquals(tier.getValue().keySet(), regenerated.keySet(),
                    "the generator and the " + tier.getKey() + " bundle disagree on the files");
            tier.getValue().forEach((file, content) -> {
                if (!content.equals(regenerated.get(file))) {
                    changed.add(tier.getKey() + ": " + file);
                }
            });
        }
        assertEquals(List.of(), changed, "regenerating the sample in place changes these files; regenerate it with\n"
                + "  mvn -f repository-rcp/emf-codegen/pom.xml -Pemf-regen generate-sources -Demf.checkStaleness=false\n"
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
