package com.humanfactor.emf.repository.server.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.progress.CurrentWork;
import com.humanfactor.emf.repository.progress.WorkCounter;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Version;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * A decode counts the elements it reads, so a large checkout can be a bar rather than a wait (S-09, T-14.45).
 *
 * <p>Sonoteca's spike profiled a 25-second library open on 503,497 elements and found 53–72% of the samples
 * inside this class — {@code BinaryVersionCodec$Counting.read}, {@code JdbcPersistenceProvider.branch},
 * {@code EmfWorkspace.checkout} — linear at 28–33 µs an element. It also refuted the cheap alternative: counting
 * rows or bytes at the {@code DataSource}, which needs no change here, would have measured the 1.4–2.0% that is
 * H2 and produced a bar that finishes in half a second.
 *
 * <p>So the number has to come from the one loop that knows it. {@code readProject} reads the element count out
 * of the blob before reading any element, which is why the denominator here is a fact rather than an estimate.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TheDecodeSaysHowFarItHasGotTest {

    private static final LogMessage LOG = new LogMessage("tester", Instant.parse("2026-01-01T00:00:00Z"), "m");

    /** Enough elements to cross the report stride twice and leave a remainder, so none of the three is assumed. */
    private static final int ELEMENTS = 2_500;

    private final BinaryVersionCodec codec = new BinaryVersionCodec();

    @Nested
    class A_counter_handed_to_the_decode {

        @Test
        void is_told_the_element_count_before_anything_is_read() {
            Recording counter = new Recording();

            codec.decode("p", snapshotBlobOf(ELEMENTS), counter);

            assertEquals(List.of(ELEMENTS), counter.expected,
                    "the denominator is stated once, from the count the blob carries");
            assertTrue(counter.firstWorkedAfterExpecting,
                    "and before any units are reported, or a binding would have to render a bar it cannot size");
        }

        @Test
        void and_counts_up_to_exactly_that_many() {
            Recording counter = new Recording();

            codec.decode("p", snapshotBlobOf(ELEMENTS), counter);

            assertEquals(ELEMENTS, counter.total(),
                    "a bar that stops at 2,480 of 2,500 is a bar that never finishes -- the remainder after the "
                            + "last whole stride has to be reported too");
        }

        @Test
        void in_strides_rather_than_once_per_element() {
            // The ask that commissioned this specified batching. A quarter of a million calls to deliver what a
            // display can draw a few times a second is the cost this avoids; the arithmetic is on
            // BinaryVersionCodec.ELEMENTS_PER_REPORT.
            Recording counter = new Recording();

            codec.decode("p", snapshotBlobOf(ELEMENTS), counter);

            assertEquals(3, counter.worked.size(),
                    "2,500 elements is two whole strides of 1,000 and a remainder of 500");
            assertEquals(List.of(1_000, 1_000, 500), counter.worked);
        }
    }

    @Nested
    class A_decode_reached_through_the_layers_that_carry_no_counter {

        @Test
        void picks_up_the_one_the_caller_entered(){
            // The bridge CurrentWork exists for. Between a checkout and this loop sit RepositoryService,
            // VersioningEngine, baseStateOf, LazySnapshotReads and the provider -- five layers with no business
            // knowing about progress. This is the no-counter overload every one of them calls.
            Recording counter = new Recording();
            byte[] blob = snapshotBlobOf(ELEMENTS);

            try (CurrentWork.Scope scope = CurrentWork.enter(counter)) {
                codec.decode("p", blob);
            }

            assertEquals(ELEMENTS, counter.total(), "the ambient counter was not reached");
            assertEquals(List.of(ELEMENTS), counter.expected);
        }

        @Test
        void and_reports_nothing_when_nobody_entered_one() {
            Recording counter = new Recording();
            byte[] blob = snapshotBlobOf(ELEMENTS);

            try (CurrentWork.Scope scope = CurrentWork.enter(counter)) {
                // Deliberately empty: the scope is opened and closed without a decode inside it. An
                // assertTrue(true) stood here as filler and is gone -- an empty block is legal Java, and a line
                // that reads as a check while asserting nothing is worse than the blank space it fills. The
                // claim this test makes is the assertEquals below, after the scope has closed.
            }
            codec.decode("p", blob);

            assertEquals(0, counter.total(),
                    "a counter whose scope has closed must not keep collecting -- a thread-local that outlives "
                            + "its scope reports one caller's work against another's bar");
        }

        @Test
        void and_a_nested_scope_gives_the_outer_one_back() {
            Recording outer = new Recording();
            Recording inner = new Recording();
            byte[] blob = snapshotBlobOf(ELEMENTS);

            try (CurrentWork.Scope outerScope = CurrentWork.enter(outer)) {
                try (CurrentWork.Scope innerScope = CurrentWork.enter(inner)) {
                    codec.decode("p", blob);
                }
                codec.decode("p", blob);
            }

            assertEquals(ELEMENTS, inner.total(), "the inner scope took the inner counter");
            assertEquals(ELEMENTS, outer.total(),
                    "and closing it restored the outer one rather than clearing it, which is what a checkout "
                            + "nested inside a reported one would otherwise cost the outer wait");
        }
    }

    @Nested
    class The_lazy_snapshot_read_a_real_checkout_goes_through {

        @Test
        void counts_the_same_elements_the_whole_decode_would() {
            // Counting in decode alone left the bar motionless, and the end-to-end test is what said so:
            // lazySnapshotReads is a JdbcPersistenceProvider default, so a resolve reaches the blob through
            // lazySnapshot and never through decode. Two entry points to the same loop, and progress is a
            // property of the loop rather than of whichever door the provider happened to use.
            Recording counter = new Recording();
            byte[] blob = snapshotBlobOf(ELEMENTS);

            try (CurrentWork.Scope scope = CurrentWork.enter(counter)) {
                codec.lazySnapshot("p", blob);
            }

            assertEquals(List.of(ELEMENTS), counter.expected, "the lazy read states the same denominator");
            assertEquals(ELEMENTS, counter.total(), "and counts up to it");
        }

        @Test
        void and_still_hands_back_a_snapshot_over_the_blob() {
            // The counting must not have changed what the read is for: ADR 0017's promise is that this path
            // builds an index over the bytes rather than a graph, and a counter is not a reason to walk more.
            Recording counter = new Recording();
            byte[] blob = snapshotBlobOf(ELEMENTS);

            java.util.Optional<com.humanfactor.emf.repository.version.Snapshot> read;
            try (CurrentWork.Scope scope = CurrentWork.enter(counter)) {
                read = codec.lazySnapshot("p", blob);
            }

            assertTrue(read.isPresent(), "the blob carries a snapshot, so the lazy read finds one");
            int ids = 0;
            for (ModelElementId id : read.get().state().elementIds()) {
                ids++;
            }
            assertEquals(ELEMENTS, ids, "and it is the whole project, reachable by id");
        }
    }

    // ------------------------------------------------------------------ helpers

    /** A counter that records what it was told, which is the whole of what these tests assert. */
    private static final class Recording implements WorkCounter {

        private final List<Integer> expected = new ArrayList<>();
        private final List<Integer> worked = new ArrayList<>();
        private boolean firstWorkedAfterExpecting = true;

        @Override
        public void expecting(int units) {
            expected.add(units);
        }

        @Override
        public void worked(int units) {
            if (expected.isEmpty()) {
                firstWorkedAfterExpecting = false;
            }
            worked.add(units);
        }

        int total() {
            return worked.stream().mapToInt(Integer::intValue).sum();
        }
    }

    /**
     * A blob whose version carries a snapshot of {@code elements} elements.
     *
     * <p>Through the engine at interval 1, which is how the codec's own tests make a snapshot: a shared project
     * plus a commit, where every commit snapshots. The elements are plain and distinct, because what is being
     * counted is how many there are rather than what is in them.
     */
    private byte[] snapshotBlobOf(int elements) {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < elements; i++) {
            ModelElement element = ModelElement.create(
                    ModelElementId.fromString("e" + i), "Thing");
            element.setAttribute("n", String.valueOf(i));
            project.addElement(element);
        }
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(), 1);
        Version shared = engine.share("p", project, LOG);
        assertTrue(shared.hasSnapshot(), "at interval 1 the shared root carries a snapshot");
        return codec.encode("p", shared);
    }
}
