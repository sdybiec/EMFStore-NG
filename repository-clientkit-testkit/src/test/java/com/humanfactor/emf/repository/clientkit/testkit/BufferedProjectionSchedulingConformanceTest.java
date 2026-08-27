package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.projection.BufferedProjection;
import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
import com.humanfactor.emf.repository.clientkit.projection.ReadGuard;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.VersionId;

import java.time.Duration;
import java.util.function.Function;

/**
 * The shipped option F against the published scheduling contract — the reference implementation of the answer,
 * so that the contract is known to be satisfiable and not merely strict.
 *
 * <p>{@link BufferedProjectionConformanceTest} is the other half: the same class against
 * {@link ProjectionCacheContract}, which checks that what it eventually publishes is correct. This one checks
 * what it does in the meantime.
 */
class BufferedProjectionSchedulingConformanceTest extends BufferedProjectionContract {

    @Override
    protected ProjectionCache<String> bufferedCacheOver(
            Project replica, Function<Project, String> deriver, Duration staleness, VersionId initialVersion) {
        return new BufferedProjection<>(ReadGuard.unguarded(replica), deriver, staleness, initialVersion);
    }

    @Override
    protected boolean awaitSettled(ProjectionCache<String> cache, Duration patience) throws InterruptedException {
        return buffered(cache).awaitSettled(patience);
    }

    @Override
    protected Counters counters(ProjectionCache<String> cache) {
        BufferedProjection.Stats stats = buffered(cache).stats();
        return new Counters(stats.refreshes(), stats.coalesced(), stats.failed());
    }

    private static BufferedProjection<String> buffered(ProjectionCache<String> cache) {
        return (BufferedProjection<String>) cache;
    }
}
