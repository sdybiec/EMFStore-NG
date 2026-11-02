package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotEquals;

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
import com.vellum.workbench.ui.HistoryBrowserView;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.function.BooleanSupplier;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeItem;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.ui.PlatformUI;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;

/**
 * A <b>native click</b> on a project in the Model Explorer binds the History Browser to that project.
 *
 * <h2>Why this gesture and not another</h2>
 * It is the one the whole display-thread thread of this session was about. {@code HistoryBrowserView.showFor}
 * carries the comment *"showFor runs for every selection that lands on a project, so a modal dialog would be
 * wrong"*, and the supersession it schedules is justified by *"clicking down a list of projects"*. Every test
 * that has ever driven that path called SWTBot's {@code select()}, which sets the selection and notifies —
 * so "a click lands on a project" was the one assumption underneath the comment, never checked.
 *
 * <p>{@link Display#post} makes it a measurement: the event goes to the X server, back through SWT's event
 * loop, is hit-tested by the {@code Tree}, and from there the workbench's selection service and the browser's
 * own listener do the rest. Nothing here calls {@code showProject}.
 *
 * <h2>Two projects, because one proves less</h2>
 * The browser may already be bound to whatever a previous class left selected, so a single click could pass
 * without changing anything. Two shared projects and two clicks make the second a genuine <b>selection
 * change</b>: bound to A, then bound to B, each after a real click on that row. The assertion reads
 * {@link HistoryBrowserView#boundProject()}, which is the view's own answer about what it is showing.
 *
 * <p>Each click is also checked for arrival first — the row must become the tree's selection — which is the
 * pattern that paid for itself two commits ago: it separates "the input never reached the widget" from "the
 * input arrived and meant something else", and those have different fixes.
 *
 * <p>Requires a display ({@code xvfb-run}); skipped, not failed, when the workspace is not loaded or the
 * display refuses to post native events.
 */
public final class NativeClicksInTheModelExplorerBindTheHistoryBrowserTest extends WorkbenchBotTest {

    private static final String MODEL_EXPLORER_ID = "com.vellum.workbench.ui.modelExplorer";
    private static final long PATIENCE_SECONDS = 30;

    private RepositoryHttpServer server;

    @After
    public void tearDown() {
        onUiThread((VoidResult) () -> WorkbenchSession.setRepositorySession(null));
        if (server != null) {
            server.stop();
        }
    }

    @Test
    public void clickingAProjectBindsTheBrowserAndClickingAnotherRebindsIt() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        RepositorySession session = connectAndPublish();
        String first = share(workspace, session, uniqueProjectId(workspace, "explorer-click-a"));
        String second = share(workspace, session, uniqueProjectId(workspace, "explorer-click-b"));

        bot.viewById(HistoryBrowserView.ID).show();          // created, so showFor has a viewer to render into
        HistoryBrowserView browser = historyBrowser();
        assertNotNull("the History Browser part must be open", browser);

        bot.viewById(MODEL_EXPLORER_ID).show();
        SWTBotTree explorer = showViewTree(MODEL_EXPLORER_ID);
        Tree tree = explorer.widget;
        onUiThread((VoidResult) () ->
                PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell().forceActive());

        clickRowFor(tree, first);
        bot.waitUntil(until(() -> first.equals(boundProjectId(browser)),
                () -> "a native click on '" + first + "' did not bind the browser to it: bound to "
                        + boundProjectId(browser)), PATIENCE_SECONDS * 1000);

