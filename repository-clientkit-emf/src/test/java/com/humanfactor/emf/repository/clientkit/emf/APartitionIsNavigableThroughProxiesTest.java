package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.api.PartitionRead;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceFactoryImpl;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Step 4 of {@code docs/design/partition-scoped-reads.md}: a partition becomes navigable.</b>
 *
 * <h2>What was wrong, and it was worse than the note said</h2>
 *
 * The note describes the gap as "a client that asks for one partition gets a model it cannot navigate out of".
 * The mapper was harsher: {@code toResource} wired references with {@code if (target == null) continue}, so an
 * edge whose target the project did not hold was <b>silently dropped</b>. A partition fragment therefore arrived
 * looking complete, with its outbound edges simply absent — which is strictly harder to notice than a model that
 * admits it has edges it cannot follow. The first test below is the one that would have caught that.
 *
 * <h2>The fixture</h2>
 *
 * Two releases, each with tracks, and a {@code sequel} reference from one release to the other — the
 * inter-partition edge. The "server" is a map from element to the partition holding it, which is exactly the
 * shape {@code PartitionScopedReads} has, so the fetcher is the real seam with a local implementation behind it.
 */
class APartitionIsNavigableThroughProxiesTest {

    private static final String P = "lib";
    private static final VersionId V = VersionId.of("v7");

    @Test
    void an_edge_leaving_the_partition_becomes_a_proxy_rather_than_vanishing() {
        EPackage metamodel = metamodel();
        ResourceSet set = resourceSet();

        EmfModelMapper.FragmentResult result = new EmfModelMapper().toResourceWithProxies(
                partitionOf("release-0"), metamodel, resource(set, "r0"), P, V);

        assertEquals(1, result.proxied(), "the sequel reference leaves the partition and must be represented");
        assertEquals(0, result.unproxyable());
        assertTrue(result.complete());

        EObject release = byId(result.resource(), "release-0");
        EObject sequel = (EObject) release.eGet(reference(release, "sequel"));

        // The assertion the old behaviour failed: the edge EXISTS.
        assertTrue(sequel != null, "the edge out of the partition was dropped -- the fragment looks complete "
                + "and is not, which is the failure this step exists to remove");
        assertTrue(sequel.eIsProxy(), "and it is a proxy, not a materialised neighbour");
        assertEquals("vellum-partition", ((org.eclipse.emf.ecore.InternalEObject) sequel).eProxyURI().scheme());

        PartitionProxies.Target named = PartitionProxies
                .parse(((org.eclipse.emf.ecore.InternalEObject) sequel).eProxyURI()).orElseThrow();
        assertEquals(P, named.projectId());
        assertEquals(V, named.version(), "the proxy names the version it was made at, not a branch head to be "
                + "read later -- resolving against 'now' would tear the read across two versions");
        assertEquals(ModelElementId.fromString("release-1"), named.element());
    }

    @Test
    void following_the_proxy_fetches_the_partition_that_holds_it() {
        EPackage metamodel = metamodel();
        ResourceSet set = resourceSet();
        CountingFetcher fetcher = new CountingFetcher();
        new PartitionProxyResolver(fetcher, new EmfModelMapper(), metamodel).installOn(set);

        XMIResource fragment = new EmfModelMapper()
                .toResourceWithProxies(partitionOf("release-0"), metamodel, resource(set, "r0"), P, V).resource();
        EObject release = byId(fragment, "release-0");

        // eGet(feature, false) -- the unresolving read. The resolving one is the next assertion's subject, and
        // asking for it here would resolve the proxy before this test could see that there was one.
        EObject proxy = (EObject) release.eGet(reference(release, "sequel"), false);
        assertTrue(proxy.eIsProxy(), "unresolved until something follows it");
        assertEquals(0, fetcher.calls, "and nothing has been fetched yet -- laziness is the point");

        EObject resolved = EcoreUtil.resolve(proxy, set);

        assertFalse(resolved.eIsProxy(), "resolving must replace the proxy with the real element");
        assertEquals("release one", resolved.eGet(attribute(resolved, "title")),
                "and the real element carries its attributes, so the neighbour really was fetched");
        assertEquals(1, fetcher.calls, "exactly one fetch, made when the reference was followed and not before");
    }

