package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.repo.RemoteProjectDetails;
import com.humanfactor.emf.repository.security.Role;
import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;

/**
 * A read-only properties dialog for a remote project (drill-down {@code vellum-rcp-model-repositories.md}): a simple
 * label grid over {@link RemoteProjectDetails}. Best-effort fields (author, role) show a dash or "unknown" when the
 * server did not surface them (e.g. the caller may not read the ACL), so the dialog is always openable.
 */
final class ProjectPropertiesDialog extends Dialog {

    private final RemoteProjectDetails details;
    private final String currentUser;

    ProjectPropertiesDialog(Shell parent, RemoteProjectDetails details, String currentUser) {
        super(parent);
        this.details = details;
        this.currentUser = currentUser;
    }

    @Override
    protected void configureShell(Shell shell) {
        super.configureShell(shell);
        shell.setText("Project Properties — " + details.projectId());
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        Composite area = (Composite) super.createDialogArea(parent);
        Composite grid = new Composite(area, SWT.NONE);
        grid.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        GridLayout layout = new GridLayout(2, false);
        layout.marginWidth = 12;
        layout.marginHeight = 12;
        layout.horizontalSpacing = 16;
        layout.verticalSpacing = 8;
        grid.setLayout(layout);

        row(grid, "Project id:", details.projectId());
        row(grid, "Head version:", details.head() == null ? "—" : Hashes.shortHash(details.head().value()));
        row(grid, "Head author:", orDash(details.headAuthor()));
        row(grid, "Latest message:", orDash(details.headMessage()));
        row(grid, "Branches:", branchesText());
        row(grid, "Your role:", roleText());
        return area;
    }

    private String branchesText() {
        if (details.branches().isEmpty()) {
            return "0";
        }
        return details.branchCount() + " (" + String.join(", ", details.branches()) + ")";
    }

    private String roleText() {
        if (currentUser == null) {
            return "unknown";
        }
        Role role = details.roleOf(currentUser);
        return role == null ? "unknown" : role.name();
    }

    private static void row(Composite parent, String label, String value) {
        Label name = new Label(parent, SWT.NONE);
        name.setText(label);
        name.setLayoutData(new GridData(SWT.LEFT, SWT.TOP, false, false));
        Label content = new Label(parent, SWT.WRAP);
        content.setText(value == null ? "" : value);
        content.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
    }

    private static String orDash(String value) {
        return value == null || value.isBlank() ? "—" : value;
    }

    @Override
    protected void createButtonsForButtonBar(Composite parent) {
        // Read-only: a single Close (OK) button.
        createButton(parent, IDialogConstants.OK_ID, IDialogConstants.CLOSE_LABEL, true);
    }
}
