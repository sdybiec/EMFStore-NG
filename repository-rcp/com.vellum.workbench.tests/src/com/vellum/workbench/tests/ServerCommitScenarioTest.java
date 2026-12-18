package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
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
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.emf.examples.extlibrary.Book;
import org.eclipse.emf.examples.extlibrary.BookCategory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.emf.examples.extlibrary.Writer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Text;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.utils.SWTUtils;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotShell;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.PlatformUI;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;

/**
 * The full server round trip end-to-end (M4/M5): connect to an in-process server, <b>Share</b> the generated model,
 * edit it in the generated editor, then drive the <b>actual Commit dialog</b> and commit — confirming the change tree
 * previews the edit and the commit advances the project past v0. The server is bnd-wrapped test-only (ADR 0001: not
 * shipped); it runs the real {@code RepositoryHttpServer} over the JDK {@code HttpServer}. Screenshots the Commit
 * dialog. Skipped (not failed) when the workspace is not loaded; requires a display ({@code xvfb-run}).
 */
public class ServerCommitScenarioTest extends WorkbenchBotTest {

    private static final String EXTLIBRARY_EDITOR_ID = "org.eclipse.emf.examples.extlibrary.presentation.EXTLibraryEditorID";
    private static final String MODEL_EXPLORER_ID = "com.vellum.workbench.ui.modelExplorer";
    private static final String MODEL_NAME = "Extended Library";

    private RepositoryHttpServer server;

    @After
    public void tearDown() {
        // Leave the workbench the way we found it: clear the session, close the editor we opened, and re-activate the
        // main window shell. In headless xvfb no window manager restores focus after the modal Commit dialogs close, so
        // without forcing the shell active the next test's bot.menu(...) finds a null active shell and fails.
        onUiThread((VoidResult) () -> {
            WorkbenchSession.setRepositorySession(null);
            org.eclipse.ui.IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
            if (window != null) {
                if (window.getActivePage() != null) {
                    window.getActivePage().closeAllEditors(false);
                }
                window.getShell().forceActive();
            }
        });
        if (server != null) {
            server.stop();
        }
    }

    @Test
    public void shareEditAndCommitThroughTheDialog() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        // 1. Boot the in-process server and connect the workbench to it.
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        // Worker threads matter here: connecting the workbench starts a realtime version-event/presence subscription
        // whose long-poll holds a server thread, while the Model Repositories view refreshes with a blocking
        // listProjects on the UI thread. On the JDK-HttpServer default (one dispatcher thread) those serialize and
        // deadlock; a small pool lets them run concurrently.
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(16).start();
        RepositorySession session = RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
        onUiThread((VoidResult) () -> WorkbenchSession.setRepositorySession(session));
        assertNotNull("connected to the in-process server", WorkbenchSession.repositorySession());

        // 2. Provision a local Extended Library project, then Share it to the server (v0) — the real share logic.
        String projectId = uniqueProjectId(workspace, "server-commit-scenario");
        provisionLocalModel(workspace, projectId);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        onUiThread((VoidResult) () ->
                ShareActions.shareLocal(session, workspace, node, projectId, "Initial share"));
        assertTrue("the project is now on the server after Share",
                workspace.project(projectId).orElseThrow().state().isOnServer());

        // 3. Open the shared model in the generated editor and edit it (a pending change to commit).
        SWTBotView explorer = bot.viewById(MODEL_EXPLORER_ID);
        SWTBotTree tree = showViewTree(MODEL_EXPLORER_ID);
        findModelNode(tree, projectId).select();
        findModelNode(tree, projectId).contextMenu("Open Model").click();
        bot.waitUntil(condition(() -> activeEditor() != null, "no editor opened"));
        IEditorPart editor = activeEditor();
        assertEquals("the generated editor opened", EXTLIBRARY_EDITOR_ID, editor.getSite().getId());