    /**
     * <b>An ordinary {@code eGet} resolves it, which is the whole user-visible point of step 4.</b> Found by the
     * previous test failing: it asserted {@code eIsProxy()} after a plain {@code eGet} and got false, because
     * EMF resolves proxies on access by default. So a caller navigates out of a partition with no new API and no
     * knowledge that partitioning exists — "a model it cannot navigate out of" becomes a model it can, through
     * the same call it would have made anyway.
     */
    @Test
    void a_plain_eGet_follows_the_edge_with_no_api_the_caller_has_to_know_about() {
        EPackage metamodel = metamodel();
        ResourceSet set = resourceSet();
        CountingFetcher fetcher = new CountingFetcher();
        new PartitionProxyResolver(fetcher, new EmfModelMapper(), metamodel).installOn(set);

        XMIResource fragment = new EmfModelMapper()
                .toResourceWithProxies(partitionOf("release-0"), metamodel, resource(set, "r0"), P, V).resource();
        EObject release = byId(fragment, "release-0");

        EObject neighbour = (EObject) release.eGet(reference(release, "sequel"));

        assertFalse(neighbour.eIsProxy(), "a plain eGet resolved it");
        assertEquals("release one", neighbour.eGet(attribute(neighbour, "title")));
        assertEquals(1, fetcher.calls, "one fetch, triggered by the read");
    }

    /** The URI-map collapse: many edges into one neighbour cost one fetch and yield one object per element. */
    @Test
    void many_edges_into_one_neighbour_cost_one_fetch() {
        EPackage metamodel = metamodel();
        ResourceSet set = resourceSet();
        CountingFetcher fetcher = new CountingFetcher();
        PartitionProxyResolver resolver =
                new PartitionProxyResolver(fetcher, new EmfModelMapper(), metamodel);
        resolver.installOn(set);

        // release-0 points at release-1 AND at two of release-1's tracks: three edges, one neighbour.
        EmfModelMapper.FragmentResult result = new EmfModelMapper()
                .toResourceWithProxies(wideFragment(), metamodel, resource(set, "r0"), P, V);
        assertEquals(3, result.proxied(), "three edges leave the fragment");

        EObject release = byId(result.resource(), "release-0");
        EObject sequel = EcoreUtil.resolve(
                (EObject) release.eGet(reference(release, "sequel"), false), set);
        @SuppressWarnings("unchecked")
        List<EObject> picks = (List<EObject>) release.eGet(reference(release, "picks"));
        EObject first = EcoreUtil.resolve(picks.get(0), set);
        EObject second = EcoreUtil.resolve(picks.get(1), set);

        assertFalse(sequel.eIsProxy());
        assertFalse(first.eIsProxy());
        assertFalse(second.eIsProxy());
        assertEquals(1, fetcher.calls,
                "three proxies into one partition must cost ONE fetch. Without the URI-map collapse each "
                        + "target's URI names its own resource and this reads 3");
        assertEquals(1, resolver.fetches());

        assertSame(sequel.eResource(), first.eResource(),
                "and they land in the same resource, so there is one EObject per element rather than three "
                        + "copies of the neighbour");
    }

    /** The whole-project path is untouched: no proxies, and an absent target still simply drops. */
    @Test
    void the_whole_project_entry_point_still_drops_rather_than_proxying() {
        EPackage metamodel = metamodel();
        ResourceSet set = resourceSet();

        // The same fragment through the OLD entry point: the outbound edge is dropped, as it always was.
        XMIResource plain = new EmfModelMapper()
                .toResource(partitionOf("release-0"), metamodel, resource(set, "plain"));

        EObject release = byId(plain, "release-0");
        assertTrue(release.eGet(reference(release, "sequel")) == null,
                "toResource must behave exactly as before. On a whole-project checkout an absent target is an "
                        + "anomaly the validator refuses, not a shape to represent, and changing that here "
                        + "would be a change to every existing caller");
    }

    /**
     * <b>The limitation, pinned rather than described.</b> A proxy must be an instance the reference accepts, and
     * an abstract reference type cannot be instantiated. Guessing a concrete subtype would put a type on the wire
     * that resolution replaces — harmless once resolved and a lie before, to anyone inspecting {@code eClass()}.
     * So those edges still drop, and the count says how many did.
     */
    @Test
    void an_abstract_reference_type_cannot_be_proxied_and_is_counted_rather_than_hidden() {
        EPackage metamodel = metamodelWithAbstractTarget();
        ResourceSet set = resourceSet();

        EmfModelMapper.FragmentResult result = new EmfModelMapper().toResourceWithProxies(
                abstractEdgeFragment(), metamodel, resource(set, "abs"), P, V);

        assertEquals(0, result.proxied());
        assertEquals(1, result.unproxyable(),
                "the edge could not be represented and the fragment says so. Silence here is what step 4 "
                        + "exists to end, and reporting one unproxyable edge is not the same as dropping it "
                        + "without a word");
        assertFalse(result.complete(), "so the caller can tell this fragment is missing an edge it knows about");
    }

    // ---- the "server" ----------------------------------------------------------------------------------------

    private static final class CountingFetcher implements PartitionProxyResolver.Fetcher {
        int calls;

