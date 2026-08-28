package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdEditor;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.validate.Violation;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The three grammar facts admitted from the production-metamodel evidence, each proven to reach the seam that
 * justified admitting it. The grammar rejects a declaration that does nothing (a list modifier on a single-valued
 * feature); these tests are the same rule applied to its own designers.
 *
 * <ul>
 *   <li>{@code transient} — excluded from the projection, so it is never versioned. Closes a real divergence:
 *       {@code EmfModelMapper.toModelElement} already skips transient features, so before this the same metamodel
 *       expressed two ways produced two different {@code Project}s.</li>
 *   <li>{@code readOnly} — {@code RubricEditor} rejects an edit, pre-share.</li>
 *   <li>enum wire spelling — a document written in the serialized spelling is <em>accepted</em> by the validator and
 *       the editor, where before it was rejected as "not a literal".</li>
 * </ul>
 */
class RubricTransientReadOnlyEnumTest {

    private static final Rubric RUBRIC = RubricParser.parse("""
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/race/1",
              "enums": {
                "Stage": { "Heat": { "lexical": "heat" },
                           "TimeTrial": { "value": 1, "lexical": "time-trial" },
                           "Final": 2 } },
              "classes": {
                "Race": { "features": {
                  "name":      { "attr": "string" },
                  "stage":     { "attr": "Stage" },
                  "elapsed":   { "attr": "string", "transient": true },
                  "crew":      { "ref": "Crew", "transient": true },
                  "bowNumber": { "attr": "int", "readOnly": true },
                  "winner":    { "ref": "Crew", "readOnly": true },
                  "entrant":   { "ref": "Crew", "bounds": [0, 5] } } },
                "Crew": { "features": { "club": { "attr": "string" } } } } }""");

    private static final String INSTANCE = """
            [ { "@id": "r1", "type": "Race", "name": "M1x", "stage": "time-trial",
                "elapsed": "6:31.2", "crew": { "$ref": "c1" }, "bowNumber": 4 },
              { "@id": "c1", "type": "Crew", "club": "Leander" } ]""";

    private static Project project() {
        return RubricProjectLift.toProject(INSTANCE, RUBRIC);
    }

    private static RubricEditor editor() {
        return RubricEditor.over(RUBRIC, JsonLdEditor.over(new JsonLdModelMapping(RUBRIC.id()), project()));
    }

    private static ModelElement race(Project p) {
        return p.element(ModelElementId.fromString("r1"));
    }

    // ---- transient: excluded from the versioned graph ---------------------------------------------------------------

    @Test void aTransientAttributeNeverReachesTheProject() {
        ModelElement r1 = race(project());
        assertNullAttribute(r1, "elapsed");
        assertEquals("M1x", r1.getAttribute("name"), "a non-transient attribute is unaffected");
    }

    @Test void aTransientReferenceNeverReachesTheProject() {
        assertTrue(race(project()).references("crew").isEmpty(),
                "a transient reference is computed, not persisted — the EMF binding skips it and so must this one");
    }

    @Test void theTransientRuleIsDeclarationDriven_notNameDriven() {
        // Same document, same feature names, but nothing declared transient: the values now land. This is what makes
        // the test above evidence about the declaration rather than about the fixture.
        Rubric permissive = RubricParser.parse("""
                { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/race/1",
                  "enums": { "Stage": ["Heat"] },
                  "classes": {
                    "Race": { "features": { "name": { "attr": "string" }, "elapsed": { "attr": "string" },
                                            "crew": { "ref": "Crew" } } },
                    "Crew": { "features": { "club": { "attr": "string" } } } } }""");
        String doc = """
                [ { "@id": "r1", "type": "Race", "name": "M1x", "elapsed": "6:31.2", "crew": { "$ref": "c1" } },
                  { "@id": "c1", "type": "Crew", "club": "Leander" } ]""";
        ModelElement r1 = race(RubricProjectLift.toProject(doc, permissive));
        assertEquals("6:31.2", r1.getAttribute("elapsed"));
        assertEquals(1, r1.references("crew").size());
    }

    // ---- readOnly: rejected at the edit seam ------------------------------------------------------------------------

    @Test void settingAReadOnlyAttributeIsRejected() {
        RubricEditException e = assertThrows(RubricEditException.class,
                () -> editor().setAttribute("r1", "bowNumber", 7));
        assertTrue(e.getMessage().contains("readOnly"), () -> "message should name the rule: " + e.getMessage());
    }

    @Test void settingAReadOnlyReferenceIsRejected() {
        assertThrows(RubricEditException.class, () -> editor().setReference("r1", "winner", "c1"));
    }

    @Test void addingToAReadOnlyFeatureIsRejectedToo_notJustSetting() {
        assertThrows(RubricEditException.class, () -> editor().addToAttribute("r1", "bowNumber", 7));
        assertThrows(RubricEditException.class, () -> editor().addReference("r1", "winner", "c1"));
    }

