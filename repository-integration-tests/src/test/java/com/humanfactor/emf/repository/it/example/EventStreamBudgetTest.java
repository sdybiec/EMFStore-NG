package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.event.InMemoryNotificationTransport;
import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.protocol.LoadShedder;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.NodeOverloadedException;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>A held-open version-event stream must not consume request-serving capacity</b> — gap 2 of
 * {@code docs/design/read-only-model-followers.md}.
 *
 * <p>An open stream used to cost a worker thread <em>and</em> a load-shedder permit for the whole life of the
 * connection, because the poll loop ran inside {@code route(...)} and the permit was held around it. The note put
 * the consequence plainly: a {@code LoadShedder(256)} with 200 followers leaves 56 permits for real traffic, and
 * "the 503s that follow look like an overload but are bookkeeping".
 *
 * <p>Two things changed. The stream is handed to its own executor once it is established, so the request thread
 * and its permit are released at subscribe time rather than at disconnect; and streams are admitted by their own
 * semaphore, so the follower ceiling is a number an operator sets rather than one that emerges from the shedder.
 *
 * <p>The shedder here is sized to <b>one</b> permit. That is the sharpest possible statement of the property: if a
 * held-open stream still held its permit, no other request could be served at all while a follower was connected.
 *
 * <h2>Why the control calls are patient, and why that does not blunt the assertion</h2>
 * One permit also means this test's own scaffolding — logging in, sharing, granting, revoking — competes for it.
 * A permit is released in a {@code finally} after the stream request has already handed its connection off, so
 * there is a short window in which a stream is established and its permit is not yet back. A control call landing
 * in that window is shed with a <em>correct</em> 503, and a test that treats a correct answer as a defect is
 * wrong about the product.
 *
 * <p>That window is invisible on an idle machine and real under load: probing it directly reproduced 4 shed
 * control calls in 200 attempts under CPU contention and 0 in 120 idle. The nightly reactor soak found it as
 * {@code NodeDrainingException} — the name every 503 wore before the client learned to tell them apart — after
 * seven clean runs.
 *
 * <p>So control calls retry within {@link #PATIENCE}. <b>This absorbs a transient shed and cannot absorb the
 * defect the test exists to catch</b>: a stream that held its permit for the life of the connection would shed
 * every retry, for the whole deadline, and still fail. Patience costs this test nothing except in the case where
 * it is wrong to fail.
 */
class EventStreamBudgetTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");
    private static final Duration PATIENCE = Duration.ofSeconds(10);

    private SessionManager sessions;
    private InMemoryNotificationTransport bus;
    private RepositoryHttpServer server;
    private HttpClient http;
    private URI base;
    private final List<Stream> opened = new ArrayList<>();

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw").addUser("bob", "pw");
        sessions = new SessionManager(users);
        bus = new InMemoryNotificationTransport();
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()).withNotifications(bus),
                sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0)
                .withWorkerThreads(4)
                .withNotifications(bus)
                .withLoadShedder(new LoadShedder(1)) // one permit: a stream that held it would block everything
                .withMaxEventStreams(2)              // an explicit follower budget, small enough to reach
                .start();
        http = HttpClient.newHttpClient();
        base = URI.create("http://localhost:" + server.port());
        RepositoryHttpClient alice = clientFor("alice");
        patiently("the setup share", () -> alice.share("P", new InMemoryProject(), LOG));
    }

    @AfterEach
    void stop() {
        opened.forEach(Stream::close);
        if (server != null) {
            server.stop();
        }
    }

    /**
     * The load-shedder permit is released at subscribe time. With a one-permit shedder, an ordinary request while
     * a follower is connected proves it — under the old behaviour that request was a 503.
     */
    @Test
    void aHeldOpenStreamDoesNotHoldTheLoadShedderPermit() throws Exception {
        Stream follower = openStream("alice");
        assertEquals(200, follower.status);
        assertEquals(": connected", follower.take(), "the stream is established and parked");

        // The follower is parked. If it still held the only permit, this would be a 503.
        //
        // Probed with an ordinary authenticated route, NOT /metrics: that endpoint short-circuits before the
        // shedder by design ("unauthenticated, not rate-limited, not counted"), so it answers 200 whether or not
        // a permit is available — an earlier draft of this test used it and passed against the very bug it was
        // meant to catch. Fault injection is what surfaced that.
        HttpResponse<String> ordinary = unshed("the ordinary request beside a parked follower",
                HttpRequest.newBuilder(base.resolve("/projects"))
                        .header("X-Session-Id", sessions.login(new Credentials("alice", "pw")).id().value())
                        .GET().build());
        assertEquals(200, ordinary.statusCode(),
                "a parked follower must not consume request capacity: " + ordinary.body());

        // And the stream is still live afterwards.
        bus.publish(new VersionEvent("P", "default", new VersionId("v1")));
        assertTrue(follower.take().startsWith("data: "), "the handed-off stream still delivers");
    }

    /** The budget is explicit, enforced, and refused cleanly rather than by starving something else. */
    @Test
    void subscribingPastTheBudgetIsRefusedWithRetryAfter() throws Exception {
        assertEquals(200, openStream("alice").status, "stream 1 of 2");
        assertEquals(200, openStream("alice").status, "stream 2 of 2");

        HttpResponse<String> refused = unshed("the third stream", streamRequest("alice"));
        assertEquals(503, refused.statusCode(), "past the follower budget, subscribing is refused");
        assertEquals("event-stream-capacity", refused.headers().firstValue("X-Vellum-Unavailable").orElse(null),
                "and by the follower budget rather than the shedder: " + refused.body());
        assertEquals("5", refused.headers().firstValue("Retry-After").orElse(null),
                "and the refusal tells the client when to come back");
        assertTrue(refused.body().contains("event-stream capacity"), "and says which budget it hit: " + refused.body());
    }

    /**
     * The budget is a live count, not a high-water mark: a stream that ends gives its permit back.
     *
     * <p>Ended by <b>revoking the reader's READ</b> rather than by closing the client socket. A client-side close
     * is only noticed when the server next writes and that write actually fails, which depends on socket buffering
     * rather than on anything this code does — asserting on it would be asserting on the platform. A revocation is
     * an ending the server itself performs, so the permit's return is the only variable left.
     */
    @Test
    void aStreamThatEndsReturnsItsPermitToTheBudget() throws Exception {
        RepositoryHttpClient alice = clientFor("alice");
        patiently("granting bob READER",
                () -> alice.grantRole("P", "bob", com.humanfactor.emf.repository.security.Role.READER));

        Stream bobs = openStream("bob");
        assertEquals(": connected", bobs.take());
        Stream alices = openStream("alice");
        assertEquals(": connected", alices.take());
        // Named by KIND, not just by status. A load-shed 503 and a capacity 503 are the same number, so
        // asserting only the status let a transient shed satisfy this line and report the follower budget as
        // full when nothing had been counted — a pass for the wrong reason, in the same window that made the
        // revoke below flaky. `unshed` retries the shed and lets the capacity refusal through.
        HttpResponse<String> full = unshed("the third stream", streamRequest("alice"));
        assertEquals(503, full.statusCode(), "the budget of 2 is full");
        assertEquals("event-stream-capacity", full.headers().firstValue("X-Vellum-Unavailable").orElse(null),
                "and it is the follower budget that refused it, not the load shedder: " + full.body());

        // The call the nightly soak caught being shed — see the class note.
        patiently("revoking bob's READ", () -> alice.revokeRole("P", "bob")); // the server severs bob's stream
        assertEquals("event: revoked", bobs.take(), "bob's stream ends");

        assertTrue(awaitStreamAdmitted(), "and its permit returns to the budget");
    }

    /** Operators need to see the budget, not infer it from 503s. */
    @Test
    void theBudgetAndItsUseAreExported() throws Exception {
        Stream follower = openStream("alice");
        assertEquals(": connected", follower.take());

        String metrics = http.send(HttpRequest.newBuilder(base.resolve("/metrics")).GET().build(),
                HttpResponse.BodyHandlers.ofString()).body();
        assertTrue(metrics.contains("vellum_event_streams_max 2"), metrics);
        assertTrue(metrics.contains("vellum_event_streams_open 1"), metrics);
        assertTrue(metrics.contains("vellum_event_streams_rejected_total"), metrics);
    }

    // ---- harness ------------------------------------------------------------------------------------------------

    /**
     * Runs a control call that the one-permit shedder may transiently refuse, retrying within {@link #PATIENCE}.
     *
     * <p>Only {@link NodeOverloadedException} is retried. A drain refusal, an authorization failure or a conflict
     * are answers that another attempt will not change, and swallowing them into a retry loop would turn a
     * decision into a timeout — the same rule the production {@code SyncRetry} paths follow.
     */
    private <T> T patiently(String what, Supplier<T> call) {
        long deadline = System.nanoTime() + PATIENCE.toNanos();
        NodeOverloadedException last = null;
        int sheds = 0;
        while (System.nanoTime() < deadline) {
            try {
                return call.get();
            } catch (NodeOverloadedException shed) {
                last = shed;
                sheds++;
                if (!sleep(25)) {
                    break;
                }
            }
        }
        throw new AssertionError(what + " was shed " + sheds + " time(s) for the whole of " + PATIENCE
                + ", which is not a transient refusal: a permit that never comes back is the defect this test "
                + "exists to catch, not the race it tolerates", last);
    }

    private void patiently(String what, Runnable call) {
        patiently(what, () -> {
            call.run();
            return null;
        });
    }

    private static boolean sleep(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Sends {@code request} until it answers something other than a load-shed 503, within {@link #PATIENCE}.
     *
     * <p>For the raw probes, where the 503 to be told apart is a status code rather than a typed exception. The
     * capacity refusal is <em>not</em> retried — it is an answer this test asserts on — so the two are separated
     * by the {@code X-Vellum-Unavailable} header rather than by the status they share.
     */
    private HttpResponse<String> unshed(String what, HttpRequest request) throws Exception {
        long deadline = System.nanoTime() + PATIENCE.toNanos();
        HttpResponse<String> last = null;
        while (System.nanoTime() < deadline) {
            last = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (!"overloaded".equals(last.headers().firstValue("X-Vellum-Unavailable").orElse(null))) {
                return last;
            }
            if (!sleep(25)) {
                break;
            }
        }
        throw new AssertionError(what + " was shed for the whole of " + PATIENCE + "; last body: "
                + (last == null ? "<none>" : last.body()));
    }

    private boolean awaitStreamAdmitted() throws Exception {
        long deadline = System.nanoTime() + PATIENCE.toNanos();
        while (System.nanoTime() < deadline) {
            HttpResponse<InputStream> attempt = http.send(streamRequest("alice"),
                    HttpResponse.BodyHandlers.ofInputStream());
            if (attempt.statusCode() == 200) {
                opened.add(new Stream(attempt));
                return true;
            }
            attempt.body().close();
            Thread.sleep(50);
        }
        return false;
    }

    private RepositoryHttpClient clientFor(String user) {
        RepositoryHttpClient client = new RepositoryHttpClient(base, HttpClient.newHttpClient());
        patiently("login as " + user, () -> client.login(user, "pw"));
        return client;
    }

    private HttpRequest streamRequest(String user) {
        return HttpRequest.newBuilder(base.resolve("/projects/P/events"))
                .header("X-Session-Id", sessions.login(new Credentials(user, "pw")).id().value())
                .header("Accept", "text/event-stream")
                .GET()
                .build();
    }

    private Stream openStream(String user) throws Exception {
        Stream stream = new Stream(http.send(streamRequest(user), HttpResponse.BodyHandlers.ofInputStream()));
        opened.add(stream);
        return stream;
    }

    /** One open SSE connection, pumped into a queue so assertions are bounded waits. */
    private static final class Stream {
        final int status;
        private final InputStream body;
        private final BlockingQueue<String> lines = new LinkedBlockingQueue<>();

        Stream(HttpResponse<InputStream> response) {
            this.status = response.statusCode();
            this.body = response.body();
            Thread pump = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (!line.isBlank()) {
                            lines.add(line);
                        }
                    }
                } catch (Exception closed) {
                    // the stream ended — expected on close
                }
            }, "sse-reader");
            pump.setDaemon(true);
            pump.start();
        }

        String take() throws InterruptedException {
            String line = lines.poll(PATIENCE.toMillis(), TimeUnit.MILLISECONDS);
            assertNotNull(line, "the stream produced nothing within " + PATIENCE);
            return line;
        }

        void close() {
            try {
                body.close();
            } catch (Exception ignored) {
                // best effort
            }
        }
    }
}
