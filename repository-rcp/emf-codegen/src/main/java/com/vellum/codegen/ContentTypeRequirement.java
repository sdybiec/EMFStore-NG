package com.vellum.codegen;

import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.codegen.ecore.genmodel.GenAnnotation;
import org.eclipse.emf.codegen.ecore.genmodel.GenModel;
import org.eclipse.emf.codegen.ecore.genmodel.GenPackage;

/**
 * With the Vellum switch on, every package that gets an editor must name a content type.
 *
 * <h2>Why</h2>
 * The workbench finds a model's editor through the content type whose describer declares the model's namespace
 * ({@code vellum-rcp-emf-onboarding.md} §4.1). EMF's model template writes that content type, with
 * {@code <parameter name="namespace" value="nsURI"/>}, only when the package has a {@code contentTypeIdentifier}, and
 * its editor template binds the editor to it only then; otherwise the editor is declared by file extension, which says
 * nothing about a namespace. The switch marks exactly the editors worth finding: one generated without it cannot
 * record a live model and is replaced by the reflective editor when it opens.
 *
 * <h2>Which packages</h2>
 * This genmodel's own packages, nested ones included, that have a concrete class (EMF generates an editor for no
 * other) and a namespace (without one the describer has nothing to declare, so no identifier would help).
 *
 * <h2>Where it is held</h2>
 * Twice, deliberately. The templates' {@code vellum/switch.jetinc} refuses in the IDE and in a build that compiles the
 * template directory, where no Java of this module runs; {@link VellumGenModelGeneratorAdapter} refuses for the
 * precompiled templates before any tier is written. Both word the refusal as {@link #refusal} does, and
 * {@code AGenmodelWithoutAContentTypeIsRefusedTest} holds the two to the same text.
 */
public final class ContentTypeRequirement {

    private ContentTypeRequirement() {
    }

    /** Whether {@code genModel} carries the Vellum switch, as {@code vellum/switch.jetinc} reads it. */
    public static boolean switchedOn(GenModel genModel) {
        GenAnnotation annotation = genModel.getGenAnnotation(VellumEditorTemplates.ANNOTATION_SOURCE);
        return annotation != null && VellumEditorTemplates.EDITOR_VELLUM
                .equals(annotation.getDetails().get(VellumEditorTemplates.EDITOR_KEY));
    }

    /** {@code genModel}'s own packages, nested ones after their parent, in the order the genmodel file holds them. */
    public static List<GenPackage> packages(GenModel genModel) {
        List<GenPackage> packages = new ArrayList<>(genModel.getGenPackages());
        for (int index = 0; index < packages.size(); index++) {
            packages.addAll(index + 1, packages.get(index).getNestedGenPackages());
        }
        return packages;
    }

    /** Whether {@code genPackage} gets an editor that a namespace can find, and so needs a content type. */
    public static boolean needsContentType(GenPackage genPackage) {
        return genPackage.hasConcreteClasses() && genPackage.hasTargetNamespace();
    }

    /** The packages that need a content type and name none. */
    public static List<GenPackage> missing(GenModel genModel) {
        List<GenPackage> missing = new ArrayList<>();
        for (GenPackage genPackage : packages(genModel)) {
            String identifier = genPackage.getContentTypeIdentifier();
            if (needsContentType(genPackage) && (identifier == null || identifier.isEmpty())) {
                missing.add(genPackage);
            }
        }
        return missing;
    }

    /** The refusal for {@code missing}, word for word what {@code vellum/switch.jetinc} throws. */
    public static String refusal(List<GenPackage> missing) {
        StringBuilder names = new StringBuilder();
        for (GenPackage genPackage : missing) {
            names.append(names.length() == 0 ? "" : ", ")
                    .append(genPackage.getPackageName()).append(" (").append(genPackage.getNSURI()).append(")");
        }
        return "The Vellum editor templates need a content type for every package with an editor, and " + names
                + " names none: the workbench finds a Vellum editor through the content type that declares its"
                + " model's namespace. Set contentTypeIdentifier on the genPackage, or run"
                + " com.vellum.codegen.ContentTypeIdentifiers on the genmodel (docs/vellum-generated-editor-guide.md).";
    }
}
