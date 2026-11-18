package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.testkit.EditedModelReachesTheSpaceContract;
import com.humanfactor.emf.repository.model.Project;
import java.nio.file.Path;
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
import org.junit.jupiter.api.io.TempDir;

/**
 * <b>A session from {@link VellumEmfEditingSession#open} keeps its project space holding what its editor shows</b>:
 * {@link EditedModelReachesTheSpaceContract}, through the session's own command stack, undo and redo.
 *
 * <p>{@code open} materializes the space's project into a fresh resource and records the editor's edits from it.
 * Recording alone appended to the pending list and left the space's project at the base, so a commit advanced the
 * space to the new version with the old content, and anything rebuilt from the space showed the edits undone. That
 * is the workbench defect reported as a drag-and-drop reorder of the Gutenberg writers, and this SDK class had the
 * same shape. The module's thirteen SWT smoke tests, sync included, passed with it present: they check what was
 * recorded and committed, never what the space holds.
 *
 * <p>The space comes from a real {@link WorkspaceView}, as the SDK's own shell opens one, not from a hand-built
 * {@code ProjectSpace}.
 */
class AnOpenedSessionsEditsReachItsSpaceTest extends EditedModelReachesTheSpaceContract {

    private static final EmfModelMapper MAPPER = new EmfModelMapper();

    @TempDir
    Path root;

    private EPackage metamodel;
    private EReference books;
    private EAttribute title;

    @Override
    protected Editing open() {
        buildMetamodel();
        WorkspaceView workspace = WorkspaceView.atRoot(root);
        workspace.restore();
        ProjectSpaceView view = workspace.createLocal("lib", "lib", seed());
        VellumEmfEditingSession session = VellumEmfEditingSession.open(view, metamodel);
        return new Editing() {
            @Override
            public ProjectSpace space() {
                return session.space();
            }

            @Override
            public Project shown() {
                return MAPPER.toProject(session.resource());
            }

            @Override
            public Project spaceAsShown() {
                return EmfModelMapper.domainOnly(session.space().project());
            }

            @Override
            public void edit(int n) {
                EObject library = session.resource().getEObject("lib");
                @SuppressWarnings("unchecked")
                List<EObject> list = (List<EObject>) library.eGet(books);
                session.commandStack().execute(n == 0
                        ? MoveCommand.create(session.editingDomain(), library, books, list.get(list.size() - 1), 0)
                        : SetCommand.create(session.editingDomain(), list.get(1), title, "Renamed"));
            }

            @Override
            public void undo() {
                session.undo();
            }

            @Override
            public void redo() {
                session.redo();
            }

            @Override
            public void close() {
                session.close();
            }
        };
    }

    private Project seed() {
        ResourceSet rs = MAPPER.newResourceSet(metamodel);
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
        return MAPPER.toProject(resource);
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
