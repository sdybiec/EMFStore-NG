package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.projection.BufferedProjection;
import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
import com.humanfactor.emf.repository.clientkit.projection.ReadGuard;
import com.humanfactor.emf.repository.model.Project;

import java.time.Duration;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Option F against the shared {@link ProjectionCacheContract} — the first implementation to need the
 * {@link #settle} hook, and the reason that hook exists.
 *
 * <p>Every other implementation is held to the strict reading: the projection corresponds to the replica the
 * instant {@code onAdvanced} returns. This one deliberately does not, because not blocking a reader is the whole
 * of what it buys. So the contract measures the same claim after it has settled — and settling here is a
 * <em>bounded wait on a condition</em>, not a sleep, so the async path is genuinely exercised rather than
 * short-circuited by deriving on the test thread.
 *
 * <p>What the contract therefore covers is the derivation; what it does not cover is the scheduling. That half is
 * {@link BufferedProjectionContract} — the coalescing count, the re-arm, and the value served before the refresh
 * lands — which this class's sibling {@link BufferedProjectionSchedulingConformanceTest} runs against the same
 * implementation. Passing only this one means the value is eventually right, which option C also manages.
 */
class BufferedProjectionConformanceTest extends ProjectionCacheContract<List<String>> {

    private static final Duration PATIENCE = Duration.ofSeconds(10);

    @Override
    protected ProjectionCache<List<String>> cacheOver(Project replica, Function<Project, List<String>> deriver) {
        // Zero staleness: refresh as soon as the scheduler can run. A production setting is the staleness the
        // application will tolerate; a contract wants the shortest path through the real async machinery.
        return new BufferedProjection<>(ReadGuard.unguarded(replica), deriver, Duration.ZERO, null);
    }

    @Override
    protected void settle(ProjectionCache<List<String>> cache) {
        try {
            assertTrue(((BufferedProjection<List<String>>) cache).awaitSettled(PATIENCE),
                    "the buffered projection never finished refreshing");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail("interrupted while waiting for the projection to settle");
        }
    }
}
