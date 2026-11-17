package com.humanfactor.emf.swt.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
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
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.MoveCommand;
import org.eclipse.emf.edit.command.SetCommand;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * <b>A session from {@link VellumEmfEditingSession#open} keeps its project space holding what its editor shows</b>,
 * through an edit, its undo and its redo.
 *
 * <p>{@code open} materializes the space's project into a fresh resource and records the editor's edits from it.
 * Recording alone appends to the pending list; the space's project, which by {@code ProjectSpace.record}'s contract
 * is "base plus pending", stayed at the base. A commit then advanced the space to the new version with the old
 * content, and anything rebuilt from the space showed the edits undone. That is the workbench defect reported as a
 * drag-and-drop reorder of the Gutenberg writers, fixed there first; this SDK class had the same shape and was found
 * by reading the three places that record over a copy.
 *
 * <p>Every check here compares the editor's resource with a resource rebuilt from {@code space.project()}, the way a
 * reopened editor or a reload after an update would build it, so a defect in either direction shows as a diff.
 * The existing {@code VellumEmfEditingSessionSmokeTest} could not see this: it pairs a populated resource with an
 * <em>empty</em> space and checks only what was recorded.
 */
class AnOpenedSessionsEditsReachItsSpaceTest {

    private final EmfModelMapper mapper = new EmfModelMapper();
    private EPackage metamodel;
    private EReference books;
    private EAttribute title;
    private VellumEmfEditingSession session;

    @AfterEach
    void close() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    void anEditItsUndoAndItsRedoAllReachTheSpace(@TempDir Path root) {
        buildMetamodel();
        WorkspaceView workspace = WorkspaceView.atRoot(root);
        workspace.restore();
        ProjectSpaceView view = workspace.createLocal("lib", "lib", seed());
        session = VellumEmfEditingSession.open(view, metamodel);
        ProjectSpace space = session.space();
        EObject library = session.resource().getEObject("lib");
        EObject third = session.resource().getEObject("b3");
        EObject first = session.resource().getEObject("b1");

        session.commandStack().execute(MoveCommand.create(session.editingDomain(), library, books, third, 0));
        session.commandStack().execute(SetCommand.create(session.editingDomain(), first, title, "Renamed"));
        List<String> edited = List.of("b3:Book3", "b1:Renamed", "b2:Book2");
        assertEquals(edited, shown(session.resource()), "the editor must show both edits");
        assertEquals(edited, shown(rebuilt(space)), "the space must hold what the editor shows after the edits; it "
                + "reads the original, so a commit would label the old content with the new version");

        session.undo();
        session.undo();
        List<String> original = List.of("b1:Book1", "b2:Book2", "b3:Book3");
        assertEquals(original, shown(session.resource()), "two undos must restore the editor");
        assertEquals(original, shown(rebuilt(space)), "the space must follow the editor back through the undos");

        session.redo();
        List<String> moved = List.of("b3:Book3", "b1:Book1", "b2:Book2");
        assertEquals(moved, shown(session.resource()), "the redo must re-apply the move in the editor");
        assertEquals(moved, shown(rebuilt(space)), "the space must follow the editor through the redo");
    }

    // ---------------------------------------------------------------------------------------------------------

    private XMIResource rebuilt(ProjectSpace space) {
        return mapper.toResource(EmfModelMapper.domainOnly(space.project()), metamodel,
                mapper.newResourceSet(metamodel), URI.createURI("rebuilt.xmi"));
    }

    /** The library's books in list order, each as {@code id:title}. */
    private List<String> shown(XMIResource resource) {
        EObject library = resource.getEObject("lib");
        List<String> out = new ArrayList<>();
        for (Object book : (List<?>) library.eGet(books)) {
            EObject b = (EObject) book;
            out.add(resource.getID(b) + ":" + b.eGet(title));
        }
        return out;
    }

    private com.humanfactor.emf.repository.model.Project seed() {
        ResourceSet rs = mapper.newResourceSet(metamodel);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("lib.xmi"));
        EObject library = EcoreUtil.create(books.getEContainingClass());
        resource.getContents().add(library);
        resource.setID(library, "lib");
        @SuppressWarnings("unchecked")
        List<EObject> list = (List<EObject>) library.eGet(books);
        for (int i = 1; i <= 3; i++) {
            EObject book = EcoreUtil.create(books.getEReferenceType());
            book.eSet(title, "Book" + i);
            list.add(book);
            resource.setID(book, "b" + i);
        }
        return mapper.toProject(resource);
    }

    private void buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        metamodel = f.createEPackage();
        metamodel.setName("sessionlib");
        metamodel.setNsPrefix("sessionlib");
        metamodel.setNsURI("http://vellum.test/sessionlib");
        EClass book = f.createEClass();
        book.setName("Book");
        title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        book.getEStructuralFeatures().add(title);
        EClass library = f.createEClass();
        library.setName("Library");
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
