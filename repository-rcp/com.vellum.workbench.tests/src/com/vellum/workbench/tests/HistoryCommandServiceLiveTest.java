package com.vellum.workbench.tests;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.PortableHistoryBundle;
import com.humanfactor.emf.repository.clientkit.repo.RepositoryGateway;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.vellum.workbench.emf.ExportHistoryHandler;
import com.vellum.workbench.emf.ImportHistoryHandler;
import com.vellum.workbench.ui.actions.RemoteRoles;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.SavedServer;
import com.vellum.workbench.ui.session.SavedServerRegistry;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import org.eclipse.core.commands.Command;
import org.eclipse.core.commands.Parameterization;
import org.eclipse.core.commands.ParameterizedCommand;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.utils.SWTUtils;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotShell;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.commands.ICommandService;
import org.eclipse.ui.handlers.IHandlerService;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;

/**
 * The Export/Import History commands driven through the Eclipse <b>command service</b>: rather than calling the handler
 * cores directly, this selects the real tree nodes and invokes {@code com.vellum.workbench.ui.exportHistory} /
 * {@code importHistory} by id (as a {@link ParameterizedCommand}), so the full dispatch runs — command → enablement
 * ({@code enabledWhen}) → the registered handler's {@code execute} → {@link com.vellum.workbench.emf.HistoryPortability}.
 * Optional {@code path}/{@code projectId} command parameters stand in for the Save/Open/id dialogs so the flow runs
 * headlessly. Exports the selected remote project to a {@code .vellumhistory} file, then imports it back on the selected
 * server root as a new project, and captures both under the server root. Requires a display ({@code xvfb-run}).
 */
public class HistoryCommandServiceLiveTest extends WorkbenchBotTest {

    private static final String REPOSITORIES_VIEW_ID = "com.vellum.workbench.ui.modelRepositories";
    private static final String MODEL_NAME = "Extended Library";

    private RepositoryHttpServer server;
    private RepositorySession session;
    private Path bundleFile;
    private Path quickExportFile;

    @After
    public void tearDown() throws Exception {
        UIThreadRunnable.syncExec((VoidResult) () -> {
            WorkbenchSession.setRepositorySession(null);
            if (session != null) {
                WorkbenchSession.removeRepositorySession(session);
            }
            if (server != null) {
                SavedServerRegistry.remove("localhost", server.port());
            }
        });
        if (server != null) {
            server.stop();
        }
        if (bundleFile != null) {
            Files.deleteIfExists(bundleFile);
        }
        if (quickExportFile != null) {
            Files.deleteIfExists(quickExportFile);
        }
    }

