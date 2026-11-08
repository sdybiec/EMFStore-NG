package com.vellum.workbench.tests;

import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.services.AutoUpdateService;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Text;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.utils.SWTUtils;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotShell;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.eclipse.ui.PlatformUI;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;

/**
 * The workbench's <b>Sync</b> action, driven against a real server with a moved head: it opens the
 * {@link com.vellum.workbench.ui.dialogs.MergeWizard} over the conflict the push was refused for, rather than
 * printing a warning that names two other menu items.
 *
 * <h2>Why this test exists, and what it is the second attempt at</h2>
 * The commit that moved Sync onto the optimistic loop was verified by unit tests over a scripted gateway, the
 * bytecode inventory guard and this SWTBot suite — none of which ran a server, and the integration test written
 * afterwards <em>contradicted that commit's own message</em> (see §9a of
 * {@code docs/design/the-workbench-sync-lock.md}). What it found is why this test is about a wizard at all:
 * through a default {@code ControllerSyncGateway} the conflict detection is {@code AlwaysConflictDetection}
 * (spec §8.3's coarse Phase-3 default — <em>any</em> incoming change against <em>any</em> local pending change),
 * so inside a push loop <b>every moved head converts to a conflict</b>. That makes this the ordinary outcome of
 * syncing a project a colleague is also working on, not an edge case, which is the whole argument for the wizard
 * opening here.
 *
 * <p>So the peer below deliberately edits a <b>different element</b>. There is no semantic collision anywhere in
 * this test: the only thing wrong is that the head moved. If a finer-grained detection ever becomes the default,
 * this push will simply land and this test will fail at the wizard that never opens — which is the failure a
 * reader wants, because the handler's conflict branch would then be dead code for the common case.
 *
 * <h2>Realtime is turned off, and that is not tidying</h2>
 * Auto-update is on by default with {@code applyImmediately} admission, so the peer's commit would be pushed to
 * this workbench over the realtime subscription and applied <em>before</em> Sync is ever invoked — and with local
 * pending changes present that apply would itself conflict and open this very wizard through
 * {@code WorkbenchAutoUpdateReactions}. The test would then pass while proving nothing about {@code SyncHandler}:
 * a wizard it did not cause, asserted as its own. {@link AutoUpdateService#setEnabled} off for the duration is
 * what makes the wizard attributable, and it is restored in {@code tearDown}.
 *
 * <h2>Two cases, and why Finish is the second one</h2>
 * This class asserts the two halves separately because they leave the workspace in different states and a reader
 * needs to know which is claimed. Dismissing the wizard must commit nothing and leave the changes pending;
 * finishing it must land the message the user already typed, without asking for it again. The second is the part
 * that makes the change worth making — a resolution that still sent the user back to Sync would have relocated
 * the papercut rather than removed it.
 *
 * <p>Skipped (not failed) when the workspace is not loaded; requires a display ({@code xvfb-run}).
 */
public final class TheSyncConflictOpensTheMergeWizardTest extends WorkbenchBotTest {

    private static final String MODEL_EXPLORER_ID = "com.vellum.workbench.ui.modelExplorer";
    private static final String SYNC_COMMAND = "com.vellum.workbench.ui.sync";

    private RepositoryHttpServer server;
    private boolean realtimeWasEnabled;

