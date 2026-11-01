package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.acl.HttpAclGateway;
import com.humanfactor.emf.repository.clientkit.acl.PermissionsModel;
import com.humanfactor.emf.repository.security.Role;
import com.vellum.workbench.ui.actions.BackgroundWork;
import com.vellum.workbench.ui.actions.ViewRefresh;
import com.vellum.workbench.ui.dialogs.GrantDialog;
import com.vellum.workbench.ui.providers.StructuredEntry;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Table;
import org.eclipse.ui.ISelectionListener;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.part.ViewPart;

/**
 * The Permissions view (M8; drill-down {@code vellum-rcp-permissions.md}): the role grants of the project selected
 * in the Model Explorer, over the kit's {@link PermissionsModel}. Grant, change-role, and revoke act through the
 * view-model, which enforces the last-admin invariant — a change that would leave a project with no admin is refused
 * ({@link PermissionsModel#canRevoke}, {@link PermissionsModel#canChangeTo}) rather than sent. Empty with no
 * connection or no project selected. Presentation only — the grants and the invariant are the view-model's.
 */
public final class PermissionsView extends ViewPart {

    public static final String ID = "com.vellum.workbench.ui.permissions";

    private TableViewer viewer;
    private PermissionsModel model;
    private String projectId;
    private final Runnable changeListener = this::refreshRowsAsync;
    private final ISelectionListener selectionListener = this::onSelection;

    @Override
    public void createPartControl(Composite parent) {
        Composite area = new Composite(parent, SWT.NONE);
        area.setLayout(new GridLayout(1, false));

        viewer = new TableViewer(area, SWT.BORDER | SWT.FULL_SELECTION | SWT.SINGLE | SWT.V_SCROLL | SWT.H_SCROLL);
        Table table = viewer.getTable();
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        table.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        viewer.setContentProvider(ArrayContentProvider.getInstance());
        column("User", 220, Map.Entry::getKey);
        column("Role", 120, entry -> entry.getValue().name());

        Composite buttons = new Composite(area, SWT.NONE);
        buttons.setLayout(new GridLayout(3, false));
        buttons.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        button(buttons, "Grant…", this::grant);
        button(buttons, "Change Role…", this::changeRole);
        button(buttons, "Revoke", this::revoke);

        getSite().getPage().addSelectionListener(selectionListener);
        showFor(resolveProject(getSite().getPage().getSelection()));
        getSite().setSelectionProvider(viewer);
    }

