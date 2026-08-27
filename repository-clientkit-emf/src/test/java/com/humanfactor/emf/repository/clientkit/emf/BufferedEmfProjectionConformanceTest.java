package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
import com.humanfactor.emf.repository.clientkit.projection.ReadGuard;
import com.humanfactor.emf.repository.clientkit.testkit.ProjectionCacheContract;
import com.humanfactor.emf.repository.model.Project;

import org.eclipse.emf.ecore.xmi.XMIResource;

import java.time.Duration;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Option F for EMF against the same contract as C, D and the neutral implementations — so all three typed options
 * are now judged by one comparison. Asynchronous publication is the only thing that distinguishes it here, and the
 * {@link #settle} hook is where that shows.
 */
class BufferedEmfProjectionConformanceTest extends EmfProjectionContract {

    private static final Duration PATIENCE = Duration.ofSeconds(10);

    @Override
    protected ProjectionCache<XMIResource> cacheOver(Project replica, Function<Project, XMIResource> deriver) {
        return new BufferedEmfProjection(ReadGuard.unguarded(replica), metamodel, Duration.ZERO, null,
                mapper, null);
    }

    @Override
    protected void settle(ProjectionCache<XMIResource> cache) {
        try {
            assertTrue(((BufferedEmfProjection) cache).awaitSettled(PATIENCE),
                    "the buffered EMF projection never finished refreshing");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail("interrupted while waiting for the projection to settle");
        }
    }
}
