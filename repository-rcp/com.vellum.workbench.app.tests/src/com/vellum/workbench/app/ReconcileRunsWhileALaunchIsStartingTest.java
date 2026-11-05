package com.vellum.workbench.app;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.server.LocalServerRecord;
import com.humanfactor.emf.repository.clientkit.server.LocalServerRegistry;
import com.humanfactor.emf.repository.clientkit.server.ReadinessProbe;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import org.junit.After;
import org.junit.Test;

/**
 * {@link LocalServerReaper#reconcile()} must still reconcile when a launch is marked <em>starting</em>.
 *
 * <h2>The one-line fix this pins</h2>
 * The guard at the top of {@code reconcile()} reads {@code LocalServer.isRunning()}. It used to read
 * {@code LocalServer.isBusy()}, which is "running <em>or</em> mid-launch" — and
 * {@code StartLocalServerHandler.startLocalServer} marks the launch <b>before</b> scheduling the job that calls
 * reconcile. So under the old guard the interactive Start skipped its own reconcile and would spawn a second
 * server alongside an orphan, which is the exact thing the reconcile exists to prevent. Three lines, no test,
 * and an argument in a comment; this is the test.
 *
 * <h2>Why the observable is a deleted file</h2>
 * The two guards differ in exactly one visible way: whether reconcile reads the run-record at all. So this test
 * plants a record that can only be graded {@link com.humanfactor.emf.repository.clientkit.server.OrphanPolicy
 * .Action#STALE} and asserts the record is gone afterwards. Under {@code isBusy()} reconcile returns before
 * {@code registry().read()} and the file survives — a clean falsification, confirmed by reverting the guard.
 *
 * <h2>Why STALE is proven and not merely expected</h2>
 * The other two verdicts are dangerous here: REAP calls {@code ProcessHandle.destroy()} on the recorded pid, and
 * the pid this test records is <b>this JVM's own</b>. Both are reached only through
 * {@code LocalServerReaper.identityConfirmed}, which is a two-term disjunction, so both terms are asserted false
 * immediately before the call rather than assumed: the command line of this process does not name the server main
 * class, and nothing answers {@code /readyz} at the recorded base URI (a loopback port bound and closed to get a
 * number nothing is listening on). The record is also marked {@code persistent}, so even an impossible identity
 * confirmation lands on ADOPT — a failed test — rather than on the branch that kills the test runner.
 *
 * <h2>Why this lives in a fragment</h2>
 * {@code LocalServer}, {@code LocalServerReaper} and {@code markStarting()} are package-private in
 * {@code com.vellum.workbench.app}. See this bundle's pom for the four routes that are closed and why a
 * {@code Fragment-Host} is the one that needs no production change.
 */
public class ReconcileRunsWhileALaunchIsStartingTest {

    @After
    public void clearProcessWideState() {
        // LocalServer's state is static, and so is the record on disk. Both are restored whatever the verdict was.
        LocalServer.clearStarting();
        ChildProcessServerLauncher.registry().delete();
    }

    @Test
    public void a_marked_launch_does_not_stop_reconcile_from_clearing_a_stale_record() throws IOException {
        assertFalse("this workbench must not already own a running local server, or reconcile returns for "
                        + "the OTHER reason and this test would pass without exercising the guard",
                LocalServer.isRunning());

        URI nothingListening = closedLoopbackUri();
        LocalServerRegistry registry = ChildProcessServerLauncher.registry();
        LocalServerRecord stale = new LocalServerRecord(
                ProcessHandle.current().pid(),
                /* repositoryPort */ nothingListening.getPort(),
                /* adminPort */ nothingListening.getPort(),
                nothingListening,
                "a-token-no-launch-ever-issued",
                System.currentTimeMillis(),
                /* persistent */ true);

        // Both terms of identityConfirmed, asserted rather than assumed -- see the class javadoc.
        assertFalse("this JVM's command line must not name the server main class, or reconcile would confirm "
                        + "identity and ADOPT this very process",
                ProcessHandle.current().info().commandLine().orElse("")
                        .contains(ChildProcessServerLauncher.serverMainClass()));
        assertFalse("nothing may answer /readyz at " + nothingListening + ", or reconcile would confirm identity",
                ReadinessProbe.httpReadyz().isReady(nothingListening));

        registry.write(stale);
        assertTrue("the record must exist before reconcile, or the assertion below proves nothing",
                registry.read().isPresent());

        LocalServer.markStarting();
        new LocalServerReaper().reconcile();

        assertFalse("reconcile skipped the run-record while a launch was marked starting: the guard is reading "
                        + "isBusy() (running OR mid-launch) rather than isRunning(), so the interactive Start "
                        + "would spawn a second server alongside an orphan",
                registry.read().isPresent());
    }

    /** A loopback URI on a port that was bound and released, so a connect to it is refused rather than hanging. */
    private static URI closedLoopbackUri() throws IOException {
        int port;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = socket.getLocalPort();
        }
        return URI.create("http://127.0.0.1:" + port);
    }
}
