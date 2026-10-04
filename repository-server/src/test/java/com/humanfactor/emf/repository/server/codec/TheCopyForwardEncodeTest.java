package com.humanfactor.emf.repository.server.codec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Phase 5 of ADR 0017: a snapshot writes unchanged elements by copying their bytes, and the blob is the same blob.
 *
 * <p>The fast path exists because of fact 1 of that ADR's §2 — an element's encoded bytes depend on nothing
 * outside the element — and <b>the only guard that matters is byte-identity</b>. A copy-forward that got a span
 * wrong, or copied an element it should have re-encoded, produces a blob that still decodes; it just decodes to a
 * different library, and nothing downstream would say so. The digest would not catch it either, because the
 * digest is computed from the same state the encode was given.
 *
 * <p>So the central test is a <b>seeded differential</b>: build a project, change a pseudo-random subset of it in
 * every way the model allows, and require the lazy project's blob to be byte-for-byte the blob an eager project
 * holding the same state produces. Not "decodes to the same thing" — the same bytes. That is the strongest
 * statement available and the cheapest to check.
 */
class TheCopyForwardEncodeTest {

    private static final BinaryVersionCodec CODEC = new BinaryVersionCodec();

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    /** An element using every branch of the format, so the spans are measured over the real width. */
    private static ModelElement rich(int i) {
        ModelElement e = ModelElement.create(id("element-" + i), "Track");
        e.setAttribute("title", "Track " + i + " é中文 \u0000 with a long enough title");
        e.setAttribute("number", i);
        e.setAttribute("duration", 1234L + i);
        e.setAttribute("gain", -3.5 + i);
        e.setAttribute("explicit", i % 2 == 0);
        e.references("release").add(id("release-" + (i / 10)));
        e.mapValues("ratings").put("scott", MapValue.datatype(5));
        e.featureMap("mixed").add(FeatureMapEntry.datatype("note", "a note"));
        e.attributeValues("tags").add("rock");
        return e;
    }

