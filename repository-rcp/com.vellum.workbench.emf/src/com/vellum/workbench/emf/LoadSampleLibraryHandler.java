package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.samples.SampleLibrary;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.lang.reflect.InvocationTargetException;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.dialogs.ProgressMonitorDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The "Load Example: Gutenberg Library" onboarding action (drill-down {@code vellum-rcp-emf-onboarding.md} §6): a
 * one-click trial that registers the bundled Library + Person metamodels and provisions the {@code gutenberg.library}
 * sample as a {@code LOCAL} project through the headless {@link SampleLibrary} provisioner — no file-picking, no
 * server required. When a server is connected it then offers to Share the fresh project (mint v0), so an evaluator
 * lands directly in the full commit / update / sync / compare / permissions workflow.
 *
 * <p>Provisioning maps a large real model (thousands of elements), so it runs under a progress dialog off the UI
 * thread. The new project appears in the Model Explorer via the workspace's {@code added} event.
 */
public final class LoadSampleLibraryHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        if (workspace == null || !workspace.isLoaded()) {
            MessageDialog.openError(shell, "Load Example", "The workspace is not ready yet.");
            return null;
        }

        String projectId = uniqueProjectId(workspace, SampleLibrary.DEFAULT_PROJECT_ID);
        SampleLibrary sample = new SampleLibrary();
        ProjectSpaceView[] created = new ProjectSpaceView[1];
        try {
            new ProgressMonitorDialog(shell).run(true, false, monitor -> {
                monitor.beginTask("Loading the Gutenberg Library sample…", IProgressMonitor.UNKNOWN);
                created[0] = sample.provisionLocal(workspace, WorkbenchMetamodels.registry(), projectId);
                monitor.done();
            });
        } catch (InvocationTargetException failed) {
            Throwable cause = failed.getCause() != null ? failed.getCause() : failed;
            MessageDialog.openError(shell, "Load Example",
                    "Could not load the Gutenberg Library sample.\n\n" + cause.getMessage());
            return null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }

        offerShare(shell, workspace, created[0], projectId);
        return null;
    }

    /** After a successful local import, offer to promote it to the connected server (or guide when offline). */
    private static void offerShare(Shell shell, WorkspaceView workspace, ProjectSpaceView node, String projectId) {
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            MessageDialog.openInformation(shell, "Load Example",
                    "Imported " + projectId + " as a local project. Connect to a server and use Share… to promote it.");
            return;
        }
        boolean share = MessageDialog.openQuestion(shell, "Load Example",
                "Imported " + projectId + " as a local project.\n\nShare it to the connected server now?");
        if (!share) {
            MessageDialog.openInformation(shell, "Load Example",
                    "Imported " + projectId + " as a local project. Use Share… when you're ready to promote it.");
            return;
        }
        try {
            VersionId root = ShareActions.shareInteractively(shell, session, workspace, node, projectId, "share sample " + projectId);
            MessageDialog.openInformation(shell, "Load Example",
                    "Shared " + projectId + " to the server at " + root.value()
                            + ". Commit, Update, Sync, Compare and Permissions are ready to try.");
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Load Example",
                    "Imported " + projectId + " locally, but sharing it failed.\n\n" + failed.getMessage());
        }
    }

    /** {@code base}, or {@code base-2}, {@code base-3}, … so a re-run does not collide with an earlier import. */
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
