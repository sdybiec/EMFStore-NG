package com.humanfactor.emf.repository.clientkit.testkit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import com.humanfactor.emf.repository.clientkit.realtime.RemoteCommitNotifier;
import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.version.VersionId;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The behavioural contract every {@link RemoteCommitNotifier} must satisfy.
 *
 * <h2>Why this exists</h2>
 * The seam's javadoc makes one guarantee beyond delivery — "closing the returned handle stops delivery" — and the
 * only test that asserted it asserted it against a fake. {@code AutoUpdaterTest.closeStopsFurtherUpdates} uses that
 * test's own in-test notifier, so it pins {@code AutoUpdater}'s behaviour and says nothing about either shipped
 * binding. Both bindings implement the guarantee differently and neither was checked:
 * {@code NotificationTransportCommitNotifier} soft-unsubscribes behind an {@code AtomicBoolean}, because the SDK
 * transport has no unsubscribe at all, while {@code SseCommitNotifier} hands back whatever the HTTP client's
 * subscription returns. The integration tests that reach them close the handle in try-with-resources and then
 * assert nothing.
 *
 * <h2>How a negative is made safe to assert</h2>
 * Every "nothing arrived" case here is ordered behind a positive one: a second watch stays open and its delivery is
 * what proves the event was actually published. Waiting a fixed period and concluding silence would pass equally
 * well when the event simply had not arrived yet — a §2.3 pass, and a flaky one, since one binding is synchronous
 * in-process and the other is an HTTP stream. Asserting a closed watch saw nothing <em>at the moment an open watch
 * saw something</em> is an ordering, not a timing guess.
 */
public abstract class RemoteCommitNotifierContract {

    /** How long a case waits for an open watch to see an expected delivery before failing. */
    protected Duration timeout() {
        return Duration.ofSeconds(10);
    }

    /** A notifier for this binding. May return the same instance on every call. */
    protected abstract RemoteCommitNotifier notifier();

    /**
     * Advance {@code projectId} by one version through whatever this binding listens to — a real commit for a
     * transport that carries the server's events, a publish for one that is the bus. Returns the new version, which
     * is what the delivered event must name.
     */
    protected abstract VersionId commitTo(String projectId);

    /** A project this binding can commit to. */
    protected String projectId() {
        return "P";
    }

    /** A second, different project this binding can commit to. */
    protected String otherProjectId() {
        return "Q";
    }

    private final List<Watch> opened = new ArrayList<>();

    @AfterEach
    void closeEveryWatchThisCaseOpened() {
        for (Watch watch : opened) {
            try {
                watch.close();
            } catch (RuntimeException alreadyGone) {
                // A case that closed its own watch is not a failure of cleanup.
            }
        }
        opened.clear();
    }

    /** A live watch and everything it has been handed. */
    protected final class Watch implements AutoCloseable {

        private final List<VersionEvent> received = new CopyOnWriteArrayList<>();
        private final AutoCloseable handle;

        private Watch(String projectId) {
            this.handle = notifier().watch(projectId, received::add);
        }

        int count() {
            return received.size();
        }

        VersionEvent first() {
            return received.get(0);
        }

        @Override
        public void close() {
            try {
                handle.close();
            } catch (Exception e) {
                throw new IllegalStateException("closing a watch handle threw", e);
            }
        }
    }

    /** Opens a watch on {@code projectId}, registered for cleanup. */
    protected Watch watch(String projectId) {
        Watch watch = new Watch(projectId);
        opened.add(watch);
        return watch;
    }

    private void await(String what, Supplier<Boolean> condition) {
        Instant deadline = Instant.now().plus(timeout());
        while (Instant.now().isBefore(deadline)) {
            if (Boolean.TRUE.equals(condition.get())) {
                return;
            }
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail("interrupted while waiting for " + what);
            }
        }
        fail("timed out after " + timeout() + " waiting for " + what);
    }

    // ---- delivery ----------------------------------------------------------------------------------------------

    @Test
    void aCommitOnTheWatchedProjectIsDelivered() {
        Watch watch = watch(projectId());

        VersionId committed = commitTo(projectId());

        await("the watch to receive the commit", () -> watch.count() >= 1);
        assertEquals(projectId(), watch.first().projectId(), "the event names the project that advanced");
        assertEquals(committed, watch.first().version(), "the event names the version the project advanced to");
    }

    @Test
    void twoWatchesOnOneProjectBothReceive() {
        Watch first = watch(projectId());
        Watch second = watch(projectId());

        commitTo(projectId());

        await("both watches to receive the commit", () -> first.count() >= 1 && second.count() >= 1);
    }

    /**
     * A commit on another project is not delivered — ordered behind the other project's own watch, so the silence
     * is observed at a moment the event demonstrably existed.
     */
    @Test
    void aCommitOnAnotherProjectIsNotDelivered() {
        Watch here = watch(projectId());
        Watch elsewhere = watch(otherProjectId());

        commitTo(otherProjectId());

        await("the other project's watch to receive its commit", () -> elsewhere.count() >= 1);
        assertEquals(0, here.count(), "a watch on " + projectId() + " was handed " + otherProjectId() + "'s commit");
    }

    // ---- closing -----------------------------------------------------------------------------------------------

    /**
     * The seam's stated guarantee. The witness is the whole method: it stays open across the same two commits, so
     * "the closed watch is still at one" is asserted at a point where the second event has provably been delivered
     * to somebody.
     */
    @Test
    void closingTheHandleStopsDelivery() {
        Watch closed = watch(projectId());
        Watch witness = watch(projectId());

        commitTo(projectId());
        await("both watches to receive the first commit", () -> closed.count() >= 1 && witness.count() >= 1);

        closed.close();
        commitTo(projectId());

        await("the witness to receive the second commit", () -> witness.count() >= 2);
        assertEquals(1, closed.count(),
                "delivery continued after close(); the handle stopped nothing. Closing one watch must also leave "
                        + "every other watch on the project working, which the witness shows it did");
    }

    @Test
    void closingIsIdempotent() {
        Watch watch = watch(projectId());
        watch.close();

        assertDoesNotThrow(watch::close, "a second close must be a no-op, not an error");
    }
}
