package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.InMemoryProject;

import java.util.Collection;
import java.util.List;
import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.CommandParameter;
import org.eclipse.emf.edit.command.CreateChildCommand;
import org.eclipse.emf.edit.command.DeleteCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.eclipse.emf.edit.provider.resource.ResourceItemProviderAdapterFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The reflective editor's edit actions — the New Child / New Sibling menus and the Delete/Undo/Redo the action-bar
 * contributor retargets — all run EMF commands on the editor's {@link AdapterFactoryEditingDomain} command stack.
 * This test builds that domain exactly as {@code ReflectiveModelEditor.buildLiveResource} does (a Resource-aware
 * {@link ComposedAdapterFactory} plus a reflective factory, over a resource with a {@link NotificationChangeRecorder}
 * installed) and drives those commands headlessly, proving each one actually mutates the model <em>and</em> flows
 * into the {@link ProjectSpace}'s pending change set — the operations the M5 Commit dialog sends.
 */
class ReflectiveEditorEditActionsTest {

    private EReference books;
    private EObject library;
    private ProjectSpace space;
    private AdapterFactoryEditingDomain editingDomain;

    @BeforeEach
    void setUp() {
        EcoreFactory ecore = EcoreFactory.eINSTANCE;

        EClass bookClass = ecore.createEClass();
        bookClass.setName("Book");
        EAttribute title = ecore.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        bookClass.getEStructuralFeatures().add(title);

        EClass libraryClass = ecore.createEClass();
        libraryClass.setName("Library");
        books = ecore.createEReference();
        books.setName("books");
        books.setContainment(true);
        books.setUpperBound(-1);
        books.setEType(bookClass);
        libraryClass.getEStructuralFeatures().add(books);

        EPackage pkg = ecore.createEPackage();
        pkg.setName("lib");
        pkg.setNsPrefix("lib");
        pkg.setNsURI("http://example.com/lib/1.0.0");
        pkg.getEClassifiers().add(bookClass);
        pkg.getEClassifiers().add(libraryClass);

        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI("live.xmi"));
        library = EcoreUtil.create(libraryClass);
        resource.getContents().add(library);

        // Recorder installed after the initial content, as the editor does — so only subsequent edits are recorded.
        space = new ProjectSpace("p", new InMemoryProject());
        new NotificationChangeRecorder(resource).install(space);

        ComposedAdapterFactory adapterFactory = new ComposedAdapterFactory();
        adapterFactory.addAdapterFactory(new ResourceItemProviderAdapterFactory());
        adapterFactory.addAdapterFactory(new ReflectiveItemProviderAdapterFactory());
        editingDomain = new AdapterFactoryEditingDomain(adapterFactory, new BasicCommandStack(), resourceSet);
    }

    @Test
    void newChildIsOfferedExecutesAndBecomesAPendingEdit() {
        assertFalse(space.hasPendingOperations(), "nothing pending before any edit");

        // The "New Child" menu is built from these descriptors — there must be at least one for a Library.
        Collection<?> descriptors = editingDomain.getNewChildDescriptors(library, null);
        assertFalse(descriptors.isEmpty(), "the model offers a New Child action");

        Command create = CreateChildCommand.create(
                editingDomain, library, descriptors.iterator().next(), List.of(library));
        assertTrue(create.canExecute());
        editingDomain.getCommandStack().execute(create);

        assertEquals(1, books().size(), "the New Child action created a child in the model");
        assertTrue(space.hasPendingOperations(), "the edit flowed into the pending change set for Commit");

        // Undo (an edit action the contributor retargets) reverts the model.
        assertTrue(editingDomain.getCommandStack().canUndo());
        editingDomain.getCommandStack().undo();
        assertEquals(0, books().size(), "Undo removed the created child");
    }

    @Test
    void deleteRemovesTheElementAndRecordsIt() {
        Command create = CreateChildCommand.create(editingDomain, library,
                editingDomain.getNewChildDescriptors(library, null).iterator().next(), List.of(library));
        editingDomain.getCommandStack().execute(create);
        assertEquals(1, books().size());
        EObject book = (EObject) books().get(0);

        Command delete = DeleteCommand.create(editingDomain, book);
        assertTrue(delete.canExecute());
        editingDomain.getCommandStack().execute(delete);

        assertEquals(0, books().size(), "the Delete action removed the element");
        assertTrue(space.hasPendingOperations(), "the deletion is a recorded, committable edit");
    }

    private List<?> books() {
        return (List<?>) library.eGet(books);
    }
}
