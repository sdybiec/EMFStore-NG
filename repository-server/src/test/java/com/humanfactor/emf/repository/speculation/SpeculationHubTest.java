package com.humanfactor.emf.repository.speculation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.transport.Json;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@link SpeculationHub} — the per-project fan-out of uncommitted operations, and the three ways a preview is told to
 * end (offline-client spec §10.6).
 *
 * <p>Headless and container-free: the hub owns no transport, so a capturing {@link SpeculationHub.Sink} is a faithful
 * stand-in for a socket. The Jetty test pins the socket; this pins the rules.
 */
class SpeculationHubTest {

    /** A capturing sink: collects the raw frames the hub handed this connection. */
    private static final class Capture implements SpeculationHub.Sink {
        final List<String> frames = new ArrayList<>();
        boolean closed;

        @Override
        public void frame(String json) {
            frames.add(json);
        }

        @Override
        public void close() {
            closed = true;
        }

        List<String> types() {
            List<String> types = new ArrayList<>();
            for (String frame : frames) {
                types.add((String) Json.parseObject(frame).get("t"));
            }
            return types;
        }

        /** The (origin, seq) of each {@code speculated} frame, as a readable string. */
        List<String> speculated() {
            List<String> seen = new ArrayList<>();
            for (String frame : frames) {
                Map<String, Object> m = Json.parseObject(frame);
                if ("speculated".equals(m.get("t"))) {
                    seen.add(m.get("origin") + "#" + m.get("seq"));
                }
            }
            return seen;
        }

        List<String> abandonedOrigins() {
            List<String> seen = new ArrayList<>();
            for (String frame : frames) {
                Map<String, Object> m = Json.parseObject(frame);
                if ("abandoned".equals(m.get("t"))) {
                    seen.add((String) m.get("origin"));
                }
            }
            return seen;
        }
    }

    private static final Object OPS = List.of(Map.of("type", "attribute"));

    @Test
    void a_peers_speculation_reaches_the_other_editors() {
        SpeculationHub hub = new SpeculationHub();
        Capture ana = new Capture();
        Capture bob = new Capture();
        SpeculationHub.Registration anaReg = hub.join("P", "c1", "ana", ana);
        hub.join("P", "c2", "bob", bob);

        anaReg.speculate(1, OPS);
        anaReg.speculate(2, OPS);

        assertEquals(List.of("ana#1", "ana#2"), bob.speculated());
    }

    /**
     * A newcomer is handed nothing on join, unlike presence.
     *
     * <p>Presence computes an absolute snapshot from hub state and gives it to the joiner at once. There is no
     * equivalent here because the hub stores no peer's in-flight edit — storing it is the thing §10.6 forbids — so a
     * late joiner legitimately starts from empty. Pinned so a later "helpful" catch-up frame has to argue with a test.
     */
    @Test
    void a_newcomer_is_handed_nothing_because_the_hub_stores_nothing() {
        SpeculationHub hub = new SpeculationHub();
        Capture ana = new Capture();
        SpeculationHub.Registration anaReg = hub.join("P", "c1", "ana", ana);
        anaReg.speculate(1, OPS);

        Capture late = new Capture();
        hub.join("P", "c2", "late", late);

        assertEquals(List.of(), late.frames, "nothing to catch up on, and nothing pretending otherwise");
    }

    @Test
    void the_sender_does_not_receive_its_own_speculation() {
        SpeculationHub hub = new SpeculationHub();
        Capture ana = new Capture();
        SpeculationHub.Registration anaReg = hub.join("P", "c1", "ana", ana);

        anaReg.speculate(1, OPS);

        assertEquals(List.of(), ana.frames);
    }

    /**
     * Exclusion is by username, so a user's own second editor is not sent their own stream.
     *
     * <p>This looks like a missing feature and is a deliberate one. A receiver keys previews by origin username, so
     * two streams from one user would interleave onto a single shadow and produce an unending sequence gap — a
     * preview that flickers and shows nothing. Excluding the username makes that state unreachable.
     */
    @Test
    void a_users_second_editor_is_excluded_too_so_two_streams_cannot_collide_on_one_name() {
        SpeculationHub hub = new SpeculationHub();
        Capture window1 = new Capture();
        Capture window2 = new Capture();
        Capture bob = new Capture();
        SpeculationHub.Registration reg1 = hub.join("P", "c1", "ana", window1);
        hub.join("P", "c2", "ana", window2);
        hub.join("P", "c3", "bob", bob);

        reg1.speculate(1, OPS);

        assertEquals(List.of(), window2.frames, "ana's other window is not sent ana's stream");
        assertEquals(List.of("ana#1"), bob.speculated());
    }

    @Test
    void speculation_is_scoped_per_project() {
        SpeculationHub hub = new SpeculationHub();
        Capture inP = new Capture();
        Capture inQ = new Capture();
        SpeculationHub.Registration anaInP = hub.join("P", "c1", "ana", inP);
        hub.join("Q", "c2", "bob", inQ);

        anaInP.speculate(1, OPS);

        assertEquals(List.of(), inQ.frames);
    }

    @Test
    void an_abandon_tells_the_peers_to_drop_the_preview() {
        SpeculationHub hub = new SpeculationHub();
        Capture bob = new Capture();
        SpeculationHub.Registration anaReg = hub.join("P", "c1", "ana", new Capture());
        hub.join("P", "c2", "bob", bob);
        anaReg.speculate(1, OPS);

        anaReg.abandon();

        assertEquals(List.of("ana"), bob.abandonedOrigins());
    }

