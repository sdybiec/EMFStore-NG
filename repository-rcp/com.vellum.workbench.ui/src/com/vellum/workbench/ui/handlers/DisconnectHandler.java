package com.vellum.workbench.ui.handlers;

import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;

/**
 * The Disconnect action (M4): ends the active session on the server ({@code POST /logout}, so the token is invalidated
 * at once rather than left to lapse by TTL), drops the in-memory session token
 * ({@link com.humanfactor.emf.repository.clientkit.repo.ServerConnection#logout}), and removes it from the session
 * registry (P1 multi-server) — the last remaining server becomes active, or the views empty when it was the only one.
 * The server logout is best-effort — a network blip never blocks the local disconnect. Local checkouts and editing are
 * unaffected — only the server session is released (spec §13.4).
 */
public final class DisconnectHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session != null) {
            session.client().logout();     // invalidate the session server-side (best-effort)
            session.connection().logout(); // drop the in-memory session token
            // Drop only the active server (P1 multi-server); any other connected servers remain and one of them
            // becomes active. With a single connection this empties the views exactly as before.
            WorkbenchSession.removeRepositorySession(session);
        }
        return null;
    }
}
