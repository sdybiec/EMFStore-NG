package com.humanfactor.emf.swt.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.AddCommand;
import org.eclipse.emf.edit.command.SetCommand;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * <b>An update that meets local edits applies the incoming changes to the space once</b>, not twice.
 *
 * <p>{@code InMemoryVellumConnection.update} sends every update that finds local edits through its merge, the
 * conflict-free auto-merge included. The merge hands the space's own project to {@code Merger.merge}, which rewinds
 * the local edits, applies the incoming span and re-applies the kept local edits, all on that project, as
 * {@code WorkspaceSession} in the merge core relies on. The connection then applied the incoming span to the project a
 * second time. The SDK's SWT tests exercise this path and passed, because their incoming edits are renames, and a
 * rename applied twice is the same rename. An incoming <b>new element</b> is not idempotent, so it is used here.
 *
 * <p>Found while checking the JSON-LD side for the editor copy defect, by listing every main-code call that records
 * into a {@code ProjectSpace} and reading what each assumes about the project.
 */
class AnUpdateOverLocalEditsAppliesTheIncomingOnceTest {

    private static final EmfModelMapper MAPPER = new EmfModelMapper();
    private EPackage metamodel;
    private EReference books;
    private EAttribute title;
    private EAttribute name;

    @Test
    void aBookAddedElsewhereArrivesOnceBesideALocalRename(@TempDir Path a, @TempDir Path b) {
        buildMetamodel();
        InMemoryVellumServer server = new InMemoryVellumServer();

        WorkspaceView workspaceA = WorkspaceView.atRoot(a);
        workspaceA.restore();
        InMemoryVellumConnection connectionA = new InMemoryVellumConnection(server, workspaceA);
        ProjectSpaceView projectA = workspaceA.createLocal("lib", "lib", seed());
        assertTrue(connectionA.share(projectA), "A shares the library");

        WorkspaceView workspaceB = WorkspaceView.atRoot(b);
        workspaceB.restore();
        InMemoryVellumConnection connectionB = new InMemoryVellumConnection(server, workspaceB);
        ProjectSpaceView projectB = connectionB.checkout("lib", "lib (B)");

        // A adds a book and commits it.
        try (VellumEmfEditingSession editingA = VellumEmfEditingSession.open(projectA, metamodel)) {
            EObject library = editingA.resource().getEObject("lib");
            EObject added = EcoreUtil.create(books.getEReferenceType());
            added.eSet(title, "Added by A");
            editingA.commandStack().execute(AddCommand.create(editingA.editingDomain(), library, books, added));
            assertTrue(connectionA.commit(projectA, "A adds a book").ok(), "A commits");
        }

        // B renames the library locally (an independent edit, so the merge is conflict-free), then updates.
        try (VellumEmfEditingSession editingB = VellumEmfEditingSession.open(projectB, metamodel)) {
            EObject library = editingB.resource().getEObject("lib");
            editingB.commandStack().execute(SetCommand.create(editingB.editingDomain(), library, name, "B's name"));
        }
        VellumConnection.UpdateOutcome update = connectionB.update(projectB);
        assertFalse(update.upToDate(), "there is A's commit to pull");
        assertNull(update.conflict(), "a rename and an added book do not conflict, so this is the auto-merge path");

        ProjectSpace spaceB = projectB.open();
        assertEquals(1, spaceB.pendingOperations().size(), "only B's rename is still to commit");

        // What B's space must hold: the server's head, with B's pending rename on top. Compared on the raw project,
        // not through an EMF rebuild: a containment list in EMF is unique, so a rebuild collapses a duplicated id
        // and shows the book once. That is why no editor ever displayed this, and why the first version of this
        // test, which read titles from a rebuild, passed against the defect.
        Project expected = seed();
        for (AbstractOperation op : server.changesSince("lib", 0)) {
            op.apply(expected);
        }
        for (AbstractOperation op : spaceB.pendingOperations()) {
            op.apply(expected);
        }
        assertEquals(List.of(), ProjectDigest.differences(expected, spaceB.project(), 5),
                "B's space must be the server's head plus B's own pending rename after the update");
        assertEquals(List.of("Book1", "Book2", "Added by A"), titles(spaceB.project()), "A's book, once");
        assertEquals("B's name", rebuiltLibrary(spaceB.project()).eGet(name), "B's own rename survives");
    }

    // ---------------------------------------------------------------------------------------------------------

    private List<String> titles(Project project) {
        List<String> out = new ArrayList<>();
        for (Object book : (List<?>) rebuiltLibrary(project).eGet(books)) {
            out.add((String) ((EObject) book).eGet(title));
        }
        return out;
    }

    private EObject rebuiltLibrary(Project project) {
        XMIResource rebuilt = MAPPER.toResource(EmfModelMapper.domainOnly(project), metamodel,
                MAPPER.newResourceSet(metamodel), URI.createURI("rebuilt.xmi"));
        return rebuilt.getEObject("lib");
    }

    private Project seed() {
        XMIResource resource = (XMIResource) MAPPER.newResourceSet(metamodel).createResource(URI.createURI("lib.xmi"));
        EObject library = EcoreUtil.create(books.getEContainingClass());
        library.eSet(name, "Library");
        resource.getContents().add(library);
        resource.setID(library, "lib");
        @SuppressWarnings("unchecked")
        List<EObject> list = (List<EObject>) library.eGet(books);
        for (int i = 1; i <= 2; i++) {
            EObject book = EcoreUtil.create(books.getEReferenceType());
            book.eSet(title, "Book" + i);
            list.add(book);
            resource.setID(book, "b" + i);
        }
        return MAPPER.toProject(resource);
    }

    private void buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        metamodel = f.createEPackage();
        metamodel.setName("updatelib");
        metamodel.setNsPrefix("updatelib");
        metamodel.setNsURI("http://vellum.test/updatelib");
        EClass book = f.createEClass();
        book.setName("Book");
        title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        book.getEStructuralFeatures().add(title);
        EClass library = f.createEClass();
        library.setName("Library");
        name = f.createEAttribute();
        name.setName("name");
        name.setEType(EcorePackage.Literals.ESTRING);
        library.getEStructuralFeatures().add(name);
        books = f.createEReference();
        books.setName("books");
        books.setEType(book);
        books.setContainment(true);
        books.setUpperBound(-1);
        library.getEStructuralFeatures().add(books);
        metamodel.getEClassifiers().add(book);
        metamodel.getEClassifiers().add(library);
    }
}
