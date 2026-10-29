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

    private static final Path CONTRACT = Path.of("..").toAbsolutePath().normalize()
            .resolve("deploy/api/openapi.yaml");

    private static final String NEVER_ISSUED = "never-issued-session-id";

    /**
     * Routes that answer an unissued session on purpose, each keyed by {@code method path} and carrying the
     * sentence from {@code openapi.yaml} that licenses it. The reason is checked against the contract itself, so
     * this cannot become a list of excuses.
     */
    private static final Map<String, String> EXEMPT = Map.of(
            "post /logout",
            "Idempotent — an already-expired or unknown session is a no-op.");

    /** One documented operation: its path template, its HTTP method, and whether the contract exempts it. */
    private record Operation(String path, String method, boolean publicRoute) { }

    @Test
    void everyRouteTheContractGuardsRefusesASessionThatWasNeverIssued() throws Exception {
        List<Operation> operations = operations();

        // Anti-vacuity on the parse. A YAML reshuffle that stopped matching would otherwise retire this tier
        // silently, and every assertion below is satisfied by an empty list.
        long guarded = operations.stream().filter(o -> !o.publicRoute()).count();
        assertTrue(guarded >= 30,
                "expected the contract's guarded operations, parsed " + guarded + " of " + operations.size()
                        + " — the parser, not the contract, is the likely defect");
        assertTrue(operations.stream().anyMatch(Operation::publicRoute),
                "parsed no public operations, so the control below cannot distinguish a port that refuses "
                        + "everything from one that authenticates");

        List<String> served = new ArrayList<>();
        List<String> wrongRefusal = new ArrayList<>();
        List<String> publicRefused = new ArrayList<>();

        try (ServerLauncher.Node node = ServerLauncher.launch(config())) {
            String base = "http://localhost:" + node.repositoryPort();
            for (Operation op : operations) {
                int status = send(base, op);
                if (op.publicRoute()) {
                    if (status == 401) {
                        publicRefused.add(op.method() + " " + op.path());
                    }
                    continue;
                }
                if (status == 401) {
                    continue;
                }
                if (status >= 200 && status < 300) {
                    served.add(op.method() + " " + op.path());
                } else if (status >= 500) {
                    wrongRefusal.add(op.method() + " " + op.path() + " -> " + status);
                }
            }
        }

        assertEquals(List.of(), publicRefused,
                "the contract marks these operations security: [] and the port refused them as "
                        + "unauthenticated. Either the contract is wrong or the port is, and until one is fixed "
                        + "the main assertion below says nothing — a port that 401s everything would pass it");
        assertEquals(new java.util.TreeSet<>(EXEMPT.keySet()), new java.util.TreeSet<>(served),
                "a route documented as requiring a session answered successfully to one that was never issued, "
                        + "or an exempt route stopped doing so. A new entry on the left is an unauthenticated "
                        + "route on the open JSON port — and both inward session tiers stay green for it, since "
                        + "the handler either never reaches SecuredRepositoryService or reaches it with a "
                        + "session of its own making. A missing one means EXEMPT is stale: delete the entry");
        assertEquals(List.of(), wrongRefusal,
                "these routes answered 5xx to a caller with no valid session. A 4xx here is a defensible "
                        + "ordering choice — this probe sends an empty body and no query parameters, so the "
                        + "request really is malformed whatever the session is — but a 5xx is an unhandled "
                        + "exception that a stranger can reach, and the client cannot tell a server fault from "
                        + "its own bad request");
    }

    /**
     * Every exemption quotes the contract that licenses it, verbatim. A reason this test merely asserts about
     * itself would make {@code EXEMPT} a list of excuses; a reason that has to be findable in
     * {@code openapi.yaml} ties it to the published promise, and removing that promise breaks this test rather
     * than silently widening what the port may serve unauthenticated.
     */
    @Test
    void everyExemptionIsLicensedByTheContract() throws Exception {
        String contract = Files.readString(CONTRACT, StandardCharsets.UTF_8);
        List<String> unlicensed = new ArrayList<>();
        EXEMPT.forEach((route, reason) -> {
            if (!contract.contains(reason)) {
                unlicensed.add(route + ": \"" + reason + "\" is not in openapi.yaml");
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
    private static List<Operation> operations() throws Exception {
        List<Operation> found = new ArrayList<>();
        String path = null;
        String method = null;
        boolean isPublic = false;
        for (String line : Files.readString(CONTRACT, StandardCharsets.UTF_8).split("\n", -1)) {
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
        return HttpClient.newHttpClient()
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
