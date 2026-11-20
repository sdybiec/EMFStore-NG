package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.services.PresenceService;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotShell;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.eclipse.ui.PlatformUI;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;

/**
 * <b>The Update, Commit and Sync handlers pass the presence hint to their dialogs.</b>
 *
 * <p>What the hint says is {@code PresenceHintsTest}'s, and that a dialog shows a hint it is given is
 * {@code TheChangeDialogsShowAHintTest}'s. The one line in each handler that asks {@code PresenceService.hintFor} and
 * passes the answer on was the piece between them that nothing ran, because a handler only reaches it with a server
 * session and a shared project. This runs all three for real against an in-process server, with a peer simulated
 * through {@code PresenceService.simulate} on the library, which is the model's root and so lies within the model
 * whatever the containment policy says.
 */
public class TheSyncHandlersPassThePresenceHintTest extends WorkbenchBotTest {

    private static final String MODEL_EXPLORER_ID = "com.vellum.workbench.ui.modelExplorer";
    private static final ModelElementId LIBRARY = ModelElementId.fromString("lib");

    private RepositoryHttpServer server;
    private AutoCloseable alice;

    @After
    public void tearDown() throws Exception {
        if (alice != null) {
            alice.close();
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

    @Test
    public void updateCommitAndSyncShowWhoIsWorkingWhereTheChangesLand() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("me", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(16).start(); // see ServerCommitScenarioTest
        RepositorySession session = RepositoryConnector.connect("localhost", server.port(), false, "me", "pw");
        onUiThread((VoidResult) () -> WorkbenchSession.setRepositorySession(session));

        String projectId = "presence-hint-" + System.nanoTime();
        GeneratedEditorOpenTest.provisionLocalModel(workspace, projectId);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        onUiThread((VoidResult) () -> ShareActions.shareLocal(session, workspace, node, projectId, "Initial share"));
        assertTrue("shared", workspace.project(projectId).orElseThrow().state().isOnServer());

        alice = PresenceService.get().simulate(projectId,
                List.of(new Presence("alice", LIBRARY, Instant.now())));

        // Update: another client renames the library, so the incoming change lands where alice is.
        renameAsAnotherClient(projectId, "Renamed elsewhere");
        String update = hintIn(projectId, "com.vellum.workbench.ui.update", "Update");
        assertTrue("the Update dialog showed no presence hint: " + update,
                update != null && update.startsWith("alice is working in ")
                        && update.endsWith("right now, where these incoming changes land."));

        // Commit and Sync: a change of this workbench's own, to the same library.
        ProjectSpace space = workspace.project(projectId).orElseThrow().open();
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(() -> space);
        space.runOnModelThread(() -> recorder.setAttribute(LIBRARY, "name", "Renamed here"));
        recorder.uninstall();
        assertTrue("the edit is pending", space.hasPendingOperations());

        for (String[] command : new String[][] {
                {"com.vellum.workbench.ui.commit", "Commit Changes"}, {"com.vellum.workbench.ui.sync", "Sync Changes"}}) {
            String hint = hintIn(projectId, command[0], command[1]);
            assertTrue("the " + command[1] + " dialog showed no presence hint: " + hint,
                    hint != null && hint.startsWith("alice is working in ")
                            && hint.endsWith("right now, which these changes touch."));
        }
        assertEquals("both dialogs were cancelled, so the edit is still pending", true,
                workspace.project(projectId).orElseThrow().open().hasPendingOperations());
    }

    /** Runs {@code commandId} on the project's row, reads the hint line in the dialog titled {@code title}, cancels. */
    private String hintIn(String projectId, String commandId, String title) {
        selectProjectRow(projectId);
        UIThreadRunnable.asyncExec((VoidResult) () -> {
            try {
                PlatformUI.getWorkbench().getService(org.eclipse.ui.handlers.IHandlerService.class)
                        .executeCommand(commandId, null);
            } catch (Exception failed) {
                throw new RuntimeException("could not run " + commandId, failed);
            }
        });
        SWTBotShell dialog = bot.shell(title);
        dialog.activate();
        String hint = onUiThread((org.eclipse.swtbot.swt.finder.results.Result<String>) () -> {
            List<String> labels = new ArrayList<>();
            collectLabels(dialog.widget, labels);
            return labels.stream().filter(text -> text.startsWith("alice ")).findFirst().orElse(null);
        });
        dialog.bot().button("Cancel").click();
        return hint;
    }

    private static void collectLabels(Control control, List<String> into) {
        if (control instanceof Label label && label.getText() != null) {
            into.add(label.getText());
        }
        if (control instanceof Composite composite) {
            for (Control child : composite.getChildren()) {
                collectLabels(child, into);
            }
        }
    }

    private void selectProjectRow(String projectId) {
        bot.viewById(MODEL_EXPLORER_ID).show();
        SWTBotTree tree = showViewTree(MODEL_EXPLORER_ID);
        SWTBotTreeItem row = null;
        for (SWTBotTreeItem candidate : tree.getAllItems()) {
            if (candidate.getText().contains(projectId)) {
                row = candidate;
            }
        }
        assertTrue("no Model Explorer row for " + projectId, row != null);
        row.select();
    }

    private void renameAsAnotherClient(String projectId, String name) {
        RepositoryHttpClient peer = new RepositoryHttpClient(URI.create("http://localhost:" + server.port()),
                HttpClient.newHttpClient());
        peer.login("me", "pw"); // a second session of the same account: a second client, as far as Update can tell
        CheckoutResult checkout = peer.checkout(projectId, Branch.DEFAULT);
        ProjectSpace space = new ProjectSpace(projectId, checkout.project(), checkout.version());
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(() -> space);
        recorder.setAttribute(LIBRARY, "name", name);
        assertTrue("the other client's commit was refused",
                new ControllerSyncGateway(peer, space).commit(new LogMessage("me", Instant.now(), "rename"))
                        .isCommitted());
    }
}
