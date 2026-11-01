package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.clientkit.history.HistoryRow;
import com.humanfactor.emf.repository.clientkit.history.VersionDiff;
import com.vellum.workbench.ui.actions.BackgroundWork;
import com.vellum.workbench.ui.HistoryBrowserView;
import com.vellum.workbench.ui.dialogs.CompareDialog;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Compare/Diff action (M7; drill-down {@code vellum-rcp-history-browser.md} §7): renders the attribute-level
 * change log between the versions selected in the History Browser. One selected row compares that version against
 * its parent (its own change set); two rows compare the range (the model orders them older→newer). The diff itself
 * — and the ordering — is the kit's {@link com.humanfactor.emf.repository.clientkit.history.HistoryModel}; this only
 * gathers the selection and opens the read-only {@link CompareDialog}.
 */
public final class CompareVersionsHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        HistoryBrowserView view = historyView(event);
        if (view == null) {
            MessageDialog.openInformation(shell, "Compare Versions", "Open the History Browser first.");
            return null;
        }
        List<HistoryRow> rows = selectedRows(event);
        // Off the display thread: a comparison fetches the change sets between the chosen versions.
        VersionDiff diff = BackgroundWork.run(shell, "Comparing the selected versions…",
                () -> view.compare(rows));
        if (diff == null) {
            MessageDialog.openInformation(shell, "Compare Versions",
                    "Select one version (to see its own changes) or two versions (to compare the range) in the "
                            + "History Browser.");
            return null;
        }
        // Resolve names from the diff's own captured create/delete elements (historical names, and no need to
        // materialize the project space on the UI thread — the History Browser deliberately avoids that).
        com.humanfactor.emf.repository.clientkit.sync.NameResolver names =
                com.humanfactor.emf.repository.clientkit.sync.NameResolver.withCapturedElements(
                        com.humanfactor.emf.repository.clientkit.sync.NameResolver.byId(), diff.operations());
        new CompareDialog(shell, diff, names).open();
        return null;
    }

    /** The active History Browser, whether the command fired from its context menu or elsewhere. */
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
