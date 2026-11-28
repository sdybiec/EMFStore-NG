package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.merge.JoinMisfireLog;
import com.humanfactor.emf.repository.clientkit.merge.RegisterJoin;
import com.vellum.workbench.ui.services.ConflictPolicyService;
import java.util.Map;
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IAction;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.ui.part.ViewPart;

/**
 * <b>Join Diagnostics</b>: the in-app problems surface for mis-declared feature joins (ADR 0009 Tier A). When a
 * declared convergence (Vellum ▸ Conflicts) throws on the two values it is asked to reconcile — e.g. a {@code MAX}
 * declared on a feature that ends up holding incomparable types — the merge still resolves safely by falling back to
 * the conflict policy, and the misfire is recorded here so the broken declaration is discoverable rather than
 * invisibly inert. One row per feature, with an occurrence count; the toolbar {@code Clear} forgets them once fixed.
 *
 * <p>This product ships without the Eclipse IDE's Problems view ({@code org.eclipse.ui.ide}); this is the equivalent,
 * built on the workbench's own widgets with no extra platform dependency. Misfires are recorded off the UI thread, so
 * the {@link ConflictPolicyService} change notification is marshalled onto the display before the table is refreshed.
 */
public final class JoinDiagnosticsView extends ViewPart {

    public static final String ID = "com.vellum.workbench.ui.joinDiagnostics";

    private Table table;
    private Label emptyHint;
    private AutoCloseable subscription;

    @Override
    public void createPartControl(Composite parent) {
        Composite area = new Composite(parent, SWT.NONE);
        area.setLayout(new GridLayout(1, false));

        emptyHint = new Label(area, SWT.WRAP);
        emptyHint.setText("No mis-declared feature joins. A declared convergence that fails at merge time (e.g. a "
                + "\"greater value\" join on non-comparable values) would appear here; the merge still resolves via "
                + "the conflict policy.");
        emptyHint.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        table = new Table(area, SWT.BORDER | SWT.FULL_SELECTION | SWT.SINGLE);
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        table.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        column("Feature", 160);
        column("Declared as", 160);
        column("Value types", 160);
        column("Occurrences", 90);
        column("Cause", 260);
        HideableColumns.install(table, ID);

        IAction clear = new Action("Clear") {
            @Override
            public void run() {
                ConflictPolicyService.get().clearJoinMisfires();
            }
        };
        clear.setToolTipText("Forget the recorded misfires (after correcting the declarations).");
        getViewSite().getActionBars().getToolBarManager().add(clear);

        refresh();
        subscription = ConflictPolicyService.get().addMisfireListener(this::refreshAsync);
    }

    private void column(String title, int width) {
        TableColumn c = new TableColumn(table, SWT.NONE);
        c.setText(title);
        c.setWidth(width);
    }

    /** Called off the UI thread by the service; marshal onto the display before touching widgets. */
    private void refreshAsync() {
        if (table == null || table.isDisposed()) {
            return;
        }
        Display display = table.getDisplay();
        display.asyncExec(() -> {
            if (!table.isDisposed()) {
                refresh();
            }
        });
    }

    private void refresh() {
        table.removeAll();
        Map<String, RegisterJoin> declared = ConflictPolicyService.get().featureJoinDeclarations();
        for (JoinMisfireLog.Entry entry : ConflictPolicyService.get().joinMisfires()) {
            RegisterJoin kind = declared.get(entry.feature());
            TableItem item = new TableItem(table, SWT.NONE);
            item.setText(new String[] {
                    entry.feature(),
                    kind == null ? "(no longer declared)" : kind.label(),
                    entry.localType() + " / " + entry.incomingType(),
                    Integer.toString(entry.occurrences()),
                    entry.cause(),
            });
        }
        boolean empty = table.getItemCount() == 0;
        emptyHint.setVisible(empty);
        ((GridData) emptyHint.getLayoutData()).exclude = !empty;
        ((GridData) table.getLayoutData()).exclude = empty;
        table.setVisible(!empty);
        table.getParent().layout();
    }

    @Override
    public void setFocus() {
        table.setFocus();
    }

    @Override
    public void dispose() {
        if (subscription != null) {
            try {
                subscription.close();
            } catch (Exception ignored) {
                // best-effort unsubscribe
            }
            subscription = null;
        }
        super.dispose();
    }
}
