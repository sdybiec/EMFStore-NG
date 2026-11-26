package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.TransportException;
import com.humanfactor.emf.repository.transport.WireCodec;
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
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A checkout arrives as tagged binary when the server has {@code checkout-binary}, and is the same checkout.
 *
 * <p>JSON was a third of a large checkout's cost over HTTP: gzip, inflate, parse and decode were about 9 s of 30
 * on 628,146 elements (Sonoteca D-1024). The binary form carries {@link WireCodec#encodeElement}'s structure
 * without the text. What this class holds is that nothing is lost on the way, that an older server still gets
 * the JSON request, and that only an older server's "no route" sends the client there.
 */
class ACheckoutComesAsBytesTest {

    private static final LogMessage LOG = new LogMessage("ada", Instant.EPOCH, "seed");

    private RepositoryHttpServer server;
    private URI base;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("ada", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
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
    void theBinaryCheckoutIsTheSameProjectAsTheStreamedJsonOne() {
        RepositoryHttpClient client = login();
        client.share("P", aVariedProject(), LOG);

        CheckoutResult binary = client.checkout("P", Branch.DEFAULT);
        CheckoutResult json = client.checkoutStream("P", Branch.DEFAULT);

        assertEquals(json.version(), binary.version());
        assertEquals(json.branch(), binary.branch());
        assertEquals(wire(json.project()), wire(binary.project()),
                "every element, every attribute, multi-attribute and reference, exactly as the JSON wire has it");
    }

    @Test
    void theServerAnswersTheBinaryRouteItselfRatherThanSendingTheClientToJson() throws Exception {
        // Without this, a server that lost the route would pass every other test here: the client falls back.
        RepositoryHttpClient client = login();
        client.share("P", aVariedProject(), LOG);

        java.net.http.HttpResponse<byte[]> answered = HttpClient.newHttpClient().send(
                java.net.http.HttpRequest.newBuilder(base.resolve("/projects/P/checkout-binary?branch=" + Branch.DEFAULT))
                        .header("X-Session-Id", client.sessionId()).GET().build(),
                java.net.http.HttpResponse.BodyHandlers.ofByteArray());

        assertEquals(200, answered.statusCode());
        assertEquals("application/octet-stream", answered.headers().firstValue("Content-Type").orElse(null));
        WireCodec.BinaryCheckout read = WireCodec.readCheckoutBinary(new java.io.ByteArrayInputStream(answered.body()));
        assertEquals(wire(aVariedProject()), wire(read.project()));
    }

    @Test
    void aRefusalOfTheBinaryRouteArrivesAsTheSameRefusal() {
        RepositoryHttpClient client = login();

        RuntimeException refused = assertThrows(RuntimeException.class,
                () -> client.checkout("no-such-project", Branch.DEFAULT));

        assertTrue(!String.valueOf(refused.getMessage()).contains("no route:"), refused.toString());
    }

    @Test
    void aServerWithoutTheBinaryRouteIsAskedForJsonInstead() throws Exception {
        InMemoryProject project = aVariedProject();
        List<String> seen = new CopyOnWriteArrayList<>();
        HttpServer older = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        older.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            seen.add(path);
            if (path.endsWith("/checkout-binary")) {
                answer(exchange, 400, "{\"error\":\"no route: GET " + path + "\"}");
            } else {
                answer(exchange, 200, Json.write(Json.obj("project", WireCodec.encodeProject(project),
                        "version", "v0", "branch", Branch.DEFAULT)));
            }
        });
        older.start();
        try {
            RepositoryHttpClient client = new RepositoryHttpClient(
                    URI.create("http://localhost:" + older.getAddress().getPort()), HttpClient.newHttpClient());

            CheckoutResult checkedOut = client.checkout("P", Branch.DEFAULT);

            assertEquals(List.of("/projects/P/checkout-binary", "/projects/P/checkout"), seen);
            assertEquals(wire(project), wire(checkedOut.project()));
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
            answer(exchange, 400, "{\"error\":\"the branch is not one this project has\"}");
        });
        refusing.start();
        try {
            RepositoryHttpClient client = new RepositoryHttpClient(
                    URI.create("http://localhost:" + refusing.getAddress().getPort()), HttpClient.newHttpClient());

            assertThrows(IllegalArgumentException.class, () -> client.checkout("P", Branch.DEFAULT));
            assertEquals(List.of("/projects/P/checkout-binary"), seen);
        } finally {
            refusing.stop(0);
        }
    }

    @Test
    void aBodyThatIsNotABinaryCheckoutIsRefusedRatherThanMisread() throws Exception {
        HttpServer wrong = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        wrong.createContext("/", exchange -> {
            byte[] body = "{\"not\":\"binary\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        wrong.start();
        try {
            RepositoryHttpClient client = new RepositoryHttpClient(
                    URI.create("http://localhost:" + wrong.getAddress().getPort()), HttpClient.newHttpClient());

            assertThrows(TransportException.class, () -> client.checkout("P", Branch.DEFAULT));
        } finally {
            wrong.stop(0);
        }
    }

    @Test
    void aCheckoutInThisLayoutUnderAnotherMagicIsRefusedThoughItWouldDecode() throws Exception {
        // A later version of the form, say: the bytes after the magic would read as a project, and must not be.
        java.io.ByteArrayOutputStream written = new java.io.ByteArrayOutputStream();
        WireCodec.writeCheckoutBinary("v0", Branch.DEFAULT, aVariedProject(), written);
        byte[] body = written.toByteArray();
        body[3]++;

        java.io.IOException refused = assertThrows(java.io.IOException.class,
                () -> WireCodec.readCheckoutBinary(new java.io.ByteArrayInputStream(body)));
        assertTrue(refused.getMessage().contains("not a binary checkout"), refused.getMessage());
    }

    // ---- fixtures ------------------------------------------------------------------------------------------

    private RepositoryHttpClient login() {
        RepositoryHttpClient client = new RepositoryHttpClient(base, HttpClient.newHttpClient());
        client.login("ada", "pw");
        return client;
    }

    /** Strings, numbers, booleans, a many-valued attribute and references, which is what the codec must carry. */
    private static InMemoryProject aVariedProject() {
        InMemoryProject project = new InMemoryProject();
        ModelElement shelf = ModelElement.create(ModelElementId.fromString("shelf"), "Shelf");
        shelf.setAttribute("name", "Fiction");
        project.addElement(shelf);
        for (int i = 0; i < 50; i++) {
            ModelElement book = ModelElement.create(ModelElementId.fromString("book-" + i), "Book");
            book.setAttribute("title", "Title Ünïcode " + i);
            book.setAttribute("pages", (long) (100 + i));
            book.setAttribute("rating", i / 10.0);
            book.setAttribute("inPrint", i % 2 == 0);
            book.attributeValues("tags").add("tag-" + i);
            book.attributeValues("tags").add("shared");
            project.addElement(book);
            shelf.references("holds").add(book.id());
        }
        return project;
    }

    /** A project as the JSON wire writes it, keyed by id, so two projects compare element by element. */
    private static Map<String, Object> wire(Project project) {
        Map<String, Object> byId = new TreeMap<>();
        for (ModelElementId id : project.elementIds()) {
            byId.put(id.value(), WireCodec.encodeElement(project.elementForReading(id)));
        }
        return byId;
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
