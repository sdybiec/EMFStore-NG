package com.vellum.tools.emfcodegen;

import java.io.File;
import org.eclipse.emf.codegen.ecore.generator.Generator;
import org.eclipse.emf.codegen.ecore.genmodel.GenModel;
import org.eclipse.emf.codegen.ecore.genmodel.GenModelPackage;
import org.eclipse.emf.codegen.ecore.genmodel.generator.GenBaseGeneratorAdapter;
import org.eclipse.emf.codegen.ecore.genmodel.generator.GenModelGeneratorAdapterFactory;
import org.eclipse.emf.common.util.BasicMonitor;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.plugin.EcorePlugin;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.xmi.impl.EcoreResourceFactoryImpl;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceFactoryImpl;

/**
 * Headless EMF code generator for the Extended Library sample. Runs the standard EMF {@link Generator} against
 * {@code model/extlibrary.genmodel} outside any Eclipse IDE, emitting the model, edit, and editor bundles exactly as
 * "Generate Model/Edit/Editor Code" would. This is the reproducible, scriptable replacement for hand-generating the
 * code in the IDE; see {@code repository-rcp/emf-codegen/pom.xml} for how to invoke it.
 *
 * <p>Args: {@code <genmodel-path> <output-root>}. The output root is the directory the three generated project
 * folders are created under (normally {@code repository-rcp/}); the platform-resource map binds each generated
 * project name to its folder there so the genmodel's {@code /<project>/src} directories resolve to real paths.
 */
public final class ExtLibraryGenerator {

    private static final String[] PROJECTS = {
            "org.eclipse.emf.examples.library",
            "org.eclipse.emf.examples.library.edit",
            "org.eclipse.emf.examples.library.editor",
    };

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: ExtLibraryGenerator <genmodel-path> <output-root>");
            System.exit(2);
        }
        File genmodelFile = new File(args[0]).getCanonicalFile();
        File outputRoot = new File(args[1]).getCanonicalFile();
        if (!genmodelFile.isFile()) {
            System.err.println("genmodel not found: " + genmodelFile);
            System.exit(2);
        }

        // --- Standalone EMF bootstrap (no OSGi): register packages and resource factories by hand. ---
        ResourceSet resourceSet = new ResourceSetImpl();
        Resource.Factory.Registry factories = resourceSet.getResourceFactoryRegistry();
        factories.getExtensionToFactoryMap().put("ecore", new EcoreResourceFactoryImpl());
        factories.getExtensionToFactoryMap().put("genmodel", new XMIResourceFactoryImpl());
        factories.getExtensionToFactoryMap().put(
                Resource.Factory.Registry.DEFAULT_EXTENSION, new XMIResourceFactoryImpl());
        resourceSet.getPackageRegistry().put(EcorePackage.eNS_URI, EcorePackage.eINSTANCE);
        resourceSet.getPackageRegistry().put(GenModelPackage.eNS_URI, GenModelPackage.eINSTANCE);

        // Bind each generated project name to a sibling directory under the output root so that the genmodel's
        // platform:/resource/<project>/src destinations resolve to real filesystem locations.
        for (String project : PROJECTS) {
            File dir = new File(outputRoot, project);
            dir.mkdirs();
            EcorePlugin.getPlatformResourceMap().put(
                    project, URI.createFileURI(dir.getAbsolutePath() + File.separator));
        }

        // --- Load the genmodel (its foreignModel ecore resolves lazily against the same resource set). ---
        URI genmodelUri = URI.createFileURI(genmodelFile.getPath());
        Resource genmodelResource = resourceSet.getResource(genmodelUri, true);
        GenModel genModel = (GenModel) genmodelResource.getContents().get(0);
        genModel.setCanGenerate(true);
        genModel.reconcile();

        Diagnostic sanity = genModel.diagnose();
        if (sanity.getSeverity() == Diagnostic.ERROR) {
            System.err.println("genmodel diagnosis failed: " + sanity);
            System.exit(1);
        }

        // --- Generate model, edit, and editor. ---
        Generator generator = new Generator();
        generator.getAdapterFactoryDescriptorRegistry().addDescriptor(
                GenModelPackage.eNS_URI, GenModelGeneratorAdapterFactory.DESCRIPTOR);
        generator.setInput(genModel);

        generate(generator, genModel, GenBaseGeneratorAdapter.MODEL_PROJECT_TYPE, "model");
        generate(generator, genModel, GenBaseGeneratorAdapter.EDIT_PROJECT_TYPE, "edit");
        generate(generator, genModel, GenBaseGeneratorAdapter.EDITOR_PROJECT_TYPE, "editor");

        System.out.println("Extended Library code generation complete.");
    }

    private static void generate(Generator generator, GenModel genModel, Object projectType, String label) {
        System.out.println("--- generating " + label + " ---");
        Diagnostic result = generator.generate(genModel, projectType, new BasicMonitor.Printing(System.out));
        if (result.getSeverity() == Diagnostic.ERROR) {
            throw new IllegalStateException(label + " generation failed: " + result);
        }
    }
}
