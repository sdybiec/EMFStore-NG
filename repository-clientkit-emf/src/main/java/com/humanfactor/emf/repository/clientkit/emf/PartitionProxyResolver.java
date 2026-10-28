package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.api.PartitionRead;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;

import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Resolves a partition proxy by fetching the partition that holds its target — the second half of step 4 of
 * {@code docs/design/partition-scoped-reads.md}.
 *
 * <h2>How EMF is made to do the fetching</h2>
 *
 * A proxy carries a URI and nothing else. {@code EcoreUtil.resolve} hands it to the resource set, which asks a
 * {@link Resource.Factory} registered for the scheme to produce a resource and load it. So this registers a
 * factory for {@link PartitionProxies#SCHEME} whose {@code load} calls the supplied {@link Fetcher},
 * materialises the partition into itself through {@link EmfModelMapper}, and lets EMF find the element by the
 * id in the fragment — the mapper writes ids with {@code XMIResource.setID} and EMF's fragment lookup reads them
 * back the same way, so there is no lookup code here at all.
 *
 * <p><b>A partition is fetched when a reference is followed, and not before.</b> That is the whole point of a
 * factory rather than eager resolution: walking a fragment's outbound edges up front would pull in one partition
 * after another and arrive at the whole project, which is the cost the feature exists to avoid.
 *
 * <h2>One fetch per partition, via EMF's URI map</h2>
 *
 * A proxy URI names its target element in the path, because EMF strips the fragment before asking for the
 * resource (see {@link PartitionProxies}). Two proxies into the same partition by different targets therefore
 * name different resources, and would each fetch it.
 *
 * <p>So after the first fetch this installs a <b>URI map entry for every member</b> of the partition just
 * loaded, pointing that member's resource URI at the resource already holding it. EMF consults the URI map in
 * {@code getResource}, so the second and later proxies into the same neighbour resolve into the same resource:
 * one fetch, one copy, one {@link EObject} per element. {@link #fetches()} counts the calls so a test can say
 * that rather than assume it.
 *
 * <h2>What this does not do</h2>
 *
 * <p><b>It does not make a fragment writable.</b> Committing from a model assembled this way is not something
 * this class makes safe, and {@code PartitionCheckout}'s contract says why: a fragment used as a commit base
 * states that everything outside it was deleted.
 *
 * <p><b>It does not keep a declaration change from breaking a later hop.</b> Each proxy resolves at the version
 * it was created under, which prevents a torn read across versions; it does not stop the server declining the
 * second fetch because the project's declaration moved. A declined fetch surfaces as an {@link IOException} from
 * the resolve, and the caller's remedy is a whole-project checkout.
 */
public final class PartitionProxyResolver {

    /** Fetches the partition holding one element, at one version — normally a client's {@code checkoutPartition}. */
    public interface Fetcher {

        /**
         * The partition holding {@code member} of {@code projectId} at {@code version}, or empty when the server
         * cannot serve a scoped read of it — the same five reasons {@code PartitionScopedReads} lists.
         */
        Optional<PartitionRead> partitionHolding(String projectId, VersionId version, ModelElementId member);
    }

    private final Fetcher fetcher;
    private final EmfModelMapper mapper;
    private final EPackage metamodel;
    private final AtomicInteger fetches = new AtomicInteger();

    public PartitionProxyResolver(Fetcher fetcher, EmfModelMapper mapper, EPackage metamodel) {
        this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.metamodel = Objects.requireNonNull(metamodel, "metamodel");
    }

    /**
     * Registers this resolver's factory on {@code resourceSet}, so proxies in resources loaded there resolve by
     * fetching. Returns the same set, for chaining where one is being built.
     */
    public ResourceSet installOn(ResourceSet resourceSet) {
        Objects.requireNonNull(resourceSet, "resourceSet");
        resourceSet.getResourceFactoryRegistry().getProtocolToFactoryMap()
                .put(PartitionProxies.SCHEME, (Resource.Factory) uri -> new PartitionResource(resourceSet, uri));
        return resourceSet;
    }

    /**
     * How many partitions this resolver has fetched — the instrument that says whether the URI-map collapse is
     * working. Following ten references into one neighbour should read 1, not 10.
     */
    public int fetches() {
        return fetches.get();
    }

    /** One partition, as a resource that fills itself on {@code load}. */
    private final class PartitionResource extends XMIResourceImpl {

        private final ResourceSet owner;

        PartitionResource(ResourceSet owner, URI uri) {
            super(uri);
            this.owner = owner;
        }

        @Override
        public void load(Map<?, ?> options) throws IOException {
            if (isLoaded()) {
                return;
            }
            PartitionProxies.Target target = PartitionProxies.parse(getURI()).orElseThrow(
                    () -> new IOException("not a partition URI: " + getURI()));

            PartitionRead read = fetch(target);
            setLoaded(true);
            mapper.toResource(read.members(), metamodel, this);

            // Every other member of this partition now resolves into THIS resource rather than fetching again.
            // Installed after the fill so a failed fetch leaves no mapping behind claiming to hold anything.
            Map<URI, URI> uriMap = owner.getURIConverter().getURIMap();
            for (ModelElementId member : read.members().elementIds()) {
                URI redirectFrom = PartitionProxies
                        .uriFor(target.projectId(), target.version(), member).trimFragment();
                if (!redirectFrom.equals(getURI())) {
                    uriMap.put(redirectFrom, getURI());
                }
            }
        }

        private PartitionRead fetch(PartitionProxies.Target target) throws IOException {
            fetches.incrementAndGet();
            return fetcher.partitionHolding(target.projectId(), target.version(), target.element())
                    .orElseThrow(() -> new IOException(
                            "the server declined a scoped read of the partition holding " + target.element()
                                    + " in " + target.projectId() + " at " + target.version().value()
                                    + ". A proxy into a project that can no longer serve scoped reads is "
                                    + "unresolvable; the remedy is a whole-project checkout"));
        }
    }
}
