package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdEditor;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping;
import com.humanfactor.emf.repository.integrity.IntegrityChecker;
import com.humanfactor.emf.repository.integrity.ReferentialIntegrityConstraint;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A delete takes the children a Rubric <b>feature map</b> contains, and a delete of such a child takes the entry
 * that held it.
 *
 * <h2>The hole this closes, and why nothing noticed it</h2>
 * {@code JsonLdEditor.collectOwnedSubtree} walked {@code allReferences()} and nothing else, so containment held in a
 * feature map was invisible to it — and Rubric's grammar uses that shape deliberately, for mixed content
 * ({@code {"bold": {"ref": "Bold", "containment": true}}}). Deleting the owner therefore left its contained children
 * in the project, reachable from nothing.
 *
 * <p><b>That state raises no alarm.</b> An element with no container is a <em>root</em>, and a root is legal — a
 * beheaded subtree and a legitimate top-level element are the same state, which is exactly what
 * {@code ContainmentAcyclicConstraint} records as the limit of any single-state invariant. So the orphans were not a
 * violation of anything and no check could have reported them. The symmetric case is louder and was equally broken:
 * deleting the child left the owner's entry pointing at an element that no longer existed, which
 * {@link ReferentialIntegrityConstraint} <em>does</em> catch — it simply had no test reaching the shape.
 *
 * <h2>Two independent causes, either sufficient</h2>
 * The walk was one. The other was in the lift: {@code RubricProjectLift.graft} builds a contained child by mapping it
 * as its own little document and grafting the result in, so the child came out carrying the back-pointer that
 * sub-document gave it — {@code owner = @vellum:document-root}, {@code ownerFeature = @vellum:contains} — naming a
 * synthetic root that is not in the project at all. Fixing only the walk would have found the child and then refused
 * to claim it, since ownership is checked against those attributes; fixing only the back-pointer would have left the
 * walk unable to see a feature map. Both had to go, which is why this test asserts the ownership attributes directly
 * as well as the outcome.
 */
class RubricFeatureMapDeleteTest {

    private static final Rubric RUBRIC = RubricParser.parse("""
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/doc/1",
              "classes": {
                "Doc":       { "features": {
                  "body": { "ref": "Paragraph", "containment": true, "many": true } } },
                "Paragraph": { "features": {
                  "content": { "featureMap": {
                    "text":     { "attr": "string" },
                    "bold":     { "ref": "Bold",     "containment": true },
                    "cite":     { "ref": "Source" },
                    "note":     { "any": "##local" } } } } },
                "Bold":      { "features": { "weight": { "attr": "int" } } },
                "Source":    { "features": { "url":    { "attr": "string" } } },
                "Note":      { "features": { "msg":    { "attr": "string" } } } } }""");

    /**
     * One paragraph mixing text, a contained bold run, an open-content note, and a <b>cross</b>-reference to a
     * source that lives outside it. The cross-reference is the control: it must survive the paragraph's deletion,
     * because pointing at something is not owning it.
     */
    private static final String INSTANCE = """
            { "@id": "d1", "type": "Doc",
              "body": [
                { "@id": "p1", "type": "Paragraph",
                  "content": [
                    { "text": "The " },
                    { "bold": { "@id": "b1", "type": "Bold", "weight": 700 } },
                    { "note": { "@id": "n1", "type": "Note", "msg": "aside" } },
                    { "cite": { "$ref": "s1" } },
                    { "text": " fox." } ] },
                { "@id": "p2", "type": "Paragraph" } ],
              "cite": { "$ref": "s1" } }""";

    private static ModelElementId id(String s) {
        return ModelElementId.fromString(s);
    }

    private static Project lifted() {
        Project project = RubricProjectLift.toProject(INSTANCE, RUBRIC);
        // The cross-reference target is a peer, not a child: added as a root so the paragraph merely points at it.
        JsonLdEditor seed = JsonLdEditor.over(new JsonLdModelMapping(RUBRIC.id()), project);
        seed.addRoot(new com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Node(
                "s1", "Source", List.of()));
        return project;
    }

    private static JsonLdEditor editorOver(Project project) {
        return JsonLdEditor.over(new JsonLdModelMapping(RUBRIC.id()), project);
    }

    private static String problems(Project project) {
        return new IntegrityChecker(new ReferentialIntegrityConstraint()).check(project).toString();
    }

    // Spelled out rather than imported: the constants are package-private to the neutral mapping, and widening
    // production visibility so a test can name them is the wrong trade. `JsonLdEditorTest` writes them literally too.
    private static final String OWNER = "@vellum:owner";
    private static final String OWNER_FEATURE = "@vellum:ownerFeature";