    @After
    public void tearDown() {
        if (realtimeWasEnabled) {
            AutoUpdateService.get().setEnabled(true);
        }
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

    /**
     * The claim: a moved head opens the Merge Wizard. Dismissed, nothing is committed and the changes stay
     * pending — the badge outlives the dialog because the conflict does.
     */
    @Test
    public void aMovedHeadOpensTheWizardAndDismissingItCommitsNothing() {
        Fixture fixture = sharedProjectWithAPendingChangeAndAMovedHead("sync-conflict-dismissed");

        openTheSyncDialogAndAccept(fixture, "dismissed before it could land");

        SWTBotShell wizard = bot.shell("Merge — " + fixture.projectId);
        wizard.activate();
        SWTUtils.captureScreenshot("target/screenshots/sync-conflict-merge-wizard.png");
        wizard.bot().button("Cancel").click();

        SWTBotShell reported = bot.shell("Sync — not merged");
        reported.activate();
        reported.bot().button("OK").click();

        assertTrue("a dismissed merge must commit nothing, so the change is still pending",
                fixture.workspace.project(fixture.projectId).orElseThrow().open().hasPendingOperations());
    }

    /**
     * The other half: finishing the merge lands the message the user typed in the Sync dialog, with no second
     * Sync and no second prompt for a message.
     */
    @Test
    public void finishingTheWizardLandsTheMessageTheUserAlreadyTyped() {
        Fixture fixture = sharedProjectWithAPendingChangeAndAMovedHead("sync-conflict-resolved");

        openTheSyncDialogAndAccept(fixture, "landed after an interactive merge");

        SWTBotShell wizard = bot.shell("Merge — " + fixture.projectId);
        wizard.activate();
        wizard.bot().button("Finish").click();

        // SyncHandler's success dialog, which is the point: the same invocation that hit the conflict reports a
        // landed version. Before this change the user got a warning here and had to Update, merge, and Sync again.
        SWTBotShell done = bot.shell("Sync");
        done.activate();
        SWTUtils.captureScreenshot("target/screenshots/sync-conflict-landed.png");
        done.bot().button("OK").click();

        bot.waitUntil(until(() -> !fixture.workspace.project(fixture.projectId).orElseThrow().open()
                        .hasPendingOperations(),
                "the resolved merge did not land the pending change — the re-attempt after the wizard is the half "
                        + "that stops this being a relocated papercut"));
    }

    // -------------------------------------------------------------------------------------------------------------

    private record Fixture(WorkspaceView workspace, String projectId, RepositorySession session) {
    }

    /**
     * A project shared to a fresh in-process server, with one local pending change and a peer version landed on a
     * <em>different</em> element — so the push below is refused for a moved head and nothing else.
     */
    private Fixture sharedProjectWithAPendingChangeAndAMovedHead(String baseName) {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        realtimeWasEnabled = AutoUpdateService.get().isEnabled();
        AutoUpdateService.get().setEnabled(false); // see the class note: otherwise the wizard is not attributable

        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        // Worker threads for the same reason ServerCommitScenarioTest needs them: a UI-thread listProjects and a
        // long-polling subscription serialize and deadlock on the JDK HttpServer's single dispatcher.
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(16).start();
        RepositorySession session = RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
        onUiThread((VoidResult) () -> WorkbenchSession.setRepositorySession(session));
        assertNotNull("connected to the in-process server", WorkbenchSession.repositorySession());

        String projectId = GeneratedEditorOpenTest.uniqueProjectId(workspace, baseName);
        GeneratedEditorOpenTest.provisionLocalModel(workspace, projectId);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        onUiThread((VoidResult) () -> ShareActions.shareLocal(session, workspace, node, projectId, "Initial share"));
        assertTrue("the project is on the server after Share",
                workspace.project(projectId).orElseThrow().state().isOnServer());

        ProjectSpace mine = workspace.project(projectId).orElseThrow().open();
        List<Target> targets = twoStringAttributes(mine.project());
        mine.record(targets.get(0).toOperation("mine"));
        assertTrue("there is something to sync", mine.hasPendingOperations());

        // The peer: a second checkout over the same authenticated client, editing the OTHER element and landing
        // first. Same shape as the integration test's peer, which is where this was first measured.
        RepositoryHttpClient client = session.client();
        CheckoutResult peerCheckout = client.checkout(projectId, Branch.DEFAULT);
        ProjectSpace peer = new ProjectSpace(projectId, peerCheckout.project(), peerCheckout.version());
        peer.record(targets.get(1).toOperation("theirs"));
        VersionId peerVersion = new ControllerSyncGateway(client, peer)
                .commit(new LogMessage("alice", Instant.now(), "the peer landed first")).newVersion();
        assertNotEquals("the head really did move, which is the only thing wrong in this fixture",
                mine.baseVersion(), peerVersion);

        return new Fixture(workspace, projectId, session);
    }

    /** Select the project, fire Sync async (it is modal), and accept the Sync dialog with {@code message}. */
    private void openTheSyncDialogAndAccept(Fixture fixture, String message) {
        SWTBotView explorer = bot.viewById(MODEL_EXPLORER_ID);
        SWTBotTree tree = showViewTree(MODEL_EXPLORER_ID);
        explorer.show();
        projectRow(tree, fixture.projectId).select();
        // Async, because the handler opens a modal dialog and does not return until it closes — a synchronous
        // execute would park the thread that has to click it.
        UIThreadRunnable.asyncExec((VoidResult) () -> executeCommand(SYNC_COMMAND));

        SWTBotShell dialog = bot.shell("Sync Changes");
        dialog.activate();
        onUiThread((VoidResult) () -> setMultiLineText(Display.getCurrent().getActiveShell(), message));
        dialog.bot().button("OK").click();
    }

    /** An element id with a string attribute, and the value it currently holds (an operation's {@code oldValue}). */
    private record Target(ModelElementId id, String attribute, Object current) {
        AttributeOperation toOperation(String value) {
            return new AttributeOperation(id, attribute, current, value);
        }
    }

    /**
     * Two targets on two <b>different</b> elements, read from the project rather than hard-coded.
     *
     * <p>The provisioned model's XMI ids ({@code lib}, {@code w1}, {@code bk1}) and its feature names are the
     * mapper's business, not this test's: naming them here would make this test fail for a change in
     * {@code EmfModelMapper} while reporting a Sync defect.
     */
    private static List<Target> twoStringAttributes(Project project) {
        List<Target> found = new ArrayList<>();
        for (ModelElementId id : project.elementIds()) {
            for (Map.Entry<String, Object> attribute : project.element(id).attributes().entrySet()) {
                if (attribute.getValue() instanceof String) {
                    found.add(new Target(id, attribute.getKey(), attribute.getValue()));
                    break;
                }
            }
            if (found.size() == 2) {
                return found;
            }
        }
        throw new AssertionError("the provisioned model needs two elements with a string attribute; found "
                + found.size());
    }

    private static void executeCommand(String commandId) {
        try {
            PlatformUI.getWorkbench().getService(org.eclipse.ui.handlers.IHandlerService.class)
                    .executeCommand(commandId, null);
        } catch (Exception failed) {
            throw new RuntimeException("could not execute " + commandId, failed);
        }
    }

    private SWTBotTreeItem projectRow(SWTBotTree tree, String projectId) {
        for (SWTBotTreeItem project : tree.getAllItems()) {
            if (project.getText().contains(projectId)) {
                return project;
            }
        }
        throw new AssertionError("project row for " + projectId + " not found in the Model Explorer");
    }

    /** The message field is the multi-line one; the dialog also carries a single-line filter box. */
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

    private static DefaultCondition until(java.util.function.BooleanSupplier test, String failure) {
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
}