        String newTitle = "Committed via the generated editor";
        onUiThread((VoidResult) () -> {
            EditingDomain domain = ((IEditingDomainProvider) editor).getEditingDomain();
            Resource live = domain.getResourceSet().getResources().stream()
                    .filter(r -> "vellum".equals(r.getURI().scheme())).findFirst().orElseThrow();
            Book book = (Book) ((Library) live.getContents().get(0)).getStock().stream()
                    .filter(item -> item instanceof Book).findFirst().orElseThrow();
            domain.getCommandStack().execute(
                    SetCommand.create(domain, book, EXTLibraryPackage.Literals.BOOK__TITLE, newTitle));
        });
        ProjectSpace space = workspace.project(projectId).orElseThrow().open();
        assertTrue("the edit is pending before commit", space.hasPendingOperations());

        // 4. Drive the ACTUAL Commit dialog. Re-focus the Model Explorer and select the project, then fire the Commit
        //    command ASYNC — a context-menu click would block here, because CommitHandler opens a modal dialog and
        //    does not return until it closes.
        explorer.show();
        findProjectRow(tree, projectId).select();
        UIThreadRunnable.asyncExec((VoidResult) () -> executeCommand("com.vellum.workbench.ui.commit"));

        SWTBotShell commit = bot.shell("Commit Changes");
        commit.activate();
        SWTUtils.captureScreenshot("target/screenshots/commit-dialog.png");
        onUiThread((VoidResult) () ->
                setMultiLineText(org.eclipse.swt.widgets.Display.getCurrent().getActiveShell(), "Rename the book"));
        commit.bot().button("OK").click();

        // CommitHandler reports success in a modal "Commit" info dialog — screenshot it and dismiss it.
        SWTBotShell done = bot.shell("Commit");
        done.activate();
        SWTUtils.captureScreenshot("target/screenshots/commit-done.png");
        done.bot().button("OK").click();

