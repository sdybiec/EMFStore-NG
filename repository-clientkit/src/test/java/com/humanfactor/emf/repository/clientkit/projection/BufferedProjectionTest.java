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
 * What is specific to <em>this</em> implementation of option F, and therefore cannot live in a contract.
 *
 * <p>The scheduling properties every buffered implementation must have — serve the finished value across an
 * advance, coalesce a burst into one derivation, re-arm when a refresh lands behind, count a background failure
 * and retry it — moved to {@code BufferedProjectionContract} in {@code repository-clientkit-testkit}, where an
 * adopter building option F on Guava, Caffeine or by hand can run them against their own class. They were
 * removed from here rather than duplicated; {@code BufferedProjectionSchedulingConformanceTest} runs them
 * against this class.
 *
 * <p>What stays is the part that is not portable: {@link BufferedProjection#refreshNow()}, which is this
 * class's answer to "I just committed and want to read my own write", and registration through
 * {@link GuardedReplica}.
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
