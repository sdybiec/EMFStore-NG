package com.humanfactor.emf.repository.it.launch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.clientkit.server.ChildProcessLauncher;
import com.humanfactor.emf.repository.clientkit.server.ChildProcessSettings;
import com.humanfactor.emf.repository.clientkit.server.LocalServerConfig;
import com.humanfactor.emf.repository.clientkit.server.LocalServerRecord;
import com.humanfactor.emf.repository.clientkit.server.LocalServerController;
import com.humanfactor.emf.repository.clientkit.server.LocalServerRegistry;
import com.humanfactor.emf.repository.clientkit.server.ReadinessProbe;
import com.humanfactor.emf.repository.clientkit.server.ServerState;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Local Vellum, launched by the production launcher, becoming ready and serving a login.
 *
 * <h2>What was untested, and it was the whole thing</h2>
 * {@link LocalServerController} — launch, poll {@code /readyz}, transition, stop — has always been well covered
 * against a fake {@code LocalServerLauncher}. The one implementation that actually starts a server lived in
 * {@code com.vellum.workbench.app}, a bundle {@code repository-rcp} declares only under the {@code tycho} profile,
 * so the default build compiled none of it and nothing anywhere had ever run it. "M3 Local Vellum works" rested
 * entirely on a fake returning a handle.
 *
 * <p>This spawns a real child JVM with the real launcher and drives the real controller to {@code RUNNING}. It is
 * the case a fake cannot stand in for, because everything it proves is about the parts a fake replaces: that the
 * classpath resolves to something that can load the server's main class, that the child is handed an environment it
 * accepts, that the port it was told to use is the port it listens on, and that the {@code admin/admin} credential
 * the launcher seeds is one the running server will actually authenticate.
 *
 * <p>The dist is this test's own classpath, passed as a literal — the launcher documents a non-directory value as a
 * classpath trusted verbatim, and {@code repository-integration-tests} already has {@code repository-server} on
 * its. That is the same route a developer takes with {@code -Dvellum.server.dist}.
 */
class LocalServerChildProcessTest {

    @Test
    void theProductionLauncherStartsAServerTheControllerFindsReadyAndACallerCanLogInto(@TempDir Path workspace) {
        String previous = System.getProperty("vellum.server.dist");
        System.setProperty("vellum.server.dist", System.getProperty("java.class.path"));
        LocalServerController controller = new LocalServerController(
                new ChildProcessLauncher(ChildProcessSettings.under(workspace)), ReadinessProbe.httpReadyz());
        try {
            // 40 attempts × 500 ms: a child JVM plus an H2 file database is slower to come up than an in-process
            // server, and a flaky timeout here would read as a launch defect.
            boolean ready = controller.start(new LocalServerConfig("local", 40, Duration.ofMillis(500)));

            assertTrue(ready, "the launched child never became ready; its output is at " + logTail(workspace));
            assertEquals(ServerState.RUNNING, controller.state());

            ServerInfo info = controller.serverInfo().orElseThrow();
            URI baseUri = URI.create("http://" + info.host() + ":" + info.port());

            // The seeded trial credential has to be one the running server accepts. This is the assertion the
            // environment map cannot make on its own: VELLUM_AUTH_PROVIDER and the bootstrap admin have to agree
            // with what the server does with them.
            RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
            assertNotNull(assertDoesNotThrow(() -> client.login("admin", "admin"),
                    "admin/admin is the trial operator the launcher seeds, and the running server has to accept it — "
                            + "the environment map alone cannot say whether the server agrees with what it was told"));
            assertEquals(java.util.List.of(), client.listProjects(), "a fresh trial server starts empty");

            // The run-record is what lets a later session reap this child if we die without stopping it.
            LocalServerRecord record = new LocalServerRegistry(ChildProcessSettings.under(workspace).recordPath())
                    .read().orElseThrow(() -> new AssertionError(
                            "no run-record was written, so a later session cannot find and reap this child if we "
                                    + "exit without stopping it — and a persistent orphan keeps the H2 files locked"));
            assertEquals(info.port(), record.repositoryPort());
            assertTrue(record.persistent(), "a writable workspace means a durable child, and the record must say so");
            assertTrue(Files.isDirectory(workspace.resolve("vellum-local-server-data")),
                    "...and the database directory it was pointed at must exist");
        } finally {
            controller.stop();
            if (previous == null) {
                System.clearProperty("vellum.server.dist");
            } else {
                System.setProperty("vellum.server.dist", previous);
            }
        }

        assertEquals(ServerState.STOPPED, controller.state());
        assertFalse(new LocalServerRegistry(ChildProcessSettings.under(workspace).recordPath()).read().isPresent(),
                "stopping clears the run-record, or the next session tries to reap a process that is gone");
    }

    /** The last few lines the child wrote, so a failure here says why rather than only that. */
    private static String logTail(Path workspace) {
        Path log = ChildProcessSettings.under(workspace).logPath();
        try {
            Optional<String> tail = Files.exists(log)
                    ? Optional.of(String.join("\n", Files.readAllLines(log)))
                    : Optional.empty();
            return log + (tail.isEmpty() ? " (no output captured)" : ":\n" + tail.get());
        } catch (Exception unreadable) {
            return log + " (unreadable: " + unreadable + ")";
        }
    }
}