    @Test
    public void exportAndImportCommandsRunThroughTheCommandService() throws Exception {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        // Boot, connect, and share — sharing makes alice the project's ADMIN (export is admin-gated).
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(16).start();
        session = RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");

        String projectId = uniqueProjectId(workspace, "command-scenario");
        provisionLocalModel(workspace, projectId);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        UIThreadRunnable.syncExec((VoidResult) () -> {
            ShareActions.shareLocal(session, workspace, node, projectId, "Initial share");
            WorkbenchSession.setRepositorySession(session);
            WorkbenchSession.addRepositorySession(session);
            SavedServerRegistry.upsert(new SavedServer("localhost", server.port(), false, "alice"));
        });

        String rootLabel = "localhost:" + server.port();
        SWTBotView repositories = bot.viewById(REPOSITORIES_VIEW_ID);
        repositories.show();
        SWTBotTree tree = showViewTree("com.vellum.workbench.ui.modelRepositories");
        bot.waitUntil(condition(() -> serverRootHas(tree, projectId), "the shared project did not appear"));

        // 1. Select the remote project row and wait for its ADMIN role (export's enabledWhen is admin-gated).
        selectChild(tree, rootLabel, projectId);
        repositories.setFocus();
        bot.waitUntil(condition(() -> {
            Role role = RemoteRoles.of(projectId);
            return role != null && role.satisfies(Role.ADMIN);
        }, "the caller's ADMIN role did not resolve"));

        // Run com.vellum.workbench.ui.exportHistory through the command service, path supplied as a parameter.
        bundleFile = Files.createTempFile("command-history", ".vellumhistory");
        executeCommand("com.vellum.workbench.ui.exportHistory",
                new String[][] {{ExportHistoryHandler.PARAM_PATH, bundleFile.toString()}});
        bot.waitUntil(condition(() -> bundleFile.toFile().length() > 0,
                "the export command did not write the history file"));
        byte[] written = Files.readAllBytes(bundleFile);
        assertTrue("the exported file carries the metamodel (self-contained)", PortableHistoryBundle.isPortable(written));

        // 1b. Quick Export History: same command, but the menu's "@default" path parameter — the handler writes to the
        //     default location without a Save dialog and confirms with a MessageDialog we dismiss.
        quickExportFile = Path.of(System.getProperty("user.home"), "vellum-exports", projectId + ".vellumhistory");
        Files.deleteIfExists(quickExportFile);
        executeCommandDismissingDialog("com.vellum.workbench.ui.exportHistory",
                new String[][] {{ExportHistoryHandler.PARAM_PATH, ExportHistoryHandler.QUICK_PATH}},
                "Export Project History", "target/screenshots/model-repositories-quick-export.png");
        bot.waitUntil(condition(() -> quickExportFile.toFile().length() > 0,
                "the quick-export command did not write to the default location"));
        assertTrue("the quick-exported file carries the metamodel too",
                PortableHistoryBundle.isPortable(Files.readAllBytes(quickExportFile)));

        // 2. Select the server root and run com.vellum.workbench.ui.importHistory through the command service.
        String importedId = projectId + "-copy";
        selectRoot(tree, rootLabel);
        repositories.setFocus();
        executeCommand("com.vellum.workbench.ui.importHistory", new String[][] {
                {ImportHistoryHandler.PARAM_PATH, bundleFile.toString()},
                {ImportHistoryHandler.PARAM_PROJECT_ID, importedId}});

        RepositoryGateway gateway = session.repositories();
        SessionId sessionId = session.connection().session().orElseThrow().session();
        bot.waitUntil(condition(
                () -> gateway.listProjects(sessionId).stream().anyMatch(p -> p.projectId().equals(importedId)),
                "the import command did not create the project on the server"));
        assertNotNull("the imported project is present", service.getHistory(importedId, "trunk"));

        // Both the original and the imported copy appear under the server root — capture it.
        bot.waitUntil(condition(() -> serverRootHas(tree, projectId) && serverRootHas(tree, importedId),
                "the original and imported projects did not both appear under the server root"));
        SWTUtils.captureScreenshot("target/screenshots/model-repositories-history-command-service.png");
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    private static void executeCommand(String commandId, String[][] parameters) {
        UIThreadRunnable.syncExec((VoidResult) () -> runCommand(commandId, parameters));
    }

    /**
     * Runs a command that opens a (blocking) confirmation dialog: dispatches it {@code asyncExec} so the modal does not
     * block the test thread, optionally screenshots the dialog, then dismisses it so the command completes.
     */
    private void executeCommandDismissingDialog(String commandId, String[][] parameters, String dialogTitle,
            String screenshotPath) {
        UIThreadRunnable.asyncExec((VoidResult) () -> runCommand(commandId, parameters));
        SWTBotShell dialog = bot.shell(dialogTitle);
        dialog.activate();
        if (screenshotPath != null) {
            SWTUtils.captureScreenshot(screenshotPath);
        }
        dialog.bot().button("OK").click();
    }

    private static void runCommand(String commandId, String[][] parameters) {
        try {
            ICommandService commandService = PlatformUI.getWorkbench().getService(ICommandService.class);
            IHandlerService handlerService = PlatformUI.getWorkbench().getService(IHandlerService.class);
            Command command = commandService.getCommand(commandId);
            Parameterization[] parameterizations = new Parameterization[parameters.length];
            for (int i = 0; i < parameters.length; i++) {
                parameterizations[i] = new Parameterization(command.getParameter(parameters[i][0]), parameters[i][1]);
            }
            handlerService.executeCommand(new ParameterizedCommand(command, parameterizations), null);
        } catch (Exception failed) {
            throw new AssertionError("could not execute " + commandId + " through the command service", failed);
        }
    }

    private static boolean serverRootHas(SWTBotTree tree, String projectId) {
        for (SWTBotTreeItem root : tree.getAllItems()) {
            root.expand();
            for (SWTBotTreeItem child : root.getItems()) {
                if (child.getText().contains(projectId)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void selectChild(SWTBotTree tree, String rootLabel, String childId) {
        for (SWTBotTreeItem root : tree.getAllItems()) {
            if (root.getText().contains(rootLabel)) {
                root.expand();
                for (SWTBotTreeItem child : root.getItems()) {
                    if (child.getText().contains(childId)) {
                        child.select();
                        return;
                    }
                }
            }
        }
        throw new AssertionError("no child " + childId + " under " + rootLabel);
    }

    private static void selectRoot(SWTBotTree tree, String rootLabel) {
        for (SWTBotTreeItem root : tree.getAllItems()) {
            if (root.getText().contains(rootLabel)) {
                root.select();
                return;
            }
        }
        throw new AssertionError("no server root " + rootLabel);
    }

    private static DefaultCondition condition(BooleanSupplier test, String failure) {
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
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI(projectId + ".xmi"));
        Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
        library.setName(projectId + " Library");
        resource.getContents().add(library);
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
