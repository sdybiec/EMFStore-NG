package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.WorkspaceAdmin;
import com.humanfactor.emf.repository.clientkit.WorkspaceStorageFormat;
import com.humanfactor.emf.repository.clientkit.WorkspaceStorageReport;
import com.humanfactor.emf.repository.clientkit.WorkspaceUsage;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.session.SessionListener;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.List;
import java.util.function.Function;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.ui.part.ViewPart;

/**
 * The <b>Manage Local Data</b> view (ADR&nbsp;0016) — the desktop counterpart of the example SPA's "Manage local data"
 * panel, and the workbench's window onto the kit's {@link WorkspaceAdmin}. It shows what the client keeps on disk (the
 * checked-out projects, each project's uncommitted-edit count, and the attachment-cache footprint) and offers the
 * local-state levers, safety-tiered exactly as the ADR calls for: <b>Clear caches</b> drops only re-fetchable derived
 * bytes, while <b>Revert</b> / <b>Forget</b> / <b>Forget All</b> / <b>Reset</b> are destructive and each confirm — and
 * warn loudly when the project(s) carry uncommitted work (guarded through {@link WorkspaceAdmin#hasUnsyncedWork} /
 * {@link WorkspaceAdmin#hasAnyUnsyncedWork}).
 *
 * <p>Presentation only: it composes a {@link WorkspaceAdmin} over the local {@link WorkspaceView} the advisor restores
 * (via {@link WorkbenchSession}) plus the current connection's connectivity signal, rebinding when the session changes
 * and refreshing when the workspace does. Because it is about <em>local</em> data, it stays useful offline — the
 * workspace exists independent of any server connection. The row formatting is the kit's {@link WorkspaceStorageFormat},
 * shared with any other Java client and unit-tested without a display.
 */
public final class ManageLocalDataView extends ViewPart {

    public static final String ID = "com.vellum.workbench.ui.manageLocalData";

    private TableViewer viewer;
    private Label summary;
    private Button revertButton;
    private Button forgetButton;
    private Button forgetAllButton;
    private Button resetButton;

    private WorkspaceView workspace;
    private WorkspaceAdmin admin;

    private final SessionListener sessionListener = this::rebindAsync;
    private final com.humanfactor.emf.repository.clientkit.WorkspaceListener workspaceListener = event -> refreshAsync();

    @Override
    public void createPartControl(Composite parent) {
        Composite area = new Composite(parent, SWT.NONE);
        area.setLayout(new GridLayout(1, false));

        summary = new Label(area, SWT.NONE);
        summary.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        viewer = new TableViewer(area, SWT.BORDER | SWT.FULL_SELECTION | SWT.SINGLE | SWT.V_SCROLL | SWT.H_SCROLL);
        Table table = viewer.getTable();
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        table.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        viewer.setContentProvider(ArrayContentProvider.getInstance());
        column("Project", 200, WorkspaceUsage::localName);
        column("State", 110, usage -> usage.state().name());
        column("Local edits", 130, WorkspaceStorageFormat::pendingLabel);
        viewer.addSelectionChangedListener(e -> updateButtons());

        Composite buttons = new Composite(area, SWT.NONE);
        buttons.setLayout(new GridLayout(5, false));
        buttons.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        revertButton = button(buttons, "Revert", this::revertSelected);
        forgetButton = button(buttons, "Forget", this::forgetSelected);
        forgetAllButton = button(buttons, "Forget All…", this::forgetAll);
        button(buttons, "Clear Caches", this::clearCaches);
        resetButton = button(buttons, "Reset…", this::reset);

        WorkbenchSession.addSessionListener(sessionListener);
        rebind();
    }

