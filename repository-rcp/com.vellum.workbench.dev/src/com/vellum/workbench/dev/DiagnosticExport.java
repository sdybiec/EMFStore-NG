package com.vellum.workbench.dev;

import com.humanfactor.emf.repository.client.health.ClientHealth;
import com.humanfactor.emf.repository.clientkit.diag.DiagnosticBundle;
import com.humanfactor.emf.repository.clientkit.diag.DiagnosticsRecorder;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * The one bug-report bundle, assembled in one place.
 *
 * <p>Two views can start an export — the Sync Trace and Client Health — and before this they would have produced
 * two different zips. That is worse than it sounds: the first exchange of a support conversation becomes working
 * out <em>which</em> export somebody sent and what it therefore does not contain. So there is one assembler and
 * both buttons call it; the file is the same file whichever view you were looking at.
 *
 * <p>What goes in is everything available, and what is unavailable says so rather than being omitted:
 *
 * <ul>
 *   <li>the Sync Trace — what the application asked for, and how long it took (absent when no trace recorder is
 *       installed, which is the case unless the Sync Trace view is open);</li>
 *   <li>the client counters — how often;</li>
 *   <li>the incidents — what went wrong, the first time it did;</li>
 *   <li>a best-effort {@code /metrics} scrape of the connected server — what the other end thought.</li>
 * </ul>
 *
 * <p>The middle two are the diagnostics note's step 5 arriving somewhere a user can reach. They were built with
 * only tests calling them, which is a fold that exists in the module and not in the product.
 */
public final class DiagnosticExport {

    private DiagnosticExport() {
    }

    /**
     * Assembles the bundle from whatever this workbench currently has.
     *
     * @param trace the installed trace recorder, or {@code null} when the Sync Trace view is not open
     */
    public static DiagnosticBundle assemble(DiagnosticsRecorder trace) {
        RepositorySession session = WorkbenchSession.repositorySession();
        StringBuilder readme = new StringBuilder("Vellum Workbench diagnostic bundle\n");
        readme.append("server: ").append(session == null ? "(not connected)" : session.client().baseUri())
                .append('\n');
        readme.append("trace entries: ")
                .append(trace == null ? "(no trace recorder installed — the Sync Trace view was not open)"
                        : String.valueOf(trace.entries().size()))
                .append('\n');

        DiagnosticBundle bundle = new DiagnosticBundle();
        if (trace != null) {
            bundle.addTrace(trace);
        }
        if (session == null) {
            readme.append("client health: (not connected — no counters and no incidents)\n");
        } else {
            ClientHealth health = session.health();
            readme.append("client state: ").append(health.state()).append('\n');
            bundle.addClientMetrics(health.metrics().snapshot());
            bundle.addIncidents(health.incidents());
            bundle.addServerStatus(scrapeMetrics(session.client().baseUri()));
        }
        return bundle.add("README.txt", readme.toString());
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
}
