package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.client.workspace.UserSession;
import com.humanfactor.emf.repository.clientkit.repo.RemoteProjectDetails;
import com.humanfactor.emf.repository.security.SessionId;
import com.vellum.workbench.ui.actions.Checkouts;
import com.vellum.workbench.ui.dialogs.ProjectPropertiesDialog;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Project-properties action (drill-down {@code vellum-rcp-model-repositories.md}): opens a read-only dialog of the
 * selected remote project's properties — its head version and author, branch count, and the caller's role — over
 * the kit's lazy {@link RemoteProjectDetails} fetch. A per-project server round-trip, so it runs only on demand.
 */
public final class ProjectPropertiesHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            MessageDialog.openInformation(shell, "Project Properties", "Connect to a server first.");
            return null;
        }
        String projectId = Checkouts.selectedProjectId(event);
        if (projectId == null) {
            MessageDialog.openInformation(shell, "Project Properties",
                    "Select a project in the Model Repositories view.");
            return null;
        }
        RemoteProjectDetails details;
        try {
            SessionId sessionId = session.connection().session().orElseThrow().session();
            details = session.repositories().details(sessionId, projectId);
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Project Properties",
                    "Could not read the properties of '" + projectId + "'.\n\n" + failed.getMessage());
            return null;
        }
        String user = session.connection().session().map(UserSession::username).orElse(null);
        new ProjectPropertiesDialog(shell, details, user).open();
        return null;
    }
}
