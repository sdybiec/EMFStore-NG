package com.humanfactor.emf.repository.clientkit.jsonld;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Embedded;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Literal;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Node;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Property;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Ref;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Value;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MAttributeMoveOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The change-capturing JSON-LD editor (ADR 0009): each JSON-LD edit emits the exact operation for it, and applying the
 * captured operations to a fresh baseline reproduces the edited document — high fidelity, not a snapshot diff.
 */
class JsonLdEditorTest {

    private static final String SCHEMA = "http://example.org/library";
    private final JsonLdModelMapping mapper = new JsonLdModelMapping(SCHEMA);

    // --- fixture builders ----------------------------------------------------------------------------------------

    private static Property p(String predicate, Value... values) {
        return new Property(predicate, false, List.of(values));
    }

    private static Node node(String id, String type, Property... properties) {
        return new Node(id, type, List.of(properties));
    }

    /** A book with a title, a cross-reference author, and one embedded chapter; plus the author node as a root. */
    private JsonLdDocument baseline() {
        Node chapter = node("urn:ch:1", "Chapter", p("heading", new Literal("Intro")));
        Node book = node("urn:book:1", "Book",
                p("title", new Literal("EMF")),
                p("author", new Ref("urn:person:1")),
                p("chapters", new Embedded(chapter)));
        Node ada = node("urn:person:1", "Person", p("name", new Literal("Ada")));
        return new JsonLdDocument(SCHEMA, List.of(book, ada));
    }

    private static Node rootById(JsonLdDocument doc, String id) {
        return doc.roots().stream().filter(n -> n.id().equals(id)).findFirst().orElseThrow();
    }

    private static Property propNamed(Node node, String predicate) {
        return node.properties().stream().filter(pr -> pr.predicate().equals(predicate)).findFirst().orElseThrow();
    }

    private static LogMessage log() {
        return new LogMessage("scott", Instant.parse("2026-08-16T00:00:00Z"), "edit");
    }

    // --- per-edit capture ----------------------------------------------------------------------------------------

    /**
     * An edit that goes around the editor is caught, rather than committed as a package that omits it.
     *
     * <h2>The weakness this closes, which is the price of recording at the API</h2>
     * Recording at the API is the higher-fidelity half of the trade — a move is recorded as a move, because the
     * method that made it knew — and the other half is that a {@code Project} notifies nobody. An EMF model tells
     * {@code NotificationChangeRecorder} about an edit made by code it never heard of; nothing tells this editor.
     * So a direct mutation was not merely unguarded, it was invisible: the change package still came back
     * well-formed, describing a model that no longer existed, and committing it published a version that did not
     * match the document on disk.
     *
     * <p>Detection is a replay rather than a heuristic — apply what was recorded to the project as it opened, diff
     * that against the project as it is — so what it reports is exact and the exception carries it.
     */
    @Test
    void anEditThatBypassesTheEditorIsCaughtRatherThanSilentlyOmitted() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.setLiteral("urn:book:1", "title", "recorded properly");
        assertEquals(List.of(), editor.unrecordedChanges(), "a session that went through the editor is complete");
        assertEquals(1, editor.changePackage(log()).operations().size());

        // Straight at the model, around the editor — an importer, a bulk repair, a legacy path.
        editor.project().element(JsonLdModelMapping.storedId("urn:book:1"))
                .setAttribute(SCHEMA + "#" + "title", "changed behind the editor's back");

        List<AbstractOperation> unrecorded = editor.unrecordedChanges();
        assertEquals(1, unrecorded.size(), "the bypassing edit is seen, and seen exactly: " + unrecorded);

