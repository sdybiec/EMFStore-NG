package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.admin.health.NodeHealth;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.protocol.LoadShedder;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.NodeDrainingException;
import com.humanfactor.emf.repository.transport.http.NodeOverloadedException;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * <b>A 503 says which kind of unavailable it is</b>, because the two kinds ask the caller to do opposite things.
 *
 * <h2>The defect this pins</h2>
 * The client mapped every 503 to {@code NodeDrainingException}:
 *
 * <pre>case 503 -&gt; new NodeDrainingException();</pre>
 *
 * The server has three gates that answer 503 — the drain gate, the concurrency load-shedder, and the
 * event-stream follower budget — so a shed request reported <em>"node is draining; retry against another
 * node"</em> when nothing was draining, and the server's own message and {@code Retry-After} were discarded on
 * the way. It reached us as an intermittent CI failure: the nightly soak failed on run 8 of 12 in
 * {@code EventStreamBudgetTest}, whose server is deliberately given a one-permit shedder, when a {@code
 * revokeRole} was shed under load and arrived as a drain.
 *
 * <p>The consequence is worse in production than in CI. <b>Draining means leave this node; overloaded means wait
 * and come back.</b> A client that answers an overload by moving to a peer takes the load it was asked to relieve
 * and spreads it across a fleet that is usually just as busy — and it does so precisely when the fleet can least
 * afford it.
 *
 * <p>The remedy is the one 409 already uses: a discriminating header ({@code X-Vellum-Unavailable}, beside
 * {@code X-Vellum-Conflict}) so the client rebuilds the right type rather than guessing from the status.
 */
class UnavailableKindTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");

    private RepositoryHttpServer server;
    private ServerSocket legacy;

    @AfterEach
    void stop() throws IOException {
        if (server != null) {
            server.stop();
        }
        if (legacy != null) {
            legacy.close();
        }
    }

    /** A live node, optionally health-gated, returning a logged-in client against it. */
    /**
     * Take the shedder's only permit, WAITING for the login in {@link #node} to give it back.
     *
     * <p>This was {@code assertTrue(full.tryAcquire())}, and it failed on two of four GitHub runs while passing
     * every time here. Not flake in the useless sense — a real ordering the fixture assumed away.
     * {@code node()} ends with {@code client.login(...)}, which is a request through the shedder, and
     * {@code RepositoryHttpServer} holds the permit across the whole exchange:
     *
     * <pre>
     *     try {
     *         respond(exchange, 200, result);   // the client is unblocked HERE
     *     } finally {
     *         loadShedder.release();            // …and the permit comes back HERE
     *     }
     * </pre>
     *
     * So {@code login()} returns while the server thread is still between those two lines, and the test raced
     * it. On an idle machine the server wins that race every time, which is why this was invisible until the
     * gate workflows were switched on and met a contended runner.
     *
     * <p><b>The server is not what is wrong.</b> A permit that covers writing the response is a permit that
     * covers the work, which is what an admission control is for; releasing before the write would admit a
     * second request while the first is still on the wire. So the fixture waits, rather than the production
     * ordering changing to suit it.
     *
     * <p>Bounded, and it FAILS on timeout rather than proceeding — a test that gave up waiting and carried on
     * would be asserting against a shedder that still has capacity, which is the precondition inverted and
     * every assertion below it made meaningless.
     *
     * <p><b>WHAT THIS FIX IS NOT BACKED BY.</b> It was not watched fail here. The pre-fix line was run eight
     * times against four saturated cores and passed eight times; so did this one, which means that comparison
     * establishes nothing about the change. The justification is the code path above — {@code respond()} inside
     * the {@code try}, {@code release()} in the {@code finally}, therefore a window in which the client has its
     * answer and the permit is still held — plus two observed failures on GitHub runners against zero here.
     * That is a diagnosis by reading, and the only instrument that can confirm it is the CI that produced the
     * red. If this line fails again after this commit, the reading was wrong and the cause is elsewhere;
     * nothing below should be trusted to have ruled that out.
     */
    private static void takeTheOnlyPermit(LoadShedder shedder) {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        while (!shedder.tryAcquire()) {
            if (System.nanoTime() > deadline) {
                fail("the server never released the login's permit within 10s, so the shedder cannot be "
                        + "emptied and this test's precondition does not hold (inFlight=" + shedder.inFlight()
                        + " of " + shedder.maxConcurrent() + ")");
            }
            Thread.onSpinWait();
        }
    }

    private RepositoryHttpClient node(LoadShedder shedder, NodeHealth health, int maxStreams) {
        SessionManager sessions = new SessionManager(
                new InMemoryAuthenticationStrategy().addUser("alice", "pw"));
        server = new RepositoryHttpServer(
                new SecuredRepositoryService(new RepositoryService(new InMemoryPersistenceProvider()),
                        sessions, new AclAuthorizationStrategy()),
                sessions, 0).withWorkerThreads(4);
        if (shedder != null) {
            server.withLoadShedder(shedder);
        }
        if (health != null) {
            server.withHealth(health);
        }
        if (maxStreams > 0) {
            server.withMaxEventStreams(maxStreams);
        }
        server.start();
        RepositoryHttpClient client = new RepositoryHttpClient(
                URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        client.login("alice", "pw");
        return client;
    }

    /**
     * <b>The case the CI failure was.</b> A shed request is overloaded, not draining — and it keeps what the
     * server said about it.
     *
     * <p>The shedder is emptied by the test taking its only permit and never giving it back, so every request
     * that follows is shed. That is the same condition the nightly soak reached by contention, made
     * deterministic: what was intermittent there is unconditional here.
     */
    @Test
    void aShedRequestIsOverloadedRatherThanDraining() {
        LoadShedder full = new LoadShedder(1);
        RepositoryHttpClient client = node(full, null, 0);
        takeTheOnlyPermit(full);

        RuntimeException refused = assertThrows(RuntimeException.class,
                () -> client.share("P", new InMemoryProject(), LOG));

        NodeOverloadedException overloaded = assertInstanceOf(NodeOverloadedException.class, refused,
                "a shed request must not claim the node is draining — that sends the caller to a peer which is "
                        + "usually just as busy, which is the wrong remedy for an overload: " + refused);
        assertTrue(overloaded.getMessage().contains("overloaded"),
                "the server's own explanation was discarded: " + overloaded.getMessage());
        assertTrue(overloaded.hasRetryAfter(),
                "the server sent Retry-After and the client dropped it, so a caller has nothing to back off by");
        assertEquals(1000, overloaded.retryAfterMillis(), "Retry-After: 1 is one second");
    }

    /**
     * A full event-stream budget is the same answer, from the other gate that produces it.
     *
     * <p>Included because the budget refusal reaches the client down a <em>different</em> path — the SSE
     * subscribe, which reads its own response rather than going through {@code parse} — and that path used to
     * discard the body and the headers and substitute a literal of its own. Two gates, two code paths, one
     * answer.
     */
    @Test
    void aFullEventStreamBudgetIsAlsoOverloaded() throws Exception {
        RepositoryHttpClient client = node(null, null, 1);
        client.share("P", new InMemoryProject(), LOG);

        try (AutoCloseable held = client.subscribeVersionEvents("P", event -> { })) {
            NodeOverloadedException refused = assertThrows(NodeOverloadedException.class,
                    () -> client.subscribeVersionEvents("P", event -> { }),
                    "past the follower budget the subscribe must report capacity, not a drain");
            assertTrue(refused.getMessage().contains("event-stream capacity"),
                    "the subscribe path substituted its own message for the server's: " + refused.getMessage());
            assertEquals(5000, refused.retryAfterMillis(), "Retry-After: 5 is five seconds");
        }
    }

    /** A node that really is draining still says so — the fix narrows this type rather than replacing it. */
    @Test
    void aDrainingNodeStillReportsDraining() {
        NodeHealth health = new NodeHealth();
        RepositoryHttpClient client = node(null, health, 0);
        health.beginDrain();

        NodeDrainingException draining = assertThrows(NodeDrainingException.class,
                () -> client.share("P", new InMemoryProject(), LOG));
        assertTrue(draining.getMessage().contains("draining"), draining.getMessage());
    }

    /**
     * Consumes a whole HTTP/1.1 request — request line, headers, and a {@code Content-Length} body — before the
     * fake server answers.
     *
     * <h2>Why this is not optional, learned the hard way</h2>
     * The first version answered without reading, and failed one run in five with a {@code TransportException}
     * rather than the type under test. Writing a response and closing while the client is still sending a POST
     * body makes the kernel answer the unread bytes with an RST, so the client sees a reset connection instead
     * of the 503 — and whether it lands depends on how much of the body was in flight, which is why it was
     * intermittent rather than broken.
     *
     * <p>Recorded at length because it is the same class of defect as the one this suite's sibling
     * {@code ClosedConnectionRetryTest} was built around, arriving from the other direction: <b>a fake server
     * that does not finish the conversation is a fault injector nobody configured.</b> A test about
     * distinguishing failure modes must not invent one of its own.
     */
    private static void readRequest(InputStream in) throws IOException {
        StringBuilder head = new StringBuilder();
        int b;
        while (!head.toString().endsWith("\r\n\r\n") && (b = in.read()) != -1) {
            head.append((char) b);
        }
        int length = 0;
        for (String line : head.toString().split("\r\n")) {
            if (line.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")) {
                length = Integer.parseInt(line.substring(line.indexOf(':') + 1).trim());
            }
        }
        for (int read = 0; read < length && in.read() != -1; read++) {
            // drain the body so the client's send completes before the response closes the socket
        }
    }

    /**
     * <b>The compatibility case.</b> A 503 with no header keeps the historical type.
     *
     * <p>A client talking to a server that predates {@code X-Vellum-Unavailable} cannot be told which gate
     * answered, and the choice is which way to be wrong. Falling back to {@code NodeDrainingException} is the
     * same call the 409 mapping makes for a missing {@code X-Vellum-Conflict}: a stale pairing keeps the
     * behaviour it has always had rather than acquiring a new one nobody tested it with.
     *
     * <p>Asserted against a hand-rolled socket rather than a configured server, because the point is a response
     * this codebase can no longer produce — a real server always sends the header now, so only a fake can stand
     * in for the old one.
     */
    @Test
    void aServerThatDoesNotSayWhichKindIsTreatedAsDraining() throws Exception {
        legacy = new ServerSocket(0);
        Thread responder = new Thread(() -> {
            while (!legacy.isClosed()) {
                try (Socket socket = legacy.accept();
                     InputStream in = socket.getInputStream();
                     OutputStream out = socket.getOutputStream()) {
                    readRequest(in);
                    byte[] body = "{\"error\":\"unavailable\"}".getBytes(StandardCharsets.UTF_8);
                    out.write(("HTTP/1.1 503 Service Unavailable\r\nContent-Type: application/json\r\n"
                            + "Content-Length: " + body.length + "\r\nConnection: close\r\n\r\n")
                            .getBytes(StandardCharsets.UTF_8));
                    out.write(body);
                    out.flush();
                } catch (IOException closed) {
                    return; // the socket was closed at teardown
                }
            }
        }, "legacy-503");
        responder.setDaemon(true);
        responder.start();

        RepositoryHttpClient client = new RepositoryHttpClient(
                URI.create("http://localhost:" + legacy.getLocalPort()), HttpClient.newHttpClient());

        // The two types are unrelated finals, so "and not the overloaded one" is the compiler's job rather than
        // an assertion's — asserting it would not compile, which is the strongest form of the guarantee.
        NodeDrainingException fallback = assertThrows(NodeDrainingException.class,
                () -> client.share("P", new InMemoryProject(), LOG),
                "a 503 with no X-Vellum-Unavailable must keep the type the client has always mapped it to");
        assertTrue(fallback.getMessage().contains("unavailable"),
                "the older server's own message should still reach the caller: " + fallback.getMessage());
    }
}
