package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.projection.RebuildingProjectionCache;
import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
import com.humanfactor.emf.repository.clientkit.projection.VersionKeyedMemo;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import java.util.function.Function;

/**
 * The production {@link VersionKeyedMemo} satisfies the same {@link ProjectionCacheContract} as the
 * {@link RebuildingProjectionCache} oracle — which is the whole point of the contract existing: the memo memoizes
 * and the oracle does not, and no test in the contract can tell them apart.
 */
class VersionKeyedMemoConformanceTest extends ProjectionCacheContract<List<String>> {

    @Override
    protected ProjectionCache<List<String>> cacheOver(Project replica, Function<Project, List<String>> deriver) {
        return new VersionKeyedMemo<>(replica, deriver);
    }

    @Override
    protected Function<Project, List<String>> deriver() {
        return ProjectionCacheContract::summarize;
    }
}
