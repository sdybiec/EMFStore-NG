package com.vellum.workbench.ui.handlers;

import com.vellum.workbench.ui.actions.BackgroundWork;
import com.vellum.workbench.ui.session.RepositoryServerNode;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The per-node Disconnect action (P2 multi-server; drill-down {@code vellum-rcp-model-repositories-vs-emfstore.md}
 * §9.2): disconnects the <b>server root selected</b> in the Model Repositories view — logs out that one session on the
 * server, drops its token, and removes it from the registry — leaving any other connected servers untouched. This is
 * the counterpart to EMFStore's per-node Logout; the global Disconnect (main menu) still drops the active server.
 * Local checkouts of the disconnected server's projects are unaffected — only the server session is released.
 */
public final class DisconnectServerHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        if (!(HandlerUtil.getCurrentSelection(event) instanceof IStructuredSelection selection)
                || !(selection.getFirstElement() instanceof RepositoryServerNode node)) {
            return null;
        }
        RepositorySession session = node.session();
        if (session != null) {
            // Off the display thread, for the reason DisconnectHandler records: a swallowed failure is still a wait.
            BackgroundWork.run(HandlerUtil.getActiveShell(event), "Disconnecting…",
                    () -> session.client().logout()); // invalidate the session server-side (best-effort)
            session.connection().logout(); // drop the in-memory session token (local; no round trip)
            WorkbenchSession.removeRepositorySession(session);
        }
        return null;
    }
}