        @Override
        public Optional<PartitionRead> partitionHolding(String projectId, VersionId version,
                                                        ModelElementId member) {
            calls++;
            assertEquals(P, projectId);
            assertEquals(V, version);
            // Any member addresses its partition -- step 2's widening, which exists for exactly this caller.
            String name = member.value();
            if (name.equals("release-1") || name.startsWith("r1-")) {
                return Optional.of(new PartitionRead(ModelElementId.fromString("release-1"),
                        "c=contains,releases;f=releases;w=2", partitionOf("release-1"), 20));
            }
            return Optional.empty();
        }
    }

    // ---- fixtures --------------------------------------------------------------------------------------------

    /** One release and its two tracks; release-0 also points at release-1, which is NOT in this partition. */
    private static Project partitionOf(String release) {
        InMemoryProject project = new InMemoryProject();
        ModelElement r = ModelElement.create(id(release), "Release");
        r.setAttribute("title", release.equals("release-0") ? "release zero" : "release one");
        project.addElement(r);
        String tag = release.equals("release-0") ? "r0" : "r1";
        for (int t = 0; t < 2; t++) {
            ModelElement track = ModelElement.create(id(tag + "-t" + t), "Track");
            track.setAttribute("title", "track " + t);
            project.addElement(track);
            r.references("contains").add(id(tag + "-t" + t));
        }
        if (release.equals("release-0")) {
            r.references("sequel").add(id("release-1"));
        }
        return project;
    }

    /** release-0's partition, pointing at release-1 and two of its tracks: three edges, one neighbour. */
    private static Project wideFragment() {
        InMemoryProject project = (InMemoryProject) partitionOf("release-0");
        ModelElement r = project.elementForReading(id("release-0"));
        r.references("picks").add(id("r1-t0"));
        r.references("picks").add(id("r1-t1"));
        return project;
    }

    private static Project abstractEdgeFragment() {
        InMemoryProject project = new InMemoryProject();
        ModelElement r = ModelElement.create(id("release-0"), "Release");
        project.addElement(r);
        r.references("anything").add(id("elsewhere"));
        return project;
    }

    private static EPackage metamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = f.createEPackage();
        pkg.setName("music");
        pkg.setNsPrefix("music");
        pkg.setNsURI("http://example.com/music");

        EClass track = f.createEClass();
        track.setName("Track");
        EAttribute trackTitle = f.createEAttribute();
        trackTitle.setName("title");
        trackTitle.setEType(EcorePackage.Literals.ESTRING);
        track.getEStructuralFeatures().add(trackTitle);

        EClass release = f.createEClass();
        release.setName("Release");
        EAttribute title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        release.getEStructuralFeatures().add(title);

        EReference contains = f.createEReference();
        contains.setName("contains");
        contains.setEType(track);
        contains.setUpperBound(-1);
        contains.setContainment(true);
        release.getEStructuralFeatures().add(contains);

        EReference sequel = f.createEReference();
        sequel.setName("sequel");
        sequel.setEType(release);
        release.getEStructuralFeatures().add(sequel);

        EReference picks = f.createEReference();
        picks.setName("picks");
        picks.setEType(track);
        picks.setUpperBound(-1);
        release.getEStructuralFeatures().add(picks);

        pkg.getEClassifiers().add(track);
        pkg.getEClassifiers().add(release);
        return pkg;
    }

    /** A metamodel whose outbound reference is typed by an abstract class, so no proxy can be made. */
    private static EPackage metamodelWithAbstractTarget() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = f.createEPackage();
        pkg.setName("abs");
        pkg.setNsPrefix("abs");
        pkg.setNsURI("http://example.com/abs");

        EClass thing = f.createEClass();
        thing.setName("Thing");
        thing.setAbstract(true);

        EClass release = f.createEClass();
        release.setName("Release");
        EReference anything = f.createEReference();
        anything.setName("anything");
        anything.setEType(thing);
        release.getEStructuralFeatures().add(anything);

        pkg.getEClassifiers().add(thing);
        pkg.getEClassifiers().add(release);
        return pkg;
    }

    private static ResourceSet resourceSet() {
        ResourceSet set = new ResourceSetImpl();
        set.getResourceFactoryRegistry().getExtensionToFactoryMap()
                .put("*", new XMIResourceFactoryImpl());
        return set;
    }

    private static XMIResource resource(ResourceSet set, String name) {
        return (XMIResource) set.createResource(org.eclipse.emf.common.util.URI.createURI("mem:/" + name + ".xmi"));
    }

    private static EObject byId(XMIResource resource, String id) {
        EObject found = resource.getEObject(id);
        assertTrue(found != null, "no element '" + id + "' in the resource");
        return found;
    }

    private static EReference reference(EObject eo, String name) {
        return (EReference) eo.eClass().getEStructuralFeature(name);
    }

    private static EAttribute attribute(EObject eo, String name) {
        return (EAttribute) eo.eClass().getEStructuralFeature(name);
    }

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }
}
