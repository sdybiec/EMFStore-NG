package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The version-event SSE subscription ({@code GET /projects/{id}/events}) recovers like every other authenticated
 * call. These drive the client's SSE recovery logic against a controllable raw event server, since the behavior that
 * changed is entirely client-side (the real-server re-authentication mechanism itself is pinned end-to-end by
 * {@code SessionExpiryReauthOverHttpTest}). Two failure modes are covered:
 *
 * <ol>
 *   <li><b>Session expired before subscribing</b> — the user shares, idles, then switches on Real-time Updates. The
 *       subscribe connect comes back 401; the client re-logs-in ({@code POST /login}) and reconnects, and the event
 *       is delivered.</li>
 *   <li><b>Stream dropped mid-flight</b> — a server restart / network blip severs a healthy stream. The reader
 *       reconnects and events resume on the new connection.</li>
 * </ol>
 */
class SseRecoveryOverHttpTest {

    @Test
    void subscribingWithAnExpiredSessionReauthenticatesThenConnects() throws Exception {
        AtomicInteger logins = new AtomicInteger();
        AtomicInteger eventConnects = new AtomicInteger();
        CountDownLatch teardown = new CountDownLatch(1);
        ExecutorService pool = daemonPool();
        HttpServer raw = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        raw.createContext("/login", exchange -> {
            logins.incrementAndGet();
            respond(exchange, 200, "{\"sessionId\":\"fresh\"}");
        });
        raw.createContext("/projects/P/events", exchange -> {
            int n = eventConnects.incrementAndGet();
            if (n == 1) {
                respond(exchange, 401, "{\"error\":\"no such session\"}"); // the stale token is rejected
                return;
            }
            streamOneEventThenHold(exchange, "v1", teardown); // re-authenticated: connect + deliver
        });
        raw.setExecutor(pool);
        raw.start();
        try {
            RepositoryHttpClient client = new RepositoryHttpClient(baseUri(raw), HttpClient.newHttpClient())
                    .withAutoReauthentication("alice", "pw")
                    .useSession("stale"); // a token the server rejects, standing in for an expired session

            CountDownLatch delivered = new CountDownLatch(1);
            AtomicReference<VersionEvent> seen = new AtomicReference<>();
            try (AutoCloseable subscription = client.subscribeVersionEvents("P", event -> {
                seen.set(event);
                delivered.countDown();
            })) {
                assertTrue(delivered.await(10, TimeUnit.SECONDS),
                        "subscribe re-authenticated past the 401 and delivered the event");
                assertEquals("P", seen.get().projectId());
            }
            assertTrue(logins.get() >= 1, "the client re-logged-in to recover the session");
            assertTrue(eventConnects.get() >= 2, "and reconnected to /events with the fresh session");
        } finally {
            teardown.countDown();
            raw.stop(0);
            pool.shutdownNow();
        }
    }

    @Test
    void aDroppedStreamReconnectsAndResumesDeliveringEvents() throws Exception {
        // A raw SSE server that drops the FIRST connection right after one event and holds the second open — so the
        // only way to see the second event is for the client to reconnect after the drop.
        AtomicInteger connects = new AtomicInteger();
        CountDownLatch teardown = new CountDownLatch(1);
        ExecutorService pool = daemonPool();
        HttpServer raw = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        raw.createContext("/projects/P/events", exchange -> {
            int n = connects.incrementAndGet();
            if (n == 1) {
                streamOneEventThenClose(exchange, "v1"); // deliver one event, then drop the connection
            } else {
                streamOneEventThenHold(exchange, "v2", teardown); // reconnect: deliver and keep open
            }
        });
        raw.setExecutor(pool);
        raw.start();
        try {
            RepositoryHttpClient client = new RepositoryHttpClient(baseUri(raw), HttpClient.newHttpClient());
            List<String> versions = Collections.synchronizedList(new ArrayList<>());
            CountDownLatch bothSeen = new CountDownLatch(2);
            try (AutoCloseable subscription = client.subscribeVersionEvents("P", event -> {
                versions.add(event.version().value());
                bothSeen.countDown();
            })) {
                assertTrue(bothSeen.await(10, TimeUnit.SECONDS),
                        "an event arrived before the drop and another after the reconnect");
            }
            assertTrue(versions.contains("v1") && versions.contains("v2"),
                    "delivered events from both the original and the reconnected stream: " + versions);
            assertTrue(connects.get() >= 2, "the client reconnected after the first stream dropped");
        } finally {
            teardown.countDown();
            raw.stop(0);
            pool.shutdownNow();
        }
    }

    // ---- raw SSE server helpers ----

    private static void streamOneEventThenClose(com.sun.net.httpserver.HttpExchange exchange, String version)
            throws java.io.IOException {
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0); // 0 ⇒ chunked/streaming
        try (OutputStream body = exchange.getResponseBody()) {
            write(body, ": connected\n\n");
            write(body, dataFrame(version));
        }
    }

    private static void streamOneEventThenHold(com.sun.net.httpserver.HttpExchange exchange, String version,
                                               CountDownLatch teardown) {
        try {
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream body = exchange.getResponseBody()) {
                write(body, ": connected\n\n");
                write(body, dataFrame(version));
                teardown.await(10, TimeUnit.SECONDS); // keep the connection open — no further reconnect churn
            }
        } catch (Exception ignored) {
            // client disconnected or teardown — end this exchange
        }
    }

    private static String dataFrame(String version) {
        return "data: {\"projectId\":\"P\",\"branch\":\"main\",\"version\":\"" + version + "\"}\n\n";
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static void write(OutputStream body, String frame) throws java.io.IOException {
        body.write(frame.getBytes(StandardCharsets.UTF_8));
        body.flush();
    }

    private static URI baseUri(HttpServer raw) {
        return URI.create("http://localhost:" + raw.getAddress().getPort());
    }

    private static ExecutorService daemonPool() {
        return Executors.newCachedThreadPool(runnable -> {
            Thread t = new Thread(runnable, "sse-test-server");
            t.setDaemon(true); // must not outlive the test and delay JVM/surefire exit
            return t;
        });
    }
}
