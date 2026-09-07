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
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.Optional;

import org.junit.jupiter.api.Test;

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
    void theProductionLauncherStartsAServerTheControllerFindsReadyAndACallerCanLogInto() throws IOException {
        // Not @TempDir. JUnit deletes a @TempDir the moment the test method returns and fails the test if it
        // cannot — which asks the operating system for something Windows does not promise: that a just-terminated
        // process's file handles are released by the time waitFor() returns. The child's log sits in this
        // directory, and on Windows deleting a file another process still holds open is an error, where on POSIX
        // it is an ordinary unlink. So the test failed in teardown having fully passed, reporting a launcher
        // defect that was really an OS difference. The workspace is managed here instead, with the delete allowed
        // to retry and never allowed to fail the run — it is scratch space, not an assertion.
        Path workspace = Files.createTempDirectory("vellum-local-server");
        String previous = System.getProperty("vellum.server.dist");
        System.setProperty("vellum.server.dist", System.getProperty("java.class.path"));
        LocalServerController controller = new LocalServerController(
                new ChildProcessLauncher(ChildProcessSettings.under(workspace)), ReadinessProbe.httpReadyz());
        try {
            // 120 attempts × 500 ms — a 60-second ceiling, up from 20. A child JVM plus an H2 file database is
            // slower to come up than an in-process server, and this now also runs on hosted Windows runners,
            // where a cold JVM start and Defender scanning every file the child writes are both first-run costs
            // that do not exist on a warm developer machine.
            //
            // Raising a ceiling is close to free, which is the argument for being generous with it: the
            // controller returns as soon as /readyz answers, so a healthy launch pays what it pays — 2.8 s here —
            // no matter what the ceiling is. The only thing this number changes is how long a genuinely broken
            // launch takes to report, and a timeout that fires early does not report a slow launch, it reports a
            // launch defect that is not there. That is the expensive failure: the last one of those cost several
            // rounds of chasing a "launcher" bug on Windows that was really an OS difference in file deletion.
            boolean ready = controller.start(new LocalServerConfig("local", 120, Duration.ofMillis(500)));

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
            deleteQuietly(workspace);
        }

        assertEquals(ServerState.STOPPED, controller.state());
        assertFalse(new LocalServerRegistry(ChildProcessSettings.under(workspace).recordPath()).read().isPresent(),
                "stopping clears the run-record, or the next session tries to reap a process that is gone");
    }

    /**
     * Removes the workspace, retrying briefly and giving up quietly rather than failing the run.
     *
     * <p>The retry is for Windows, where a file held by a process that has only just been terminated cannot be
     * deleted at all; a few short waits are enough for the handle to go. Giving up quietly is the deliberate part:
     * leaving a directory in the system temp folder is not a defect worth failing a green test over, and this
     * method asserts nothing — every claim this class makes has already been made by the time it runs.
     */
    private static void deleteQuietly(Path root) {
        for (int attempt = 1; attempt <= 5; attempt++) {
            try (var tree = Files.walk(root)) {
                for (Path p : tree.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
                return;
            } catch (IOException stillHeld) {
                try {
                    Thread.sleep(100L * attempt);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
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
