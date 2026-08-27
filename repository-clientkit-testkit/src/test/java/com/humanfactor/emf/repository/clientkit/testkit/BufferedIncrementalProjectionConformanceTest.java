package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.projection.BufferedIncrementalProjection;
import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
import com.humanfactor.emf.repository.clientkit.projection.ReadGuard;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * <b>Option D+F</b> against the shared {@link ProjectionCacheContract}, wrapping the <em>same</em>
 * {@link NameIndexConformanceTest.NameIndex} that option E is judged by — so the only difference between the two
 * runs is the pairing, and any failure here is the pairing's.
 *
 * <p>That reuse is what makes this a real test of the lockstep invariant rather than of an index. The contract
 * drives forty mixed spans and compares the <b>serving</b> buffer against a fresh derivation at every version, and
 * the buffers alternate — so a span that reached one buffer and not the other is wrong at the very next version and
 * cannot hide until some later run. A pair that swapped without folding the retired buffer would pass v1, fail v2,
 * and stay wrong forever after, because a buffer stranded at v1 can never be repaired by the v2→v3 span alone.
 *
 * <p>Like option F, this one publishes asynchronously, which is what {@link #settle} is for; unlike option F, what
 * it publishes is <em>accumulated</em>, so {@code selfCheckAgreesThroughoutThatSequence} is doing real work here —
 * {@link BufferedIncrementalProjection#verify()} re-derives from the replica rather than returning empty.
 */
class BufferedIncrementalProjectionConformanceTest extends ProjectionCacheContract<Map<String, Set<ModelElementId>>> {

    private static final Duration PATIENCE = Duration.ofSeconds(10);

    @Override
    protected ProjectionCache<Map<String, Set<ModelElementId>>> cacheOver(
            Project replica, Function<Project, Map<String, Set<ModelElementId>>> deriver) {
        // null, not a placeholder version: the contract's replica has not been advanced yet, and both buffers must
        // agree about that from the start.
        return new BufferedIncrementalProjection<>(ReadGuard.unguarded(replica),
                model -> new NameIndexConformanceTest.NameIndex(model, null), null);
    }

    @Override
    protected Function<Project, Map<String, Set<ModelElementId>>> deriver() {
        return NameIndexConformanceTest.NameIndex::index;
    }

    @Override
    protected void settle(ProjectionCache<Map<String, Set<ModelElementId>>> cache) {
        try {
            assertTrue(((BufferedIncrementalProjection<Map<String, Set<ModelElementId>>>) cache)
                            .awaitSettled(PATIENCE),
                    "the buffered incremental projection never finished folding");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail("interrupted while waiting for the projection to settle");
        }
    }
}
