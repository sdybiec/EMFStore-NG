package com.humanfactor.emf.repository.clientkit.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.realtime.SpeculationManager;
import com.humanfactor.emf.repository.clientkit.realtime.SpeculativeView;
import com.humanfactor.emf.repository.clientkit.sync.OperationRenderer;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * <b>The display, driven end to end with no server and no toolkit.</b> Two {@link SpeculationManager}s over one
 * {@link InMemorySpeculationHub}, each with a real {@link ProjectSpace}: ana types, and what bob can show about it —
 * the §10.6 rebase, the rows to decorate, the collision — is asserted here (ADR 0006 phase 5).
 *
 * <p>This test is the reason {@code SpeculationManager} takes a narrow {@code Editable} rather than a
 * {@code ProjectSpaceView} and takes its transport as a parameter. {@code PresenceManager}, which it otherwise
 * mirrors, takes the view and constructs its own transport — and has no test at all, in any module. The
 * orchestration is where the publishing rule lives, so leaving it untested would leave the interesting half of the
 * display unproven.
 *
 * <p>Every observation is awaited. Opening a channel is deliberately off the caller's thread (the production
 * handshake blocks), so an assertion made immediately after an edit is asserting against a race rather than against
 * the component — which is how the first draft of this file managed to fail eleven of its own cases.
 */
class SpeculationManagerHeadlessTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final ModelElementId SHELF = ModelElementId.fromString("shelf");

    /** A client object used only as the connection identity; the in-memory transport never dials it. */
    private static final RepositoryHttpClient CLIENT =
            new RepositoryHttpClient(URI.create("http://localhost:1"), HttpClient.newHttpClient());

    private final InMemorySpeculationHub hub = new InMemorySpeculationHub();
    private final List<Peer> peers = new ArrayList<>();

    @AfterEach
    void closeManagers() {
        peers.forEach(peer -> peer.manager.close());
    }

    /** Poll until {@code condition} holds, or fail. */
    private static void await(BooleanSupplier condition, String what) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            pause();
        }
        fail("never became true within 5s: " + what);
    }

    /** Give a would-be event a window to arrive, and fail if it does. */
    private static void awaitNothing(BooleanSupplier mustStayFalse, String what) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500);
        while (System.nanoTime() < deadline) {
            if (mustStayFalse.getAsBoolean()) {
                fail("should not have happened: " + what);
            }
            pause();
        }
    }

    private static void pause() {
        try {
            Thread.sleep(5);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    /** One participant: a project space of their own, a manager over the shared hub, and a settable world. */
    private final class Peer {
        private final String username;
        private final ProjectSpace space;
        private final SpeculationManager manager;
        private volatile boolean enabled = true;
        private volatile boolean connected = true;
        private volatile boolean open = true;

        Peer(String username) {
            this.username = username;
            this.space = new ProjectSpace("P", baseProject());
            this.manager = new SpeculationManager(this::world, client -> hub.transportFor(username));
            peers.add(this);
            manager.resync();
            // The channel opens on a background thread; waiting for it here keeps every case below about the feature.
            await(() -> hub.isJoined("P", username), username + "'s channel never joined the hub");
        }

        private SpeculationManager.World world() {
            return new SpeculationManager.World(connected ? CLIENT : null, true,
                    List.of(new SpeculationManager.Editable("P", open ? space : null)), enabled, username);
        }

        void type(String title) {
            space.record(new AttributeOperation(BOOK, "title",
                    space.project().element(BOOK).getAttribute("title"), title));
        }

        void rename(String shelfName) {
            space.record(new AttributeOperation(SHELF, "name",
                    space.project().element(SHELF).getAttribute("name"), shelfName));
        }

        SpeculativeView viewOf(String origin) {
            return manager.viewOf("P", origin);
        }

        int previewSize(String origin) {
            return manager.previews().preview("P", origin).size();
        }

        Object previewedTitle(String origin) {
            return viewOf(origin).preview().map(p -> p.element(BOOK).getAttribute("title")).orElse(null);
        }
    }

    private static InMemoryProject baseProject() {
        InMemoryProject project = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", "orig");
        project.addElement(book);
        ModelElement shelf = ModelElement.create(SHELF, "Shelf");
        shelf.setAttribute("name", "A");
        project.addElement(shelf);
        return project;
    }

    /**
     * The whole feature in one case: ana types, and bob can say who is editing, what they are changing, and where.
     *
     * <p>Nothing told ana's manager to publish — recording the operation did, through the {@code ProjectSpace} change
     * listener. That is what makes this a display rather than a dialog.
     */
    @Test
    void what_one_peer_types_becomes_a_view_the_other_can_paint() {
        Peer bob = new Peer("bob");
        Peer ana = new Peer("ana");

        ana.type("Dune");

        await(() -> bob.manager.speculatingIn("P").equals(List.of("ana")), "bob never saw ana editing");
        SpeculativeView view = bob.viewOf("ana");
        assertEquals(SpeculativeView.Outcome.CLEAN, view.outcome());
        assertEquals("Dune", view.preview().orElseThrow().element(BOOK).getAttribute("title"));
        assertTrue(view.touches(BOOK), "the book row is the one to decorate");
        assertTrue(view.summary(OperationRenderer.basic()).startsWith("ana is editing: "));
    }

    /** Successive keystrokes extend the stream, so the preview grows rather than restarting. */
    @Test
    void successive_edits_extend_the_same_stream() {
        Peer bob = new Peer("bob");
        Peer ana = new Peer("ana");

        ana.type("D");
        ana.type("Du");
        ana.type("Dune");

        await(() -> bob.previewSize("ana") == 3, "three increments, not three restarts — a restart leaves one");
        assertEquals("Dune", bob.previewedTitle("ana"));
    }

    /** A peer does not preview their own edit. */
    @Test
    void a_peer_does_not_see_their_own_edit() {
        Peer ana = new Peer("ana");
        Peer bob = new Peer("bob");

        ana.type("Dune");

        await(() -> !bob.viewOf("ana").isEmpty(), "bob never saw it, so the negative below would be vacuous");
        assertEquals(List.of(), ana.manager.speculatingIn("P"));
        assertTrue(ana.viewOf("ana").isEmpty());
    }

    /**
     * The collision, which is what this display can say and presence cannot.
     *
     * <p>Both are setting the same feature of the same element. Bob learns now, from a decoration, that ana's
     * in-progress change and his own cannot both stand — before either has committed anything.
     */
    @Test
    void a_collision_with_the_local_pending_edits_is_visible_before_either_commits() {
        Peer bob = new Peer("bob");
        Peer ana = new Peer("ana");

        bob.type("mine");
        ana.type("theirs");

        await(() -> bob.viewOf("ana").collides(), "bob never saw the collision");
        SpeculativeView view = bob.viewOf("ana");
        assertTrue(view.summary(OperationRenderer.basic()).contains("collides with your changes"));
        assertTrue(view.preview().isEmpty(), "and there is no rebased state to paint");
    }

    /** Editing different elements does not collide, even though both are mid-edit in the same project. */
    @Test
    void editing_different_elements_does_not_collide() {
        Peer bob = new Peer("bob");
        Peer ana = new Peer("ana");

        bob.rename("A-mine");
        ana.type("Dune");

        await(() -> bob.viewOf("ana").outcome() == SpeculativeView.Outcome.CLEAN,
                "bob's view of ana never went clean: " + bob.viewOf("ana").outcome());
    }

    /**
     * A commit ends the stream, so the peers' preview goes away rather than standing as a change already landed.
     *
     * <p>Clearing the pending list does not fire the {@code ProjectSpace} edit listener — a commit is not an edit —
     * so the trigger is the host's {@code resync()}, which the workbench calls on every workspace change. Asserted
     * because an orchestration that only published on keystrokes would leave a committed change previewed forever.
     */
    @Test
    void a_commit_ends_the_stream_and_the_preview_goes_away() {
        Peer bob = new Peer("bob");
        Peer ana = new Peer("ana");
        ana.type("Dune");
        await(() -> !bob.viewOf("ana").isEmpty(), "bob never saw the edit");

        ana.space.clearPending();
        ana.manager.resync();

        await(() -> bob.viewOf("ana").isEmpty(), "the preview is dropped with no trace, as §10.6 promises");
        assertEquals(List.of(), bob.manager.speculatingIn("P"));
    }

    /**
     * An undo shortens the pending list, which is not an extension of what was published — so the stream restarts
     * carrying what is still pending.
     *
     * <p>The peers see the shorter edit, not the longer one they were shown. A manager that only ever appended would
     * leave a keystroke on every other screen that the author had taken back.
     */
    @Test
    void an_undo_restarts_the_stream_from_what_is_still_pending() {
        Peer bob = new Peer("bob");
        Peer ana = new Peer("ana");
        ana.type("D");
        ana.type("Du");
        await(() -> bob.previewSize("ana") == 2, "bob never saw both keystrokes");

        ana.space.replacePending(List.of(ana.space.pendingOperations().get(0))); // took the second keystroke back
        ana.manager.resync();

        await(() -> bob.previewSize("ana") == 1, "the peers see what is still pending, not what was");
        assertEquals("D", bob.previewedTitle("ana"));
    }

    /**
     * <b>The case a length check would miss entirely.</b> The pending list is rewritten in place at the same length,
     * so "has it grown?" says no and nothing would be published — leaving every peer previewing operations that no
     * longer exist, with the stream numbering perfectly contiguous so the gap rule could never catch it.
     *
     * <p>Hence the prefix check rather than a length check. Here ana's one pending operation is replaced by a
     * different one of the same length, and bob must end up showing the new one.
     */
    @Test
    void a_pending_list_rewritten_in_place_restarts_the_stream_rather_than_publishing_nothing() {
        Peer bob = new Peer("bob");
        Peer ana = new Peer("ana");
        ana.type("first");
        await(() -> "first".equals(bob.previewedTitle("ana")), "bob never saw the first version");

        // Same count, different content — exactly what canonizePending can produce.
        ana.space.replacePending(List.of(new AttributeOperation(BOOK, "title", "orig", "rewritten")));
        ana.manager.resync();

        await(() -> "rewritten".equals(bob.previewedTitle("ana")),
                "a length check would have left 'first' on bob's screen forever");
        assertEquals(1, bob.previewSize("ana"));
    }

    /**
     * Participation is one flag, and turning it off stops both halves.
     *
     * <p>A receive-only mode would let a client watch everyone's drafts while publishing none of its own, so the flag
     * covers both directions deliberately. Here ana stops participating: her stream ends for bob, and she also stops
     * seeing his.
     */
    @Test
    void turning_participation_off_stops_publishing_and_showing_together() {
        Peer bob = new Peer("bob");
        Peer ana = new Peer("ana");
        ana.type("Dune");
        bob.type("mine-too");
        await(() -> !bob.viewOf("ana").isEmpty(), "bob never saw ana");
        await(() -> !ana.viewOf("bob").isEmpty(), "ana never saw bob");

        ana.enabled = false;
        ana.manager.resync();

        await(() -> bob.viewOf("ana").isEmpty(), "ana stopped publishing");
        assertTrue(ana.viewOf("bob").isEmpty(), "and stopped receiving, because it is one flag");
    }

    /**
     * A project the host has not opened publishes nothing — a preview feature must not open one.
     *
     * <p>Opening a project space reads a snapshot and costs real time and memory. Doing it so that somebody else can
     * watch you type would be a side effect out of all proportion to the feature.
     */
    @Test
    void a_project_that_is_not_open_publishes_nothing() {
        Peer bob = new Peer("bob");
        Peer ana = new Peer("ana");
        ana.open = false;   // checked out, not opened
        ana.manager.resync();

        ana.type("Dune");   // recorded in the space, but the host does not expose it as open

        awaitNothing(() -> !bob.viewOf("ana").isEmpty(), "an unopened project published its pending edits");
        assertEquals(List.of(), bob.manager.speculatingIn("P"));
    }

    /**
     * And a receiver whose own project is closed reports the peer without claiming a rebase it cannot compute.
     *
     * <p>{@code speculatingIn} still names ana — a project-level "ana is editing" survives — while {@code viewOf} is
     * empty, because there is no local project to rebase against and nothing on screen to decorate. The two questions
     * are answered separately on purpose.
     */
    @Test
    void a_receiver_with_no_open_project_reports_the_peer_but_offers_no_rebase() {
        Peer bob = new Peer("bob");
        Peer ana = new Peer("ana");
        ana.type("Dune");
        await(() -> bob.manager.speculatingIn("P").equals(List.of("ana")), "bob never saw ana editing");

        bob.open = false;
        bob.manager.resync();

        assertEquals(List.of("ana"), bob.manager.speculatingIn("P"), "the peer is still known to be editing");
        assertTrue(bob.viewOf("ana").isEmpty(), "but there is nothing to rebase against");
    }

    /** A disconnect drops everything: previews from the old connection are from before a gap nobody can see across. */
    @Test
    void a_disconnect_drops_every_preview() {
        Peer bob = new Peer("bob");
        Peer ana = new Peer("ana");
        ana.type("Dune");
        await(() -> !bob.viewOf("ana").isEmpty(), "bob never saw the edit");

        bob.connected = false;
        bob.manager.resync();

        assertTrue(bob.viewOf("ana").isEmpty());
        assertEquals(List.of(), bob.manager.speculatingIn("P"));
    }

    /** The per-row query: only the peers whose edit reaches that element. */
    @Test
    void views_at_an_element_are_the_peers_whose_edit_reaches_it() {
        Peer bob = new Peer("bob");
        Peer ana = new Peer("ana");

        ana.type("Dune");

        await(() -> bob.manager.viewsAt("P", BOOK).size() == 1, "the book row was never decorated");
        assertEquals(List.of(), bob.manager.viewsAt("P", SHELF));
    }

    /** A listener is told when a peer's preview changes, which is what a view binds its refresh to. */
    @Test
    void a_listener_is_notified_when_a_preview_changes() {
        Peer bob = new Peer("bob");
        Peer ana = new Peer("ana");
        AtomicInteger notifications = new AtomicInteger();
        bob.manager.addListener(notifications::incrementAndGet);

        ana.type("Dune");

        await(() -> notifications.get() >= 1, "the host had no way to know it should repaint");
    }

    /** Every view in a project, which is what a project-level decoration iterates. */
    @Test
    void views_in_a_project_cover_every_peer_mid_edit() {
        Peer cal = new Peer("cal");
        Peer ana = new Peer("ana");
        Peer bob = new Peer("bob");

        ana.type("Dune");
        bob.rename("A-bob");

        await(() -> cal.manager.viewsIn("P").size() == 2, "cal saw " + cal.manager.speculatingIn("P"));
        assertEquals(List.of("ana", "bob"), cal.manager.speculatingIn("P"));
    }
}
