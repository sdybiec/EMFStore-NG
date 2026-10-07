package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import com.humanfactor.emf.repository.model.ContainmentCollapse;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Rubric half of the collapse audit (ADR 0018 phase 1) — the same question
 * {@code EcoreContainmentCollapseTest} asks, from the other metamodel language.
 *
 * <h2>Why both bindings need their own corpus rather than one shared test</h2>
 * ADR 0018 §4 argues the lossy collapse is a property of the <b>seam</b>, not of the Ecore binding:
 * {@code RubricContainmentPolicy}'s javadoc recorded the identical collapse note independently, before this ADR
 * existed. If that is true, the same six-collision shape must get the same six verdicts here — so the corpus
 * below is deliberately the Ecore fixture's twin, transcribed into Rubric, and the agreement is the assertion.
 *
 * <p>Rubric differs in two ways that the audit has to handle rather than inherit: inheritance is a list of
 * <em>names</em> to be walked transitively rather than resolved classes, and ownership can sit on a feature-map
 * member as well as on a reference.
 */
class RubricContainmentCollapseTest {

    /**
     * The Ecore fixture's twin: five names reused harmlessly, and the sixth that duplicates.
     *
     * <p>Roots (contained by nothing): {@code Release}, {@code Artist}, {@code Genre}, {@code Label},
     * {@code Venue}, {@code Engineer}. Each tolerated name is containment over an owned child and a
     * cross-reference to one of those roots. {@code audioContents} is the dangerous one: both declarations point
     * at {@code AudioContent}, which a {@code ReleaseTrack} owns.
     */
    private static final Rubric SONOTECA = RubricParser.parse("""
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/sonoteca/1",
              "classes": {
                "Release":      { "features": {
                  "tracks":    { "ref": "ReleaseTrack", "containment": true, "many": true },
                  "credits":   { "ref": "Credit", "containment": true, "many": true },
                  "locations": { "ref": "PressingRun", "containment": true, "many": true },
                  "markers":   { "ref": "Genre", "many": true },
                  "performers":{ "ref": "Artist", "many": true } } },
                "ReleaseTrack": { "features": {
                  "audioContents": { "ref": "AudioContent", "containment": true, "many": true },
                  "annotations":   { "ref": "Label", "many": true } } },
                "AudioContent": { "features": {
                  "markers": { "ref": "Marker", "containment": true, "many": true } } },
                "Artist":       { "features": {
                  "recordings": { "ref": "Recording", "containment": true, "many": true } } },
                "Recording":    { "features": {
                  "annotations":   { "ref": "Annotation", "containment": true, "many": true },
                  "performers":    { "ref": "Performance", "containment": true, "many": true },
                  "audioContents": { "ref": "AudioContent", "many": true },
                  "credits":       { "ref": "Engineer", "many": true },
                  "locations":     { "ref": "Venue", "many": true } } },
                "Credit":       { "features": { "role":  { "attr": "string" } } },
                "Marker":       { "features": { "at":    { "attr": "int" } } },
                "Annotation":   { "features": { "note":  { "attr": "string" } } },
                "Performance":  { "features": { "part":  { "attr": "string" } } },
                "PressingRun":  { "features": { "count": { "attr": "int" } } },
                "Genre":        { "features": { "name":  { "attr": "string" } } },
                "Label":        { "features": { "name":  { "attr": "string" } } },
                "Venue":        { "features": { "name":  { "attr": "string" } } },
                "Engineer":     { "features": { "name":  { "attr": "string" } } } } }""");

    @Test
    void a_clean_rubric_reports_nothing() {
        Rubric clean = RubricParser.parse("""
                { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/clean/1",
                  "classes": {
                    "Doc":  { "features": { "body": { "ref": "Para", "containment": true, "many": true } } },
                    "Para": { "features": { "text": { "attr": "string" } } } } }""");

        assertTrue(RubricContainmentPolicy.collapse(clean).isEmpty(),
                () -> "nothing is reused: " + RubricContainmentPolicy.collapse(clean).collisions());
    }

    @Test
    void the_dangerous_shape_is_reported() {
        List<ContainmentCollapse.Collision> dangerous = RubricContainmentPolicy.collapse(SONOTECA).dangerous();

        assertEquals(1, dangerous.size(), () -> "expected only audioContents, got " + dangerous);
        ContainmentCollapse.Collision audio = dangerous.get(0);
        assertEquals("audioContents", audio.feature());
        assertEquals("ReleaseTrack", audio.containmentOwner());
        assertEquals("Recording", audio.crossReferenceOwner());
        assertEquals("AudioContent", audio.crossReferenceTarget());
    }

