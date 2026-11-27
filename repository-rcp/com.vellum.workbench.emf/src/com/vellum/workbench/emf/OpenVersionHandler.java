package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.history.HistoryRow;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.HistoryBrowserView;
import com.vellum.rcp.ui.BackgroundWork;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.Set;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Opens the version selected in the History Browser as a <b>read-only</b> model (M7; drill-down
 * {@code vellum-rcp-history-browser.md} §9): the server materializes the point-in-time {@code Project} via
 * {@code checkoutVersion}, and an editor shows it with no change recorder — a viewer over history. The editor is the
 * one a live open of the model would use, marked read-only, or else the reflective editor
 * ({@link ModelEditorOpener#openHistorical}). The
 * project id comes from the browser's bound project; the metamodel namespace URI is resolved from the id persisted
 * with the project at share time (ADR 0008 phase 4) — so a project shared with a recorded, registered metamodel
 * opens straight to history with no prompt. The prompt survives only as a fallback for a legacy project that records
 * no id, an offline read, or a metamodel not registered in this workbench, mirroring {@link OpenModelHandler}.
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
        ProjectSpaceView project = view.boundProject();

        // Phase 4 (ADR 0008): resolve the metamodel from the id persisted with the project at share time, so a
        // project shared with a recorded metamodel opens with no prompt. The prompt survives only as a fallback for a
        // legacy project that carries no id (or an offline read), or one whose metamodel is not registered here.
        String stored = storedMetamodelId(shell, project.projectId());
        String nsUri;
        if (stored != null && WorkbenchMetamodels.registry().isRegistered(stored)) {
            nsUri = stored;
        } else {
            nsUri = promptForNsUri(shell, project.projectId(), version, stored);
            if (nsUri == null) {
                return null;
            }
        }

        IWorkbenchWindow window = HandlerUtil.getActiveWorkbenchWindow(event);
        IWorkbenchPage page = window == null ? null : window.getActivePage();
        if (page == null) {
            return null;
        }
        // Already open? Activate it and FETCH NOTHING. The editor input excludes the snapshot from identity, so
        // openEditor would activate this same editor and never call init — which would make the round trip below
        // pure waste. The live Open Model path has this trait too; here it is cheap to avoid, so it is avoided. Either
        // kind of editor may hold it, since a version opens in the editor a live open would use.
        IEditorPart alreadyOpen = ModelEditorOpener.findHistorical(
                page, project.projectId(), project.projectId(), nsUri, version);
        if (alreadyOpen != null) {
            page.activate(alreadyOpen);
            return null;
        }

        // The snapshot is fetched HERE, off the display thread, and handed to the editor. It used to happen inside
        // ReflectiveModelEditor#init — a checkoutVersion round trip with an editor opening on top of it, which is
        // what put init on display-thread-transport-calls.txt.
        EPackage metamodel = new RegistryMetamodelResolver().resolve(nsUri).orElse(null);
        if (metamodel == null) {
            MessageDialog.openError(shell, "Open Version", "Metamodel is not registered: " + nsUri);
            return null;
        }
        PreparedHistoricalModel prepared;
        try {
            prepared = BackgroundWork.run(shell,
                    "Opening " + project.projectId() + " @ " + version.value() + "…",
                    () -> ReflectiveModelEditor.materializeHistorical(
                            project.projectId(), version, project.projectId(), metamodel));
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Open Version",
                    "Could not open " + project.projectId() + " @ " + version.value() + ".\n\n" + failed.getMessage());
            return null;
        }

        try {
            // Read-only, in the editor a live open of the model would use, or the reflective one (openHistorical):
            // the snapshot is handed over, recorded nowhere, and marked read-only in the editor's editing domain.
            opener.openHistorical(page, project.projectId(), project.projectId(), nsUri, prepared);
        } catch (PartInitException failed) {
            MessageDialog.openError(shell, "Open Version",
                    "Could not open " + project.projectId() + " @ " + version.value() + ".\n\n" + failed.getMessage());
        }
        return null;
    }

    /**
     * The metamodel id persisted with the project at share time (ADR 0008 phase 3), read back through the connected
     * repository session; {@code null} when no session is connected, the project records none, or the lookup fails (a
     * legacy project shared before the id was recorded, or an offline read) — the caller then falls back to prompting.
     */
    private static String storedMetamodelId(Shell shell, String projectId) {
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            return null;
        }
        try {
            // Off the display thread: this is a server read on the path to opening an editor, and it runs before
            // the fallback prompt — so on an unreachable server the workbench froze and then asked a question.
            // The catch below is unchanged: BackgroundWork rethrows a RuntimeException exactly as it was.
            String id = BackgroundWork.run(shell, "Looking up the project's metamodel…",
                    () -> session.client().metamodelOf(projectId));
            return id != null && !id.isBlank() ? id : null;
        } catch (RuntimeException lookupFailed) {
            return null; // offline, or a server that does not record the id — prompt instead
        }
    }

    /** Fallback prompt, prefilled with the project's stored metamodel id (if any) else a registered one; null if cancelled. */
    private static String promptForNsUri(Shell shell, String projectId, VersionId version, String stored) {
        Set<String> registered = WorkbenchMetamodels.registry().registeredNsUris();
        String initial = stored != null ? stored : (registered.isEmpty() ? "" : registered.iterator().next());
        String hint = registered.isEmpty() ? "" : "  (registered: " + String.join(", ", registered) + ")";
        InputDialog prompt = new InputDialog(shell, "Open Version",
                "Metamodel namespace URI for " + projectId + " @ " + version.value() + hint + ":", initial,
                value -> value == null || value.isBlank() ? "Enter a metamodel namespace URI." : null);
        return prompt.open() == Window.OK ? prompt.getValue().trim() : null;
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
