package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.projection.GuardedReplica;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What option C does beyond satisfying the shared contract, stated as the mirror image of option D's tests: it
 * <em>rebuilds</em> where {@link LiveEmfProjection} <em>applies</em>, and it derives on <b>read</b> rather than on
 * advance. Those two properties are the entire difference between the options, and each is pinned by an assertion
 * whose opposite is the assertion made about option D.
 */
class LazyEmfProjectionTest {

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final EPackage metamodel =
            mapper.loadMetamodel(mapper.newResourceSet(), EmfProjectionContract.ecoreUri()).get(0);
    private final InMemoryProject replica = new InMemoryProject();

    LazyEmfProjectionTest() {
        for (int i = 0; i < 3; i++) {
            InMemoryModelElement e = new InMemoryModelElement(ModelElementId.fromString("e" + i), "Entry");
            e.setAttribute("name", "Name" + i);
            replica.addElement(e);
        }
    }

    private LazyEmfProjection projection() {
        return new LazyEmfProjection(replica, metamodel, VersionId.of("v1"), mapper);
    }

    private static List<AbstractOperation> rename(String id, String from, String to) {
        return List.of(new AttributeOperation(ModelElementId.fromString(id), "name", from, to));
    }

    private void applyToReplica(List<AbstractOperation> span) {
        for (AbstractOperation op : span) {
            op.apply(replica);
        }
    }

    private String nameIn(XMIResource resource, String id) {
        EObject eo = resource.getEObject(id);
        EStructuralFeature name = eo.eClass().getEStructuralFeature("name");
        return (String) eo.eGet(name);
    }

    @Test
    void theProjectionIsBuiltFromTheReplicaAndTypedAgainstTheMetamodel() {
        LazyEmfProjection projection = projection();
        assertEquals("Name0", nameIn(projection.projection(), "e0"));
        assertEquals("Entry", projection.projection().getEObject("e0").eClass().getName());
        assertEquals(VersionId.of("v1"), projection.version(),
                "a projection over a replica at a version is stamped with it, not left null");
    }

    /** The cache half: two reads at the same version must not materialize the model twice. */
    @Test
    void readingTwiceWithoutAnAdvanceReturnsTheSameResource() {
        LazyEmfProjection projection = projection();
        assertSame(projection.projection(), projection.projection());
    }

    /**
     * The rebuild half, and the exact inverse of option D's {@code spansAreAppliedIncrementally}: there, the
     * resource identity must be unchanged because a new object would mean it had stopped being incremental. Here
     * it must change, because an unchanged one would mean it had stopped rebuilding — and was therefore serving a
     * model nothing had updated.
     */
    @Test
    void anAdvanceDiscardsTheModelAndTheNextReadBuildsAFreshOne() {
        LazyEmfProjection projection = projection();
        XMIResource before = projection.projection();

        applyToReplica(rename("e0", "Name0", "Renamed"));
        projection.onAdvanced(VersionId.of("v2"), rename("e0", "Name0", "Renamed"));

        XMIResource after = projection.projection();
        assertNotSame(before, after, "an advance must discard the cached model, not keep serving it");
        assertEquals("Renamed", nameIn(after, "e0"));
        assertEquals(VersionId.of("v2"), projection.version());
    }

    /**
     * Derivation happens on <b>read</b>, not on advance — which is what makes this option skip versions nobody
     * looks at. Proved without counting anything: the replica is moved again <em>after</em> the advance, and the
     * first read afterwards reflects that later change too. A projection that had materialized during
     * {@code onAdvanced} could not possibly show it.
     */
    @Test
    void theModelIsMaterializedOnReadRatherThanOnAdvance() {
        LazyEmfProjection projection = projection();
        projection.projection(); // materialize once, so the next build is unambiguously a rebuild

        applyToReplica(rename("e1", "Name1", "AtV2"));
        projection.onAdvanced(VersionId.of("v2"), rename("e1", "Name1", "AtV2"));

        // The replica moves again before anyone reads. In a follower this is a second commit arriving before the
        // first was ever observed — the case option C exists to make free.
        applyToReplica(rename("e2", "Name2", "AfterTheAdvance"));

        assertEquals("AfterTheAdvance", nameIn(projection.projection(), "e2"),
                "the read materialized from the replica as it stands, so it must include the later change");
    }

    /**
     * The same injury that makes option D serve a <em>wrong</em> answer makes this one serve an <em>old</em> one,
     * and the difference is the whole safety argument for option C.
     *
     * <p>Invalidation here is driven by the version stamp, not by watching the replica — so a projection that is
     * never told about a span does not notice it either. What it keeps serving, though, is a coherent
     * materialization of the version it last heard about, with {@link LazyEmfProjection#version()} still naming
     * that version. Option D in the same position serves a hybrid: some elements advanced, some not, a state the
     * model was never in. Stale and visibly so, against wrong and silent.
     */
    @Test
    void aMissedSpanLeavesThisProjectionStaleRatherThanWrong() {
        LazyEmfProjection projection = projection();
        projection.projection();

        applyToReplica(rename("e2", "Name2", "OnlyInTheReplica")); // ...and the projection is never told.

        assertTrue(projection.verify().isEmpty(),
                "nothing is retained across an advance, so there is no drift for verify() to find");
        assertEquals("Name2", nameIn(projection.projection(), "e2"),
                "it keeps serving the version it last heard about — every element of it, consistently");
        assertEquals(VersionId.of("v1"), projection.version(), "and says which version that is");

        projection.onAdvanced(VersionId.of("v2"), rename("e2", "Name2", "OnlyInTheReplica"));
        assertEquals("OnlyInTheReplica", nameIn(projection.projection(), "e2"),
                "being told is what moves it, and one read afterwards is fully correct");
    }

    @Test
    void registeringWithAGuardedReplicaKeepsTheProjectionInStep() throws Exception {
        GuardedReplica guarded = new GuardedReplica(replica, VersionId.of("v1"));
        LazyEmfProjection projection = guarded.registerNew(
                model -> new LazyEmfProjection(model, metamodel, guarded.version(), mapper));

        guarded.advance(VersionId.of("v2"), rename("e0", "Name0", "Together"));

        assertEquals("Together", nameIn(guarded.readProjection(projection), "e0"));
        assertEquals(VersionId.of("v2"), projection.version());
    }
}
