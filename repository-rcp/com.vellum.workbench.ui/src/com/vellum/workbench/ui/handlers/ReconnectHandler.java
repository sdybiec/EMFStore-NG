package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor.Connectivity;
import com.vellum.workbench.ui.services.SyncEngineService;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The manual Reconnect action (ADR&nbsp;0006, Phase&nbsp;3): actively re-checks the server's reachability now (a
 * {@code GET /readyz} probe through the {@link com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor}) and,
 * if it returns to {@code ONLINE}, the {@link SyncEngineService sync engine} drains any queued offline commits. The
 * connectivity heartbeat already probes on its own while offline; this lets an impatient user try immediately.
 */
public final class ReconnectHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        Connectivity result = SyncEngineService.get().reconnectNow();
        if (result == null) {
            MessageDialog.openInformation(shell, "Reconnect", "Connect to a server first.");
        } else if (result == Connectivity.ONLINE) {
            MessageDialog.openInformation(shell, "Reconnect",
                    "Connected — the server is reachable. Any changes queued while offline will sync.");
        } else {
            MessageDialog.openWarning(shell, "Reconnect",
                    "Still offline — the server could not be reached. The workbench will keep retrying automatically.");
        }
        return null;
    }
}
