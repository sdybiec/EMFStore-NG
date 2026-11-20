package com.vellum.workbench.tests;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;

import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.emf.VellumReflectiveItemProviderAdapterFactory;
import com.humanfactor.emf.repository.clientkit.samples.SampleLibrary;
import com.vellum.workbench.emf.ReflectiveModelEditor;
import org.eclipse.emf.common.notify.AdapterFactory;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.provider.ITreeItemContentProvider;
import org.eclipse.emf.edit.provider.ItemProviderAdapter;
import org.eclipse.emf.examples.extlibrary.presentation.EXTLibraryEditor;
import org.junit.Test;

/**
 * <b>Both workbench editors adapt a dynamic model through the factory that can remove a feature-map row.</b>
 *
 * <p>Reported from the workbench: in the Gutenberg library, clicking any borrowed or returned book threw
 * {@code ClassCastException} out of EMF.Edit's {@code factorRemoveCommand}. The defect is EMF's, and the behaviour is
 * tested where the fix lives, in {@code repository-clientkit-emf}'s {@code AFeatureMapRowOfADynamicModelCanBeRemovedTest}.
 * This is the wiring: the Extended Library editor, which the report came from, and the reflective model editor, each
 * asked which factory adapts a library of the sample's own metamodel, loaded from its {@code .ecore} as the workbench
 * loads it.
 */
public final class BothWorkbenchEditorsAdaptADynamicModelForRemovalTest {

    @Test
    public void bothWorkbenchEditorsUseIt() {
        MetamodelRegistry registry = new MetamodelRegistry();
        new SampleLibrary().register(registry);
        EPackage pkg = registry.resolve(SampleLibrary.LIBRARY_NS).orElseThrow();
        EObject library = EcoreUtil.create((EClass) pkg.getEClassifier("Library"));

        ComposedAdapterFactory reflective = ReflectiveModelEditor.newAdapterFactory();
        try {
            assertSame("the reflective model editor", VellumReflectiveItemProviderAdapterFactory.class,
                    factoryAdapting(reflective, library).getClass());
        } finally {
            reflective.dispose();
        }
        AdapterFactory generated = new EXTLibraryEditor().getAdapterFactory();
        assertSame("the Extended Library editor, which the report came from",
                VellumReflectiveItemProviderAdapterFactory.class, factoryAdapting(generated, library).getClass());
    }

    private static AdapterFactory factoryAdapting(AdapterFactory editors, EObject dynamic) {
        Object provider = editors.adapt(dynamic, ITreeItemContentProvider.class);
        assertNotNull("nothing adapts the dynamic library", provider);
        return ((ItemProviderAdapter) provider).getAdapterFactory();
    }
}
