package com.humanfactor.emf.repository.clientkit.realtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.sync.OperationRenderer;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link SpeculativeView} — §10.6's rebase for display, and the signal it exists to produce: a peer's in-progress
 * edit <em>colliding</em> with the local pending edits, visible before the peer commits.
 */
class SpeculativeViewTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final ModelElementId SHELF = ModelElementId.fromString("shelf");

    /** A project holding one book titled "orig", with {@code local} applied on top (as a workspace would be). */
    private static InMemoryProject workspaceWith(List<AbstractOperation> local) {
        InMemoryProject project = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", "orig");
        project.addElement(book);
        ModelElement shelf = ModelElement.create(SHELF, "Shelf");
        shelf.setAttribute("name", "A");
        project.addElement(shelf);
        for (AbstractOperation op : local) {
            op.apply(project);
        }
        return project;
    }

    private static Object titleOf(com.humanfactor.emf.repository.model.Project project) {
        return project.element(BOOK).getAttribute("title");
    }

    @Test
    void a_peer_with_nothing_in_flight_has_nothing_to_show() {
        SpeculativeView view = SpeculativeView.of("ana", workspaceWith(List.of()), List.of(), List.of());

        assertEquals(SpeculativeView.Outcome.NONE, view.outcome());
        assertTrue(view.isEmpty());
        assertTrue(view.preview().isEmpty());
        assertEquals("", view.summary(OperationRenderer.basic()));
    }

    /**
     * The ordinary case: the peer is editing something the local user is not, so it rebases cleanly and the preview
     * holds both changes.
     */
    @Test
    void a_clean_rebase_previews_the_peers_edit_on_top_of_the_local_one() {
        List<AbstractOperation> local = List.of(new AttributeOperation(SHELF, "name", "A", "A-renamed"));
        InMemoryProject workspace = workspaceWith(local);
        List<AbstractOperation> speculation = List.of(new AttributeOperation(BOOK, "title", "orig", "Dune"));

        SpeculativeView view = SpeculativeView.of("ana", workspace, local, speculation);

        assertEquals(SpeculativeView.Outcome.CLEAN, view.outcome());
        assertFalse(view.collides());
        assertEquals("Dune", titleOf(view.preview().orElseThrow()), "the peer's uncommitted edit is in the preview");
        assertEquals("A-renamed", view.preview().orElseThrow().element(SHELF).getAttribute("name"),
                "and the local pending edit survived the rebase, which is what §10.6 asks for");
    }

    /**
     * <b>The signal this class exists for.</b> Both sides are setting the same feature of the same element, so the
     * peer's in-progress edit cannot stand beside the local one — and the user learns that now rather than at the
     * peer's commit.
     *
     * <p>Presence can never say this. Presence says "ana is on this element"; two people can sit on one element all
     * day without conflicting, and two people editing different features of it do not conflict either. Only running
     * the merge says whether these particular changes collide.
     */
    @Test
    void a_collision_with_the_local_pending_edits_is_reported_before_the_peer_commits() {
        List<AbstractOperation> local = List.of(new AttributeOperation(BOOK, "title", "orig", "mine"));
        InMemoryProject workspace = workspaceWith(local);
        List<AbstractOperation> speculation = List.of(new AttributeOperation(BOOK, "title", "orig", "theirs"));

        SpeculativeView view = SpeculativeView.of("ana", workspace, local, speculation);

        assertEquals(SpeculativeView.Outcome.COLLIDES, view.outcome());
        assertTrue(view.collides());
        assertEquals(1, view.collisions().size(), "the decision names both sides' operations");
        assertEquals(local, view.collisions().get(0).localOperations());
    }

    /**
     * On a collision there is no rebased state, and the view says so rather than handing back the un-rebased project.
     *
     * <p>{@code Merger} leaves the workspace untouched on abort, so the copy is simply the project as it already was.
     * Returning it as a "preview" would render as a preview in which the peer's edit had silently vanished — a
     * confident, wrong picture, which is the failure mode this whole channel is arranged to avoid.
     */
    @Test
    void a_collision_offers_no_preview_rather_than_a_preview_the_peers_edit_vanished_from() {
        List<AbstractOperation> local = List.of(new AttributeOperation(BOOK, "title", "orig", "mine"));
        InMemoryProject workspace = workspaceWith(local);
        List<AbstractOperation> speculation = List.of(new AttributeOperation(BOOK, "title", "orig", "theirs"));

        SpeculativeView view = SpeculativeView.of("ana", workspace, local, speculation);

        assertTrue(view.preview().isEmpty());
    }

    /** With no local pending edits there is nothing to collide with, so any speculation rebases cleanly. */
    @Test
    void with_no_local_edits_the_peers_change_is_simply_previewed() {
        InMemoryProject workspace = workspaceWith(List.of());
        List<AbstractOperation> speculation = List.of(new AttributeOperation(BOOK, "title", "orig", "Dune"));

        SpeculativeView view = SpeculativeView.of("ana", workspace, List.of(), speculation);

        assertEquals(SpeculativeView.Outcome.CLEAN, view.outcome());
        assertEquals("Dune", titleOf(view.preview().orElseThrow()));
    }

    /**
     * The caller's project is never touched — the preview runs on a copy.
     *
     * <p>The assertion that matters most in the file. A rebase for display that mutated the workspace would be an
     * <em>edit</em> performed on a user's behalf by a peer's keystroke, and it would be persisted by the next commit.
     */
    @Test
    void the_callers_project_is_never_mutated() {
        List<AbstractOperation> local = List.of(new AttributeOperation(SHELF, "name", "A", "A-renamed"));
        InMemoryProject workspace = workspaceWith(local);
        List<AbstractOperation> speculation = List.of(new AttributeOperation(BOOK, "title", "orig", "Dune"));

        SpeculativeView.of("ana", workspace, local, speculation);

        assertEquals("orig", titleOf(workspace), "the peer's speculative edit did not reach the real workspace");
        assertEquals("A-renamed", workspace.element(SHELF).getAttribute("name"), "and the local edit is untouched");
    }

    /** And it is not mutated on the collision path either, where the merge aborts part-way. */
    @Test
    void the_callers_project_is_not_mutated_on_a_collision_either() {
        List<AbstractOperation> local = List.of(new AttributeOperation(BOOK, "title", "orig", "mine"));
        InMemoryProject workspace = workspaceWith(local);
        List<AbstractOperation> speculation = List.of(new AttributeOperation(BOOK, "title", "orig", "theirs"));

        SpeculativeView.of("ana", workspace, local, speculation);

        assertEquals("mine", titleOf(workspace));
    }

    /**
     * The decorated rows are an operation's whole footprint, not just its named subject.
     *
     * <p>A reference operation is where the two sources diverge, which is why the fixture is one: setting
     * {@code book.shelf} names {@code book} as its {@code modelElementId()} and involves <em>both ends</em>. A user
     * looking at the shelf row needs to know ana is about to move a book onto it, and
     * {@code modelElementId()} alone would leave that row undecorated — the failure a decoration exists to avoid.
     *
     * <p>Written this way after the first version used a single-element {@code CreateDeleteOperation}, for which
     * {@code modelElementId()} <em>is</em> the created element: the two sources agreed, the injection that swapped
     * one for the other left this test green, and the assertion was about nothing.
     */
    @Test
    void the_touched_elements_are_an_operations_whole_footprint() {
        List<AbstractOperation> speculation = List.of(
                new SingleReferenceOperation(BOOK, "shelf", null, SHELF));

        SpeculativeView view = SpeculativeView.of("ana", workspaceWith(List.of()), List.of(), speculation);

        assertEquals(BOOK, speculation.get(0).modelElementId(), "the operation names only the book");
        assertTrue(view.touches(BOOK), "so the book row is decorated");
        assertTrue(view.touches(SHELF),
                "and so is the far end, which modelElementId() alone would have missed: " + view.touchedElements());
        assertFalse(view.touches(ModelElementId.fromString("unrelated")));
    }

    /** A created element is decorated too — the common case, and the one that keeps the above from being the only one. */
    @Test
    void a_created_element_is_decorated() {
        ModelElement fresh = ModelElement.create(ModelElementId.fromString("chapter-1"), "Chapter");

        SpeculativeView view = SpeculativeView.of("ana", workspaceWith(List.of()), List.of(),
                List.of(new CreateDeleteOperation(fresh, false)));

        assertTrue(view.touches(ModelElementId.fromString("chapter-1")), "" + view.touchedElements());
    }

    @Test
    void the_touched_elements_are_distinct_and_in_first_seen_order() {
        List<AbstractOperation> speculation = List.of(
                new AttributeOperation(BOOK, "title", "orig", "a"),
                new AttributeOperation(SHELF, "name", "A", "B"),
                new AttributeOperation(BOOK, "title", "a", "b"));

        SpeculativeView view = SpeculativeView.of("ana", workspaceWith(List.of()), List.of(), speculation);

        assertEquals(List.of(BOOK, SHELF), view.touchedElements());
    }

    /**
     * The summary is present progressive, and says so because nothing has happened yet.
     *
     * <p>"ana edited the title" would send a user looking for a change that does not exist and may never — the peer
     * can abandon. The collision is in the same line rather than a tooltip, because it is the part that changes what
     * the user does next.
     */
    @Test
    void the_summary_names_the_peer_and_the_change_in_the_present_progressive() {
        List<AbstractOperation> speculation = List.of(new AttributeOperation(BOOK, "title", "orig", "Dune"));

        String summary = SpeculativeView.of("ana", workspaceWith(List.of()), List.of(), speculation)
                .summary(OperationRenderer.basic());

        assertTrue(summary.startsWith("ana is editing: "), summary);
        assertFalse(summary.contains("edited"), "nothing has happened yet: " + summary);
    }

    @Test
    void the_summary_marks_a_collision_in_the_line_itself() {
        List<AbstractOperation> local = List.of(new AttributeOperation(BOOK, "title", "orig", "mine"));
        List<AbstractOperation> speculation = List.of(new AttributeOperation(BOOK, "title", "orig", "theirs"));

        String summary = SpeculativeView.of("ana", workspaceWith(local), local, speculation)
                .summary(OperationRenderer.basic());

        assertTrue(summary.contains("collides with your changes"), summary);
    }

    /** Each operation gets a label, through the renderer the rest of the workbench's trees already use. */
    @Test
    void every_speculative_operation_is_described_once_through_the_shared_renderer() {
        List<AbstractOperation> speculation = List.of(
                new AttributeOperation(BOOK, "title", "orig", "a"),
                new AttributeOperation(SHELF, "name", "A", "B"));

        List<String> labels = SpeculativeView.of("ana", workspaceWith(List.of()), List.of(), speculation)
                .describe(OperationRenderer.basic());

        assertEquals(2, labels.size());
        assertFalse(labels.get(0).isBlank());
        assertFalse(labels.get(1).isBlank());
    }

    /** {@link SpeculativeView#none} is the shape a host uses for a peer it knows about but has no stream from. */
    @Test
    void the_none_view_is_inert() {
        SpeculativeView none = SpeculativeView.none("bob");

        assertEquals("bob", none.origin());
        assertTrue(none.isEmpty());
        assertFalse(none.collides());
        assertEquals(List.of(), none.touchedElements());
        assertFalse(none.touches(BOOK));
    }
}
