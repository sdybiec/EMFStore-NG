package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
import com.humanfactor.emf.repository.clientkit.testkit.ProjectionCacheContract;
import com.humanfactor.emf.repository.model.Project;

import org.eclipse.emf.ecore.xmi.XMIResource;

import java.util.function.Function;

/**
 * A live, incrementally-maintained EMF projection satisfies the same {@link ProjectionCacheContract} as a
 * version-keyed memo, the rebuild-from-scratch oracle, an incremental index and — since option C for EMF was
 * built — {@link LazyEmfProjection}. That is the payoff from writing the contract before writing any
 * implementation. This one mutates an EMF model in place, forty spans deep, and no case in the contract can tell
 * it apart from one that rebuilds every time.
 *
 * <p>Everything the contract needs from an EMF projection lives in {@link EmfProjectionContract}; what is left
 * here is the one line that says which option is under test.
 */
class LiveEmfProjectionConformanceTest extends EmfProjectionContract {

    @Override
    protected ProjectionCache<XMIResource> cacheOver(Project replica, Function<Project, XMIResource> deriver) {
        // null, not a placeholder version: the contract's replica has not been advanced yet, and the seam says
        // version() is null until it has been.
        return new LiveEmfProjection(replica, metamodel, null, mapper);
    }
}
