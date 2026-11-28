package com.vellum.workbench.dev;

import com.humanfactor.emf.repository.client.health.ClientHealth;
import com.humanfactor.emf.repository.client.health.ClientMetricsSnapshot;
import com.humanfactor.emf.repository.client.health.ClientState;
import com.humanfactor.emf.repository.client.health.FileIncidentSink;
import com.humanfactor.emf.repository.client.health.IncidentRecord;
import com.humanfactor.emf.repository.client.health.IncidentRecorder;
import com.humanfactor.emf.repository.client.health.IncidentSink;
import com.vellum.rcp.ui.BackgroundWork;
import com.vellum.workbench.ui.HideableColumns;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.SessionListener;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.DirectoryDialog;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Table;
import org.eclipse.ui.part.ViewPart;

/**
 * The Client Health view (the diagnostics note {@code client-diagnostics-and-metrics.md} §3 and §4, shown):
 * the connected client's state, its counters, and what has actually gone wrong on it.
 *
 * <h2>Three panes because they are three questions</h2>
 * The note's whole argument for building three instruments rather than one is that <em>what now</em>, <em>how
 * often</em> and <em>what went wrong, the first time it did</em> are asked by three different people. This view
 * keeps them visibly separate for the same reason: a status line, a counter table, and an incident table. Merging
 * them into one scrolling log would serve all three badly, which is what the note says and what the layout has to
 * agree with or quietly contradict.
 *
 * <h2>What this view turns on, and what it refuses to turn on for you</h2>
 * Opening it attaches an {@link IncidentRecorder} to the connected client's {@link ClientHealth} and closing it
 * detaches — the same lifetime rule {@link SyncTraceView} uses for its trace recorder, and cheaper than that one:
 * every incident capture site is on a path that has already failed, so an attached recorder costs a connected
 * client nothing while it is working.
 *
 * <p><b>Persistence is not included in that.</b> Writing incidents to disk is the one part carrying the note's
 * §5.2 obligation — it outlives the process, it lands on a laptop nobody is supervising, and it is the thing a
 * data-protection question is actually about. So it stays off until somebody chooses a directory, and the status
 * line says which of the two modes is running. {@code capture was on and found nothing} and {@code capture was
 * never on} are different bug reports.
 *
 * <h2>Not connected is a state, not an empty table</h2>
 * There is no client-side health without a client. The view says so rather than rendering zeroes, because a table
 * of nineteen zeroes is indistinguishable from a perfectly healthy session and a reader has no way to tell which
 * they are looking at.
 */
public final class ClientHealthView extends ViewPart {

    public static final String ID = "com.vellum.workbench.dev.clientHealth";

    /** How often the counters are re-read. They move without the state moving, so a listener alone under-reports. */
    private static final int REFRESH_MILLIS = 1000;

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    private Label status;
    private TableViewer counters;
    private TableViewer incidents;
    private Button persist;
    private Button stopPersisting;

    /** The recorder this view attached, so dispose detaches only what it attached itself. */
    private IncidentRecorder recorder;

    /** The health the recorder is attached to, which changes when the workbench connects somewhere else. */
    private ClientHealth attachedTo;

    private final Consumer<ClientState> stateListener = state -> refreshAsync();
    private final SessionListener sessionListener = this::onSessionChanged;
    private final Runnable tick = this::onTick;