        UnrecordedChangeException refused = assertThrows(UnrecordedChangeException.class,
                () -> editor.changePackage(log()),
                "a package that does not account for every change must not be handed out");
        assertEquals(unrecorded, refused.unrecorded(), "the exception carries what it found, not just that it did");
        assertTrue(refused.getMessage().contains("reconciledChangePackage"),
                "and names the escape hatch: " + refused.getMessage());
    }

    /**
     * The escape hatch folds the bypassing edit in, and the result still reproduces the edited model.
     *
     * <p>A second method rather than a flag, because the two produce packages of different quality and the choice
     * belongs at the call site: the recorded operations keep their fidelity, the bypassing one is reconstructed by
     * {@link JsonLdSnapshotDiffer} with that differ's coarseness. What it must not lose is correctness, which is
     * what the replay below checks — applying the whole package to the project as it opened has to land on the
     * project as it is.
     */
    @Test
    void theReconciledPackageIsCompleteAndStillReproducesTheModel() {
        Project opened = mapper.toProject(baseline());
        Project replayTarget = opened.copy();
        JsonLdEditor editor = JsonLdEditor.over(mapper, opened);

        editor.setLiteral("urn:book:1", "title", "recorded properly");
        editor.project().element(JsonLdModelMapping.storedId("urn:book:1"))
                .setAttribute(SCHEMA + "#" + "subtitle", "went around the editor");

        ChangePackage reconciled = editor.reconciledChangePackage(log());
        assertEquals(2, reconciled.operations().size(),
                "the recorded edit and the reconstructed one: " + reconciled.operations());

        for (AbstractOperation operation : reconciled.operations()) {
            operation.apply(replayTarget);
        }
        assertEquals(List.of(), JsonLdSnapshotDiffer.diff(replayTarget, editor.project()),
                "replaying the reconciled package on the project as it opened must land on the project as it is");
    }

    @Test
    void setLiteralEmitsOneAttributeOperationAndUpdatesTheDocument() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.setLiteral("urn:book:1", "title", "EMF, 2nd ed.");

        assertEquals(1, editor.operationCount(), "one logical edit -> one operation (not a whole-document diff)");
        assertInstanceOf(AttributeOperation.class, editor.operations().get(0));
        Node book = rootById(editor.document(), "urn:book:1");
        assertEquals("EMF, 2nd ed.", ((Literal) propNamed(book, "title").values().get(0)).value());
    }

    @Test
    void setReferenceEmitsaSingleReferenceOperation() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.setReference("urn:book:1", "author", "urn:person:2");

        assertInstanceOf(SingleReferenceOperation.class, editor.operations().get(0));
        Node book = rootById(editor.document(), "urn:book:1");
        assertEquals("urn:person:2", ((Ref) propNamed(book, "author").values().get(0)).id());
    }

    @Test
    void addAndRemoveReferenceEmitMultiReferenceOperations() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.addReference("urn:book:1", "related", "urn:person:1");
        editor.addReference("urn:book:1", "related", "urn:person:2");
        editor.removeReference("urn:book:1", "related", "urn:person:1");

        assertEquals(3, editor.operationCount());
        assertTrue(editor.operations().stream().allMatch(op -> op instanceof MultiReferenceOperation));
        Node book = rootById(editor.document(), "urn:book:1");
        assertEquals(List.of("urn:person:2"),
                propNamed(book, "related").values().stream().map(v -> ((Ref) v).id()).toList());
    }

    @Test
    void addChildCreatesaContainedNodeAndRecordsCreatePlusEdge() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        String id = editor.addChild("urn:book:1", "chapters",
                node("urn:ch:2", "Chapter", p("heading", new Literal("Core"))));

        assertEquals("urn:ch:2", id);
        assertEquals(2, editor.operationCount(), "a create + a containment-edge add");
        assertInstanceOf(CreateDeleteOperation.class, editor.operations().get(0));
        assertInstanceOf(MultiReferenceOperation.class, editor.operations().get(1));
        Node book = rootById(editor.document(), "urn:book:1");
        List<String> chapterHeadings = propNamed(book, "chapters").values().stream()
                .map(v -> ((Literal) propNamed(((Embedded) v).node(), "heading").values().get(0)).value())
                .map(String.class::cast).sorted().toList();
        assertEquals(List.of("Core", "Intro"), chapterHeadings);
    }

    @Test
    void removeDeletesTheNodeAndDetachesItFromtheOwner() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.remove("urn:ch:1");

        // a detach (MultiReference remove on the owner) + a delete (CreateDelete).
        assertEquals(2, editor.operationCount());
        Node book = rootById(editor.document(), "urn:book:1");
        assertTrue(book.properties().stream().noneMatch(pr -> pr.predicate().equals("chapters")),
                "the sole chapter was removed, so the containment property is gone");
    }

    @Test
    void reservedFeaturesAndNodesCannotBeEdited() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        assertThrows(IllegalArgumentException.class, () -> editor.setLiteral("urn:book:1", "@vellum:owner", "x"));
        assertThrows(IllegalArgumentException.class, () -> editor.setLiteral("@vellum:document-root", "p", "x"));
    }

    // --- many-valued attributes ----------------------------------------------------------------------------------

    private static List<Object> literalsOf(Node node, String predicate) {
        return propNamed(node, predicate).values().stream().map(v -> ((Literal) v).value()).toList();
    }

    @Test
    void addLiteralBuildsanOrderedManyValuedAttribute() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.addLiteral("urn:book:1", "keywords", "ecore");
        editor.addLiteral("urn:book:1", "keywords", "mof");

        Node book = rootById(editor.document(), "urn:book:1");
        assertTrue(propNamed(book, "keywords").ordered(), "a JSON array attribute is ordered");
        assertEquals(List.of("ecore", "mof"), literalsOf(book, "keywords"));
        assertTrue(editor.operations().stream().anyMatch(op -> op instanceof MultiAttributeOperation));
    }

    @Test
    void addLiteralMigratesanExistingSingleScalarIntoTheList() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.addLiteral("urn:book:1", "title", "2nd ed."); // title started as a single scalar "EMF"

        Node book = rootById(editor.document(), "urn:book:1");
        assertEquals(List.of("EMF", "2nd ed."), literalsOf(book, "title"), "the scalar migrates in ahead of the new value");
        assertTrue(propNamed(book, "title").ordered(), "the migrated attribute becomes an ordered array");
    }

    @Test
    void removeLiteralDropsFromtheListOrClearsaScalar() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.addLiteral("urn:book:1", "keywords", "a");
        editor.addLiteral("urn:book:1", "keywords", "b");
        editor.removeLiteral("urn:book:1", "keywords", "a");          // from the many-valued list
        editor.removeLiteral("urn:book:1", "title", "EMF");           // a single scalar of that value

        Node book = rootById(editor.document(), "urn:book:1");
        assertEquals(List.of("b"), literalsOf(book, "keywords"));
        assertTrue(book.properties().stream().noneMatch(p -> p.predicate().equals("title")), "the scalar was cleared");
    }

    @Test
    void moveLiteralReordersWithinTheAttribute() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.addLiteral("urn:book:1", "keywords", "a");
        editor.addLiteral("urn:book:1", "keywords", "b");
        editor.addLiteral("urn:book:1", "keywords", "c");
        editor.moveLiteral("urn:book:1", "keywords", "c", 0);

        assertInstanceOf(MAttributeMoveOperation.class, editor.operations().get(editor.operationCount() - 1));
        assertEquals(List.of("c", "a", "b"), literalsOf(rootById(editor.document(), "urn:book:1"), "keywords"));
    }

    @Test
    void setLiteralResetsaManyValuedAttributeBackToaSingleScalar() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.addLiteral("urn:book:1", "keywords", "a");
        editor.addLiteral("urn:book:1", "keywords", "b");
        editor.setLiteral("urn:book:1", "keywords", "only"); // must clear the list, not leave dual storage

        Node book = rootById(editor.document(), "urn:book:1");
        assertEquals(List.of("only"), literalsOf(book, "keywords"));
        assertFalse(propNamed(book, "keywords").ordered(), "a single scalar is unordered again");
    }

    // --- mixed literal/node predicates ---------------------------------------------------------------------------

    /** The kind of each value in a predicate's interleaving: 'L' for a literal, 'N' for a node value (ref/embedded). */
    private static String shapeOf(Node node, String predicate) {
        StringBuilder shape = new StringBuilder();
        for (Value v : propNamed(node, predicate).values()) {
            shape.append(v instanceof Literal ? 'L' : 'N');
        }
        return shape.toString();
    }

    @Test
    void appendsInterleavedLiteralsAndReferencesUnderOnePredicate() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        // build "notes" = [ literal, ref, literal ] under a single predicate.
        editor.appendMixedLiteral("urn:book:1", "notes", "draft");
        editor.appendMixedReference("urn:book:1", "notes", "urn:person:1");
        editor.appendMixedLiteral("urn:book:1", "notes", "review");

        Node book = rootById(editor.document(), "urn:book:1");
        assertEquals("LNL", shapeOf(book, "notes"), "the literal/node interleaving is preserved");
        List<Value> notes = propNamed(book, "notes").values();
        assertEquals("draft", ((Literal) notes.get(0)).value());
        assertEquals("urn:person:1", ((Ref) notes.get(1)).id());
        assertEquals("review", ((Literal) notes.get(2)).value());
    }

    @Test
    void appendingaReferenceToaScalarLiteralTurnsItMixed() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        // "title" starts as a single scalar literal "EMF"; appending a node value makes it a mixed [literal, ref].
        editor.appendMixedReference("urn:book:1", "title", "urn:person:1");

        Node book = rootById(editor.document(), "urn:book:1");
        assertEquals("LN", shapeOf(book, "title"));
        assertEquals("EMF", ((Literal) propNamed(book, "title").values().get(0)).value());
        assertEquals("urn:person:1", ((Ref) propNamed(book, "title").values().get(1)).id());
    }

    @Test
    void singleKindAppendsDelegateToThePlainEdits() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.appendMixedLiteral("urn:book:1", "kw", "a");   // no node values -> a plain many-valued attribute
        editor.appendMixedReference("urn:book:1", "rel", "urn:person:1"); // no literals -> a plain reference set

        Node book = rootById(editor.document(), "urn:book:1");
        assertEquals("L", shapeOf(book, "kw"));
        assertEquals("N", shapeOf(book, "rel"));
        // neither carries a mixed shape: they read back as a pure attribute / pure reference.
        assertTrue(propNamed(book, "kw").values().get(0) instanceof Literal);
        assertTrue(propNamed(book, "rel").values().get(0) instanceof Ref);
    }

    @Test
    void removeMixedAtDropsTheValueAtaPositionAndFixesTheShape() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.appendMixedLiteral("urn:book:1", "notes", "draft");
        editor.appendMixedReference("urn:book:1", "notes", "urn:person:1");
        editor.appendMixedLiteral("urn:book:1", "notes", "review");
        editor.removeMixedAt("urn:book:1", "notes", 1); // remove the ref in the middle

        Node book = rootById(editor.document(), "urn:book:1");
        assertEquals("LL", shapeOf(book, "notes"));
        assertEquals(List.of("draft", "review"),
                propNamed(book, "notes").values().stream().map(v -> ((Literal) v).value()).toList());
    }

    @Test
    void mixedPredicateEditsReplayExactly() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.appendMixedReference("urn:book:1", "title", "urn:person:1"); // scalar -> mixed [literal, ref]
        editor.appendMixedLiteral("urn:book:1", "notes", "draft");
        editor.appendMixedReference("urn:book:1", "notes", "urn:person:1");
        editor.appendMixedLiteral("urn:book:1", "notes", "review");
        editor.removeMixedAt("urn:book:1", "notes", 0);

        ChangePackage changes = editor.changePackage(log());
        Project replay = mapper.toProject(baseline());
        changes.apply(replay);

        assertEquals(editor.document().canonical(), mapper.toModel(replay).canonical(),
                "mixed-predicate construction and trimming reproduce exactly through the operation stream");
    }

    // --- tagged (language / datatype) literals -------------------------------------------------------------------

    private static final String XSD_DATE = "http://www.w3.org/2001/XMLSchema#date";

    @Test
    void setTaggedLiteralCarriesaLanguageOrDatatypeTag() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.setTaggedLiteral("urn:person:1", "name", new Literal("Ada", null, "en"));
        editor.setTaggedLiteral("urn:book:1", "published", new Literal("2026-08-16", XSD_DATE, null));

        Literal name = (Literal) propNamed(rootById(editor.document(), "urn:person:1"), "name").values().get(0);
        assertEquals("Ada", name.value());
        assertEquals("en", name.language());
        assertNull(name.datatype());

        Literal published = (Literal) propNamed(rootById(editor.document(), "urn:book:1"), "published").values().get(0);
        assertEquals("2026-08-16", published.value());
        assertEquals(XSD_DATE, published.datatype());
        assertNull(published.language());
    }

    @Test
    void addTaggedLiteralBuildsaManyValuedAttributeOfTaggedLiterals() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.addTaggedLiteral("urn:book:1", "altTitle", new Literal("EMF", null, "en"));
        editor.addTaggedLiteral("urn:book:1", "altTitle", new Literal("EMF", null, "fr"));

        List<Literal> alts = propNamed(rootById(editor.document(), "urn:book:1"), "altTitle").values()
                .stream().map(Literal.class::cast).toList();
        assertEquals(List.of("en", "fr"), alts.stream().map(Literal::language).toList());
    }

    @Test
    void removeTaggedLiteralMatchesOntheTag() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.addTaggedLiteral("urn:book:1", "altTitle", new Literal("EMF", null, "en"));
        editor.addTaggedLiteral("urn:book:1", "altTitle", new Literal("EMF", null, "fr"));
        editor.removeTaggedLiteral("urn:book:1", "altTitle", new Literal("EMF", null, "en")); // same text, different tag

        List<Literal> alts = propNamed(rootById(editor.document(), "urn:book:1"), "altTitle").values()
                .stream().map(Literal.class::cast).toList();
        assertEquals(List.of("fr"), alts.stream().map(Literal::language).toList(), "the en-tagged value is gone, fr stays");
    }

    @Test
    void appendMixedTaggedLiteralInterleavesaTaggedLiteralWithaReference() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.appendMixedTaggedLiteral("urn:book:1", "notes", new Literal("brouillon", null, "fr"));
        editor.appendMixedReference("urn:book:1", "notes", "urn:person:1");

        List<Value> notes = propNamed(rootById(editor.document(), "urn:book:1"), "notes").values();
        assertEquals("brouillon", ((Literal) notes.get(0)).value());
        assertEquals("fr", ((Literal) notes.get(0)).language());
        assertEquals("urn:person:1", ((Ref) notes.get(1)).id());
    }

    @Test
    void taggedLiteralEditsReplayExactly() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.setTaggedLiteral("urn:person:1", "name", new Literal("Ada", null, "en"));
        editor.addTaggedLiteral("urn:book:1", "published", new Literal("2026-08-16", XSD_DATE, null));
        editor.appendMixedTaggedLiteral("urn:book:1", "notes", new Literal("brouillon", null, "fr"));
        editor.appendMixedReference("urn:book:1", "notes", "urn:person:1");

        ChangePackage changes = editor.changePackage(log());
        Project replay = mapper.toProject(baseline());
        changes.apply(replay);

        assertEquals(editor.document().canonical(), mapper.toModel(replay).canonical(),
                "tagged literals store and read back through the ordinary operation stream");
    }

    // --- the correctness proof: captured operations reproduce the edits exactly ----------------------------------

    @Test
    void aBatchOfEditsReplaysOntoaFreshBaselineToTheIdenticalDocument() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());

        editor.addRoot(node("urn:person:2", "Person", p("name", new Literal("Ed"))));
        editor.setLiteral("urn:book:1", "title", "EMF, 2nd ed.");
        editor.setReference("urn:book:1", "author", "urn:person:2");
        editor.addReference("urn:book:1", "related", "urn:person:1");
        editor.addReference("urn:book:1", "related", "urn:person:2");
        editor.addChild("urn:book:1", "chapters", node("urn:ch:2", "Chapter", p("heading", new Literal("Core"))));
        editor.remove("urn:ch:1");

        ChangePackage changes = editor.changePackage(log());

        // Replay the captured operations onto a fresh projection of the same baseline...
        Project replay = mapper.toProject(baseline());
        changes.apply(replay);

        // ...and the result must equal the live edited document, order-insensitively (the canonical form).
        assertEquals(editor.document().canonical(), mapper.toModel(replay).canonical(),
                "the captured operations reproduce the edited state exactly — high-fidelity capture, not a diff");
    }

    @Test
    void manyValuedAttributeEditsAlsoReplayExactly() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());

        editor.addLiteral("urn:book:1", "keywords", "ecore");
        editor.addLiteral("urn:book:1", "keywords", "mof");
        editor.addLiteral("urn:book:1", "title", "2nd ed."); // scalar -> list migration
        editor.moveLiteral("urn:book:1", "keywords", "mof", 0);
        editor.removeLiteral("urn:book:1", "keywords", "ecore");

        ChangePackage changes = editor.changePackage(log());
        Project replay = mapper.toProject(baseline());
        changes.apply(replay);

        assertEquals(editor.document().canonical(), mapper.toModel(replay).canonical(),
                "migration + add + move + remove on many-valued attributes all reproduce exactly");
    }

    @Test
    void theReversedChangePackageUndoesTheEditsBackToTheBaseline() {
        JsonLdEditor editor = JsonLdEditor.open(mapper, baseline());
        editor.setLiteral("urn:book:1", "title", "EMF, 2nd ed.");
        editor.addChild("urn:book:1", "chapters", node("urn:ch:2", "Chapter", p("heading", new Literal("Core"))));
        ChangePackage changes = editor.changePackage(log());

        Project project = mapper.toProject(baseline());
        changes.apply(project);
        changes.reverse().apply(project); // undo

        assertEquals(mapper.toModel(mapper.toProject(baseline())).canonical(), mapper.toModel(project).canonical(),
                "applying then reversing the change package returns to the baseline");
    }
}
