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
 * <b>A logged-in operator cannot fault the admin port's reads.</b>
 *
 * <h2>Why this is a separate test from the repository port's, and not a wider one</h2>
 *
 * {@code AnAuthenticatedCallerCannotFaultThePortTest} sweeps every operation the repository contract documents
 * with a live session. The same sweep over the <b>admin</b> contract is a destructive act and the first attempt
 * proved it: {@code /admin/node/drain} drains the node under test, {@code /admin/node/tls-reload} reloads its
 * TLS, and the {@code /admin/users} family creates, disables and deletes accounts — including, with a wide
 * enough sweep, the one the probe authenticated as. The run hung and had to be killed. The unauthenticated
 * sweep is safe on both ports precisely because every call is refused before it does anything.
 *
 * <p>So this covers the <b>GET</b> operations only — 15 of the admin contract's 39 — and the restriction is
 * derived from the contract's own method choice rather than from a list of route names someone keeps up to
 * date. That matters here more than usual: this branch has had eight hand-maintained lists drift, and a list of
 * "admin routes that are safe to call" would be the most dangerous of them, because the cost of it going stale
 * is a test that drains a node.
 *
 * <p><b>What the restriction rests on, stated because it is an assumption and not a check.</b> GET being
 * non-mutating is an HTTP convention this server is expected to honour, not something this test can verify — a
 * GET that mutated would be a defect it cannot see. {@code /admin/backup} is the one that stretches the
 * convention: a backup read is expensive rather than destructive, and the per-request timeout below bounds it.
 *
 * <h2>What it asserts</h2>
 *
 * Every documented admin GET, driven as an authenticated operator, must answer something other than 5xx. The
 * reads are where an operator console lives — node status, jobs, tenants, quotas, ACL, config, users, audit —
 * and a 500 from one of them is a console that cannot show the thing an operator opened it to see.
 *
 * <p>The two controls are the ones the repository-port test had to learn. <b>Almost nothing may answer 401</b>,
 * because every way of losing the session produces a green run that tested nothing — and the inverted form is
 * used, since a floor on non-401 responses was measured to sit *below* the broken state's own value and could
 * not separate them. And <b>the session must outlive the sweep</b>, which catches a session lost late where
 * most routes have already been driven.
 */
class AnAuthenticatedOperatorCannotFaultTheAdminPortTest {

    private static final Path CONTRACT = Path.of("..").toAbsolutePath().normalize()
            .resolve("deploy/api/admin-openapi.yaml");

    @Test
    void noDocumentedAdminReadFaults() throws Exception {
        List<String> faulted = new ArrayList<>();
        int unauthorized = 0;
        int notConfigured = 0;
        int seen = 0;

        try (ServerLauncher.Node node = ServerLauncher.launch(config())) {
            String base = "http://localhost:" + node.adminPort();
            String session = login(base);

            Map<String, java.util.Set<String>> reads = readOperations();
            for (var read : reads.entrySet()) {
                String path = read.getKey();
                seen++;
                int status = get(base, session, path);
                // 501 is a DOCUMENTED response on this port -- components/responses/NotConfigured, named by 26
                // operations -- and means "this node is not configured for that", not a fault. Three reads
                // answer it here, because VELLUM_USERS gives an in-memory credential store with no tenant or
                // quota backing. So it is allowed exactly where the operation's own responses list it: an
                // UNDOCUMENTED 501 still fails, which a blanket exclusion would have waved through.
                if (status == 501 && read.getValue().contains("501")) {
                    notConfigured++;
                } else if (status >= 500) {
                    faulted.add("get " + path + " -> " + status);
                } else if (status == 401) {
                    unauthorized++;
                }
            }

            assertTrue(seen >= 12,
                    "expected the admin contract's GET operations, drove " + seen + " — the parser, not the "
                            + "port, is the likely defect");
            assertTrue(unauthorized <= 2,
                    unauthorized + " of " + seen + " admin reads answered 401 under a live operator session, "
                            + "so this run measured an unauthenticated sweep wearing an operator label");

            HttpResponse<String> after = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create(base + "/admin/node"))
                            .header("X-Session-Id", session).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, after.statusCode(),
                    "the operator session did not survive the sweep, so the readings above are about an "
                            + "unauthenticated caller from whatever point it died onwards");
        }

        assertEquals(List.of(), faulted,
                "these admin reads answered 5xx to a logged-in operator. Each is a page of the operator "
                        + "console that cannot render — and a 500 on a read is never the caller's fault, since "
                        + "a GET carries nothing for them to have got wrong");
    }

    // ---- the contract ----------------------------------------------------------------------------------------

    private static final Pattern PATH = Pattern.compile("^ {2}(/\\S*):\\s*$");
    private static final Pattern METHOD = Pattern.compile("^ {4}(get|post|put|delete|patch):\\s*$");

    private static final Pattern STATUS = Pattern.compile("^\\s+\"(\\d{3})\":");

    /**
     * Every path the admin contract documents a {@code get} for, with its template parameters filled in, mapped
     * to the status codes that operation declares. The codes are what licenses a 501 below, so they are read
     * from the document rather than assumed — an operation that answers 501 without documenting it is a defect
     * in one of the two and this test should not be the thing that hides it.
     */
    private static Map<String, java.util.Set<String>> readOperations() throws Exception {
        Map<String, java.util.Set<String>> found = new LinkedHashMap<>();
        String path = null;
        java.util.Set<String> codes = null;
        for (String line : Files.readString(CONTRACT, StandardCharsets.UTF_8).split("\n", -1)) {
            Matcher p = PATH.matcher(line);
            Matcher m = METHOD.matcher(line);
            Matcher s = STATUS.matcher(line);
            if (p.matches()) {
                path = p.group(1);
                codes = null;
            } else if (m.matches() && path != null) {
                codes = m.group(1).equals("get")
                        ? found.computeIfAbsent(path.replaceAll("\\{[^}]+}", "x"),
                                k -> new java.util.LinkedHashSet<>())
                        : null;
            } else if (codes != null && s.find()) {
                codes.add(s.group(1));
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

    /**
     * The status line, without reading the body — which is the only way to ask {@code /admin/events} anything.
     *
     * <p><b>{@code HttpRequest.timeout} does not bound this, and that cost a diagnosis.</b> It bounds
     * time-to-<em>response</em>, not body completion: an SSE route sends its headers immediately, the request
     * is therefore "received", and an {@code ofString} body handler then blocks on a stream that never ends. A
     * three-second timeout sat on this call and the suite still had to be killed twice.
     *
     * <p>{@code ofPublisher} completes its future as soon as the headers arrive and leaves the body to a
     * subscriber that never comes, so the status is available for a streaming route exactly as for a finite
     * one. The node is closed at the end of the test, which ends the stream.
     */
    private static int get(String base, String session, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(5)) // still worth having: it bounds a route that never responds
                .header("X-Session-Id", session)
                .GET()
                .build();
        return HttpClient.newHttpClient()
                .sendAsync(request, HttpResponse.BodyHandlers.ofPublisher())
                .get(10, java.util.concurrent.TimeUnit.SECONDS)
                .statusCode();
    }

    private static ServerLauncher.Config config() {
        return ServerLauncher.Config.fromEnvironment(new LinkedHashMap<>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0",
                "VELLUM_USERS", "admin:secret",
                "VELLUM_OPERATORS", "admin")));
    }
}
