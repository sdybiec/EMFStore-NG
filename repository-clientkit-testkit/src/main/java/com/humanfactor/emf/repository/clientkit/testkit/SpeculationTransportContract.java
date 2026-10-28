package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.realtime.SpeculationChannel;
import com.humanfactor.emf.repository.clientkit.realtime.SpeculationTransport;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The behavioural contract every {@link SpeculationTransport} must satisfy (ADR 0004 conformance TCK;
 * offline-client spec §10.6).
 *
 * <h2>What this contract does not assert</h2>
 * Like presence, this channel is best-effort: nothing here requires a frame to arrive, and the negative cases below
 * wait a bounded window rather than claiming a frame will never come. Two further exclusions are specific to this
 * seam and worth naming, because their absence is otherwise indistinguishable from an oversight:
 *
 * <ul>
 *   <li><b>{@link SpeculationTransport.Sink#reset} is not asserted here.</b> It fires when a dropped connection is
 *       re-established, and an in-memory fake has no connection to drop — a case that only one of the two bindings
 *       could ever run is not a contract. {@code SpeculationOverJettyTest} covers it against a real socket, by
 *       idling it out.</li>
 *   <li><b>The receiver's gap rule is not asserted here.</b> That rule lives in {@code SpeculationRegistry}, not in
 *       the transport, and producing a gap would mean a transport deliberately losing a frame — which is exactly the
 *       delivery behaviour this contract refuses to pin.</li>
 * </ul>
 *
 * <h2>What it does assert</h2>
 * Everything the seam promises that is not about delivery. The transport <b>owns the stream numbering</b>: a stream
 * starts at 1, increments, and restarts at 1 after an abandon — no caller can choose a number, because a caller that
 * could would be able to desynchronise its peers' previews. A sender never receives its own stream, and <b>neither
 * does its own second editor</b>. An abandon reaches the peers; an abandon with nothing open says nothing; a close
 * abandons and is idempotent. The origin is the transport's own authenticated identity, never the caller's claim. An
 * empty operation list is refused rather than sent as a numbered no-op.
 *
 * <p>Every observation is made through a <em>peer's</em> sink with a bounded timeout, so the same cases run against a
 * synchronous in-memory hub and a real WebSocket without either being privileged.
 */
public abstract class SpeculationTransportContract {

    private static final ModelElementId BOOK = ModelElementId.fromString("book-1");

    /** How long a case waits for a peer to observe an expected event before failing. */
    protected Duration timeout() {
        return Duration.ofSeconds(5);
    }

    /** How long a "nothing should arrive" case waits before concluding nothing did. */
    protected Duration quietWindow() {
        return Duration.ofMillis(500);
    }

    /** A transport authenticated as {@code username}. Each call yields an independent client. */
    protected abstract SpeculationTransport transportFor(String username);

    /**
     * Blocks until the {@code live} channels this test has opened are joined at the far side.
     *
     * <p><b>Default no-op</b>, which is right for a transport whose {@code open} joins before it returns. A
     * transport that completes a handshake <em>before</em> the far side registers the subscriber must override
     * this, or every test below races a join it silently assumes: a peer's {@code speculate} can be broadcast to
     * a subscriber set the receiver has not entered yet, and the receiver observes nothing.
     *
     * <p>That race cost one intermittent failure in `WebSocketSpeculationTransportConformanceTest` —
     * {@code expected: <[ana#1:D]> but was: <[]>}, the receiver seeing not the wrong event but no event. It is
     * called from {@code Watcher}'s constructor rather than from the tests, because a precondition every test
     * needs is not a line every test should have to remember.
     *
     * <p><b>It also makes the quiet cases mean something.</b> An {@code awaitNothing} on a channel that had not
     * joined yet passes for the wrong reason, and nothing about such a pass looks different from a real one.
     *
     * @param live channels opened and not yet closed by this test
     */
    protected void awaitJoined(int live) {
    }

    /** The project every case subscribes to. */
    protected String projectId() {
        return "P";
    }

    protected static List<AbstractOperation> typing(String value) {
        return List.of(new AttributeOperation(BOOK, "title", null, value));
    }

    /** A subscriber that records what it was told, as {@code origin#seq:value} and {@code abandoned:origin}. */
    /** Channels opened and not yet closed, so {@link #awaitJoined} can be told what to wait for. */
    private final AtomicInteger live = new AtomicInteger();

    private final class Watcher implements AutoCloseable {
        private final List<String> events = new CopyOnWriteArrayList<>();
        private final SpeculationChannel channel;
        private boolean counted = true;

        Watcher(String username) {
            this.channel = transportFor(username).open(projectId(), new SpeculationTransport.Sink() {
                @Override
                public void speculated(String origin, long seq, List<AbstractOperation> ops) {
                    Object value = ops.isEmpty() ? "" : ((AttributeOperation) ops.get(0)).newValue();
                    events.add(origin + "#" + seq + ":" + value);
                }

                @Override
                public void abandoned(String origin) {
                    events.add("abandoned:" + origin);
                }

                @Override
                public void reset() {
                    events.add("reset");
                }
            });
            awaitJoined(live.incrementAndGet());
        }

        void awaitEvents(String... expected) {
            List<String> want = List.of(expected);
            long deadline = System.nanoTime() + timeout().toNanos();
            while (System.nanoTime() < deadline) {
                if (events.equals(want)) {
                    return;
                }
                pause(10);
            }
            assertEquals(want, List.copyOf(events), "the peer never observed the expected events");
        }

        void awaitNothing() {
            long deadline = System.nanoTime() + quietWindow().toNanos();
            while (System.nanoTime() < deadline) {
                if (!events.isEmpty()) {
                    fail("expected no events but saw " + events);
                }
                pause(10);
            }
        }

        /**
         * Closes the channel — <b>unconditionally</b>, because {@code closing_is_idempotent} asserts the
         * transport tolerates a second one. Only the live count is guarded, so a double close does not make the
         * next {@link #awaitJoined} wait for a channel nobody opened.
         */
        @Override
        public void close() {
            channel.close();
            if (counted) {
                counted = false;
                live.decrementAndGet();
            }
        }
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    /** The stream is numbered from 1 by the transport, and arrives at a peer in order. */
    @Test
    void a_stream_is_numbered_from_one_by_the_transport() {
        try (Watcher bob = new Watcher("bob"); Watcher ana = new Watcher("ana")) {
            ana.channel.speculate(typing("D"));
            ana.channel.speculate(typing("Du"));
            ana.channel.speculate(typing("Dune"));

            bob.awaitEvents("ana#1:D", "ana#2:Du", "ana#3:Dune");
        }
    }

    /** The sender is never shown its own edit. */
    @Test
    void a_sender_does_not_receive_its_own_stream() {
        try (Watcher ana = new Watcher("ana"); Watcher bob = new Watcher("bob")) {
            ana.channel.speculate(typing("D"));

            bob.awaitEvents("ana#1:D");
            ana.awaitNothing();
        }
    }

    /**
     * A user's own second editor is excluded too.
     *
     * <p>Not a convenience: a receiver keys previews by origin username, so two of one user's streams would land on
     * one shadow and interleave into a permanent sequence gap — a preview that flickers and shows nothing. A
     * transport that fanned out by connection would make that state reachable.
     */
    @Test
    void a_users_own_second_editor_is_excluded_so_two_streams_cannot_share_one_name() {
        try (Watcher window1 = new Watcher("ana"); Watcher window2 = new Watcher("ana");
             Watcher bob = new Watcher("bob")) {
            window1.channel.speculate(typing("D"));

            bob.awaitEvents("ana#1:D");
            window2.awaitNothing();
        }
    }

    @Test
    void an_abandon_reaches_the_peers() {
        try (Watcher bob = new Watcher("bob"); Watcher ana = new Watcher("ana")) {
            ana.channel.speculate(typing("D"));
            bob.awaitEvents("ana#1:D");

            ana.channel.abandon();

            bob.awaitEvents("ana#1:D", "abandoned:ana");
        }
    }

    /** An abandon with no stream open says nothing — there is no preview out there to drop. */
    @Test
    void an_abandon_with_nothing_open_says_nothing() {
        try (Watcher bob = new Watcher("bob"); Watcher ana = new Watcher("ana")) {
            ana.channel.abandon();
            ana.channel.abandon();

            bob.awaitNothing();
        }
    }

    /**
     * After an abandon the next stream starts at 1 again.
     *
     * <p>The assertion that makes the previous one load-bearing. If an abandon ended the stream on the wire but left
     * the number climbing, the peer's next frame would arrive as a non-successor of nothing, its gap rule would
     * refuse it, and a perfectly good edit would show nothing at all.
     */
    @Test
    void a_stream_restarts_at_one_after_an_abandon() {
        try (Watcher bob = new Watcher("bob"); Watcher ana = new Watcher("ana")) {
            ana.channel.speculate(typing("first"));
            ana.channel.abandon();
            ana.channel.speculate(typing("second"));

            bob.awaitEvents("ana#1:first", "abandoned:ana", "ana#1:second");
        }
    }

    /** Closing a channel abandons on the editor's behalf, so a vanished editor leaves no preview standing. */
    @Test
    void closing_a_channel_abandons_for_the_peers() {
        try (Watcher bob = new Watcher("bob")) {
            Watcher ana = new Watcher("ana");
            ana.channel.speculate(typing("D"));
            bob.awaitEvents("ana#1:D");

            ana.close();

            bob.awaitEvents("ana#1:D", "abandoned:ana");
        }
    }

    /** Closing twice says it once. */
    @Test
    void closing_is_idempotent() {
        try (Watcher bob = new Watcher("bob")) {
            Watcher ana = new Watcher("ana");
            ana.channel.speculate(typing("D"));
            bob.awaitEvents("ana#1:D");

            ana.close();
            ana.close();

            bob.awaitEvents("ana#1:D", "abandoned:ana");
        }
    }

    /** The origin a peer sees is the sender's authenticated identity, which no caller supplies. */
    @Test
    void the_origin_is_the_transports_own_identity() {
        try (Watcher bob = new Watcher("bob"); Watcher cal = new Watcher("cal")) {
            cal.channel.speculate(typing("D"));

            bob.awaitEvents("cal#1:D");
        }
    }

    /** An empty operation list is refused rather than sent as a numbered no-op nobody can distinguish from a loss. */
    @Test
    void an_empty_operation_list_is_refused() {
        try (Watcher ana = new Watcher("ana")) {
            assertThrows(RuntimeException.class, () -> ana.channel.speculate(List.of()));
        }
    }

    /** A project hears only its own editors. */
    @Test
    void previews_are_scoped_per_project() {
        SpeculationTransport anaTransport = transportFor("ana");
        List<String> inOtherProject = new CopyOnWriteArrayList<>();
        SpeculationChannel elsewhere = transportFor("bob").open(projectId() + "-other",
                new SpeculationTransport.Sink() {
                    @Override
                    public void speculated(String origin, long seq, List<AbstractOperation> ops) {
                        inOtherProject.add(origin + "#" + seq);
                    }

                    @Override
                    public void abandoned(String origin) {
                        inOtherProject.add("abandoned:" + origin);
                    }

                    @Override
                    public void reset() {
                        inOtherProject.add("reset");
                    }
                });
        SpeculationChannel here = anaTransport.open(projectId(), new SpeculationTransport.Sink() {
            @Override
            public void speculated(String origin, long seq, List<AbstractOperation> ops) {
            }

            @Override
            public void abandoned(String origin) {
            }

            @Override
            public void reset() {
            }
        });
        try {
            here.speculate(typing("D"));
            pause(quietWindow().toMillis());
            assertTrue(inOtherProject.isEmpty(), "another project saw this one's edits: " + inOtherProject);
        } finally {
            here.close();
            elsewhere.close();
        }
    }
}
