package com.vellum.workbench.dev;

import com.humanfactor.emf.repository.api.admin.AuditEvent;
import com.humanfactor.emf.repository.clientkit.diag.TraceCorrelation;
import com.humanfactor.emf.repository.clientkit.diag.TraceEntry;
import com.humanfactor.emf.repository.transport.http.client.AdminHttpClient;
import com.vellum.workbench.ui.actions.ViewRefresh;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.SessionListener;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.ISelectionListener;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.part.ViewPart;

/**
 * The Server Status view (M10; drill-down {@code vellum-rcp-developer-perspective.md} §4): a read-only window on the
 * connected server. The unauthenticated {@code /metrics} scrape is always shown and refreshed on a timer; the
 * operator surface (node readiness, configured quotas, recent audit — the {@link AdminHttpClient} read methods) is
 * shown only after a developer signs in as an operator, and degrades gracefully to "metrics only, with a hint"
 * otherwise. The bundled Local Vellum ships an {@code admin/admin} operator (§4), so the full panel works out of the
 * box for the trial; a remote server shows metrics always and the rest once the developer supplies operator
 * credentials. Strictly read-only — the operator <em>write</em> actions belong to the separate operator console.
 */
public final class ServerStatusView extends ViewPart {

    public static final String ID = "com.vellum.workbench.dev.serverStatus";

    private static final int REFRESH_MILLIS = 5000;
    private static final int AUDIT_LIMIT = 20;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private Text body;
    private Display display;
    private boolean disposed;
    private TraceCorrelation correlation;  // set when a Sync Trace row is selected (M10 §5)
    private final ISelectionListener selectionListener = this::onSelection;
    private final Runnable operatorListener = this::onOperatorChange; // shared operator sign-in state changed
    private final SessionListener sessionListener = this::onSessionChange;   // repository connect/disconnect

    @Override
    public void createPartControl(Composite parent) {
        parent.setLayout(new GridLayout(2, false));

        Button refresh = new Button(parent, SWT.PUSH);
        refresh.setText("Refresh");
        refresh.addListener(SWT.Selection, e -> render());

        Button signIn = new Button(parent, SWT.PUSH);
        signIn.setText("Sign in as operator…");
        signIn.addListener(SWT.Selection, e -> OperatorSession.get().signIn(body.getShell()));

        body = new Text(parent, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        body.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1));
        display = body.getDisplay();