    @Test void anOrdinaryFeatureIsStillEditable() {
        RubricEditor ed = editor();
        assertDoesNotThrow(() -> ed.setAttribute("r1", "name", "W1x"));
        assertDoesNotThrow(() -> ed.addReference("r1", "entrant", "c1"));
    }

    // ---- enum wire spelling ------------------------------------------------------------------------------------------

    @Test void aDocumentWrittenInTheWireSpellingIsAccepted() {
        // "time-trial" is not a literal name; before the lexical form it failed validation outright.
        List<Violation> violations = RubricValidator.of(RUBRIC).validate(project());
        assertTrue(violations.isEmpty(), () -> "expected no violations, got " + violations);
        assertDoesNotThrow(() -> editor().setAttribute("r1", "stage", "heat"));
    }

    @Test void aLiteralNameIsStillAccepted_theSpellingIsAnAlternativeNotAReplacement() {
        assertDoesNotThrow(() -> editor().setAttribute("r1", "stage", "TimeTrial"));
        assertDoesNotThrow(() -> editor().setAttribute("r1", "stage", "Final"));
    }

    @Test void aValueThatIsNeitherNameNorSpellingIsStillRejected() {
        RubricEditException e = assertThrows(RubricEditException.class,
                () -> editor().setAttribute("r1", "stage", "repechage"));
        assertTrue(e.getMessage().contains("wire spellings"),
                () -> "the message should show the spellings it accepts: " + e.getMessage());
    }

    @Test void theEnumTypeResolvesSpellingsBackToCanonicalNames() {
        Rubric.EnumType stage = RUBRIC.enums().get("Stage");
        assertEquals("TimeTrial", stage.nameOf("time-trial"));
        assertEquals("TimeTrial", stage.nameOf("TimeTrial"), "a name resolves to itself");
        assertEquals("time-trial", stage.spelling("TimeTrial"));
        assertEquals("Final", stage.spelling("Final"), "no declared spelling — the name is the spelling");
        assertEquals(1, stage.values().get("TimeTrial"), "the long form still pins the integer value");
        assertEquals(2, stage.values().get("Final"), "the short integer form still works alongside it");
        assertFalse(stage.accepts("nope"));
    }

    // ---- the grammar refuses spellings that could never be read back -------------------------------------------------

    @Test void aSpellingThatCollidesWithAnotherLiteralsNameIsRejected() {
        RubricException e = assertThrows(RubricException.class, () -> RubricParser.parse("""
                { "$grammar": "vellum/rubric/1", "id": "https://example.org/m/1",
                  "enums": { "E": { "A": { "lexical": "B" }, "B": 1 } },
                  "classes": { "C": { "features": { "e": { "attr": "E" } } } } }"""));
        assertTrue(e.getMessage().contains("already the name of another literal"), e.getMessage());
    }

    @Test void twoLiteralsSharingOneSpellingAreRejected() {
        RubricException e = assertThrows(RubricException.class, () -> RubricParser.parse("""
                { "$grammar": "vellum/rubric/1", "id": "https://example.org/m/1",
                  "enums": { "E": { "A": { "lexical": "x" }, "B": { "lexical": "x" } } },
                  "classes": { "C": { "features": { "e": { "attr": "E" } } } } }"""));
        assertTrue(e.getMessage().contains("ambiguous"), e.getMessage());
    }

    @Test void aSpellingThatRepeatsTheLiteralNameIsRejectedAsANoOp() {
        RubricException e = assertThrows(RubricException.class, () -> RubricParser.parse("""
                { "$grammar": "vellum/rubric/1", "id": "https://example.org/m/1",
                  "enums": { "E": { "A": { "lexical": "A" } } },
                  "classes": { "C": { "features": { "e": { "attr": "E" } } } } }"""));
        assertTrue(e.getMessage().contains("silently ignored"), e.getMessage());
    }

    @Test void anEmptyLongFormIsRejectedRatherThanAcceptedAsNothing() {
        assertThrows(RubricException.class, () -> RubricParser.parse("""
                { "$grammar": "vellum/rubric/1", "id": "https://example.org/m/1",
                  "enums": { "E": { "A": {} } },
                  "classes": { "C": { "features": { "e": { "attr": "E" } } } } }"""));
    }

    @Test void anUnknownKeyInTheLongFormIsRejected() {
        assertThrows(RubricException.class, () -> RubricParser.parse("""
                { "$grammar": "vellum/rubric/1", "id": "https://example.org/m/1",
                  "enums": { "E": { "A": { "valeu": 1 } } },
                  "classes": { "C": { "features": { "e": { "attr": "E" } } } } }"""));
    }

    private static void assertNullAttribute(ModelElement element, String feature) {
        assertEquals(null, element.getAttribute(feature),
                "a transient feature is not persisted, so it must not appear in the versioned graph");
    }
}