    @Test
    void aContainedChildOfAFeatureMapRecordsTheRealOwnerAndFeature() {
        Project project = lifted();

        assertEquals("p1", project.element(id("b1")).getAttribute(OWNER),
                "the bold run is owned by the paragraph whose feature map holds it, not by a synthetic root");
        assertEquals("content", project.element(id("b1")).getAttribute(OWNER_FEATURE),
                "and by the feature-map feature it sits in, which is what the subtree walk matches on");
        assertEquals("p1", project.element(id("n1")).getAttribute(OWNER),
                "open content is containment too — a wildcard member owns what it holds");
    }

    @Test
    void deletingTheOwnerTakesEveryChildItsFeatureMapContains() {
        Project project = lifted();
        editorOver(project).remove("p1");

        assertFalse(project.contains(id("p1")));
        assertFalse(project.contains(id("b1")), "the contained bold run went with the paragraph that held it");
        assertFalse(project.contains(id("n1")), "and so did the open-content note");
        assertTrue(project.contains(id("s1")),
                "but the cross-referenced source is a peer, not a child, and survives");
        assertTrue(project.contains(id("p2")), "the sibling paragraph is untouched");
        assertEquals("[]", problems(project), "nothing dangles after the cascade");
    }

    @Test
    void deletingAContainedChildTakesTheEntryThatHeldIt() {
        Project project = lifted();
        editorOver(project).remove("b1");

        assertFalse(project.contains(id("b1")));
        assertTrue(project.contains(id("p1")), "removing a child does not remove its owner");
        assertEquals("[]", problems(project),
                "the entry that referenced it is gone too — otherwise the feature map dangles");
        List<FeatureMapEntry> content = project.element(id("p1")).featureMap("content");
        assertTrue(content.stream().noneMatch(e -> e.isReference() && e.value().reference().equals(id("b1"))),
                "no entry still names the removed child: " + content);
        assertEquals(4, content.size(), "exactly the one entry was removed, order otherwise intact: " + content);
        assertEquals("text", content.get(0).feature());
        assertEquals("note", content.get(1).feature(), "the entries after the removed one closed up in order");
    }

    /** Element identity is a SET — insertion order is apply-order-dependent and not semantic, as the torture
     *  oracles' {@code normalizeProject} sorts by id for the same reason. Asserting the order here would fail on a
     *  correct reversal that happened to re-create the owner after its children. */
    private static List<String> idsOf(Project project) {
        List<String> ids = new java.util.ArrayList<>();
        for (ModelElementId elementId : project.elementIds()) {
            ids.add(elementId.value());
        }
        java.util.Collections.sort(ids);
        return ids;
    }

    /**
     * A contained child written as a JSON-LD <b>blank node</b> is reachable and deletable, which it was not.
     *
     * <p>A second defect in the same method, found while fixing the first and fixed with it. {@code graft} returned
     * the child's JSON {@code @id} while the mapping stores a blank {@code _:b} <em>skolemized</em> to a different
     * id, so the entry referenced an element the project did not contain. That is a dangling edge on the way IN —
     * before any edit — and the delete then found nothing to remove. Both symptoms are one cause: the id the caller
     * reassembled was not the id the mapping used, which is why the fix reads the grafted element back out of the
     * sub-document rather than rebuilding its id.
     */
    @Test
    void aBlankNodeChildIsGraftedUnderTheIdTheMappingActuallyStored() {
        Project project = RubricProjectLift.toProject("""
                { "@id": "d1", "type": "Doc",
                  "body": [
                    { "@id": "p1", "type": "Paragraph",
                      "content": [ { "bold": { "@id": "_:b0", "type": "Bold", "weight": 400 } } ] } ] }""", RUBRIC);

        assertEquals("[]", problems(project), "the entry must name an element that is really there");
        FeatureMapEntry held = project.element(id("p1")).featureMap("content").get(0);
        assertTrue(held.isReference());
        assertTrue(project.contains(held.value().reference()),
                "the grafted child is stored under the skolemized id, and the entry carries that id: " + held);

        editorOver(project).remove("p1");
        assertFalse(project.contains(held.value().reference()), "and the cascade reaches it");
        assertEquals("[]", problems(project));
    }

    /**
     * The delete is recorded, so it is reversible — which is the property that would fail silently if the cascade
     * embedded the owner without the children, or removed children it did not record.
     */
    @Test
    void theCascadeIsReversible() {
        Project project = lifted();
        JsonLdEditor editor = editorOver(project);
        List<String> before = idsOf(project);

        editor.remove("p1");
        assertFalse(idsOf(project).equals(before), "the delete really removed something");
        List<com.humanfactor.emf.repository.operation.AbstractOperation> ops = editor.operations();
        for (int i = ops.size() - 1; i >= 0; i--) {
            ops.get(i).reverse().apply(project);
        }

        assertEquals(before, idsOf(project),
                "reversing the recorded delete restores every element it removed — a cascade that removed a child "
                        + "it did not record would come back short");
        assertEquals("[]", problems(project), "and nothing dangles once restored");
        List<FeatureMapEntry> content = project.element(id("p1")).featureMap("content");
        assertEquals(5, content.size(), "the owner's feature map is whole again, entries included: " + content);
    }
}
