package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.PayloadTooLargeException;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A history bundle goes to a server as the request body, under a ceiling of its own.
 *
 * <p>The JSON route wraps a bundle in base64, a third larger, inside a body capped at
 * {@code vellum.request.max-bytes}: a client moving a project of about a hundred thousand elements to another
 * server was refused at 264 MiB against 256 (Sonoteca D-1023). {@code importHistoryBinary} takes the bundle as
 * the body, read under {@code maxImportBytes}, and the client uses it, falling back to the JSON route only on a
 * server that says it has no such route.
 *
 * <p>The request ceiling here is lowered to 64 KiB once the project is shared, so a bundle of a few thousand
 * elements stands in for the hundred-thousand one: the premise test shows the JSON route refusing it.
 */
class AHistoryImportsAsBytesTest {

    private static final LogMessage LOG = new LogMessage("ada", Instant.EPOCH, "seed");
    private static final long REQUEST_CEILING = 64 * 1024;

    private RepositoryHttpServer server;
    private URI base;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("ada", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        server = new RepositoryHttpServer(
                new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy()), sessions, 0)
                .start();
        base = URI.create("http://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void theJsonRouteRefusesABundleThatTheBinaryOneTakes() throws Exception {
        RepositoryHttpClient client = login();
        byte[] bundle = aBundleLargerThanTheRequestCeiling(client);
        String json = "{\"bundle\":\"" + java.util.Base64.getEncoder().encodeToString(bundle) + "\"}";

        // Gzipped, as RepositoryHttpClient sends a JSON body: the ceiling is on the inflated size, and the whole
        // compressed body is read, so the refusal arrives as a 413 rather than as a reset mid-upload.
        java.io.ByteArrayOutputStream gzipped = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream gzip = new java.util.zip.GZIPOutputStream(gzipped)) {
            gzip.write(json.getBytes(StandardCharsets.UTF_8));
        }
        HttpRequest request = HttpRequest.newBuilder(base.resolve("/projects/Q/importHistory"))
                .header("Content-Type", "application/json")
                .header("Content-Encoding", "gzip")
                .header("X-Session-Id", client.sessionId())
                .POST(HttpRequest.BodyPublishers.ofByteArray(gzipped.toByteArray()))
                .build();
        HttpResponse<String> refused = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(413, refused.statusCode(), "the premise: this bundle is past the JSON route's ceiling");
    }

    @Test
    void theClientImportsABundleLargerThanTheRequestCeiling() {
        RepositoryHttpClient client = login();
        byte[] bundle = aBundleLargerThanTheRequestCeiling(client);

        client.importHistory("Q", bundle);

        InMemoryProject imported = (InMemoryProject) client.checkout("Q", Branch.DEFAULT).project();
        assertEquals("The Title Of Book Number 1234",
                imported.element(ModelElementId.fromString("e-1234")).getAttribute("title"));
    }

    @Test
    void aBundleOverTheImportCeilingIsRefusedAsTooLarge() {
        RepositoryHttpClient client = login();
        byte[] bundle = aBundleLargerThanTheRequestCeiling(client);
        server.maxImportBytes(1024);

        assertThrows(PayloadTooLargeException.class, () -> client.importHistory("Q", bundle));
    }

    @Test
    void anUnauthenticatedImportIsRefusedBeforeItsBodyIsRead() throws Exception {
        // A body over the import ceiling: read first, it would be a 413; the session checked first, a 401.
        server.maxImportBytes(1024);

        HttpResponse<String> refused = post(null, "/projects/Q/importHistoryBinary",
                "application/octet-stream", new byte[4096]);

        assertEquals(401, refused.statusCode(), "the session is resolved before a byte of the bundle is read");
    }

    @Test
    void anEmptyBodyIsABadRequestThatSaysWhatIsMissing() throws Exception {
        RepositoryHttpClient client = login();

        HttpResponse<String> refused = post(client.sessionId(), "/projects/Q/importHistoryBinary",
                "application/octet-stream", new byte[0]);

        assertEquals(400, refused.statusCode());
        assertTrue(refused.body().contains("needs the bundle"), refused.body());
    }

    @Test
    void aServerWithoutTheBinaryRouteGetsTheJsonOneInstead() throws Exception {
        // A server from before importHistoryBinary, as far as the client can tell: it answers that route with
        // the "no route" refusal every unknown route gets, and takes the JSON one.
        List<String> seen = new CopyOnWriteArrayList<>();
        HttpServer older = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        older.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            seen.add(path + (body.contains("\"bundle\"") ? " with a bundle field" : ""));
            if (path.endsWith("/importHistoryBinary")) {
                answer(exchange, 400, "{\"error\":\"no route: POST " + path + "\"}");
            } else {
                answer(exchange, 200, "{\"imported\":\"Q\"}");
            }
        });
        older.start();
        try {
            RepositoryHttpClient client = new RepositoryHttpClient(
                    URI.create("http://localhost:" + older.getAddress().getPort()), HttpClient.newHttpClient());

            client.importHistory("Q", new byte[]{1, 2, 3});

            assertEquals(List.of("/projects/Q/importHistoryBinary", "/projects/Q/importHistory with a bundle field"),
                    seen);
        } finally {
            older.stop(0);
        }
    }

    @Test
    void anyOtherRefusalOfTheBinaryRouteIsNotRetriedAsJson() throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        HttpServer refusing = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        refusing.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            seen.add(exchange.getRequestURI().getPath());
            answer(exchange, 400, "{\"error\":\"the bundle is not a history\"}");
        });
        refusing.start();
        try {
            RepositoryHttpClient client = new RepositoryHttpClient(
                    URI.create("http://localhost:" + refusing.getAddress().getPort()), HttpClient.newHttpClient());

            IllegalArgumentException refused =
                    assertThrows(IllegalArgumentException.class, () -> client.importHistory("Q", new byte[]{1}));

            assertTrue(refused.getMessage().contains("not a history"), refused.getMessage());
            assertEquals(List.of("/projects/Q/importHistoryBinary"), seen,
                    "a refusal about the import is the server's answer, not a reason to try the JSON route");
        } finally {
            refusing.stop(0);
        }
    }

    // ---- fixtures ------------------------------------------------------------------------------------------

    private RepositoryHttpClient login() {
        RepositoryHttpClient client = new RepositoryHttpClient(base, HttpClient.newHttpClient());
        client.login("ada", "pw");
        return client;
    }

    /** Shares and exports a project under the default ceiling, then lowers the ceiling under its bundle. */
    private byte[] aBundleLargerThanTheRequestCeiling(RepositoryHttpClient client) {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < 4000; i++) {
            ModelElement e = ModelElement.create(ModelElementId.fromString("e-" + i), "Book");
            e.setAttribute("title", "The Title Of Book Number " + i);
            project.addElement(e);
        }
        client.share("P", project, LOG);
        byte[] bundle = client.exportHistory("P");
        server.maxRequestBytes(REQUEST_CEILING);
        assertTrue(bundle.length * 4L / 3 > REQUEST_CEILING,
                "the premise: base64 of this bundle is past the request ceiling, at " + bundle.length + " bytes");
        return bundle;
    }

    private HttpResponse<String> post(String session, String path, String type, byte[] body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(base.resolve(path))
                .header("Content-Type", type)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (session != null) {
            request.header("X-Session-Id", session);
        }
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void answer(com.sun.net.httpserver.HttpExchange exchange, int status, String json)
            throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
