package com.humanfactor.emf.repository.clientkit.projection;

import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The locking discipline, pinned. Every assertion here is positive — something must complete, or must have already
 * happened — because negative timing assertions ("the reader did not finish within 100 ms") are the flaky kind and
 * would eventually be deleted by whoever is on call when they misfire.
 */
class GuardedReplicaTest {

    private final InMemoryProject model = new InMemoryProject();
    private final GuardedReplica replica;

    GuardedReplicaTest() {
        InMemoryModelElement element = new InMemoryModelElement(ModelElementId.fromString("e1"), "Entry");
        element.setAttribute("name", "before");
        model.addElement(element);
        replica = new GuardedReplica(model, VersionId.of("v1"));
    }

    private static List<AbstractOperation> rename(String from, String to) {
        return List.of(new AttributeOperation(ModelElementId.fromString("e1"), "name", from, to));
    }

    private String name() {
        return (String) replica.read(p -> p.element(ModelElementId.fromString("e1")).getAttribute("name"));
    }

    @Test
    void readsSeeTheReplicaAndAdvancesMoveIt() {
        assertEquals("before", name());
        assertEquals(VersionId.of("v1"), replica.version());

        replica.advance(VersionId.of("v2"), rename("before", "after"));

        assertEquals("after", name());
        assertEquals(VersionId.of("v2"), replica.version());
    }

    /**
     * <b>The regression test this class exists for.</b> A fetch may take as long as it likes — two round-trips over
     * a real network, a slow datastore, a retry — and it must not stall a single reader. The first version of this
     * discipline held the write lock across the fetch, and the probe measured a ~90 ms reader stall where correct
     * scoping gives 3.7 ms. Here the fetcher does not return until a reader on another thread has completed, so if
     * anyone ever moves the fetch inside the write lock this test deadlocks rather than quietly getting slower.
     */
    @Test
    void aReaderRunsToCompletionWhileTheFetchIsStillInFlight() throws Exception {
        CountDownLatch readerFinished = new CountDownLatch(1);
        AtomicReference<String> readDuringFetch = new AtomicReference<>();

        boolean advanced = replica.advance(base -> {
            assertEquals(VersionId.of("v1"), base, "the fetcher is told where the replica actually is");
            Thread reader = new Thread(() -> {
                readDuringFetch.set(name());
                readerFinished.countDown();
            }, "reader-during-fetch");
            reader.start();
            assertTrue(readerFinished.await(5, TimeUnit.SECONDS),
                    "a reader must run to completion while a fetch is in flight — the fetch is outside the lock");
            return new GuardedReplica.Span(VersionId.of("v2"), rename("before", "after"));
        });

        assertTrue(advanced);
        assertEquals("before", readDuringFetch.get(), "and it read the pre-advance state, which is correct");
        assertEquals("after", name());
    }

    @Test
    void anUpToDateFetchDoesNotAdvanceOrNotify() throws Exception {
        List<VersionId> notified = new ArrayList<>();
        replica.addVersionListener(notified::add);

        boolean advanced = replica.advance(base -> GuardedReplica.Span.upToDate());

        assertFalse(advanced, "already at head");
        assertEquals(VersionId.of("v1"), replica.version());
        assertTrue(notified.isEmpty(), "nothing moved, so nothing should be told that something moved");
    }

    @Test
    void aFailedFetchLeavesTheReplicaReadableAtItsLastGoodVersion() {
        assertThrows(IllegalStateException.class,
                () -> replica.advance(base -> {
                    throw new IllegalStateException("server down");
                }));

        assertEquals("before", name(), "a transport failure is a staleness event, not an outage");
        assertEquals(VersionId.of("v1"), replica.version());
    }

    /**
     * Projections advance inside the write lock, so by the time one is notified the replica already reflects the
     * span. A projection that rebuilds — most of them — depends on exactly this.
     */
    @Test
    void aProjectionIsNotifiedAfterTheReplicaAlreadyReflectsTheSpan() {
        AtomicReference<String> seenByProjection = new AtomicReference<>();
        AtomicReference<VersionId> seenVersion = new AtomicReference<>();

        replica.register(new ProjectionCache<String>() {
            @Override
            public String projection() {
                return "unused";
            }

            @Override
            public VersionId version() {
                return seenVersion.get();
            }

            @Override
            public void onAdvanced(VersionId head, List<AbstractOperation> span) {
                seenVersion.set(head);
                // Reading the model directly is safe here and ONLY here: this runs under the write lock.
                seenByProjection.set((String) model.element(ModelElementId.fromString("e1")).getAttribute("name"));
            }

            @Override
            public Optional<String> verify() {
                return Optional.empty();
            }
        });

        replica.advance(VersionId.of("v2"), rename("before", "after"));

        assertEquals("after", seenByProjection.get(),
                "a projection must see the advanced replica, not the one it is replacing");
        assertEquals(VersionId.of("v2"), seenVersion.get());
    }

