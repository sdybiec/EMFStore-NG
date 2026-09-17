package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.VellumCommandStack;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.EmfProject;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates the do/undo editing foundation the tutorial's offline-editing step needs: an EMF.Edit
 * {@link EditingDomain} (reflective item providers — no generated code) with an undoable
 * {@link BasicCommandStack}, wired to Vellum through {@link CommandStackChangeRecorder}. Executing a
 * {@link SetCommand} records one Vellum operation; <b>undo and redo replay</b> — each is recorded as a
 * further operation (the recorder flushes on execute, undo, <em>and</em> redo), so the local model and
 * the pending change set stay in lock-step through the whole undo history.
 */
class EditingDomainCommandTest {

    @Test
    void editingDomainCommandsRecordAndUndoRedoReplay() throws Exception {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet();
        EPackage pkg = GutenbergLibrary.metamodel(mapper, rs);
        XMIResource resource = GutenbergLibrary.load(mapper, rs);

        VellumCommandStack stack = new VellumCommandStack();
        EditingDomain domain = new AdapterFactoryEditingDomain(new ReflectiveItemProviderAdapterFactory(), stack, rs);

        EmfProject project = new EmfProject(resource, pkg);
        ProjectSpace space = new ProjectSpace("gutenberg", project, VersionId.of("v0"));
        CommandStackChangeRecorder recorder = new CommandStackChangeRecorder(resource, stack);
        recorder.install(space);

        EObject book = resource.getEObject("b0");
        EStructuralFeature title = book.eClass().getEStructuralFeature("title");
        Object original = book.eGet(title);

        // Do: a command mutates the model and is recorded as one operation.
        stack.execute(SetCommand.create(domain, book, title, "The Annotated Fairy Tales"));
        assertEquals("The Annotated Fairy Tales", book.eGet(title));
        assertEquals(1, space.pendingOperations().size());

        // Undo: the model reverts, and the recorded operation is REMOVED rather than compensated. This read
        // 1 -> 2 -> 3 while an undo appended its inverse and the commit path canonized the pair away; the recorder
        // now pops the entry the command recorded, so nothing has to be cancelled later.
        stack.undo();
        assertEquals(original, book.eGet(title));
        assertEquals(0, space.pendingOperations().size());

        // Redo: the edit returns, recorded fresh against the state it lands on.
        stack.redo();
        assertEquals("The Annotated Fairy Tales", book.eGet(title));
        assertEquals(1, space.pendingOperations().size());
        space.close();
    }
}
