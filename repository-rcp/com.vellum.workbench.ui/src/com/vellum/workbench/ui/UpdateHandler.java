package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.merge.FileConflictRenderer;
import com.humanfactor.emf.repository.clientkit.merge.MergeSession;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.wizard.WizardDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Update action (M5 entry point for the M6 merge): pulls incoming changes for the checked-out project selected
 * in the Model Explorer over a per-project {@link ControllerSyncGateway}. A clean update reports its new version; a
 * {@code CONFLICT} opens the {@link MergeWizard} over the conflict inbox (with choose-side file rendering), which
 * applies the resolved merge on finish. Enough of M5 to reach the wizard — the full commit/update dialogs are a
 * separate slice.
 */
public final class UpdateHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        RepositorySession repositorySession = WorkbenchSession.repositorySession();
        if (repositorySession == null) {
            MessageDialog.openInformation(shell, "Update", "Connect to a server first.");
            return null;
        }
        ProjectNode project = selectedProject(event);
        if (project == null) {
            MessageDialog.openInformation(shell, "Update", "Select a checked-out project in the Model Explorer.");
            return null;
        }

        ProjectSpace space;
        SyncGateway sync;
        UpdateResult result;
        try {
            space = project.open();
            sync = new ControllerSyncGateway(repositorySession.client(), space);
            result = sync.update();
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Update failed",
                    "Could not update " + project.projectId() + ".\n\n" + failed.getMessage());
            return null;
        }

        switch (result.status()) {
            case UP_TO_DATE -> MessageDialog.openInformation(shell, "Update",
                    project.projectId() + " is already up to date.");
            case UPDATED, MERGED -> MessageDialog.openInformation(shell, "Update",
                    "Updated " + project.projectId() + " to " + result.version().value() + ".");
            case CONFLICT -> {
                MergeSession merge = new MergeSession(sync.conflicts(), new FileConflictRenderer(space.project()));
                new WizardDialog(shell, new MergeWizard(project.projectId(), merge, sync)).open();
            }
            default -> MessageDialog.openInformation(shell, "Update", "Update finished: " + result.status() + ".");
        }
        return null;
    }

    private static ProjectNode selectedProject(ExecutionEvent event) {
        ISelection selection = HandlerUtil.getCurrentSelection(event);
        if (selection instanceof IStructuredSelection structured && !structured.isEmpty()) {
            Object first = structured.getFirstElement();
            if (first instanceof ProjectNode project) {
                return project;
            }
            if (first instanceof StructuredEntry entry) {
                return entry.project();
            }
        }
        return null;
    }
}
