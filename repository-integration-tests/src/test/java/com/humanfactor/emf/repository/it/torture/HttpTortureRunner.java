package com.humanfactor.emf.repository.it.torture;

import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * The <b>HTTP substrate</b> runner (design note §"Option 1 — the substrate", Tier&nbsp;C): the <em>same</em>
 * {@link ClientActor}s and the <em>same</em> {@link LogicalScheduler} plan {@link TortureHarness} runs in-process, but
 * every checkout/commit/update now crosses a real loopback Jetty {@link RepositoryHttpServer} and its wire codecs via a
 * per-actor {@link RepositoryHttpClient}. Sessions, authentication, the request/response envelopes, and the SSE-less
 * sync path are all exercised — the layers Tier&nbsp;A ({@code RepositoryService} in the same JVM) skips entirely.
 *
 * <p><b>Ownership.</b> The server is necessarily secured (there is no unsecured {@code RepositoryHttpServer}), so a
 * single {@code torture} user logs in on every client and the seed model is shared <em>through</em> a client — that
 * makes the sharer the project's ACL owner, and because every actor is the same principal, every checkout/commit is
 * authorized uniformly.
 *
 * <p><b>Oracle.</b> The {@link ConvergenceOracle} reads the backing {@link RepositoryService} directly (it lives in this
 * JVM behind the {@link SecuredRepositoryService}), so convergence is asserted against the true server state without a
 * privileged wire read.
 *
 * <p><b>Determinism caveat.</b> Real socket I/O reintroduces genuine wall-clock non-determinism (connection setup,
 * async request completion), so unlike Tier&nbsp;A this tier is gated and best treated as a soak — the edit stream stays
 * a pure function of the seed, but timing is not.
 */
final class HttpTortureRunner {

    private static final String USER = "torture";
    private static final String PASSWORD = "pw";

    private HttpTortureRunner() {
    }

    static TortureHarness.Result run(ScenarioSpec spec) throws Exception {
        Path durabilityRoot = spec.crashProbability() > 0
                ? Files.createTempDirectory("vellum-torture-http-") : null;
        RepositoryService backing = new RepositoryService(new InMemoryPersistenceProvider());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser(USER, PASSWORD);
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured =
                new SecuredRepositoryService(backing, sessions, new AclAuthorizationStrategy());
        RepositoryHttpServer server = new RepositoryHttpServer(secured, sessions, 0).start();
        URI baseUri = URI.create("http://localhost:" + server.port());

        List<RepositoryHttpClient> clients = new ArrayList<>(spec.clients());
        try {
            for (int i = 0; i < spec.clients(); i++) {
                RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
                client.login(USER, PASSWORD);
                clients.add(client);
            }
            // Share through client 0 so that principal owns the project ACL; every actor is that same principal.
            TortureHarness.Bootstrap boot = TortureHarness.bootstrap(spec, durabilityRoot, backing,
                    p -> clients.get(0).share(TortureHarness.PROJECT_ID, p, TortureHarness.SEED_LOG),
                    i -> Backend.forHttp(clients.get(i)));
            return TortureHarness.runScheduled(spec, boot);
        } finally {
            for (RepositoryHttpClient client : clients) {
                try {
                    client.logout();
                } catch (RuntimeException ignored) {
                    // best-effort teardown — a failed logout must not mask the run's outcome
                }
            }
            server.stop();
            deleteRecursively(durabilityRoot);
        }
    }

    /** Best-effort recursive delete of a scenario's durability scratch tree (deepest paths first). */
    private static void deleteRecursively(Path root) throws IOException {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
    }
}
