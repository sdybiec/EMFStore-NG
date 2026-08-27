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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What option F does that the shared contract cannot express, because the contract measures a settled cache and
 * F's whole value is what it does <em>before</em> it settles.
 *
 * <p>Every assertion here is a count or a bounded wait. Nothing sleeps for a duration and nothing asserts that
 * something did <em>not</em> happen within a window, which is the flaky shape.
 */
class BufferedProjectionTest {

    private static final Duration PATIENCE = Duration.ofSeconds(10);
    private static final ModelElementId E0 = ModelElementId.fromString("e0");

    private final InMemoryProject replica = new InMemoryProject();
    private BufferedProjection<String> projection;

    BufferedProjectionTest() {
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

    /** The derived value: just the one attribute, so a test can name what it expects. */
    private static final Function<Project, String> NAME =
            model -> (String) model.element(E0).getAttribute("name");

    private ReadGuard unguarded() {
        return new ReadGuard() {
            @Override
            public <R> R read(Function<Project, R> query) {
                return query.apply(replica);
            }
        };
    }

    private static List<AbstractOperation> rename(String from, String to) {
        return List.of(new AttributeOperation(E0, "name", from, to));
    }

    private void applyToReplica(List<AbstractOperation> span) {
        for (AbstractOperation op : span) {
            op.apply(replica);
        }
    }

    private BufferedProjection<String> buffered(Duration staleness) {
        projection = new BufferedProjection<>(unguarded(), NAME, staleness, VersionId.of("v1"));
        return projection;
    }

    @Test
    void itAnswersImmediatelyFromTheVersionItWasBuiltAt() {
        BufferedProjection<String> p = buffered(Duration.ofMillis(50));
        assertEquals("v1-value", p.projection());
        assertEquals(VersionId.of("v1"), p.version());
    }

    /**
     * The property the whole option exists for, and the one the contract deliberately does not assert: an advance
     * does <b>not</b> change what readers see. This is a positive assertion about the old value still being served,
     * not a negative one about the new value being absent within some window — the advance has already returned, so
     * there is no race.
     */
    @Test
    void anAdvanceDoesNotChangeWhatReadersSee() {
        BufferedProjection<String> p = buffered(Duration.ofMinutes(10)); // long enough that nothing fires

        applyToReplica(rename("v1-value", "v2-value"));
        p.onAdvanced(VersionId.of("v2"), rename("v1-value", "v2-value"));

        assertEquals("v1-value", p.projection(), "readers keep the finished value while the next one is pending");
        assertEquals(VersionId.of("v1"), p.version(), "and the stamp says which version that is");
        assertNotEquals(p.version(), VersionId.of("v2"), "the replica is ahead of the projection, visibly");
    }

    @Test
    void theRefreshPublishesTheNewValueAndTheStampMovesWithIt() throws Exception {
        BufferedProjection<String> p = buffered(Duration.ZERO);

        applyToReplica(rename("v1-value", "v2-value"));
        p.onAdvanced(VersionId.of("v2"), rename("v1-value", "v2-value"));
        assertTrue(p.awaitSettled(PATIENCE), "the refresh must complete");

        assertEquals("v2-value", p.projection());
        assertEquals(VersionId.of("v2"), p.version());
        assertEquals(1, p.stats().refreshes(), "exactly one derivation for one advance");
    }

    /**
     * The staleness bound's reason for existing: <b>ten commits in a burst cost one derivation.</b> Asserted as a
     * count rather than a duration — the window is long enough that all ten land inside it, and the assertion is
     * that nine of them coalesced, which is exact.
     */
    @Test
    void advancesInsideTheWindowFoldIntoOneRebuild() {
        BufferedProjection<String> p = buffered(Duration.ofMinutes(10));

        String previous = "v1-value";
        for (int i = 2; i <= 11; i++) {
            String next = "v" + i + "-value";
            applyToReplica(rename(previous, next));
            p.onAdvanced(VersionId.of("v" + i), rename(previous, next));
            previous = next;
        }

        assertEquals(9, p.stats().coalesced(),
                "the first advance armed the rebuild; the other nine folded into it and cost nothing");
        assertEquals(0, p.stats().refreshes(), "and none of them derived anything on the applier's thread");
    }

    /**
     * A derivation that finishes to find the replica has moved again must go round once more rather than sit on a
     * value it already knows is behind. Without this, a commit landing during a rebuild would be invisible until
     * some later commit happened to arm another one.
     */
    @Test
    void aRefreshThatFinishesBehindArmsItselfAgain() throws Exception {
        AtomicInteger derivations = new AtomicInteger();
        CountDownLatch firstDerivationStarted = new CountDownLatch(1);
        CountDownLatch replicaMovedAgain = new CountDownLatch(1);

        // The deriver blocks the first *refresh* long enough for another advance to land behind it.
        Function<Project, String> slowOnce = model -> {
            if (derivations.incrementAndGet() == 2) { // 1 is the constructor's synchronous build
                firstDerivationStarted.countDown();
                try {
                    replicaMovedAgain.await(PATIENCE.toMillis(), TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return NAME.apply(model);
        };
        projection = new BufferedProjection<>(unguarded(), slowOnce, Duration.ZERO, VersionId.of("v1"));

        applyToReplica(rename("v1-value", "v2-value"));
        projection.onAdvanced(VersionId.of("v2"), rename("v1-value", "v2-value"));
        assertTrue(firstDerivationStarted.await(PATIENCE.toMillis(), TimeUnit.MILLISECONDS),
                "the refresh must have started");

        // v3 lands while the v2 derivation is still running, so nothing is armed to pick it up afterwards.
        applyToReplica(rename("v2-value", "v3-value"));
        projection.onAdvanced(VersionId.of("v3"), rename("v2-value", "v3-value"));
        replicaMovedAgain.countDown();

        assertTrue(projection.awaitSettled(PATIENCE), "it must re-arm and catch up on its own");
        assertEquals("v3-value", projection.projection());
        assertEquals(VersionId.of("v3"), projection.version());
    }

    /** For a caller that has just committed and wants to read its own write without waiting for the bound. */
    @Test
    void refreshNowPublishesOnTheCallingThread() {
        BufferedProjection<String> p = buffered(Duration.ofMinutes(10));

        applyToReplica(rename("v1-value", "v2-value"));
        p.onAdvanced(VersionId.of("v2"), rename("v1-value", "v2-value"));
        p.refreshNow();

        assertEquals("v2-value", p.projection());
        assertEquals(VersionId.of("v2"), p.version());
    }

    /**
     * A derivation the caller asked for propagates its failure — and leaves the published value untouched.
     * Deterministic, because it all happens on this thread.
     */
    @Test
    void aFailedRefreshOnTheCallingThreadPropagatesAndLeavesTheValueIntact() {
        Function<Project, String> alwaysFailsAfterTheFirst = failAfterFirstCall();
        projection = new BufferedProjection<>(unguarded(), alwaysFailsAfterTheFirst, Duration.ofMinutes(10),
                VersionId.of("v1"));

        applyToReplica(rename("v1-value", "v2-value"));
        projection.onAdvanced(VersionId.of("v2"), rename("v1-value", "v2-value"));

        assertThrows(IllegalStateException.class, projection::refreshNow, "the caller asked, so the caller is told");
        assertEquals("v1-value", projection.projection(), "the last good value is untouched");
        assertEquals(VersionId.of("v1"), projection.version(), "stamped with the version it really is");
    }

    /**
     * A derivation that fails in the background must not be swallowed and must not be fatal. It is counted, the
     * last good value goes on serving, and the re-arm retries — so a transient failure heals itself.
     *
     * <p>Written after the first version of this test asserted the projection would stay at v1, and it did not:
     * the re-arm sees the published version is behind the replica and goes round again. That behaviour is better
     * than the assertion was, and the gap it exposed is that a <em>permanently</em> failing deriver would retry
     * forever with nothing to show for it — which is what {@link BufferedProjection.Stats#failed()} is for.
     */
    @Test
    void aFailedBackgroundRefreshIsCountedAndThenRetried() throws Exception {
        AtomicInteger derivations = new AtomicInteger();
        Function<Project, String> failsOnce = model -> {
            if (derivations.incrementAndGet() == 2) { // 1 is the constructor's synchronous build
                throw new IllegalStateException("derivation failed");
            }
            return NAME.apply(model);
        };
        projection = new BufferedProjection<>(unguarded(), failsOnce, Duration.ZERO, VersionId.of("v1"));

        applyToReplica(rename("v1-value", "v2-value"));
        projection.onAdvanced(VersionId.of("v2"), rename("v1-value", "v2-value"));
        assertTrue(projection.awaitSettled(PATIENCE), "a failed refresh must still settle, not hang");

        assertEquals(1, projection.stats().failed(), "the failure is counted, not swallowed");
        assertEquals("v2-value", projection.projection(), "and the retry caught up");
        assertEquals(VersionId.of("v2"), projection.version());
    }

    /** Fails every call after the first, so the constructor succeeds and every refresh afterwards does not. */
    private static Function<Project, String> failAfterFirstCall() {
        AtomicInteger calls = new AtomicInteger();
        return model -> {
            if (calls.incrementAndGet() > 1) {
                throw new IllegalStateException("derivation failed");
            }
            return NAME.apply(model);
        };
    }

    /** Registering through the guarded replica wires the whole thing up with no window for a span to slip through. */
    @Test
    void itWorksAsAProjectionOfAGuardedReplica() throws Exception {
        GuardedReplica guarded = new GuardedReplica(replica, VersionId.of("v1"));
        BufferedProjection<String> p =
                guarded.registerNew(model -> new BufferedProjection<>(guarded, NAME, Duration.ZERO,
                        guarded.version()));
        projection = p;

        guarded.advance(VersionId.of("v2"), rename("v1-value", "v2-value"));
        assertTrue(p.awaitSettled(PATIENCE));

        assertEquals("v2-value", guarded.readProjection(p));
        assertEquals(VersionId.of("v2"), p.version());
    }
}
