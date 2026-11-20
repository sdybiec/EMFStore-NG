package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.vellum.rcp.ui.changetree.ElementIcons;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.edit.provider.AdapterFactoryItemDelegator;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.ui.provider.ExtendedImageRegistry;
import org.eclipse.jface.resource.ImageDescriptor;

/**
 * The EMF-backed {@link ElementIcons} for the change tree (drill-down {@code vellum-rcp-commit-update-dialogs.md} §2):
 * resolves a model-element <em>type</em> name to the metamodel's own icon through the EMF.Edit item providers. It finds
 * the {@link EClass} by name across the workbench's {@linkplain WorkbenchMetamodels registered metamodels} and asks a
 * {@link ComposedAdapterFactory} — built over the <b>generated</b> item-provider registry — for its image.
 *
 * <p>So a metamodel that ships generated {@code .edit} code shows its real per-type icons; a dynamic/reflective
 * metamodel (loaded from a bare {@code .ecore}) has no generated provider, so this returns {@code null} and the change
 * tree keeps its generic element icon. Installed into {@link com.vellum.rcp.ui.changetree.ElementTypeIcons} by
 * {@link MetamodelStartup}.
 */
public final class EmfElementIcons implements ElementIcons {

    private final ComposedAdapterFactory adapterFactory =
            new ComposedAdapterFactory(ComposedAdapterFactory.Descriptor.Registry.INSTANCE);
    private final AdapterFactoryItemDelegator delegator = new AdapterFactoryItemDelegator(adapterFactory);

    @Override
    public ImageDescriptor iconFor(String type) {
        EClass eClass = findEClass(type);
        if (eClass == null || eClass.isAbstract() || eClass.isInterface()) {
            return null;
        }
        try {
            EObject prototype = EcoreUtil.create(eClass);
            Object image = delegator.getImage(prototype); // null when no generated item provider is registered
            return image == null ? null : ExtendedImageRegistry.getInstance().getImageDescriptor(image);
        } catch (RuntimeException unavailable) {
            return null; // cannot instantiate / adapt — fall back to the generic element icon
        }
    }

    /** An item provider's image (a URL or a composed image) as an icon, through EMF.Edit's own image registry. */
    @Override
    public ImageDescriptor imageFor(Object image) {
        return ExtendedImageRegistry.getInstance().getImageDescriptor(image);
    }

    /** The first {@link EClass} named {@code type} among the workbench's registered metamodels, or {@code null}. */
    private static EClass findEClass(String type) {
        MetamodelRegistry registry = WorkbenchMetamodels.registry();
        for (String nsUri : registry.registeredNsUris()) {
            EPackage metamodel = registry.resolve(nsUri).orElse(null);
            if (metamodel != null && metamodel.getEClassifier(type) instanceof EClass eClass) {
                return eClass;
            }
        }
        return null;
    }
}