    private static InMemoryProject eagerOf(int elements) {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < elements; i++) {
            project.addElement(rich(i));
        }
        return project;
    }

    private static Version snapshotOf(Project state) {
        return new Version(VersionId.of("v1"), "trunk", 1, null, null,
                new ChangePackage(List.of(), new LogMessage("scott", Instant.ofEpochSecond(1), "a commit")),
                Snapshot.restored(state, ProjectDigest.of(state)));
    }

    /** The base blob, and a lazy project over it. */
    private static BlobBackedProject lazyOver(InMemoryProject base) {
        return new BlobBackedProject(CODEC.indexSnapshot("p", CODEC.encode("p", snapshotOf(base))));
    }

    @Nested
    class The_two_paths_write_one_blob {

        @Test
        void an_untouched_lazy_project_encodes_to_the_bytes_its_base_held() {
            InMemoryProject eager = eagerOf(40);
            byte[] fromEager = CODEC.encode("p", snapshotOf(eager));
            byte[] fromLazy = CODEC.encode("p", snapshotOf(lazyOver(eager)));
            assertArrayEquals(fromEager, fromLazy,
                    "copying every element forward must reproduce the blob exactly");
        }

        /**
         * The differential, per element rather than per blob — and the reason for that is a correction.
         *
         * <p>ADR 0017 §4.1 promised "byte-identical blobs from the two paths", and that is achievable only for a
         * project nothing has touched (the test above). <b>Element order is not part of a project's value</b>, and
         * the two implementations order differently once edited: a replaced element keeps its position in a
         * {@code LinkedHashMap} and moves to the end of a lazy project's overlay. Two blobs holding the same
         * library in a different order are both correct, so a whole-blob comparison here would be asserting
         * something untrue.
         *
         * <p>So the guard is: <b>the same set of ids, and for every id the same element bytes</b>, obtained by
         * indexing both blobs. That still catches everything the guard is for — a wrong span, an element copied
         * when it should have been re-encoded, a stale copy of something edited — because each of those changes an
         * element's bytes. It tolerates only the one thing that genuinely does not matter.
         */
        @Test
        void a_changed_lazy_project_encodes_the_same_elements_as_the_eager_one() {
            for (long seed : new long[] {1L, 2L, 20261004L, Long.MAX_VALUE / 7}) {
                InMemoryProject base = eagerOf(60);
                BlobBackedProject lazy = lazyOver(base);
                InMemoryProject eager = new InMemoryProject();
                base.elementIds().forEach(each -> eager.addElement(base.element(each).deepCopy()));

                Random random = new Random(seed);
                for (int i = 0; i < 60; i++) {
                    ModelElementId each = id("element-" + i);
                    switch (random.nextInt(6)) {
                        case 0 -> { // an attribute edit, through the element the project hands out
                            lazy.element(each).setAttribute("title", "edited " + i);
                            eager.element(each).setAttribute("title", "edited " + i);
                        }
                        case 1 -> { // a reference added
                            lazy.element(each).references("artists").add(id("artist-" + i));
                            eager.element(each).references("artists").add(id("artist-" + i));
                        }
                        case 2 -> { // removed
                            lazy.removeElement(each);
                            eager.removeElement(each);
                        }
                        case 3 -> { // replaced wholesale
                            ModelElement fresh = rich(i);
                            fresh.setAttribute("title", "replaced " + i);
                            lazy.addElement(fresh);
                            eager.addElement(fresh.deepCopy());
                        }
                        case 4 -> { // merely read, which must NOT be treated as unchanged on the lazy side
                            lazy.element(each);
                        }
                        default -> { // left entirely alone, so the fast path has something to do
                        }
                    }
                }
                for (int i = 60; i < 70; i++) { // and some brand-new elements
                    ModelElement fresh = rich(i);
                    lazy.addElement(fresh);
                    eager.addElement(fresh.deepCopy());
                }

                SnapshotIndex fromEager = CODEC.indexSnapshot("p", CODEC.encode("p", snapshotOf(eager)));
                SnapshotIndex fromLazy = CODEC.indexSnapshot("p", CODEC.encode("p", snapshotOf(lazy)));
                assertEquals(fromEager.size(), fromLazy.size(), "seed " + seed + ": different element counts");
                for (int slot = 0; slot < fromEager.size(); slot++) {
                    ModelElementId each = fromEager.idAt(slot);
                    assertTrue(fromLazy.contains(each), "seed " + seed + ": " + each + " is missing");
                    assertArrayEquals(
                            bytesOf(fromEager, each), bytesOf(fromLazy, each),
                            "seed " + seed + ": " + each + "'s bytes differ between the two encodes");
                }
            }
        }

        @Test
        void the_blob_the_fast_path_wrote_decodes_to_a_project_with_the_same_digest() {
            InMemoryProject base = eagerOf(30);
            BlobBackedProject lazy = lazyOver(base);
            lazy.element(id("element-3")).setAttribute("title", "edited");
            lazy.removeElement(id("element-7"));
            lazy.addElement(rich(99));

            byte[] blob = CODEC.encode("p", snapshotOf(lazy));
            Project decoded = CODEC.decode("p", blob).snapshot().stateOwned();
            assertEquals(ProjectDigest.of(lazy), ProjectDigest.of(decoded),
                    "a blob written by the fast path must mean what the project it came from meant");
            assertEquals(30, count(decoded), "30 elements, one removed, one added");
        }

        @Test
        void a_project_that_offers_no_bytes_still_encodes_the_way_it_always_did() {
            // The fallback, stated as a test rather than as a comment: an eager project is not a
            // ByteBackedProject, so the probe misses and the generic walk runs.
            Project eager = eagerOf(10);
            assertFalse(eager instanceof ByteBackedProject,
                    "an eager project offers no bytes, so the probe must miss and the generic walk must run");
            byte[] blob = CODEC.encode("p", snapshotOf(eager));
            assertEquals(ProjectDigest.of(eager),
                    ProjectDigest.of(CODEC.decode("p", blob).snapshot().stateOwned()));
        }
    }

    @Nested
    class What_the_fast_path_must_not_claim {

        @Test
        void an_element_merely_handed_out_is_not_unchanged() {
            BlobBackedProject lazy = lazyOver(eagerOf(5));
            assertTrue(lazy.unchangedFromBase(id("element-2")));
            lazy.element(id("element-2")); // handed out, nothing written to it
            assertFalse(lazy.unchangedFromBase(id("element-2")),
                    "this cannot know whether the caller mutated what it was given; a re-encode is the safe error");
        }

        @Test
        void a_removed_element_is_not_unchanged_and_a_created_one_is_not_either() {
            BlobBackedProject lazy = lazyOver(eagerOf(5));
            lazy.removeElement(id("element-1"));
            lazy.addElement(rich(50));
            assertFalse(lazy.unchangedFromBase(id("element-1")));
            assertFalse(lazy.unchangedFromBase(id("element-50")));
        }

        /**
         * {@code sizeOf} stays exact, and stays exact <em>by construction</em>.
         *
         * <p>ADR 0017 §5.1 wanted an {@code O(changed)} {@code sizeOf} computed from the index's lengths. Phase 5
         * makes that unnecessary and, more to the point, unwise: {@code sizeOf} runs {@code encodeTo} into a
         * counting sink, so once the encode copies bytes instead of decoding them the count is already cheap —
         * and it is still <b>the same writer's own byte count</b> rather than a second answer that could disagree.
         * D-216 and D-219 are both about a size that had to agree with its blob; trading that guarantee for a
         * constant factor would be the wrong way round.
         */
        @Test
        void size_of_agrees_with_the_blob_the_fast_path_writes() throws Exception {
            BlobBackedProject lazy = lazyOver(eagerOf(40));
            lazy.element(id("element-3")).setAttribute("title", "edited");
            lazy.removeElement(id("element-7"));
            Version version = snapshotOf(lazy);
            assertEquals(CODEC.encode("p", version).length, CODEC.sizeOf("p", version),
                    "sizeOf is the encode's own count, and the insert path refuses a buffer that is not exact");
        }
    }

    /** One element's encoded bytes, pulled out of a blob by its span. */
    private static byte[] bytesOf(SnapshotIndex index, ModelElementId id) {
        int offset = index.offsetOf(id);
        int length = index.lengthOf(id);
        byte[] bytes = new byte[length];
        System.arraycopy(index.blob(), offset, bytes, 0, length);
        return bytes;
    }

    private static int count(Project project) {
        int n = 0;
        for (ModelElementId ignored : project.elementIds()) {
            n++;
        }
        return n;
    }
}
