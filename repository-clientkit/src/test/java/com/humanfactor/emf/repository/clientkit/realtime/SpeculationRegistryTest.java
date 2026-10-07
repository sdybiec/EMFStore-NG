package com.humanfactor.emf.repository.clientkit.realtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link SpeculationRegistry} — one {@link SpeculativeShadow} per peer, and the rule a per-shadow state machine
 * cannot hold: <b>a stream with a gap in it is not shown</b> (offline-client spec §10.6).
 *
 * <p>The gap tests are the reason this class exists. Everything else here is bookkeeping that the shadow already
 * models; the gap rule is the one place where showing something is worse than showing nothing, because an incomplete
 * edit renders as a complete, plausible, wrong one.
 */
class SpeculationRegistryTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book-1");

    private static List<AbstractOperation> ops(String... values) {
        List<AbstractOperation> ops = new ArrayList<>();
        for (String value : values) {
            ops.add(new AttributeOperation(BOOK, "title", null, value));
        }
        return List.copyOf(ops);
    }

    @Test
    void a_stream_accumulates_in_order() {
        SpeculationRegistry registry = new SpeculationRegistry();

        assertTrue(registry.speculated("P", "ana", 1, ops("D")));
        assertTrue(registry.speculated("P", "ana", 2, ops("Du")));
        assertTrue(registry.speculated("P", "ana", 3, ops("Dun")));

        assertEquals(3, registry.preview("P", "ana").size());
        assertEquals(SpeculativeShadow.State.SPECULATING, registry.stateOf("P", "ana"));
    }

    /**
     * The assertion this class exists for: a missing frame drops the preview instead of appending past it.
     *
     * <p>Appending would show the peer's edit with its middle removed — "Dun" after "D" with the keystroke between
     * them gone — which is not a stale preview but a <em>fabricated</em> one.
     */
    @Test
    void a_gap_drops_the_preview_rather_than_showing_a_partial_edit() {
        SpeculationRegistry registry = new SpeculationRegistry();
        registry.speculated("P", "ana", 1, ops("D"));
        registry.speculated("P", "ana", 2, ops("Du"));

        assertFalse(registry.speculated("P", "ana", 4, ops("Dune")), "frame 3 never arrived");

        assertEquals(List.of(), registry.preview("P", "ana"));
        assertNull(registry.stateOf("P", "ana"), "the shadow is gone, not merely stalled");
    }

    /** And the frames after a gap do not rebuild it, because they are not a stream start either. */
    @Test
    void frames_after_a_gap_do_not_resume_the_stream() {
        SpeculationRegistry registry = new SpeculationRegistry();
        registry.speculated("P", "ana", 1, ops("D"));
        registry.speculated("P", "ana", 3, ops("Dun")); // gap: dropped

        assertFalse(registry.speculated("P", "ana", 4, ops("Dune")));
        assertFalse(registry.speculated("P", "ana", 5, ops("Dune!")));
        assertEquals(List.of(), registry.preview("P", "ana"));
    }

    /**
     * {@code seq == 1} is the one legitimate discontinuity: the peer abandoned and started again.
     *
     * <p>It must restart rather than be read as a gap, because the {@code abandoned} frame that would have explained
     * the discontinuity may be exactly the frame that was lost — which is the case where treating it as a gap would
     * leave a user permanently unable to see that peer's edits.
     */
    @Test
    void a_stream_restarting_at_one_replaces_whatever_was_there() {
        SpeculationRegistry registry = new SpeculationRegistry();
        registry.speculated("P", "ana", 1, ops("D"));
        registry.speculated("P", "ana", 2, ops("Du"));

        assertTrue(registry.speculated("P", "ana", 1, ops("X")), "a fresh stream, not a gap");

        assertEquals(1, registry.preview("P", "ana").size(), "the old stream's ops are gone, not appended to");
    }

    /** A frame for a peer we have never heard from, mid-stream, is not shown — we never saw the start. */
    @Test
    void a_mid_stream_frame_from_an_unknown_peer_is_not_shown() {
        SpeculationRegistry registry = new SpeculationRegistry();

        assertFalse(registry.speculated("P", "bob", 5, ops("Dune")));
        assertEquals(List.of(), registry.preview("P", "bob"));
    }

    @Test
    void peers_are_independent_and_so_are_projects() {
        SpeculationRegistry registry = new SpeculationRegistry();
        registry.speculated("P", "ana", 1, ops("A"));
        registry.speculated("P", "bob", 1, ops("B"));
        registry.speculated("Q", "ana", 1, ops("Q"));

        registry.speculated("P", "ana", 3, ops("gap")); // drops ana's P stream only

        assertEquals(List.of(), registry.preview("P", "ana"));
        assertEquals(1, registry.preview("P", "bob").size(), "bob's preview is untouched by ana's gap");
        assertEquals(1, registry.preview("Q", "ana").size(), "and so is ana's in another project");
        assertEquals(List.of("bob"), new ArrayList<>(registry.previewsIn("P").keySet()));
    }

    @Test
    void an_abandon_drops_the_preview_with_no_trace() {
        SpeculationRegistry registry = new SpeculationRegistry();
        registry.speculated("P", "ana", 1, ops("D"));

        registry.abandoned("P", "ana");

        assertEquals(List.of(), registry.preview("P", "ana"));
        assertNull(registry.stateOf("P", "ana"));
        assertTrue(registry.previewsIn("P").isEmpty());
    }

    /** Abandoning a peer that has no preview is a no-op, not an error — an abandon can legitimately arrive twice. */
    @Test
    void abandoning_an_absent_preview_is_a_no_op() {
        SpeculationRegistry registry = new SpeculationRegistry();
        registry.abandoned("P", "nobody");
        registry.speculated("P", "ana", 1, ops("D"));
        registry.abandoned("P", "ana");
        registry.abandoned("P", "ana");

        assertEquals(List.of(), registry.preview("P", "ana"));
    }

    /**
     * Reconcile-on-commit replaces the speculation with what the server actually recorded, and removes the shadow.
     *
     * <p>Removal is the half that is easy to get wrong. The authoritative change is about to be applied for real by
     * the update path, so a shadow left standing as an overlay would render the same change twice — once as a
     * preview and once as the model.
     */
    @Test
    void a_commit_replaces_the_speculation_with_the_authoritative_change_and_removes_the_shadow() {
        SpeculationRegistry registry = new SpeculationRegistry();
        registry.speculated("P", "ana", 1, ops("guess-1"));
        registry.speculated("P", "ana", 2, ops("guess-2"));

        List<AbstractOperation> authoritative = ops("what-the-server-recorded");
        List<AbstractOperation> reconciled = registry.reconcile("P", "ana", authoritative);

        assertEquals(authoritative, reconciled, "the committed change wins over the preview, which may have differed");
        assertNull(registry.stateOf("P", "ana"), "the overlay is gone so the change is not rendered twice");
        assertEquals(List.of(), registry.preview("P", "ana"));
    }

    /**
     * Reconciling a peer with no live preview still returns the authoritative change.
     *
     * <p>This is the common case rather than an edge one: most commits arrive from peers whose speculation was never
     * seen — speculation was off, the stream was dropped by a gap, or the commit came from another node. A caller
     * must get the same answer either way, or the commit path would need to know whether a preview happened to exist.
     */
    @Test
    void reconciling_without_a_preview_still_returns_the_authoritative_change() {
        SpeculationRegistry registry = new SpeculationRegistry();

        assertEquals(ops("real"), registry.reconcile("P", "never-previewed", ops("real")));
    }

    @Test
    void drop_all_clears_a_project_which_is_what_a_reconnect_does() {
        SpeculationRegistry registry = new SpeculationRegistry();
        registry.speculated("P", "ana", 1, ops("A"));
        registry.speculated("P", "bob", 1, ops("B"));
        registry.speculated("Q", "cal", 1, ops("C"));

        registry.dropAll("P");

        assertTrue(registry.previewsIn("P").isEmpty());
        assertEquals(1, registry.preview("Q", "cal").size(), "another project's previews are not touched");
    }

    @Test
    void the_sink_drives_the_registry_for_one_project() {
        SpeculationRegistry registry = new SpeculationRegistry();
        SpeculationTransport.Sink sink = registry.sinkFor("P");

        sink.speculated("ana", 1, ops("D"));
        assertEquals(1, registry.preview("P", "ana").size());

        sink.abandoned("ana");
        assertEquals(List.of(), registry.preview("P", "ana"));

        sink.speculated("bob", 1, ops("B"));
        sink.reset();
        assertTrue(registry.previewsIn("P").isEmpty(), "a reset drops every preview in the project");
    }

    /** A listener sees every change, including the ones that are a removal rather than an advance. */
    @Test
    void listeners_are_told_which_peer_changed() {
        SpeculationRegistry registry = new SpeculationRegistry();
        List<String> seen = new ArrayList<>();
        registry.addListener((project, origin) -> seen.add(project + "/" + origin));

        registry.speculated("P", "ana", 1, ops("D"));
        registry.speculated("P", "ana", 9, ops("gap")); // a drop is a change too
        registry.abandoned("P", "ana");                 // already gone — nothing to report

        assertEquals(List.of("P/ana", "P/ana"), seen);
    }

    /** A throwing listener does not break frame delivery — previews are advisory, like presence. */
    @Test
    void a_throwing_listener_cannot_break_delivery() {
        SpeculationRegistry registry = new SpeculationRegistry();
        registry.addListener((project, origin) -> {
            throw new IllegalStateException("badly behaved UI");
        });

        assertTrue(registry.speculated("P", "ana", 1, ops("D")));
        assertEquals(1, registry.preview("P", "ana").size());
    }
}
