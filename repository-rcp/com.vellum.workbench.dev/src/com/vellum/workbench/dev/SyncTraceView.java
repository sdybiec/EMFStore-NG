package com.vellum.workbench.dev;

import com.humanfactor.emf.repository.clientkit.diag.DiagnosticBundle;
import com.humanfactor.emf.repository.clientkit.diag.DiagnosticsRecorder;
import com.humanfactor.emf.repository.clientkit.diag.TraceEntry;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.Function;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Table;
import org.eclipse.ui.part.ViewPart;

/**
 * The Sync Trace view (M10; drill-down {@code vellum-rcp-developer-perspective.md} §3): a bounded, live timeline of
 * every SDK operation the action layer runs — login/share/checkout/commit/update/merge — each carrying the W3C
 * {@code traceId} that also travels on the wire, so a developer follows one commit from the client entry to the
 * server's span/audit (§5 correlation). It installs a {@link DiagnosticsRecorder} on the {@link WorkbenchSession}
 * for its lifetime, so the recorder — and its cost — exist only while the Developer perspective shows this view; the
 * Modeling perspective leaves the seam {@code null} and the identical actions run unwrapped. The trace is a ring
 * buffer (oldest rows drop); <b>Export NDJSON</b> writes the trace alone, and <b>Export Bundle</b> assembles the
 * trace plus a best-effort {@code /metrics} snapshot into one zip (the M10 §7 bug-report bundle) — both before it
 * wraps.
 */
public final class SyncTraceView extends ViewPart {

