package com.humanfactor.emf.repository.clientkit.jsonld;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Embedded;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Literal;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Node;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Property;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Value;
import com.humanfactor.emf.repository.integrity.SingleContainerConstraint;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Moving a node between owners records one {@link ReparentOperation} — plus the back-pointer rewrite that, in
 * Rubric, is the other half of what a move <em>is</em>.
 *
 * <h2>The verb did not exist</h2>
 * {@link JsonLdEditor} could create a child under an owner and delete one, and had no way to move a node from one
 * container to another at all. Its own javadoc has always said the API recorder's advantage is that "a move is
 * recorded as a move because the method that made it knew it was a move" — which was true of reordering a list and
 * not available for the move that matters, because the only route was delete-and-recreate under the new owner: a
 * new id, a lost subtree, and a history saying the node was destroyed.
 *
 * <h2>Why the composite</h2>
 * Rubric records containment as a back-pointer on the child ({@code @vellum:owner} / {@code @vellum:ownerFeature}),
 * because a generic JSON-LD document has no schema to answer "is this predicate containment?" by name. Move the
 * edge without rewriting the back-pointer and the child claims an owner that no longer holds it — so every reader
 * of that claim, the delete cascade included, goes on believing the old parent. The two are recorded as one
 * composite so a merge cannot keep one without the other, and so the disagreement is graded once rather than twice.
 */
class JsonLdMoveIsAReparentTest {

    private static final String SCHEMA = "http://example.org/library";
    private final JsonLdModelMapping mapper = new JsonLdModelMapping(SCHEMA);

    private static Property p(String predicate, Value... values) {
        return new Property(predicate, false, List.of(values));
    }

    private static Node node(String id, String type, Property... properties) {
        return new Node(id, type, List.of(properties));
    }

    /** Two books; the first owns two chapters, the second owns none. */
    private JsonLdEditor seeded() {
        Node one = node("urn:ch:1", "Chapter", p("heading", new Literal("Intro")));
        Node two = node("urn:ch:2", "Chapter", p("heading", new Literal("Middle")));
        Node bookA = node("urn:book:a", "Book",
                p("title", new Literal("Volume A")),
                p("chapters", new Embedded(one), new Embedded(two)));
        Node bookB = node("urn:book:b", "Book", p("title", new Literal("Volume B")));
        return JsonLdEditor.open(mapper, new JsonLdDocument(SCHEMA, List.of(bookA, bookB)));
    }

    private static ModelElementId id(String nodeId) {
        return JsonLdModelMapping.storedId(nodeId);
    }

    private static List<ModelElementId> chaptersOf(Project project, String bookId) {
        return project.element(id(bookId)).references("chapters");
    }

    @Test
    void movingAChapterBetweenBooksIsOneCompositeHoldingOneReparent() {
        JsonLdEditor editor = seeded();

        editor.move("urn:ch:2", "urn:book:b", "chapters");

        List<AbstractOperation> ops = editor.operations();
        assertEquals(1, ops.size(), "one recorded edit, not a delete and a create: " + ops);
        CompositeOperation composite = assertInstanceOf(CompositeOperation.class, ops.get(0));
        assertEquals(3, composite.subOperations().size(), "the move, and the two halves of the back-pointer");

        ReparentOperation move = assertInstanceOf(ReparentOperation.class, composite.subOperations().get(0));
        assertEquals(id("urn:ch:2"), move.child());
        assertEquals(id("urn:book:a"), move.oldParent());
        assertEquals("chapters", move.oldFeature());
        assertEquals(1, move.oldIndex());
        assertEquals(id("urn:book:b"), move.newParent());
        assertEquals("chapters", move.newFeature());
        assertEquals(0, move.newIndex());
    }

    @Test
    void theBackPointerMovesWithTheEdge() {
        JsonLdEditor editor = seeded();

        editor.move("urn:ch:2", "urn:book:b", "chapters");

        ModelElement chapter = editor.project().element(id("urn:ch:2"));
        assertEquals(id("urn:book:b").value(), chapter.getAttribute("@vellum:owner"),
                "the child's recorded owner follows the edge — without this, the delete cascade and the containment "
                        + "policy both still believe the old book owns it");
        assertEquals("chapters", chapter.getAttribute("@vellum:ownerFeature"));

        List<AbstractOperation> subs = ((CompositeOperation) editor.operations().get(0)).subOperations();
        AttributeOperation owner = assertInstanceOf(AttributeOperation.class, subs.get(1));
        assertEquals(id("urn:book:a").value(), owner.oldValue(), "recorded with the value it replaced, so it reverses");
        assertEquals(id("urn:book:b").value(), owner.newValue());
    }

    @Test
    void theProjectAndTheRecordingAgree() {
        JsonLdEditor editor = seeded();

        editor.move("urn:ch:2", "urn:book:b", "chapters");

        assertEquals(List.of(id("urn:ch:1")), chaptersOf(editor.project(), "urn:book:a"));
        assertEquals(List.of(id("urn:ch:2")), chaptersOf(editor.project(), "urn:book:b"));
        assertEquals(List.of(), editor.unrecordedChanges(),
                "the editor's own replay check: applying what was recorded to the project as it opened reproduces "
                        + "the project as it is, so the composite accounts for the whole edit and nothing else");
    }