    /** Abandoning without having speculated says nothing — there is no preview out there to drop. */
    @Test
    void abandoning_without_speculating_is_silent() {
        SpeculationHub hub = new SpeculationHub();
        Capture bob = new Capture();
        SpeculationHub.Registration anaReg = hub.join("P", "c1", "ana", new Capture());
        hub.join("P", "c2", "bob", bob);

        anaReg.abandon();
        anaReg.abandon();

        assertEquals(List.of(), bob.frames);
    }

    /**
     * A closed socket abandons on the editor's behalf — the crash case, and the reason there is no TTL here.
     *
     * <p>Presence heals a half-open socket by expiry: the hub holds the peer's state and simply stops including it.
     * This hub holds nothing to stop including, so if a close did not speak, a crashed editor would leave its preview
     * standing on every other screen until somebody committed.
     */
    @Test
    void a_closed_connection_abandons_on_the_editors_behalf() {
        SpeculationHub hub = new SpeculationHub();
        Capture bob = new Capture();
        SpeculationHub.Registration anaReg = hub.join("P", "c1", "ana", new Capture());
        hub.join("P", "c2", "bob", bob);
        anaReg.speculate(1, OPS);

        anaReg.close();

        assertEquals(List.of("ana"), bob.abandonedOrigins());
        assertEquals(1, hub.connections("P"));
    }

    @Test
    void closing_is_idempotent_and_does_not_abandon_twice() {
        SpeculationHub hub = new SpeculationHub();
        Capture bob = new Capture();
        SpeculationHub.Registration anaReg = hub.join("P", "c1", "ana", new Capture());
        hub.join("P", "c2", "bob", bob);
        anaReg.speculate(1, OPS);

        anaReg.close();
        anaReg.close();

        assertEquals(List.of("ana"), bob.abandonedOrigins());
    }

    /** A refusal is an abandon the server sends on the editor's behalf, so the peers are never left silently stale. */
    @Test
    void a_refused_frame_abandons_rather_than_leaving_the_peers_a_frame_behind() {
        SpeculationHub hub = new SpeculationHub();
        Capture bob = new Capture();
        SpeculationHub.Registration anaReg = hub.join("P", "c1", "ana", new Capture());
        hub.join("P", "c2", "bob", bob);
        anaReg.speculate(1, OPS);

        anaReg.refuse();

        assertEquals(List.of("ana"), bob.abandonedOrigins());
    }

    @Test
    void revoking_read_severs_the_sockets_and_drops_the_preview() {
        SpeculationHub hub = new SpeculationHub();
        Capture ana = new Capture();
        Capture bob = new Capture();
        SpeculationHub.Registration anaReg = hub.join("P", "c1", "ana", ana);
        hub.join("P", "c2", "bob", bob);
        anaReg.speculate(1, OPS);

        hub.disconnect("P", "ana"); // the ACL revocation hook calls this

        assertTrue(ana.closed, "the revoked user's socket is severed");
        assertEquals(List.of("ana"), bob.abandonedOrigins(), "and the peers stop previewing their work");
        assertEquals(1, hub.connections("P"));
    }

    /** Revoking a user who was not mid-edit severs the socket and says nothing about a preview that never existed. */
    @Test
    void revoking_a_user_who_was_not_speculating_says_nothing_to_the_peers() {
        SpeculationHub hub = new SpeculationHub();
        Capture ana = new Capture();
        Capture bob = new Capture();
        hub.join("P", "c1", "ana", ana);
        hub.join("P", "c2", "bob", bob);

        hub.disconnect("P", "ana");

        assertTrue(ana.closed);
        assertEquals(List.of(), bob.frames);
    }

    /**
     * The stream number passes through the hub unchanged.
     *
     * <p>The one thing the hub must not do is renumber. Stamping its own contiguous numbers would make every stream
     * look complete to the receiver and hide a gap that happened upstream — which is the only thing the numbers are
     * for. Here the client sends 1 then 7 and the receiver gets 1 then 7, and acting on it is the receiver's job.
     */
    @Test
    void the_hub_relays_the_clients_numbering_rather_than_imposing_its_own() {
        SpeculationHub hub = new SpeculationHub();
        Capture bob = new Capture();
        SpeculationHub.Registration anaReg = hub.join("P", "c1", "ana", new Capture());
        hub.join("P", "c2", "bob", bob);

        anaReg.speculate(1, OPS);
        anaReg.speculate(7, OPS);

        assertEquals(List.of("ana#1", "ana#7"), bob.speculated(),
                "the gap is the receiver's to notice, so it must survive the hub");
    }

    /** The origin on an outbound frame is the hub's, from the join, never anything a client said. */
    @Test
    void the_origin_is_stamped_by_the_server() {
        SpeculationHub hub = new SpeculationHub();
        Capture bob = new Capture();
        SpeculationHub.Registration anaReg = hub.join("P", "c1", "ana", new Capture());
        hub.join("P", "c2", "bob", bob);

        anaReg.speculate(1, OPS);

        assertEquals("ana", Json.parseObject(bob.frames.get(0)).get("origin"));
        assertFalse(bob.types().isEmpty());
    }
}
