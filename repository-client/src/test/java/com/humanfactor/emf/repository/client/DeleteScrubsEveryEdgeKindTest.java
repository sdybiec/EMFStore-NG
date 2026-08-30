package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.integrity.ReferentialIntegrityConstraint;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ApiChangeRecorder#delete} must scrub every kind of inbound edge, not just plain references.
 *
 * <p>It used to scrub only {@code allReferences()}, so deleting an element held by a feature map or a keyed map
 * recorded a bare delete and left the holder pointing at nothing. The delete is entirely well-behaved — one user,
 * no concurrency, no merge — which is why this was never a merge bug, and why nothing caught it: the integrity
 * constraint that exists to flag dangling edges walked the same three paths past.
 */
class DeleteScrubsEveryEdgeKindTest {

    private final ModelElementId lib = ModelElementId.fromString("lib");
    private final ModelElementId doomed = ModelElementId.fromString("doomed");

    private InMemoryProject project;
    private ProjectSpace ps;
    private ApiChangeRecorder rec;
    private ModelElement library;

    @BeforeEach
    void setUp() {
        project = new InMemoryProject();
        ps = new ProjectSpace("p1", project);
        rec = new ApiChangeRecorder();
        rec.install(ps);
        library = ModelElement.create(lib, "Library");
        project.addElement(library);
        project.addElement(ModelElement.create(doomed, "Book"));
    }

    @Test void deleteScrubsAFeatureMapEntryThatHoldsTheTarget() {
        library.featureMap("content").add(FeatureMapEntry.ref("held", doomed));
        rec.delete(doomed);
        assertTrue(project.element(lib).featureMap("content").isEmpty(), "the feature-map entry must be scrubbed");
        assertNoDanglingEdges();
    }

    @Test void deleteScrubsAMapValueThatHoldsTheTarget() {
        library.mapValues("byIsbn").put("isbn-1", MapValue.ref(doomed));
        rec.delete(doomed);
        assertFalse(project.element(lib).mapValues("byIsbn").containsKey("isbn-1"), "the map entry must be scrubbed");
        assertNoDanglingEdges();
    }

    /** Element-valued map keys are edges too — the path least likely to look like one. */
    @Test void deleteScrubsAMapKeyThatIsTheTarget() {
        library.mapValues("byOwner").put(doomed, MapValue.datatype("Ada"));
        rec.delete(doomed);
        assertTrue(project.element(lib).mapValues("byOwner").isEmpty(), "the keyed entry must be scrubbed");
        assertNoDanglingEdges();
    }

    /**
     * Several entries in one feature map. Each removal shifts the indices after it, so the scrub removes highest
     * index first; recording them in ascending order would embed indices that are wrong by the time they apply.
     */
    @Test void multipleFeatureMapEntriesAreScrubbedWithValidIndices() {
        // ADJACENT dangling entries, deliberately: ascending removal takes index i, the next entry shifts down
        // into i, and i++ steps over it. A pair separated by a surviving entry passes under either order and so
        // proves nothing about the ordering this scrub depends on.
        library.featureMap("content").add(FeatureMapEntry.datatype("note", "keep-me"));
        library.featureMap("content").add(FeatureMapEntry.ref("held", doomed));
        library.featureMap("content").add(FeatureMapEntry.ref("held", doomed));
        library.featureMap("content").add(FeatureMapEntry.datatype("note", "keep-me-too"));

        rec.delete(doomed);

        List<FeatureMapEntry> left = project.element(lib).featureMap("content");
        assertEquals(2, left.size(), "both referencing entries scrubbed, both datatype entries kept");
        assertTrue(left.stream().noneMatch(FeatureMapEntry::isReference), "no reference entries survive");
        assertEquals("keep-me", left.get(0).value().datatype(), "surviving order is preserved");
        assertEquals("keep-me-too", left.get(1).value().datatype());
        assertNoDanglingEdges();
    }

    /** All three kinds at once, in one composite. */
    @Test void everyEdgeKindIsScrubbedInOneReversibleComposite() {
        library.references("featured").add(doomed);
        library.featureMap("content").add(FeatureMapEntry.ref("held", doomed));
        library.mapValues("byIsbn").put("isbn-1", MapValue.ref(doomed));
        library.mapValues("byOwner").put(doomed, MapValue.datatype("Ada"));

        rec.delete(doomed);

        assertNoDanglingEdges();
        List<AbstractOperation> ops = ps.pendingOperations();
        assertEquals(1, ops.size(), "the scrub and the delete are one reversible composite");
    }

    /** With no inbound edges of any kind, the delete stays a single op — the pre-existing shape is preserved. */
    @Test void anUnreferencedDeleteStaysASingleOperation() {
        rec.delete(doomed);
        assertEquals(1, ps.pendingOperations().size());
        assertFalse(ps.pendingOperations().get(0).toString().startsWith("Composite"), "no composite needed");
    }

    private void assertNoDanglingEdges() {
        assertFalse(project.contains(doomed), "the element itself is gone");
        assertTrue(new ReferentialIntegrityConstraint().check(project).isEmpty(),
            "a well-behaved delete must leave no dangling edge through any path");
    }
}
