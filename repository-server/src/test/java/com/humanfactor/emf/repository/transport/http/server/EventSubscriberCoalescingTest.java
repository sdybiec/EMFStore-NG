package com.humanfactor.emf.repository.transport.http.server;

import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The per-connection queue behind {@code GET /projects/{id}/events}, which
 * {@code realtime-pubsub-notifications.md} has specified since before the endpoint existed: <em>"per-connection
 * bounded queues with drop-oldest-and-coalesce on overflow; safe because pull reconciles."</em> It shipped
 * unbounded, so a wedged client accumulated one entry per commit indefinitely — the presence channel honoured the
 * same rule and this one did not, which is visible only by reading the two design notes against each other.
 *
 * <p><b>Driven directly rather than over a socket, and deliberately.</b> Coalescing only happens in the window
 * between a head arriving and the stream writing it, and over a real connection that window is whatever the OS
 * scheduler and the socket buffers make it — so an end-to-end test of it would assert a race. Here the window is
 * "between these two statements", the counts are exact, and the end-to-end tests
 * ({@code VersionEventRevocationTest}) keep pinning that the stream still delivers.
 */
class EventSubscriberCoalescingTest {

    private final RepositoryHttpServer.EventSubscriber subscriber =
            new RepositoryHttpServer.EventSubscriber("bob");

    private static VersionEvent head(String branch, String version) {
        return new VersionEvent("P", branch, new VersionId(version));
    }

    /**
     * The property that makes coalescing lossless here, and the reason this is better than the plain drop-oldest
     * the rule asks for: a version event is a pointer, so a newer head <em>supersedes</em> an older one rather than
     * queueing behind it. Ten commits landing between writes cost one frame, and the reader learns everything —
     * one {@code update} from v-whatever pulls all ten deltas.
     */
    @Test
    void tenHeadsOnOneBranchCollapseToTheNewest() throws Exception {
        for (int i = 1; i <= 10; i++) {
            subscriber.offer(head("main", "v" + i));
        }

        assertEquals(1, subscriber.depth(), "ten commits, one frame to write");
        assertEquals(9, subscriber.coalesced(), "and nine superseded, not dropped — the reader loses nothing");
        assertEquals(0, subscriber.dropped());

        VersionEvent next = subscriber.poll(0);
        assertEquals("v10", next.version().value(), "the newest head is what gets written");
        assertNull(subscriber.poll(0), "and there is nothing behind it");
    }

    /** Different branches must not supersede each other — the case a naive drop-oldest queue gets wrong. */
    @Test
    void headsOnDifferentBranchesAreAllKept() throws Exception {
        subscriber.offer(head("main", "v1"));
        subscriber.offer(head("release", "r1"));
        subscriber.offer(head("main", "v2"));

        assertEquals(2, subscriber.depth(), "two branches, two frames");
        assertEquals(1, subscriber.coalesced(), "only the second head on main superseded anything");

        assertEquals("v2", subscriber.poll(0).version().value(), "main, coalesced to its newest");
        assertEquals("r1", subscriber.poll(0).version().value(), "release, untouched by main's traffic");
    }

    /** The backstop. Reaching it needs traffic on more branches than any real project has, and it is the one path
     *  that genuinely discards — which is staleness the reconcile poll repairs, never a wrong answer. */
    @Test
    void theBoundIsEnforcedOnceCoalescingCannotAbsorbAnyMore() {
        int capacity = RepositoryHttpServer.EventSubscriber.CAPACITY;
        for (int i = 0; i <= capacity; i++) {
            subscriber.offer(head("branch-" + i, "v1")); // every one a distinct branch: nothing to coalesce
        }

        assertEquals(capacity, subscriber.depth(), "the queue is bounded, which it was not before");
        assertEquals(1, subscriber.dropped(), "and the oldest branch is what gave way");
        assertEquals(0, subscriber.coalesced());
    }

    /** An idle stream must still wake for its heartbeat rather than block until something is published. */
    @Test
    void anIdleSubscriberTimesOutRatherThanBlocking() throws Exception {
        long before = System.nanoTime();
        assertNull(subscriber.poll(50), "nothing published, so the poll returns null for the heartbeat");
        assertTrue(System.nanoTime() - before >= TimeUnit.MILLISECONDS.toNanos(40), "and it waited to do so");
    }

    /** A parked stream is woken by a publish, without the sentinel event the queue-based version needed. */
    @Test
    void aParkedSubscriberIsWokenByAPublish() throws Exception {
        CountDownLatch parked = new CountDownLatch(1);
        AtomicReference<VersionEvent> got = new AtomicReference<>();
        Thread reader = new Thread(() -> {
            parked.countDown();
            try {
                got.set(subscriber.poll(TimeUnit.SECONDS.toMillis(10)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "reader");
        reader.start();
        assertTrue(parked.await(10, TimeUnit.SECONDS));

        subscriber.offer(head("main", "v1"));
        reader.join(TimeUnit.SECONDS.toMillis(10));

        assertEquals("v1", got.get().version().value());
    }

    /** And by a revocation, which is how the drop reaches a stream that is waiting on its heartbeat. */
    @Test
    void aParkedSubscriberIsWokenByARevocation() throws Exception {
        CountDownLatch parked = new CountDownLatch(1);
        AtomicReference<VersionEvent> got = new AtomicReference<>(head("sentinel", "unset"));
        Thread reader = new Thread(() -> {
            parked.countDown();
            try {
                got.set(subscriber.poll(TimeUnit.SECONDS.toMillis(10)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "reader");
        reader.start();
        assertTrue(parked.await(10, TimeUnit.SECONDS));

        subscriber.revoke();
        reader.join(TimeUnit.SECONDS.toMillis(10));

        assertNull(got.get(), "the poll returns nothing, and the caller reads the revoked flag");
        assertTrue(subscriber.revoked);
    }
}
