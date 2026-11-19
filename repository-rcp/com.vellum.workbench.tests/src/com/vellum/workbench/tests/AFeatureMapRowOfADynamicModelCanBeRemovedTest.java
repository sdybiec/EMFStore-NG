package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.samples.SampleLibrary;
import com.vellum.emf.ui.VellumReflectiveItemProviderAdapterFactory;
import com.vellum.workbench.emf.ReflectiveModelEditor;
import java.util.HashMap;
import java.util.List;
import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.common.notify.AdapterFactory;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceFactoryImpl;
import org.eclipse.emf.edit.command.DeleteCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.provider.FeatureMapEntryWrapperItemProvider;
import org.eclipse.emf.edit.provider.ITreeItemContentProvider;
import org.eclipse.emf.edit.provider.ItemProviderAdapter;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.eclipse.emf.edit.provider.resource.ResourceItemProviderAdapterFactory;
import org.eclipse.emf.examples.extlibrary.presentation.EXTLibraryEditor;
import org.junit.Before;
import org.junit.Test;

/**
 * <b>A book in a dynamic library's feature map can be selected, deleted and restored.</b>
 *
 * <p>Reported from the workbench: in the Gutenberg library, clicking any borrowed or returned book logged
 * {@code ClassCastException: ContainmentUpdatingFeatureMapEntry cannot be cast to InternalEObject}, because selecting a
 * row asks the Delete action whether it could run. EMF.Edit's {@code factorRemoveCommand} asks each of the library's
 * child lists whether it contains the selected feature-map entry, and a dynamic model's {@code writers} list, with more
 * than four writers, casts the entry instead of answering false. It happens with EMF alone, from the sample's own files
 * (see {@link VellumReflectiveItemProviderAdapterFactory}), so the first test here pins EMF's behaviour: if a later EMF
 * fixes it, that test fails, and the factory can go.
 *
 * <p>The library is the sample's own metamodel, loaded from its {@code .ecore} as the workbench loads it, holding five
 * writers and one borrowed book: the smallest library that crosses EMF's four-element branch.
 */
public final class AFeatureMapRowOfADynamicModelCanBeRemovedTest {

    private EObject library;
    private EObject book;

    @Before
    public void aDynamicLibraryWithFiveWritersAndABorrowedBook() {
        MetamodelRegistry registry = new MetamodelRegistry();
        new SampleLibrary().register(registry);
        EPackage pkg = registry.resolve(SampleLibrary.LIBRARY_NS).orElseThrow();
        ResourceSet resources = new ResourceSetImpl();
        resources.getResourceFactoryRegistry().getExtensionToFactoryMap().put("*", new XMIResourceFactoryImpl());
        Resource resource = resources.createResource(URI.createURI("library.xmi"));
        library = EcoreUtil.create((EClass) pkg.getEClassifier("Library"));
        resource.getContents().add(library);
        for (int i = 0; i < 5; i++) {
            writers().add(EcoreUtil.create((EClass) pkg.getEClassifier("Writer")));
        }
        book = EcoreUtil.create((EClass) pkg.getEClassifier("Book"));
        list(library, "borrowedBooks").add(book);
    }

    @Test
    public void emfsOwnReflectiveProvidersThrowOnTheRow() {
        AdapterFactoryEditingDomain domain = domain(new ReflectiveItemProviderAdapterFactory());
        Object row = bookRow(domain);

        assertThrows("EMF no longer throws here: the Vellum factory may be unnecessary, see its class comment",
                ClassCastException.class, () -> DeleteCommand.create(domain, row).canExecute());
    }

    @Test
    public void vellumsRemoveTheBookAndUndoRestoresIt() {
        AdapterFactoryEditingDomain domain = domain(new VellumReflectiveItemProviderAdapterFactory());
        Command delete = DeleteCommand.create(domain, bookRow(domain));

        assertTrue("deleting a borrowed book is not offered", delete.canExecute());
        domain.getCommandStack().execute(delete);
        assertFalse("the book is still borrowed after the delete", list(library, "borrowedBooks").contains(book));
        assertEquals("the delete took more than the book", 5, writers().size());
        domain.getCommandStack().undo();
        assertEquals("undo did not put the book back", List.of(book), list(library, "borrowedBooks"));
    }

    /** Both workbench editors adapt a dynamic object through the Vellum factory; neither reached it before. */
    @Test
    public void bothWorkbenchEditorsUseIt() {
        ComposedAdapterFactory reflective = ReflectiveModelEditor.newAdapterFactory();
        try {
            assertSame("the reflective model editor", VellumReflectiveItemProviderAdapterFactory.class,
                    factoryAdapting(reflective).getClass());
        } finally {
            reflective.dispose();
        }
        AdapterFactory generated = new EXTLibraryEditor().getAdapterFactory();
        assertSame("the Extended Library editor, which the report came from",
                VellumReflectiveItemProviderAdapterFactory.class, factoryAdapting(generated).getClass());
    }

    private AdapterFactory factoryAdapting(AdapterFactory editors) {
        Object provider = editors.adapt(library, ITreeItemContentProvider.class);
        assertNotNull("nothing adapts the dynamic library", provider);
        return ((ItemProviderAdapter) provider).getAdapterFactory();
    }

    private static AdapterFactoryEditingDomain domain(AdapterFactory reflective) {
        ComposedAdapterFactory factory = new ComposedAdapterFactory();
        factory.addAdapterFactory(new ResourceItemProviderAdapterFactory());
        factory.addAdapterFactory(reflective);
        return new AdapterFactoryEditingDomain(factory, new BasicCommandStack(), new HashMap<>());
    }

    /** The tree row the editor shows for the borrowed book: a wrapper around its feature-map entry. */
    private Object bookRow(AdapterFactoryEditingDomain domain) {
        ITreeItemContentProvider tree = (ITreeItemContentProvider) domain.getAdapterFactory()
                .adapt(library, ITreeItemContentProvider.class);
        for (Object child : tree.getChildren(library)) {
            if (child instanceof FeatureMapEntryWrapperItemProvider row
                    && ((FeatureMap.Entry) row.getValue()).getValue() == book) {
                return row;
            }
        }
        throw new AssertionError("the library's tree shows no row for its borrowed book");
    }

    private EList<EObject> writers() {
        return list(library, "writers");
    }

    @SuppressWarnings("unchecked")
    private static EList<EObject> list(EObject owner, String feature) {
        return (EList<EObject>) owner.eGet(owner.eClass().getEStructuralFeature(feature));
    }
}
