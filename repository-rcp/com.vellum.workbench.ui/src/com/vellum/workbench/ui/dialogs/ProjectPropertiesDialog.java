package com.vellum.workbench.ui.dialogs;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.settings.SettingsFacade;
import com.humanfactor.emf.repository.clientkit.merge.ConflictPolicy;
import com.humanfactor.emf.repository.clientkit.merge.SharedConflictSettings;
import com.humanfactor.emf.repository.clientkit.repo.RemoteProjectDetails;
import com.humanfactor.emf.repository.model.settings.ProjectSettings;
import com.humanfactor.emf.repository.security.Role;
import com.vellum.workbench.ui.actions.Hashes;
import com.vellum.workbench.ui.services.ConflictPolicyService;
import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;

import java.util.Optional;

/**
 * The properties dialog for a remote project (drill-down {@code vellum-rcp-model-repositories.md}): a label grid over
 * {@link RemoteProjectDetails} — head version/author, branches, the caller's role — plus one editable control, the
 * project's {@linkplain ConflictPolicy conflict-handling policy} (ADR&nbsp;0006, Phase&nbsp;4). Best-effort read-only
 * fields show a dash or "unknown" when the server did not surface them, so the dialog is always openable.
 *
 * <p>The conflict-handling combo offers <em>Use default</em> (inherit the workspace default) plus the four policies;
 * pressing OK persists the choice through {@link ConflictPolicyService}. Cancel leaves it unchanged.
 *
 * <p>When the project is open here, the dialog also shows what the project <em>itself</em> sets — its reserved
 * settings model (docs/design/reserved-settings-model.md), which beats this installation's choice for everyone — and
 * disables the combo when the project names a policy. An ADMIN is offered to share this installation's choice with
 * the project, recorded as one pending change and shared at the next push. Nothing is ever shared automatically.
 */
final public class ProjectPropertiesDialog extends Dialog {

    /** The explicit policies offered below the "Use default" entry, in menu order. */
    private static final ConflictPolicy[] POLICIES = {
            ConflictPolicy.ASK, ConflictPolicy.KEEP_MINE, ConflictPolicy.KEEP_THEIRS, ConflictPolicy.LAST_WRITE_WINS};

    private final RemoteProjectDetails details;
    private final String currentUser;
    /** The project's open working copy, or null when it is not checked out and open here. */
    private final ProjectSpace workingCopy;
    /** The project's committed settings, read once when the dialog opens; empty with no working copy. */
    private final Optional<ProjectSettings> committed;
    private Combo policyCombo;

    public ProjectPropertiesDialog(Shell parent, RemoteProjectDetails details, String currentUser) {
        this(parent, details, currentUser, null);
    }

    /**
     * @param workingCopy the project's open working copy, so the dialog can show the conflict settings the project
     *                    itself carries (docs/design/reserved-settings-model.md) and offer an ADMIN to share theirs;
     *                    null when there is none, which shows only this installation's choice, as before
     */
    public ProjectPropertiesDialog(Shell parent, RemoteProjectDetails details, String currentUser,
                                   ProjectSpace workingCopy) {
        super(parent);
        this.details = details;
        this.currentUser = currentUser;
        this.workingCopy = workingCopy;
        this.committed = workingCopy == null ? Optional.empty()
                : workingCopy.onModelThread(() -> new SettingsFacade(workingCopy).committed());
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
        createProjectSettingsRows(grid);
        return area;
    }

    /**
     * What the project itself says about conflicts, which beats this installation's choice for everyone who syncs it
     * (docs/design/reserved-settings-model.md), and, for an ADMIN, the offer to share this installation's choice with
     * the project. Read-only for everyone else: a push carrying a settings change needs ADMIN, and offering an edit
     * that cannot land would only end in a refused push.
     */
    private void createProjectSettingsRows(Composite grid) {
        if (workingCopy == null) {
            row(grid, "Set by the project:", "— (open the project to see the conflict settings it carries)");
            return;
        }
        row(grid, "Set by the project:", projectSettingsText());
        ConflictPolicyService service = ConflictPolicyService.get();
        Optional<SharedConflictSettings.Offer> offer = SharedConflictSettings.offer(role(), committed,
                service.policyFor(details.projectId()), service.featureJoinDeclarations());
        if (offer.isEmpty()) {
            return;
        }
        new Label(grid, SWT.NONE);
        Button share = new Button(grid, SWT.PUSH);
        share.setText("Share my conflict settings with the project…");
        share.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false));
        share.addListener(SWT.Selection, e -> {
            if (MessageDialog.openConfirm(getShell(), "Share Conflict Settings",
                    "Record these as a change to " + details.projectId() + "? Everyone who syncs the project will "
                            + "resolve conflicts this way once you push it.\n\n" + offer.get().describe())) {
                SharedConflictSettings.share(workingCopy, offer.get());
                share.setEnabled(false);
                share.setText("Recorded — push to share it");
                share.getParent().layout(true, true);
            }
        });
    }

    private String projectSettingsText() {
        if (committed.isEmpty()) {
            return "Nothing — each user's own choice applies";
        }
        ProjectSettings settings = committed.get();
        String policy = settings.policy()
                .map(name -> ConflictPolicy.valueOf(name).label())
                .orElse("No policy — each user's own choice applies");
        int rules = settings.rules().size();
        return rules == 0 ? policy : policy + "; " + rules + (rules == 1 ? " feature rule" : " feature rules");
    }

    private Role role() {
        return currentUser == null ? null : details.roleOf(currentUser);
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
        if (committed.flatMap(ProjectSettings::policy).isPresent()) {
            // The project names a policy, which is what every automatic resolution of it uses; a choice made here
            // would apply to nothing, so it is not offered as if it did.
            policyCombo.setEnabled(false);
            policyCombo.setToolTipText("This project sets its own conflict handling; your choice applies only to "
                    + "projects that do not.");
        }
    }

    @Override
    protected void okPressed() {
        if (policyCombo != null && !policyCombo.isDisposed() && policyCombo.isEnabled()) {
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
        Role role = role();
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
