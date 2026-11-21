package com.vellum.codegen;

import org.eclipse.emf.codegen.ecore.generator.GeneratorAdapterFactory;
import org.eclipse.emf.codegen.ecore.genmodel.generator.GenPackageGeneratorAdapter;

/** EMF's package adapter, generating the editor and its action-bar contributor from the Vellum templates. */
public class VellumGenPackageGeneratorAdapter extends GenPackageGeneratorAdapter {

    public VellumGenPackageGeneratorAdapter(GeneratorAdapterFactory factory) {
        super(factory);
    }

    @Override
    protected JETEmitterDescriptor[] getJETEmitterDescriptors() {
        JETEmitterDescriptor[] descriptors = super.getJETEmitterDescriptors().clone();
        descriptors[EDITOR_ID] =
                new JETEmitterDescriptor("editor/Editor.javajet", VellumEditorTemplates.EDITOR);
        descriptors[ACTION_BAR_CONTRIBUTOR_ID] = new JETEmitterDescriptor("editor/ActionBarContributor.javajet",
                VellumEditorTemplates.ACTION_BAR_CONTRIBUTOR);
        return descriptors;
    }
}
