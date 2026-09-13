package com.humanfactor.emf.repository.clientkit.diag;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The trace recorder, recorded into from more than one thread.
 *
 * <p>It never had to be. Every {@code traced} call came from a command handler on the SWT display thread, so an
 * unsynchronized {@code ArrayDeque} was correct by accident of its callers — and the class javadoc said "SWT-free
 * and headless-testable", which is a claim about toolkits and reads like a claim about threads.
 *
 * <p>Moving Commit's server call off the display thread — which is what stops the workbench freezing — makes a
 * background {@code append} concurrent with the Sync Trace view's {@code entries()} on the display thread. So the
 * requirement arrived with a change somewhere else entirely, which is the usual way a thread-safety assumption is
 * discovered.
 *
 * <p><b>On flakiness.</b> With the buffer guarded these assertions are deterministic: a correct recorder passes
 * every run, not most of them. Without the guard the writers and the reader tear an {@code ArrayDeque} mid-resize
 * and the test fails loudly — verified by injection, not assumed.
 */
class RecorderIsSafeOffOneThreadTest {

    // Sized by measurement, not by taste. At 4x500 an unguarded buffer survived one run in three, which is a
    // detector that reports "fine" about a defect more often than a coin. At 6x4000 it does not.
    private static final int WRITERS = 6;
    private static final int PER_WRITER = 4000;

    @Test
    void concurrentTracingAndReadingDoNotTearTheBuffer() throws Exception {
        DiagnosticsRecorder recorder = new DiagnosticsRecorder(WRITERS * PER_WRITER + 1, () -> 0L);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(WRITERS);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        for (int w = 0; w < WRITERS; w++) {
            final int writer = w;
            Thread thread = new Thread(() -> {
                try {
                    go.await();
                    for (int i = 0; i < PER_WRITER; i++) {
                        recorder.around("op-" + writer, "p", () -> "ok", s -> s);
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                } finally {
                    done.countDown();
                }
            }, "tracer-" + w);
            thread.setDaemon(true);
            thread.start();
        }

        // The reader, standing in for the Sync Trace view refreshing on the display thread while work is recorded.
        Thread reader = new Thread(() -> {
            try {
                go.await();
                while (done.getCount() > 0) {
                    List<TraceEntry> seen = recorder.entries();
                    for (TraceEntry entry : seen) {
                        assertTrue(entry.op().startsWith("op-"), "a torn read produced a nonsense entry");
                    }
                }
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            }
        }, "trace-reader");
        reader.setDaemon(true);
        reader.start();

        go.countDown();
        assertTrue(done.await(30, TimeUnit.SECONDS), "the tracing threads finished");
        reader.join(TimeUnit.SECONDS.toMillis(30));

        assertNull(failure.get(), () -> "a thread failed: " + failure.get());
        assertEquals(WRITERS * PER_WRITER, recorder.entries().size(),
                "every recorded call is in the buffer — a lost append is a dropped trace row nobody would notice");
    }

    /**
     * The recorder must not serialize the operations it observes.
     *
     * <p>A lock held across {@code action.get()} would turn a diagnostic into a global mutex on every traced
     * server call, so two concurrent commits would take twice as long <em>because</em> somebody opened the Sync
     * Trace view. The guard belongs around the buffer and nowhere else, and this is the assertion that says so:
     * two traced actions are inside the recorder at the same moment.
     */
    @Test
    void tracingTwoActionsAtOnceDoesNotSerializeThem() throws Exception {
        DiagnosticsRecorder recorder = new DiagnosticsRecorder(16, () -> 0L);
        CountDownLatch bothInside = new CountDownLatch(2);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        Runnable traced = () -> {
            try {
                recorder.around("op", "p", () -> {
                    bothInside.countDown();
                    try {
                        // Returns only once the other action is also inside; a recorder that serialized them
                        // would deadlock here and the await below would time out.
                        assertTrue(bothInside.await(10, TimeUnit.SECONDS), "both actions were inside at once");
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(interrupted);
                    }
                    return "ok";
                }, s -> s);
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            }
        };

        Thread a = new Thread(traced, "traced-a");
        Thread b = new Thread(traced, "traced-b");
        a.setDaemon(true);
        b.setDaemon(true);
        a.start();
        b.start();
        a.join(TimeUnit.SECONDS.toMillis(20));
        b.join(TimeUnit.SECONDS.toMillis(20));

        assertNull(failure.get(), () -> "a thread failed: " + failure.get());
        assertEquals(2, recorder.entries().size());
    }
}
