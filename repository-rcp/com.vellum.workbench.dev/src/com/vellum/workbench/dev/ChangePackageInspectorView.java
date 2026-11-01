package com.vellum.workbench.dev;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.diag.ChangePackageInspector;
import com.humanfactor.emf.repository.clientkit.diag.TraceCorrelation;
import com.humanfactor.emf.repository.clientkit.diag.TraceEntry;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.Canonization;
import com.vellum.workbench.ui.actions.ViewRefresh;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.providers.StructuredEntry;
import com.vellum.workbench.ui.session.WorkbenchSession;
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
 * M5 "preview = payload" and conflict-reduction behaviour visible. It has two sources: the pending change set of the
 * project selected in the Model Explorer (refreshing live as the model is edited, {@link ProjectSpace#onChange}), and
 * — when a Sync Trace row is selected — the exact change package that row's commit/update sent, fetched over
 * {@code getChanges} for the trace's captured version range (M10 §5 correlation). Read-only over existing surfaces —
 * no server change. Every rendering decision is the kit view-model's; this part only lays out text.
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
    // When non-null the inspector is showing a committed version's change package (M10 §5 correlation), fetched via
    // getChanges, rather than a project's live pending set.
    private List<AbstractOperation> versionOps;
    private String versionLabel;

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
        if (part == this) {
            return;
        }
        Object first = firstElement(selection);
        if (first instanceof TraceEntry entry) {
            correlateToVersion(entry); // a Sync Trace row → the change package it sent (M10 §5)
        } else if (first instanceof ProjectSpaceView || first instanceof StructuredEntry) {
            bind(resolveProject(selection));
        }
        // Any other selection leaves the current view untouched, so glancing elsewhere does not wipe it.
    }

    private static Object firstElement(ISelection selection) {
        return selection instanceof IStructuredSelection structured && !structured.isEmpty()
                ? structured.getFirstElement() : null;
    }

    private static ProjectSpaceView resolveProject(ISelection selection) {
        Object first = firstElement(selection);
        if (first instanceof ProjectSpaceView project) {
            return project;
        }
        if (first instanceof StructuredEntry entry) {
            return entry.project();
        }
        return null;
    }

    /** Binds the inspector to a project's pending change set (or clears it when nothing suitable is selected). */
    private void bind(ProjectSpaceView project) {
        versionOps = null; // leave any correlated-version view for the live pending set
        versionLabel = null;
        // Bind only to an already-open project — never force project.open() here. bind() runs on the UI thread for
        // every selection, and open() materializes the whole model's snapshot; forcing it on selection freezes the UI
        // for a large model (the same hazard the History Browser had). The live pending set this inspects exists only
        // while the project is open anyway, so an unopened project has nothing to show; it binds once the project is
        // opened elsewhere (editor / Model Explorer, which materialize off the UI thread) and re-selected.
        ProjectSpace space = project != null && project.isOpen() ? project.open() : null;
        if (space != null && space != boundSpace) {
            // ProjectSpace exposes a single UI change listener; the inspector is its sole observer (nothing else in
            // the workbench claims it), so binding installs a live refresh that fires as the model is edited.
            space.onChange(this::renderAsync);
        }
        boundSpace = space;
        render();
    }

    /**
     * Correlates a Sync Trace row to the change package it sent (M10 §5): fetches the committed operations for the
     * row's {@code from}→{@code to} version range over {@code getChanges} and shows them. A row with no change
     * package (login, a no-op update, an error) explains that instead.
     */
    private void correlateToVersion(TraceEntry entry) {
        if (body == null || body.isDisposed()) {
            return;
        }
        versionOps = null;
        versionLabel = null;
        boundSpace = null;
        TraceCorrelation correlation = new TraceCorrelation(entry);
        if (!correlation.hasChangePackage()) {
            header.setText("Trace row " + entry.op() + " (" + entry.status() + ") has no change package to inspect.");
            body.setText("");
            return;
        }
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            header.setText("Connect to a server to inspect the change package for trace " + entry.traceId() + ".");
            body.setText("");
            return;
        }
        // Off the display thread: this is a selection handler, so the fetch runs every time a Sync Trace row is
        // clicked. ViewRefresh supersedes, which is what keeps a click-through down the trace list from painting
        // an earlier row's change package over a later one's.
        var client = session.client();
        ViewRefresh.into(body, "Fetching the change package for trace " + entry.traceId() + "…",
                () -> client.getChanges(correlation.projectId(), correlation.from(), correlation.to()),
                operations -> {
                    versionOps = operations;
                    versionLabel = "change package " + shortId(entry.fromVersion()) + "→"
                            + shortId(entry.toVersion()) + " · trace " + entry.traceId();
                    render();
                },
                failed -> {
                    header.setText("Could not fetch the change package for trace " + entry.traceId() + ".");
                    body.setText(failed.getMessage() == null ? "" : failed.getMessage());
                });
    }

    private void render() {
        if (body == null || body.isDisposed()) {
            return;
        }
        List<AbstractOperation> recorded;
        String sourceLabel;
        if (versionOps != null) {
            recorded = versionOps;
            sourceLabel = versionLabel + " · ";
        } else if (boundSpace != null) {
            recorded = boundSpace.pendingOperations();
            sourceLabel = "";
        } else {
            header.setText("Select a checked-out project, or a Sync Trace row, to inspect its change package.");
            body.setText("");
            return;
        }
        boolean canonize = canonizeCheck.getSelection();
        List<AbstractOperation> ops = canonize ? Canonization.canonize(recorded) : recorded;

        header.setText(sourceLabel + recorded.size() + " op(s) · " + inspector.compositeCount(ops) + " composite / "
                + inspector.overallCount(ops) + " overall"
                + (canonize ? " · canonized from " + recorded.size() : "")
                + (recorded.isEmpty() ? "  — empty" : ""));

        ViewMode mode = modeCombo.getSelectionIndex() == 1 ? ViewMode.RAW_WIRE : ViewMode.SEMANTIC;
        body.setText(mode == ViewMode.RAW_WIRE ? renderRaw(ops) : renderSemantic(ops));
    }

    private static String shortId(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= 10 ? value : value.substring(0, 10);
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
