package com.humanfactor.emf.repository.clientkit.server;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless coverage of {@link LocalServerController} (drill-down {@code vellum-rcp-local-server-and-acl.md},
 * Part A): the launch → readiness → running path, the readiness-timeout → failed path, stop, and state events —
 * all with fake seams and a no-op sleeper, so no process or wall-clock wait is involved.
 */
class LocalServerControllerTest {

    private static final URI BASE = URI.create("https://localhost:8443");

    private static LocalServerConfig config(int attempts) {
        return new LocalServerConfig("local", attempts, Duration.ZERO);
    }

    /** A launcher that hands back a controllable, counting handle. */
    private static final class FakeHandle implements ServerHandle {
        boolean alive = true;
        int stops;

        @Override public URI baseUri() { return BASE; }
        @Override public boolean isAlive() { return alive; }
        @Override public void stop() { stops++; alive = false; }
    }

    @Test
    void startBecomesRunningOnceReady() {
        FakeHandle handle = new FakeHandle();
        int[] probes = {0};
        LocalServerController controller = new LocalServerController(
                cfg -> handle,
                uri -> ++probes[0] >= 3,        // ready on the third poll
                millis -> { /* no wait */ });

        List<ServerState> transitions = new ArrayList<>();
        controller.addListener((from, to) -> transitions.add(to));

        boolean started = controller.start(config(5));

        assertTrue(started);
        assertEquals(ServerState.RUNNING, controller.state());
        assertEquals(List.of(ServerState.STARTING, ServerState.RUNNING), transitions);
        assertEquals(3, probes[0], "polled until ready");
        assertTrue(controller.serverInfo().isPresent());
        assertEquals("localhost", controller.serverInfo().orElseThrow().host());
        assertEquals(8443, controller.serverInfo().orElseThrow().port());
    }

    @Test
    void readinessTimeoutFailsAndStopsHandle() {
        FakeHandle handle = new FakeHandle();
        LocalServerController controller = new LocalServerController(
                cfg -> handle,
                uri -> false,                    // never ready
                millis -> { });

        List<ServerState> transitions = new ArrayList<>();
        controller.addListener((from, to) -> transitions.add(to));

        boolean started = controller.start(config(3));

        assertFalse(started);
        assertEquals(ServerState.FAILED, controller.state());
        assertEquals(List.of(ServerState.STARTING, ServerState.FAILED), transitions);
        assertEquals(1, handle.stops, "failed launch cleans up the handle");
        assertTrue(controller.serverInfo().isEmpty());
    }

    @Test
    void launchFailureTransitionsToFailedAndThrows() {
        LocalServerController controller = new LocalServerController(
                cfg -> { throw new IllegalStateException("port in use"); },
                uri -> true,
                millis -> { });

        assertThrows(LocalServerException.class, () -> controller.start(config(3)));
        assertEquals(ServerState.FAILED, controller.state());
    }

    @Test
    void stopShutsDownAndClearsServerInfo() {
        FakeHandle handle = new FakeHandle();
        LocalServerController controller = new LocalServerController(
                cfg -> handle, uri -> true, millis -> { });
        controller.start(config(1));
        assertEquals(ServerState.RUNNING, controller.state());

        controller.stop();

        assertEquals(ServerState.STOPPED, controller.state());
        assertEquals(1, handle.stops);
        assertTrue(controller.serverInfo().isEmpty());
    }

    @Test
    void stopWhenAlreadyStoppedIsNoOp() {
        LocalServerController controller = new LocalServerController(
                cfg -> new FakeHandle(), uri -> true, millis -> { });
        List<ServerState> transitions = new ArrayList<>();
        controller.addListener((from, to) -> transitions.add(to));

        controller.stop();

        assertEquals(ServerState.STOPPED, controller.state());
        assertTrue(transitions.isEmpty(), "no transition fired");
    }

    @Test
    void startWhileActiveIsRejected() {
        LocalServerController controller = new LocalServerController(
                cfg -> new FakeHandle(), uri -> true, millis -> { });
        controller.start(config(1));
        assertThrows(IllegalStateException.class, () -> controller.start(config(1)));
    }

    @Test
    void adoptEntersRunningWithoutLaunchingOrProbingAndStopTearsDown() {
        int[] probes = {0};
        LocalServerController controller = new LocalServerController(
                cfg -> { throw new AssertionError("adopt must not launch"); },
                uri -> { probes[0]++; return true; },
                millis -> { });
        List<ServerState> transitions = new ArrayList<>();
        controller.addListener((from, to) -> transitions.add(to));

        FakeHandle handle = new FakeHandle();
        var info = new com.humanfactor.emf.repository.client.workspace.ServerInfo(
                "local", "localhost", 52731, com.humanfactor.emf.repository.client.workspace.Protocol.HTTPS, null);
        controller.adopt(handle, info);

        assertEquals(ServerState.RUNNING, controller.state());
        assertEquals(List.of(ServerState.RUNNING), transitions);
        assertEquals(0, probes[0], "adopt does not probe readiness");
        assertEquals(52731, controller.serverInfo().orElseThrow().port());

        controller.stop();
        assertEquals(1, handle.stops, "stop tears the adopted server down through its handle");
        assertEquals(ServerState.STOPPED, controller.state());
    }

    @Test
    void adoptWhileActiveIsRejected() {
        LocalServerController controller = new LocalServerController(
                cfg -> new FakeHandle(), uri -> true, millis -> { });
        controller.start(config(1));
        var info = new com.humanfactor.emf.repository.client.workspace.ServerInfo(
                "local", "localhost", 1, com.humanfactor.emf.repository.client.workspace.Protocol.HTTPS, null);
        assertThrows(IllegalStateException.class, () -> controller.adopt(new FakeHandle(), info));
    }
}