    @Test
    void the_five_tolerated_names_are_reported_and_not_dangerous() {
        ContainmentCollapse collapse = RubricContainmentPolicy.collapse(SONOTECA);

        assertEquals(5, collapse.tolerated().size(), () -> "expected five harmless reuses: " + collapse.tolerated());
        assertEquals(6, collapse.collisions().size(),
                () -> "all six must be reported, not only the dangerous one: " + collapse.collisions());
    }

    /**
     * The two bindings agree, which is ADR 0018 §4's claim made testable.
     *
     * <p>Asserted on the verdict counts and the dangerous feature name rather than on the whole records, because
     * the two corpora are transcriptions of one another and not the same object — comparing the records would
     * assert that two fixtures were typed identically, which is a fact about this file.
     */
    @Test
    void and_reaches_the_same_verdicts_as_the_ecore_binding_on_the_same_shape() {
        ContainmentCollapse collapse = RubricContainmentPolicy.collapse(SONOTECA);

        // The figures EcoreContainmentCollapseTest pins for the Ecore transcription of this metamodel.
        assertEquals(6, collapse.collisions().size(), "same number of reused names");
        assertEquals(1, collapse.dangerous().size(), "same single dangerous one");
        assertEquals("audioContents", collapse.dangerous().get(0).feature(), "and the same name is the dangerous one");
    }

    /**
     * Inheritance is walked, because Rubric states it as names.
     *
     * <p>{@code OwnedItem} derives from {@code Item} and only {@code OwnedItem} is contained, while the
     * cross-reference is typed {@code Item}. An audit that compared declared types alone would call this
     * tolerated — the same subtype hole the Ecore half guards, and here it needs a transitive name walk rather
     * than {@code isSuperTypeOf}.
     */
    @Test
    void a_cross_reference_typed_at_a_supertype_of_an_owned_class_is_dangerous() {
        Rubric rubric = RubricParser.parse("""
                { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/sub/1",
                  "classes": {
                    "Item":      { "abstract": true, "features": { "tag": { "attr": "string" } } },
                    "MidItem":   { "superTypes": ["Item"], "features": { "mid": { "attr": "string" } } },
                    "OwnedItem": { "superTypes": ["MidItem"], "features": { "own": { "attr": "string" } } },
                    "Parent":    { "features": {
                      "items": { "ref": "OwnedItem", "containment": true, "many": true } } },
                    "Referrer":  { "features": {
                      "items": { "ref": "Item", "many": true } } } } }""");

        List<ContainmentCollapse.Collision> dangerous = RubricContainmentPolicy.collapse(rubric).dangerous();

        assertEquals(1, dangerous.size(),
                () -> "a reference typed Item can hold the contained OwnedItem, two levels down: " + dangerous);
        assertEquals("Item", dangerous.get(0).crossReferenceTarget());
    }

    /**
     * A feature map's containment member makes the map's name containment, so it collides like any other.
     *
     * <p>This is the branch a reader skips, and {@code RubricContainmentPolicy}'s own javadoc says skipping it is
     * not harmless. The audit has to read it for the same reason the policy does: the map's name is the key, so a
     * cross-reference reusing that name is over-owned exactly as if the containment had been a plain reference.
     */
    @Test
    void a_feature_maps_containment_member_also_collides() {
        Rubric rubric = RubricParser.parse("""
                { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/map/1",
                  "classes": {
                    "Para":  { "features": { "content": { "featureMap": {
                      "text": { "attr": "string" },
                      "bold": { "ref": "Bold", "containment": true } } } } },
                    "Bold":  { "features": { "weight": { "attr": "int" } } },
                    "Other": { "features": { "content": { "ref": "Bold", "many": true } } } } }""");

        ContainmentCollapse collapse = RubricContainmentPolicy.collapse(rubric);

        assertEquals(1, collapse.collisions().size(),
                () -> "the map's name is containment, so 'content' collides: " + collapse.collisions());
        assertEquals("Para", collapse.collisions().get(0).containmentOwner());
        assertTrue(collapse.dangerous().size() == 1,
                () -> "Bold is owned by the map, so the cross-reference duplicates it: " + collapse.explain());
    }