    @Override
    public void createPartControl(Composite parent) {
        parent.setLayout(new GridLayout(5, false));

        status = new Label(parent, SWT.NONE);
        status.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 5, 1));

        persist = new Button(parent, SWT.PUSH);
        persist.setText("Persist to disk…");
        persist.addListener(SWT.Selection, e -> choosePersistenceDirectory());

        stopPersisting = new Button(parent, SWT.PUSH);
        stopPersisting.setText("Stop persisting");
        stopPersisting.addListener(SWT.Selection, e -> {
            if (recorder != null) {
                recorder.withSink(IncidentSink.NONE);
            }
            refresh();
        });

        Button clear = new Button(parent, SWT.PUSH);
        clear.setText("Clear incidents");
        clear.addListener(SWT.Selection, e -> {
            if (recorder != null) {
                recorder.clear();
            }
            refresh();
        });

        Button export = new Button(parent, SWT.PUSH);
        export.setText("Export Bundle…");
        export.addListener(SWT.Selection, e -> exportBundle());

        new Label(parent, SWT.NONE).setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        SashForm split = new SashForm(parent, SWT.VERTICAL);
        split.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 5, 1));

        counters = table(split);
        column(counters, String[].class, "Counter", 240, row -> row[0]);
        column(counters, String[].class, "Value", 100, row -> row[1]);

        incidents = table(split);
        column(incidents, IncidentRecord.class, "Kind", 150, IncidentRecord::kind);
        column(incidents, IncidentRecord.class, "Site", 130, IncidentRecord::site);
        column(incidents, IncidentRecord.class, "×", 45, record -> Long.toString(record.occurrences()));
        column(incidents, IncidentRecord.class, "First", 80,
                record -> TIME.format(Instant.ofEpochMilli(record.firstSeenAt())));
        column(incidents, IncidentRecord.class, "Last", 80,
                record -> TIME.format(Instant.ofEpochMilli(record.lastSeenAt())));
        column(incidents, IncidentRecord.class, "Summary", 420, IncidentRecord::summary);
        HideableColumns.install(incidents.getTable(), ID + ".incidents"); // the counters' two columns need none

        split.setWeights(new int[] {55, 45});

        WorkbenchSession.addSessionListener(sessionListener);
        attachToCurrentSession();
        refresh();
        scheduleTick();
    }

    private static TableViewer table(Composite parent) {
        TableViewer viewer = new TableViewer(parent, SWT.BORDER | SWT.FULL_SELECTION | SWT.V_SCROLL | SWT.H_SCROLL);
        Table table = viewer.getTable();
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        viewer.setContentProvider(ArrayContentProvider.getInstance());
        return viewer;
    }

    /**
     * A column over rows of {@code type}.
     *
     * <p>The class token is not ceremony: without it the element type cannot be inferred from the lambda alone,
     * and it lets the label provider ask whether the row is what it expected rather than cast and hope.
     */
    private static <T> void column(TableViewer viewer, Class<T> type, String title, int width,
            Function<T, String> text) {
        TableViewerColumn col = new TableViewerColumn(viewer, SWT.NONE);
        col.getColumn().setText(title);
        col.getColumn().setWidth(width);
        col.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return type.isInstance(element) ? text.apply(type.cast(element)) : "";
            }
        });
    }

    // ---- attaching to whatever the workbench is connected to ------------------------------------------------

    /**
     * Attaches a recorder to the connected client, replacing any earlier attachment.
     *
     * <p>Re-run whenever the workbench's session changes, because a {@code ClientHealth} belongs to one connection:
     * a view that attached once and never again would keep reporting on a server the user has disconnected from,
     * which is the failure mode that looks most like working.
     */
    private void attachToCurrentSession() {
        RepositorySession session = WorkbenchSession.repositorySession();
        ClientHealth health = session == null ? null : session.health();
        if (health == attachedTo) {
            return;
        }
        detach();
        attachedTo = health;
        if (health == null) {
            return;
        }
        // Carry the existing recorder over when there is one, so a reconnection does not silently discard the
        // incidents already captured — they describe the session the user is about to ask a question about.
        recorder = recorder == null ? new IncidentRecorder() : recorder;
        health.withIncidents(recorder);
        health.onStateChange(stateListener);
    }

    private void detach() {
        if (attachedTo != null) {
            attachedTo.removeStateListener(stateListener);
            if (attachedTo.incidents() == recorder) {
                attachedTo.withIncidents(null);
            }
        }
        attachedTo = null;
    }

    private void onSessionChanged() {
        runOnUi(() -> {
            attachToCurrentSession();
            refresh();
        });
    }

    // ---- rendering ------------------------------------------------------------------------------------------

    private void refresh() {
        if (counters == null || counters.getControl().isDisposed()) {
            return;
        }
        RepositorySession session = WorkbenchSession.repositorySession();
        ClientHealth health = session == null ? null : session.health();

        if (health == null) {
            status.setText("Not connected — there is no client to report on.");
            counters.setInput(List.of());
            incidents.setInput(List.of());
            persist.setEnabled(false);
            stopPersisting.setEnabled(false);
            return;
        }

        IncidentRecorder capturing = health.incidents();
        boolean persisting = capturing.sink().isPersisting();
        String sinkError = capturing.sink().lastError();
        StringBuilder line = new StringBuilder();
        line.append("state: ").append(health.state());
        line.append("    reachable: ").append(describeReachability(health.lastExchangeReachedTheServer()));
        line.append("    capture: ").append(capturing.isCapturing() ? "on" : "OFF — nothing is being recorded");
        line.append("    persistence: ").append(persisting ? "on" : "off (memory only; a restart loses these)");
        if (capturing.suppressed() > 0) {
            line.append("    NOTE: the bound was reached — this is not a complete list");
        }
        if (sinkError != null) {
            line.append("    persistence-error: ").append(sinkError);
        }
        status.setText(line.toString());
        status.getParent().layout();

        counters.setInput(rowsOf(health.metrics().snapshot()));
        incidents.setInput(capturing.incidents());
        persist.setEnabled(true);
        stopPersisting.setEnabled(persisting);
    }

    /** Null is not false: nobody has tried is not it did not work, and the view must not flatten the two. */
    private static String describeReachability(Boolean reached) {
        if (reached == null) {
            return "unknown (no exchange yet)";
        }
        return reached ? "yes (last exchange answered)" : "no (last exchange got no answer)";
    }

    /**
     * The counters as name/value rows, read from the record's own components.
     *
     * <p>Reflectively, and not to save typing: nineteen hand-written rows are nineteen chances to drop a counter
     * silently when one is added, and the reader would have no way to notice the absence. The same reason
     * {@code DiagnosticBundle.addClientMetrics} does it this way.
     */
    private static List<String[]> rowsOf(ClientMetricsSnapshot snapshot) {
        List<String[]> rows = new ArrayList<>();
        for (var component : ClientMetricsSnapshot.class.getRecordComponents()) {
            try {
                rows.add(new String[] {component.getName(), String.valueOf(component.getAccessor().invoke(snapshot))});
            } catch (ReflectiveOperationException unreadable) {
                rows.add(new String[] {component.getName(), "(unreadable: "
                        + unreadable.getClass().getSimpleName() + ")"});
            }
        }
        rows.add(new String[] {"drift checks run", Long.toString(snapshot.driftChecksRun())});
        rows.add(new String[] {"exchanges answered healthily", Long.toString(snapshot.exchangesAnsweredHealthily())});
        return rows;
    }

    // ---- the two controls that do something outside this view -----------------------------------------------

    private void choosePersistenceDirectory() {
        if (recorder == null) {
            return;
        }
        DirectoryDialog dialog = new DirectoryDialog(status.getShell());
        dialog.setText("Persist incidents");
        dialog.setMessage("Choose a directory for incident files. Files older than "
                + FileIncidentSink.DEFAULT_MAX_AGE.toDays() + " days, and the oldest beyond "
                + (FileIncidentSink.DEFAULT_MAX_BYTES / (1024 * 1024)) + " MiB, are purged automatically.");
        String chosen = dialog.open();
        if (chosen == null) {
            return;
        }
        recorder.withSink(new FileIncidentSink(Path.of(chosen)));
        refresh();
    }

    /**
     * Writes the bug-report bundle — the same one the Sync Trace view's button writes, through
     * {@link DiagnosticExport}, so the file does not depend on which view you happened to be looking at.
     */
    private void exportBundle() {
        if (WorkbenchSession.repositorySession() == null) {
            MessageDialog.openInformation(status.getShell(), "Not connected",
                    "There is no connected client, so there are no client counters or incidents to export.");
            return;
        }
        FileDialog dialog = new FileDialog(status.getShell(), SWT.SAVE);
        dialog.setText("Export Diagnostic Bundle");
        dialog.setFileName("vellum-diagnostics.zip");
        dialog.setFilterExtensions(new String[] {"*.zip", "*.*"});
        dialog.setOverwrite(true);
        String path = dialog.open();
        if (path == null) {
            return;
        }
        try {
            // Off the display thread: assembling the bundle scrapes /metrics, whose client is built with a
            // five-second connect timeout AND a five-second request timeout — so Export Bundle against a
            // server that has gone away froze the workbench for up to ten seconds, in the view whose whole
            // purpose is to be used when something is wrong. BackgroundWork and not ViewRefresh: the user
            // just chose a file, so the modal round is what they asked for.
            var bundle = BackgroundWork.run(status.getShell(), "Assembling the diagnostic bundle…",
                    () -> DiagnosticExport.assemble(WorkbenchSession.diagnostics()));
            bundle.writeTo(Path.of(path)); // local I/O on bytes already in hand, and it throws IOException
        } catch (Exception failed) {
            MessageDialog.openError(status.getShell(), "Export failed",
                    "Could not write the export to " + path + ".\n\n" + failed.getMessage());
        }
    }

    // ---- lifecycle ------------------------------------------------------------------------------------------

    private void scheduleTick() {
        if (status != null && !status.isDisposed()) {
            status.getDisplay().timerExec(REFRESH_MILLIS, tick);
        }
    }

    private void onTick() {
        if (status == null || status.isDisposed()) {
            return;
        }
        refresh();
        scheduleTick();
    }

    private void refreshAsync() {
        runOnUi(this::refresh);
    }

    /** A health listener fires on whichever thread caused the transition — a commit thread, a stream thread. */
    private void runOnUi(Runnable work) {
        if (status == null || status.isDisposed()) {
            return;
        }
        status.getDisplay().asyncExec(() -> {
            if (status != null && !status.isDisposed()) {
                work.run();
            }
        });
    }

    @Override
    public void setFocus() {
        if (counters != null && !counters.getControl().isDisposed()) {
            counters.getControl().setFocus();
        }
    }

    @Override
    public void dispose() {
        if (status != null && !status.isDisposed()) {
            status.getDisplay().timerExec(-1, tick);
        }
        WorkbenchSession.removeSessionListener(sessionListener);
        detach();
        super.dispose();
    }
}
