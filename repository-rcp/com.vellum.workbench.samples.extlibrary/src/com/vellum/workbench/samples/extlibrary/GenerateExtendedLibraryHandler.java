package com.vellum.workbench.samples.extlibrary;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.lang.reflect.InvocationTargetException;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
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
 * <p>Provisioning generates the graph with {@link ExtendedLibraryGenerator} into an XMI {@code Resource}, maps it to a
 * versioned {@code Project} with {@link EmfModelMapper#toStructuredProject}, and creates a durable {@code LOCAL}
 * project. The generated model's {@code EXTLibraryPackage} is globally registered (its {@code generated_package}
 * extension), so the reflective/generated editor resolves the metamodel by nsURI when the model is later opened.
 */
public final class GenerateExtendedLibraryHandler extends AbstractHandler {

    /** Base project id for the generated sample; deduped ({@code -2}, {@code -3}, …) so re-runs don't collide. */
    private static final String DEFAULT_PROJECT_ID = "extended-library";

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        WorkspaceView workspace = WorkbenchSession.workspaceView();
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
        ProjectSpaceView[] created = new ProjectSpaceView[1];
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

    /** The model name shown on the reserved Model node in the Model Explorer. */
    private static final String MODEL_NAME = "Extended Library";

    /**
     * Generate the model and provision it as a LOCAL project: build the graph into an XMI resource, map it to a
     * versioned {@code Project} (each EObject's XMI id becomes its stable element id), and create the local project.
     */
    private static ProjectSpaceView provision(WorkspaceView workspace, GeneratorParameters params, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI("extended-library.xmi"));
        new ExtendedLibraryGenerator(params).populate(resource);
        Project project = mapper.toStructuredProject(resource, MODEL_NAME, EXTLibraryPackage.eNS_URI);
        return workspace.createLocal(projectId, projectId, project);
    }

    /** After a successful local generation, offer to promote it to the connected server (or guide when offline). */
    private static void offerShare(Shell shell, WorkspaceView workspace, ProjectSpaceView node, String projectId) {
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
            VersionId root = ShareActions.shareInteractively(shell, session, workspace, node, projectId, "share sample " + projectId);
            MessageDialog.openInformation(shell, "Generate Extended Library",
                    "Shared " + projectId + " to the server at " + root.value()
                            + ". Commit, Update, Sync, Compare and Permissions are ready to try.");
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Generate Extended Library",
                    "Generated " + projectId + " locally, but sharing it failed.\n\n" + failed.getMessage());
        }
    }

    /** {@code base}, or {@code base-2}, {@code base-3}, … so a re-run does not collide with an earlier generation. */
    private static String uniqueProjectId(WorkspaceView workspace, String base) {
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
