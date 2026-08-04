package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Near-real-time synchronization for one {@link ProjectSpace} (spec §7.2): a background poller that
 * repeatedly runs {@link SynchronizationController#update()} on a fixed cadence, so a client's local
 * model tracks the server without the caller having to drive {@code update()} by hand. Each poll's
 * outcome is delivered to an {@code onUpdate} listener, so an application can react (repaint an editor,
 * flash a "synced" indicator) the moment a peer's commit lands.
 *
 * <p>This stays transport- and metamodel-agnostic (it lives beside the rest of the EMF-free client
 * SDK): it knows only the controller. The one hook it exposes is {@link UpdateGuard} — the poller runs
 * the update <em>through</em> the guard, so a client whose local model is observed by a change recorder
 * (e.g. the EMF {@code NotificationChangeRecorder}) can suspend recording while the incoming remote
 * operations are applied, and thereby not echo them back as fresh local edits. Clients that record
 * through an explicit API instead need no guard and pass {@link UpdateGuard#DIRECT}.
 *
 * <p>Polling runs on a single daemon thread, so all model mutation happens on that one thread; a caller
 * that also reads the model should do so after {@link #close()} returns (which drains the in-flight
 * poll and joins the thread, establishing a happens-before edge) or from the {@code onUpdate} callback,
 * which runs on the poller thread.
 */
public final class RealtimeSynchronizer implements AutoCloseable {

    /**
     * Wraps the application of one poll's update. The poller calls {@link #aroundUpdate(Runnable)} with
     * the actual {@code update()} invocation; an implementation typically suspends a change recorder,
     * runs the update, and resumes — so applying remote changes does not re-record them as local edits.
     */
    @FunctionalInterface
    public interface UpdateGuard {
        void aroundUpdate(Runnable update);

        /** No-op guard: run the update directly (for clients with no notification-driven recorder). */
        UpdateGuard DIRECT = Runnable::run;
    }

    private final SynchronizationController controller;
    private final long intervalMillis;
    private final UpdateGuard guard;
    private final Consumer<UpdateResult> onUpdate;
    private final ScheduledExecutorService scheduler;

    public RealtimeSynchronizer(SynchronizationController controller, Duration interval,
                                UpdateGuard guard, Consumer<UpdateResult> onUpdate) {
        this.controller = controller;
        this.intervalMillis = Math.max(1, interval.toMillis());
        this.guard = guard;
        this.onUpdate = onUpdate;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "vellum-sync-" + controller.clientId());
            thread.setDaemon(true);
            return thread;
        });
    }

    /** Begins polling (first poll immediately, then every {@code interval}). */
    public RealtimeSynchronizer start() {
        scheduler.scheduleWithFixedDelay(this::poll, 0, intervalMillis, TimeUnit.MILLISECONDS);
        return this;
    }

    private void poll() {
        try {
            UpdateResult[] result = new UpdateResult[1];
            guard.aroundUpdate(() -> result[0] = controller.update());
            onUpdate.accept(result[0]);
        } catch (RuntimeException transientFailure) {
            // A transient failure (network blip, momentary conflict) must not kill the poll loop;
            // the next tick retries. Terminal problems surface through the caller's own commit path.
        }
    }

    /** Stops polling and waits for any in-flight poll to finish, so a subsequent read sees its writes. */
    @Override
    public void close() {
        scheduler.shutdown();
        try {
            if (!scheduler.awaitTermination(5, TimeUnit.SECONDS)) {
                scheduler.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            scheduler.shutdownNow();
        }
    }
}
