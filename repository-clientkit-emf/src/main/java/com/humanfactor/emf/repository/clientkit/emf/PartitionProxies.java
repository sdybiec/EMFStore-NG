package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import java.util.Objects;
import java.util.Optional;

/**
 * EMF proxies for references that leave a partition — step 4 of
 * {@code docs/design/partition-scoped-reads.md}.
 *
 * <h2>What this replaces, which is worse than the note said</h2>
 *
 * The design note describes the gap as "a client that asks for one partition gets a model it cannot navigate out
 * of". The code was harsher than that. {@code EmfModelMapper.toResource} wires references with
 *
 * <pre>EObject target = objects.get(targetId); if (target == null) continue;</pre>
 *
 * so a reference whose target is not in the project was <b>silently dropped</b>. On a partition fragment that
 * means every inter-partition edge <em>vanishes</em>: not unnavigable, but gone — a model that looks complete and
 * is not, which is strictly harder to detect than a model that admits it has edges it cannot follow.
 *
 * <h2>The URI, and why it carries the version</h2>
 *
 * {@code vellum-partition:/<projectId>/<versionId>/<elementId>#<elementId>}
 *
 * <p>The element appears <b>twice</b>, and that is an EMF constraint rather than redundancy.
 * {@code EcoreUtil.resolve} splits a proxy URI: the resource set is asked for the part before the fragment, and
 * the fragment is applied to the resource afterwards — so a resource, at load time, cannot see which element was
 * asked for. A scoped fetch needs one (any member addresses the partition, which is what step 2's widening is
 * for), so it has to be in the path. The fragment then locates the object inside the loaded partition, which is
 * what a fragment is for.
 *
 * <p>The cost is that two proxies into the same partition by different targets name different resources.
 * {@link PartitionProxyResolver} collapses that with EMF's URI map after the first fetch, so the partition is
 * fetched and materialised once; see its note.
 *
 * <p>The version is in the URI and not taken from ambient state because a resolve is a <b>second server call,
 * later</b>. Resolving against the branch head at resolution time would silently mix two versions into one model
 * — the fragment from version N and whatever its neighbour looks like now — which is a torn read that no later
 * check could spot. A proxy names the version it was created under and resolves against exactly that.
 *
 * <h2>The limitation this cannot avoid: abstract reference types</h2>
 *
 * A proxy has to be an {@link EObject} that the reference will accept, and an abstract or interface
 * {@code EReferenceType} cannot be instantiated. Guessing a concrete subtype would put a type on the wire that
 * resolution then replaces — harmless in the resolved case and a lie in the unresolved one, where a caller
 * inspecting {@code eClass()} would be told something false.
 *
 * <p>So those references are still dropped, and the mapper <b>counts</b> them rather than passing over them in
 * silence. A fragment reporting unproxyable edges is one a caller can reason about; the previous behaviour
 * reported nothing at all.
 */
public final class PartitionProxies {

    /** The scheme a partition proxy's URI carries, registered by {@link PartitionProxyResolver}. */
    public static final String SCHEME = "vellum-partition";

    private PartitionProxies() {
    }

    /** What a proxy URI names: which project, which version, which element. */
    public record Target(String projectId, VersionId version, ModelElementId element) {

        public Target {
            Objects.requireNonNull(projectId, "projectId");
            Objects.requireNonNull(version, "version");
            Objects.requireNonNull(element, "element");
        }
    }

    /** The URI naming {@code element} of {@code projectId} at {@code version}. */
    public static URI uriFor(String projectId, VersionId version, ModelElementId element) {
        return URI.createURI(SCHEME + ":/" + encode(projectId) + "/" + encode(version.value())
                + "/" + encode(element.value())).appendFragment(element.value());
    }

    /**
     * What {@code uri} names, or empty when it is not a partition-proxy URI.
     *
     * <p>Empty rather than an exception: a resource set resolves many kinds of URI and this one is asked about
     * every unresolved proxy, most of which belong to somebody else.
     */
    public static Optional<Target> parse(URI uri) {
        if (uri == null || !SCHEME.equals(uri.scheme())) {
            return Optional.empty();
        }
        String[] segments = uri.segments();
        if (segments.length != 3) {
            return Optional.empty();
        }
        return Optional.of(new Target(decode(segments[0]), VersionId.of(decode(segments[1])),
                ModelElementId.fromString(decode(segments[2]))));
    }

    /**
     * A proxy standing in for {@code target} in {@code reference}, or empty when the reference's declared type
     * cannot be instantiated — see the class note on abstract types.
     */
    public static Optional<EObject> proxyFor(EReference reference, String projectId, VersionId version,
                                             ModelElementId target) {
        EClass type = reference == null ? null : reference.getEReferenceType();
        if (type == null || type.isAbstract() || type.isInterface()) {
            return Optional.empty();
        }
        EObject proxy = EcoreUtil.create(type);
        ((InternalEObject) proxy).eSetProxyURI(uriFor(projectId, version, target));
        return Optional.of(proxy);
    }

    // A project id or version can hold characters a URI segment cannot. Percent-encoding them here keeps the
    // round trip exact, which matters because the decoded id is what the next server call is made with.
    private static String encode(String raw) {
        return java.net.URLEncoder.encode(raw, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static String decode(String segment) {
        return java.net.URLDecoder.decode(segment, java.nio.charset.StandardCharsets.UTF_8);
    }
}
