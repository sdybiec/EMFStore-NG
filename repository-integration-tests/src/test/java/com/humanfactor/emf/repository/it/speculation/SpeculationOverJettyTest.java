package com.humanfactor.emf.repository.it.speculation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.clientkit.realtime.SpeculationChannel;
import com.humanfactor.emf.repository.clientkit.realtime.SpeculationRegistry;
import com.humanfactor.emf.repository.clientkit.realtime.SpeculationTransport;
import com.humanfactor.emf.repository.clientkit.realtime.SpeculativeShadow;
import com.humanfactor.emf.repository.clientkit.realtime.WebSocketSpeculationTransport;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.presence.PresenceAuthorizer;
import com.humanfactor.emf.repository.speculation.SpeculationHub;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.jetty.JettyHttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * End-to-end speculation over a real Jetty WebSocket (offline-client spec §10.6), driving the <em>actual</em> kit
 * {@link WebSocketSpeculationTransport} and {@link SpeculationRegistry} against the <em>actual</em> server
 * {@code SpeculationEndpoint}/{@link SpeculationHub}.
 *
 * <h2>This is the test that closes ADR 0006 phase 5</h2>
 * {@link SpeculativeShadow} has existed, tested, with no source — "the overlay's state machine is built, and nothing
 * feeds it", as the realtime design note put it. What this file asserts is that something now does: a peer's
 * uncommitted {@code AttributeOperation} typed on one client arrives as the same operation inside the other client's
 * shadow, through two independent implementations of one wire and a real socket in between. Everything else here is
 * about the ways that preview is allowed to end.
 */
class SpeculationOverJettyTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book-1");

    private JettyHttpServer server;
    private SpeculationHub hub;
    private String baseUrl;

    /** Stub authorizer (auth itself is covered by the server's Jetty test): "&lt;user&gt;-token" grants READ. */
    private static PresenceAuthorizer.Decision authorize(String sessionId, String projectId) {
        return sessionId != null && sessionId.endsWith("-token")
                ? PresenceAuthorizer.Decision.authorized(sessionId.substring(0, sessionId.length() - "-token".length()))
                : PresenceAuthorizer.Decision.denied();
    }

    @BeforeEach
    void startServer() {
        hub = new SpeculationHub();
        server = new JettyHttpServer(exchange -> { /* JSON path unused */ }, 0)
                .withSpeculation(hub, SpeculationOverJettyTest::authorize)
                .start();
        baseUrl = "http://localhost:" + server.port();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop();
        }
    }

    private Peer peer(String user) {
        RepositoryHttpClient client = new RepositoryHttpClient(URI.create(baseUrl), HttpClient.newHttpClient())
                .useSession(user + "-token");
        return new Peer(new WebSocketSpeculationTransport(client));
    }

    private static List<AbstractOperation> typing(String value) {
        return List.of(new AttributeOperation(BOOK, "title", null, value));
    }

    /**
     * The whole point, end to end: what ana types appears in bob's shadow, as operations and not as bytes.
     *
     * <p>The assertion on the <em>value</em> matters more than the count. It is the one that proves the operation
     * survived {@code WireCodec} on the way out, {@code SpeculationWire}'s uninterpreted relay in the middle, and
     * {@code WireCodec} again on the way in — three hops at which a "lightweight speculative encoding" would have
     * lost the typed value and still produced a plausible-looking preview of the right length.
     */
    @Test
    void what_one_peer_types_appears_in_the_others_shadow_as_operations() throws Exception {
        Peer bob = peer("bob");
        bob.open("P");
        Peer ana = peer("ana");
        ana.open("P");

        ana.channel.speculate(typing("D"));
        ana.channel.speculate(typing("Du"));
        ana.channel.speculate(typing("Dune"));

        bob.await(() -> bob.previews.preview("P", "ana").size() == 3);
        List<AbstractOperation> preview = bob.previews.preview("P", "ana");
        assertEquals("Dune", ((AttributeOperation) preview.get(2)).newValue(),
                "the typed value survived both wire implementations and the socket");
        assertEquals("title", ((AttributeOperation) preview.get(2)).featureName());
        assertEquals(SpeculativeShadow.State.SPECULATING, bob.previews.stateOf("P", "ana"));

        assertEquals(List.of(), ana.previews.preview("P", "ana"), "and ana is not shown her own edit");

        ana.close();
        bob.close();
    }

    @Test
    void an_abandon_drops_the_preview_on_the_other_side() throws Exception {
        Peer bob = peer("bob");
        bob.open("P");
        Peer ana = peer("ana");
        ana.open("P");
        ana.channel.speculate(typing("D"));
        bob.await(() -> !bob.previews.preview("P", "ana").isEmpty());

        ana.channel.abandon();

        bob.await(() -> bob.previews.preview("P", "ana").isEmpty());
        assertNull(bob.previews.stateOf("P", "ana"), "dropped with no trace, as §10.6 promises");

        ana.close();
        bob.close();
    }

    /**
     * Closing the channel drops the preview — the crash case, through the real stack.
     *
     * <p>Two mechanisms both lead here and that is deliberate: the kit's {@code close()} abandons before tearing the
     * socket down, and the server's {@code onClose} abandons on the editor's behalf if it did not. A crashed editor
     * exercises only the second, and there is no TTL on this channel to fall back on.
     */
    @Test
    void closing_a_channel_drops_the_preview_on_the_other_side() throws Exception {
        Peer bob = peer("bob");
        bob.open("P");
        Peer ana = peer("ana");
        ana.open("P");
        ana.channel.speculate(typing("D"));
        bob.await(() -> !bob.previews.preview("P", "ana").isEmpty());

        ana.close();

        bob.await(() -> bob.previews.preview("P", "ana").isEmpty());
        bob.close();
    }

    /**
     * A new edit after an abandon restarts the stream at 1, and the receiver shows the new edit rather than a gap.
     *
     * <p>This is the client half of the registry's {@code seq == 1} rule, over a socket: the channel owns the
     * numbering, so an abandon must actually reset it. If it did not, the peer's next frame would arrive as a
     * non-successor and the receiver would correctly refuse to show an edit that was perfectly fine.
     */
    @Test
    void a_second_edit_after_an_abandon_is_previewed_rather_than_read_as_a_gap() throws Exception {
        Peer bob = peer("bob");
        bob.open("P");
        Peer ana = peer("ana");
        ana.open("P");

        ana.channel.speculate(typing("first"));
        ana.channel.speculate(typing("first-more"));
        bob.await(() -> bob.previews.preview("P", "ana").size() == 2);
        ana.channel.abandon();
        bob.await(() -> bob.previews.preview("P", "ana").isEmpty());

        ana.channel.speculate(typing("second"));

        bob.await(() -> bob.previews.preview("P", "ana").size() == 1);
        assertEquals("second",
                ((AttributeOperation) bob.previews.preview("P", "ana").get(0)).newValue());

        ana.close();
        bob.close();
    }

    @Test
    void previews_are_scoped_per_project() throws Exception {
        Peer bobInQ = peer("bob");
        bobInQ.open("Q");
        Peer anaInP = peer("ana");
        anaInP.open("P");

        anaInP.channel.speculate(typing("Dune"));

        // Nothing should arrive; give the socket a window in which it would have.
        Thread.sleep(300);
        assertTrue(bobInQ.previews.previewsIn("Q").isEmpty(), "Q hears nothing about P's edits");

        anaInP.close();
        bobInQ.close();
    }

    /**
     * A server-side refusal reaches the peer as a dropped preview.
     *
     * <p>Driven from the kit side by speculating a payload past the endpoint's cap, so the whole refusal path runs:
     * the endpoint measures the raw text, refuses, and the hub tells the peers. The alternative — the server silently
     * discarding it — would leave bob previewing "D" as if that were ana's whole edit, indefinitely.
     */
    @Test
    void a_frame_the_server_refuses_drops_the_preview_rather_than_freezing_it() throws Exception {
        Peer bob = peer("bob");
        bob.open("P");
        Peer ana = peer("ana");
        ana.open("P");
        ana.channel.speculate(typing("D"));
        bob.await(() -> !bob.previews.preview("P", "ana").isEmpty());

        StringBuilder huge = new StringBuilder();
        while (huge.length() < 80 * 1024) { // past SpeculationEndpoint.MAX_FRAME_CHARS (64 KiB)
            huge.append('x');
        }
        ana.channel.speculate(typing(huge.toString()));

        bob.await(() -> bob.previews.preview("P", "ana").isEmpty());
        bob.close();
        ana.close();
    }

    /** A revoked READ severs the socket and the peers stop previewing that user's work. */
    @Test
    void revoking_read_drops_the_preview_for_everyone_else() throws Exception {
        Peer bob = peer("bob");
        bob.open("P");
        Peer ana = peer("ana");
        ana.open("P");
        ana.channel.speculate(typing("D"));
        bob.await(() -> !bob.previews.preview("P", "ana").isEmpty());

        hub.disconnect("P", "ana"); // what SecuredRepositoryService's revocation listener calls

        bob.await(() -> bob.previews.preview("P", "ana").isEmpty());
        bob.close();
        ana.close();
    }

    /**
     * A dropped-and-re-established socket resets both directions, which only a real reconnect can exercise.
     *
     * <p>A short server idle timeout closes both silent sockets; the client's reconnect loop re-handshakes and runs
     * {@code onReconnect}. Two things must then happen, and the second is the one easy to leave out:
     *
     * <ul>
     *   <li><b>Inbound previews are dropped.</b> While the socket was down this client received nothing, including
     *       any {@code abandoned} frames, so every preview it holds is from before the gap.</li>
     *   <li><b>The outbound stream number restarts at 1.</b> Continuing it would send {@code seq} n+1 to peers that
     *       never got n; their gap rule would then correctly refuse the rest of the edit, and the preview would
     *       simply stop updating with nothing anywhere to say why. The last assertion is the one that catches it: a
     *       fresh edit after the reconnect is previewed, which it can only be if its number is 1.</li>
     * </ul>
     *
     * <h2>The drop is forced by the server, not waited for</h2>
     * The first version of this case went quiet and let the server's idle timeout close the sockets. It was flaky
     * two ways, and both are worth recording because neither is about this feature.
     *
     * <p>First it read <em>"bob's preview went empty"</em> as evidence of a reconnect — and an {@code abandoned}
     * frame empties a preview too. So on the runs where ana's socket dropped first, bob saw {@code abandoned:ana}
     * while still on his original connection, the case proceeded as though he had reconnected, and the next step
     * failed for real. That also made it quietly <b>vacuous</b> in the other direction: a case an abandon can
     * satisfy is not pinning the reset. {@link Peer#resets} counts the callback instead.
     *
     * <p>Second, even then, the reconnect itself was not reliably observable: the client backs off 500&nbsp;ms,
     * 1&nbsp;s, 2&nbsp;s, 4&nbsp;s… after a failed handshake, so a couple of unlucky attempts put the reconnect
     * minutes out, and the last step needs the frame to actually <em>arrive</em> — it cannot be retried, because the
     * only idempotent retry ({@code abandon()} then {@code speculate()}) resets the stream number by itself and
     * would pass even with the reconnect's reset removed.
     *
     * <p>So the sever is forced: {@code hub.disconnect} is what a READ revocation calls, it closes bob's socket at
     * once, and the stub authorizer still grants READ, so the reconnect succeeds on its first attempt. Deterministic,
     * sub-second, and a real cause of a drop. It also broadcasts {@code abandoned:bob} to ana — the exact confound
     * above, now present on purpose, with the reset counter making the case immune to it.
     */
    @Test
    void a_reconnect_drops_every_preview_and_restarts_the_outbound_stream() throws Exception {
        Peer ana = peer("ana");
        Peer bob = peer("bob");
        ana.open("P");
        bob.open("P");

        // Both are mid-edit, so each holds a preview of the other and has one out there to lose.
        ana.channel.speculate(typing("ana-1"));
        bob.channel.speculate(typing("bob-1"));
        bob.await(() -> !bob.previews.preview("P", "ana").isEmpty());
        ana.await(() -> !ana.previews.preview("P", "bob").isEmpty());

        hub.disconnect("P", "bob"); // sever bob's socket; his client reconnects transparently

        // The reset callback firing is the reconnect. Nothing else proves it: bob's preview of ana would also go
        // empty if ana had abandoned, and ana's preview of bob is about to be dropped by the hub's own broadcast.
        bob.awaitFor(() -> bob.resets.get() >= 1, 20);
        assertTrue(bob.previews.previewsIn("P").isEmpty(),
                "the reset dropped every preview bob held, because he received nothing while the socket was down");
        ana.awaitFor(() -> ana.previews.preview("P", "bob").isEmpty(), 20);
        ana.awaitFor(() -> hub.connections("P") == 2, 20); // bob has rejoined, so his next frame has somewhere to go

        bob.channel.speculate(typing("after-the-reconnect"));

        ana.awaitFor(() -> ana.previews.preview("P", "bob").size() == 1, 20);
        assertEquals("after-the-reconnect",
                ((AttributeOperation) ana.previews.preview("P", "bob").get(0)).newValue(),
                "a resumed stream number would have been refused as a gap, showing nothing at all");
        assertEquals(0, ana.resets.get(), "ana never dropped her connection, so she never reset");

        ana.close();
        bob.close();
    }

    /** A session without READ cannot open the channel at all — a 403 the client must not retry. */
    @Test
    void a_denied_read_cannot_open_the_channel() {
        RepositoryHttpClient client = new RepositoryHttpClient(URI.create(baseUrl), HttpClient.newHttpClient())
                .useSession("no-read");

        assertThrows(AccessDeniedException.class,
                () -> new WebSocketSpeculationTransport(client).open("P", new SpeculationRegistry().sinkFor("P")));
    }

    /** One peer's channel, its registry, and the preview it has of everyone else. */
    private static final class Peer {
        private final WebSocketSpeculationTransport transport;
        private final SpeculationRegistry previews = new SpeculationRegistry();
        private final java.util.concurrent.atomic.AtomicInteger resets =
                new java.util.concurrent.atomic.AtomicInteger();
        private SpeculationChannel channel;

        Peer(WebSocketSpeculationTransport transport) {
            this.transport = transport;
        }

        /**
         * Opens the channel, counting {@code reset}s on the way to the registry.
         *
         * <p>The count exists because "the preview went empty" is <b>not</b> evidence of a reconnect: an
         * {@code abandoned} frame empties it too, and that is how the reconnect case first went flaky — it read an
         * abandon as a reconnect, proceeded while both sockets were still on their original connections, and then
         * failed for real on the next step. It was also quietly vacuous in the other direction, since a case that
         * can be satisfied by an abandon is not pinning the reset at all. Counting the callback settles both.
         */
        void open(String projectId) {
            SpeculationTransport.Sink registry = previews.sinkFor(projectId);
            this.channel = transport.open(projectId, new SpeculationTransport.Sink() {
                @Override
                public void speculated(String origin, long seq, List<AbstractOperation> ops) {
                    registry.speculated(origin, seq, ops);
                }

                @Override
                public void abandoned(String origin) {
                    registry.abandoned(origin);
                }

                @Override
                public void reset() {
                    resets.incrementAndGet();
                    registry.reset();
                }
            });
        }

        /** Poll until {@code condition} holds, or fail — frames arrive on the socket's reader thread. */
        void await(BooleanSupplier condition) throws InterruptedException {
            awaitFor(condition, 5);
        }

        /** As {@link #await}, with a longer deadline for a case that waits on a server-side idle timeout. */
        void awaitFor(BooleanSupplier condition, int seconds) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
            while (System.nanoTime() < deadline) {
                if (condition.getAsBoolean()) {
                    return;
                }
                Thread.sleep(20);
            }
            throw new AssertionError("condition never held in time");
        }

        void close() {
            if (channel != null) {
                channel.close();
            }
        }
    }
}
