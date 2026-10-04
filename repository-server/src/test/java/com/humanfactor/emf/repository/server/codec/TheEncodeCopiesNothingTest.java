package com.humanfactor.emf.repository.server.codec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * The blob encode reads the project it writes; it does not copy it first.
 *
 * <h2>The ~3.5 MB D-216 could not account for</h2>
 *
 * <p>D-216 measured a 746,447-byte blob's encode at 6,062,010 bytes of allocation, removed about 2.5 MB of
 * buffer copies, established that the walk over an element's accessors is free (0.05× the blob), and recorded
 * the remaining <b>~3.5 MB as "in the writes themselves" and unexplained</b> — after three hypotheses had been
 * refuted, and rather than guess a fourth time. That was the right call and the sentence was wrong: the
 * remainder was never in the writes.
 *
 * <p>{@code writeVersion} asked the snapshot for {@code state()}, and {@code Snapshot.state()} deep-copies the
 * whole project. So every encode built a second complete object graph in order to read it — <b>838 bytes an
 * element, 5.2× the blob, 91% of the encode's allocation</b> — and did it <b>twice per insert</b>, because
 * {@code sizeOf} runs the same writer into a counting sink to get the length before {@code encodeTo} writes the
 * bytes. It is the shape every finding on this path has had: a whole representation built to answer a small
 * question about it.
 *
 * <p>It was found by pointing a JFR allocation histogram at the encode in a JVM with small fixed TLABs
 * ({@code spikes/s01-encode-allocation}), which named {@code InMemoryModelElement.deepCopy} in its first run.
 * One word fixed it: {@code stateOwned()}. The measurement afterwards is <b>131 bytes an element, 0.8× the
 * blob</b>, and every remaining byte is accounted for — the map and list iterators {@code writeElement} opens,
 * and the id list {@code elementIds()} snapshots.
 *
 * <h2>Why these tests and not one</h2>
 *
 * <p>The claim has two halves that fail independently. "It does not copy" is a claim about a call that no longer
 * happens, so it needs a project that can see the call — hence the counting double, and the counter-arm that
 * shows the double can see one. "The bytes did not change" is the thing the first half could break: aliasing the
 * live project instead of a copy is only sound because the writer reads, and a writer that wrote different bytes
 * from a project it did not own would be a worse defect than the cost it saved.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TheEncodeCopiesNothingTest {

    private static final LogMessage LOG = new LogMessage("tester", Instant.EPOCH, "test");

    private final BinaryVersionCodec codec = new BinaryVersionCodec();

    @Nested
    class The_project_is_read_where_it_lies {

        @Test
        void so_an_encode_copies_it_no_times() {
            AtomicInteger copies = new AtomicInteger();
            Version version = snapshotOf(counting(withElements(200), copies));

            codec.encode("library", version);

            assertEquals(0, copies.get(),
                    "the encoder reads the project; a copy of it is a second whole graph for nothing");
        }

        /** And the size count, which is the same writer — so an insert, which does both, copies none. */
        @Test
        void and_neither_does_the_size_count_the_insert_takes_first() throws Exception {
            AtomicInteger copies = new AtomicInteger();
            Version version = snapshotOf(counting(withElements(200), copies));

            long size = codec.sizeOf("library", version);
            codec.encodeTo(new java.io.ByteArrayOutputStream(), "library", version);

            assertEquals(0, copies.get(),
                    "insertVersion calls sizeOf and then encodeTo, so a copy here is paid twice a row");
            assertTrue(size > 0, "and the count still counted something: " + size);
        }

        /**
         * Whereas asking the snapshot for its state copies once, which is what makes the zeros above mean
         * something.
         *
         * <p>Without this the test above would pass just as well against a double that cannot see a copy at
         * all — a delegate that forgot to count, or a {@code copy()} the encoder reaches by another name.
         */
        @Test
        void whereas_asking_the_snapshot_for_its_state_copies_once() {
            AtomicInteger copies = new AtomicInteger();
            Snapshot snapshot = Snapshot.restored(counting(withElements(200), copies), null);

            snapshot.state();

            assertEquals(1, copies.get(), "state() is the deep copy, and the instrument can see it");
            assertEquals(1, copies.get(), "while stateOwned() is not");
            snapshot.stateOwned();
            assertEquals(1, copies.get(), "stateOwned() must not copy, which is the whole of the change");
        }
    }

    @Nested
    class And_it_reads_rather_than_fetches {

        /**
         * The encoder asks {@code elementForReading}, never {@code element}.
         *
         * <p>The distinction is the whole licence for aliasing a project the encoder does not own:
         * {@code element} is the accessor an editor uses and a lazy project <em>promotes</em> on it, so an
         * encode that used it would make the library resident in order to write it — the cost this ADR exists
         * to remove, reintroduced by one word.
         *
         * <p><b>This test exists because a mutant proved nothing else catches it.</b> Swapping the call for
         * {@code element(id)} left the whole codec suite green, because on a {@code BlobBackedProject} the
         * generic branch is unreachable for a base element: {@code unchangedFromBase} is true for exactly the
         * elements that would be promoted, so they all take the copy-forward path instead. The two accessors
         * are therefore indistinguishable on every implementation that exists — which is an argument for
         * testing the <em>call</em>, since no state can tell them apart.
         *
         * <p>A project that is not {@code ByteBackedProject} is what reaches the branch: the capability probe
         * misses, so every element goes through it.
         */
        @Test
        void which_is_the_only_thing_that_makes_aliasing_a_project_it_does_not_own_sound() {
            AtomicInteger forEditing = new AtomicInteger();
            AtomicInteger forReading = new AtomicInteger();
            Project watched = watching(withElements(50), forEditing, forReading);

            codec.encode("library", snapshotOf(watched));

            assertEquals(0, forEditing.get(),
                    "the encoder called element(), which a lazy project promotes on — so encoding one would "
                            + "make it resident to write it");
            assertEquals(50, forReading.get(),
                    "and it should have read every element through elementForReading: " + forReading.get());
        }
    }

    @Nested
    class And_the_bytes_did_not_change {

        /**
         * The blob of a project read in place is the blob of the same project copied first.
         *
         * <p>The differential that matters: the encoder now aliases a project something else owns, and the only
         * thing that makes that sound is that it reads. If it wrote differently from a project it did not own —
         * through a lazily-built view, say, or an accessor with a side effect — the bytes would diverge here.
         */
        @Test
        void byte_for_byte_against_the_copy_the_encoder_used_to_make() {
            InMemoryProject project = withElements(200);
            byte[] inPlace = codec.encode("library", snapshotOf(project));
            byte[] fromACopy = codec.encode("library", snapshotOf(project.copy()));

            assertArrayEquals(fromACopy, inPlace,
                    "the encoder wrote different bytes for a project it aliased than for one it owned");
        }

        /** And the blob still decodes to the state it was given, which the digest says exactly. */
        @Test
        void and_the_blob_still_decodes_to_the_project_it_was_given() {
            InMemoryProject project = withElements(200);
            byte[] blob = codec.encode("library", snapshotOf(project));

            Project decoded = codec.decode("library", blob).snapshot().state();

            assertEquals(ProjectDigest.of(project), ProjectDigest.of(decoded),
                    "the round trip lost or changed something");
        }

        /** Including the project the encoder is most likely to alias wrongly: a lazy one over bytes. */
        @Test
        void including_a_blob_backed_project_which_the_encoder_must_not_promote() {
            InMemoryProject project = withElements(200);
            byte[] first = codec.encode("library", snapshotOf(project));
            Project lazily = codec.lazySnapshot("library", first).orElseThrow().stateOwned();

            byte[] again = codec.encode("library", snapshotOf(lazily));

            assertArrayEquals(first, again,
                    "re-encoding a lazy project must reproduce its base blob exactly");
            assertEquals(0, ((BlobBackedProject) lazily).residentElements(),
                    "and must not have made the library resident to write it");
        }
    }

    @Nested
    class And_what_it_costs_now {

        /**
         * Less than the copy it no longer makes — a differential, not a threshold.
         *
         * <p>The first version of this asserted "less than the blob" and failed at 1.1×, which was a guess
         * dressed as a claim: how an encode's allocation compares to its blob depends on how dense the
         * fixture's elements are, and says nothing about the change. What the change can be held to is the
         * comparison it is: the encode now costs less than the deep copy it used to take <em>before</em> it
         * started writing. Both arms run on the same project in the same JVM, so no byte count has to be
         * believed on its own.
         */
        @Test
        void less_than_the_copy_it_no_longer_makes() throws Exception {
            int elements = 10_000;
            InMemoryProject project = withElements(elements);
            Version version = snapshotOf(project);
            int blob = codec.encode("library", version).length;
            for (int i = 0; i < 3; i++) {
                toNowhere(version);
                version.snapshot().state();
            }

            long reading = allocatedBy(() -> toNowhere(version));
            long copying = allocatedBy(() -> version.snapshot().state());

            System.out.printf("%n==== the blob encode, %,d elements, a %,d byte blob ====%n"
                            + "  the encode as it is       %,12d bytes  (%.1fx the blob, %,d per element)%n"
                            + "  the deep copy it dropped  %,12d bytes  (%.1fx the blob, %,d per element)%n"
                            + "  so the encode was         %,12d bytes before this change (%.1fx)%n",
                    elements, blob,
                    reading, (double) reading / blob, reading / elements,
                    copying, (double) copying / blob, copying / elements,
                    reading + copying, (double) (reading + copying) / blob);

            assertTrue(reading < copying,
                    "the encode should cost less than the copy it used to take before writing anything: "
                            + reading + " against " + copying);
        }

        private long toNowhere(Version version) {
            VersionCodec.CountingSink sink = new VersionCodec.CountingSink();
            try {
                codec.encodeTo(sink, "library", version);
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            return sink.written();
        }

        private long allocatedBy(Runnable work) {
            com.sun.management.ThreadMXBean threads =
                    (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
            long id = Thread.currentThread().getId();
            long before = threads.getThreadAllocatedBytes(id);
            work.run();
            return threads.getThreadAllocatedBytes(id) - before;
        }
    }

    // ---- helpers ---------------------------------------------------------------

    private static Version snapshotOf(Project state) {
        return new Version(VersionId.of("v0"), "trunk", 0, null, null,
                new ChangePackage(List.of(), LOG), Snapshot.restored(state, null));
    }

    private static InMemoryProject withElements(int count) {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < count; i++) {
            ModelElement e = ModelElement.create(ModelElementId.fromString("e" + i), "Track");
            e.setAttribute("title", "A track title of a realistic length, number " + i);
            e.setAttribute("position", i);
            e.references("release").add(ModelElementId.fromString("r" + (i / 10)));
            e.attributeValues("genres").add("Jazz");
            project.addElement(e);
        }
        return project;
    }

    /** Records which accessor the encoder reaches for, since no state distinguishes them. */
    private static Project watching(Project delegate, AtomicInteger forEditing, AtomicInteger forReading) {
        return new Project() {
            @Override
            public boolean contains(ModelElementId id) {
                return delegate.contains(id);
            }

            @Override
            public ModelElement element(ModelElementId id) {
                forEditing.incrementAndGet();
                return delegate.element(id);
            }

            @Override
            public ModelElement elementForReading(ModelElementId id) {
                forReading.incrementAndGet();
                return delegate.elementForReading(id);
            }

            @Override
            public void addElement(ModelElement element) {
                delegate.addElement(element);
            }

            @Override
            public void removeElement(ModelElementId id) {
                delegate.removeElement(id);
            }

            @Override
            public Iterable<ModelElementId> elementIds() {
                return delegate.elementIds();
            }

            @Override
            public long structuralVersion() {
                return delegate.structuralVersion();
            }

            @Override
            public Project copy() {
                return delegate.copy();
            }
        };
    }

    private static Project counting(Project delegate, AtomicInteger copies) {
        return new Project() {
            @Override
            public boolean contains(ModelElementId id) {
                return delegate.contains(id);
            }

            @Override
            public ModelElement element(ModelElementId id) {
                return delegate.element(id);
            }

            @Override
            public void addElement(ModelElement element) {
                delegate.addElement(element);
            }

            @Override
            public void removeElement(ModelElementId id) {
                delegate.removeElement(id);
            }

            @Override
            public Iterable<ModelElementId> elementIds() {
                return delegate.elementIds();
            }

            @Override
            public long structuralVersion() {
                return delegate.structuralVersion();
            }

            @Override
            public Project copy() {
                copies.incrementAndGet();
                return delegate.copy();
            }
        };
    }

}
