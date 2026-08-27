package com.humanfactor.emf.repository.clientkit.projection;

import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The behaviour {@link VersionKeyedMemo} adds over recomputing by hand. Conformance to the shared seam contract is
 * pinned separately by the testkit; these are the properties that justify the class existing at all.
 */
class VersionKeyedMemoTest {

    private final InMemoryProject replica = new InMemoryProject();
    private final AtomicInteger evaluations = new AtomicInteger();

    private final Function<Project, String> countingQuery = project -> {
        evaluations.incrementAndGet();
        StringBuilder names = new StringBuilder();
        for (ModelElementId id : project.elementIds()) {
            names.append(project.element(id).getAttribute("name")).append(',');
        }
        return names.toString();
    };

    VersionKeyedMemoTest() {
        for (int i = 0; i < 5; i++) {
            InMemoryModelElement element = new InMemoryModelElement(ModelElementId.fromString("e" + i), "Entry");
            element.setAttribute("name", "Name" + i);
            replica.addElement(element);
        }
    }

    @Test
    void manyReadsAtOneVersionEvaluateTheQueryOnce() {
        VersionKeyedMemo<String> memo = new VersionKeyedMemo<>(replica, countingQuery);
        memo.onAdvanced(VersionId.of("v1"), List.of());

        for (int i = 0; i < 50; i++) {
            memo.projection();
        }

        assertEquals(1, evaluations.get(), "50 reads at one version must evaluate the query once");
        assertEquals(49, memo.stats().hits());
        assertEquals(1, memo.stats().recomputes());
    }

    @Test
    void advancingInvalidates() {
        VersionKeyedMemo<String> memo = new VersionKeyedMemo<>(replica, countingQuery);
        memo.onAdvanced(VersionId.of("v1"), List.of());
        String before = memo.projection();

        ModelElementId target = ModelElementId.fromString("e0");
        new AttributeOperation(target, "name", "Name0", "Renamed").apply(replica);
        memo.onAdvanced(VersionId.of("v2"), List.of());
        assertEquals(1, evaluations.get(),
                "advancing alone must not re-evaluate — invalidation is lazy, which is what keeps it off the "
                        + "applier thread");

        String after = memo.projection();
        assertEquals(2, evaluations.get(), "the first read after an advance re-evaluates");
        assertTrue(after.contains("Renamed"), "and sees the new state");
        assertTrue(before.contains("Name0"), "while the earlier answer was correct for its own version");
    }

    @Test
    void advancingWithoutReadingCostsNothing() {
        VersionKeyedMemo<String> memo = new VersionKeyedMemo<>(replica, countingQuery);
        for (int i = 1; i <= 100; i++) {
            memo.onAdvanced(VersionId.of("v" + i), List.of());
        }
        assertEquals(0, evaluations.get(),
                "invalidation must not evaluate the query — that is what keeps it off the applier thread");
        assertEquals(VersionId.of("v100"), memo.version());
    }

    /**
     * The property that justifies putting this in the kit rather than leaving it to each adopter. Twenty readers
     * arrive together on a freshly-invalidated memo; the naive implementation evaluates the query twenty times.
     *
     * <p><b>The overlap is waited for, not slept for.</b> The evaluation count alone would pass without any
     * overlap at all — readers arriving after the first has finished are ordinary hits — so the assertion that
     * actually needs the readers to collide is {@code singleFlightWaits() > 0}. An earlier version bought that
     * collision with a 30 ms sleep inside the deriver, which is the flaky shape this repository's own design note
     * argues against everywhere else: on a loaded machine twenty threads may not all arrive inside the window.
     * The winner now holds the deriver open until it can see the other nineteen blocked on the monitor, so the
     * collision is a fact rather than a hope.
     */
    @Test
    void concurrentReadersAfterAnAdvanceEvaluateTheQueryOnce() throws Exception {
        List<Thread> contenders = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        VersionKeyedMemo<String> memo = new VersionKeyedMemo<>(replica, project -> {
            evaluations.incrementAndGet();
            awaitContenders(contenders, 19);
            return "derived";
        });
        memo.onAdvanced(VersionId.of("v1"), List.of());

        int readers = 20;
        CyclicBarrier startTogether = new CyclicBarrier(readers);
        List<Thread> threads = new java.util.ArrayList<>();
        for (int i = 0; i < readers; i++) {
            Thread thread = new Thread(() -> {
                try {
                    startTogether.await();
                    assertEquals("derived", memo.projection());
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            }, "reader-" + i);
            threads.add(thread);
            contenders.add(thread);
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }

        assertEquals(1, evaluations.get(),
                "a burst of readers on a stale memo must produce one recompute, not one per reader");
        assertEquals(readers, memo.stats().hits() + memo.stats().recomputes() + memo.stats().singleFlightWaits(),
                "every read must be accounted for in exactly one of the three counters");
        assertTrue(memo.stats().singleFlightWaits() > 0,
                "the readers that lost the race should be counted as single-flight waits, not as hits");
    }

    @Test
    void verifyCatchesAStaleAnswerThatWasNotInvalidated() {
        // A memo cannot drift the way a stateful projection can; the only way it goes wrong is by failing to
        // invalidate. Simulated here by mutating the replica WITHOUT telling the memo the version moved — exactly
        // what a follower that forgot to call onAdvanced would do.
        VersionKeyedMemo<String> memo = new VersionKeyedMemo<>(replica, countingQuery);
        memo.onAdvanced(VersionId.of("v1"), List.of());
        memo.projection();
        assertTrue(memo.verify().isEmpty(), "a freshly computed memo is consistent");

        new AttributeOperation(ModelElementId.fromString("e0"), "name", "Name0", "Changed").apply(replica);

        var complaint = memo.verify();
        assertTrue(complaint.isPresent(), "a memo serving an answer the replica no longer supports is stale");
        assertTrue(complaint.get().contains("does not match"), complaint.get());
    }

    @Test
    void hitRateIsReportable() {
        VersionKeyedMemo<String> memo = new VersionKeyedMemo<>(replica, countingQuery);
        assertTrue(Double.isNaN(memo.stats().hitRate()), "no reads yet means no rate, not a zero rate");

        memo.onAdvanced(VersionId.of("v1"), List.of());
        for (int i = 0; i < 4; i++) {
            memo.projection();
        }
        assertEquals(0.75, memo.stats().hitRate(), 1e-9, "one recompute in four reads");
    }

    /**
     * Blocks until {@code wanted} of {@code threads} are waiting to enter a monitor — which, on a memo whose miss
     * path is single-flighted, is exactly the state a reader that lost the race is in. Bounded, and it fails with
     * what it actually saw rather than timing out silently.
     */
    private static void awaitContenders(List<Thread> threads, int wanted) {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            long blocked = threads.stream().filter(t -> t.getState() == Thread.State.BLOCKED).count();
            if (blocked >= wanted) {
                return;
            }
            Thread.onSpinWait();
        }
        long blocked = threads.stream().filter(t -> t.getState() == Thread.State.BLOCKED).count();
        throw new IllegalStateException("only " + blocked + " of " + wanted + " readers ever contended for the "
                + "recompute monitor, so this run would not have exercised single-flighting");
    }
}
