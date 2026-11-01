package com.vellum.workbench.ui.handlers;

import com.vellum.workbench.ui.actions.BackgroundWork;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Disconnect action (M4): ends the active session on the server ({@code POST /logout}, so the token is invalidated
 * at once rather than left to lapse by TTL), drops the in-memory session token
 * ({@link com.humanfactor.emf.repository.clientkit.repo.ServerSession#logout}), and removes it from the session
 * registry (P1 multi-server) — the last remaining server becomes active, or the views empty when it was the only one.
 * The server logout is best-effort — a network blip never blocks the local disconnect. Local checkouts and editing are
 * unaffected — only the server session is released (spec §13.4).
 */
public final class DisconnectHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session != null) {
            // Off the display thread: best-effort is about the outcome, not the wait. The transport swallows a
            // failed logout, but it still waits for the connect timeout first, so disconnecting from a server that
            // has gone away froze the workbench for exactly as long as it takes to notice.
            BackgroundWork.run(HandlerUtil.getActiveShell(event), "Disconnecting…",
                    () -> session.client().logout()); // invalidate the session server-side (best-effort)
            session.connection().logout(); // drop the in-memory session token (local; no round trip)
            // Drop only the active server (P1 multi-server); any other connected servers remain and one of them
            // becomes active. With a single connection this empties the views exactly as before.
            WorkbenchSession.removeRepositorySession(session);
        }
        return null;
    }
}
