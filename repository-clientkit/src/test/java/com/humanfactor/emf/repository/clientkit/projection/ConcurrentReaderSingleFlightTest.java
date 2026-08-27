package com.humanfactor.emf.repository.clientkit.projection;

import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The property the two derive-on-read options share and that neither the conformance contract nor any per-option
 * test could see: <b>concurrent readers at one version must cost one derivation, not one each.</b>
 *
 * <p>The contract is single-threaded, so it cannot express this. Each option's own tests are single-threaded for
 * the same reason. It is only visible by reading options B and C against each other — which is what an audit of all
 * seven built options is for, and it is how this was found: the published page's option C card had said "needs
 * single-flight, or every reader thread that misses will rebuild simultaneously" since before any of this shipped,
 * option B was built with it, and option C was built without it. Measured before the fix, eight concurrent readers
 * caused eight derivations on C and one on B.
 *
 * <p>That matters more for C than for B because C's derivation is a <em>whole projection</em>: on the page's own
 * figures a full EMF materialization is hundreds of milliseconds and a resident model, so the unfixed version ran
 * eight of those at once and held eight models — against the 1.7× the page's memory budget accounts for.
 *
 * <p>Every reader here is held inside the deriver until all of them have arrived, so the overlap is certain rather
 * than likely. Nothing sleeps and nothing races.
 */
class ConcurrentReaderSingleFlightTest {

    private static final int READERS = 8;
    private static final ModelElementId E0 = ModelElementId.fromString("e0");

    private final InMemoryProject replica = new InMemoryProject();

    ConcurrentReaderSingleFlightTest() {
        InMemoryModelElement element = new InMemoryModelElement(E0, "Entry");
        element.setAttribute("name", "v1");
        replica.addElement(element);
    }

    /** Option C: derive on read, discard on advance. */
    @Test
    void concurrentReadersCauseOneDerivationOnTheLazyProjection() throws Exception {
        AtomicInteger derivations = new AtomicInteger();
        GuardedReplica guarded = new GuardedReplica(replica, VersionId.of("v1"));
        RebuildingProjectionCache<String> lazy = guarded.registerNew(
                model -> new RebuildingProjectionCache<>(model, blockingDeriver(derivations), VersionId.of("v1")));

        advanceToV2(guarded);
        List<String> answers = readConcurrently(guarded, lazy);

        assertEquals(1, derivations.get(), READERS + " readers at one version must cost one derivation");
        assertEquals(1, lazy.stats().derivations());
        assertEquals(READERS - 1, lazy.stats().singleFlightWaits(),
                "the other seven waited on it rather than building their own projection");
        assertTrue(answers.stream().allMatch("v2"::equals), "and every one of them got the right answer");
    }

    /** Option B: the same mechanism over a query result rather than a whole projection. */
    @Test
    void concurrentReadersCauseOneEvaluationOnTheMemo() throws Exception {
        AtomicInteger evaluations = new AtomicInteger();
        GuardedReplica guarded = new GuardedReplica(replica, VersionId.of("v1"));
        VersionKeyedMemo<String> memo =
                guarded.registerNew(model -> new VersionKeyedMemo<>(model, blockingDeriver(evaluations)));

        advanceToV2(guarded);
        List<String> answers = readConcurrently(guarded, memo);

        assertEquals(1, evaluations.get(), READERS + " readers at one version must cost one evaluation");
        assertEquals(1, memo.stats().recomputes());
        assertEquals(READERS - 1, memo.stats().singleFlightWaits());
        assertTrue(answers.stream().allMatch("v2"::equals));
    }

    /**
     * Holds every reader inside the derivation until all of them have entered, so a single-flight failure shows as
     * a count rather than as a timing-dependent maybe.
     */
    private Function<Project, String> blockingDeriver(AtomicInteger count) {
        CountDownLatch allInside = new CountDownLatch(READERS);
        return model -> {
            count.incrementAndGet();
            allInside.countDown();
            try {
                // A correct implementation lets exactly one reader in, so this wait times out and costs the test
                // that second. A broken one lets all eight in and the latch opens at once. Either way the
                // assertion is on the count, never on the duration.
                allInside.await(1, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return (String) model.element(E0).getAttribute("name");
        };
    }

    private void advanceToV2(GuardedReplica guarded) {
        guarded.advance(VersionId.of("v2"), List.of(new AttributeOperation(E0, "name", "v1", "v2")));
    }

    private List<String> readConcurrently(GuardedReplica guarded, ProjectionCache<String> projection)
            throws InterruptedException {
        List<String> answers = java.util.Collections.synchronizedList(new ArrayList<>());
        List<Thread> readers = new ArrayList<>();
        for (int i = 0; i < READERS; i++) {
            Thread reader = new Thread(() -> answers.add(guarded.readProjection(projection)), "reader-" + i);
            readers.add(reader);
            reader.start();
        }
        for (Thread reader : readers) {
            reader.join(TimeUnit.SECONDS.toMillis(30));
        }
        assertEquals(READERS, answers.size(), "every reader must have completed");
        return answers;
    }
}
