package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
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
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.edit.command.DeleteCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.provider.FeatureMapEntryWrapperItemProvider;
import org.eclipse.emf.edit.provider.ITreeItemContentProvider;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.eclipse.emf.edit.provider.resource.ResourceItemProviderAdapterFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * <b>A book in a dynamic library's feature map can be selected, deleted and restored.</b>
 *
 * <p>Reported from the workbench: in the Gutenberg library, clicking any borrowed or returned book logged
 * {@code ClassCastException: ContainmentUpdatingFeatureMapEntry cannot be cast to InternalEObject}, because selecting a
 * row asks the Delete action whether it could run. EMF.Edit's {@code factorRemoveCommand} asks each of the library's
 * child lists whether it contains the selected feature-map entry, and a dynamic model's containment list, from its
 * fifth element on, casts the entry instead of answering false. That is an EMF defect, in
 * {@code EcoreEList.contains}: see {@link VellumReflectiveItemProviderAdapterFactory}. So the first test pins EMF's
 * behaviour: if a later EMF fixes it, that test fails, and the factory can go.
 *
 * <p>The metamodel is loaded from an {@code .ecore}, as a workbench user's is, and the library holds five writers and
 * one borrowed book: the smallest library over EMF's four-element branch. The editors that use the factory are checked
 * where they live: the workbench's in {@code com.vellum.workbench.tests}, the SDK session's in its smoke test.
 */
class AFeatureMapRowOfADynamicModelCanBeRemovedTest {

    private final EmfModelMapper mapper = new EmfModelMapper();
    private EObject library;
    private EObject book;

    @BeforeEach
    void aDynamicLibraryWithFiveWritersAndABorrowedBook() throws Exception {
        URI ecore = URI.createFileURI(Path.of(getClass().getResource("/models/library230.ecore").toURI())
                .toAbsolutePath().toString());
        EPackage pkg = mapper.loadMetamodel(mapper.newResourceSet(), ecore).get(0);
        Resource resource = mapper.newResourceSet(pkg).createResource(URI.createURI("library.xmi"));
        library = EcoreUtil.create((EClass) pkg.getEClassifier("Library"));
        resource.getContents().add(library);
        for (int i = 0; i < 5; i++) {
            list(library, "writers").add(EcoreUtil.create((EClass) pkg.getEClassifier("Writer")));
        }
        book = EcoreUtil.create((EClass) pkg.getEClassifier("Book"));
        list(library, "borrowedBooks").add(book);
    }

    @Test
    void emfsOwnReflectiveProvidersThrowOnTheRow() {
        AdapterFactoryEditingDomain domain = domain(new ReflectiveItemProviderAdapterFactory());
        Object row = bookRow(domain);

        assertThrows(ClassCastException.class, () -> DeleteCommand.create(domain, row).canExecute(),
                "EMF no longer throws here: the Vellum factory may be unnecessary, see its class comment");
    }

    @Test
    void vellumsRemoveTheBookAndUndoRestoresIt() {
        AdapterFactoryEditingDomain domain = domain(new VellumReflectiveItemProviderAdapterFactory());
        Command delete = DeleteCommand.create(domain, bookRow(domain));

        assertTrue(delete.canExecute(), "deleting a borrowed book is not offered");
        domain.getCommandStack().execute(delete);
        assertFalse(list(library, "borrowedBooks").contains(book), "the book is still borrowed after the delete");
        assertEquals(5, list(library, "writers").size(), "the delete took more than the book");
        domain.getCommandStack().undo();
        assertEquals(List.of(book), list(library, "borrowedBooks"), "undo did not put the book back");
    }

    private static AdapterFactoryEditingDomain domain(AdapterFactory reflective) {
        ComposedAdapterFactory factory = new ComposedAdapterFactory();
        factory.addAdapterFactory(new ResourceItemProviderAdapterFactory());
        factory.addAdapterFactory(reflective);
        return new AdapterFactoryEditingDomain(factory, new BasicCommandStack(), new HashMap<>());
    }

    /** The tree row an editor shows for the borrowed book: a wrapper around its feature-map entry. */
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

    @SuppressWarnings("unchecked")
    private static EList<EObject> list(EObject owner, String feature) {
        return (EList<EObject>) owner.eGet(owner.eClass().getEStructuralFeature(feature));
    }
}