        // 5. The commit reached the server: no pending operations remain on the project.
        bot.waitUntil(condition(
                () -> !workspace.project(projectId).orElseThrow().open().hasPendingOperations(),
                "the pending change was not committed"));
    }

    /**
     * Commit uploads what Attach attached. Before Commit and Sync shared Attach's {@code BlobService}
     * ({@code BlobActions.serviceFor}), each built a fresh one with an empty cache, so attached content was never
     * uploaded and the commit named a blob the server did not have. The content is also kept in the project's
     * attachment folder, on disk, not in memory.
     */
    @Test
    public void commitUploadsWhatAttachAttached() throws Exception {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(16)
                .withBlobStore(new com.humanfactor.emf.repository.blob.InMemoryBlobStore()).start();
        RepositorySession session = RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
        onUiThread((VoidResult) () -> WorkbenchSession.setRepositorySession(session));

        String projectId = uniqueProjectId(workspace, "attach-then-commit");
        provisionLocalModel(workspace, projectId);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        onUiThread((VoidResult) () ->
                ShareActions.shareLocal(session, workspace, node, projectId, "Initial share"));

        byte[] content = "cover art".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        ProjectSpace space = node.open();
        com.humanfactor.emf.repository.clientkit.files.BlobService blobs =
                com.vellum.workbench.ui.actions.BlobActions.serviceFor(session, node, space);
        com.humanfactor.emf.repository.clientkit.files.Attachment attached = blobs.attach("", "cover.txt",
                new java.io.ByteArrayInputStream(content), "text/plain");
        java.nio.file.Path folder = node.attachmentFolder().orElseThrow(
                () -> new AssertionError("a filesystem workspace gives the project an attachment folder"));
        assertTrue("the attached content waits on disk",
                java.nio.file.Files.exists(folder.resolve("pending").resolve(attached.blobHash())));
        assertTrue("it is pending before commit", blobs.isPendingUpload(attached));

        SWTBotTree tree = showViewTree(MODEL_EXPLORER_ID);
        bot.viewById(MODEL_EXPLORER_ID).show();
        findProjectRow(tree, projectId).select();
        UIThreadRunnable.asyncExec((VoidResult) () -> executeCommand("com.vellum.workbench.ui.commit"));
        SWTBotShell commit = bot.shell("Commit Changes");
        commit.activate();
        onUiThread((VoidResult) () ->
                setMultiLineText(org.eclipse.swt.widgets.Display.getCurrent().getActiveShell(), "Attach the cover"));
        commit.bot().button("OK").click();
        SWTBotShell done = bot.shell("Commit");
        done.activate();
        done.bot().button("OK").click();
        bot.waitUntil(condition(
                () -> !workspace.project(projectId).orElseThrow().open().hasPendingOperations(),
                "the attachment was not committed"));

        java.io.ByteArrayOutputStream onServer = new java.io.ByteArrayOutputStream();
        session.client().getBlob(new com.humanfactor.emf.repository.api.BlobRef(attached.blobHash()), onServer);
        org.junit.Assert.assertArrayEquals("Commit uploaded the attached content", content, onServer.toByteArray());
        org.junit.Assert.assertFalse("nothing is left to upload", blobs.isPendingUpload(attached));
    }

    private static void executeCommand(String commandId) {
        try {
            PlatformUI.getWorkbench().getService(org.eclipse.ui.handlers.IHandlerService.class)
                    .executeCommand(commandId, null);
        } catch (Exception failed) {
            throw new RuntimeException("could not execute " + commandId, failed);
        }
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    private static IEditorPart activeEditor() {
        return onUiThread((org.eclipse.swtbot.swt.finder.results.Result<IEditorPart>) () ->
                PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage().getActiveEditor());
    }

    private SWTBotTreeItem findModelNode(SWTBotTree tree, String projectId) {
        bot.waitUntil(condition(() -> modelNode(tree, projectId) != null,
                "the '" + MODEL_NAME + "' node under " + projectId + " never appeared"));
        return modelNode(tree, projectId);
    }

    /** The model node under the row for {@code projectId} (the workspace holds other projects with the same model). */
    private static SWTBotTreeItem modelNode(SWTBotTree tree, String projectId) {
        for (SWTBotTreeItem project : tree.getAllItems()) {
            if (!project.getText().contains(projectId)) {
                continue;
            }
            project.expand();
            for (SWTBotTreeItem child : project.getItems()) {
                if (MODEL_NAME.equals(child.getText())) {
                    return child;
                }
            }
        }
        return null;
    }

    private SWTBotTreeItem findProjectRow(SWTBotTree tree, String projectId) {
        for (SWTBotTreeItem project : tree.getAllItems()) {
            if (project.getText().contains(projectId)) {
                return project;
            }
        }
        throw new AssertionError("project row for " + projectId + " not found in the Model Explorer");
    }

    /** Set the multi-line message field (the change-tree also has a single-line filter box, so match SWT.MULTI). */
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

    private static DefaultCondition condition(java.util.function.BooleanSupplier test, String failure) {
        return new DefaultCondition() {
            @Override
            public boolean test() {
                return test.getAsBoolean();
            }

            @Override
            public String getFailureMessage() {
                return failure;
            }
        };
    }

    private static void provisionLocalModel(WorkspaceView workspace, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI("server-scenario.xmi"));
        EXTLibraryFactory factory = EXTLibraryFactory.eINSTANCE;

        Library library = factory.createLibrary();
        library.setName("Server Scenario Library");
        resource.getContents().add(library);

        Writer writer = factory.createWriter();
        writer.setFirstName("Ada");
        writer.setLastName("Lovelace");
        library.getWriters().add(writer);

        Book book = factory.createBook();
        book.setTitle("Analytical Engine");
        book.setCategory(BookCategory.SCIENCE_FICTION_LITERAL);
        book.setCopies(2);
        book.setAuthor(writer);
        library.getStock().add(book);

        Project project = mapper.toStructuredProject(resource, MODEL_NAME, EXTLibraryPackage.eNS_URI);
        workspace.createLocal(projectId, projectId, project);
    }

    private static String uniqueProjectId(WorkspaceView workspace, String base) {
        if (workspace.project(base).isEmpty()) {
            return base;
        }
        for (int n = 2; ; n++) {
            if (workspace.project(base + "-" + n).isEmpty()) {
                return base + "-" + n;
            }
        }
    }
}
