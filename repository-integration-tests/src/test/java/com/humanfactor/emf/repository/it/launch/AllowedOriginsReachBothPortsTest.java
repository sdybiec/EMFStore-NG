package com.humanfactor.emf.repository.it.launch;

import com.humanfactor.emf.repository.launch.ServerLauncher;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>{@code vellum.allowed-origins} reaches <em>both</em> ports, which it did not.</b>
 *
 * <h2>The defect this was written for</h2>
 *
 * {@code AdminHttpServer.withAllowedOrigins} existed, was tested, and had <b>no caller outside that test</b>:
 * {@code ServerLauncher} handed the parsed allowlist to the repository server and to nothing else. So a
 * launched node's admin CORS was dead — an empty allowlist makes {@code applyCors} return before it writes a
 * header, which from a browser is indistinguishable from a node that does not do CORS at all — and the
 * cross-node console that allowlist exists for is precisely a browser on another origin.
 *
 * <p>Two tests were green over it. {@code ServerLauncherAllowedOriginsTest} checks the <em>parse</em>, and its
 * own javadoc states the second link it does not check: *"which {@code launch(...)} hands to"*.
 * {@code AdminHttpTransportTest} checks the <em>enforcement</em>, by constructing an
 * {@code AdminHttpServer} and calling {@code withAllowedOrigins} itself. Each covers its own side of a wire
 * that was not there — the shape this session has now found ten times, and the reason the question worth asking
 * is never "is this control correct" but "where does its output go".
 *
 * <h2>What is asserted, and why the fourth assertion is the one that makes the others mean anything</h2>
 *
 * A launched node, one allowlist, both ports asked with the same {@code Origin}. The repository half has always
 * worked and is here as the comparison: if it were to break, the admin half failing would say nothing specific.
 * The expose-list assertion is the reachability of the header the admin port began echoing one commit earlier —
 * which could not be emitted by any launched node until the line this test guards. And the <b>non-allow-listed
 * origin</b> must get nothing back, or "the admin port echoes an Origin" would be satisfied by a port that
 * echoes every Origin, which is the one CORS mistake that actually matters.
 */
class AllowedOriginsReachBothPortsTest {

    private static final String APP = "https://console.internal";

    @Test
    void anAllowlistedOriginIsGrantedByTheAdminPortAsWellAsTheRepositoryPort() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(config(Map.of(
                "VELLUM_ALLOWED_ORIGINS", APP)))) {

            HttpResponse<String> repo = get("http://localhost:" + node.repositoryPort() + "/metrics", APP);
            assertEquals(APP, repo.headers().firstValue("Access-Control-Allow-Origin").orElse(null),
                    "the repository port stopped granting an allow-listed origin, so the admin assertion below "
                            + "cannot be read as being about the admin port specifically");

            HttpResponse<String> admin = get("http://localhost:" + node.adminPort() + "/admin/node", APP);
            assertEquals(APP, admin.headers().firstValue("Access-Control-Allow-Origin").orElse(null),
                    "the admin port did not grant an origin this node was configured to allow. "
                            + "AdminHttpServer.withAllowedOrigins is wired by nobody, so the allowlist reaches "
                            + "one of the two ports and a cross-origin operator console is refused by the "
                            + "browser before the request is ever sent. Both tests that cover this stay green: "
                            + "one checks the parse, the other constructs the server and calls the setter "
                            + "itself");

            assertTrue(admin.headers().firstValue("Access-Control-Expose-Headers").orElse("")
                            .contains("X-Correlation-Id"),
                    "the admin port grants the origin and withholds read access to the correlation id it now "
                            + "echoes, so a console gets the header and no permission to use it -- the expose "
                            + "list added a commit ago is unreachable on a launched node");

            HttpResponse<String> stranger = get("http://localhost:" + node.adminPort() + "/admin/node",
                    "https://evil.example");
            assertTrue(stranger.headers().firstValue("Access-Control-Allow-Origin").isEmpty(),
                    "the admin port granted an origin that is not on the allowlist, so the assertion above is "
                            + "not about the allowlist at all -- a port that echoes every Origin would satisfy "
                            + "it, and that is the one CORS mistake with teeth");
        }
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    private static ServerLauncher.Config config(Map<String, String> extra) {
        Map<String, String> env = new LinkedHashMap<>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0",
                "VELLUM_USERS", "admin:secret",
                "VELLUM_OPERATORS", "admin"));
        env.putAll(extra);
        return ServerLauncher.Config.fromEnvironment(env);
    }

    /** A plain GET carrying an {@code Origin}, which is all it takes for a server to decide about CORS. */
    private static HttpResponse<String> get(String url, String origin) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(url)).header("Origin", origin).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