        getSite().getPage().addSelectionListener(selectionListener);
        OperatorSession.get().addListener(operatorListener);
        WorkbenchSession.addSessionListener(sessionListener); // re-render at once on connect/disconnect (not just on the timer)
        render();
        body.getDisplay().timerExec(REFRESH_MILLIS, this::onTimer);
    }

    private void onSelection(IWorkbenchPart part, ISelection selection) {
        if (part == this) {
            return;
        }
        if (selection instanceof IStructuredSelection structured
                && structured.getFirstElement() instanceof TraceEntry entry) {
            correlation = new TraceCorrelation(entry); // correlate audit + surface the trace id (M10 §5)
            render();
        }
    }

    private void onTimer() {
        if (disposed || body == null || body.isDisposed()) {
            return;
        }
        render();
        body.getDisplay().timerExec(REFRESH_MILLIS, this::onTimer);
    }

    private void onOperatorChange() {
        if (!disposed && body != null && !body.isDisposed()) {
            render();
        }
    }

    /** The repository connection was published or cleared — re-render (session listeners may fire off the UI thread). */
    private void onSessionChange() {
        if (disposed || display == null || display.isDisposed()) {
            return;
        }
        display.asyncExec(() -> {
            if (!disposed && body != null && !body.isDisposed()) {
                render();
            }
        });
    }

    private void render() {
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            setBody("Connect to a server first — then this view shows /metrics, and node readiness / quotas / audit "
                    + "once you sign in as an operator.");
            return;
        }
        URI base = session.client().baseUri();
        // Off the display thread, and this view is the clearest case for ViewRefresh in the workbench: it
        // re-renders on a TIMER. A modal dialog every few seconds would make the workbench unusable, and
        // supersession is what stops a slow scrape from landing after the tick that replaced it.
        //
        // `shown` is captured because the read runs on a worker and a selection may move the correlation while
        // it is in flight.
        TraceCorrelation shown = correlation;
        ViewRefresh.into(body, "Reading the server's status…",
                () -> statusText(base, shown),
                this::setBody,
                failed -> setBody("Could not read the server's status.\n\n"
                        + (failed.getMessage() == null ? failed.toString() : failed.getMessage())));
    }

    /**
     * The whole body as text — every server read this view makes, and nothing that touches a widget.
     *
     * <p>Split out of {@code render()} so the reads can run on a worker: the metrics scrape and, when signed in,
     * the operator surface are round trips, and everything else here is string building.
     */
    private String statusText(URI base, TraceCorrelation correlation) {
        StringBuilder out = new StringBuilder();
        out.append("Server: ").append(base).append("\n\n");
        if (correlation != null) {
            out.append("── Correlating Sync Trace row ──\n");
            out.append("traceId: ").append(correlation.traceId())
                    .append("   (grep the server logs by this id for the authoritative span)\n");
            if (correlation.hasChangePackage()) {
                out.append("version: ").append(correlation.to().value())
                        .append("   — audit rows naming it are marked ◀ below\n");
            }
            out.append('\n');
        }
        out.append("── /metrics (unauthenticated) ──\n");
        out.append(scrapeMetrics(base)).append("\n\n");

        if (!OperatorSession.get().isSignedIn()) {
            out.append("── Operator surface ──\n");
            out.append("Sign in as an operator for node readiness, configured quotas, and recent audit.\n");
            out.append("(The bundled Local Vellum accepts admin / admin.)");
        } else {
            out.append("── Operator surface (signed in as ").append(OperatorSession.get().operatorName())
                    .append(") ──\n");
            out.append(renderOperator());
        }
        return out.toString();
    }

    private String scrapeMetrics(URI base) {
        try {
            HttpRequest request = HttpRequest.newBuilder(base.resolve("/metrics"))
                    .timeout(Duration.ofSeconds(5)).GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return "metrics unavailable (HTTP " + response.statusCode() + ")";
            }
            return response.body().isBlank() ? "(no metrics reported)" : response.body().strip();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return "metrics scrape interrupted";
        } catch (Exception unreachable) {
            return "server unreachable: " + unreachable.getMessage();
        }
    }

    private String renderOperator() {
        AdminHttpClient operator = OperatorSession.get().client();
        if (operator == null) {
            return "  (signed out)\n";
        }
        StringBuilder out = new StringBuilder();
        try {
            out.append("Readiness: ").append(String.valueOf(operator.nodeReadiness())).append('\n');
        } catch (RuntimeException failed) {
            out.append("Readiness: unavailable (").append(failed.getMessage()).append(")\n");
        }
        try {
            out.append("Configured quotas: ").append(String.valueOf(operator.quotaNames())).append('\n');
        } catch (RuntimeException failed) {
            out.append("Configured quotas: unavailable (").append(failed.getMessage()).append(")\n");
        }
        try {
            out.append("\nRecent audit (last ").append(AUDIT_LIMIT).append("):\n");
            for (AuditEvent event : operator.recentAudit(AUDIT_LIMIT)) {
                boolean matched = correlation != null && correlation.matchesAudit(event);
                out.append(matched ? "◀ " : "  ").append(String.valueOf(event)).append('\n');
            }
        } catch (RuntimeException failed) {
            out.append("  audit unavailable (").append(failed.getMessage()).append(")\n");
        }
        return out.toString();
    }

    private void setBody(String text) {
        if (body != null && !body.isDisposed()) {
            body.setText(text);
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
        disposed = true;
        getSite().getPage().removeSelectionListener(selectionListener);
        OperatorSession.get().removeListener(operatorListener);
        WorkbenchSession.removeSessionListener(sessionListener);
        super.dispose();
    }
}
