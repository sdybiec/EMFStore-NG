package com.vellum.workbench.app;

import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.clientkit.server.LocalServerController;
import com.humanfactor.emf.repository.clientkit.server.LocalServerRecord;
import com.humanfactor.emf.repository.clientkit.server.LocalServerRegistry;
import com.humanfactor.emf.repository.clientkit.server.OrphanPolicy;
import com.humanfactor.emf.repository.clientkit.server.ReadinessProbe;
import com.humanfactor.emf.repository.clientkit.server.ServerHandle;
import com.vellum.workbench.ui.logging.PlatformLog;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.net.URI;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Reclaims a bundled Local Vellum that outlived a previous workbench session (drill-down
 * {@code vellum-rcp-local-server-and-acl.md} §A.10). Runs once at {@code WorkbenchAdvisor.postStartup} (and
 * defensively before Start): reads the run-record left by {@link ChildProcessServerLauncher}, checks whether the
 * recorded process is alive and is really our server, then applies {@link OrphanPolicy} — deleting a stale record,
 * reaping a confirmed ephemeral orphan, or adopting a confirmed persistent one. Silent (§A.10.11): outcomes go to
 * the workbench {@code .log}, never a dialog. Identity uses the process command line and a {@code /readyz} probe;
 * the {@code VELLUM_INSTANCE_TOKEN} echo (§A.10.9) is a later hardening.
 *
 * <h2>Not on the display thread, which is new</h2>
 * {@link #reconcile()} does three things that block for an unbounded time: a {@code /readyz} HTTP probe when the
 * command line does not identify the process, a five-second graceful-stop wait when it reaps, and a full
 * {@code connect} when it adopts. Both callers ran it inline, and that is why {@code StartLocalServerHandler
 * #execute} and {@code WorkbenchAdvisor#postStartup} were both on {@code display-thread-transport-calls.txt} —
 * one entry each for the same inline call. Both now schedule it on a {@link org.eclipse.core.runtime.jobs.Job}.
 *
 * <p>{@link #adopt} publishes its session <b>on the job's thread</b>, and the commit that moved this to a job
 * briefly wrapped that publish in an {@code asyncExec} on the belief that it would otherwise be Invalid thread
 * access. It would not: {@code WorkbenchContext} documents that listeners may be notified off the UI thread and
 * must marshal themselves, and every listener does. See the note at the publish.
 */
final class LocalServerReaper {

    private static final PlatformLog LOG = PlatformLog.forClass(LocalServerReaper.class); // ADR 0010: OSGi Log Service

    /**
     * Reconcile the run-record. <b>Call this off the display thread</b> — it probes {@code /readyz} and may
     * reconnect, and both callers now schedule it on a {@link org.eclipse.core.runtime.jobs.Job} for that reason.
     */
    void reconcile() {
        if (LocalServer.isRunning()) {
            // This session already owns a RUNNING local server — nothing to reconcile.
            //
            // WHY isRunning AND NOT isBusy, which is what this guard used to read: isBusy is "running OR
            // mid-launch", and StartLocalServerHandler.startLocalServer now marks the launch BEFORE scheduling the
            // job that calls this — so an isBusy guard would make the interactive Start skip its own reconcile and
            // spawn a second server alongside an orphan, which is the exact thing the reconcile is here to prevent.
            // Nothing is lost: a second reconcile cannot overlap a launch, because execute() and postStartup's
            // auto-start both refuse when isBusy, and the source provider disables Start on the same flag.
            //
            // That argument is no longer the only thing holding this line up. ReconcileRunsWhileALaunchIsStarting
            // Test, in the com.vellum.workbench.app.tests FRAGMENT, marks a launch and then asserts this method
            // still clears a stale run-record; reverting this guard to isBusy() fails it. The fragment exists
            // because that is the only way to reach a package-private member from a test — see its pom.
            return;
        }
        LocalServerRegistry registry = ChildProcessServerLauncher.registry();
        Optional<LocalServerRecord> found = registry.read();
        if (found.isEmpty()) {
            return;
        }
        LocalServerRecord record = found.get();
        boolean pidAlive = ProcessHandle.of(record.pid()).map(ProcessHandle::isAlive).orElse(false);
        boolean identity = pidAlive && identityConfirmed(record);
        switch (OrphanPolicy.decide(record, pidAlive, identity)) {
            case STALE -> {
                registry.delete();
                LOG.info("Cleared a stale Local Vellum record (pid " + record.pid() + ").");
            }
            case REAP -> reap(record);
            case ADOPT -> adopt(record);
        }
    }

    /** Confirm the recorded process is our server: its command line names {@code ServerLauncher}, or it answers /readyz. */
    private static boolean identityConfirmed(LocalServerRecord record) {
        boolean commandLineMatch = ProcessHandle.of(record.pid())
                .flatMap(handle -> handle.info().commandLine())
                .map(commandLine -> commandLine.contains(ChildProcessServerLauncher.serverMainClass()))
                .orElse(false);
        return commandLineMatch || ReadinessProbe.httpReadyz().isReady(record.baseUri());
    }

    private void reap(LocalServerRecord record) {
        ProcessHandle.of(record.pid()).ifPresent(LocalServerReaper::stop);
        ChildProcessServerLauncher.registry().delete();
        LOG.info("Reaped an orphaned Local Vellum from a previous session (pid " + record.pid() + ").");
    }

    private void adopt(LocalServerRecord record) {
        ProcessHandle handle = ProcessHandle.of(record.pid()).orElse(null);
        if (handle == null) {
            ChildProcessServerLauncher.registry().delete(); // vanished between the check and now — treat as stale
            return;
        }
        ServerInfo info = new ServerInfo("local", "localhost", record.repositoryPort(), Protocol.HTTPS, null);
        LocalServerController controller =
                new LocalServerController(new ChildProcessServerLauncher(), ReadinessProbe.httpReadyz());
        controller.adopt(new AdoptedServerHandle(handle, record.baseUri()), info);
        LocalServer.set(controller); // the workbench owns it now — Stop, preShutdown, and the shutdown hook manage it
        // Publish the adopted server's admin endpoint (its random admin port) so the operator views can reach /admin/*.
        com.vellum.workbench.ui.session.OperatorEndpoints.setEmbedded(
                record.baseUri(), java.net.URI.create("http://localhost:" + record.adminPort()));
        try {
            RepositorySession session =
                    RepositoryConnector.connect("localhost", record.repositoryPort(), false, "admin", "admin");
            // Publish on THIS thread, which is a job's. That is allowed, and the asyncExec that used to be here
            // was wrong — see the ledger entry that withdrew it. WorkbenchContext's own contract is "Session-change
            // listeners may be notified off the UI thread; a listener that touches widgets must marshal onto its
            // display (as the views do)", and every registered listener does. That is no longer a hand count:
            // SessionListenerCallbacksMarshalTest derives the callbacks from bytecode and fails on any that
            // reaches a widget without marshalling. Read that guard rather than a list here — this comment said
            // "all six registered listeners" while there were TWELVE, which is the hand audit the guard replaced.
            // LocalServer.set's listener marshals too — LocalServerSourceProvider
            // re-fires on the UI thread precisely because "the start job and the shutdown hook change it off the
            // UI thread". IN THIS WORKBENCH LISTENERS MARSHAL AND PUBLISHERS DO NOT HAVE TO.
            //
            // Publishing synchronously also keeps the ordering reconcile always had: adopt returns with the
            // session already published, so a caller that reads it afterwards sees it. The asyncExec silently
            // changed that.
            WorkbenchSession.setRepositorySession(session);
            LOG.info("Adopted a persistent Local Vellum from a previous session (pid " + record.pid()
                    + ", port " + record.repositoryPort() + ").");
        } catch (RuntimeException failed) {
            LOG.warn("Adopted the previous Local Vellum process (pid " + record.pid()
                    + ") but could not reconnect: " + failed.getMessage());
        }
    }

    /** Graceful-then-forcible stop of a process we did not spawn (mirrors {@code ProcessServerHandle.stop}). */
    private static void stop(ProcessHandle handle) {
        handle.destroy();
        try {
            handle.onExit().get(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            handle.destroyForcibly();
        } catch (ExecutionException | TimeoutException stuck) {
            handle.destroyForcibly();
        }
    }

    /** A {@link ServerHandle} over a live process the workbench did not spawn (adopted from the run-record). */
    static final class AdoptedServerHandle implements ServerHandle {

        private final ProcessHandle handle;
        private final URI baseUri;

        AdoptedServerHandle(ProcessHandle handle, URI baseUri) {
            this.handle = handle;
            this.baseUri = baseUri;
        }

        @Override
        public URI baseUri() {
            return baseUri;
        }

        @Override
        public boolean isAlive() {
            return handle.isAlive();
        }

        @Override
        public OptionalLong pid() {
            return OptionalLong.of(handle.pid());
        }

        @Override
        public void stop() {
            try {
                LocalServerReaper.stop(handle);
            } finally {
                ChildProcessServerLauncher.registry().delete();
            }
        }
    }
}
