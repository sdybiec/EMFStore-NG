package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
import com.humanfactor.emf.repository.clientkit.projection.ReadGuard;
import com.humanfactor.emf.repository.model.Project;

import org.eclipse.emf.ecore.xmi.XMIResource;

import java.time.Duration;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Option D+F for EMF against the same {@link EmfProjectionContract} as C, D and F — so all four typed options are
 * judged by one comparison and none of them can be correct in a sense the others are not.
 *
 * <p>This is the heaviest run of that contract: forty mixed spans, each folded into <b>two</b> live EMF models, with
 * the serving one mapped back to the neutral model and compared at every version. If the pair ever swapped without
 * folding the buffer it retired, the very next version would show it — the two models are independently mutated and
 * nothing re-derives them, so a missed span is permanent.
 */
class BufferedIncrementalEmfProjectionConformanceTest extends EmfProjectionContract {

    private static final Duration PATIENCE = Duration.ofSeconds(10);

    @Override
    protected ProjectionCache<XMIResource> cacheOver(Project replica, Function<Project, XMIResource> deriver) {
        return new BufferedIncrementalEmfProjection(ReadGuard.unguarded(replica), metamodel, null);
    }

    @Override
    protected void settle(ProjectionCache<XMIResource> cache) {
        try {
            assertTrue(((BufferedIncrementalEmfProjection) cache).awaitSettled(PATIENCE),
                    "the buffered incremental EMF projection never finished folding");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail("interrupted while waiting for the projection to settle");
        }
    }
}
