package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.transport.hessian.client.VellumHessianClient;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

/**
 * A launched node says which routes its clients use, and how often a stored row could not answer from its
 * columns (Sonoteca D-1034).
 *
 * <p>Both were gaps the performance router ran into. Telling a client on the binary checkout from one on the JSON
 * checkout took the {@code checkout} span, which names the service operation both routes call, and is empty
 * anyway on a default node because tracing samples nothing. Telling a slow resume caused by an old store from one
 * caused by the client took a SQL query, and the query it named, the schema version, could not tell: a store
 * migrated to V16 still has its old rows' columns null.
 */
class ARequestIsCountedAgainstItsRouteTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");
    private static final Pattern SAMPLE = Pattern.compile("^(\\S+) (\\d+)$", Pattern.MULTILINE);
    private static final String ROUTES = "vellum_http_route_requests_total";
    private static final String FALLBACKS = "vellum_store_blob_fallbacks_total";
    private static final AtomicInteger DATABASES = new AtomicInteger();

    @Test
    void aCheckoutIsCountedAgainstTheRouteTheClientSent() throws Exception {
        String url = aDatabase();
        try (ServerLauncher.Node node = ServerLauncher.launch(node(url))) {
            RepositoryHttpClient client = seeded(node);
            Map<String, Long> before = family(node, ROUTES);

            client.checkout("lib", Branch.DEFAULT);

            Map<String, Long> moved = moved(before, family(node, ROUTES));
            assertEquals(Map.of("/projects/{projectId}/checkout-binary", 1L), moved,
                    "the binary route and nothing else: a client that fell back to JSON would read as /checkout");
        }
    }

    @Test
    void anExportIsCountedAgainstItsBinaryRoute() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(node(aDatabase()))) {
            RepositoryHttpClient client = seeded(node);
            Map<String, Long> before = family(node, ROUTES);

            client.exportHistory("lib");

            assertEquals(Map.of("/projects/{projectId}/exportHistoryBinary", 1L),
                    moved(before, family(node, ROUTES)));
        }
    }

    @Test
    void aPathTheContractDoesNotHaveIsOtherAndMintsNoSeries() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(node(aDatabase()))) {
            RepositoryHttpClient client = seeded(node);
            Map<String, Long> before = family(node, ROUTES);

            for (String invented : new String[] {"/projects/lib/made-up-1", "/projects/lib/made-up-2", "/wp-admin"}) {
                HttpClient.newHttpClient().send(
                        HttpRequest.newBuilder(base(node).resolve(invented))
                                .header("X-Session-Id", client.sessionId()).GET().build(),
                        HttpResponse.BodyHandlers.discarding());
            }

            Map<String, Long> after = family(node, ROUTES);
            assertEquals(Map.of("other", 3L), moved(before, after));
            assertFalse(after.keySet().stream().anyMatch(route -> route.contains("made-up")), after.toString());
        }
    }

    @Test
    void aHessianCallIsCountedAsRpcSoTheRoutesAddUpToTheTotal() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(node(aDatabase()))) {
            RepositoryHttpClient client = seeded(node);
            new VellumHessianClient(URI.create("http://localhost:" + node.hessianPort()), HttpClient.newHttpClient())
                    .useSession(client.sessionId()).sync().headOf("lib", Branch.DEFAULT);
            client.headOf("lib", Branch.DEFAULT);

            String scrape = scrape(node);
            Map<String, Long> routes = family(scrape, ROUTES);
            assertTrue(routes.getOrDefault("rpc", 0L) >= 1, routes.toString());
            assertEquals(sample(scrape, "vellum_http_requests_total"),
                    routes.values().stream().mapToLong(Long::longValue).sum(),
                    "every request the total counts is counted against one route: " + routes);
        }
    }

    @Test
    void anOldRowFallsBackToItsBlobOnceAndTheNodeSaysSo() throws Exception {
        String url = aDatabase();
        try (ServerLauncher.Node node = ServerLauncher.launch(node(url))) {
            RepositoryHttpClient client = seeded(node);
            VersionId root = client.headOf("lib", Branch.DEFAULT);
            String digest = client.storedDigest("lib", root);
            assertNotNull(digest, "the premise: the root carries a snapshot, and so a digest");

            Map<String, Long> fresh = family(node, FALLBACKS);
            assertEquals(Set.of("branch", "has-snapshot", "header", "state-digest"), fresh.keySet(),
                    "every question is exported from boot, so none-yet reads differently from not-measured");
            assertEquals(0L, fresh.values().stream().mapToLong(Long::longValue).sum(), fresh.toString());

            // The root as a build before the columns wrote it.
            JdbcDataSource ds = new JdbcDataSource();
            ds.setURL(url);
            try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
                s.executeUpdate("UPDATE versions SET seq = NULL, branch = NULL, prev = NULL, merged_from = NULL, "
                        + "history_chain = NULL, has_snapshot = NULL, state_digest = NULL");
            }

            assertEquals(digest, client.storedDigest("lib", root), "the blob's answer, the same one");
            long first = total(family(node, FALLBACKS));
            assertTrue(first >= 1, "the question fell back, and the node said so");

            assertEquals(digest, client.storedDigest("lib", root));
            assertEquals(first, total(family(node, FALLBACKS)),
                    "and the second time the row answered from the columns the first time filled");
        }
    }

    // ---- fixtures ------------------------------------------------------------------------------------------

    private static String aDatabase() {
        return "jdbc:h2:mem:route-counts-" + DATABASES.incrementAndGet() + "-" + System.nanoTime()
                + ";DB_CLOSE_DELAY=-1";
    }

    private static ServerLauncher.Config node(String jdbcUrl) {
        return new ServerLauncher.Config(0, 0, 0, jdbcUrl, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(),
                null, null, 5, 4, null, null, null, null, null, null, 10, null);
    }

    private static RepositoryHttpClient seeded(ServerLauncher.Node node) {
        RepositoryHttpClient client = new RepositoryHttpClient(base(node), HttpClient.newHttpClient());
        client.login("admin", "admin");
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("b0"), "Book"));
        client.share("lib", project, LOG);
        return client;
    }

    private static URI base(ServerLauncher.Node node) {
        return URI.create("http://localhost:" + node.repositoryPort());
    }

    private static String scrape(ServerLauncher.Node node) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(base(node).resolve("/metrics")).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)).body();
    }

    private static Map<String, Long> family(ServerLauncher.Node node, String name) throws Exception {
        return family(scrape(node), name);
    }

    /** The samples of one labelled family, by label value. */
    private static Map<String, Long> family(String scrape, String name) {
        Map<String, Long> out = new TreeMap<>();
        Matcher m = Pattern.compile("^" + Pattern.quote(name) + "\\{[a-z]+=\"([^\"]*)\"\\} (\\d+)$",
                Pattern.MULTILINE).matcher(scrape);
        while (m.find()) {
            out.put(m.group(1), Long.parseLong(m.group(2)));
        }
        return out;
    }

    private static long sample(String scrape, String name) {
        Matcher m = SAMPLE.matcher(scrape);
        while (m.find()) {
            if (m.group(1).equals(name)) {
                return Long.parseLong(m.group(2));
            }
        }
        throw new AssertionError("no " + name + " in the scrape");
    }

    private static Map<String, Long> moved(Map<String, Long> before, Map<String, Long> after) {
        Map<String, Long> out = new TreeMap<>();
        after.forEach((label, n) -> {
            long delta = n - before.getOrDefault(label, 0L);
            if (delta != 0) {
                out.put(label, delta);
            }
        });
        return out;
    }

    private static long total(Map<String, Long> family) {
        return family.values().stream().mapToLong(Long::longValue).sum();
    }
}
