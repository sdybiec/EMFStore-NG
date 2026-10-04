package com.humanfactor.emf.repository.server.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link BlobBackedProject} against the same contract, plus the three things only it can be asked.
 *
 * <p>The contract is the point: a blob-backed project is correct exactly insofar as it is indistinguishable from
 * a resident one, and the clauses it inherits are what "indistinguishable" means. What is added here is what the
 * contract cannot see — that nothing is resident until it is asked for, that a read-only walk leaves it that way,
 * and that a copy shares the base rather than the overlay.
 */
class BlobBackedProjectContractTest extends ProjectContract {

    private static final BinaryVersionCodec CODEC = new BinaryVersionCodec();

    @Override
    protected Project projectOf(List<ModelElement> elements) {
        return new BlobBackedProject(indexOf(elements));
    }

    private static SnapshotIndex indexOf(List<ModelElement> elements) {
        InMemoryProject project = new InMemoryProject();
        elements.forEach(project::addElement);
        Version version = new Version(VersionId.of("v1"), "trunk", 1, null, null,
                new ChangePackage(List.of(), new LogMessage("scott", Instant.ofEpochSecond(1), "share")),
                Snapshot.restored(project, ProjectDigest.of(project)));
        return CODEC.indexSnapshot("p", CODEC.encode("p", version));
    }

    @Test
    void nothing_is_resident_until_it_is_asked_for() {
        BlobBackedProject project = new BlobBackedProject(indexOf(List.of(
                element("a", "Alpha"), element("b", "Beta"), element("c", "Gamma"))));
        assertEquals(0, project.residentElements(), "a fresh project holds no elements at all");

        project.contains(id("b"));
        assertEquals(0, project.residentElements(), "contains answers from the index, not from an element");

        project.element(id("b"));
        assertEquals(1, project.residentElements(), "the one element asked for, and only it");
    }

    @Test
    void a_read_only_walk_leaves_nothing_resident() {
        BlobBackedProject project = new BlobBackedProject(indexOf(List.of(
                element("a", "Alpha"), element("b", "Beta"), element("c", "Gamma"))));
        for (ModelElementId id : project.elementIds()) {
            assertTrue(project.elementForReading(id) != null);
        }
        assertEquals(0, project.residentElements(),
                "elementForReading is the method that makes the whole design work; promoting here undoes it");

        // Where element() is the walk, everything is resident, which is the cost being avoided.
        for (ModelElementId id : project.elementIds()) {
            project.element(id);
        }
        assertEquals(3, project.residentElements(), "the counter-arm: a walk through element() promotes");
    }

    @Test
    void the_digest_of_a_lazy_project_leaves_nothing_resident() {
        List<ModelElement> elements =
                List.of(element("a", "Alpha"), element("b", "Beta"), element("c", "Gamma"));
        InMemoryProject eager = new InMemoryProject();
        elements.forEach(eager::addElement);
        BlobBackedProject lazy = new BlobBackedProject(indexOf(elements));

        assertEquals(ProjectDigest.of(eager), ProjectDigest.of(lazy),
                "the same model must hash the same whether it is resident or read from bytes");
        assertEquals(0, lazy.residentElements(),
                "the digest walks every element; if it promoted, hashing a library would materialise it");
    }

    @Test
    void the_digest_sees_an_edit_made_through_the_overlay() {
        List<ModelElement> elements = List.of(element("a", "Alpha"), element("b", "Beta"));
        BlobBackedProject lazy = new BlobBackedProject(indexOf(elements));
        String before = ProjectDigest.of(lazy);
        lazy.element(id("b")).setAttribute("title", "Renamed");

        InMemoryProject eager = new InMemoryProject();
        elements.forEach(each -> eager.addElement(each.deepCopy()));
        eager.element(id("b")).setAttribute("title", "Renamed");

        assertTrue(!before.equals(ProjectDigest.of(lazy)), "an edit must move the digest");
        assertEquals(ProjectDigest.of(eager), ProjectDigest.of(lazy),
                "and must move it to where the resident project's digest is");
    }

    @Test
    void a_copy_shares_the_base_and_not_the_overlay() {
        BlobBackedProject original = new BlobBackedProject(indexOf(List.of(element("a", "Alpha"))));
        original.element(id("a"));
        BlobBackedProject copy = (BlobBackedProject) original.copy();
        assertTrue(original.base() == copy.base(),
                "the base is immutable, so sharing it is not aliasing live state");
        assertEquals(1, copy.residentElements(), "the overlay is copied");
        assertTrue(original.element(id("a")) != copy.element(id("a")), "and copied deeply");
    }

    @Test
    void an_index_of_a_version_that_stores_no_snapshot_is_refused() {
        Version noSnapshot = new Version(VersionId.of("v2"), "trunk", 2, VersionId.of("v1"), null,
                new ChangePackage(List.of(), new LogMessage("scott", Instant.ofEpochSecond(2), "no snapshot")),
                null);
        SnapshotIndex index = CODEC.indexSnapshot("p", CODEC.encode("p", noSnapshot));
        IllegalArgumentException thrown =
                assertThrows(IllegalArgumentException.class, () -> new BlobBackedProject(index));
        assertTrue(thrown.getMessage().contains("stores no snapshot"), thrown.getMessage());
    }
}
