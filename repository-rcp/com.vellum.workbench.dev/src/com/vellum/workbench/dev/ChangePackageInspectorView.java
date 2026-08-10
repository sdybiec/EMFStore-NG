package com.vellum.workbench.dev;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.diag.ChangePackageInspector;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.Canonization;
import com.vellum.workbench.ui.StructuredEntry;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.ISelectionListener;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.part.ViewPart;

/**
 * The Change-Package Inspector (M10; drill-down {@code vellum-rcp-developer-perspective.md} §2): shows the operations
 * behind a commit at two levels — <em>semantic</em> (the shared {@code OperationRenderer}, via the kit's
 * {@link ChangePackageInspector}) and <em>raw wire</em> (the exact JSON a commit encodes). A <b>Canonize</b> toggle
 * shows the recorded operations side-by-side with the canonized set that commit/update actually applies, making the
 * M5 "preview = payload" and conflict-reduction behaviour visible. The source is the pending change set of the
 * project selected in the Model Explorer; it refreshes live as the model is edited ({@link ProjectSpace#onChange}).
 * Read-only over existing surfaces — no server change. Every rendering decision is the kit view-model's; this part
 * only lays out text.
 */
public final class ChangePackageInspectorView extends ViewPart {

    public static final String ID = "com.vellum.workbench.dev.changePackageInspector";

    private enum ViewMode { SEMANTIC, RAW_WIRE }

    private final ChangePackageInspector inspector = new ChangePackageInspector();
    private final ISelectionListener selectionListener = this::onSelection;

    private Combo modeCombo;
    private Button canonizeCheck;
    private Label header;
    private Text body;
    private ProjectSpace boundSpace;

    @Override
    public void createPartControl(Composite parent) {
        parent.setLayout(new GridLayout(3, false));

        modeCombo = new Combo(parent, SWT.READ_ONLY);
        modeCombo.setItems("Semantic", "Raw wire");
        modeCombo.select(0);
        modeCombo.addListener(SWT.Selection, e -> render());

        canonizeCheck = new Button(parent, SWT.CHECK);
        canonizeCheck.setText("Canonize (what commit applies)");
        canonizeCheck.addListener(SWT.Selection, e -> render());

        Label spacer = new Label(parent, SWT.NONE);
        spacer.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        header = new Label(parent, SWT.NONE);
        header.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));

        body = new Text(parent, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        body.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 3, 1));

        getSite().getPage().addSelectionListener(selectionListener);
        bind(resolveProject(getSite().getPage().getSelection()));
    }

    private void onSelection(IWorkbenchPart part, ISelection selection) {
        if (part != this) {
            bind(resolveProject(selection));
        }
    }

    private static ProjectNode resolveProject(ISelection selection) {
        if (selection instanceof IStructuredSelection structured && !structured.isEmpty()) {
            Object first = structured.getFirstElement();
            if (first instanceof ProjectNode project) {
                return project;
            }
            if (first instanceof StructuredEntry entry) {
                return entry.project();
            }
        }
        return null;
    }

    /** Binds the inspector to a project's pending change set (or clears it when nothing suitable is selected). */
    private void bind(ProjectNode project) {
        ProjectSpace space = null;
        if (project != null) {
            try {
                space = project.open();
            } catch (RuntimeException notCheckedOut) {
                space = null; // a project that was never checked out simply has nothing to inspect
            }
        }
        if (space != null && space != boundSpace) {
            // ProjectSpace exposes a single UI change listener; the inspector is its sole observer (nothing else in
            // the workbench claims it), so binding installs a live refresh that fires as the model is edited.
            space.onChange(this::renderAsync);
        }
        boundSpace = space;
        render();
    }

    private void render() {
        if (body == null || body.isDisposed()) {
            return;
        }
        if (boundSpace == null) {
            header.setText("Select a checked-out project in the Model Explorer.");
            body.setText("");
            return;
        }
        List<AbstractOperation> recorded = boundSpace.pendingOperations();
        boolean canonize = canonizeCheck.getSelection();
        List<AbstractOperation> ops = canonize ? Canonization.canonize(recorded) : recorded;

        header.setText(recorded.size() + " recorded op(s) · " + inspector.compositeCount(ops) + " composite / "
                + inspector.overallCount(ops) + " overall"
                + (canonize ? " · canonized from " + recorded.size() : "")
                + (recorded.isEmpty() ? "  — nothing pending" : ""));

        ViewMode mode = modeCombo.getSelectionIndex() == 1 ? ViewMode.RAW_WIRE : ViewMode.SEMANTIC;
        body.setText(mode == ViewMode.RAW_WIRE ? renderRaw(ops) : renderSemantic(ops));
    }

    private String renderSemantic(List<AbstractOperation> ops) {
        List<String> labels = inspector.semantic(ops);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < labels.size(); i++) {
            out.append(i + 1).append(". ").append(labels.get(i)).append('\n');
        }
        return out.toString();
    }

    private String renderRaw(List<AbstractOperation> ops) {
        LogMessage log = new LogMessage("", Instant.EPOCH, "(pending — not yet committed)");
        Map<String, Object> wire = inspector.rawWire(ops, log);
        StringBuilder out = new StringBuilder();
        Json.write(wire, out, 0);
        return out.toString();
    }

    private void renderAsync() {
        if (body != null && !body.isDisposed()) {
            body.getDisplay().asyncExec(() -> {
                if (!body.isDisposed()) {
                    render();
                }
            });
        }
    }

    @Override
    public void setFocus() {
        if (body != null && !body.isDisposed()) {
            body.setFocus();
        }
    }

    @Override
    public void dispose() {
        getSite().getPage().removeSelectionListener(selectionListener);
        super.dispose();
    }
}
