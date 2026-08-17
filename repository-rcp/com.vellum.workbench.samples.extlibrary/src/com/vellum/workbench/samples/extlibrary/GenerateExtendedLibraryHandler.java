package com.vellum.workbench.samples.extlibrary;

import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.lang.reflect.InvocationTargetException;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.dialogs.ProgressMonitorDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.jface.wizard.WizardDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The "Generate Extended Library…" onboarding action: prompts for {@link GeneratorParameters} through
 * {@link ExtendedLibraryWizard}, then generates a synthetic Extended Library model and provisions it as a
 * {@code LOCAL} Vellum project — the parameterized counterpart to the one-click "Load Example: Gutenberg Library"
 * action ({@code LoadSampleLibraryHandler}). Like that action, when a server is connected it offers to Share the
 * fresh project, dropping an evaluator straight into the commit / update / sync / compare workflow.
 *
 * <p><strong>Scaffold status.</strong> The wizard, the progress dialog, and the share offer are wired. The single
 * generate-and-map step — {@link #provision} — is the seam that needs the generated {@code org.eclipse.emf.examples.library}
 * model (it drives {@code EXTLibraryFactory} through {@link ExtendedLibraryGenerator} and maps the graph with
 * {@code EmfModelMapper}); until that bundle lands it raises a clear error rather than silently doing nothing.
 */
public final class GenerateExtendedLibraryHandler extends AbstractHandler {

    /** Base project id for the generated sample; deduped ({@code -2}, {@code -3}, …) so re-runs don't collide. */
    private static final String DEFAULT_PROJECT_ID = "extended-library";

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        WorkspaceModel workspace = WorkbenchSession.workspaceModel();
        if (workspace == null || !workspace.isLoaded()) {
            MessageDialog.openError(shell, "Generate Extended Library", "The workspace is not ready yet.");
            return null;
        }

        ExtendedLibraryWizard wizard = new ExtendedLibraryWizard();
        if (new WizardDialog(shell, wizard).open() != Window.OK) {
            return null;
        }
        GeneratorParameters params = wizard.parameters();
        if (params == null) {
            return null;
        }

        String projectId = uniqueProjectId(workspace, DEFAULT_PROJECT_ID);
        ProjectNode[] created = new ProjectNode[1];
        try {
            new ProgressMonitorDialog(shell).run(true, false, monitor -> {
                monitor.beginTask("Generating the Extended Library sample…", IProgressMonitor.UNKNOWN);
                created[0] = provision(workspace, params, projectId);
                monitor.done();
            });
        } catch (InvocationTargetException failed) {
            Throwable cause = failed.getCause() != null ? failed.getCause() : failed;
            MessageDialog.openError(shell, "Generate Extended Library",
                    "Could not generate the Extended Library sample.\n\n" + cause.getMessage());
            return null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }

        offerShare(shell, workspace, created[0], projectId);
        return null;
    }

    /**
     * Generate the model and provision it as a LOCAL project. The model-production seam — see the class Javadoc.
     * Once {@code org.eclipse.emf.examples.library} is generated:
     * <pre>
     *   ResourceSet rs = EmfModelMapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
     *   XMIResource res = (XMIResource) rs.createResource(URI.createURI("extended-library.xmi"));
     *   new ExtendedLibraryGenerator(params).populate(res);
     *   Project project = new EmfModelMapper().toStructuredProject(res, "Extended Library", EXTLibraryPackage.eNS_URI);
     *   // register EXTLibraryPackage.eINSTANCE with the workbench MetamodelRegistry so Open Model can resolve it
     *   return workspace.createLocal(projectId, projectId, project);
     * </pre>
     */
    private static ProjectNode provision(WorkspaceModel workspace, GeneratorParameters params, String projectId) {
        // Building the graph needs the generated factory; populate() throws until the model bundle is on the classpath.
        new ExtendedLibraryGenerator(params).populate(null);
        throw new UnsupportedOperationException("unreachable: populate() throws in the scaffold");
    }

    /** After a successful local generation, offer to promote it to the connected server (or guide when offline). */
    private static void offerShare(Shell shell, WorkspaceModel workspace, ProjectNode node, String projectId) {
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            MessageDialog.openInformation(shell, "Generate Extended Library",
                    "Generated " + projectId + " as a local project. Connect to a server and use Share… to promote it.");
            return;
        }
        boolean share = MessageDialog.openQuestion(shell, "Generate Extended Library",
                "Generated " + projectId + " as a local project.\n\nShare it to the connected server now?");
        if (!share) {
            MessageDialog.openInformation(shell, "Generate Extended Library",
                    "Generated " + projectId + " as a local project. Use Share… when you're ready to promote it.");
            return;
        }
        try {
            VersionId root = ShareActions.shareLocal(session, workspace, node, projectId, "share sample " + projectId);
            MessageDialog.openInformation(shell, "Generate Extended Library",
                    "Shared " + projectId + " to the server at " + root.value()
                            + ". Commit, Update, Sync, Compare and Permissions are ready to try.");
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Generate Extended Library",
                    "Generated " + projectId + " locally, but sharing it failed.\n\n" + failed.getMessage());
        }
    }

    /** {@code base}, or {@code base-2}, {@code base-3}, … so a re-run does not collide with an earlier generation. */
    private static String uniqueProjectId(WorkspaceModel workspace, String base) {
        if (workspace.project(base).isEmpty()) {
            return base;
        }
        for (int n = 2; ; n++) {
            String candidate = base + "-" + n;
            if (workspace.project(candidate).isEmpty()) {
                return candidate;
            }
        }
    }
}
