package com.vellum.codegen;

import org.eclipse.emf.codegen.ecore.generator.GeneratorAdapterFactory;
import org.eclipse.emf.codegen.ecore.genmodel.generator.GenModelGeneratorAdapter;

/** EMF's model adapter, generating the editor plug-in's manifest from the Vellum template. */
public class VellumGenModelGeneratorAdapter extends GenModelGeneratorAdapter {

    public VellumGenModelGeneratorAdapter(GeneratorAdapterFactory factory) {
        super(factory);
    }

    @Override
    protected JETEmitterDescriptor[] getJETEmitterDescriptors() {
        JETEmitterDescriptor[] descriptors = super.getJETEmitterDescriptors().clone();
        descriptors[EDITOR_MANIFEST_MF_ID] =
                new JETEmitterDescriptor("editor/manifest.mfjet", VellumEditorTemplates.EDITOR_MANIFEST_MF);
        return descriptors;
    }
}
