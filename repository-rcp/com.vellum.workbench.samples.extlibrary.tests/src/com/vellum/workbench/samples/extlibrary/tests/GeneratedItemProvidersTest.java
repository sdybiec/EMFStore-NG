package com.vellum.workbench.samples.extlibrary.tests;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.eclipse.emf.common.notify.Adapter;
import org.eclipse.emf.examples.extlibrary.Book;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.provider.IItemLabelProvider;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.eclipse.emf.edit.provider.resource.ResourceItemProviderAdapterFactory;
import org.junit.Test;

/**
 * Pins the editor integration: the same {@link ComposedAdapterFactory} the recording reflective editor builds
 * (over the global {@link ComposedAdapterFactory.Descriptor.Registry registry}) routes a generated Extended Library
 * object to its <em>generated</em> ItemProvider, not the reflective fallback. This is what makes the sample edit with
 * generated labels/icons/property descriptors and New Child/Sibling menus while its edits still record to the
 * {@code ProjectSpace}. It runs in the OSGi runtime where the generated {@code .edit} bundle's
 * {@code org.eclipse.emf.edit.itemProviderAdapterFactories} extension has populated the registry by nsURI.
 */
public class GeneratedItemProvidersTest {

    @Test
    public void generatedItemProviderDrivesExtLibraryObjects() {
        ComposedAdapterFactory adapterFactory =
                new ComposedAdapterFactory(ComposedAdapterFactory.Descriptor.Registry.INSTANCE);
        adapterFactory.addAdapterFactory(new ResourceItemProviderAdapterFactory());
        adapterFactory.addAdapterFactory(new ReflectiveItemProviderAdapterFactory());
        try {
            Book book = EXTLibraryFactory.eINSTANCE.createBook();
            book.setTitle("Quantum Dreams");

            Adapter provider = adapterFactory.adapt(book, IItemLabelProvider.class);
            assertNotNull("an item-label provider was produced for a Book", provider);

            // The generated provider lives in the generated ...extlibrary.provider package; the reflective fallback
            // does not. The registry (populated by the generated .edit bundle) must win over the reflective factory.
            assertTrue("generated ItemProvider expected, got " + provider.getClass().getName(),
                    provider.getClass().getName().startsWith("org.eclipse.emf.examples.extlibrary.provider."));
            assertFalse("must not fall back to the reflective provider",
                    provider.getClass().getSimpleName().startsWith("ReflectiveItemProvider"));

            // And the generated label is used (BookItemProvider prefixes the type name, e.g. "Book Quantum Dreams").
            String label = ((IItemLabelProvider) provider).getText(book);
            assertNotNull(label);
            assertTrue("the generated label carries the title, was: " + label, label.contains("Quantum Dreams"));
        } finally {
            adapterFactory.dispose();
        }
    }
}
