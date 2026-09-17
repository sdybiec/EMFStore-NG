package com.humanfactor.emf.repository.it.torture;

import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.SessionScopedRepository;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.EmbeddedServerPolicy;
import com.humanfactor.emf.repository.transport.EndpointResolver;
import com.humanfactor.emf.repository.transport.hessian.client.VellumHessianClient;
import com.humanfactor.emf.repository.transport.hessian.server.JettyHessianServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * The <b>Hessian substrate</b> runner (Tier&nbsp;H): the same {@link ClientActor}s and the same
 * {@link LogicalScheduler} plan as Tier&nbsp;A and Tier&nbsp;C, with every checkout, commit, change fetch and
 * crash recovery crossing a real loopback {@link JettyHessianServer} and the <b>binary</b> codec.
 *
 * <h2>Why a third substrate rather than trusting the second</h2>
 * Tier C proves the scenario converges across a wire. It proves nothing about <em>this</em> wire, because the two
 * transports do not share a codec: the JSON path uses the wire codecs, and the Hessian path marshals the same
 * {@code ChangePackage}s, {@code Snapshot}s and {@code Version}s through hand-rolled record and enum serializers
 * behind a type allowlist. Everything previously established about those serializers was established one call at
 * a time — a share, a commit, a head lookup — against fixtures a person wrote by hand.
 *
 * <p>What that leaves untested is the shape a scenario generates and a fixture does not: an operation stream long
 * enough to include every {@code OpKind}, change packages carrying rebased operations against a moved base,
 * snapshots fetched at a version rather than at head, and the whole of it repeated across seeds. The
 * {@link ConvergenceOracle} then asks the question a round-trip assertion cannot — <b>not "did this value survive
 * the wire" but "do all these clients and the server agree about the model afterwards"</b> — which is the only
 * question that can catch a codec that is lossy rather than broken.
 *
 * <h2>Two differences from Tier C, both forced</h2>
 * <b>Login is in process.</b> This binding deliberately cannot log in — {@code login} carries the throttle, the
 * lockout and the password-hashing cost, and lives on the JSON port — so rather than boot a second server whose
 * only job is to mint a credential, the sessions come straight from the {@link SessionManager} the guarded
 * service is holding. Authentication is not part of the scenario loop; every call the actors make still presents
 * that session on the wire and is authorized on the server exactly as a real client's would be.
 *
 * <p><b>The seed is shared over the management route.</b> {@code share} is not on the sync interface, so client 0
 * shares through {@code projects()} — which also makes that principal the project's ACL owner. Every actor is the
 * same principal, so every subsequent call is authorized uniformly, as in Tier C.
 *
 * <p><b>Oracle.</b> The {@link ConvergenceOracle} reads the backing {@link RepositoryService} directly — it is in
 * this JVM behind the {@link SecuredRepositoryService} — so convergence is asserted against true server state
 * rather than through a privileged read over the wire being tested.
 *
 * <p><b>Determinism caveat.</b> As in Tier C, the edit stream stays a pure function of the seed but real socket
 * I/O is not wall-clock deterministic, so the scaled runs are gated by {@code -Dvellum.torture=true}.
 *
 * <h2>Why this one counts its own traffic</h2>
 * A substrate runner is a seam, and a seam can be pointed somewhere else. Swap {@code Backend.forHessian} for
 * {@code Backend.forService} and every case in this tier still passes — an in-process run converges perfectly —
 * while the transport under test is no longer in the picture at all. Nothing about a green would say so, which
 * is the §2.3 shape this repository keeps finding in other people's code.
 *
 * <p>So the run reports how many requests the port actually served, counted by decorating the
 * {@link EndpointResolver} the servlets consult once per request. It is the positive control §2.2 asks for: the
 * convergence result means something only alongside evidence that the traffic crossed the wire it is a claim
 * about.
 */
final class HessianTortureRunner {

    private static final String USER = "torture";
    private static final String PASSWORD = "pw";

    private HessianTortureRunner() {
    }

    /**
     * A scenario's outcome together with the number of requests the Hessian port served producing it — the
     * positive control that distinguishes "converged over the binary wire" from "converged".
     */
    record Run(TortureHarness.Result result, int portCalls) { }

    static Run run(ScenarioSpec spec) throws Exception {
        Path durabilityRoot = spec.crashProbability() > 0
                ? Files.createTempDirectory("vellum-torture-hessian-") : null;
        RepositoryService backing = new RepositoryService(new InMemoryPersistenceProvider());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser(USER, PASSWORD);
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured =
                new SecuredRepositoryService(backing, sessions, new AclAuthorizationStrategy());

        // The guarded resolver, not a fixed endpoint: this is the composition a launched node's Hessian port
        // uses, so the actors authenticate and authorize on every call the way a deployment's clients do.
        // Decorated with a counter because both servlets resolve exactly once per request, which makes this the
        // cheapest honest answer to "did any of this actually cross the port?".
        AtomicInteger portCalls = new AtomicInteger();
        EndpointResolver guarded = SessionScopedRepository.resolver(secured);
        EndpointResolver counting = credential -> {
            portCalls.incrementAndGet();
            return guarded.resolve(credential);
        };
        JettyHessianServer server = new JettyHessianServer(counting, EmbeddedServerPolicy.none(), 0).start();
        URI baseUri = URI.create("http://localhost:" + server.port());

        List<VellumHessianClient> clients = new ArrayList<>(spec.clients());
        try {
            for (int i = 0; i < spec.clients(); i++) {
                clients.add(new VellumHessianClient(baseUri)
                        .useSession(sessions.login(new Credentials(USER, PASSWORD)).id().value()));
            }
            // One session per actor rather than one shared across them: a client is a client, and a shared
            // session would hide anything the server keys on the session rather than on the principal.
            TortureHarness.Bootstrap boot = TortureHarness.bootstrap(spec, durabilityRoot, backing,
                    p -> clients.get(0).projects()
                            .share(TortureHarness.PROJECT_ID, p, TortureHarness.SEED_LOG, null, null, null).id(),
                    i -> Backend.forHessian(clients.get(i)));
            return new Run(TortureHarness.runScheduled(spec, boot), portCalls.get());
        } finally {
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