    @SuppressWarnings("unchecked")
    private void column(String title, int width, Function<Map.Entry<String, Role>, String> text) {
        TableViewerColumn col = new TableViewerColumn(viewer, SWT.NONE);
        col.getColumn().setText(title);
        col.getColumn().setWidth(width);
        col.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return element instanceof Map.Entry<?, ?> entry ? text.apply((Map.Entry<String, Role>) entry) : "";
            }
        });
    }

    private void button(Composite parent, String label, Runnable action) {
        Button button = new Button(parent, SWT.PUSH);
        button.setText(label);
        button.addListener(SWT.Selection, event -> action.run());
    }

    private void grant() {
        if (model == null) {
            return;
        }
        GrantDialog dialog = new GrantDialog(shell(), "Grant Permission", "", Role.READER, true);
        if (dialog.open() != Window.OK) {
            return;
        }
        applyGrant(dialog.username(), dialog.role());
    }

    private void changeRole() {
        Map.Entry<String, Role> selected = selectedGrant();
        if (model == null || selected == null) {
            return;
        }
        GrantDialog dialog = new GrantDialog(shell(), "Change Role", selected.getKey(), selected.getValue(), false);
        if (dialog.open() != Window.OK) {
            return;
        }
        if (!model.canChangeTo(dialog.username(), dialog.role())) {
            MessageDialog.openWarning(shell(), "Change refused",
                    "A project must keep at least one admin; this change would remove the last one.");
            return;
        }
        applyGrant(dialog.username(), dialog.role());
    }

    private void applyGrant(String username, Role role) {
        // BackgroundWork and not ViewRefresh: the user asked for this one thing, having just filled in a dialog,
        // so a modal round is what it deserves — and the model must not be written while the table reads it.
        PermissionsModel bound = model;
        try {
            BackgroundWork.run(shell(), "Granting " + role + " to " + username + "…",
                    () -> bound.grant(username, role));
            refreshRows();
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell(), "Grant failed", failed.getMessage());
        }
    }

    private void revoke() {
        Map.Entry<String, Role> selected = selectedGrant();
        if (model == null || selected == null) {
            return;
        }
        String username = selected.getKey();
        if (!model.canRevoke(username)) {
            MessageDialog.openWarning(shell(), "Revoke refused",
                    "A project must keep at least one admin; " + username + " is the last one.");
            return;
        }
        PermissionsModel bound = model;
        try {
            BackgroundWork.run(shell(), "Revoking " + username + "'s access…",
                    () -> bound.revoke(username));
            refreshRows();
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell(), "Revoke failed", failed.getMessage());
        }
    }

    private Map.Entry<String, Role> selectedGrant() {
        Object first = ((IStructuredSelection) viewer.getSelection()).getFirstElement();
        @SuppressWarnings("unchecked")
        Map.Entry<String, Role> entry = first instanceof Map.Entry<?, ?> ? (Map.Entry<String, Role>) first : null;
        return entry;
    }

    private void onSelection(IWorkbenchPart part, org.eclipse.jface.viewers.ISelection selection) {
        if (part != this) {
            ProjectSpaceView project = resolveProject(selection);
            if (project != null && !project.projectId().equals(projectId)) {
                showFor(project);
            }
        }
    }

    private static ProjectSpaceView resolveProject(org.eclipse.jface.viewers.ISelection selection) {
        if (selection instanceof IStructuredSelection structured && !structured.isEmpty()) {
            Object first = structured.getFirstElement();
            if (first instanceof ProjectSpaceView project) {
                return project;
            }
            if (first instanceof StructuredEntry entry) {
                return entry.project();
            }
        }
        return null;
    }

    /** Bind the permissions table to {@code project} explicitly (Model Explorer's Permissions action) — active session. */
    public void showProject(ProjectSpaceView project) {
        showFor(project);
    }

    /**
     * Bind the permissions table to {@code projectId} on a specific server {@code session} — used by the Model
     * Repositories view's Permissions action (P4), where the selected remote project may not be checked out locally and
     * belongs to a specific server root (P2 session-awareness) rather than the active connection.
     */
    public void showProject(String projectId, RepositorySession session) {
        showFor(projectId, session);
    }

    private void showFor(ProjectSpaceView project) {
        showFor(project == null ? null : project.projectId(), WorkbenchSession.repositorySession());
    }

    private void showFor(String projectId, RepositorySession session) {
        detachModel();
        if (projectId == null || session == null) {
            this.projectId = null;
            setInput(List.of());
            return;
        }
        this.projectId = projectId;
        model = new PermissionsModel(new HttpAclGateway(session.client()), projectId);
        model.addChangeListener(changeListener);
        // Off the display thread, and NOT behind a modal dialog: this runs for every selection that lands on a
        // project, so taking the workbench away would punish the user for clicking. ViewRefresh supersedes, which
        // matters here more than the freeze did — two selections in quick succession used to serialize, and now
        // the older read's rows are dropped rather than painted over the newer ones.
        //
        // `bound` is captured because the read runs on a worker: showFor may rebind `model` while it is in flight,
        // and the read must work on what it was given rather than on whatever the field holds when it lands.
        PermissionsModel bound = model;
        ViewRefresh.into(viewer.getControl(), "Reading permissions for " + projectId + "…",
                () -> {
                    bound.refresh();
                    return new ArrayList<Map.Entry<String, Role>>(bound.grants().entrySet());
                },
                this::setInput,
                unavailable -> setInput(List.of()));
    }

    private List<Map.Entry<String, Role>> rows() {
        return model == null ? List.of() : new ArrayList<>(model.grants().entrySet());
    }

    private void detachModel() {
        if (model != null) {
            model.removeChangeListener(changeListener);
            model = null;
        }
    }

    private void refreshRows() {
        setInput(rows());
    }

    private void refreshRowsAsync() {
        runOnViewer(this::refreshRows);
    }

    private void setInput(List<Map.Entry<String, Role>> entries) {
        if (viewer != null && !viewer.getControl().isDisposed()) {
            viewer.setInput(entries);
        }
    }

    private void runOnViewer(Runnable action) {
        if (viewer == null || viewer.getControl().isDisposed()) {
            return;
        }
        viewer.getControl().getDisplay().asyncExec(() -> {
            if (!viewer.getControl().isDisposed()) {
                action.run();
            }
        });
    }

    private org.eclipse.swt.widgets.Shell shell() {
        return getSite().getShell();
    }

    @Override
    public void setFocus() {
        viewer.getControl().setFocus();
    }

    @Override
    public void dispose() {
        getSite().getPage().removeSelectionListener(selectionListener);
        detachModel();
        super.dispose();
    }
}