        // The one that cannot pass by accident: the browser was already bound to `first`, so this is a change.
        assertNotEquals("the two fixtures must be different projects, or the rebind below proves nothing",
                first, second);
        clickRowFor(tree, second);
        bot.waitUntil(until(() -> second.equals(boundProjectId(browser)),
                () -> "a native click on '" + second + "' did not rebind the browser: bound to "
                        + boundProjectId(browser)), PATIENCE_SECONDS * 1000);
    }

    // ---------------------------------------------------------------------------------------------------------

    /**
     * Clicks the row whose label mentions {@code projectId}, and waits for the tree to agree it is selected.
     *
     * <p>The row's own text, not an expander: a click anywhere in the row selects it, which an earlier commit
     * measured. Selection is asserted before the consequence so that a miss cannot read as a defect in the
     * selection listener.
     */
    private void clickRowFor(Tree tree, String projectId) {
        int index = onUiThread((Result<Integer>) () -> {
            TreeItem[] items = tree.getItems();
            for (int i = 0; i < items.length; i++) {
                if (items[i].getText().contains(projectId)) {
                    return i;
                }
            }
            return -1;
        });
        assertEquals("no Model Explorer row mentions '" + projectId + "': rows are " + rowTexts(tree),
                true, index >= 0);

        boolean posted = onUiThread((Result<Boolean>) () -> {
            TreeItem item = tree.getItem(index);
            int x = item.getBounds().x + Math.min(20, item.getBounds().width / 2);
            int y = item.getBounds().y + item.getBounds().height / 2;
            org.eclipse.swt.graphics.Point at = tree.toDisplay(x, y);
            Display display = tree.getDisplay();
            return post(display, SWT.MouseMove, at.x, at.y, 0)
                    && post(display, SWT.MouseDown, at.x, at.y, 1)
                    && post(display, SWT.MouseUp, at.x, at.y, 1);
        });
        Assume.assumeTrue("the display refused to post a native mouse event — no XTest on this X server", posted);

        bot.waitUntil(until(() -> onUiThread((Result<Boolean>) () -> tree.getSelectionCount() == 1
                        && tree.getSelection()[0].getText().contains(projectId)),
                () -> "a native click did not select the row for '" + projectId + "', so no real input is "
                        + "reaching the Model Explorer: selection is "
                        + onUiThread((Result<String>) () -> tree.getSelectionCount() == 0 ? "empty"
                                : tree.getSelection()[0].getText())), PATIENCE_SECONDS * 1000);
    }

    private static String boundProjectId(HistoryBrowserView browser) {
        return onUiThread((Result<String>) () -> {
            ProjectSpaceView bound = browser.boundProject();
            return bound == null ? null : bound.projectId();
        });
    }

    private static HistoryBrowserView historyBrowser() {
        return onUiThread((Result<HistoryBrowserView>) () ->
                (HistoryBrowserView) PlatformUI.getWorkbench().getActiveWorkbenchWindow()
                        .getActivePage().findView(HistoryBrowserView.ID));
    }

    private static java.util.List<String> rowTexts(Tree tree) {
        return onUiThread((Result<java.util.List<String>>) () -> {
            java.util.List<String> texts = new java.util.ArrayList<>();
            for (TreeItem item : tree.getItems()) {
                texts.add(item.getText());
            }
            return texts;
        });
    }

    private static boolean post(Display display, int type, int x, int y, int button) {
        Event event = new Event();
        event.type = type;
        event.x = x;
        event.y = y;
        if (button != 0) {
            event.button = button;
        }
        return display.post(event);
    }

    private RepositorySession connectAndPublish() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(16).start();
        RepositorySession session = RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
        onUiThread((VoidResult) () -> WorkbenchSession.setRepositorySession(session));
        return session;
    }

    /** A shared project, so the browser has server history to bind rather than nothing to show. */
    private String share(WorkspaceView workspace, RepositorySession session, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI(projectId + ".xmi"));
        Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
        library.setName(projectId + " Library");
        resource.getContents().add(library);
        Project project = mapper.toStructuredProject(resource, "Extended Library", EXTLibraryPackage.eNS_URI);
        workspace.createLocal(projectId, projectId, project);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        onUiThread((VoidResult) () -> ShareActions.shareLocal(session, workspace, node, projectId, "Initial share"));
        return projectId;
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

    private static DefaultCondition until(BooleanSupplier test, java.util.function.Supplier<String> failure) {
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
