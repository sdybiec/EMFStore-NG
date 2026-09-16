package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import com.humanfactor.emf.repository.integrity.ReferentialIntegrityConstraint;
import com.humanfactor.emf.repository.integrity.SingleContainerConstraint;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.validate.Violation;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A node whose recorded owner does not hold it is reported as {@code orphaned-child} — the condition that ingest
 * could already produce and nothing could see.
 *
 * <h2>Where the orphan comes from</h2>
 * {@code RubricNormalizer} clamps a multi-valued feature to its declared {@code upper} at ingest, by dropping the
 * tail of the owner's list. That is deliberate — "repair, don't reject" for bulk external data — but the dropped
 * children stay in the project with their {@code @vellum:owner} back-pointers intact. A <b>Rubric {@code ref} with
 * no declared bounds is single-valued</b>, so a document that lists two children under one is not an exotic input;
 * it is the ordinary consequence of a schema and a document disagreeing.
 *
 * <h2>Why no existing check caught it</h2>
 * An element no one contains is a <em>root</em>, and roots are legal. So the two state invariants that exist for
 * exactly this family both read such a project as clean, and {@code toModel} then silently drops the orphan on the
 * way out — a round trip that loses data and reports health. Both halves are asserted below rather than described,
 * because "no invariant reports it" is the claim that makes this rule worth having.
 */
class RubricOrphanIsReportedTest {

    /** {@code books} has no declared bounds, so it is single-valued and the lift clamps a second child away. */
    private static final Rubric SINGLE_VALUED = RubricParser.parse("""
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/shelf/1",
              "classes": {
                "Shelf": { "features": { "books": { "ref": "Book", "containment": true } } },
                "Book":  { "features": { "title": { "attr": "string" } } } } }""");

    private static final Rubric MANY_VALUED = RubricParser.parse("""
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/shelf/1",
              "classes": {
                "Shelf": { "features": { "books": { "ref": "Book", "containment": true, "bounds": [0, -1] } } },
                "Book":  { "features": { "title": { "attr": "string" } } } } }""");

    private static final String TWO_BOOKS = """
            [ { "@id": "s1", "type": "Shelf",
                "books": [ { "@id": "b1", "type": "Book", "title": "one" },
                           { "@id": "b2", "type": "Book", "title": "two" } ] } ]""";

    private static List<Violation> validate(Project project, Rubric rubric) {
        return RubricValidator.of(rubric).validate(project);
    }

    private static List<Violation> orphans(List<Violation> violations) {
        return violations.stream().filter(v -> "orphaned-child".equals(v.code())).toList();
    }

    @Test
    void theChildAClampDroppedIsReported() {
        Project project = RubricProjectLift.toProject(TWO_BOOKS, SINGLE_VALUED);

        // The shape, first — so a reader can see what is being reported rather than take it on trust.
        assertEquals(List.of(ModelElementId.fromString("b1")),
                project.element(ModelElementId.fromString("s1")).references("books"),
                "the clamp kept one child and dropped the other");
        assertTrue(project.contains(ModelElementId.fromString("b2")),
                "and the dropped child is still in the project, claiming an owner that no longer lists it");

        List<Violation> orphans = orphans(validate(project, SINGLE_VALUED));
        assertEquals(1, orphans.size(), "exactly the dropped child: " + orphans);
        assertEquals("b2", orphans.get(0).elementId());
        assertTrue(orphans.get(0).message().contains("does not hold it"), orphans.get(0).message());
    }

    @Test
    void theStateInvariantsThatExistForThisFamilyStillSeeNothing() {
        Project project = RubricProjectLift.toProject(TWO_BOOKS, SINGLE_VALUED);

        assertEquals(List.of(), new SingleContainerConstraint(ContainmentPolicy.of(Set.of("books"))).check(project),
                "an uncontained element is a legal root, so this cannot see a beheaded child");
        assertEquals(List.of(), new ReferentialIntegrityConstraint().check(project),
                "and nothing dangles — the orphan is pointed at by no one, which is the whole difficulty");
    }

    @Test
    void aProperlyContainedChildIsNotReported() {
        Project project = RubricProjectLift.toProject(TWO_BOOKS, MANY_VALUED);

        assertEquals(List.of(ModelElementId.fromString("b1"), ModelElementId.fromString("b2")),
                project.element(ModelElementId.fromString("s1")).references("books"),
                "with bounds declared, both children land in the owner's list");
        assertEquals(List.of(), orphans(validate(project, MANY_VALUED)));
    }

    @Test
    void aRootThatRecordsNoOwnerIsNotReported() {
        Project project = RubricProjectLift.toProject("""
                [ { "@id": "s1", "type": "Shelf" },
                  { "@id": "s2", "type": "Shelf" } ]""", MANY_VALUED);

        assertEquals(List.of(), orphans(validate(project, MANY_VALUED)),
                "top-level nodes are owned by the document root, which does hold them; nothing else records an owner");
    }

    @Test
    void aChildHeldInAFeatureMapIsNotReported() {
        Rubric mixed = RubricParser.parse("""
                { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/doc/1",
                  "classes": {
                    "Para": { "features": {
                      "content": { "featureMap": { "text": { "attr": "string" },
                                                   "bold": { "ref": "Bold", "containment": true } } } } },
                    "Bold":  { "features": { "text": { "attr": "string" } } } } }""");
        Project project = RubricProjectLift.toProject("""
                [ { "@id": "p1", "type": "Para",
                    "content": [ { "text": "a " }, { "bold": { "@id": "r1", "type": "Bold", "text": "very" } } ] } ]""",
                mixed);

        assertTrue(project.contains(ModelElementId.fromString("r1")), "the bold run was lifted");
        assertEquals(List.of(), orphans(validate(project, mixed)),
                "its owner holds it in a feature map rather than a reference list — a check reading only "
                        + "references() would call every mixed-content child an orphan");
    }
}
