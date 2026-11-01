package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.clientkit.history.HistoryRow;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.actions.BackgroundWork;
import com.vellum.workbench.ui.HistoryBrowserView;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Tag Version: attaches a named tag to the version selected in the History Browser (M7 tags), through the History
 * model's {@code HistoryGateway}. Requires WRITE on the project; the browser reloads so the Tags column shows it.
 */
public final class TagVersionHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        HistoryBrowserView view = historyView(event);
        if (view == null) {
            MessageDialog.openInformation(shell, "Tag Version", "Open the History Browser first.");
            return null;
        }
        List<HistoryRow> rows = selectedRows(event);
        if (rows.size() != 1) {
            MessageDialog.openInformation(shell, "Tag Version", "Select a single version to tag.");
            return null;
        }
        VersionId version = rows.get(0).entry().id();
        InputDialog dialog = new InputDialog(shell, "Tag Version", "Tag name for version " + version.value() + ":", "",
                name -> name == null || name.isBlank() ? "A tag name is required" : null);
        if (dialog.open() != Window.OK) {
            return null;
        }
        try {
            // Off the display thread: tagging is a round trip, and the view has no shell to open a dialog
            // with — which is why this is wrapped at the handler rather than inside tagVersion.
            String name = dialog.getValue().trim();
            BackgroundWork.run(shell, "Tagging " + version.value() + " as " + name + "…",
                    () -> view.tagVersion(version, name));
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Tag Version",
                    "Could not tag version " + version.value() + ".\n\n" + failed.getMessage());
        }
        return null;
    }

    private static HistoryBrowserView historyView(ExecutionEvent event) {
        IWorkbenchPart part = HandlerUtil.getActivePart(event);
        if (part instanceof HistoryBrowserView active) {
            return active;
        }
        var window = HandlerUtil.getActiveWorkbenchWindow(event);
        if (window == null || window.getActivePage() == null) {
            return null;
        }
        return (HistoryBrowserView) window.getActivePage().findView(HistoryBrowserView.ID);
    }

    private static List<HistoryRow> selectedRows(ExecutionEvent event) {
        List<HistoryRow> rows = new ArrayList<>();
        ISelection selection = HandlerUtil.getCurrentSelection(event);
        if (selection instanceof IStructuredSelection structured) {
            for (Object element : structured.toList()) {
                if (element instanceof HistoryRow row) {
                    rows.add(row);
                }
            }
        }
        return rows;
    }
}
