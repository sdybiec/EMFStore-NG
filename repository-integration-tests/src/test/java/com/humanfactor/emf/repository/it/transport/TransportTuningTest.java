package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.admin.health.ServerMetrics;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.transport.TransportException;

import com.sun.net.httpserver.HttpServer;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Connection and timeout tuning of the transport (spec §14.7): the server serves requests on a
 * bounded worker pool (rather than one-at-a-time on the dispatcher thread), accepts an explicit
 * connection backlog, and drains in-flight exchanges on a graceful stop; the client bounds each
 * call with a request timeout so a hung server fails fast instead of blocking forever.
 */
class TransportTuningTest {

    private SSLContext tls;
    private RepositoryHttpServer server;

    @BeforeEach
    void setUp() throws Exception {
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private RepositoryHttpServer newServer(int backlog) {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy());
        return new RepositoryHttpServer(secured, sessions, 0, tls, backlog);
    }

    @Test
    void requestsAreServedOnTheConfiguredWorkerPool() throws Exception {
        AtomicReference<String> handlerThread = new AtomicReference<>();
        server = newServer(0)
                .withWorkerThreads(4)
                // The metrics supplier runs inside request dispatch — on the executor thread.
                .withMetrics(() -> {
                    handlerThread.set(Thread.currentThread().getName());
                    return new ServerMetrics(0, 0, Map.of());
                })
                .start();

        HttpClient raw = HttpClient.newBuilder().sslContext(tls).build();
        HttpResponse<String> resp = raw.send(
                HttpRequest.newBuilder(URI.create("https://localhost:" + server.port() + "/metrics")).GET().build(),
                HttpResponse.BodyHandlers.ofString());

        assertEquals(200, resp.statusCode());
        assertNotNull(handlerThread.get(), "handler did not run");
        assertTrue(handlerThread.get().startsWith("vellum-http-"),
                "request should run on the configured worker pool, not " + handlerThread.get());
    }

    @Test
    void defaultExecutorDoesNotUseTheNamedPool() throws Exception {
        AtomicReference<String> handlerThread = new AtomicReference<>();
        server = newServer(0) // no withWorkerThreads → JDK default executor
                .withMetrics(() -> {
                    handlerThread.set(Thread.currentThread().getName());
                    return new ServerMetrics(0, 0, Map.of());
                })
                .start();

        HttpClient raw = HttpClient.newBuilder().sslContext(tls).build();
        raw.send(HttpRequest.newBuilder(URI.create("https://localhost:" + server.port() + "/metrics")).GET().build(),
                HttpResponse.BodyHandlers.discarding());

        assertNotNull(handlerThread.get());
        assertTrue(!handlerThread.get().startsWith("vellum-http-"),
                "default executor must not use the owned worker pool");
    }

    @Test
    void backlogConstructorStartsAndServes() {
        server = newServer(16).start(); // explicit connection backlog
        RepositoryHttpClient client = RepositoryHttpClient.https(
                URI.create("https://localhost:" + server.port()), tls);
        client.login("alice", "pw");
        assertNotNull(client.sessionId());
    }

    @Test
    void gracefulStopReturnsCleanlyAndTheEndpointStopsServing() {
        server = newServer(0).withWorkerThreads(2).withGracefulStopSeconds(1).start();
        int port = server.port();
        RepositoryHttpClient client = RepositoryHttpClient.https(URI.create("https://localhost:" + port), tls);
        client.login("alice", "pw"); // a completed round-trip on the worker pool

        server.stop(); // graceful: drains in-flight, frees the owned pool, returns cleanly
        server = null;

        RepositoryHttpClient afterStop = RepositoryHttpClient.https(URI.create("https://localhost:" + port), tls)
                .withRequestTimeout(Duration.ofSeconds(2));
        assertThrows(TransportException.class, () -> afterStop.login("alice", "pw"));
    }

    @Test
    void aRequestTimeoutFailsFastAgainstAHungServer() throws Exception {
        // A deliberately slow stub server that never responds within the client's deadline.
        CountDownLatch release = new CountDownLatch(1);
        HttpServer slow = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        slow.createContext("/", exchange -> {
            try {
                release.await(5, TimeUnit.SECONDS); // hang past the client timeout
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        slow.start();
        try {
            URI base = URI.create("http://127.0.0.1:" + slow.getAddress().getPort());
            RepositoryHttpClient client = new RepositoryHttpClient(base, HttpClient.newHttpClient())
                    .withRequestTimeout(Duration.ofMillis(250));

            long start = System.nanoTime();
            TransportException ex = assertThrows(TransportException.class, () -> client.login("alice", "pw"));
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;

            assertInstanceOf(HttpTimeoutException.class, ex.getCause());
            assertTrue(elapsedMs < 4000, "should fail near the 250ms deadline, not hang; was " + elapsedMs + "ms");
        } finally {
            release.countDown();
            slow.stop(0);
        }
    }

    @Test
    void connectAndRequestTimeoutsAreAppliedThroughTheHttpsFactory() {
        server = newServer(0).start();
        RepositoryHttpClient client = RepositoryHttpClient.https(
                URI.create("https://localhost:" + server.port()), tls,
                Duration.ofSeconds(2), Duration.ofSeconds(5));
        client.login("alice", "pw"); // a normal, fast call still succeeds with timeouts configured
        assertNotNull(client.sessionId());
    }
}
