package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.api.PartitionCheckout;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.util.Objects;
import java.util.Optional;

/**
 * One partition, opened as a navigable EMF model — <b>all four steps of
 * {@code docs/design/partition-scoped-reads.md} on one call.</b>
 *
 * <h2>Why this class exists at all</h2>
 *
 * The four steps were built and verified in isolation: a server read, a wire verb, a client call, and a proxy
 * layer. Each had its own green tests and the 51-check gate covered all of them, and <b>no shipped client used
 * any of it</b> — so nothing anywhere exercised a client checking out a partition and following a reference out
 * of it. A green gate over four separated surfaces is not evidence that the path through them works, and this
 * class is the path.
 *
 * <h2>What one call does</h2>
 *
 * <ol>
 *   <li>Asks the server for the partition holding {@code member} (step 3's verb, over step 2's read).</li>
 *   <li>Materialises it into an {@link XMIResource}, turning every edge that leaves the partition into a proxy
 *       (step 4's mapper hook).</li>
 *   <li>Installs a {@link PartitionProxyResolver} on the resource set, backed by this same client, so following
 *       one of those references fetches the neighbour — <b>at the version the fragment was read at</b>, which is
 *       why the fetch uses {@code checkoutPartitionAt} and not the branch form.</li>
 * </ol>
 *
 * <h2>What it deliberately does not do</h2>
 *
 * <p><b>It does not fall back.</b> An empty result means the server declined a scoped read and the caller's
 * remedy is {@code client.checkout(...)} — two calls, visible in the code, counted by
 * {@code client.scopedCheckoutFallbacks()}. Falling back here would hide which of the two happened, which is the
 * property every layer below this one has refused to give up.
 *
 * <p><b>It does not make the model writable.</b> A fragment must never be a commit base, for the reason
 * {@link PartitionCheckout} gives at length. Navigable is not the same as committable, and nothing here changes
 * the second.
 */
public final class PartitionedCheckout {

    private PartitionedCheckout() {
    }

    /**
     * An opened partition: the model, where it came from, and what it cost to represent.
     *
     * @param resource    the fragment, with proxies on every edge that leaves it
     * @param checkout    the partition as the server sent it — root, declaration, and the snapshot's size
     * @param resolver    the resolver installed on the resource set; {@link PartitionProxyResolver#fetches()}
     *                    counts how many neighbours have been pulled in since
     * @param proxied     edges out of the partition that became proxies
     * @param unproxyable edges that could not, their reference type being abstract — see
     *                    {@link PartitionProxies}. Non-zero means the model is missing edges it knows about
     */
    public record Opened(XMIResource resource, PartitionCheckout checkout, PartitionProxyResolver resolver,
                         int proxied, int unproxyable) {

        /** The version everything here was read at, and that every proxy will resolve against. */
        public VersionId version() {
            return checkout.version();
        }

        /** Whether every edge leaving the partition is represented. */
        public boolean complete() {
            return unproxyable == 0;
        }
    }

    /**
     * Opens the partition holding {@code member} at {@code branch}'s head, or empty when the server cannot serve
     * a scoped read of it.
     *
     * <p>The branch head is resolved <b>once</b>, by the first call, and every proxy then resolves against the
     * version that call returned. A caller that wants a specific version should use
     * {@link #openAt(RepositoryHttpClient, String, VersionId, ModelElementId, EPackage, ResourceSet)}.
     */
    public static Optional<Opened> open(RepositoryHttpClient client, String projectId, String branch,
                                        ModelElementId member, EPackage metamodel, ResourceSet resourceSet) {
        Objects.requireNonNull(client, "client");
        return client.checkoutPartition(projectId, branch, member)
                .map(checkout -> assemble(client, projectId, checkout, metamodel, resourceSet));
    }

    /** Opens the partition holding {@code member} at a specific version. */
    public static Optional<Opened> openAt(RepositoryHttpClient client, String projectId, VersionId version,
                                          ModelElementId member, EPackage metamodel, ResourceSet resourceSet) {
        Objects.requireNonNull(client, "client");
        return client.checkoutPartitionAt(projectId, version, member)
                .map(checkout -> assemble(client, projectId, checkout, metamodel, resourceSet));
    }

    private static Opened assemble(RepositoryHttpClient client, String projectId, PartitionCheckout checkout,
                                   EPackage metamodel, ResourceSet resourceSet) {
        Objects.requireNonNull(metamodel, "metamodel");
        Objects.requireNonNull(resourceSet, "resourceSet");
        EmfModelMapper mapper = new EmfModelMapper();

        // The fetch behind every proxy is version-addressed, taking the version from the fragment just read.
        // Branch-addressed would reintroduce exactly the drift the proxy URI's pinned version exists to stop:
        // the head can move between the first call and the fourth.
        PartitionProxyResolver resolver = new PartitionProxyResolver(
                (fetchProject, fetchVersion, fetchMember) ->
                        client.checkoutPartitionAt(fetchProject, fetchVersion, fetchMember)
                                .map(PartitionCheckout::partition),
                mapper, metamodel);
        resolver.installOn(resourceSet);

        XMIResource resource = (XMIResource) resourceSet.createResource(
                URI.createURI("vellum-fragment:/" + projectId + "/" + checkout.version().value()
                        + "/" + checkout.partition().root().value() + ".xmi"));
        EmfModelMapper.FragmentResult filled = mapper.toResourceWithProxies(
                checkout.partition().members(), metamodel, resource, projectId, checkout.version());
        return new Opened(filled.resource(), checkout, resolver, filled.proxied(), filled.unproxyable());
    }
}
