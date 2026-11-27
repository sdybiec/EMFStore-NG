package com.vellum.codegen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.codegen.maven.GenerationEngine;
import com.humanfactor.emf.codegen.maven.GenerationException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.eclipse.emf.codegen.ecore.genmodel.GenModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * With the Vellum switch on, a genmodel whose package names no content type is refused, on both routes and in the
 * same words ({@link ContentTypeRequirement}). Without a content type EMF declares the editor by file extension, and
 * the workbench finds a Vellum editor only through the content type that declares its model's namespace.
 *
 * <p>The genmodel is the sample's, with its one {@code contentTypeIdentifier} removed, copied beside its Ecore model.
 */
class AGenmodelWithoutAContentTypeIsRefusedTest {

    private static final String SAMPLE_ID = "contentTypeIdentifier=\"extendedLibrary\" ";

    /** The precompiled templates refuse in the generator's pre-generate step, so not one file is written. */
    @Test
    void thePrecompiledRouteRefusesBeforeWritingAnything(@TempDir Path out) throws IOException {
        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> EditorGeneration.withVellum(
                genModel -> {
                    EditorGeneration.switchOn(genModel);
                    genModel.getGenPackages().get(0).setContentTypeIdentifier(null);
                }, out));

        assertTrue(refused.getMessage().contains(expectedRefusal()), refused.getMessage());
        assertEquals(Map.of(), EditorGeneration.read(out), "the refusal came after something was written");
    }

    /**
     * The plugin with the factory, as the guide configures it for a build that takes the templates as a library: the
     * refusal stops the generator before the model tier too, since the factory's model adapter is the one that
     * refuses. Cambium's engine passes the refusal through as it is thrown, not as a {@code GenerationException}, and
     * Maven reports an unchecked exception from a plugin as a failed execution, so the build still fails with it.
     */
    @Test
    void thePluginWithTheFactoryRefusesBeforeWritingAnyTier(@TempDir Path work) throws IOException {
        Path genmodel = withoutTheContentType(work);
        Map<String, String> outputs = new TreeMap<>();
        for (String tier : List.of(GenerationEngine.MODEL, GenerationEngine.EDIT, GenerationEngine.EDITOR)) {
            outputs.put(tier, Files.createDirectories(work.resolve(tier.toLowerCase())).toString());
        }

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> GenerationEngine.run(
                genmodel.toString(), outputs, false, Map.of(), List.of(VellumGeneratorAdapterFactory.class.getName()),
                List.of(Path.of("target/classes").toAbsolutePath().toString()), true, warning -> { }));

        assertTrue(messages(refused).contains(expectedRefusal()), messages(refused));
        for (String output : outputs.values()) {
            assertEquals(Map.of(), EditorGeneration.read(Path.of(output)), "a tier was written before the refusal");
        }
    }

    /**
     * The template directory, as {@code -Pemf-regen} and the IDE use it, refuses from {@code vellum/switch.jetinc},
     * word for word as the precompiled route does: the template cannot call this module's Java, so the rule is written
     * twice and this is what holds the two together.
     */
    @Test
    void theTemplateDirectoryRefusesInTheSameWords(@TempDir Path work) throws IOException {
        Path genmodel = withoutTheContentType(work);
        Map<String, String> outputs = new TreeMap<>();
        outputs.put(GenerationEngine.EDITOR, work.resolve("editor").toString());
        Map<String, String> uriMappings = new TreeMap<>();
        uriMappings.put("platform:/resource/emf-codegen/", Path.of("").toAbsolutePath().toUri().toString());

        GenerationException refused = assertThrows(GenerationException.class, () -> GenerationEngine.run(
                genmodel.toString(), outputs, false, uriMappings, null, null, false, warning -> { }));

        assertTrue(messages(refused).contains(expectedRefusal()), messages(refused));
    }

    /** The switch off, nothing changes: EMF generates its own editor, declared by file extension, as it always has. */
    @Test
    void theSwitchOffRefusesNothing(@TempDir Path out) {
        Map<String, String> files = EditorGeneration.withEmf(
                genModel -> genModel.getGenPackages().get(0).setContentTypeIdentifier(null), out);

        assertFalse(files.isEmpty(), "EMF's own editor was not generated");
        String pluginXml = files.entrySet().stream().filter(e -> e.getKey().endsWith("plugin.xml"))
                .map(Map.Entry::getValue).findFirst().orElse("");
        assertTrue(pluginXml.contains("extensions=\"extlibrary\""), "EMF declares the editor by extension: " + pluginXml);
    }

    /** A package with a content type passes, and so the sample does: the rule asks for nothing it already has. */
    @Test
    void theSampleNamesItsContentTypeAndIsNotRefused() {
        assertEquals(List.of(), ContentTypeRequirement.missing(ContentTypeIdentifiers.load(EditorGeneration.GENMODEL)));
    }

    /**
     * The refusal for the sample without its content type, as {@link ContentTypeRequirement} words it: the template's
     * text is compared with this, so the two copies of the rule cannot drift apart in wording. The literal checks that
     * the sentence names the package and its namespace.
     */
    private static String expectedRefusal() {
        String refusal = ContentTypeRequirement.refusal(List.of(
                ContentTypeIdentifiers.load(EditorGeneration.GENMODEL).getGenPackages().get(0)));
        assertTrue(refusal.startsWith("The Vellum editor templates need a content type for every package with an"
                + " editor, and extlibrary (http:///org/eclipse/emf/examples/library/extlibrary.ecore/1.0.0) names"
                + " none: the workbench finds a Vellum editor through the content type that declares its model's"
                + " namespace."), refusal);
        return refusal;
    }

    /** The sample genmodel without its content type, beside a copy of its Ecore model; returns the genmodel. */
    static Path withoutTheContentType(Path directory) throws IOException {
        Path model = EditorGeneration.GENMODEL.getParent();
        String text = Files.readString(EditorGeneration.GENMODEL, StandardCharsets.UTF_8);
        assertTrue(text.contains(SAMPLE_ID), "the sample no longer names the content type this test removes");
        Path genmodel = directory.resolve("extlibrary.genmodel");
        Files.writeString(genmodel, text.replace(SAMPLE_ID, ""), StandardCharsets.UTF_8);
        Files.copy(model.resolve("extlibrary.ecore"), directory.resolve("extlibrary.ecore"));
        return genmodel;
    }

    private static String messages(Throwable thrown) {
        List<String> messages = new ArrayList<>();
        for (Throwable cause = thrown; cause != null; cause = cause.getCause()) {
            messages.add(String.valueOf(cause.getMessage()));
        }
        return String.join("\n", messages);
    }
}
