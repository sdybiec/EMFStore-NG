package com.humanfactor.emf.repository.launch;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.integrity.IntegrityViolation;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.PublishedPolicyAudit;
import com.humanfactor.emf.repository.server.SoftConflictService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A containment policy <b>published at share time</b> is what the server checks against — so the two-actor cycle
 * is found on a node whose operator configured nothing.
 *
 * <h2>The gap this closes</h2>
 * Wiring {@code SoftConflictService} made the check run; it did not make it <em>see</em> anything. The two
 * containment constraints need the feature names holding parent→child edges, the authoritative source is
 * {@code EReference.isContainment()}, and the server cannot read it — metamodels are opaque {@code .ecore} bytes
 * here so that only {@code repository-clientkit-emf} depends on EMF. So the names came from
 * {@code vellum.soft-conflicts.containment-features}, and a node that enabled the sweep and declared nothing ran
 * checks that walked no edges and reported every project clean.
 *
 * <p>The client already derives the set to build its own policy. Publishing it at share time moves the answer to
 * where the question is asked, and leaves the server still not parsing a metamodel.
 *
 * <h2>Why the fallback is kept rather than deleted</h2>
 * A project shared before publishing existed has no published policy, and there is nothing to migrate it from —
 * the metamodel that would say is opaque. So the configured set remains, and the rule is that the specific
 * answer wins where it exists. Both directions are asserted below, because a precedence that is only tested in
 * one direction is a coin toss that happened to land right.
 */
class APublishedContainmentPolicyIsWhatTheServerChecksTest {

    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final ModelElementId Y = ModelElementId.fromString("y");
    private static final LogMessage LOG = new LogMessage("u", Instant.EPOCH, "m");

    /** What a client derives from a metamodel whose containment reference is named {@code owns}. */
    private static final String PUBLISHED = "owns";

    private record Node(InMemoryPersistenceProvider provider, VersioningEngine engine, RepositoryService service) { }

    private static Node node() {
        InMemoryPersistenceProvider provider = new InMemoryPersistenceProvider();
        VersioningEngine engine = new VersioningEngine(provider);
        return new Node(provider, engine, new RepositoryService(engine));
    }

