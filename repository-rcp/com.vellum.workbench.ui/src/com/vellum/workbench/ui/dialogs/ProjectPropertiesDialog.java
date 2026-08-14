package com.vellum.workbench.ui.dialogs;

import com.humanfactor.emf.repository.clientkit.merge.ConflictPolicy;
import com.humanfactor.emf.repository.clientkit.repo.RemoteProjectDetails;
import com.humanfactor.emf.repository.security.Role;
import com.vellum.workbench.ui.actions.Hashes;
import com.vellum.workbench.ui.services.ConflictPolicyService;
import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;

/**
 * The properties dialog for a remote project (drill-down {@code vellum-rcp-model-repositories.md}): a label grid over
 * {@link RemoteProjectDetails} — head version/author, branches, the caller's role — plus one editable control, the
 * project's {@linkplain ConflictPolicy conflict-handling policy} (ADR&nbsp;0006, Phase&nbsp;4). Best-effort read-only
 * fields show a dash or "unknown" when the server did not surface them, so the dialog is always openable.
 *
 * <p>The conflict-handling combo offers <em>Use default</em> (inherit the workspace default) plus the four policies;
 * pressing OK persists the choice through {@link ConflictPolicyService}. Cancel leaves it unchanged.
 */
final public class ProjectPropertiesDialog extends Dialog {

    /** The explicit policies offered below the "Use default" entry, in menu order. */
    private static final ConflictPolicy[] POLICIES = {
            ConflictPolicy.ASK, ConflictPolicy.KEEP_MINE, ConflictPolicy.KEEP_THEIRS, ConflictPolicy.LAST_WRITE_WINS};

    private final RemoteProjectDetails details;
    private final String currentUser;
    private Combo policyCombo;

    public ProjectPropertiesDialog(Shell parent, RemoteProjectDetails details, String currentUser) {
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
        createPolicyRow(grid);
        return area;
    }

    /** The one editable row: how this project resolves a merge conflict (Ask, or an automatic side-preference). */
    private void createPolicyRow(Composite grid) {
        Label name = new Label(grid, SWT.NONE);
        name.setText("Conflict handling:");
        name.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false));

        policyCombo = new Combo(grid, SWT.READ_ONLY | SWT.DROP_DOWN);
        policyCombo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        ConflictPolicyService service = ConflictPolicyService.get();
        policyCombo.add("Use default (" + service.defaultPolicy().label() + ")");
        for (ConflictPolicy policy : POLICIES) {
            policyCombo.add(policy.label());
        }
        // Select the project's explicit override, or "Use default" when it inherits.
        int selection = 0;
        if (service.store().hasOverride(details.projectId())) {
            ConflictPolicy current = service.policyFor(details.projectId());
            for (int i = 0; i < POLICIES.length; i++) {
                if (POLICIES[i] == current) {
                    selection = i + 1;
                    break;
                }
            }
        }
        policyCombo.select(selection);
    }

    @Override
    protected void okPressed() {
        if (policyCombo != null && !policyCombo.isDisposed()) {
            int index = policyCombo.getSelectionIndex();
            ConflictPolicyService service = ConflictPolicyService.get();
            if (index <= 0) {
                service.clearOverride(details.projectId()); // "Use default" — inherit the workspace default
            } else {
                service.setPolicy(details.projectId(), POLICIES[index - 1]);
            }
        }
        super.okPressed();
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
        // OK applies the conflict-handling choice; Cancel leaves every property untouched.
        createButton(parent, IDialogConstants.OK_ID, IDialogConstants.OK_LABEL, true);
        createButton(parent, IDialogConstants.CANCEL_ID, IDialogConstants.CANCEL_LABEL, false);
    }
}
