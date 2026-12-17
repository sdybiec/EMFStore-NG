package com.humanfactor.emf.repository.it.launch;

import com.humanfactor.emf.repository.launch.ServerLauncher;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Every route the published contract says needs a session refuses one that was never issued.</b>
 *
 * <h2>The third front end, and the first one a stranger can reach</h2>
 *
 * Two tiers already ask this inward. {@code SessionScopedRepositoryCarriesEveryEndpointCallTest} asks whether
 * the Hessian adapter's overrides carry their session to the gate; {@code EveryGuardedCallResolvesItsSessionTest}
 * asks whether the gate resolves the session it is handed. Neither says anything about the <b>JSON port</b>,
 * which has its own handlers, reads the session from an {@code X-Session-Id} header rather than being
 * constructed around one, and is the surface a browser and {@code curl} actually hit.
 *
 * <p>A handler that forgets to read that header, or reads it and passes a session it invented, is an
 * unauthenticated route on the open port. Both inward tiers stay green: the gate is never reached, or is
 * reached with something it can resolve.
 *
 * <h2>Why the contract is the route list</h2>
 *
 * The routes are not reflectively enumerable the way an interface's methods are — they are {@code switch} arms
 * over path segments. So the set comes from {@code deploy/api/openapi.yaml}, which
 * {@code OpenApiCoverageTest} already holds to parity with the dispatch table in both directions: every
 * dispatched route is in the contract and every contract route is served. That makes the contract a complete
 * route list by transitivity rather than by assumption, and it is also the <em>right</em> list — it is what an
 * outside client is generated from, so a route documented as needing auth and not enforcing it is a promise
 * broken to exactly the reader who cannot check it.
 *
 * <p>Which routes need a session is derived the same way: the document declares {@code security} globally and
 * marks the public operations {@code security: []}. Nothing here is hand-listed, so a new route arrives
 * covered, and a route that becomes public has to say so in the contract first.
 *
 * <h2>The one route that answers an unknown session on purpose</h2>
 *
 * The first run of this test reported {@code post /logout -> 200} and it is <b>not</b> a defect. The derivation
 * above conflates two things: an operation outside {@code security: []} needs a session <em>header</em>, which
 * is not the same as rejecting a session id it cannot resolve. {@code /logout} is documented as doing exactly
 * that — *"Idempotent — an already-expired or unknown session is a no-op"* — and a 401 there would also leak
 * which session ids exist.
 *
 * <p>So it is exempt, by the pinned-list discipline this suite uses elsewhere rather than by a filter: set
 * equality in both directions, so a <em>new</em> unauthenticated route fails the build and {@code /logout}
 * starting to refuse also fails, forcing the entry out. And the justification is not prose this test asserts
 * about itself — {@link #everyExemptionIsLicensedByTheContract()} requires each reason to appear <b>verbatim in
 * {@code openapi.yaml}</b>. An exemption is therefore only as durable as the sentence in the published contract
 * that licenses it; delete that sentence and this test fails until someone decides which of the two was right.
 *
 * <h2>The controls, because "everything 401s" would pass trivially</h2>
 *
 * The public operations must <b>not</b> answer 401 — without that, a port that refused every request including
 * {@code /login} would satisfy the main assertion perfectly, and so would a node that failed to boot.
 *
 * <h2>Why the third assertion is about 5xx and not about 401</h2>
 *
 * It was written as "every guarded route must answer exactly 401" and <b>that was too strong</b>. The first run
 * reported twenty routes at 400: this probe sends an empty body and no query parameters, so those requests are
 * genuinely malformed whatever session accompanies them, and answering 400 is a defensible ordering choice
 * rather than a defect. Keeping the assertion would have meant either twenty exemptions or a demand that every
 * handler authenticate before it parses — a real position, but a behaviour change across twenty routes, which
 * is a decision to raise and not a test to assert.
 *
 * <p>What survives is the part no reading makes defensible: <b>three routes answered 500</b> —
 * {@code POST /metamodels}, {@code POST /projects/{id}/metamodelContent},
 * {@code POST /projects/{id}/importHistory}. Each decoded base64 from a missing body field <em>as an argument
 * to the very call that would have resolved the session</em>, so Java evaluated the decode first and
 * {@code Base64.decode(null)} threw NPE out to the error mapper. A caller with no session at all could make the
 * server throw. The fix is one {@code sessions.resolve(sid)} ahead of each decode — the line
 * {@code /stream-tickets} already uses for the same reason — and this assertion is what keeps it there.
 */
class EveryDocumentedRouteRefusesAnUnissuedSessionTest {

    private static final Path REPO = Path.of("..").toAbsolutePath().normalize();

    /** One port, the contract that describes it, and the floor its guarded-operation count must clear. */
    private record Port(String label, Path contract, int minimumGuarded) { }

    private static final Port REPOSITORY_PORT =
            new Port("repository", REPO.resolve("deploy/api/openapi.yaml"), 30);
    private static final Port ADMIN_PORT =
            new Port("admin", REPO.resolve("deploy/api/admin-openapi.yaml"), 25);

    private static final String NEVER_ISSUED = "never-issued-session-id";

    /**
     * Routes that answer an unissued session on purpose, each keyed by {@code method path} and carrying the
     * sentence from {@code openapi.yaml} that licenses it. The reason is checked against the contract itself, so
     * this cannot become a list of excuses.
     */
    private static final Map<String, String> EXEMPT = Map.of(
            "repository post /logout",
            "Idempotent — an already-expired or unknown session is a no-op.");

    /** One documented operation: its path template, its HTTP method, and whether the contract exempts it. */
    private record Operation(String path, String method, boolean publicRoute) { }

    /**
     * <b>Both ports, one launched node.</b> The admin port is the operator surface — drain, TLS reload, tenant
     * lifecycle, user administration — so an unauthenticated route there is strictly worse than one on the
     * repository port, and it has its own handlers, its own dispatch table and its own contract. Running the two
     * together is not thoroughness for its own sake: the earlier CORS work found that
     * {@code vellum.allowed-origins} reached only one of these two ports, and the reason it went unnoticed for
     * so long is that every check in this area looked at one port.
     */
    @Test
    void everyRouteEitherContractGuardsRefusesASessionThatWasNeverIssued() throws Exception {
        List<String> served = new ArrayList<>();
        List<String> wrongRefusal = new ArrayList<>();
        List<String> publicRefused = new ArrayList<>();

        try (ServerLauncher.Node node = ServerLauncher.launch(config())) {
            drive(REPOSITORY_PORT, node.repositoryPort(), served, wrongRefusal, publicRefused);
            drive(ADMIN_PORT, node.adminPort(), served, wrongRefusal, publicRefused);
        }

        assertEquals(List.of(), publicRefused,
                "the contract marks these operations security: [] and the port refused them as "
                        + "unauthenticated. Either the contract is wrong or the port is, and until one is fixed "
                        + "the main assertion below says nothing — a port that 401s everything would pass it");
        assertEquals(new java.util.TreeSet<>(EXEMPT.keySet()), new java.util.TreeSet<>(served),
                "a route documented as requiring a session answered successfully to one that was never issued, "
                        + "or an exempt route stopped doing so. A new entry on the left is an unauthenticated "
                        + "route on an open port — and both inward session tiers stay green for it, since the "
                        + "handler either never reaches SecuredRepositoryService or reaches it with a session of "
                        + "its own making. A missing one means EXEMPT is stale: delete the entry");
        assertEquals(List.of(), wrongRefusal,
                "these routes answered 5xx to a caller with no valid session. A 4xx here is a defensible "
                        + "ordering choice — this probe sends an empty body and no query parameters, so the "
                        + "request really is malformed whatever the session is — but a 5xx is an unhandled "
                        + "exception that a stranger can reach, and the client cannot tell a server fault from "
                        + "its own bad request");
    }

    /** Drives every operation one contract documents against the port it describes. */
    private static void drive(Port port, int tcpPort, List<String> served, List<String> wrongRefusal,
            List<String> publicRefused) throws Exception {
        List<Operation> operations = operations(port.contract());

        // Anti-vacuity on the parse, per port. A YAML reshuffle that stopped matching would otherwise retire
        // this tier silently, and every assertion in the caller is satisfied by an empty list.
        long guarded = operations.stream().filter(o -> !o.publicRoute()).count();
        assertTrue(guarded >= port.minimumGuarded(),
                "expected the " + port.label() + " contract's guarded operations, parsed " + guarded + " of "
                        + operations.size() + " — the parser, not the contract, is the likely defect");
        assertTrue(operations.stream().anyMatch(Operation::publicRoute),
                "parsed no public operations from the " + port.label() + " contract, so the control cannot "
                        + "distinguish a port that refuses everything from one that authenticates");

        String base = "http://localhost:" + tcpPort;
        int refusedForTheSession = 0;
        for (Operation op : operations) {
            String name = port.label() + " " + op.method() + " " + op.path();
            int status;
            long started = System.nanoTime();
            try {
                status = send(base, op);
            } catch (java.io.IOException noAnswer) {
                // The run that added this saw one request on GitHub's runner get no answer for 30 s, the
                // server's idle timeout, and could not say which: the exception named only the JDK's HTTP/2
                // reader. The route is the first thing a diagnosis needs, so it goes in the message.
                throw new java.io.IOException(name + " got no answer after "
                        + (System.nanoTime() - started) / 1_000_000 + " ms", noAnswer);
            }
            // A 5xx is recorded whatever the route's security, and that ordering matters: this branch used to
            // sit inside the guarded arm, so a PUBLIC route faulting was not recorded at all. Both ports'
            // POST /login answered 500 to `{}` for exactly as long as that hole existed, which is the worst
            // version of this defect -- no credentials needed to reach it -- hidden by the check meant to find
            // it. A public route is the one a stranger reaches first, not the one to stop looking at.
            if (status >= 500) {
                wrongRefusal.add(name + " -> " + status);
            } else if (op.publicRoute()) {
                if (status == 401) {
                    publicRefused.add(name);
                }
            } else if (status >= 200 && status < 300) {
                served.add(name);
            } else if (status == 401) {
                refusedForTheSession++;
            }
        }

        // ...and the refusals have to be ABOUT the session. Every 4xx other than 401 is tolerated above, so a
        // port whose routes all 404 -- a wrong base URL, a renamed prefix, requests never reaching the dispatch
        // table at all -- would satisfy every assertion in the caller while testing nothing. Measured at 25
        // (repository) and 28 (admin); the floor is well under both, because the point is to catch a collapse,
        // not to pin a count that moves whenever a route is added.
        assertTrue(refusedForTheSession >= 20,
                "only " + refusedForTheSession + " of the " + port.label() + " contract's guarded routes "
                        + "answered 401. The rest refused for some other reason, so this run says little about "
                        + "the session check — the likely cause is requests not reaching the routes at all");
    }

    /**
     * Every exemption quotes the contract that licenses it, verbatim. A reason this test merely asserts about
     * itself would make {@code EXEMPT} a list of excuses; a reason that has to be findable in the published
     * document ties it to the promise, and removing that promise breaks this test rather than silently widening
     * what a port may serve unauthenticated.
     *
     * <p>The quote must be in <em>that route's own</em> contract, keyed by the port label the entry carries —
     * otherwise an admin exemption could be licensed by a sentence in the repository document, which is the
     * cross-port confusion this whole area has already produced once.
     */
    @Test
    void everyExemptionIsLicensedByItsOwnContract() throws Exception {
        Map<String, String> contracts = Map.of(
                REPOSITORY_PORT.label(), Files.readString(REPOSITORY_PORT.contract(), StandardCharsets.UTF_8),
                ADMIN_PORT.label(), Files.readString(ADMIN_PORT.contract(), StandardCharsets.UTF_8));
        List<String> unlicensed = new ArrayList<>();
        EXEMPT.forEach((route, reason) -> {
            String contract = contracts.get(route.substring(0, route.indexOf(' ')));
            if (contract == null || !contract.contains(reason)) {
                unlicensed.add(route + ": \"" + reason + "\" is not in that port's own contract");
            }
        });
        assertEquals(List.of(), unlicensed,
                "an exemption is only as good as the contract sentence that licenses it. Either the contract "
                        + "changed its mind about this route — in which case the port should refuse and the "
                        + "entry should go — or the reason here was never a quote");
    }

    // ---- the contract ----------------------------------------------------------------------------------------

    private static final Pattern PATH = Pattern.compile("^ {2}(/\\S*):\\s*$");
    private static final Pattern METHOD = Pattern.compile("^ {4}(get|post|put|delete|patch):\\s*$");
    private static final Pattern PUBLIC = Pattern.compile("^ {6}security:\\s*\\[\\s*]\\s*$");

    /**
     * Every operation in the document, in file order. {@code security: []} inside an operation marks it public;
     * the document's top-level {@code security} covers the rest, so absence means guarded.
     */
    private static List<Operation> operations(Path contract) throws Exception {
        List<Operation> found = new ArrayList<>();
        String path = null;
        String method = null;
        boolean isPublic = false;
        for (String line : Files.readString(contract, StandardCharsets.UTF_8).split("\n", -1)) {
            Matcher p = PATH.matcher(line);
            Matcher m = METHOD.matcher(line);
            if (p.matches()) {
                if (method != null) {
                    found.add(new Operation(path, method, isPublic));
                }
                path = p.group(1);
                method = null;
                isPublic = false;
            } else if (m.matches() && path != null) {
                if (method != null) {
                    found.add(new Operation(path, method, isPublic));
                }
                method = m.group(1);
                isPublic = false;
            } else if (method != null && PUBLIC.matcher(line).matches()) {
                isPublic = true;
            }
        }
        if (method != null) {
            found.add(new Operation(path, method, isPublic));
        }
        return found;
    }

    // ---- driving it ------------------------------------------------------------------------------------------

    /** The path template with every {@code {param}} filled in, so routing resolves and the session decides. */
    private static String concrete(String template) {
        return template.replaceAll("\\{[^}]+}", "x");
    }

    private static int send(String base, Operation op) throws Exception {
        HttpRequest.BodyPublisher body = op.method().equals("get") || op.method().equals("delete")
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString("{}");
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + concrete(op.path())))
                .header("X-Session-Id", NEVER_ISSUED)
                .header("Content-Type", "application/json")
                .method(op.method().toUpperCase(java.util.Locale.ROOT), body)
                .build();
        // HTTP/1.1, as every cleartext client Vellum ships uses (see CleartextHttpVersion in the Hessian transport).
        // The JDK's default offers an h2c upgrade on a connection's first request, and this probe opens a new
        // connection for every route, so every request took the upgrade: the one interaction CleartextHttpVersion
        // records as unreliable against this server. The v1.0.0 release run lost a request to it, unanswered
        // until the 30 s idle timeout, and 33 local runs did not reproduce it. This test's subject is the session
        // check on each route, not the transport, so it uses the transport the real clients use.
        return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
                .send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .statusCode();
    }

    private static ServerLauncher.Config config() {
        Map<String, String> env = new LinkedHashMap<>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0",
                "VELLUM_USERS", "admin:secret",
                "VELLUM_OPERATORS", "admin"));
        return ServerLauncher.Config.fromEnvironment(env);
    }
}
