package com.vellum.workbench.app;

import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.clientkit.server.LocalServerController;
import com.humanfactor.emf.repository.clientkit.server.LocalServerRecord;
import com.humanfactor.emf.repository.clientkit.server.LocalServerRegistry;
import com.humanfactor.emf.repository.clientkit.server.OrphanPolicy;
import com.humanfactor.emf.repository.clientkit.server.ReadinessProbe;
import com.humanfactor.emf.repository.clientkit.server.ServerHandle;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.net.URI;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

/**
 * Reclaims a bundled Local Vellum that outlived a previous workbench session (drill-down
 * {@code vellum-rcp-local-server-and-acl.md} §A.10). Runs once at {@code WorkbenchAdvisor.postStartup} (and
 * defensively before Start): reads the run-record left by {@link ChildProcessServerLauncher}, checks whether the
 * recorded process is alive and is really our server, then applies {@link OrphanPolicy} — deleting a stale record,
 * reaping a confirmed ephemeral orphan, or adopting a confirmed persistent one. Silent (§A.10.11): outcomes go to
 * the workbench {@code .log}, never a dialog. Identity uses the process command line and a {@code /readyz} probe;
 * the {@code VELLUM_INSTANCE_TOKEN} echo (§A.10.9) is a later hardening.
 */
final class LocalServerReaper {

    void reconcile() {
        if (LocalServer.isBusy()) {
            return; // this session already owns a local server — nothing to reconcile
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
                log(IStatus.INFO, "Cleared a stale Local Vellum record (pid " + record.pid() + ").");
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
        log(IStatus.INFO, "Reaped an orphaned Local Vellum from a previous session (pid " + record.pid() + ").");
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
            WorkbenchSession.setRepositorySession(session);
            log(IStatus.INFO, "Adopted a persistent Local Vellum from a previous session (pid " + record.pid()
                    + ", port " + record.repositoryPort() + ").");
        } catch (RuntimeException failed) {
            log(IStatus.WARNING, "Adopted the previous Local Vellum process (pid " + record.pid()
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

    private static void log(int severity, String message) {
        Bundle bundle = FrameworkUtil.getBundle(LocalServerReaper.class);
        if (bundle != null) {
            Platform.getLog(bundle).log(new Status(severity, bundle.getSymbolicName(), message));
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
