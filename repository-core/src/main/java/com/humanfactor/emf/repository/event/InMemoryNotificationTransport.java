package com.humanfactor.emf.repository.event;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * In-process {@link NotificationTransport} (best-effort, at-most-once). A subscriber whose listener throws does not
 * affect other subscribers.
 *
 * <h2>Dispatch is off the caller's thread, and that is the whole point</h2>
 *
 * <p>{@code RepositoryService.commit} publishes from <b>inside</b>
 * {@code commitCoordinator.inCriticalSection(projectId, …)} — the per-project serialized region that
 * {@code docs/capacity.md} identifies as the one thing Vellum cannot scale. This class used to fan out
 * <em>synchronously</em> there, so every connected follower's queue offer, and any listener that blocked or ran
 * long, was charged to commit latency on the hot project. The design note's rule has always been "{@code publish}
 * must be async, fire-and-forget, off the {@code commit_latch}-serialized critical section (a slow subscriber must
 * not add commit latency)"; this is that rule.
 *
 * <p>What remains on the committing thread is one bounded-queue offer. Fan-out happens on a single daemon thread,
 * so events are delivered in publication order — not required by the contract (a client that sees vM then an older
 * vN just pulls head, which is idempotent) but free here, and cheaper to reason about.
 *
 * <h2>Bounded, because "async" without a bound is just a slower leak</h2>
 *
 * <p>The dispatch queue holds {@value #CAPACITY} pending fan-outs and <b>discards the oldest</b> when it is full.
 * That is safe for exactly the reason the whole channel is: an event is a pointer, and a dropped pointer is
 * staleness the client's next pull repairs — never a wrong answer. Discarding the oldest rather than refusing the
 * newest is the right way round for a payload whose latest value supersedes its earlier ones. {@link #dropped()}
 * counts it; a non-zero value means subscribers cannot keep up with the commit rate on this node.
 *
 * <h2>Tests want determinism, so they can have the old behaviour</h2>
 *
 * <p>{@link #direct()} dispatches on the calling thread, which is what a single-threaded tool or a test that
 * publishes and then asserts immediately wants. Everything else should use {@link #awaitDelivered} rather than the
 * direct mode, so the asynchronous path is the one under test.
 */
public final class InMemoryNotificationTransport implements NotificationTransport, AutoCloseable {

    /** Pending fan-outs held before the oldest is discarded. Generous: an entry is a pointer and a lambda. */
    public static final int CAPACITY = 1024;

    private final Map<String, List<Consumer<VersionEvent>>> listeners = new ConcurrentHashMap<>();
    private final Executor dispatcher;
    private final ThreadPoolExecutor owned; // null when the dispatcher was supplied, so close() leaves it alone

    private final AtomicLong published = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();

    /** Fans out on a single daemon thread, off the publishing (committing) thread. */
    public InMemoryNotificationTransport() {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(CAPACITY),
                runnable -> {
                    Thread thread = new Thread(runnable, "vellum-version-events");
                    thread.setDaemon(true); // a forgotten close must not hold the JVM open
                    return thread;
                },
                discardOldest());
        this.owned = pool;
        this.dispatcher = pool;
    }

    private InMemoryNotificationTransport(Executor dispatcher) {
        this.owned = null;
        this.dispatcher = dispatcher;
    }

    /**
     * Dispatches on the calling thread — the pre-async behaviour, kept for single-threaded tools and for tests that
     * publish and then assert without a wait. <b>Not for a server:</b> it puts subscriber fan-out back inside the
     * commit critical section, which is what this class exists to avoid.
     */
    public static InMemoryNotificationTransport direct() {
        return new InMemoryNotificationTransport(Runnable::run);
    }

    /** Dispatches on {@code dispatcher}, which the caller owns and {@link #close()} leaves running. */
    public static InMemoryNotificationTransport on(Executor dispatcher) {
        return new InMemoryNotificationTransport(java.util.Objects.requireNonNull(dispatcher, "dispatcher"));
    }

    @Override
    public void subscribe(String projectId, Consumer<VersionEvent> listener) {
        listeners.computeIfAbsent(projectId, k -> new CopyOnWriteArrayList<>()).add(listener);
    }

    /**
     * Hands the event to the dispatcher and returns. The caller — the committing thread — pays one queue offer and
     * nothing else; no subscriber runs here.
     */
    @Override
    public void publish(VersionEvent event) {
        published.incrementAndGet();
        try {
            dispatcher.execute(() -> fanOut(event));
        } catch (RejectedExecutionException closed) {
            dropped.incrementAndGet(); // shutting down: a lost hint is staleness, and the next pull repairs it
        }
    }

    private void fanOut(VersionEvent event) {
        List<Consumer<VersionEvent>> subscribers = listeners.get(event.projectId());
        if (subscribers == null) {
            return;
        }
        for (Consumer<VersionEvent> listener : subscribers) {
            try {
                listener.accept(event);
            } catch (RuntimeException ignored) {
                // best-effort: a failing subscriber must not break delivery to others
            }
        }
    }

    /**
     * Waits, bounded, until everything published before this call has been fanned out — so a test can assert on
     * delivery without sleeping and without giving up the asynchronous path it means to exercise.
     *
     * <p>Works by queueing behind the pending fan-outs on the single dispatch thread: when this task runs, every
     * task submitted before it has finished.
     *
     * @return {@code false} if the queue had not drained when {@code timeout} expired
     */
    public boolean awaitDelivered(Duration timeout) throws InterruptedException {
        CountDownLatch drained = new CountDownLatch(1);
        try {
            dispatcher.execute(drained::countDown);
        } catch (RejectedExecutionException closed) {
            return true; // nothing more will ever be delivered, so there is nothing to wait for
        }
        return drained.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Events handed to {@link #publish}. */
    public long published() {
        return published.get();
    }

    /**
     * Fan-outs discarded because the dispatch queue was full (or the transport was closing). <b>Alarm on this.</b>
     * Non-zero means subscribers are slower than this node's commit rate; the clients stay correct — their next
     * pull reconciles — but they are learning about commits from the reconcile timer rather than from the push.
     */
    public long dropped() {
        return dropped.get();
    }

    /** Stops the dispatch thread if this transport created it; leaves a supplied executor alone. */
    @Override
    public void close() {
        if (owned != null) {
            owned.shutdownNow();
        }
    }

    /** {@link ThreadPoolExecutor.DiscardOldestPolicy}, but counted — an invisible drop is the failure to avoid. */
    private RejectedExecutionHandler discardOldest() {
        return (runnable, pool) -> {
            if (pool.isShutdown()) {
                dropped.incrementAndGet();
                return;
            }
            if (pool.getQueue().poll() != null) {
                dropped.incrementAndGet();
            }
            pool.execute(runnable);
        };
    }
}
