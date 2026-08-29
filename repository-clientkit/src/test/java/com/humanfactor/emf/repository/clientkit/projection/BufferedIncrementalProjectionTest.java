package com.humanfactor.emf.repository.clientkit.projection;

import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Option D+F, whose distinguishing properties are all about <em>two</em> buffers rather than one: that every span
 * reaches both, that the applier does no work on the caller's thread, that spans are never coalesced, and that a
 * reader on the buffer about to be folded is waited for rather than raced.
 */
class BufferedIncrementalProjectionTest {

    private static final Duration PATIENCE = Duration.ofSeconds(10);
    private static final ModelElementId E0 = ModelElementId.fromString("e0");

    private final InMemoryProject replica = new InMemoryProject();
    private BufferedIncrementalProjection<Box> projection;

    BufferedIncrementalProjectionTest() {
        InMemoryModelElement e = new InMemoryModelElement(E0, "Entry");
        e.setAttribute("name", "v1-value");
        replica.addElement(e);
    }

    @AfterEach
    void tearDown() {
        if (projection != null) {
            projection.close();
        }
    }

    /** A mutable one-field value, so a buffer can be folded in place the way a real projection is. */
    static final class Box {
        String value;

        Box(String value) {
            this.value = value;
        }
    }

    /** One buffer: an ordinary {@link IncrementalProjection}, which is exactly what D+F holds two of. */
    static class NameBuffer extends IncrementalProjection<Box> {
        private final CountDownLatch releaseFolds;
        private final CountDownLatch foldStarted;

        NameBuffer(Project replica, CountDownLatch releaseFolds, CountDownLatch foldStarted) {
            super(replica, new Box(nameIn(replica)), VersionId.of("v1"));
            this.releaseFolds = releaseFolds;
            this.foldStarted = foldStarted;
        }

        static String nameIn(Project model) {
            return (String) model.element(E0).getAttribute("name");
        }

        @Override
        protected Box derive(Project replica) {
            return new Box(nameIn(replica));
        }

