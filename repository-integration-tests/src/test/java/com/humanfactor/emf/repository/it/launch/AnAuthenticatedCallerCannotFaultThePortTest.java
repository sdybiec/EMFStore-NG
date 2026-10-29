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
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>A logged-in client that omits a field gets a 4xx, never a fault.</b>
 *
 * <h2>The half the unauthenticated sweep could not reach</h2>
 *
 * {@code EveryDocumentedRouteRefusesAnUnissuedSessionTest} drives every documented route with a session that
 * was never issued and forbids 5xx. It found three routes faulting and they were fixed by moving
 * {@code sessions.resolve(sid)} ahead of a base64 decode — <b>which fixed only the unauthenticated case</b>.
 * Once a real session resolves, the decode is reached exactly as before, so the same three routes still answered
 * 500 to the obvious client mistake of leaving a field out. The commit that fixed the first half reported the
 * second as a decision to raise; it was not a decision, it was the same defect on the other side of the gate,
 * and the only reason that was found is that the measurement proposed in that entry was actually run.
 *
 * <h2>Two controls, both learned by getting this wrong first</h2>
 *
 * <b>The sweep must not log itself out.</b> {@code POST /logout} is the third operation in the contract and
 * answers 200, so a probe that walks the document in order authenticates, immediately invalidates its own
 * session, and then measures an <em>unauthenticated</em> sweep under a valid-session label. That happened: the
 * first run reported zero faults, with 25 of its routes answering 401, and 401s under a live session are the
 * tell. {@code /logout} and {@code /login} are therefore skipped, and
 * {@link #theSessionOutlivesTheSweep()} fails if the session is dead at the end — so a future reordering
 * cannot quietly restore the mistake.
 *
 * <p><b>And almost nothing may answer 401.</b> Without that, every way of losing the session — the logout
 * above, a typo in the header name, a node that rejects the login — produces a green run that tested nothing.
 *
 * <p>The first version of this control counted responses that were <em>not</em> 401 and required at least 20,
 * justified as "measured at 42, so the bar sits far below it". <b>It did not fire when the logout was
 * reinstated.</b> The broken run scores 22 on that metric — 4 successes plus 18 route-level 400s, and those 400s
 * come from argument validation that happens whatever the session is, so they mask the collapse the control
 * exists to see. A floor placed below the failure mode's own value cannot distinguish the two states, and "far
 * below the healthy value" was the wrong thing to check it against.
 *
 * <p>Inverted, it is sharp: under a live session <b>zero</b> routes answer 401, and under the broken one 25 of
 * 46 do. The bound is two, which is slack for a future route that legitimately refuses this session without
 * being a lost-session symptom.
 *
 * <h2>Why the repository port only, which is a finding rather than a gap</h2>
 *
 * The admin contract is deliberately <b>not</b> swept with a valid session. Its routes include
 * {@code /admin/node/drain}, {@code /admin/node/tls-reload} and the whole {@code /admin/users} family, so an
 * operator-session sweep is a destructive act on the node under test — it drains the server mid-run and the
 * suite hangs, which is exactly what the first attempt did. The unauthenticated sweep is safe on both ports
 * precisely because everything is refused; this one is not, and that asymmetry is a property of an operator API
 * rather than something to work around. An authenticated admin probe needs per-route judgement about what it is
 * allowed to call, which is a different piece of work.
 */
class AnAuthenticatedCallerCannotFaultThePortTest {

    private static final Path CONTRACT = Path.of("..").toAbsolutePath().normalize()
            .resolve("deploy/api/openapi.yaml");

    /** Walked in document order, so the session-destroying operations have to be named rather than hoped about. */
    private static final List<String> SKIP = List.of("/login", "/logout");

    @Test
    void noDocumentedRouteFaultsOnAnEmptyBody() throws Exception {
        List<String> faulted = new ArrayList<>();
        int unauthorized = 0;
        int seen = 0;

        try (ServerLauncher.Node node = ServerLauncher.launch(config())) {
            String base = "http://localhost:" + node.repositoryPort();
            String session = login(base);

            for (Operation op : operations()) {
                if (SKIP.contains(op.path())) {
                    continue;
                }
                seen++;
                int status = send(base, session, op);
                if (status >= 500) {
                    faulted.add(op.method() + " " + op.path() + " -> " + status);
                } else if (status == 401) {
                    unauthorized++;
                }
            }

            assertTrue(seen >= 30,
                    "expected the contract's operations, drove " + seen + " — the parser, not the port, is the "
                            + "likely defect");
            assertTrue(unauthorized <= 2,
                    unauthorized + " of " + seen + " routes answered 401 under a live session, so this run "
                            + "measured an unauthenticated sweep wearing a valid-session label. The session was "
                            + "lost somewhere — the first version of this test logged itself out on /logout and "
                            + "reported a clean result. A healthy run scores zero");
        }

        assertEquals(List.of(), faulted,
                "these routes answered 5xx to a logged-in client that left a field out. A 4xx is the right "
                        + "answer to a malformed request — the port's own error mapper renders "
                        + "IllegalArgumentException as 400 — and a 5xx tells that client its own mistake was a "
                        + "server fault");
    }

    /**
     * The session is still usable after the sweep. This is the control for the control: the floor above catches
     * a session lost early, and this catches one lost late, where most routes have already been driven and the
     * floor is satisfied.
     */
    @Test
    void theSessionOutlivesTheSweep() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(config())) {
            String base = "http://localhost:" + node.repositoryPort();
            String session = login(base);

            for (Operation op : operations()) {
                if (!SKIP.contains(op.path())) {
                    send(base, session, op);
                }
            }

            HttpResponse<String> after = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create(base + "/projects"))
                            .header("X-Session-Id", session).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, after.statusCode(),
                    "the session did not survive the sweep, so the other test's readings are about an "
                            + "unauthenticated caller from whatever point it died onwards. Something in the "
                            + "contract now ends a session and is not in SKIP");
        }
    }

    // ---- the contract ----------------------------------------------------------------------------------------

    private record Operation(String path, String method) { }

    private static final Pattern PATH = Pattern.compile("^ {2}(/\\S*):\\s*$");
    private static final Pattern METHOD = Pattern.compile("^ {4}(get|post|put|delete|patch):\\s*$");

    private static List<Operation> operations() throws Exception {
        List<Operation> found = new ArrayList<>();
        String path = null;
        for (String line : Files.readString(CONTRACT, StandardCharsets.UTF_8).split("\n", -1)) {
            Matcher p = PATH.matcher(line);
            Matcher m = METHOD.matcher(line);
            if (p.matches()) {
                path = p.group(1);
            } else if (m.matches() && path != null) {
                found.add(new Operation(path, m.group(1)));
            }
        }
        return found;
    }

    // ---- driving it ------------------------------------------------------------------------------------------

    private static String login(String base) throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(base + "/login"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"username\":\"admin\",\"password\":\"secret\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, response.statusCode(), "the probe could not log in: " + response.body());
        Matcher id = Pattern.compile("\"sessionId\"\\s*:\\s*\"([^\"]+)\"").matcher(response.body());
        assertTrue(id.find(), "no sessionId in the login response: " + response.body());
        return id.group(1);
    }

    private static int send(String base, String session, Operation op) throws Exception {
        HttpRequest.BodyPublisher body = op.method().equals("get") || op.method().equals("delete")
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString("{}");
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + concrete(op.path())))
                .timeout(Duration.ofSeconds(5)) // bounds a route that never responds, which is not the same
                .header("X-Session-Id", session)
                .header("Content-Type", "application/json")
                .method(op.method().toUpperCase(java.util.Locale.ROOT), body)
                .build();
        // The body is deliberately not read. This originally used `ofString` with a three-second request
        // timeout and a comment claiming that handled the SSE routes; **it does not**, and the admin-port
        // version of this sweep had to be killed twice before the reason was clear. `HttpRequest.timeout`
        // bounds time-to-RESPONSE, not body completion: an event stream sends its headers at once, so the
        // response has "arrived" and the timeout stops applying while the body never ends. This test passed
        // only because /projects/{id}/events refuses a header-authenticated caller before streaming -- a
        // latent hang one routing change away, not a handled case. `ofPublisher` completes as soon as the
        // headers do and leaves the body to a subscriber that never arrives.
        return HttpClient.newHttpClient()
                .sendAsync(request, HttpResponse.BodyHandlers.ofPublisher())
                .get(10, java.util.concurrent.TimeUnit.SECONDS)
                .statusCode();
    }

    private static String concrete(String template) {
        return template.replaceAll("\\{[^}]+}", "x");
    }

    private static ServerLauncher.Config config() {
        return ServerLauncher.Config.fromEnvironment(new LinkedHashMap<>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0",
                "VELLUM_USERS", "admin:secret",
                "VELLUM_OPERATORS", "admin")));
    }
}
