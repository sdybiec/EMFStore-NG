package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.vellum.workbench.emf.ModelEditorOpener;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.eclipse.emf.common.ui.viewer.IViewerProvider;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.emf.examples.extlibrary.Book;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Item;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.jface.viewers.AbstractTreeViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.dnd.DND;
import org.eclipse.swt.dnd.DragSource;
import org.eclipse.swt.dnd.DragSourceAdapter;
import org.eclipse.swt.dnd.DragSourceEvent;
import org.eclipse.swt.dnd.DropTarget;
import org.eclipse.swt.dnd.DropTargetAdapter;
import org.eclipse.swt.dnd.DropTargetEvent;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Text;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeItem;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotShell;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;

/**
 * <b>A reorder made by native drag-and-drop in the model editor survives a commit, on the server and in the
 * author's own editor.</b> The reported sequence end to end, in one workbench against a live in-process server.
 *
 * <h2>The report this covers</h2>
 * A user loaded the Gutenberg Library, shared it, reordered its writers by drag-and-drop and committed. A second
 * workbench's fresh checkout showed the reorder, and the author's own editor showed the original order, both at
 * the same version. The cause was the editor recording its edits without applying them to its project space, which
 * {@code AnEditorsEditsReachItsProjectSpaceTest} pins at the editor and {@code AnEditedCopyReachesItsSpaceTest} at
 * the recorder. Neither drives the user's gesture or the server; this does both. Every link is the real one: a native
 * drag in the generated editor's tree, EMF's own {@code EditingDomainViewerDropAdapter}, the editor's command-stack
 * recorder, the Commit dialog, the HTTP server, and then two readers, the server's checkout (what the second
 * workbench received) and the author's reopened editor (what the author saw).
 *
 * <h2>Books in {@code stock}, not writers, on purpose</h2>
 * The Gutenberg metamodel's {@code writers} is a plain containment list. EXTLibrary's {@code writers} is not: it
 * is a member of the {@code people} feature map, a different code path. {@code Library.stock} is the plain
 * containment list in this metamodel, so it is the faithful stand-in.
 *
 * <h2>The drag checks where it lands</h2>
 * Through {@link NativeInput#drag}: nothing is pressed until the source row is under the pointer, and nothing is
 * released until the tree's own drop target reports the drag over it. On a developer's desktop a native drag that
 * ends over another window drops into it; this one releases back onto itself and fails instead. On GTK the button
 * is held through XTest, because SWT's {@code Display.post} cannot hold one there; {@link NativeInput#drag} says
 * how that was found.
 */
public final class ADraggedReorderSurvivesCommitAndCheckoutTest extends WorkbenchBotTest {

    private static final String MODEL_EXPLORER_ID = "com.vellum.workbench.ui.modelExplorer";
    private static final String MODEL = "Extended Library";
    private static final long PATIENCE_MILLIS = 30_000;

    private RepositoryHttpServer server;

    @After
    public void tearDown() {
        closeEditorsWithoutSaving();
        onUiThread((VoidResult) () -> WorkbenchSession.setRepositorySession(null));
        if (server != null) {
            server.stop();
        }
    }

    @Test
    public void aDraggedReorderIsWhatTheServerHoldsAndWhatTheAuthorStillSees() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        // 1. A live server, connected.
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        server = new RepositoryHttpServer(new SecuredRepositoryService(service, sessions,
                new AclAuthorizationStrategy()), sessions, 0).withWorkerThreads(16).start();
        RepositorySession session = RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
        onUiThread((VoidResult) () -> WorkbenchSession.setRepositorySession(session));

        // 2. A library of four books, shared (v0).
        String projectId = GeneratedEditorOpenTest.uniqueProjectId(workspace, "dragged-reorder");
        provisionBooks(workspace, projectId, List.of("b1", "b2", "b3", "b4"));
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        onUiThread((VoidResult) () -> ShareActions.shareLocal(session, workspace, node, projectId, "Initial share"));

        // 3. Open it, and drag the last book above the first with real input.
        IEditorPart editor = onUiThread((Result<IEditorPart>) () -> open(projectId));
        Tree tree = onUiThread((Result<Tree>) () -> {
            AbstractTreeViewer viewer = (AbstractTreeViewer) ((IViewerProvider) editor).getViewer();
            viewer.expandAll();
            PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell().forceActive();
            return (Tree) viewer.getControl();
        });
        TreeItem fourth = row(tree, "b4");
        TreeItem first = row(tree, "b1");
        Point from = onUiThread((Result<Point>) () -> {
            Rectangle r = fourth.getBounds();
            return tree.toDisplay(r.x + Math.min(20, r.width / 2), r.y + r.height / 2);
        });
        Point to = onUiThread((Result<Point>) () -> {
            Rectangle r = first.getBounds();
            return tree.toDisplay(r.x + Math.min(20, r.width / 2), r.y + 2); // the top edge: "insert before"
        });
        List<String> trace = traceDragAndDrop(tree);
        NativeInput.drag(tree, from, tree, to, "book b4 onto the top edge of book b1");

