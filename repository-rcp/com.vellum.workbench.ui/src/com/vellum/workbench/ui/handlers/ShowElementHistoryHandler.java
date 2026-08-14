package com.vellum.workbench.ui.handlers;

import com.vellum.workbench.ui.HistoryBrowserView;
import com.vellum.workbench.ui.providers.StructuredEntry;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The element-scoped history action (M7; drill-down {@code vellum-rcp-history-browser.md} §8): scopes the History
 * Browser to the model node selected in the Model Explorer — showing only the versions whose change set touched that
 * element ("every commit that touched E"). The involvement test and the filter are the kit's
 * {@link com.humanfactor.emf.repository.clientkit.history.HistoryModel#rowsInvolving}; this only resolves the selected
 * node and opens/steers the History Browser.
 */
public final class ShowElementHistoryHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        StructuredEntry entry = selectedEntry(event);
        if (entry == null) {
            MessageDialog.openInformation(shell, "Element History",
                    "Select a model or file node in the Model Explorer.");
            return null;
        }
        IWorkbenchWindow window = HandlerUtil.getActiveWorkbenchWindow(event);
        IWorkbenchPage page = window == null ? null : window.getActivePage();
        if (page == null) {
            return null;
        }
        try {
            HistoryBrowserView view = (HistoryBrowserView) page.showView(HistoryBrowserView.ID);
            view.scopeToElement(entry.project(), entry.node().id(), entry.node().name());
        } catch (PartInitException failed) {
            MessageDialog.openError(shell, "Element History",
                    "Could not open the History Browser.\n\n" + failed.getMessage());
        }
        return null;
    }

    private static StructuredEntry selectedEntry(ExecutionEvent event) {
        ISelection selection = HandlerUtil.getCurrentSelection(event);
        if (selection instanceof IStructuredSelection structured
                && structured.getFirstElement() instanceof StructuredEntry entry) {
            return entry;
        }
        return null;
    }
}