    @Test
    void theMovedNodeKeepsItsIdentityAndItsSubtree() {
        JsonLdEditor editor = seeded();
        String grandchild = editor.addChild("urn:ch:2", "notes",
                node("urn:note:1", "Note", p("body", new Literal("see also"))));

        editor.move("urn:ch:2", "urn:book:b", "chapters");

        Project project = editor.project();
        assertTrue(project.contains(id("urn:ch:2")), "the node survives — a move is not a delete and a re-create");
        assertEquals("Middle", project.element(id("urn:ch:2")).getAttribute("heading"));
        assertEquals(List.of(id(grandchild)), project.element(id("urn:ch:2")).references("notes"),
                "and its own subtree came with it, because containment is a property of the edge");
        assertEquals(id("urn:ch:2").value(), project.element(id(grandchild)).getAttribute("@vellum:owner"),
                "the grandchild's owner is unchanged: only the moved node's edge moved");
        assertEquals(List.of(), editor.unrecordedChanges());
    }

    @Test
    void movingWhereItAlreadyIsRecordsNothing() {
        JsonLdEditor editor = seeded();

        editor.move("urn:ch:2", "urn:book:a", "chapters");

        assertEquals(0, editor.operationCount(),
                "a redundant move must not enter a history as a decision two authors can disagree about");
    }

    @Test
    void movingIntoItsOwnSubtreeIsRefused() {
        JsonLdEditor editor = seeded();
        editor.addChild("urn:ch:2", "notes", node("urn:note:1", "Note", p("body", new Literal("x"))));
        int before = editor.operationCount();

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> editor.move("urn:ch:2", "urn:note:1", "children"));

        assertTrue(refused.getMessage().contains("its own containment subtree"), refused.getMessage());
        assertEquals(before, editor.operationCount(), "nothing recorded");
        assertEquals(List.of(), editor.unrecordedChanges(), "and nothing half-applied to the project either");
    }

    @Test
    void movingAnUnownedRootIsRefused() {
        JsonLdEditor editor = seeded();
        String root = editor.addRoot(node("urn:loose:1", "Note", p("body", new Literal("x"))));
        ModelElement element = editor.project().element(id(root));
        element.setAttribute("@vellum:owner", null);

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> editor.move(root, "urn:book:b", "chapters"));

        assertTrue(refused.getMessage().contains("records no owner"), refused.getMessage());
    }

    @Test
    void movingOutOfAMixedPredicateIsRefusedRatherThanCorrupted() {
        Node para = node("urn:para:1", "Paragraph");
        JsonLdEditor editor = JsonLdEditor.open(mapper, new JsonLdDocument(SCHEMA, List.of(
                node("urn:book:b", "Book", p("title", new Literal("Volume B"))),
                para)));
        String bold = editor.addChild("urn:para:1", "content",
                node("urn:bold:1", "Bold", p("text", new Literal("very"))));
        editor.appendMixedLiteral("urn:para:1", "content", "a ");

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> editor.move(bold, "urn:book:b", "chapters"));

        assertTrue(refused.getMessage().contains("@vellum:shape:"), refused.getMessage());
        assertTrue(refused.getMessage().contains("removeMixedAt"),
                "and it says what to use instead — the interleaving is real content, not an obstacle to route around");
        assertEquals(List.of(), editor.unrecordedChanges());
    }

    /**
     * The point of all of it: two authors moving one chapter into two different books are asked <b>once</b>, and
     * the merged state leaves the chapter in one book.
     *
     * <p>Before the verb existed this was not merely ungraded, it was unreachable — there was no way to move a
     * node at all. The nearest thing an author could do was delete and re-create under the new owner, which two
     * actors doing concurrently produces two different ids for what the author thinks is one chapter.
     *
     * <p>One decision and not two is what the composite buys. The strategy grades a composite by flattening it and
     * taking the worst sub-conflict, so the reparent pair and the {@code @vellum:owner} pair are two edges between
     * the same two top-level operations — one connected component, one question.
     */
    @Test
    void twoAuthorsMovingOneChapterAreAskedOnce() {
        JsonLdEditor mine = seeded();
        Project base = mine.project().copy();
        JsonLdEditor theirs = JsonLdEditor.over(mapper, base.copy());

        mine.move("urn:ch:2", "urn:book:b", "chapters");
        theirs.move("urn:ch:2", "urn:book:a", "appendix");

        MergeResult result = new Merger().merge(mine.project(), new ArrayList<>(mine.operations()),
                theirs.operations(), new PreferLocalPolicy());

        assertTrue(result.isMerged());
        assertEquals(1, result.decisions().size(),
                "one disagreement, asked once — not once for the edge and again for the back-pointer: "
                        + result.decisions());

        Project merged = mine.project();
        assertEquals(List.of(id("urn:ch:2")), chaptersOf(merged, "urn:book:b"), "the policy kept the local side");
        assertEquals(List.of(), merged.element(id("urn:book:a")).references("appendix"));
        assertEquals(List.of(id("urn:ch:1")), chaptersOf(merged, "urn:book:a"));
        assertEquals(id("urn:book:b").value(), merged.element(id("urn:ch:2")).getAttribute("@vellum:owner"),
                "and the back-pointer agrees with the edge that won — a merge that kept one without the other "
                        + "would leave the chapter in book B while every containment reader believed book A");

        assertEquals(List.of(), new SingleContainerConstraint(
                        ContainmentPolicy.of(Set.of("chapters", "appendix", "notes"))).check(merged),
                "and the state invariant has nothing to report");
    }
}