    public static final String ID = "com.vellum.workbench.dev.syncTrace";

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault());

    private DiagnosticsRecorder recorder;
    private final Runnable changeListener = this::refreshAsync;
    private TableViewer viewer;

    @Override
    public void createPartControl(Composite parent) {
        parent.setLayout(new GridLayout(3, false));

        Button export = new Button(parent, SWT.PUSH);
        export.setText("Export NDJSON…");
        export.addListener(SWT.Selection, e -> exportNdjson());

        Button bundle = new Button(parent, SWT.PUSH);
        bundle.setText("Export Bundle…");
        bundle.addListener(SWT.Selection, e -> exportBundle());

        Button clear = new Button(parent, SWT.PUSH);
        clear.setText("Clear");
        clear.addListener(SWT.Selection, e -> {
            if (recorder != null) {
                recorder.clear();
                refresh();
            }
        });

        viewer = new TableViewer(parent, SWT.BORDER | SWT.FULL_SELECTION | SWT.V_SCROLL | SWT.H_SCROLL);
        Table table = viewer.getTable();
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        table.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 3, 1));
        viewer.setContentProvider(ArrayContentProvider.getInstance());

        column("#", 50, e -> Long.toString(e.seq()));
        column("Time", 100, e -> TIME.format(Instant.ofEpochMilli(e.startMillis())));
        column("ms", 60, e -> Long.toString(e.durationMillis()));
        column("Op", 90, TraceEntry::op);
        column("Project", 120, e -> e.projectId() == null ? "" : e.projectId());
        column("Trace", 90, e -> shortTrace(e.traceId()));
        column("Status", 110, TraceEntry::status);
        column("Detail", 260, e -> e.detail() == null ? "" : e.detail());

        // Selecting a row posts the TraceEntry as this part's selection, so the Change-Package Inspector and Server
        // Status views correlate to it (M10 §5).
        getSite().setSelectionProvider(viewer);

        // Install the recorder for this view's lifetime so actions record into the same buffer this table shows.
        recorder = new DiagnosticsRecorder();
        recorder.addChangeListener(changeListener);
        WorkbenchSession.setDiagnostics(recorder);
        refresh();
    }

    private static String shortTrace(String traceId) {
        if (traceId == null) {
            return "";
        }
        return traceId.length() <= 8 ? traceId : traceId.substring(0, 8);
    }

    private void column(String title, int width, Function<TraceEntry, String> text) {
        TableViewerColumn col = new TableViewerColumn(viewer, SWT.NONE);
        col.getColumn().setText(title);
        col.getColumn().setWidth(width);
        col.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return element instanceof TraceEntry entry ? text.apply(entry) : "";
            }
        });
    }

    private void exportNdjson() {
        if (recorder == null) {
            return;
        }
        FileDialog dialog = new FileDialog(viewer.getControl().getShell(), SWT.SAVE);
        dialog.setText("Export Sync Trace");
        dialog.setFileName("vellum-sync-trace.ndjson");
        dialog.setFilterExtensions(new String[] {"*.ndjson", "*.*"});
        dialog.setOverwrite(true);
        String path = dialog.open();
        if (path == null) {
            return;
        }
        try {
            Files.writeString(Path.of(path), recorder.toNdjson());
        } catch (Exception failed) {
            org.eclipse.jface.dialogs.MessageDialog.openError(viewer.getControl().getShell(),
                    "Export failed", "Could not write the trace to " + path + ".\n\n" + failed.getMessage());
        }
    }

    /**
     * Assembles the M10 §7 bug-report bundle: a README, the Sync Trace NDJSON, and a best-effort {@code /metrics}
     * snapshot of the connected server, written as one zip through the kit's {@link DiagnosticBundle}.
     */
    private void exportBundle() {
        if (recorder == null) {
            return;
        }
        FileDialog dialog = new FileDialog(viewer.getControl().getShell(), SWT.SAVE);
        dialog.setText("Export Diagnostic Bundle");
        dialog.setFileName("vellum-diagnostics.zip");
        dialog.setFilterExtensions(new String[] {"*.zip", "*.*"});
        dialog.setOverwrite(true);
        String path = dialog.open();
        if (path == null) {
            return;
        }

        RepositorySession session = WorkbenchSession.repositorySession();
        String server = session == null ? "(not connected)" : session.client().baseUri().toString();
        DiagnosticBundle bundle = new DiagnosticBundle()
                .add("README.txt", "Vellum Workbench diagnostic bundle\n"
                        + "server: " + server + "\n"
                        + "trace entries: " + recorder.entries().size() + "\n")
                .addTrace(recorder);
        if (session != null) {
            bundle.addServerStatus(scrapeMetrics(session.client().baseUri()));
        }
        try {
            bundle.writeTo(Path.of(path));
        } catch (Exception failed) {
            org.eclipse.jface.dialogs.MessageDialog.openError(viewer.getControl().getShell(),
                    "Export failed", "Could not write the bundle to " + path + ".\n\n" + failed.getMessage());
        }
    }

    private static String scrapeMetrics(URI base) {
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            HttpRequest request = HttpRequest.newBuilder(base.resolve("/metrics"))
                    .timeout(Duration.ofSeconds(5)).GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200
                    ? response.body()
                    : "metrics unavailable (HTTP " + response.statusCode() + ")";
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return "metrics scrape interrupted";
        } catch (Exception unreachable) {
            return "server unreachable: " + unreachable.getMessage();
        }
    }

    private void refresh() {
        if (viewer != null && !viewer.getControl().isDisposed()) {
            List<TraceEntry> entries = recorder == null ? List.of() : recorder.entries();
            viewer.setInput(entries);
        }
    }

    private void refreshAsync() {
        if (viewer != null && !viewer.getControl().isDisposed()) {
            viewer.getControl().getDisplay().asyncExec(() -> {
                if (!viewer.getControl().isDisposed()) {
                    refresh();
                }
            });
        }
    }

    @Override
    public void setFocus() {
        if (viewer != null && !viewer.getControl().isDisposed()) {
            viewer.getControl().setFocus();
        }
    }

    @Override
    public void dispose() {
        if (recorder != null) {
            recorder.removeChangeListener(changeListener);
        }
        // Stop the action layer from recording once the Developer perspective's trace is gone.
        if (WorkbenchSession.diagnostics() == recorder) {
            WorkbenchSession.setDiagnostics(null);
        }
        super.dispose();
    }
}
