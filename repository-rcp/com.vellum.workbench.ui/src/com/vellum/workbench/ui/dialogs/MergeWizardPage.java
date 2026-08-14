package com.vellum.workbench.ui.dialogs;

import com.humanfactor.emf.repository.clientkit.merge.MergeRow;
import com.humanfactor.emf.repository.clientkit.merge.MergeSession;
import com.humanfactor.emf.repository.merge.MergeChoice;
import java.util.List;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.jface.wizard.WizardPage;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Table;

/**
 * The conflict-resolution page of the Merge Wizard (M6; drill-down {@code vellum-rcp-merge-wizard.md}). Lists every
 * {@link MergeRow} of the {@link MergeSession} with its current resolution (mine / theirs / unresolved), and lets the
 * user choose a side per selected row or in bulk. Presentation only — the conflict set, each row's description and
 * soft warnings, and completeness are all the view-model's; the page merely calls {@code resolve} and re-reads. The
 * page is complete (Finish enabled) exactly when {@link MergeSession#isComplete()}.
 */
public final class MergeWizardPage extends WizardPage {

    private final MergeSession session;
    private TableViewer viewer;

    MergeWizardPage(MergeSession session) {
        super("mergeConflicts");
        this.session = session;
        setTitle("Resolve Conflicts");
        setDescription("Choose which side to keep for each conflicting change, then finish to apply the merge.");
    }

    @Override
    public void createControl(Composite parent) {
        Composite area = new Composite(parent, SWT.NONE);
        area.setLayout(new GridLayout(1, false));

        viewer = new TableViewer(area, SWT.BORDER | SWT.FULL_SELECTION | SWT.MULTI | SWT.V_SCROLL | SWT.H_SCROLL);
        Table table = viewer.getTable();
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        table.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        viewer.setContentProvider(ArrayContentProvider.getInstance());

        column("Conflict", 420, MergeRow::description);
        column("Resolution", 140, MergeWizardPage::resolutionOf);

        Composite buttons = new Composite(area, SWT.NONE);
        buttons.setLayout(new GridLayout(4, false));
        buttons.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        button(buttons, "Keep Mine", () -> resolveSelection(MergeChoice.ACCEPT_LOCAL));
        button(buttons, "Keep Theirs", () -> resolveSelection(MergeChoice.ACCEPT_INCOMING));
        button(buttons, "Keep All Mine", () -> {
            session.keepAllLocal();
            refresh();
        });
        button(buttons, "Keep All Theirs", () -> {
            session.keepAllIncoming();
            refresh();
        });

        for (String warning : session.softWarnings()) {
            Label label = new Label(area, SWT.WRAP);
            label.setText("⚠ " + warning);
            label.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        }

        viewer.setInput(session.rows());
        setControl(area);
        updateState();
    }

    private static String resolutionOf(MergeRow row) {
        return row.choice()
                .map(choice -> choice == MergeChoice.ACCEPT_LOCAL ? "keep mine" : "keep theirs")
                .orElse("unresolved");
    }

    private void column(String title, int width, java.util.function.Function<MergeRow, String> text) {
        TableViewerColumn col = new TableViewerColumn(viewer, SWT.NONE);
        col.getColumn().setText(title);
        col.getColumn().setWidth(width);
        col.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return element instanceof MergeRow row ? text.apply(row) : "";
            }
        });
    }

    private void button(Composite parent, String label, Runnable action) {
        Button button = new Button(parent, SWT.PUSH);
        button.setText(label);
        button.addListener(SWT.Selection, event -> action.run());
    }

    private void resolveSelection(MergeChoice choice) {
        List<?> selected = ((IStructuredSelection) viewer.getSelection()).toList();
        for (Object element : selected) {
            if (element instanceof MergeRow row) {
                session.resolve(row, choice);
            }
        }
        refresh();
    }

    private void refresh() {
        viewer.setInput(session.rows());
        viewer.refresh();
        updateState();
    }

    private void updateState() {
        setPageComplete(session.isComplete());
        setMessage(session.isComplete()
                ? "All conflicts resolved — finish to apply the merge."
                : session.unresolvedCount() + " conflict(s) still unresolved.");
    }

    MergeSession session() {
        return session;
    }
}
