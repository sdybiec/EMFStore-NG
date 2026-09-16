package com.humanfactor.emf.repository.it.integrity;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.integrity.ContainmentAcyclicConstraint;
import com.humanfactor.emf.repository.integrity.IntegrityChecker;
import com.humanfactor.emf.repository.integrity.IntegrityViolation;
import com.humanfactor.emf.repository.integrity.SingleContainerConstraint;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.server.SoftConflictService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The two containment invariants (spec §8.5), over materialized state: an element is contained at most once,
 * and containment has no cycles.
 *
 * <h2>Why state and not an operation pair</h2>
 * Both violations are produced by merges in which <em>no operation is wrong and no pair of operations is
 * wrong</em>. Two actors each move one element to a new parent — legal apart, two containers together. Two
 * actors each reparent one element — legal apart, a cycle together. Operation-pair grading is structurally
 * unable to see either, which is the same argument {@code KeyedUniquenessConstraint} makes for the duplicate
 * that arrives across separate commits, and the reason these are constraints rather than strategy rules.
 */
class ContainmentInvariantsTest {

    private static final ModelElementId A = ModelElementId.fromString("a");
    private static final ModelElementId B = ModelElementId.fromString("b");
    private static final ModelElementId CHILD = ModelElementId.fromString("child");
    private static final ModelElementId ROOT = ModelElementId.fromString("root");
    private static final LogMessage LOG = new LogMessage("u", Instant.EPOCH, "m");

    /** Declares every feature these fixtures use for containment, so each path is genuinely a containment edge. */
    private static final ContainmentPolicy OWNS =
            ContainmentPolicy.of(java.util.Set.of("owns", "content", "byIsbn", "byOwner", "alsoOwns"));

    private static InMemoryModelElement node(ModelElementId id) {
        return new InMemoryModelElement(id, "Node");
    }

    private static List<IntegrityViolation> singleContainer(InMemoryProject project) {
        return new SingleContainerConstraint(OWNS).check(project);
    }

    private static List<IntegrityViolation> acyclic(InMemoryProject project) {
        return new ContainmentAcyclicConstraint(OWNS).check(project);
    }

    // ---- single container ------------------------------------------------------

    @Test
    void twoParentsOwningOneChildIsAViolation() {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement a = node(A);
        a.references("owns").add(CHILD);
        InMemoryModelElement b = node(B);
        b.references("owns").add(CHILD);
        p.addElement(a);
        p.addElement(b);
        p.addElement(node(CHILD));

        List<IntegrityViolation> violations = singleContainer(p);
        assertEquals(1, violations.size(), "one child with two containers is one violation");
        assertEquals("single-container", violations.get(0).constraint());
        assertTrue(violations.get(0).message().contains("contained 2 times"), violations.get(0).message());
        assertEquals(List.of(CHILD, A, B), violations.get(0).elements(),
                "the child first, then every parent claiming it — a reviewer needs all three to decide");
    }

    /**
     * Occurrences, not distinct parents. This is the case that separates the rule here from
     * {@code KeyedUniquenessConstraint}, which counts distinct elements precisely so a repeat is <em>not</em> a
     * duplicate. One child listed twice under one feature is two containers, not one.
     */
    @Test
    void oneParentListingAChildTwiceIsAlsoAViolation() {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement a = node(A);
        a.references("owns").add(CHILD);
        a.references("owns").add(CHILD);
        p.addElement(a);
        p.addElement(node(CHILD));

        assertEquals(1, singleContainer(p).size(),
                "a containment list holding the same child twice owns it twice; EMF cannot represent that, so "
                        + "it arrives only from a merge or a hand-built package — which is what this checks");
    }