    @SuppressWarnings("unchecked")
    private void column(String title, int width, Function<WorkspaceUsage, String> text) {
        TableViewerColumn col = new TableViewerColumn(viewer, SWT.NONE);
        col.getColumn().setText(title);
        col.getColumn().setWidth(width);
        col.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return element instanceof WorkspaceUsage usage ? text.apply(usage) : "";
            }
        });
    }

    private Button button(Composite parent, String label, Runnable action) {
        Button button = new Button(parent, SWT.PUSH);
        button.setText(label);
        button.addListener(SWT.Selection, event -> action.run());
        return button;
    }

    // ---- binding / refresh ---------------------------------------------------------------------------------------------

    /** (Re)binds to the workspace the session currently exposes, wiring an admin over it plus the connectivity signal. */
    private void rebind() {
        detachWorkspaceListener();
        workspace = WorkbenchSession.workspaceView();
        admin = workspace == null
                ? null
                : new WorkspaceAdmin(workspace, null, null, null, WorkbenchSession.connectivityMonitor());
        if (workspace != null) {
            workspace.addListener(workspaceListener);
        }
        refresh();
    }

    private void refresh() {
        if (viewer == null || viewer.getControl().isDisposed()) {
            return;
        }
        if (admin == null) {
            summary.setText("No local workspace.");
            viewer.setInput(List.of());
            updateButtons();
            return;
        }
        WorkspaceStorageReport report = admin.usage();
        summary.setText(WorkspaceStorageFormat.summary(report, BlobActions.cachedBytes()));
        viewer.setInput(report.projects());
        updateButtons();
    }

    private void updateButtons() {
        boolean hasRows = admin != null && !admin.list().isEmpty();
        boolean hasSelection = selected() != null;
        if (revertButton != null && !revertButton.isDisposed()) {
            revertButton.setEnabled(hasSelection);
            forgetButton.setEnabled(hasSelection);
            forgetAllButton.setEnabled(hasRows);
            resetButton.setEnabled(hasRows);
        }
    }

    // ---- actions -------------------------------------------------------------------------------------------------------

    private void revertSelected() {
        WorkspaceUsage row = selected();
        if (admin == null || row == null) {
            return;
        }
        if (!admin.hasUnsyncedWork(row.localName())) {
            MessageDialog.openInformation(shell(), "Revert", "\"" + row.localName() + "\" has no uncommitted edits.");
            return;
        }
        if (MessageDialog.openConfirm(shell(), "Revert local edits",
                "Discard the uncommitted edits in \"" + row.localName() + "\"? This cannot be undone.")) {
            run(() -> admin.revert(row.localName()));
        }
    }

    private void forgetSelected() {
        WorkspaceUsage row = selected();
        if (admin == null || row == null) {
            return;
        }
        String warning = admin.hasUnsyncedWork(row.localName())
                ? "\"" + row.localName() + "\" has uncommitted edits that will be lost.\n\n"
                : "";
        if (MessageDialog.openConfirm(shell(), "Forget project",
                warning + "Remove \"" + row.localName() + "\" from this computer? The server copy is untouched.")) {
            run(() -> admin.forget(row.localName()));
        }
    }

    private void forgetAll() {
        if (admin == null || admin.list().isEmpty()) {
            return;
        }
        String warning = admin.hasAnyUnsyncedWork() ? "Some projects have uncommitted edits that will be lost.\n\n" : "";
        if (MessageDialog.openConfirm(shell(), "Forget all projects",
                warning + "Remove every locally checked-out project from this computer? Server copies are untouched.")) {
            run(admin::forgetAll);
        }
    }

    private void reset() {
        if (admin == null) {
            return;
        }
        String warning = admin.hasAnyUnsyncedWork() ? "Uncommitted edits in local projects will be lost.\n\n" : "";
        if (MessageDialog.openConfirm(shell(), "Reset local data",
                warning + "Factory-reset: forget every project, drop registered servers, and clear caches on this "
                        + "computer? This cannot be undone.")) {
            run(() -> {
                admin.reset();
                BlobActions.clearAllCaches();
            });
        }
    }

    private void clearCaches() {
        long freed = BlobActions.clearAllCaches();
        refresh();
        MessageDialog.openInformation(shell(), "Clear caches",
                "Cleared " + WorkspaceStorageFormat.humanBytes(freed) + " of cached attachments. "
                        + "They will be re-fetched from the server when next opened.");
    }

    /** Runs a mutating admin action, then refreshes — errors surface as a dialog rather than a silent no-op. */
    private void run(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell(), "Action failed", String.valueOf(failed.getMessage()));
        }
        refresh();
    }

    // ---- helpers -------------------------------------------------------------------------------------------------------

    private WorkspaceUsage selected() {
        if (viewer == null || viewer.getControl().isDisposed()) {
            return null;
        }
        Object first = ((IStructuredSelection) viewer.getSelection()).getFirstElement();
        return first instanceof WorkspaceUsage usage ? usage : null;
    }

    private void rebindAsync() {
        runOnDisplay(this::rebind);
    }

    private void refreshAsync() {
        runOnDisplay(this::refresh);
    }

    private void runOnDisplay(Runnable action) {
        if (viewer == null || viewer.getControl().isDisposed()) {
            return;
        }
        viewer.getControl().getDisplay().asyncExec(() -> {
            if (!viewer.getControl().isDisposed()) {
                action.run();
            }
        });
    }

    private void detachWorkspaceListener() {
        if (workspace != null) {
            workspace.removeListener(workspaceListener);
        }
    }

    private Shell shell() {
        return getSite().getShell();
    }

    @Override
    public void setFocus() {
        viewer.getControl().setFocus();
    }

    @Override
    public void dispose() {
        WorkbenchSession.removeSessionListener(sessionListener);
        detachWorkspaceListener();
        super.dispose();
    }
}
