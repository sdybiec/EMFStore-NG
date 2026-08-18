package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.clientkit.merge.MergeDescriptions;
import com.humanfactor.emf.repository.clientkit.merge.MergeSession;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdateReactions;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.vellum.workbench.ui.HistoryBrowserView;
import com.vellum.workbench.ui.ModelExplorerView;
import com.vellum.workbench.ui.dialogs.MergeWizard;
import com.vellum.workbench.ui.providers.WorkspaceModelEditor;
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
            if (editor instanceof WorkspaceModelEditor workspaceEditor) {
                workspaceEditor.reloadIfShowing(projectId);
            }
        }
    }

    @Override
    public boolean openMergeWizard(String projectId, SyncGateway sync, ProjectSpace space) {
        IWorkbenchWindow window = activeWindow();
        if (window == null) {
            return false;
        }
        Shell shell = window.getShell();
        ConflictInbox inbox = sync.conflicts();
        MergeSession merge = new MergeSession(inbox, MergeDescriptions.forInbox(space.project(), inbox));
        return new WizardDialog(shell, new MergeWizard(projectId, merge, sync)).open() == Window.OK;
    }

    private static IWorkbenchWindow activeWindow() {
        if (!PlatformUI.isWorkbenchRunning()) {
            return null;
        }
        return PlatformUI.getWorkbench().getActiveWorkbenchWindow();
    }
}
