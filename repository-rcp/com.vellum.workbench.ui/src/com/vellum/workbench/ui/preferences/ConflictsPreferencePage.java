package com.vellum.workbench.ui.preferences;

import com.humanfactor.emf.repository.clientkit.merge.ConflictPolicy;
import com.humanfactor.emf.repository.clientkit.merge.RegisterJoin;
import com.vellum.workbench.ui.dialogs.FeatureJoinDialog;
import com.vellum.workbench.ui.services.ConflictPolicyService;
import java.util.LinkedHashMap;
import java.util.Map;
import org.eclipse.jface.preference.PreferencePage;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

/**
 * <b>Vellum ▸ Conflicts</b>: the workspace-default conflict-resolution policy applied when a sync collides (ADR 0006,
 * Phase 4), plus the <b>automatic feature convergence</b> declarations (ADR 0009 Tier A) — features whose concurrent
 * writes reconcile by a CRDT register join with no merge decision. Both are owned by {@link ConflictPolicyService}
 * (which keeps per-project policy overrides too), so this page delegates to it and stays the single source of truth.
 * Per-project policy overrides are set from a project's context menu, not here.
 */
public final class ConflictsPreferencePage extends PreferencePage implements IWorkbenchPreferencePage {

    private static final ConflictPolicy[] POLICIES = {
            ConflictPolicy.ASK, ConflictPolicy.KEEP_MINE, ConflictPolicy.KEEP_THEIRS, ConflictPolicy.LAST_WRITE_WINS,
    };
    private static final String[] LABELS = {
            "Ask me each time", "Keep my changes", "Keep their changes", "Last write wins",
    };

    private Combo combo;
    private Table joinsTable;
    private Button editButton;
    private Button removeButton;

    /** The working copy of the feature → convergence declarations, applied to the service on OK. */
    private final Map<String, RegisterJoin> workingJoins = new LinkedHashMap<>();

    @Override
    public void init(IWorkbench workbench) {
        setDescription("The default policy for resolving a conflicted sync. A project can override this from its "
                + "context menu; nothing is ever resolved silently unless you choose an automatic policy.");
    }

    @Override
    protected Control createContents(Composite parent) {
        Composite area = new Composite(parent, SWT.NONE);
        area.setLayout(new GridLayout(1, false));

        Composite policyRow = new Composite(area, SWT.NONE);
        policyRow.setLayout(new GridLayout(2, false));
        policyRow.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        new Label(policyRow, SWT.NONE).setText("Default resolution:");
        combo = new Combo(policyRow, SWT.READ_ONLY | SWT.DROP_DOWN);
        combo.setItems(LABELS);
        combo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        select(ConflictPolicyService.get().defaultPolicy());

        createFeatureJoinsGroup(area);
        return area;
    }

    /** The "Automatic feature convergence" section: a feature/convergence table with Add/Edit/Remove. */
    private void createFeatureJoinsGroup(Composite area) {
        Group group = new Group(area, SWT.NONE);
        group.setText("Automatic feature convergence");
        group.setLayout(new GridLayout(2, false));
        group.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));

        Label hint = new Label(group, SWT.WRAP);
        hint.setText("Concurrent writes to these features reconcile automatically by a CRDT register join — taking the "
                + "greater, lesser, or logical-or/-and value — instead of raising a merge conflict. Applies to every "
                + "automatic resolution, ahead of the policy above.");
        GridData hintData = new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1);
        hintData.widthHint = 420;
        hint.setLayoutData(hintData);

        joinsTable = new Table(group, SWT.BORDER | SWT.FULL_SELECTION | SWT.SINGLE);
        joinsTable.setHeaderVisible(true);
        joinsTable.setLinesVisible(true);
        GridData tableData = new GridData(SWT.FILL, SWT.FILL, true, true);
        tableData.heightHint = 120;
        joinsTable.setLayoutData(tableData);
        TableColumn featureCol = new TableColumn(joinsTable, SWT.NONE);
        featureCol.setText("Feature");
        featureCol.setWidth(180);
        TableColumn kindCol = new TableColumn(joinsTable, SWT.NONE);
        kindCol.setText("Convergence");
        kindCol.setWidth(220);

        Composite buttons = new Composite(group, SWT.NONE);
        buttons.setLayout(new GridLayout(1, false));
        buttons.setLayoutData(new GridData(SWT.FILL, SWT.TOP, false, false));
        Button addButton = new Button(buttons, SWT.PUSH);
        addButton.setText("Add…");
        addButton.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        editButton = new Button(buttons, SWT.PUSH);
        editButton.setText("Edit…");
        editButton.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        removeButton = new Button(buttons, SWT.PUSH);
        removeButton.setText("Remove");
        removeButton.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        addButton.addListener(SWT.Selection, e -> onAdd());
        editButton.addListener(SWT.Selection, e -> onEdit());
        removeButton.addListener(SWT.Selection, e -> onRemove());
        joinsTable.addListener(SWT.Selection, e -> updateButtons());
        joinsTable.addListener(SWT.MouseDoubleClick, e -> onEdit());

        workingJoins.putAll(ConflictPolicyService.get().featureJoinDeclarations());
        refreshTable();
    }

    private void onAdd() {
        FeatureJoinDialog dialog = new FeatureJoinDialog(getShell(), null, RegisterJoin.MAX);
        if (dialog.open() == org.eclipse.jface.window.Window.OK) {
            workingJoins.put(dialog.feature(), dialog.kind()); // a repeated feature updates its kind
            refreshTable();
            selectFeature(dialog.feature());
        }
    }

    private void onEdit() {
        String feature = selectedFeature();
        if (feature == null) {
            return;
        }
        FeatureJoinDialog dialog = new FeatureJoinDialog(getShell(), feature, workingJoins.get(feature));
        if (dialog.open() == org.eclipse.jface.window.Window.OK) {
            if (!dialog.feature().equals(feature)) {
                workingJoins.remove(feature); // the name was changed — drop the old key
            }
            workingJoins.put(dialog.feature(), dialog.kind());
            refreshTable();
            selectFeature(dialog.feature());
        }
    }

    private void onRemove() {
        String feature = selectedFeature();
        if (feature != null) {
            workingJoins.remove(feature);
            refreshTable();
        }
    }

    private void refreshTable() {
        joinsTable.removeAll();
        workingJoins.forEach((feature, kind) -> {
            TableItem item = new TableItem(joinsTable, SWT.NONE);
            item.setText(0, feature);
            item.setText(1, kind.label());
        });
        updateButtons();
    }

    private void updateButtons() {
        boolean hasSelection = joinsTable.getSelectionCount() > 0;
        editButton.setEnabled(hasSelection);
        removeButton.setEnabled(hasSelection);
    }

    private String selectedFeature() {
        TableItem[] selection = joinsTable.getSelection();
        return selection.length == 0 ? null : selection[0].getText(0);
    }

    private void selectFeature(String feature) {
        for (int i = 0; i < joinsTable.getItemCount(); i++) {
            if (joinsTable.getItem(i).getText(0).equals(feature)) {
                joinsTable.setSelection(i);
                break;
            }
        }
        updateButtons();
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
        workingJoins.clear();
        refreshTable();
        super.performDefaults();
    }

    @Override
    public boolean performOk() {
        int i = combo.getSelectionIndex();
        if (i >= 0) {
            ConflictPolicyService.get().setDefaultPolicy(POLICIES[i]);
        }
        ConflictPolicyService.get().applyFeatureJoinDeclarations(workingJoins);
        return true;
    }
}