    /**
     * The four-path roster, in the shape {@code DanglingThroughEveryPathTest} established. A containment walk has
     * the same four structures to read and the same way to get it wrong — that test exists because a previous
     * "every edge" walker read references alone and three of four paths went silent.
     */
    @Test
    void aSecondContainerIsCountedThroughEveryEdgeKind() {
        assertSecondContainerFlagged("reference", e -> e.references("alsoOwns").add(CHILD));
        assertSecondContainerFlagged("feature-map entry",
                e -> e.featureMap("content").add(FeatureMapEntry.ref("held", CHILD)));
        assertSecondContainerFlagged("map value", e -> e.mapValues("byIsbn").put("isbn-1", MapValue.ref(CHILD)));
        assertSecondContainerFlagged("map key", e -> e.mapValues("byOwner").put(CHILD, MapValue.datatype("v")));
    }

    private static void assertSecondContainerFlagged(String via, Consumer<InMemoryModelElement> wire) {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement a = node(A);
        a.references("owns").add(CHILD); // the first container, always a plain reference
        p.addElement(a);
        InMemoryModelElement b = node(B);
        wire.accept(b);                  // the second, through the path under test
        p.addElement(b);
        p.addElement(node(CHILD));

        List<IntegrityViolation> violations = singleContainer(p);
        assertEquals(1, violations.size(),
                "a second container held as a " + via + " must be counted; a walk reading allReferences() alone "
                        + "calls this state clean");
        assertTrue(violations.get(0).message().contains(via),
                "the message must name the path, so the reader knows where the second container lives: "
                        + violations.get(0).message());
    }

    // ---- acyclicity ------------------------------------------------------------

    @Test
    void aContainmentCycleIsReported() {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement a = node(A);
        a.references("owns").add(B);
        InMemoryModelElement b = node(B);
        b.references("owns").add(A);
        p.addElement(a);
        p.addElement(b);

        List<IntegrityViolation> violations = acyclic(p);
        assertEquals(1, violations.size(), "one loop, reported once however many nodes it is entered from");
        assertEquals("containment-acyclic", violations.get(0).constraint());
        assertTrue(violations.get(0).message().contains("containment cycle"), violations.get(0).message());
    }

    /**
     * The discriminator between acyclicity and reachability, and the reason there is no third constraint called
     * "every element is reachable from a root". Here everything <em>is</em> reachable from {@code root} and there
     * is still a cycle: the loop is hung off the root rather than isolated by it. A reachability check would call
     * this state clean, so acyclicity is the strictly stronger property — and, being stronger, it implies
     * reachability and makes the second check redundant rather than missing.
     */
    @Test
    void aCycleHungOffARootIsStillACycle() {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement root = node(ROOT);
        root.references("owns").add(A);
        InMemoryModelElement a = node(A);
        a.references("owns").add(B);
        InMemoryModelElement b = node(B);
        b.references("owns").add(A);
        p.addElement(root);
        p.addElement(a);
        p.addElement(b);

        assertEquals(1, acyclic(p).size(),
                "every element here is reachable from root, so a reachability oracle would pass this — the cycle "
                        + "a <-> b is exactly what it cannot see");
    }

    @Test
    void anElementContainingItselfIsACycle() {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement a = node(A);
        a.references("owns").add(A);
        p.addElement(a);

        assertEquals(1, acyclic(p).size());
    }

    @Test
    void aWellFormedTreeIsClean() {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement root = node(ROOT);
        root.references("owns").add(A);
        root.references("owns").add(B);
        InMemoryModelElement a = node(A);
        a.references("owns").add(CHILD);
        p.addElement(root);
        p.addElement(a);
        p.addElement(node(B));
        p.addElement(node(CHILD));

        assertTrue(singleContainer(p).isEmpty(), "each element has exactly one container");
        assertTrue(acyclic(p).isEmpty(), "and the containment graph is a tree");
    }

    // ---- the stated limits -----------------------------------------------------

    /**
     * An element whose parent was deleted has no container, which makes it a <b>root</b> — and a root is legal.
     * Neither invariant catches it, and no invariant over a single state can: nothing in this project
     * distinguishes "never contained" from "contained until a moment ago". Pinned as a test so the limit is a
     * recorded decision rather than an assumption someone makes later about what these constraints cover.
     */
    @Test
    void anElementLeftBehindByADeletedParentIsNotAViolation() {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement a = node(A);
        a.references("owns").add(CHILD);
        p.addElement(a);
        p.addElement(node(CHILD));
        p.removeElement(A); // the parent goes; the child stays

        assertTrue(singleContainer(p).isEmpty(), "the child now has no container, which is what a root looks like");
        assertTrue(acyclic(p).isEmpty());
    }