    /**
     * {@link GuardedReplica#registerNew} exists to close a window, so the test has to open it: an applier is
     * started and gets as far as trying to advance while the factory is still building, and the assertion is that
     * the span it carried was nevertheless delivered to the projection the factory returned.
     *
     * <p>The thread-state wait is what makes this a proof rather than a coincidence. Without it the applier might
     * simply have been slow, and the test would pass against a build-then-register implementation too; with it,
     * the applier is confirmed parked on the write lock <em>while the factory is still running</em>, which is the
     * exclusion being claimed.
     */
    @Test
    void registerNewLeavesNoWindowForASpanToLandIn() throws Exception {
        List<VersionId> deliveredToProjection = new ArrayList<>();
        CountDownLatch factoryRunning = new CountDownLatch(1);

        Thread applier = new Thread(() -> {
            awaitLatch(factoryRunning);
            replica.advance(VersionId.of("v2"), rename("before", "after"));
        }, "applier");
        applier.start();

        ProjectionCache<String> registered = replica.registerNew(model -> {
            factoryRunning.countDown();
            awaitBlocked(applier); // it is now parked on the write lock, and cannot replay until we return
            return recording(deliveredToProjection);
        });

        applier.join(TimeUnit.SECONDS.toMillis(10));
        assertNotNull(registered);
        assertEquals(List.of(VersionId.of("v2")), deliveredToProjection,
                "the span that raced registration must still reach the projection");
        assertEquals("after", name(), "and the replica must have advanced normally");
    }

    /** A projection that records nothing but the versions it was advanced to. */
    private static ProjectionCache<String> recording(List<VersionId> into) {
        return new ProjectionCache<>() {
            @Override
            public String projection() {
                return "unused";
            }

            @Override
            public VersionId version() {
                return into.isEmpty() ? null : into.get(into.size() - 1);
            }

            @Override
            public void onAdvanced(VersionId head, List<AbstractOperation> span) {
                into.add(head);
            }

            @Override
            public Optional<String> verify() {
                return Optional.empty();
            }
        };
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch never opened");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Waits until {@code thread} is parked — bounded, so a thread that never parks fails loudly rather than hangs. */
    private static void awaitBlocked(Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (thread.getState() != Thread.State.BLOCKED && thread.getState() != Thread.State.WAITING) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException(thread.getName() + " never parked; it is " + thread.getState());
            }
            Thread.onSpinWait();
        }
    }

    /**
     * Version listeners fire off both locks. Asserted positively: the listener starts a reader and requires it to
     * finish, which can only happen if the write lock is already released.
     */
    @Test
    void versionListenersFireWithNoLockHeld() throws Exception {
        CountDownLatch readerFinished = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        replica.addVersionListener(head -> {
            Thread reader = new Thread(() -> {
                try {
                    assertEquals("after", name());
                } catch (Throwable t) {
                    failure.set(t);
                }
                readerFinished.countDown();
            }, "reader-during-listener");
            reader.start();
            try {
                assertTrue(readerFinished.await(5, TimeUnit.SECONDS),
                        "a reader must run while a version listener is running — listeners are off-lock");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        replica.advance(VersionId.of("v2"), rename("before", "after"));
        assertNotNull(readerFinished);
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }

    @Test
    void readProjectionGoesThroughTheSameReadLock() {
        VersionKeyedMemo<String> memo = new VersionKeyedMemo<>(model,
                p -> (String) p.element(ModelElementId.fromString("e1")).getAttribute("name"));
        replica.register(memo);

        assertEquals("before", replica.readProjection(memo));
        replica.advance(VersionId.of("v2"), rename("before", "after"));
        assertEquals("after", replica.readProjection(memo), "the memo was invalidated by the same advance");
    }

    @Test
    void statsRecordTheStallAndTheStalenessSeparately() throws Exception {
        replica.advance(base -> {
            try {
                Thread.sleep(40); // stands in for the network
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new GuardedReplica.Span(VersionId.of("v2"), rename("before", "after"));
        });

        GuardedReplica.Stats stats = replica.stats();
        assertEquals(1, stats.advances());
        assertEquals(1, stats.largestSpanOps());
        assertTrue(stats.maxFetchMicros() >= 30_000,
                "the fetch time is recorded as staleness: " + stats.maxFetchMicros() + " us");
        assertTrue(stats.maxFetchMicros() > stats.maxApplyMicros(),
                "and it is not counted as stall — a one-operation replay cannot take 40 ms");
    }
}
