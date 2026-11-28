package com.vellum.codegen;

import java.util.List;
import org.eclipse.emf.codegen.ecore.generator.GeneratorAdapterFactory;
import org.eclipse.emf.codegen.ecore.genmodel.GenModel;
import org.eclipse.emf.codegen.ecore.genmodel.GenPackage;
import org.eclipse.emf.codegen.ecore.genmodel.generator.GenModelGeneratorAdapter;
import org.eclipse.emf.common.util.Diagnostic;

/**
 * EMF's model adapter, generating the editor plug-in's manifest from the Vellum template, and refusing a switched-on
 * genmodel whose packages name no content type ({@link ContentTypeRequirement}) before any tier is written.
 */
public class VellumGenModelGeneratorAdapter extends GenModelGeneratorAdapter {

    public VellumGenModelGeneratorAdapter(GeneratorAdapterFactory factory) {
        super(factory);
    }

    /**
     * Refuses here, in the step EMF's {@code Generator} runs for every adapter before it generates anything, so the
     * precompiled route writes no file of any tier. The templates refuse too, but only when the editor tier is reached,
     * after the model and edit tiers have been written.
     *
     * <p><b>Thrown, not returned.</b> The {@code Generator} stops after this step only on a {@code CANCEL}, not on an
     * {@code ERROR} ({@code canContinue}), so an error diagnostic here refused nothing: every file was written and the
     * refusal arrived afterwards, which {@code AGenmodelWithoutAContentTypeIsRefusedTest} caught. And a {@code CANCEL}
     * reads as success to a caller that fails only on {@code ERROR}, as ModelForge's engine does. An exception stops the
     * generator at once, and every caller reports it.
     */
    @Override
    protected Diagnostic doPreGenerate(Object object, Object projectType) {
        if (object instanceof GenModel genModel && ContentTypeRequirement.switchedOn(genModel)) {
            List<GenPackage> missing = ContentTypeRequirement.missing(genModel);
            if (!missing.isEmpty()) {
                throw new IllegalStateException(ContentTypeRequirement.refusal(missing));
            }
        }
        return super.doPreGenerate(object, projectType);
    }

    @Override
    protected JETEmitterDescriptor[] getJETEmitterDescriptors() {
        JETEmitterDescriptor[] descriptors = super.getJETEmitterDescriptors().clone();
        descriptors[EDITOR_MANIFEST_MF_ID] =
                new JETEmitterDescriptor("editor/manifest.mfjet", VellumEditorTemplates.EDITOR_MANIFEST_MF);
        return descriptors;
    }
}
