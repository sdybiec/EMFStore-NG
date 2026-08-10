package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.clientkit.server.LocalServerConfig;
import com.humanfactor.emf.repository.clientkit.server.LocalServerController;
import com.humanfactor.emf.repository.clientkit.server.ReadinessProbe;
import com.humanfactor.emf.repository.clientkit.server.ServerHandle;
import com.humanfactor.emf.repository.clientkit.server.ServerState;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Drives the M3 {@link LocalServerController} against a real, in-process {@link ServerLauncher} node — the
 * dev/test binding of the local-server seam (the shipped product spawns a child JVM instead). Proves the
 * controller launches a Local Vellum, polls the real {@code /readyz} to RUNNING, exposes a connectable
 * {@link ServerInfo}, and stops it.
 */
class LocalServerControllerOverLauncherTest {

    @Test
    void controllerBringsUpAndStopsARealNode() {
        LocalServerController controller = new LocalServerController(
                config -> launchInProcess(), ReadinessProbe.httpReadyz());

        boolean started = controller.start(new LocalServerConfig("local", 40, Duration.ofMillis(100)));

        assertTrue(started, "the controller polled /readyz until the node was ready");
        assertEquals(ServerState.RUNNING, controller.state());
        ServerInfo info = controller.serverInfo().orElseThrow();
        assertEquals("local", info.id());
        assertTrue(info.port() > 0);

        controller.stop();
        assertEquals(ServerState.STOPPED, controller.state());
    }

    /** In-process launcher binding: a {@link ServerLauncher.Node} exposed through the {@link ServerHandle} seam. */
    private static ServerHandle launchInProcess() {
        ServerLauncher.Node node = ServerLauncher.launch(standalone());
        URI base = URI.create("http://localhost:" + node.repositoryPort());
        return new ServerHandle() {
            @Override public URI baseUri() {
                return base;
            }

            @Override public boolean isAlive() {
                return true;
            }

            @Override public void stop() {
                node.close();
            }
        };
    }

    private static ServerLauncher.Config standalone() {
        return new ServerLauncher.Config(0, 0, -1, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(),
                null, null, 5, 4, null, null, null, null, null, null, 10, null);
    }
}
