package com.humanfactor.emf.repository.server.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * A version's metadata, read without materialising the project it stored.
 *
 * <h2>The History page that could not be opened</h2>
 *
 * <p>The embedder imported 44,000 tracks, restarted, and opened a Release Editor's History page. The UI froze
 * for a minute and the heap gave out. The dump named one thread — "Sonoteca library" — retaining
 * <b>1,398,864,200 bytes, 65.57%</b> of the heap, accumulating inside {@code BinaryVersionCodec.decode} called
 * from {@code JdbcPersistenceProvider.version}, with a single <b>285,425,762-byte</b> version blob (v146, whose
 * log message reads "Import 8727 albums so far") and <b>717,872</b> {@code InMemoryModelElement} decoded out of
 * it before the end.
 *
 * <p>{@code VersioningEngine.history} walked a branch's whole ancestry through {@code provider.version}, which
 * decodes a blob <em>in full</em>, snapshot included, and accumulated every {@code Version} in one list. A
 * history row is a log message, an author, a time and a set of operations. The project is the part no listing
 * reads — and every caller of {@code getHistory} already projects to a summary or an entry, so nothing wanted
 * what it was paying for.
 *
 * <h2>Why these assertions and not a memory measurement</h2>
 *
 * <p>Peak residency is what exhausts a heap and is the hardest thing to assert in a unit test, so the claim is
 * tested where it is decidable: <b>the returned version has no snapshot</b>, and <b>everything a listing reads
 * is still there</b>. A build that went back to the full decode fails the first; a build that skipped too much
 * fails the second. The pair is what makes either worth having — a metadata read that dropped the operations
 * would be cheap, green on the first assertion, and useless.
 *
 * <p>The size differential is asserted too, in the one form a unit test can state honestly: the blob of a
 * snapshot-bearing version is far larger than its own change package, so a reader that keeps the second and
 * drops the first is doing something a reader that keeps both cannot.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AHistoryListingCarriesNoProjectsTest {

    private static final LogMessage LOG =
            new LogMessage("tester", Instant.parse("2026-10-07T20:00:00Z"), "Import 8727 albums so far");

    private final BinaryVersionCodec codec = new BinaryVersionCodec();

    @Nested
    class Reading_a_version_for_a_listing {

        @Test
        void gives_back_no_snapshot_at_all() {
            byte[] blob = codec.encode("library", withSnapshotOf(500));

            Version listed = codec.metadataOf("library", blob);

            assertNull(listed.snapshot(),
                    "a listing that carries projects is the 1.4 GB a History page could not fit");
        }

        @Test
        void and_keeps_everything_a_history_row_is_made_of() {
            // The counter-assertion, and the one that makes the null above worth having: a metadata read that
            // dropped the operations would be cheaper still and would show an empty history.
            Version stored = withSnapshotOf(500);
            byte[] blob = codec.encode("library", stored);

            Version listed = codec.metadataOf("library", blob);

            assertEquals(stored.id(), listed.id());
            assertEquals(stored.branch(), listed.branch());
            assertEquals(stored.sequence(), listed.sequence());
            assertEquals(stored.previous(), listed.previous());
            assertEquals(stored.mergedFrom(), listed.mergedFrom());
            assertEquals(stored.historyChain(), listed.historyChain(),
                    "the history chain sits BEHIND the snapshot in the blob, so reading it is the reason this "
                            + "cannot stop early the way branchOf does");
            assertEquals("Import 8727 albums so far", listed.changePackage().logMessage().message());
            assertEquals("tester", listed.changePackage().logMessage().author());
            assertEquals(stored.changePackage().operations().size(),
                    listed.changePackage().operations().size());
            assertNotNull(listed.changePackage().operations().get(0));
        }

        @Test
        void and_says_whether_the_version_had_one_rather_than_leaving_it_to_be_inferred() {
            // "Stored state" and "stored none" are different facts about a version, and a null snapshot is now
            // what BOTH look like through metadataOf.
            byte[] withState = codec.encode("library", withSnapshotOf(50));
            byte[] withoutState = codec.encode("library", withoutSnapshot());

            assertTrue(codec.hadSnapshot("library", withState));
            assertEquals(false, codec.hadSnapshot("library", withoutState));
            assertNull(codec.metadataOf("library", withState).snapshot());
            assertNull(codec.metadataOf("library", withoutState).snapshot());
        }

        @Test
        void whereas_the_full_decode_still_returns_the_project_it_always_did() {
            // The differential arm. Without it the assertions above would pass against a codec that had lost
            // the ability to store state at all.
            byte[] blob = codec.encode("library", withSnapshotOf(500));

            Version whole = codec.decode("library", blob);

            assertNotNull(whole.snapshot(), "decode is unchanged; metadataOf is a second question");
            assertEquals(500, count(whole.snapshot().stateOwned().elementIds()));
        }
    }

    @Nested
    class What_the_two_reads_cost {

        /**
         * The blob is mostly project, which is the whole reason this method exists.
         *
         * <p>Stated as a ratio rather than a byte count, because a byte count is a fixture's property and a
         * ratio is the format's: a snapshot-bearing version is dominated by its elements, so dropping them is
         * the difference between a listing that fits and one that does not.
         */
        @Test
        void the_project_is_most_of_what_a_stored_version_weighs() {
            Version stored = withSnapshotOf(5_000);
            int whole = codec.encode("library", stored).length;
            int withoutState = codec.encode("library", withoutSnapshot()).length;

            assertTrue(whole > withoutState * 10L,
                    "a snapshot-bearing blob should dwarf the same version without one: "
                            + whole + " against " + withoutState);
        }

        /** And a listing of many versions keeps none of their elements, which is the property that broke. */
        @Test
        void so_a_whole_chain_read_for_listing_keeps_no_elements() {
            List<Version> listed = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                listed.add(codec.metadataOf("library", codec.encode("library", withSnapshotOf(500))));
            }

            assertEquals(20, listed.size());
            assertTrue(listed.stream().allMatch(version -> version.snapshot() == null),
                    "twenty versions, twenty projects, and that is what one list used to hold");
            assertTrue(listed.stream().allMatch(version -> !version.changePackage().operations().isEmpty()),
                    "and every one still has the operations its row is drawn from");
        }
    }

    // ---- fixtures --------------------------------------------------------------

    private static Version withSnapshotOf(int elements) {
        return new Version(VersionId.of("v146"), "trunk", 146, VersionId.of("v145"), null,
                new ChangePackage(operations(), LOG),
                Snapshot.restored(projectOf(elements), null), "vellum-emf");
    }

    private static Version withoutSnapshot() {
        return new Version(VersionId.of("v147"), "trunk", 147, VersionId.of("v146"), null,
                new ChangePackage(operations(), LOG), null, "vellum-emf");
    }

    private static List<AbstractOperation> operations() {
        List<AbstractOperation> operations = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            operations.add(new AttributeOperation(
                    ModelElementId.fromString("e" + i), "title", null, "A track title, number " + i));
        }
        return operations;
    }

    private static InMemoryProject projectOf(int elements) {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < elements; i++) {
            ModelElement element = ModelElement.create(ModelElementId.fromString("e" + i), "Track");
            element.setAttribute("title", "A track title of a realistic length, number " + i);
            element.setAttribute("position", i);
            element.references("release").add(ModelElementId.fromString("r" + (i / 10)));
            project.addElement(element);
        }
        return project;
    }

    private static int count(Iterable<?> ids) {
        int n = 0;
        for (Object ignored : ids) {
            n++;
        }
        return n;
    }
}
