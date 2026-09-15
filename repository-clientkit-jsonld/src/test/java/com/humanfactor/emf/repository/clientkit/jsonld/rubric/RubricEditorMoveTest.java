package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdEditor;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The guarded move: {@link RubricEditor#move} rejects a destination the schema does not allow, before anything is
 * applied.
 *
 * <h2>The guard that only this layer can make</h2>
 * {@link JsonLdEditor#move} is metamodel-agnostic — it moves a reference edge and rewrites the ownership
 * back-pointer to match — and it cannot ask whether the destination feature <em>owns</em> what it points at,
 * because a generic JSON-LD document carries no schema. That is the same reason Rubric records ownership per
 * element rather than by feature name.
 *
 * <p>So moving a node into a plain cross-reference is well formed to the neutral editor and wrong: the node comes
 * out claiming {@code @vellum:owner} through a feature that does not own it, and the delete cascade,
 * {@link RubricContainmentPolicy} and the containment invariants all then read a cross-link as a container. The
 * rubric can say so at the point of the mistake, which is what this facade is for.
 */
class RubricEditorMoveTest {

    /**
     * Note the explicit {@code bounds} on every multi-valued feature. A Rubric {@code ref} with no bounds is
     * <b>single-valued</b>, and the lift clamps a second child away at ingress rather than refusing it — measured
     * here by writing the schema without them first and watching one of two books vanish.
     */
    private static final Rubric RUBRIC = RubricParser.parse("""
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/shelf/1",
              "classes": {
                "Shelf": { "features": {
                  "name":    { "attr": "string" },
                  "books":   { "ref": "Book", "containment": true, "bounds": [0, -1] },
                  "slot":    { "ref": "Book", "containment": true, "bounds": [0, 1] },
                  "display": { "ref": "Book", "containment": true, "readOnly": true, "bounds": [0, -1] },
                  "nearby":  { "ref": "Book" },
                  "staff":   { "ref": "Writer", "containment": true, "bounds": [0, -1] } } },
                "Book":   { "features": { "title": { "attr": "string" } } },
                "Writer": { "features": { "name":  { "attr": "string" } } } } }""");

    /** Two shelves; the first holds both books, the second holds one in its single-slot feature. */
    private static final String INSTANCE = """
            [ { "@id": "s1", "type": "Shelf", "name": "Fiction",
                "books": [ { "@id": "b1", "type": "Book", "title": "one" },
                           { "@id": "b2", "type": "Book", "title": "two" } ] },
              { "@id": "s2", "type": "Shelf", "name": "Classics",
                "slot":  { "@id": "b3", "type": "Book", "title": "three" } },
              { "@id": "w1", "type": "Writer", "name": "Ada" } ]""";

    private static RubricEditor editor() {
        Project project = RubricProjectLift.toProject(INSTANCE, RUBRIC);
        return RubricEditor.over(RUBRIC, JsonLdEditor.over(new JsonLdModelMapping(RUBRIC.id()), project));
    }

    private static ModelElementId id(String nodeId) {
        return ModelElementId.fromString(nodeId);
    }

    private static List<String> refs(RubricEditor ed, String nodeId, String feature) {
        return ed.project().element(id(nodeId)).references(feature).stream().map(ModelElementId::value).toList();
    }

    @Test
    void aMoveIntoADeclaredContainmentFeatureIsAllowed() {
        RubricEditor ed = editor();

        assertDoesNotThrow(() -> ed.move("b2", "s2", "books"));

        assertEquals(List.of("b1"), refs(ed, "s1", "books"));
        assertEquals(List.of("b2"), refs(ed, "s2", "books"));
        assertEquals("s2", ed.project().element(id("b2")).getAttribute("@vellum:owner"),
                "and the guarded path still rewrites the back-pointer — the guard is a check, not a second recording");
        assertEquals(1, ed.editor().operationCount(), "one composite, exactly as the neutral editor records it");
    }

    @Test
    void aMoveIntoACrossReferenceIsRejected() {
        RubricEditor ed = editor();

        RubricEditException rejected = assertThrows(RubricEditException.class, () -> ed.move("b2", "s2", "nearby"));

        assertEquals("not-containment", rejected.violation().code());
        assertEquals(List.of("b1", "b2"), refs(ed, "s1", "books"), "nothing moved");
        assertEquals(List.of(), refs(ed, "s2", "nearby"), "and nothing was linked either");
        assertEquals("s1", ed.project().element(id("b2")).getAttribute("@vellum:owner"),
                "the back-pointer is untouched, which is the thing the guard exists to protect");
        assertEquals(0, ed.editor().operationCount());
        assertEquals(List.of(), ed.editor().unrecordedChanges(), "and the project was not half-edited");
    }

    @Test
    void aMoveOfTheWrongTypeIsRejected() {
        RubricEditor ed = editor();

        RubricEditException rejected = assertThrows(RubricEditException.class, () -> ed.move("w1", "s1", "books"));

        assertEquals("type-mismatch", rejected.violation().code());
        assertEquals(0, ed.editor().operationCount());
    }

    @Test
    void aMovePastTheUpperBoundIsRejected() {
        RubricEditor ed = editor();

        RubricEditException rejected = assertThrows(RubricEditException.class, () -> ed.move("b1", "s2", "slot"));

        assertEquals("multiplicity", rejected.violation().code());
        assertEquals(List.of("b3"), refs(ed, "s2", "slot"), "the one it already held is still the only one");
        assertEquals(0, ed.editor().operationCount());
    }

    @Test
    void aMoveIntoAReadOnlyFeatureIsRejected() {
        RubricEditor ed = editor();

        RubricEditException rejected = assertThrows(RubricEditException.class, () -> ed.move("b1", "s2", "display"));

        assertEquals("read-only", rejected.violation().code());
        assertEquals(0, ed.editor().operationCount());
    }

    @Test
    void anUndeclaredDestinationPassesThroughUnguarded() {
        RubricEditor ed = editor();

        // 'archive' is not in the rubric, so the facade has nothing to check and the neutral editor runs. Lenient by
        // design, and the same posture the lift and the validator take for an undeclared feature.
        assertDoesNotThrow(() -> ed.move("b2", "s2", "archive"));

        assertEquals(List.of("b2"), refs(ed, "s2", "archive"));
        assertEquals(1, ed.editor().operationCount());
    }

    @Test
    void theNeutralEditorsOwnRefusalsStillApplyThroughTheGuardedSeam() {
        RubricEditor ed = editor();

        // The cycle guard lives in JsonLdEditor and is not re-implemented here; the facade must not swallow it.
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> ed.move("s1", "b1", "books"));

        assertEquals(true, refused.getMessage().contains("its own containment subtree"), refused.getMessage());
        assertEquals(0, ed.editor().operationCount());
    }
}
