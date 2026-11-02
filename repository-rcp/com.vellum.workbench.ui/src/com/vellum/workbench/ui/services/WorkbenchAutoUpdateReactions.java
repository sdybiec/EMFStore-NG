package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.clientkit.merge.MergeDescriptions;
import com.humanfactor.emf.repository.clientkit.merge.MergeSession;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdateReactions;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.vellum.workbench.ui.HistoryBrowserView;
import com.vellum.workbench.ui.ModelExplorerView;
import com.vellum.workbench.ui.actions.BackgroundWork;
import com.vellum.workbench.ui.dialogs.MergeWizard;
import com.vellum.workbench.ui.logging.PlatformLog;
import com.vellum.workbench.ui.providers.WorkspaceViewEditor;
import org.eclipse.jface.window.Window;
import org.eclipse.jface.wizard.WizardDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;

/**
 * The workbench binding of the SDK's {@link AutoUpdateReactions} — the one place the realtime auto-update path touches
 * {@code PlatformUI}, JFace, the views, editors, and the Merge Wizard. The headless {@code AutoUpdateManager} in the
 * kit drives it; the RCP {@code AutoUpdateService} installs this binding (ADR&nbsp;0011 phase 2).
 */
public final class WorkbenchAutoUpdateReactions implements AutoUpdateReactions {

    // ADR 0010: OSGi Log Service. A conflict reaction is driven by a remote commit rather than a user action, so a
    // failure reading the inbox has no dialog to belong to — it goes to the workspace .log and the badge stays.
    private static final PlatformLog LOG = PlatformLog.forClass(WorkbenchAutoUpdateReactions.class);

    @Override
    public void refreshViews() {
        IWorkbenchWindow window = activeWindow();
        if (window == null || window.getActivePage() == null) {
            return;
        }
        IWorkbenchPage page = window.getActivePage();
        IViewPart explorer = page.findView(ModelExplorerView.ID);
        if (explorer instanceof ModelExplorerView view) {
            view.refresh();
        }
        IViewPart history = page.findView(HistoryBrowserView.ID);
        if (history instanceof HistoryBrowserView view) {
            view.refresh();
        }
    }

    @Override
    public void reloadEditors(String projectId) {
        IWorkbenchWindow window = activeWindow();
        if (window == null || window.getActivePage() == null) {
            return;
        }
        for (IEditorReference reference : window.getActivePage().getEditorReferences()) {
            IEditorPart editor = reference.getEditor(false); // don't restore editors that were never opened
            if (editor instanceof WorkspaceViewEditor workspaceEditor) {
                workspaceEditor.reloadIfShowing(projectId);
            }
        }
    }

    /**
     * {@inheritDoc}
     *
     * <h2>Why the inbox read is wrapped and the wizard is not</h2>
     * {@code AutoUpdateReactions} is invoked through the manager's {@code UiExecutor}, which the workbench binds to
     * {@link org.eclipse.swt.widgets.Display#asyncExec} ({@code DisplayUiExecutor}) — so <b>this method runs on the
     * display thread</b>, and {@code sync.conflicts()} was a server round trip on it. That is what put
     * {@code openMergeWizard} on {@code display-thread-transport-calls.txt}: a conflict arriving from a remote commit
     * froze the workbench before the wizard it was about had even appeared.
     *
     * <p>Reading the inbox now happens under {@code BackgroundWork}, which forks it and shows progress; the wizard
     * then opens on this thread, where a modal dialog belongs. {@code space.project()} crosses to the worker with
     * it, because building the row descriptions is model work rather than a widget call — and the modal dialog is
     * what makes that read safe from a concurrent edit, the same argument {@code ShareActions} records for its own
     * whole-project encode.
     *
     * <p>A failure reading the inbox returns {@code false} rather than throwing: the contract is <i>"{@code false} if
     * there was no UI to host it or the user dismissed it (the project stays flagged)"</i>, and an unreachable server
     * is the same outcome from the caller's side — the badge stays, and the user can merge from the Vellum menu when
     * the server is back. Throwing would instead escape into {@code AutoUpdateManager.react} and skip the view
     * refresh that follows it.
     */
    @Override
    public boolean openMergeWizard(String projectId, SyncGateway sync, ProjectSpace space) {
        IWorkbenchWindow window = activeWindow();
        if (window == null) {
            return false;
        }
        Shell shell = window.getShell();
        MergeSession merge;
        try {
            merge = BackgroundWork.run(shell, "Reading the conflicts…", () -> {
                ConflictInbox inbox = sync.conflicts();
                return new MergeSession(inbox, MergeDescriptions.forInbox(space.project(), inbox));
            });
        } catch (RuntimeException unreachable) {
            LOG.warn("Could not read the conflicts for " + projectId + "; it stays flagged as conflicted: "
                    + unreachable.getMessage());
            return false;
        }
        return new WizardDialog(shell, new MergeWizard(projectId, merge, sync)).open() == Window.OK;
    }

    private static IWorkbenchWindow activeWindow() {
        if (!PlatformUI.isWorkbenchRunning()) {
            return null;
        }
        return PlatformUI.getWorkbench().getActiveWorkbenchWindow();
    }
}
