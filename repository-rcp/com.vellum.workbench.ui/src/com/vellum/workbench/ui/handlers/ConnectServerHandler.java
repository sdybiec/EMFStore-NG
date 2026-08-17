package com.vellum.workbench.ui.handlers;

import com.vellum.workbench.ui.dialogs.ConnectDialog;
import com.vellum.workbench.ui.session.RepositoryServerNode;
import com.vellum.workbench.ui.session.SavedServer;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The per-node Connect action (P3 saved-servers registry; drill-down
 * {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.3): re-connects a saved-but-disconnected server root. Opens
 * the {@link ConnectDialog} <b>prefilled</b> with the saved server's coordinates (host/port/TLS/user) so only the
 * password is needed, then runs the same connect+save flow as the global Connect ({@link ConnectHandler#connectFrom}).
 */
public final class ConnectServerHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        if (!(HandlerUtil.getCurrentSelection(event) instanceof IStructuredSelection selection)
                || !(selection.getFirstElement() instanceof RepositoryServerNode node)) {
            return null;
        }
        Shell shell = HandlerUtil.getActiveShell(event);
        SavedServer saved = node.saved();
        ConnectHandler.connectFrom(shell, new ConnectDialog(shell, saved.host(), saved.port(), saved.tls(),
                saved.user()));
        return null;
    }
}