    /** The neutral policy declares no containment, so there are no edges and both constraints are inert. */
    @Test
    void theDefaultPolicyMakesBothConstraintsInert() {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement a = node(A);
        a.references("owns").add(B);
        InMemoryModelElement b = node(B);
        b.references("owns").add(A);
        p.addElement(a);
        p.addElement(b);

        ContainmentPolicy none = ContainmentPolicy.defaults();
        assertTrue(new SingleContainerConstraint(none).check(p).isEmpty());
        assertTrue(new ContainmentAcyclicConstraint(none).check(p).isEmpty(),
                "an undeclared feature is a cross-reference, and a cross-reference cycle is ordinary");
    }

    // ---- reachable where it has to be ------------------------------------------

    /**
     * The constraints in the venue that runs them: the server's soft-conflict path, over a state reached by
     * real commits through a real {@code VersioningEngine} rather than a hand-built project.
     *
     * <p><b>What this does not show.</b> The checker is constructed here, so this says the constraints work when a
     * caller installs them — not that any deployment does.
     *
     * <p>There is now a supported way to install them on the client side: {@code ConflictSurface.withContainment}
     * puts both on the soft-warning path, and {@code ControllerSyncGateway.withContainment} is the kit's route to
     * it. What has <em>not</em> changed is the reason they are opt-in there, and it is the same reason
     * {@code KeyedUniquenessConstraint} is absent from {@code ConflictSurface}'s default checker: the policy has to
     * come from a metamodel, and under {@code defaults()} both are inert, so putting them on the no-arg path would
     * add a control that is reached on every inbox and checks nothing. That is the §2.3 shape from this
     * repository's own readiness audit, and the seam takes a policy rather than a flag so that a caller without a
     * metamodel gets no theatre.
     *
     * <p>The <b>server</b> side below constructs its checker per call, and that is now a property of this test
     * rather than of the product: {@code ServerLauncher} builds one {@link IntegrityChecker} and hands it to the
     * single {@link SoftConflictService} a booted node holds, reachable both from the scheduled sweep
     * ({@code vellum.soft-conflicts.interval}) and from the operator's on-demand check. What that composition
     * installs is asserted by {@code TheServerChecksModelIntegrityTest}, which goes through the launcher's own
     * builder so that changing what ships changes the test; this one stays a statement about the constraints
     * themselves.
     *
     * <p>The containment half of it remains conditional on the operator declaring feature names, for the reason
     * given above: the server stores metamodels as opaque bytes and cannot read {@code isContainment()} itself.
     * Undeclared, these two constraints are installed and inert there exactly as they are under
     * {@code defaults()} here.
     */
    @Test
    void theServerSurfacesThemOverACommittedHead() {
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider());
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(A, "Node"));
        initial.addElement(ModelElement.create(B, "Node"));
        initial.addElement(ModelElement.create(CHILD, "Node"));
        engine.share("proj", initial, LOG);

        // Two commits, each legal alone: a gains the child, then b gains the same child.
        engine.commit("proj", new ChangePackage(List.of(owns(A, CHILD)), LOG), LOG);
        Version head = engine.commit("proj", new ChangePackage(List.of(owns(B, CHILD)), LOG), LOG);

        SoftConflictService service = new SoftConflictService(engine,
                new IntegrityChecker(new SingleContainerConstraint(OWNS), new ContainmentAcyclicConstraint(OWNS)));

        List<IntegrityViolation> atHead = service.checkVersion("proj", head.id());
        assertEquals(1, atHead.size(), "the materialized head has one child with two containers");
        assertEquals("single-container", atHead.get(0).constraint());
        assertEquals(1, service.checkBranchHead("proj", Branch.DEFAULT).size());
    }

    private static AbstractOperation owns(ModelElementId parent, ModelElementId child) {
        return new MultiReferenceOperation(parent, "owns", true, 0, List.of(child));
    }
}
