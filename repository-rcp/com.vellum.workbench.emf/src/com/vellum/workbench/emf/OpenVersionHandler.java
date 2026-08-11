package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.history.HistoryRow;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.HistoryBrowserView;
import java.util.Set;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Opens the version selected in the History Browser as a <b>read-only</b> model (M7; drill-down
 * {@code vellum-rcp-history-browser.md} §9): the server materializes the point-in-time {@code Project} via
 * {@code checkoutVersion}, and the reflective editor shows it with no change recorder — a viewer over history. The
 * project id comes from the browser's bound project; the metamodel namespace URI is prompted (prefilled from the M2
 * registry), mirroring {@link OpenModelHandler}.
 */
public final class OpenVersionHandler extends AbstractHandler {

    private final ModelEditorOpener opener = new ModelEditorOpener();

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        HistoryBrowserView view = historyView(event);
        if (view == null || view.boundProject() == null) {
            MessageDialog.openInformation(shell, "Open Version", "Open a project's history first.");
            return null;
        }
        VersionId version = selectedVersion(event);
        if (version == null) {
            MessageDialog.openInformation(shell, "Open Version", "Select a version in the History Browser.");
            return null;
        }
        ProjectNode project = view.boundProject();

        Set<String> registered = WorkbenchMetamodels.registry().registeredNsUris();
        String initial = registered.isEmpty() ? "" : registered.iterator().next();
        String hint = registered.isEmpty() ? "" : "  (registered: " + String.join(", ", registered) + ")";
        InputDialog prompt = new InputDialog(shell, "Open Version",
                "Metamodel namespace URI for " + project.projectId() + " @ " + version.value() + hint + ":", initial,
                value -> value == null || value.isBlank() ? "Enter a metamodel namespace URI." : null);
        if (prompt.open() != Window.OK) {
            return null;
        }
        String nsUri = prompt.getValue().trim();

        IWorkbenchWindow window = HandlerUtil.getActiveWorkbenchWindow(event);
        IWorkbenchPage page = window == null ? null : window.getActivePage();
        if (page == null) {
            return null;
        }
        try {
            opener.open(page,
                    new ReflectiveModelEditorInput(project.projectId(), project.projectId(), nsUri, version),
                    project.projectId());
        } catch (PartInitException failed) {
            MessageDialog.openError(shell, "Open Version",
                    "Could not open " + project.projectId() + " @ " + version.value() + ".\n\n" + failed.getMessage());
        }
        return null;
    }

    private static HistoryBrowserView historyView(ExecutionEvent event) {
        IWorkbenchPart part = HandlerUtil.getActivePart(event);
        if (part instanceof HistoryBrowserView active) {
            return active;
        }
        IWorkbenchWindow window = HandlerUtil.getActiveWorkbenchWindow(event);
        if (window == null || window.getActivePage() == null) {
            return null;
        }
        return (HistoryBrowserView) window.getActivePage().findView(HistoryBrowserView.ID);
    }

    private static VersionId selectedVersion(ExecutionEvent event) {
        ISelection selection = HandlerUtil.getCurrentSelection(event);
        if (selection instanceof IStructuredSelection structured
                && structured.getFirstElement() instanceof HistoryRow row) {
            return row.entry().id();
        }
        return null;
    }
}
