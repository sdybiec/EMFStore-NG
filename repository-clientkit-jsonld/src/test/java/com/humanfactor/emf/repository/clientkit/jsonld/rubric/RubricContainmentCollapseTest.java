package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import com.humanfactor.emf.repository.model.ContainmentCollapse;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
}