        List<String> reordered = List.of("b4", "b1", "b2", "b3");
        bot.waitUntil(until(() -> reordered.equals(onUiThread((Result<List<String>>) () -> stockIn(editor))),
                () -> "the native drag did not reorder the editor's stock to " + reordered + ": it reads "
                        + onUiThread((Result<List<String>>) () -> stockIn(editor)) + ". Dragged from " + from
                        + " to " + to + " (display coordinates). What SWT saw of it: "
                        + (trace.isEmpty() ? "nothing at all, so no drag ever started" : String.join(" → ", trace))),
                PATIENCE_MILLIS);

        // 4. Commit through the real dialog, as the user did.
        commitThroughTheDialog(projectId, "Reordered books");
        bot.waitUntil(until(() -> !workspace.project(projectId).orElseThrow().open().hasPendingOperations(),
                () -> "the reorder was not committed: operations are still pending"), PATIENCE_MILLIS);

        // 5. What a second workbench's fresh checkout receives.
        assertEquals("the server's head is not the order the author dragged into: a fresh checkout, as the second "
                + "workbench made, would show something else", reordered, stockIn(service.checkout(projectId).project()));

        // 6. What the author sees, from their own project space and from a reopened editor.
        assertEquals("the author's project space does not hold the order it committed, so anything rebuilt from it "
                + "shows the reorder undone — the reported defect",
                reordered, stockIn(workspace.project(projectId).orElseThrow().open().project()));
        closeEditorsWithoutSaving();
        List<String> reopened = onUiThread((Result<List<String>>) () -> stockIn(open(projectId)));
        assertEquals("the author's reopened editor must show the order the author committed", reordered, reopened);
    }

    // ---------------------------------------------------------------------------------------------------------

    /**
     * Records what the tree's mouse listeners, drag source and drop target report, for the failure message. A drag
     * that does not reorder has several causes that look the same from the model: no press arrived, the button was
     * not held during the moves, no drag started, it never reached the drop target, or it dropped somewhere that is
     * not "before b1". This trace tells them apart, and it is how the GTK case in {@link NativeInput#drag} was found:
     * {@code MouseDown}, moves with button 1 up, {@code MouseUp}, and nothing else.
     */
    private static List<String> traceDragAndDrop(Tree tree) {
        List<String> trace = java.util.Collections.synchronizedList(new ArrayList<>());
        onUiThread((VoidResult) () -> {
            int[] moves = {0};
            org.eclipse.swt.widgets.Listener raw = event -> {
                if (event.type == SWT.MouseMove) {
                    if (moves[0]++ == 3) {
                        trace.add("move(" + event.x + "," + event.y + ", button1 "
                                + ((event.stateMask & SWT.BUTTON1) != 0 ? "down" : "up") + ")");
                    }
                    return;
                }
                String name = event.type == SWT.MouseDown ? "MouseDown" : event.type == SWT.MouseUp ? "MouseUp"
                        : "DragDetect";
                trace.add(name + "(" + event.x + "," + event.y + (moves[0] > 0 ? ", after " + moves[0]
                        + " moves" : "") + ")");
                moves[0] = 0;
            };
            for (int type : new int[] {SWT.MouseDown, SWT.MouseUp, SWT.MouseMove, SWT.DragDetect}) {
                tree.addListener(type, raw);
            }
            Object source = tree.getData(DND.DRAG_SOURCE_KEY);
            Object target = tree.getData(DND.DROP_TARGET_KEY);
            if (!(source instanceof DragSource) || !(target instanceof DropTarget)) {
                trace.add("the editor's tree has " + (source == null ? "no" : "a") + " drag source and "
                        + (target == null ? "no" : "a") + " drop target");
                return;
            }
            ((DragSource) source).addDragListener(new DragSourceAdapter() {
                @Override
                public void dragStart(DragSourceEvent event) {
                    trace.add("dragStart(doit=" + event.doit + ")");
                }

                @Override
                public void dragFinished(DragSourceEvent event) {
                    trace.add("dragFinished(doit=" + event.doit + ", detail=" + event.detail + ")");
                }
            });
            ((DropTarget) target).addDropListener(new DropTargetAdapter() {
                private String last = "";

                @Override
                public void dragEnter(DropTargetEvent event) {
                    trace.add("dragEnter");
                }

                @Override
                public void dragOver(DropTargetEvent event) {
                    String now = "dragOver(" + at(tree, event) + ")";
                    if (!now.equals(last)) { // one entry per row and position, not per motion event
                        trace.add(now);
                        last = now;
                    }
                }

                @Override
                public void dragLeave(DropTargetEvent event) {
                    trace.add("dragLeave");
                }

                @Override
                public void drop(DropTargetEvent event) {
                    trace.add("drop(" + at(tree, event) + ", detail=" + event.detail + ")");
                }
            });
        });
        return trace;
    }

    /** Which row an event is over, and how far down it as a fraction: below 0.2 EMF reads "insert before". */
    private static String at(Tree tree, DropTargetEvent event) {
        if (!(event.item instanceof TreeItem item)) {
            return "no row, " + event.x + "," + event.y;
        }
        Rectangle bounds = item.getBounds();
        Point local = tree.toControl(event.x, event.y);
        return "'" + item.getText() + "' at " + String.format("%.2f", (local.y - bounds.y) / (float) bounds.height);
    }

    private static IEditorPart open(String projectId) {
        IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
        try {
            return new ModelEditorOpener().open(page, projectId, MODEL, EXTLibraryPackage.eNS_URI, null);
        } catch (Exception opening) {
            throw new AssertionError("opening the model failed: " + opening.getMessage(), opening);
        }
    }

    /** The editor's {@code Library.stock}, as XMI ids, in list order. Call on the UI thread. */
    private static List<String> stockIn(IEditorPart editor) {
        Resource live = ((IEditingDomainProvider) editor).getEditingDomain().getResourceSet().getResources().stream()
                .filter(r -> "vellum".equals(r.getURI().scheme())).findFirst()
                .orElseThrow(() -> new AssertionError("no vellum: resource in the editor"));
        return idsOf((Library) live.getContents().get(0));
    }

    /** A project's {@code Library.stock}, materialized as a rebuilt editor or a fresh checkout would see it. */
    private static List<String> stockIn(Project project) {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource rebuilt = mapper.toResource(EmfModelMapper.domainOnly(project), EXTLibraryPackage.eINSTANCE,
                mapper.newResourceSet(EXTLibraryPackage.eINSTANCE), URI.createURI("rebuilt.xmi"));
        return idsOf((Library) rebuilt.getContents().get(0));
    }

    private static List<String> idsOf(Library library) {
        List<String> ids = new ArrayList<>();
        for (Item item : library.getStock()) {
            ids.add(((XMIResource) item.eResource()).getID(item));
        }
        return ids;
    }

    /** The editor-tree row for the book whose title is {@code title}, scrolled into view. */
    private static TreeItem row(Tree tree, String title) {
        TreeItem found = onUiThread((Result<TreeItem>) () -> find(tree.getItems(), title));
        assertNotNull("no row in the editor's tree shows book '" + title + "'", found);
        onUiThread((VoidResult) () -> tree.showItem(found));
        return found;
    }

    private static TreeItem find(TreeItem[] items, String title) {
        for (TreeItem item : items) {
            if (item.getText().equals("Book " + title)) {
                return item;
            }
            TreeItem below = find(item.getItems(), title);
            if (below != null) {
                return below;
            }
        }
        return null;
    }

    private void commitThroughTheDialog(String projectId, String message) {
        SWTBotView explorer = bot.viewById(MODEL_EXPLORER_ID);
        explorer.show();
        SWTBotTree tree = showViewTree(MODEL_EXPLORER_ID);
        SWTBotTreeItem row = null;
        for (SWTBotTreeItem candidate : tree.getAllItems()) {
            if (candidate.getText().contains(projectId)) {
                row = candidate;
            }
        }
        assertNotNull("no Model Explorer row for " + projectId, row);
        row.select();
        UIThreadRunnable.asyncExec((VoidResult) () -> {
            try {
                PlatformUI.getWorkbench().getService(org.eclipse.ui.handlers.IHandlerService.class)
                        .executeCommand("com.vellum.workbench.ui.commit", null);
            } catch (Exception failed) {
                throw new RuntimeException("could not run Commit", failed);
            }
        });
        SWTBotShell commit = bot.shell("Commit Changes");
        commit.activate();
        onUiThread((VoidResult) () ->
                setMultiLineText(org.eclipse.swt.widgets.Display.getCurrent().getActiveShell(), message));
        commit.bot().button("OK").click();
        SWTBotShell done = bot.shell("Commit");
        done.activate();
        done.bot().button("OK").click();
    }

    private static boolean setMultiLineText(Control control, String value) {
        if (control instanceof Text text && (text.getStyle() & SWT.MULTI) != 0) {
            text.setText(value);
            return true;
        }
        if (control instanceof Composite composite) {
            for (Control child : composite.getChildren()) {
                if (setMultiLineText(child, value)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void provisionBooks(WorkspaceView workspace, String projectId, List<String> ids) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI("books.xmi"));
        Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
        library.setName("Dragged Reorder Library");
        resource.setID(library, "lib");
        resource.getContents().add(library);
        for (String id : ids) {
            Book book = EXTLibraryFactory.eINSTANCE.createBook();
            book.setTitle(id);
            resource.setID(book, id);
            library.getStock().add(book);
        }
        Project project = mapper.toStructuredProject(resource, MODEL, EXTLibraryPackage.eNS_URI);
        onUiThread((VoidResult) () -> workspace.createLocal(projectId, projectId, project));
    }

    private static DefaultCondition until(BooleanSupplier test, Supplier<String> failure) {
        return new DefaultCondition() {
            @Override
            public boolean test() {
                return test.getAsBoolean();
            }

            @Override
            public String getFailureMessage() {
                return failure.get();
            }
        };
    }
}
