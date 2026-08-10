package com.humanfactor.emf.repository.blob;

import com.humanfactor.emf.repository.api.BlobRef;
import java.util.Set;

/**
 * The keep-set a {@link BlobGarbageCollector} must preserve: every blob still referenced by a retained version
 * (spec §14.6). It is a seam so the collector stays decoupled from <em>how</em> reachability is computed — over a
 * live {@code RepositoryService} (the {@link com.humanfactor.emf.repository.server.RepositoryReachableBlobs}
 * production walk), or from a fixed set in a test — and never depends on the top-level service tier directly.
 */
@FunctionalInterface
public interface ReachableBlobs {

    /** Every blob reference that is still reachable and must therefore survive garbage collection. */
    Set<BlobRef> reachable();
}
