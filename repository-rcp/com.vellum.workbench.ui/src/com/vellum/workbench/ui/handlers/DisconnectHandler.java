package com.vellum.workbench.ui.handlers;

import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;

/**
 * The Disconnect action (M4): drops the in-memory session token ({@link com.humanfactor.emf.repository.clientkit.repo.ServerConnection#logout})
 * and clears the published {@link RepositorySession}, which empties the Model Repositories and History Browser
 * views. Local checkouts and editing are unaffected — only the server session is released (spec §13.4).
 */
public final class DisconnectHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session != null) {
            session.connection().logout();
        }
        WorkbenchSession.setRepositorySession(null);
        return null;
    }
}
