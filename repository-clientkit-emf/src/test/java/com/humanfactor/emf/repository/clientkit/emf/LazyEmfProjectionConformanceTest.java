package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
import com.humanfactor.emf.repository.clientkit.testkit.ProjectionCacheContract;
import com.humanfactor.emf.repository.model.Project;

import org.eclipse.emf.ecore.xmi.XMIResource;

import java.util.function.Function;

/**
 * Option C for EMF against the shared {@link ProjectionCacheContract} — the case that was missing while the
 * neutral rebuilding cache stood in for it. The mechanism was covered (with a neutral deriver) and the EMF
 * materialization was covered (by option D), but <em>a rebuilding cache over an EMF resource</em> was not
 * exercised by anything, which is precisely the combination the published page recommends to readers who choose
 * option C.
 */
class LazyEmfProjectionConformanceTest extends EmfProjectionContract {

    @Override
    protected ProjectionCache<XMIResource> cacheOver(Project replica, Function<Project, XMIResource> deriver) {
        return new LazyEmfProjection(replica, metamodel, null, mapper);
    }
}