        @Override
        protected void fold(Box box, VersionId head, List<AbstractOperation> span) {
            if (foldStarted != null) {
                foldStarted.countDown();
            }
            if (releaseFolds != null) {
                try {
                    assertTrue(releaseFolds.await(PATIENCE.toMillis(), TimeUnit.MILLISECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            for (AbstractOperation op : span) {
                if (op instanceof AttributeOperation attribute) {
                    box.value = String.valueOf(attribute.newValue());
                }
            }
        }

        @Override
        protected Optional<String> difference(Box expected, Box actual) {
            return Objects.equals(expected.value, actual.value)
                    ? Optional.empty()
                    : Optional.of("expected " + expected.value + " but the buffer holds " + actual.value);
        }
    }

    private static List<AbstractOperation> rename(String from, String to) {
        return List.of(new AttributeOperation(E0, "name", from, to));
    }

    private void applyToReplica(List<AbstractOperation> span) {
        for (AbstractOperation op : span) {
            op.apply(replica);
        }
    }

    private BufferedIncrementalProjection<Box> pair() {
        return pair(null, null);
    }

    private BufferedIncrementalProjection<Box> pair(CountDownLatch releaseFolds, CountDownLatch foldStarted) {
        projection = new BufferedIncrementalProjection<>(ReadGuard.unguarded(replica),
                r -> new NameBuffer(r, releaseFolds, foldStarted), VersionId.of("v1"));
        return projection;
    }

    /**
     * {@code awaitSettled} must not report settled while a span it accepted is still unfolded.
     *
     * <p>It used to. The idle test was "queue empty and not folding", and {@code drain()} removes the span from
     * the queue before it can set the folding flag — so a check landing in that window saw an empty queue, no
     * fold in progress, and returned true with the span dequeued and unapplied. The caller then read a projection
     * missing the very span it had just supplied.
     *
     * <p>This is a loop rather than a scripted interleaving because the window contains no user code to hold open
     * — it is two instructions in another thread. Twenty thousand rounds hit it in about a third of a second on
     * the original; the assertion names the round so a regression reports how quickly it reappeared. The fix
     * counts spans from before they enter the queue until after both folds return, which no window can straddle.
     *
     * <p>The symptom this cost a reactor run to recognise: the conformance contract failed with expected and
     * actual printing <em>identically</em>, because the projection it compared was still being folded and had
     * caught up by the time the failure message was rendered.
     */
    @Test
    void awaitSettledDoesNotReportSettledWhileASpanIsStillUnfolded() throws Exception {
        BufferedIncrementalProjection<Box> p = pair();

        String previous = "v1-value";
        for (int round = 2; round <= 20_000; round++) {
            String next = "v" + round + "-value";
            List<AbstractOperation> span = rename(previous, next);
            applyToReplica(span);
            p.onAdvanced(VersionId.of("v" + round), span);

            assertTrue(p.awaitSettled(PATIENCE), "never settled at round " + round);
            assertEquals(next, p.projection().value,
                    "awaitSettled returned before the fold landed, at round " + round);
            assertEquals(0, p.stats().pending(), "settled, so nothing may still be in flight");
            previous = next;
        }
    }

    /** One advance, one swap, and the span folded into <b>both</b> buffers rather than one. */
    @Test
    void everySpanReachesBothBuffers() throws Exception {
        BufferedIncrementalProjection<Box> p = pair();

        applyToReplica(rename("v1-value", "v2-value"));
        p.onAdvanced(VersionId.of("v2"), rename("v1-value", "v2-value"));
        assertTrue(p.awaitSettled(PATIENCE));

        assertEquals("v2-value", p.read(box -> box.value));
        assertEquals(VersionId.of("v2"), p.version());
        assertEquals(1, p.stats().swaps());
        assertEquals(2, p.stats().folds(), "one span, folded into each buffer — the doubling this option pays");
    }

    /**
     * The lockstep invariant, checked where breaking it would show: after an <em>odd</em> number of spans the
     * other buffer is serving, so a buffer that had missed a span would answer wrongly here and nowhere earlier.
     */
    @Test
    void bothBuffersStayCorrectAcrossSuccessiveSwaps() throws Exception {
        BufferedIncrementalProjection<Box> p = pair();

        String previous = "v1-value";
        for (int i = 2; i <= 5; i++) {
            String next = "v" + i + "-value";
            applyToReplica(rename(previous, next));
            p.onAdvanced(VersionId.of("v" + i), rename(previous, next));
            assertTrue(p.awaitSettled(PATIENCE));
            assertEquals(next, p.read(box -> box.value),
                    "after " + (i - 1) + " swap(s) the serving buffer must still be correct");
            previous = next;
        }
        assertEquals(4, p.stats().swaps());
        assertEquals(8, p.stats().folds());
    }

    /**
     * The whole point of the option: {@code onAdvanced} runs under the follower's write lock and must do no
     * folding there. Asserted positively — the applier is held inside a fold, and a second advance still returns.
     */
    @Test
    void onAdvancedDoesNoWorkOnTheCallingThread() throws Exception {
        CountDownLatch releaseFolds = new CountDownLatch(1);
        CountDownLatch foldStarted = new CountDownLatch(1);
        BufferedIncrementalProjection<Box> p = pair(releaseFolds, foldStarted);

        applyToReplica(rename("v1-value", "v2-value"));
        p.onAdvanced(VersionId.of("v2"), rename("v1-value", "v2-value"));
        assertTrue(foldStarted.await(PATIENCE.toMillis(), TimeUnit.MILLISECONDS), "the applier must be folding");

        // The applier is blocked mid-fold. This call must still return rather than wait for it.
        applyToReplica(rename("v2-value", "v3-value"));
        p.onAdvanced(VersionId.of("v3"), rename("v2-value", "v3-value"));
        assertTrue(p.stats().pending() >= 1, "the second span was queued, not applied on this thread");

        releaseFolds.countDown();
        assertTrue(p.awaitSettled(PATIENCE));
        assertEquals("v3-value", p.read(box -> box.value));
    }

    /**
     * <b>D+F cannot coalesce</b>, and that is the ceiling. The contrast with option F is exact: ten advances there
     * fold into one derivation; here they are ten spans, applied twice each. Asserted as a count, which is the
     * form the ceiling takes before it becomes a throughput measurement.
     */
    @Test
    void spansAreNeverCoalesced() throws Exception {
        BufferedIncrementalProjection<Box> p = pair();

        String previous = "v1-value";
        for (int i = 2; i <= 11; i++) {
            String next = "v" + i + "-value";
            applyToReplica(rename(previous, next));
            p.onAdvanced(VersionId.of("v" + i), rename(previous, next));
            previous = next;
        }
        assertTrue(p.awaitSettled(PATIENCE));

        assertEquals(10, p.stats().swaps(), "ten spans, ten swaps — none folded together");
        assertEquals(20, p.stats().folds(), "and twenty folds, because each buffer sees each span");
        assertEquals(0, p.stats().pending(), "the queue drains once the commits stop");
    }

    /**
     * The hazard that makes this more than two of option D and a pointer: after the swap, the buffer a reader is
     * <em>already on</em> becomes the one about to be folded.
     *
     * <p>Asserted positively and without timing: a reader is held inside the serving buffer, an advance is made,
     * and the reader is required to observe a <b>coherent</b> value throughout — not a half-folded one — and to
     * complete. The applier waits for it; that is the trade, and it is the right way round.
     */
    @Test
    void aReaderOnTheRetiringBufferIsWaitedForRatherThanRacedWith() throws Exception {
        BufferedIncrementalProjection<Box> p = pair();

        CountDownLatch readerInside = new CountDownLatch(1);
        CountDownLatch advanceQueued = new CountDownLatch(1);
        AtomicBoolean sawCoherentValue = new AtomicBoolean();

        Thread reader = new Thread(() -> p.read(box -> {
            String first = box.value;
            readerInside.countDown();
            try {
                advanceQueued.await(PATIENCE.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            // Still inside the read. The applier may have swapped and be waiting to fold this very buffer; it
            // must not have mutated it under us.
            sawCoherentValue.set(Objects.equals(first, box.value));
            return box.value;
        }), "reader");
        reader.start();
        assertTrue(readerInside.await(PATIENCE.toMillis(), TimeUnit.MILLISECONDS));

        applyToReplica(rename("v1-value", "v2-value"));
        p.onAdvanced(VersionId.of("v2"), rename("v1-value", "v2-value"));
        advanceQueued.countDown();

        reader.join(PATIENCE.toMillis());
        assertTrue(sawCoherentValue.get(),
                "the value a reader is holding must not change under it, even once its buffer has been retired");
        assertTrue(p.awaitSettled(PATIENCE), "and the applier still finishes, having waited for the reader");
        assertEquals("v2-value", p.read(box -> box.value));
    }

    @Test
    void verifyChecksTheServingBufferAgainstTheReplica() throws Exception {
        BufferedIncrementalProjection<Box> p = pair();

        applyToReplica(rename("v1-value", "v2-value"));
        p.onAdvanced(VersionId.of("v2"), rename("v1-value", "v2-value"));
        assertTrue(p.awaitSettled(PATIENCE));

        assertTrue(p.verify().isEmpty(), "the folded buffer matches a fresh derivation");
    }

    /** Registering through the guarded replica wires it up with no window for a span to slip through. */
    @Test
    void itWorksAsAProjectionOfAGuardedReplica() throws Exception {
        GuardedReplica guarded = new GuardedReplica(replica, VersionId.of("v1"));
        BufferedIncrementalProjection<Box> p = guarded.registerNew(model ->
                new BufferedIncrementalProjection<>(guarded, r -> new NameBuffer(r, null, null),
                        guarded.version()));
        projection = p;

        guarded.advance(VersionId.of("v2"), rename("v1-value", "v2-value"));
        assertTrue(p.awaitSettled(PATIENCE));

        assertEquals("v2-value", p.read(box -> box.value));
        assertEquals(VersionId.of("v2"), p.version());
    }
}