    /**
     * A wildcard member contributes no judgeable target, and the audit says nothing rather than guessing.
     *
     * <p>Open content is containment — the policy says so — but its class is not named, so whether a colliding
     * cross-reference points into another aggregate cannot be computed. Reporting it as tolerated would be an
     * unearned verdict in the unsafe direction; reporting it dangerous would be an alarm on no evidence. The
     * collision is still reported, which is the part a client needs.
     */
    @Test
    void a_wildcard_member_yields_a_collision_with_no_target_claim() {
        Rubric rubric = RubricParser.parse("""
                { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/wild/1",
                  "classes": {
                    "Aside": { "features": { "open": { "featureMap": { "any": { "any": "##local" } } } } },
                    "Root":  { "features": { "open": { "ref": "Leaf", "many": true } } },
                    "Leaf":  { "features": { "v": { "attr": "string" } } } } }""");

        ContainmentCollapse collapse = RubricContainmentPolicy.collapse(rubric);

        assertEquals(1, collapse.collisions().size(),
                () -> "the wildcard makes 'open' containment, so it collides: " + collapse.collisions());
        assertFalse(collapse.collisions().get(0).pointsIntoAnotherAggregate(),
                "nothing names the open content's class, so no aggregate claim is made");
    }

    // ---- ADR 0018 phase 2: the owner's opt-out --------------------------------------------------------------

    private static final String ACKNOWLEDGED = """
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/ack/1",
              "classes": {
                "ReleaseTrack": { "features": {
                  "audioContents": { "ref": "AudioContent", "containment": true, "many": true } } },
                "Recording":    { "features": {
                  "audioContents": { "ref": "AudioContent", "many": true, "collapse": "no" } } },
                "AudioContent": { "features": { "bytes": { "attr": "string" } } } } }""";

    /**
     * The declaration moves the collision out of {@code dangerous()} and changes no containment.
     *
     * <p>The second half is §5-E's own constraint — "the engine stays name-keyed and untouched" — and it is the
     * half that could be broken silently: suppressing the report by dropping the name from the collapsed set
     * would strand {@code AudioContent} outside its owner's delete closure.
     */
    @Test
    void an_acknowledged_collision_leaves_dangerous_and_the_policy_is_unchanged() {
        Rubric rubric = RubricParser.parse(ACKNOWLEDGED);
        ContainmentCollapse collapse = RubricContainmentPolicy.collapse(rubric);

        assertTrue(collapse.dangerous().isEmpty(), () -> "declared acceptable: " + collapse.dangerous());
        assertEquals(1, collapse.acknowledged().size(), "still reported, as acknowledged");
        assertEquals("audioContents", collapse.acknowledged().get(0).feature());
        assertTrue(RubricContainmentPolicy.of(rubric).isContainment("audioContents"),
                "the collapsed set is untouched, so the delete closure still owns AudioContent");
    }

    /** A stale opt-out — one covering no collision — is reported so it can be deleted. */
    @Test
    void a_stale_opt_out_is_reported() {
        Rubric rubric = RubricParser.parse("""
                { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/stale/1",
                  "classes": {
                    "Thing": { "features": { "mentions": { "ref": "Other", "many": true, "collapse": "no" } } },
                    "Other": { "features": { "v": { "attr": "string" } } } } }""");

        ContainmentCollapse collapse = RubricContainmentPolicy.collapse(rubric);

        assertTrue(collapse.isEmpty(), () -> "no name is reused here: " + collapse.collisions());
        assertEquals(List.of("Thing.mentions"), collapse.staleAcknowledgements());
    }

