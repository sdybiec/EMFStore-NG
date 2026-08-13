package com.humanfactor.emf.repository.clientkit.emf;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.eclipse.emf.common.notify.AdapterFactory;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.provider.ITreeItemContentProvider;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.eclipse.emf.edit.provider.resource.ResourceItemProviderAdapterFactory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Regression test for the reflective model editor's adapter-factory wiring. The editor sets its tree viewer's input
 * to the {@link Resource} it materialized, so the item-provider factory must be able to adapt a {@code Resource}
 * (whose children are its root {@code EObject}s), not only the domain {@code EObject}s.
 *
 * <p>A bare {@link ReflectiveItemProviderAdapterFactory} adapts the {@code Resource} <em>as if</em> it were an
 * {@code EObject} and throws {@code ClassCastException: XMIResourceImpl cannot be cast to EObject} in
 * {@code ReflectiveItemProvider.getChildrenFeatures} — the "Failed to create the part's controls" crash on Open
 * Model. The fix is a {@link ComposedAdapterFactory} that routes {@code Resource}s to a
 * {@link ResourceItemProviderAdapterFactory} and every domain element to the reflective factory. This test drives
 * those factories directly (no SWT), reproducing the crash and pinning the fix.
 */
class ReflectiveEditorAdapterFactoryTest {

    @Test
    void aBareReflectiveFactoryCannotAdaptAResource_theOpenModelCrash() {
        Resource resource = libraryWithTwoBooks();
        AdapterFactory bare = new ReflectiveItemProviderAdapterFactory();

        ITreeItemContentProvider provider =
                (ITreeItemContentProvider) bare.adapt(resource, ITreeItemContentProvider.class);

        // This is exactly what AdapterFactoryContentProvider.getElements(resource) does when the viewer input is the
        // resource — and it throws, because the reflective provider casts the Resource to EObject.
        assertThrows(ClassCastException.class, () -> provider.getElements(resource));
    }

    @Test
    void aComposedFactoryTreatsTheResourceAsATreeOfItsRoots() {
        Resource resource = libraryWithTwoBooks();
        EObject library = resource.getContents().get(0);

        ComposedAdapterFactory composed = new ComposedAdapterFactory();
        composed.addAdapterFactory(new ResourceItemProviderAdapterFactory());
        composed.addAdapterFactory(new ReflectiveItemProviderAdapterFactory());
        try {
            // Resource -> ResourceItemProvider: the tree's top-level elements are the resource's root objects.
            ITreeItemContentProvider resourceProvider =
                    (ITreeItemContentProvider) composed.adapt(resource, ITreeItemContentProvider.class);
            Collection<?> roots = resourceProvider.getElements(resource);
            assertEquals(List.of(library), new ArrayList<>(roots), "the resource's root EObject is the tree root");

            // Domain EObject -> ReflectiveItemProvider: its containment children still come through reflectively.
            ITreeItemContentProvider libraryProvider =
                    (ITreeItemContentProvider) composed.adapt(library, ITreeItemContentProvider.class);
            assertEquals(2, libraryProvider.getChildren(library).size(),
                    "the domain root's children are adapted by the reflective provider, not lost");
        } finally {
            composed.dispose();
        }
    }

    /** An XMIResource holding a dynamic {@code Library} with two contained {@code Book}s — as the editor materializes. */
    @SuppressWarnings("unchecked")
    private static Resource libraryWithTwoBooks() {
        EcoreFactory ecore = EcoreFactory.eINSTANCE;

        EClass book = ecore.createEClass();
        book.setName("Book");

        EClass library = ecore.createEClass();
        library.setName("Library");
        EReference books = ecore.createEReference();
        books.setName("books");
        books.setContainment(true);
        books.setUpperBound(-1);
        books.setEType(book);
        library.getEStructuralFeatures().add(books);

        EPackage pkg = ecore.createEPackage();
        pkg.setName("lib");
        pkg.setNsPrefix("lib");
        pkg.setNsURI("http://example.com/lib/1.0.0");
        pkg.getEClassifiers().add(book);
        pkg.getEClassifiers().add(library);

        EObject libraryInstance = EcoreUtil.create(library);
        ((Collection<EObject>) libraryInstance.eGet(books)).add(EcoreUtil.create(book));
        ((Collection<EObject>) libraryInstance.eGet(books)).add(EcoreUtil.create(book));

        ResourceSet resourceSet = new ResourceSetImpl();
        Resource resource = new XMIResourceImpl(URI.createURI("test:/lib.xmi"));
        resourceSet.getResources().add(resource);
        resource.getContents().add(libraryInstance);
        return resource;
    }
}
