package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.clientkit.history.HistoryRow;
import com.vellum.workbench.ui.actions.BackgroundWork;
import com.vellum.workbench.ui.HistoryBrowserView;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.dialogs.ElementListSelectionDialog;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Remove Tag: removes a named tag from the version selected in the History Browser (M7 tags). When the version has
 * several tags the user picks which; requires WRITE on the project. The browser reloads afterwards.
 */
public final class RemoveTagHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        HistoryBrowserView view = historyView(event);
        if (view == null) {
            MessageDialog.openInformation(shell, "Remove Tag", "Open the History Browser first.");
            return null;
        }
        List<HistoryRow> rows = selectedRows(event);
        if (rows.size() != 1) {
            MessageDialog.openInformation(shell, "Remove Tag", "Select a single tagged version.");
            return null;
        }
        List<String> tags = rows.get(0).entry().tags();
        if (tags.isEmpty()) {
            MessageDialog.openInformation(shell, "Remove Tag", "This version has no tags.");
            return null;
        }

        String name;
        if (tags.size() == 1) {
            if (!MessageDialog.openConfirm(shell, "Remove Tag", "Remove the tag '" + tags.get(0) + "'?")) {
                return null;
            }
            name = tags.get(0);
        } else {
            ElementListSelectionDialog dialog = new ElementListSelectionDialog(shell, new LabelProvider());
            dialog.setTitle("Remove Tag");
            dialog.setMessage("Select a tag to remove:");
            dialog.setElements(tags.toArray());
            if (dialog.open() != Window.OK || dialog.getFirstResult() == null) {
                return null;
            }
            name = (String) dialog.getFirstResult();
        }

        try {
            // Off the display thread, wrapped at the handler for the reason TagVersionHandler records.
            if (!BackgroundWork.run(shell, "Removing the tag " + name + "…",
                    () -> view.removeTag(name))) {
                MessageDialog.openInformation(shell, "Remove Tag", "The tag '" + name + "' was not found.");
            }
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Remove Tag",
                    "Could not remove the tag '" + name + "'.\n\n" + failed.getMessage());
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