    /**
     * The parser refuses any value but {@code "no"}, rather than reading a near miss as absent.
     *
     * <p>This is where Rubric can do better than Ecore: it has a parser, so a misspelled opt-out is a refused
     * document instead of a declaration that silently did nothing. Ignoring it would leave the owner believing
     * they had declared something — the one outcome worse than either answer.
     */
    @Test
    void the_parser_refuses_a_near_miss_rather_than_ignoring_it() {
        for (String wrong : List.of("\"false\"", "\"No\"", "\"\"", "true", "1")) {
            String doc = """
                    { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/bad/1",
                      "classes": {
                        "A": { "features": { "x": { "ref": "B", "many": true, "collapse": %s } } },
                        "B": { "features": { "v": { "attr": "string" } } } } }""".formatted(wrong);

            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                    () -> RubricParser.parse(doc), () -> "accepted collapse: " + wrong);
            assertTrue(refused.getMessage().contains("collapse"),
                    () -> "the refusal must name the key: " + refused.getMessage());
        }
    }

    /** Absent is the default, and absent is not an acknowledgement. */
    @Test
    void an_undeclared_reference_is_not_acknowledged() {
        Rubric rubric = RubricParser.parse(ACKNOWLEDGED.replace(", \"collapse\": \"no\"", ""));

        assertEquals(1, RubricContainmentPolicy.collapse(rubric).dangerous().size(),
                "without the declaration the collision is dangerous again");
        assertTrue(RubricContainmentPolicy.collapse(rubric).staleAcknowledgements().isEmpty());
    }

    // ---- ADR 0018 phase 3: the pair form -------------------------------------------------------------------

    /**
     * Inherited containment lands on the concrete class, which Rubric needs a written walk to achieve.
     *
     * <p>{@code Clazz.features()} is own-only, so without the supertype walk {@code Derived.kids} would be
     * absent and every such edge would read as a cross-reference. Ecore gets this from
     * {@code getEAllReferences()} for nothing; here it is code, and therefore a thing to guard.
     *
     * <p>Two levels, because a one-level walk is the plausible wrong implementation.
     */
    @Test
    void pairs_carry_containment_inherited_through_two_levels() {
        Rubric rubric = RubricParser.parse("""
                { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/inh/1",
                  "classes": {
                    "Base":    { "abstract": true, "features": {
                      "kids": { "ref": "Child", "containment": true, "many": true } } },
                    "Mid":     { "abstract": true, "superTypes": ["Base"], "features": {
                      "m": { "attr": "string" } } },
                    "Derived": { "superTypes": ["Mid"], "features": { "d": { "attr": "string" } } },
                    "Child":   { "features": { "v": { "attr": "string" } } } } }""");

        Set<String> pairs = RubricContainmentPolicy.pairsOf(rubric);

        assertTrue(pairs.contains("Derived.kids"), () -> "two levels of inheritance: " + pairs);
        assertFalse(pairs.contains("Base.kids"), () -> "abstract, so never a type(): " + pairs);
        assertTrue(RubricContainmentPolicy.of(rubric).isContainment("Derived", "kids"));
    }

    /**
     * The grammar forbids redeclaring an inherited feature, which is why nearest-wins cannot arise.
     *
     * <p>Written because the walk in {@code pairsOf} uses {@code putIfAbsent} — nearest declaration first — and
     * the obvious justification for that ("an override may flip {@code containment}") is <b>false here</b>: the
     * first version of this test tried to build such a metamodel and {@code RubricParser} refused it. So the
     * ordering is belt-and-braces over a case the grammar prevents, and this test pins the prevention rather
     * than asserting a behaviour nothing can reach.
     *
     * <p>That matters for the Ecore half too: EMF permits the redeclaration Rubric forbids, so the two
     * bindings are not symmetric here and {@code getEAllReferences()} resolves it by EMF's own rules.
     */
    @Test
    void the_grammar_refuses_a_redeclared_inherited_feature() {
        RubricException refused = assertThrows(RubricException.class, () -> RubricParser.parse("""
                { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/override/1",
                  "classes": {
                    "Base":    { "abstract": true, "features": {
                      "kids": { "ref": "Child", "containment": true, "many": true } } },
                    "Derived": { "superTypes": ["Base"], "features": {
                      "kids": { "ref": "Child", "many": true } } },
                    "Child":   { "features": { "v": { "attr": "string" } } } } }"""));

        assertTrue(refused.getMessage().contains("redeclares inherited feature"),
                () -> "the refusal must say what it refused: " + refused.getMessage());
    }

    /** The derived policy separates the §1 collision that a name-keyed one cannot. */
    @Test
    void the_derived_policy_separates_the_two_declarations() {
        assertTrue(RubricContainmentPolicy.of(SONOTECA).isContainment("ReleaseTrack", "audioContents"));
        assertFalse(RubricContainmentPolicy.of(SONOTECA).isContainment("Recording", "audioContents"));
        assertTrue(RubricContainmentPolicy.of(SONOTECA).isContainment("audioContents"),
                "while the collapsed question is unchanged");
    }
}
