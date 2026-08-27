package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.projection.RebuildingProjectionCache;
import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import java.util.function.Function;

/**
 * The {@link RebuildingProjectionCache} oracle satisfies the shared {@link ProjectionCacheContract}.
 *
 * <p>This is slightly circular by construction — the contract compares a cache against a fresh derivation, and this
 * implementation <em>is</em> a fresh derivation — so on its own it proves only that the contract is self-consistent
 * and its fixture is sound. {@code DriftDetectionTest} is the half that gives the contract teeth, by checking it
 * fails on a cache that is deliberately wrong.
 */
class RebuildingProjectionCacheConformanceTest extends ProjectionCacheContract<List<String>> {

    @Override
    protected ProjectionCache<List<String>> cacheOver(Project replica, Function<Project, List<String>> deriver) {
        return new RebuildingProjectionCache<>(replica, deriver);
    }

    @Override
    protected Function<Project, List<String>> deriver() {
        return ProjectionCacheContract::summarize;
    }
}
