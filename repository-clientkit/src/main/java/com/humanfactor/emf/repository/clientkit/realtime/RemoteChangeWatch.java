package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * A callback/await surface over remote commits (golden-paths design note §Option 4): it wraps an {@link AutoUpdater}
 * so a caller writes {@code watch.onRemoteChange(ev -> …)} or {@code watch.awaitRemoteChange(timeout)} instead of
 * hand-rolling a {@link java.util.concurrent.CountDownLatch}. Removes the raw-latch idiom (source 5) from live-editing
 * code and tests.
 *
 * <p>{@link #awaitRemoteChange(Duration)} blocks until the <em>next unconsumed</em> applied remote change, so it is
 * race-free against the change arriving before the call: a commit that lands between {@link #start()} and the await
 * still satisfies it (the change is counted, not missed — unlike a latch created too late). Each successful await
 * consumes one change, so a loop of awaits sees successive remote commits in turn. Only <em>applied</em> changes
 * count; a deferred or conflicting auto-update fires the {@link #onRemoteChange callbacks} but does not satisfy an
 * await (inspect the event to react to those).
 */
public final class RemoteChangeWatch implements AutoCloseable {

    private final AutoUpdater updater;
    private final CopyOnWriteArrayList<Consumer<AutoUpdateEvent>> listeners = new CopyOnWriteArrayList<>();

    private final Object lock = new Object();
    private long applied;   // count of applied remote changes seen
    private long consumed;  // count already returned from awaitRemoteChange
    private AutoUpdateEvent last;

    /** Wrap an existing {@link AutoUpdater} (already configured, not yet started). */
    public RemoteChangeWatch(AutoUpdater updater) {
        this.updater = updater;
        updater.addListener(this::onEvent);
    }

    /** Build the {@link AutoUpdater} from its pieces and wrap it — the common one-liner. */
    public RemoteChangeWatch(String projectId, String branch, SyncGateway gateway, RemoteCommitNotifier notifier) {
        this(new AutoUpdater(projectId, branch, gateway, notifier));
    }

    private void onEvent(AutoUpdateEvent event) {
        for (Consumer<AutoUpdateEvent> listener : listeners) {
            listener.accept(event);
        }
        if (event.wasApplied()) {
            synchronized (lock) {
                applied++;
                last = event;
                lock.notifyAll();
            }
        }
    }

    /** Subscribe and begin listening for remote commits. Returns this for chaining. */
    public RemoteChangeWatch start() {
        updater.start();
        return this;
    }

    /** Register a callback fired on every auto-update event (applied, deferred, or conflicting). */
    public void onRemoteChange(Consumer<AutoUpdateEvent> listener) {
        listeners.add(listener);
    }

    /**
     * Block until the next unconsumed remote change is applied, or {@code timeout} elapses. Returns the applied
     * event, or {@link Optional#empty()} on timeout. Race-free: a change that arrived since {@link #start()} but has
     * not yet been consumed by a prior await returns immediately.
     */
    public Optional<AutoUpdateEvent> awaitRemoteChange(Duration timeout) throws InterruptedException {
        long deadlineNanos = System.nanoTime() + timeout.toNanos();
        synchronized (lock) {
            while (applied <= consumed) {
                long remaining = deadlineNanos - System.nanoTime();
                if (remaining <= 0) {
                    return Optional.empty();
                }
                lock.wait(remaining / 1_000_000L, (int) (remaining % 1_000_000L));
            }
            consumed++;
            return Optional.of(last);
        }
    }

    /** The wrapped updater — the SPI seam (admission wiring, deferred-update inspection, manual retry). */
    public AutoUpdater updater() {
        return updater;
    }

    @Override
    public void close() {
        updater.close();
    }
}