    private static InMemoryProject seed() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(X, "Node"));
        p.addElement(ModelElement.create(Y, "Node"));
        return p;
    }

    /** Two commits, each legal alone, composing into a cycle at the head. */
    private static void buildTheCycle(VersioningEngine engine) {
        engine.commit("proj", new ChangePackage(
                List.of(new MultiReferenceOperation(X, "owns", true, 0, List.of(Y))), LOG), LOG);
        engine.commit("proj", new ChangePackage(
                List.of(new MultiReferenceOperation(Y, "owns", true, 0, List.of(X))), LOG), LOG);
    }

    /** The service a booted node builds: per-project policy, published first, configured as fallback. */
    private static SoftConflictService wired(Node node, List<String> configured) {
        return new SoftConflictService(node.engine(), projectId -> ServerLauncher.softConflictChecker(
                ServerLauncher.containmentFor(node.provider(), projectId, configured)));
    }

    @Test
    void theCycleIsFoundWithNothingConfiguredBecauseTheClientPublishedThePolicy() {
        Node node = node();
        node.service().share("proj", seed(), LOG, null, null, PUBLISHED);
        buildTheCycle(node.engine());

        List<IntegrityViolation> atHead = wired(node, List.of()).checkBranchHead("proj", Branch.DEFAULT);

        assertTrue(atHead.stream().anyMatch(v -> v.constraint().equals("containment-acyclic")),
                "the operator declared nothing; the policy the client published at share time is what makes the "
                        + "check able to see anything: " + atHead);
    }

    /**
     * The control, and without it the test above proves nothing: the SAME node, the SAME history, sharing
     * without publishing, finds the cycle invisible. That is the state every project was in before this.
     */
    @Test
    void withoutAPublishedPolicyAndNothingConfiguredTheSameCycleIsInvisible() {
        Node node = node();
        node.service().share("proj", seed(), LOG, null, null, null);
        buildTheCycle(node.engine());

        assertEquals(List.of(), wired(node, List.of()).checkBranchHead("proj", Branch.DEFAULT),
                "an unpublished, undeclared policy walks no edges — which is exactly what made a green sweep "
                        + "mean less than it looked");
    }

    /**
     * A published vocabulary in the <b>pair form</b> is what the server checks against, and it still finds the
     * cycle — ADR 0018 phase 3's half of §7's "the richer vocabulary".
     *
     * <p>The server learns nothing about metamodels to do this: {@code Node.owns} is a string it matches
     * against {@code element.type() + "." + feature}. That is §5-B's stated property — the server stays dumb —
     * asserted at the only place it can be, which is a booted node running the real constraint over a real
     * history.
     */
    @Test
    void aPublishedPairVocabularyIsAlsoWhatTheServerChecks() {
        Node node = node();
        node.service().share("proj", seed(), LOG, null, null, "Node.owns");
        buildTheCycle(node.engine());

        List<IntegrityViolation> atHead = wired(node, List.of()).checkBranchHead("proj", Branch.DEFAULT);

        assertTrue(atHead.stream().anyMatch(v -> v.constraint().equals("containment-acyclic")),
                "a Type.feature vocabulary must reach the constraint exactly as a bare name did: " + atHead);
    }

    /**
     * And the precision reaches the server: a pair naming a different type does <em>not</em> make the edge
     * containment, so the cycle is invisible.
     *
     * <p>This is the assertion that separates phase 3 from a cosmetic change. Both elements here are
     * {@code Node}; a vocabulary that qualifies {@code owns} for some other type has said that {@code Node}
     * does not own through it, and silence in a precise vocabulary is an answer. Without this, "the server
     * accepts pairs" would be true and worth nothing.
     */
    @Test
    void andAPairNamingAnotherTypeLeavesTheSameCycleInvisible() {
        Node node = node();
        node.service().share("proj", seed(), LOG, null, null, "Folder.owns");
        buildTheCycle(node.engine());

        assertEquals(List.of(), wired(node, List.of()).checkBranchHead("proj", Branch.DEFAULT),
                "Folder.owns says nothing about a Node, and the server must not fall back to the bare name");
    }

    /**
     * The other half of ADR 0018 §7: the policy is older than the metamodel, and the node can say so.
     *
     * <p>§7 names this test as the one that "would have to cover both the richer vocabulary and 'the policy is
     * older than the metamodel'". The richer vocabulary is covered above. This is the second half, over a booted
     * node's own provider, so the audit is run against the vocabulary the node actually resolves rather than
     * against a hand-built one.
     *
     * <p>{@code Node.owns} is published; the stored metamodel knows nothing of {@code owns}. The checks keep
     * running — a stale policy is not a reason to stop checking — and the audit is what tells an operator that
     * a clean result is about a metamodel this project no longer uses.
     */
    @Test
    void aPolicyOlderThanTheMetamodelIsReportedWhileTheChecksKeepRunning() {
        Node node = node();
        node.service().share("proj", seed(), LOG, null, null, "Node.owns");
        node.provider().setMetamodelContent("proj",
                "<ecore:EPackage name=\"later\"><eClassifiers name=\"Node\"/></ecore:EPackage>"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        buildTheCycle(node.engine());

        PublishedPolicyAudit audit = PublishedPolicyAudit.of(node.provider(), "proj", List.of());

        assertTrue(audit.looksStale(), () -> "owns is gone from the metamodel: " + audit.explain());
        assertEquals(List.of("owns"), audit.namesAbsentFromTheMetamodel(),
                "Node is still there; only the feature went away");
        assertTrue(wired(node, List.of()).checkBranchHead("proj", Branch.DEFAULT).stream()
                        .anyMatch(v -> v.constraint().equals("containment-acyclic")),
                "and a stale policy still checks what it declares -- reporting it is not refusing to run it");
    }

    /** A project shared before publishing existed still gets checked, from the node's configured set. */
    @Test
    void anUnpublishedProjectFallsBackToTheConfiguredSet() {
        Node node = node();
        node.service().share("proj", seed(), LOG, null, null, null);
        buildTheCycle(node.engine());

        List<IntegrityViolation> atHead = wired(node, List.of("owns")).checkBranchHead("proj", Branch.DEFAULT);

        assertTrue(atHead.stream().anyMatch(v -> v.constraint().equals("containment-acyclic")),
                "the configured set has to keep working, or this change breaks every project shared before it: "
                        + atHead);
    }

    /**
     * ...and the published policy WINS over the configured one, rather than merely filling a hole. The node is
     * configured with a feature this project does not use, which would find nothing; the published policy names
     * the real one.
     */
    @Test
    void thePublishedPolicyOverridesAConfiguredSetThatDoesNotFitThisProject() {
        Node node = node();
        node.service().share("proj", seed(), LOG, null, null, PUBLISHED);
        buildTheCycle(node.engine());

        List<IntegrityViolation> atHead =
                wired(node, List.of("chapters")).checkBranchHead("proj", Branch.DEFAULT);

        assertTrue(atHead.stream().anyMatch(v -> v.constraint().equals("containment-acyclic")),
                "a node serving several metamodels has one configured set and many right answers; the project's "
                        + "own published policy must win: " + atHead);
    }

    /** Two projects, two metamodels, one node — each checked against its own published vocabulary. */
    @Test
    void twoProjectsOnOneNodeAreEachCheckedAgainstTheirOwnPolicy() {
        Node node = node();
        node.service().share("owns-project", seed(), LOG, null, null, "owns");
        node.service().share("parts-project", seed(), LOG, null, null, "parts");
        node.engine().commit("owns-project", new ChangePackage(
                List.of(new MultiReferenceOperation(X, "owns", true, 0, List.of(Y))), LOG), LOG);
        node.engine().commit("owns-project", new ChangePackage(
                List.of(new MultiReferenceOperation(Y, "owns", true, 0, List.of(X))), LOG), LOG);
        node.engine().commit("parts-project", new ChangePackage(
                List.of(new MultiReferenceOperation(X, "owns", true, 0, List.of(Y))), LOG), LOG);
        node.engine().commit("parts-project", new ChangePackage(
                List.of(new MultiReferenceOperation(Y, "owns", true, 0, List.of(X))), LOG), LOG);

        SoftConflictService service = wired(node, List.of());

        assertTrue(service.checkBranchHead("owns-project", Branch.DEFAULT).stream()
                        .anyMatch(v -> v.constraint().equals("containment-acyclic")),
                "the project whose policy names `owns` sees its own cycle");
        assertEquals(List.of(), service.checkBranchHead("parts-project", Branch.DEFAULT),
                "and the project whose policy names `parts` does not, because an `owns` edge is not containment "
                        + "there — which is the whole reason the checker is built per project rather than per node");
    }
}
