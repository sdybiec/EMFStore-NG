package com.vellum.codegen;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.eclipse.emf.codegen.ecore.generator.Generator;
import org.eclipse.emf.codegen.ecore.generator.GeneratorAdapterFactory;
import org.eclipse.emf.codegen.ecore.genmodel.GenAnnotation;
import org.eclipse.emf.codegen.ecore.genmodel.GenModel;
import org.eclipse.emf.codegen.ecore.genmodel.GenModelFactory;
import org.eclipse.emf.codegen.ecore.genmodel.GenModelPackage;
import org.eclipse.emf.codegen.ecore.genmodel.generator.GenBaseGeneratorAdapter;
import org.eclipse.emf.codegen.ecore.genmodel.generator.GenModelGeneratorAdapterFactory;
import org.eclipse.emf.common.util.BasicMonitor;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.xmi.impl.EcoreResourceFactoryImpl;

/**
 * Generates the EXTLibrary editor plug-in headlessly with EMF's {@code Generator} and a given adapter factory, into a
 * fresh directory, and reads back what was written. This is the precompiled route: the factory's adapters name
 * template classes. The sample genmodel's own dynamic templates are turned off here, in memory, since plain EMF
 * compiles none outside Eclipse; the plugin, which does, is what {@code RegeneratingTheSampleChangesNothingTest} runs.
 *
 * <p>The sample genmodel carries the Vellum switch, since the sample is generated with it on. Every generation here
 * starts from the switch <em>off</em>, by removing it, and {@code configure} turns it back on where a test wants it,
 * so "off" in a test name means off whatever the genmodel says.
 */
final class EditorGeneration {

    /** The sample genmodel this repository's EXTLibrary bundles are generated from. */
    static final Path GENMODEL = Path.of("../org.eclipse.emf.examples.library/model/extlibrary.genmodel");

    private static final String OUT_PROJECT = "vellum-codegen-out";

    private EditorGeneration() {
    }

    /** EMF's own templates. */
    static Map<String, String> withEmf(Path out) {
        return withEmf(genModel -> { }, out);
    }

    /** EMF's own templates, on the sample genmodel as {@code configure} leaves it. */
    static Map<String, String> withEmf(Consumer<GenModel> configure, Path out) {
        return generate(GenModelGeneratorAdapterFactory.DESCRIPTOR, configure, out);
    }

    /** The Vellum templates, with the genmodel switch on or off. */
    static Map<String, String> withVellum(boolean switchOn, Path out) {
        return withVellum(switchOn ? EditorGeneration::switchOn : genModel -> { }, out);
    }

    /** The Vellum templates, on the sample genmodel as {@code configure} leaves it. */
    static Map<String, String> withVellum(Consumer<GenModel> configure, Path out) {
        return generate(VellumGeneratorAdapterFactory.DESCRIPTOR, configure, out);
    }

    /** Annotates {@code genModel} with the switch, set to {@code value}. */
    static void annotate(GenModel genModel, String value) {
        GenAnnotation annotation = GenModelFactory.eINSTANCE.createGenAnnotation();
        annotation.setSource(VellumEditorTemplates.ANNOTATION_SOURCE);
        annotation.getDetails().put(VellumEditorTemplates.EDITOR_KEY, value);
        genModel.getGenAnnotations().add(annotation);
    }

    /** Turns the switch on. */
    static void switchOn(GenModel genModel) {
        annotate(genModel, VellumEditorTemplates.EDITOR_VELLUM);
    }

    static Map<String, String> generate(GeneratorAdapterFactory.Descriptor factory, Consumer<GenModel> configure,
                                        Path out) {
        ResourceSet resources = new ResourceSetImpl();
        resources.getResourceFactoryRegistry().getExtensionToFactoryMap().put("ecore", new EcoreResourceFactoryImpl());
        resources.getResourceFactoryRegistry().getExtensionToFactoryMap().put("genmodel", new EcoreResourceFactoryImpl());
        resources.getPackageRegistry().put(EcorePackage.eNS_URI, EcorePackage.eINSTANCE);
        resources.getPackageRegistry().put(GenModelPackage.eNS_URI, GenModelPackage.eINSTANCE);
        Map<URI, URI> uris = resources.getURIConverter().getURIMap();
        uris.put(URI.createPlatformResourceURI("/" + OUT_PROJECT + "/", false),
                URI.createFileURI(out.toAbsolutePath().toString() + "/"));
        URL ecoreModel = EcorePackage.class.getResource("/model/Ecore.genmodel");
        if (ecoreModel != null) {
            String base = ecoreModel.toString();
            uris.put(URI.createURI("platform:/plugin/org.eclipse.emf.ecore/"),
                    URI.createURI(base.substring(0, base.length() - "model/Ecore.genmodel".length())));
        }

        GenModel genModel = (GenModel) resources
                .getResource(URI.createFileURI(GENMODEL.toAbsolutePath().normalize().toString()), true)
                .getContents().get(0);
        genModel.reconcile();
        genModel.setCanGenerate(true);
        genModel.setEditorDirectory("/" + OUT_PROJECT + "/src");
        genModel.getGenAnnotations().removeIf(a -> VellumEditorTemplates.ANNOTATION_SOURCE.equals(a.getSource()));
        // The genmodel asks for dynamic templates, which the plugin compiles (RegeneratingTheSampleChangesNothingTest).
        // This is plain EMF, which compiles none outside Eclipse and would then skip the precompiled classes too, so
        // every template would generate nothing. What runs here is the precompiled route: the factory's classes.
        genModel.setDynamicTemplates(false);
        // On the genmodel: EMF's factory copies the genmodel's forceOverwrite over the generator's option whenever
        // the generator initializes, so setting the option did nothing (as it did nothing in the plugin, until
        // Cambium ca54028, now in ModelForge 1.0.0).
        genModel.setForceOverwrite(true);
        configure.accept(genModel);

        Generator generator = new Generator();
        generator.getAdapterFactoryDescriptorRegistry().addDescriptor(GenModelPackage.eNS_URI, factory);
        generator.getOptions().resourceSet = resources;
        generator.setInput(genModel);
        Diagnostic result = generator.generate(genModel, GenBaseGeneratorAdapter.EDITOR_PROJECT_TYPE, new BasicMonitor());
        if (result.getSeverity() >= Diagnostic.ERROR) {
            throw new IllegalStateException("generation failed: " + result);
        }
        return read(out);
    }

    /** Every file under {@code root}, by path relative to it. */
    static Map<String, String> read(Path root) {
        Map<String, String> files = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                files.put(root.relativize(file).toString().replace('\\', '/'),
                        new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return files;
    }
}
