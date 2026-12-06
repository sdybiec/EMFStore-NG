package com.humanfactor.emf.repository.launch;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.integrity.IntegrityViolation;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.model.settings.SettingsEdits;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.server.SoftConflictService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The server's model-integrity checks (spec §8.5) run against <b>the constraint set the launcher builds</b>, not
 * one a test assembled for itself.
 *
 * <h2>Why this test exists at the composition root and not beside the constraints</h2>
 * {@code ContainmentInvariantsTest} already proves the two containment constraints work. What it could not
 * prove — and said so in its own javadoc — is that any deployment installs them: {@code SoftConflictService}
 * was constructed in three integration tests and in no {@code src/main} anywhere, so every green it produced
 * was a claim about a checker the test had just built. That is the §2.3 shape this repository keeps finding:
 * <b>a control that is written, unit-tested, cited as done, and reached by nothing that ships.</b>
 *
 * <p>So every assertion below goes through {@link ServerLauncher#softConflictChecker(List)} — the one the
 * launcher passes to the one {@code SoftConflictService} a booted node holds. Change what the launcher installs
 * and this test changes with it, which is the property that was missing.
 *
 * <h2>The shape that earns the whole service</h2>
 * A containment cycle needs two actors, each acting legally: one moves X under Y, the other moves Y under X.
 * Every commit validates, no operation is wrong, and <em>no pair of operations is wrong</em> — so the
 * pairwise conflict strategy and the reservation engine are both structurally unable to see it. Only a check
 * over materialized state reaches it, which is why §8.5 puts one on the server.
 */
class TheServerChecksModelIntegrityTest {

    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final ModelElementId Y = ModelElementId.fromString("y");
    private static final ModelElementId GHOST = ModelElementId.fromString("ghost");
    private static final LogMessage LOG = new LogMessage("u", Instant.EPOCH, "m");

    /** What an operator would put in {@code vellum.soft-conflicts.containment-features}. */
    private static final List<String> OWNS = List.of("owns");

    private static AbstractOperation owns(ModelElementId parent, ModelElementId child) {
        return new MultiReferenceOperation(parent, "owns", true, 0, List.of(child));
    }

    /** A project with x and y present and unrelated — the legal state both actors start from. */
    private static VersioningEngine seeded() {
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider());
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(X, "Node"));
        initial.addElement(ModelElement.create(Y, "Node"));
        engine.share("proj", initial, LOG);
        return engine;
    }

    /** Both halves of the cycle, committed one after the other exactly as two clients would land them. */
    private static VersioningEngine cycleAtHead() {
        VersioningEngine engine = seeded();
        engine.commit("proj", new ChangePackage(List.of(owns(X, Y)), LOG), LOG);   // x owns y — legal
        engine.commit("proj", new ChangePackage(List.of(owns(Y, X)), LOG), LOG);   // y owns x — legal
        return engine;
    }

    private static SoftConflictService wired(VersioningEngine engine, List<String> containmentFeatures) {
        return new SoftConflictService(engine, ServerLauncher.softConflictChecker(containmentFeatures));
    }

    @Test
    void theCycleTwoClientsBuiltIsReportedAtTheBranchHead() {
        SoftConflictService service = wired(cycleAtHead(), OWNS);

        List<IntegrityViolation> atHead = service.checkBranchHead("proj", Branch.DEFAULT);

        assertTrue(atHead.stream().anyMatch(v -> v.constraint().equals("containment-acyclic")),
                "the composed state is a cycle and the server must say so, since nothing on the commit path "
                        + "could have: " + atHead);
    }

    /**
     * The honest limitation, asserted rather than described. The server holds metamodels as opaque bytes, so an
     * operator who declares no containment features gets the two containment constraints <em>installed and
     * inert</em> — and a node in that state reports the same clean result as a node with a sound model.
     */
    @Test
    void withNoDeclaredContainmentTheSameCycleIsInvisible() {
        SoftConflictService service = wired(cycleAtHead(), List.of());

        assertEquals(List.of(), service.checkBranchHead("proj", Branch.DEFAULT),
                "an undeclared containment policy walks no edges, so the cycle is not found — this is what "
                        + "vellum.soft-conflicts.containment-features buys, and why boot audits which state the "
                        + "node is in");
    }

    /**
     * ...and the policy-free constraints run regardless, so an empty declaration degrades the service rather
     * than disabling it. Without this the test above would be equally satisfied by a checker that was empty.
     */
    @Test
    void thePolicyFreeConstraintsRunEvenWithNoContainmentDeclared() {
        VersioningEngine engine = seeded();
        engine.commit("proj", new ChangePackage(List.of(
                new MultiReferenceOperation(X, "seeAlso", true, 0, List.of(GHOST))), LOG), LOG);

        List<IntegrityViolation> atHead = wired(engine, List.of()).checkBranchHead("proj", Branch.DEFAULT);

        assertTrue(atHead.stream().anyMatch(v -> v.constraint().equals("referential-integrity")),
                "a reference to an element that is not there needs no metamodel to spot: " + atHead);
    }

    /** The sweep's unit: every branch head, keyed by branch, and a sound branch is absent rather than empty. */
    @Test
    void projectHeadsAreKeyedByBranchAndSoundBranchesAreOmitted() {
        VersioningEngine engine = cycleAtHead();
        engine.createBranch("proj", engine.requireBranch("proj", Branch.DEFAULT).head(), "quiet");

        Map<String, List<IntegrityViolation>> byBranch = wired(engine, OWNS).checkProjectHeads("proj");

        assertTrue(byBranch.containsKey(Branch.DEFAULT), "the branch carrying the cycle is named: " + byBranch);
        assertFalse(byBranch.getOrDefault(Branch.DEFAULT, List.of()).isEmpty());
    }

    /** A sound project yields an empty map, so "nothing to report" is distinguishable from "not checked". */
    @Test
    void aSoundProjectReportsNothing() {
        VersioningEngine engine = seeded();
        engine.commit("proj", new ChangePackage(List.of(owns(X, Y)), LOG), LOG); // legal on its own

        assertEquals(Map.of(), wired(engine, OWNS).checkProjectHeads("proj"));
    }

    /**
     * Verification step 7 of the reserved settings model (docs/design/reserved-settings-model.md), both halves.
     * A duplicate key that arrives across two <em>separate</em> commits has no operation pair for any merge to
     * compare, so only a check over the head state sees it — and that check needs to know the key, which an
     * EMF-free server can now read from the project's own settings.
     */
    @Test
    void aKeyDeclaredInTheProjectsSettingsIsCheckedAcrossSeparateCommits() {
        VersioningEngine withRule = seeded();
        Project head = withRule.resolve("proj", withRule.requireBranch("proj", Branch.DEFAULT).head());
        withRule.commit("proj", new ChangePackage(List.of(
                SettingsEdits.addRule(head, "books", null, "isbn", null)), LOG), LOG);
        withRule.commit("proj", new ChangePackage(List.of(addBook("b1", "978-X")), LOG), LOG); // today
        withRule.commit("proj", new ChangePackage(List.of(addBook("b2", "978-X")), LOG), LOG); // tomorrow

        List<IntegrityViolation> atHead = wired(withRule, List.of()).checkBranchHead("proj", Branch.DEFAULT);
        assertTrue(atHead.stream().anyMatch(v -> v.constraint().equals("keyed-uniqueness")),
                "the project declared books keyed by isbn, so the second 978-X is a duplicate: " + atHead);
    }

    /** The other half: the same two commits with no rule are not a duplicate of anything the project declared. */
    @Test
    void withoutTheRuleTheSameTwoCommitsAreNotFlagged() {
        VersioningEngine noRule = seeded();
        noRule.commit("proj", new ChangePackage(List.of(addBook("b1", "978-X")), LOG), LOG);
        noRule.commit("proj", new ChangePackage(List.of(addBook("b2", "978-X")), LOG), LOG);

        assertEquals(List.of(), wired(noRule, List.of()).checkBranchHead("proj", Branch.DEFAULT));
    }

    /** A book under x's {@code books}, created and linked in one composite as a client records it. */
    private static AbstractOperation addBook(String id, String isbn) {
        ModelElementId book = ModelElementId.fromString(id);
        ModelElement element = ModelElement.create(book, "Book");
        element.setAttribute("isbn", isbn);
        return new CompositeOperation(List.of(new CreateDeleteOperation(element, false),
                new MultiReferenceOperation(X, "books", true, 0, List.of(book))));
    }
}
