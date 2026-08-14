package com.vellum.workbench.ui.preferences;

import com.humanfactor.emf.repository.clientkit.merge.ConflictPolicy;
import com.vellum.workbench.ui.services.ConflictPolicyService;
import org.eclipse.jface.preference.PreferencePage;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

/**
 * <b>Vellum ▸ Conflicts</b>: the workspace-default conflict-resolution policy applied when a sync collides (ADR 0006,
 * Phase 4). Unlike the other pages this does not read the {@link VellumPreferences} store directly — the conflict
 * policies are owned by {@link ConflictPolicyService} (which keeps per-project overrides too), so this page delegates
 * to it and stays the single source of truth. Per-project overrides are set from a project's context menu, not here.
 */
public final class ConflictsPreferencePage extends PreferencePage implements IWorkbenchPreferencePage {

    private static final ConflictPolicy[] POLICIES = {
            ConflictPolicy.ASK, ConflictPolicy.KEEP_MINE, ConflictPolicy.KEEP_THEIRS, ConflictPolicy.LAST_WRITE_WINS,
    };
    private static final String[] LABELS = {
            "Ask me each time", "Keep my changes", "Keep their changes", "Last write wins",
    };

    private Combo combo;

    @Override
    public void init(IWorkbench workbench) {
        setDescription("The default policy for resolving a conflicted sync. A project can override this from its "
                + "context menu; nothing is ever resolved silently unless you choose an automatic policy.");
    }

    @Override
    protected Control createContents(Composite parent) {
        Composite area = new Composite(parent, SWT.NONE);
        area.setLayout(new GridLayout(2, false));
        new Label(area, SWT.NONE).setText("Default resolution:");
        combo = new Combo(area, SWT.READ_ONLY | SWT.DROP_DOWN);
        combo.setItems(LABELS);
        combo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        select(ConflictPolicyService.get().defaultPolicy());
        return area;
    }

    private void select(ConflictPolicy policy) {
        for (int i = 0; i < POLICIES.length; i++) {
            if (POLICIES[i] == policy) {
                combo.select(i);
                return;
            }
        }
        combo.select(0); // ASK
    }

    @Override
    protected void performDefaults() {
        select(ConflictPolicy.ASK);
        super.performDefaults();
    }

    @Override
    public boolean performOk() {
        int i = combo.getSelectionIndex();
        if (i >= 0) {
            ConflictPolicyService.get().setDefaultPolicy(POLICIES[i]);
        }
        return true;
    }
}
