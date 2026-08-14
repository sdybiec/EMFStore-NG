package com.humanfactor.emf.repository.it.presence;

import static org.junit.jupiter.api.Assertions.assertThrows;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceChannel;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceRegistry;
import com.humanfactor.emf.repository.clientkit.realtime.WebSocketPresenceTransport;
import com.humanfactor.emf.repository.config.ConfigSource;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

/**
 * Pins the presence wiring in {@link ServerLauncher} — the "make it real" proof that a node launched through the
 * <em>actual launcher</em> (the same path {@code ServerLauncher.main} and the workbench's Local Vellum child use)
 * serves the presence WebSocket, READ-gated by the real login/session/ACL, when opted in. Mirrors
 * {@code LauncherLiveSseAutoUpdateTest} for the version-event SSE.
 */
class PresenceLauncherTest {

    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final LogMessage LOG = new LogMessage("admin", Instant.ofEpochSecond(1_700), "init");

    @Test
    void twoAuthorizedUsersSeeEachOverTheLauncher() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(presenceNode(true, "admin:admin,bob:bob"))) {
            RepositoryHttpClient admin = login(node, "admin", "admin");
            share(admin);
            admin.grantRole("P", "bob", Role.READER); // bob now holds READ, so the real authorizer admits him
            RepositoryHttpClient bob = login(node, "bob", "bob");

            PresenceRegistry adminView = new PresenceRegistry();
            PresenceRegistry bobView = new PresenceRegistry();
            try (PresenceChannel ac = new WebSocketPresenceTransport(admin).open("P", p -> adminView.replace("P", p));
                    PresenceChannel bc = new WebSocketPresenceTransport(bob).open("P", p -> bobView.replace("P", p))) {
                ac.announce(ModelElementId.fromString("na"));
                bc.announce(ModelElementId.fromString("nb"));

                await(() -> users(adminView).equals(List.of("admin", "bob")));
                await(() -> users(bobView).equals(List.of("admin", "bob")));
            }
        }
    }

    @Test
    void aUserWithoutReadIsDeniedOverTheLauncher() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(presenceNode(true, "admin:admin,carol:carol"))) {
            RepositoryHttpClient admin = login(node, "admin", "admin");
            share(admin); // carol gets no grant on P

            RepositoryHttpClient carol = login(node, "carol", "carol");
            WebSocketPresenceTransport transport = new WebSocketPresenceTransport(carol);
            // The real RepositoryPresenceAuthorizer denies the handshake (403) — the channel cannot open.
            assertThrows(RuntimeException.class, () -> transport.open("P", peers -> { }));
        }
    }

    @Test
    void presenceIsAbsentWhenDisabled() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(presenceNode(false, "admin:admin"))) {
            RepositoryHttpClient admin = login(node, "admin", "admin");
            share(admin);
            WebSocketPresenceTransport transport = new WebSocketPresenceTransport(admin);
            // With presence off the /presence endpoint is not mounted, so the handshake cannot complete.
            assertThrows(RuntimeException.class, () -> transport.open("P", peers -> { }));
        }
    }

    // ---- helpers ----

    /** A standalone in-memory node on the jetty provider (presence is WebSocket, so jetty-only), presence on/off. */
    private static ServerLauncher.Config presenceNode(boolean presenceEnabled, String users) {
        com.humanfactor.emf.repository.config.Config cfg = com.humanfactor.emf.repository.config.Config.of(
                ConfigSource.map(Map.of(
                        "vellum.repository.port", "0",
                        "vellum.admin.port", "0",
                        "vellum.http.provider", "jetty",
                        "vellum.users", users,
                        "vellum.presence.enabled", Boolean.toString(presenceEnabled))));
        return ServerLauncher.Config.from(cfg);
    }

    private static RepositoryHttpClient login(ServerLauncher.Node node, String user, String pass) {
        RepositoryHttpClient client = new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
        client.login(user, pass);
        return client;
    }

    private static void share(RepositoryHttpClient client) {
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(X, "Thing"));
        client.share("P", initial, LOG);
    }

    private static List<String> users(PresenceRegistry view) {
        return view.presentIn("P").stream().map(Presence::username).toList();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("condition not met within the timeout");
    }
}
