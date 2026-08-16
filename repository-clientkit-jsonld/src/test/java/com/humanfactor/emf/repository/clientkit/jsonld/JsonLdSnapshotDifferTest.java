package com.humanfactor.emf.repository.clientkit.jsonld;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The out-of-band snapshot differ (ADR 0009): diffing two JSON-LD snapshots reconstructs the operations, @id-matched. */
class JsonLdSnapshotDifferTest {

    private static final String SCHEMA = "http://example.org/library";
    private final JsonLdModelMapping mapper = new JsonLdModelMapping(SCHEMA);

    private static Property p(String predicate, Value... values) {
        return new Property(predicate, false, List.of(values));
    }

    private static Node node(String id, String type, Property... properties) {
        return new Node(id, type, List.of(properties));
    }

    private static LogMessage log() {
        return new LogMessage("scott", Instant.parse("2026-08-16T00:00:00Z"), "out-of-band edit");
    }

    private JsonLdDocument doc(Node... roots) {
        return new JsonLdDocument(SCHEMA, List.of(roots));
    }

    /** Diffing before → after, then applying to a fresh projection of before, must reproduce after exactly. */
    private void assertDiffReproduces(JsonLdDocument before, JsonLdDocument after) {
        ChangePackage changes = JsonLdSnapshotDiffer.diff(mapper, before, after, log());
        Project replay = mapper.toProject(before);
        changes.apply(replay);
        assertEquals(after.canonical(), mapper.toModel(replay).canonical(),
                "the reconstructed operations transform the before-snapshot into the after-snapshot");
    }

    @Test
    void identicalSnapshotsProduceNoOperations() {
        JsonLdDocument doc = doc(node("urn:book:1", "Book", p("title", new Literal("EMF"))));
        assertEquals(0, JsonLdSnapshotDiffer.diff(mapper, doc, doc, log()).size(), "no change -> no operations");
    }

    @Test
    void anAttributeChangeIsAttributedToTheRightNodeByItsId() {
        JsonLdDocument before = doc(
                node("urn:book:1", "Book", p("title", new Literal("EMF"))),
                node("urn:book:2", "Book", p("title", new Literal("MOF"))));
        JsonLdDocument after = doc(
                node("urn:book:1", "Book", p("title", new Literal("EMF, 2nd ed."))),
                node("urn:book:2", "Book", p("title", new Literal("MOF"))));

        // exactly one operation, targeting urn:book:1 — book:2 is untouched (matched by @id, not position).
        assertEquals(1, JsonLdSnapshotDiffer.diff(mapper, before, after, log()).size());
        assertDiffReproduces(before, after);
    }

    @Test
    void reorderingRootsWithNoRealChangeTouchesOnlyTheContainmentOrder() {
        // Same nodes by @id, swapped order. Node content is unchanged, so no per-node ops — only the root's CONTAINS order.
        JsonLdDocument before = doc(
                node("urn:a", "T", p("v", new Literal("1"))),
                node("urn:b", "T", p("v", new Literal("2"))));
        JsonLdDocument after = doc(
                node("urn:b", "T", p("v", new Literal("2"))),
                node("urn:a", "T", p("v", new Literal("1"))));
        assertDiffReproduces(before, after); // sound: no element churn, the nodes are matched by id
    }

    @Test
    void addsRemovesAndRetargetsAcrossAttributesReferencesAndContainment() {
        JsonLdDocument before = doc(
                node("urn:book:1", "Book",
                        p("title", new Literal("EMF")),
                        p("author", new Ref("urn:person:1")),
                        p("chapters", new Embedded(node("urn:ch:1", "Chapter", p("heading", new Literal("Intro")))))),
                node("urn:person:1", "Person", p("name", new Literal("Ada"))));

        JsonLdDocument after = doc(
                node("urn:book:1", "Book",
                        p("title", new Literal("EMF, 2nd ed.")),                 // attribute changed
                        p("author", new Ref("urn:person:2")),                      // reference retargeted
                        p("chapters", new Embedded(node("urn:ch:2", "Chapter", p("heading", new Literal("Core")))))), // child swapped
                node("urn:person:2", "Person", p("name", new Literal("Ed"))));      // person:1 removed, person:2 added

        assertDiffReproduces(before, after);
    }

    @Test
    void diffsManyValuedAndTaggedLiteralRepresentations() {
        JsonLdDocument before = doc(node("urn:x", "T",
                new Property("kw", true, List.of(new Literal("a"), new Literal("b"))),
                p("name", new Literal("Ada", null, "en"))));
        JsonLdDocument after = doc(node("urn:x", "T",
                new Property("kw", true, List.of(new Literal("b"), new Literal("c"))),   // many-valued attribute changed
                p("name", new Literal("Ada", null, "fr"))));                              // language tag changed

        assertDiffReproduces(before, after);
    }

    @Test
    void aTypeChangeReplacesTheNode() {
        JsonLdDocument before = doc(node("urn:x", "Draft", p("v", new Literal("1"))));
        JsonLdDocument after = doc(node("urn:x", "Published", p("v", new Literal("1"))));
        assertDiffReproduces(before, after);
    }

    @Test
    void theChangePackageReversesBackToTheBefore() {
        JsonLdDocument before = doc(node("urn:book:1", "Book", p("title", new Literal("EMF"))));
        JsonLdDocument after = doc(node("urn:book:1", "Book", p("title", new Literal("EMF, 2nd ed."))));

        ChangePackage changes = JsonLdSnapshotDiffer.diff(mapper, before, after, log());
        Project project = mapper.toProject(before);
        changes.apply(project);
        changes.reverse().apply(project);
        assertEquals(before.canonical(), mapper.toModel(project).canonical(), "apply then reverse returns to before");
    }

    @Test
    void canonizeCompactsTheCoarseDiff() {
        JsonLdDocument before = doc(node("urn:book:1", "Book", p("title", new Literal("EMF"))));
        JsonLdDocument after = doc(node("urn:book:1", "Book", p("title", new Literal("EMF, 2nd ed."))));
        ChangePackage compacted = JsonLdSnapshotDiffer.diff(mapper, before, after, log()).canonize();

        Project replay = mapper.toProject(before);
        compacted.apply(replay);
        assertEquals(after.canonical(), mapper.toModel(replay).canonical(), "canonized diff still reproduces after");
        assertTrue(compacted.size() >= 1);
    }
}
