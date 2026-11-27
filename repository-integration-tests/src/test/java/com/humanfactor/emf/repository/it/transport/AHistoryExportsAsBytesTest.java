package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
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
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;

import com.sun.net.httpserver.HttpExchange;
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
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A history bundle comes back from a server as the response body, the export half of
 * {@link AHistoryImportsAsBytesTest}'s route.
 *
 * <p>The JSON route wraps the bundle in base64 and the client parses it back: at 628,146 elements an export the
 * server made in about a second took 5.5-5.9 s over HTTP (Sonoteca D-1031). {@code exportHistoryBinary} answers
 * the bundle as the body, and the client asks for it first, falling back to the JSON route only on a server that
 * says it has no such route.
 */
class AHistoryExportsAsBytesTest {

    private static final LogMessage LOG = new LogMessage("ada", Instant.EPOCH, "seed");

    private RepositoryHttpServer server;
    private RepositoryService service;
    private URI base;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("ada", "pw");
        SessionManager sessions = new SessionManager(users);
        service = new RepositoryService(new InMemoryPersistenceProvider());
        server = new RepositoryHttpServer(
                new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy()), sessions, 0).start();
        base = URI.create("http://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void theClientsExportIsTheBundleTheServerMakes() {
        RepositoryHttpClient client = login();
        client.share("P", aProject(), LOG);

        assertArrayEquals(service.exportHistory("P"), client.exportHistory("P"),
                "byte for byte the bundle the server made, not a re-encoding of it");
    }

    @Test
    void theServerAnswersTheBinaryRouteItselfWithTheRawBundle() throws Exception {
        // Without this, a server that lost the route would pass the test above: the client falls back to JSON.
        RepositoryHttpClient client = login();
        client.share("P", aProject(), LOG);

        HttpResponse<byte[]> answered = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(base.resolve("/projects/P/exportHistoryBinary"))
                        .header("X-Session-Id", client.sessionId()).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());

        assertEquals(200, answered.statusCode());
        assertEquals("application/octet-stream", answered.headers().firstValue("Content-Type").orElse(null));
        assertArrayEquals(service.exportHistory("P"), answered.body());
    }

    @Test
    void anExportedBundleImportsElsewhereAsTheSameProject() {
        RepositoryHttpClient client = login();
        client.share("P", aProject(), LOG);

        client.importHistory("Q", client.exportHistory("P"));

        InMemoryProject imported = (InMemoryProject) client.checkout("Q", Branch.DEFAULT).project();
        assertEquals("Title 42", imported.element(ModelElementId.fromString("e-42")).getAttribute("title"));
    }

    @Test
    void anUnauthenticatedExportIsRefused() throws Exception {
        login().share("P", aProject(), LOG);

        HttpResponse<String> refused = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(base.resolve("/projects/P/exportHistoryBinary")).GET().build(),
                HttpResponse.BodyHandlers.ofString());

        assertEquals(401, refused.statusCode());
    }

    @Test
    void aServerWithoutTheBinaryRouteIsAskedForJsonInstead() throws Exception {
        byte[] bundle = {7, 8, 9, 10};
        List<String> seen = new CopyOnWriteArrayList<>();
        HttpServer older = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        older.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            seen.add(path);
            if (path.endsWith("/exportHistoryBinary")) {
                answer(exchange, 400, "{\"error\":\"no route: GET " + path + "\"}");
            } else {
                answer(exchange, 200, "{\"bundle\":\"" + Base64.getEncoder().encodeToString(bundle) + "\"}");
            }
        });
        older.start();
        try {
            RepositoryHttpClient client = new RepositoryHttpClient(
                    URI.create("http://localhost:" + older.getAddress().getPort()), HttpClient.newHttpClient());

            byte[] exported = client.exportHistory("P");

            assertEquals(List.of("/projects/P/exportHistoryBinary", "/projects/P/exportHistory"), seen);
            assertArrayEquals(bundle, exported);
        } finally {
            older.stop(0);
        }
    }

    @Test
    void anyOtherRefusalIsNotRetriedAsJson() throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        HttpServer refusing = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        refusing.createContext("/", exchange -> {
            seen.add(exchange.getRequestURI().getPath());
            answer(exchange, 400, "{\"error\":\"no such project: P\"}");
        });
        refusing.start();
        try {
            RepositoryHttpClient client = new RepositoryHttpClient(
                    URI.create("http://localhost:" + refusing.getAddress().getPort()), HttpClient.newHttpClient());

            IllegalArgumentException refused =
                    assertThrows(IllegalArgumentException.class, () -> client.exportHistory("P"));

            assertTrue(refused.getMessage().contains("no such project"), refused.getMessage());
            assertEquals(List.of("/projects/P/exportHistoryBinary"), seen,
                    "a refusal about the export is the server's answer, not a reason to try the JSON route");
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

    private static InMemoryProject aProject() {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < 200; i++) {
            ModelElement e = ModelElement.create(ModelElementId.fromString("e-" + i), "Book");
            e.setAttribute("title", "Title " + i);
            project.addElement(e);
        }
        return project;
    }

    private static void answer(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getRequestBody().readAllBytes();
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
