package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.client.health.IncidentRecorder;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.vellum.workbench.dev.DiagnosticExport;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchContext;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * The one bug-report bundle, and the two things that make it worth having one.
 *
 * <p>The Sync Trace view and the Client Health view both have an <em>Export Bundle</em> button. Before
 * {@link DiagnosticExport} they assembled separately, and the failure that causes is not a crash — it is a support
 * engineer opening a zip and not knowing whether a missing file means the client had nothing to say or the user
 * pressed the other button. So: one assembler, and the entries below are asserted from it rather than from either
 * view, because a view is where the button is and not where the decision is.
 */
public final class DiagnosticExportTest {

    private RepositoryHttpServer server;
    private WorkbenchContext ambient;

    /**
     * The live workbench's context is snapshotted and restored for the reason {@code WorkbenchContextTest} gives at
     * length: these tests share one product JVM with the SWTBot UI tests, and swapping the process-wide context out
     * from under the open views strands them on an abandoned one.
     */
    @Before
    public void snapshotAmbientContext() {
        ambient = WorkbenchSession.current();
        WorkbenchSession.install(new WorkbenchContext());
    }

    @After
    public void restoreAmbientContext() {
        WorkbenchSession.install(ambient);
        if (server != null) {
            server.stop();
        }
    }

    private RepositorySession connect() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();
        return RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
    }

    @Test
    public void aConnectedExportCarriesTheCountersAndTheIncidents() {
        RepositorySession session = connect();
        WorkbenchSession.setRepositorySession(session);
        IncidentRecorder recorder = new IncidentRecorder();
        session.health().withIncidents(recorder);
        recorder.escaped("SyncNotConverged", "retry-budget", "a retry budget was spent without converging",
                Map.of("attempts", "20"));

        Map<String, String> entries = DiagnosticExport.assemble(null).entries();

        // The two files the diagnostics note's step 5 built and which, until this view existed, only tests wrote.
        assertNotNull("client-metrics.txt", entries.get("client-metrics.txt"));
        assertNotNull("incidents.txt", entries.get("incidents.txt"));
        assertTrue("the counters name their fields",
                entries.get("client-metrics.txt").contains("exchangesSucceeded="));
        assertTrue("the incident reached the bundle",
                entries.get("incidents.txt").contains("SyncNotConverged"));
        assertTrue("the README says which server", entries.get("README.txt").contains("localhost:" + server.port()));
    }

    /**
     * A bundle exported with the Sync Trace view closed must say the trace is absent, not merely omit it.
     *
     * <p>The trace recorder is installed by that view and by nothing else, so this is the ordinary case for anyone
     * exporting from Client Health. An omitted file reads as <em>the client recorded nothing</em>, which is a
     * different and much more alarming claim than <em>nobody was recording</em>.
     */
    @Test
    public void anExportWithoutATraceSaysSoRatherThanOmittingIt() {
        WorkbenchSession.setRepositorySession(connect());

        Map<String, String> entries = DiagnosticExport.assemble(null).entries();

        assertNull("no trace file when no recorder was installed", entries.get("sync-trace.ndjson"));
        assertTrue("but the README says why",
                entries.get("README.txt").contains("no trace recorder installed"));
    }

    @Test
    public void anUnconnectedExportIsHonestAboutHavingNoClient() {
        Map<String, String> entries = DiagnosticExport.assemble(null).entries();

        assertEquals("(not connected)", entries.get("README.txt").lines()
                .filter(line -> line.startsWith("server: "))
                .findFirst().orElseThrow().substring("server: ".length()));
        assertTrue(entries.get("README.txt").contains("not connected — no counters and no incidents"));
        // Not a table of nineteen zeroes, which is indistinguishable from a perfectly healthy client.
        assertFalse("no counter file is invented for a client that does not exist",
                entries.containsKey("client-metrics.txt"));
    }
}
