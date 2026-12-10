package com.humanfactor.emf.repository.it.torture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.conflict.ConflictDetector;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.conflict.ConflictResult;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.conflict.ReservationConflictDetector;
import com.humanfactor.emf.repository.conflict.Severity;
import com.humanfactor.emf.repository.integrity.ContainmentAcyclicConstraint;
import com.humanfactor.emf.repository.integrity.IntegrityConstraint;
import com.humanfactor.emf.repository.integrity.IntegrityViolation;
import com.humanfactor.emf.repository.integrity.SingleContainerConstraint;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.it.integrity.WellFormedness;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The headline correctness check (design note §"Option 4 — the oracle"): after every actor has drained, each
 * actor's local {@link Project} must equal a fresh checkout of the server head, and therefore each other. Because
 * the server linearizes commits into a single contiguous history, that converged state is exactly the serial replay
 * of the accepted change packages — so equality-to-head is the convergence invariant. {@code InMemoryProject} has
 * value equality, so {@code assertEquals} compares whole-model state.
 *
 * <p>The richer oracle layers the design note enumerates are asserted here too, on the real operations each run
 * produced: the <b>INV-1</b> server invariant (the accepted version chain is a contiguous, single-parent, strictly
 * increasing history — {@link #assertContiguousHistory}), the <b>algebra axiom</b> {@code (o⁻¹)⁻¹ = o} per committed
 * operation ({@link #assertReverseIsDeterministic}), and <b>detector self-agreement</b> (the conflict detector is
 * symmetric and its reservation-indexed, brute-force, and pairwise strategies agree — {@link #assertDetectorSelfAgreement}).
 * Every substrate tier and both schedulers route through {@link #assertConverged}, so all of them exercise every layer.
 */
final class ConvergenceOracle {

    /**
     * Cap on how many committed operations feed the O(n²) detector-agreement checks. The check is a pure algebraic
     * property of the detector (it holds for <em>any</em> op set), so a bounded, deterministic prefix of each run's
     * accepted history is enough to exercise it on every run without letting a large soak's history blow up the pair
     * count. The prefix is fixed by the seed, so a failure still reproduces.
     */
    private static final int MAX_DETECTOR_OPS = 64;

    private ConvergenceOracle() {
    }

    private static int runs;

    static void assertConverged(RepositoryService service, String projectId, VersionId baseVersion,
                                List<ClientActor> actors) {
        Project head = service.checkout(projectId).project();
        WellFormedness.observe("torture head", projectId + " run " + (++runs), WellFormedness.everyVersion(service, projectId,
                new WellFormedness.Rules(EditGenerator.CONTAINMENT, true, java.util.Map.of(),
                        java.util.Set.of("author", "editor", EditGenerator.BIDI_OPPOSITE),
                        java.util.Set.of("tags", "related", EditGenerator.CONTAINMENT_FEATURE, EditGenerator.BIDI_MULTI),
                        java.util.Set.of()))); // its feature-map values repeat by design: shared pools
        assertReplicasMatchHead(head, actors);
        assertReferentiallyConsistent(head);
        List<AbstractOperation> accepted =
                service.getChanges(projectId, baseVersion, service.headOf(projectId, Branch.DEFAULT));
        assertReferencesAreUnique(head, accepted);
        assertContainmentInvariants(head, accepted);
        assertSerialReplayReproducesHead(service, projectId, baseVersion, head);
        // The reverse-cancellation axiom on the whole accepted history — including merge commits, which the merger now
        // re-records well-formed against the rebased state so they are cleanly invertible (design note finding #3,
        // resolved). Always asserted.
        assertHistoryReversesToBase(service, projectId, baseVersion);

        // Extra oracle layers (design note §"Option 4"), asserted on the real ops the run produced.
        VersionId headVersion = service.headOf(projectId, Branch.DEFAULT);
        List<AbstractOperation> committed = service.getChanges(projectId, baseVersion, headVersion);
        assertContiguousHistory(service, projectId);      // INV-1: no lost / phantom versions
        assertReverseIsDeterministic(committed);          // algebra axiom (o⁻¹)⁻¹ = o, per committed op
        assertDetectorSelfAgreement(committed);           // detector symmetry + strategy agreement
    }

    /**
     * Every actor holds the head, asserted through the <b>shipped</b> {@link ProjectDigest} — the same
     * canonicaliser production uses to detect drift.
     *
     * <h2>Why the oracle uses the product's definition rather than its own</h2>
     * "Are these two replicas the same model?" had already been answered twice in this repository, and the two
     * answers had drifted: the browser tiers compared different things and neither canonicalised anything, which
     * is why a correct merge was reported as a divergence. The fix there was one definition shared by both tiers.
     * This is the same fix one level up — <b>a weakness in the canonicaliser cannot survive in only one of them</b>,
     * because the harness that tortures five substrates and the detector that ships to operators are now the same
     * code. A canonicaliser that sorted value arrays would go blind to ordering divergence in production *and*
     * stop failing here, and the second is what makes the first survivable.
     *
     * <p>Value equality is still asserted, and is no longer the primary check: it is a cross-examination of the
     * digest. Two definitions of sameness run over the same pair, and a disagreement between them is a finding in
     * its own right — exactly one of them would be wrong, and neither could be trusted until somebody found out
     * which.
     *
     * <h2>The comparison goes through {@code Project}, and it used to go through one implementation</h2>
     *
     * <p>It was {@code assertEquals(head, actor.project())}, which worked because <b>{@code InMemoryProject}
     * happens to implement {@code equals}</b> — behaviour that is not on the {@code Project} interface, is not
     * documented anywhere, and that the other implementations do not have. The moment a resolve started handing
     * back a project read from stored bytes (ADR 0017 phase 6), the assertion compared two identities and failed
     * on four scenarios while the digests agreed perfectly. <b>This harness caught it, which is what it is for.</b>
     *
     * <p>{@link #assertEqualByValue} is the same comparison reached through the interface: the id sets, then each
     * element by {@code ModelElement.equals} — the same {@code equals} the map comparison was using, since that is
     * what comparing two maps of elements does. So the cross-examination keeps exactly its old strength and stops
     * depending on which implementation the server happens to hand back.
     */
    private static void assertReplicasMatchHead(Project head, List<ClientActor> actors) {
        String expected = ProjectDigest.of(head);
        for (ClientActor actor : actors) {
            assertFalse(actor.dirty(), actor.name() + " still has pending operations after the final drain");

            String actual = ProjectDigest.of(actor.project());
            if (!expected.equals(actual)) {
                fail(actor.name() + " did not converge to the server head after draining.\n  server " + expected
                        + "\n  local  " + actual + "\n  "
                        + String.join("\n  ", ProjectDigest.differences(head, actor.project(), 20)));
            }
            assertEqualByValue(head, actor.project(), actor.name()
                    + " digests identically to the server head but is not equal to it by value. Two definitions "
                    + "of 'the same model' disagree, so one of them is wrong and neither can be trusted until it "
                    + "is known which: compare ProjectDigest.canonicalForm against element-by-element equality");
        }
    }

    /**
     * Two projects hold the same elements, compared through {@link Project} rather than through any one
     * implementation's {@code equals}.
     *
     * <p>Independent of {@link ProjectDigest} on purpose: it compares Java objects, where the digest compares
     * canonical JSON. A comparison built on the digest would agree with it by construction and the
     * cross-examination above would be circular.
     *
     * <p>Reads through {@code elementForReading}, because this walks every element of both projects and edits
     * neither — and a project backed by stored bytes keeps whatever {@code element} hands out.
     */
    static void assertEqualByValue(Project expected, Project actual, String message) {
        java.util.Set<ModelElementId> expectedIds = new java.util.LinkedHashSet<>();
        expected.elementIds().forEach(expectedIds::add);
        java.util.Set<ModelElementId> actualIds = new java.util.LinkedHashSet<>();
        actual.elementIds().forEach(actualIds::add);
        assertEquals(expectedIds, actualIds, message + " (the id sets differ)");
        for (ModelElementId id : expectedIds) {
            assertEquals(expected.elementForReading(id), actual.elementForReading(id),
                    message + " (element " + id + " differs)");
        }
    }

    /**
     * INV-1 (from {@code ConcurrencyInvariantTest}): the accepted version chain is well formed — the root has no
     * parent, every later version links to its immediate predecessor, and the sequence number strictly increases. A
     * torture run that converged its <em>replicas</em> could still have assembled a malformed <em>history</em> (a lost
     * or phantom version, a broken parent link) under concurrent commits; this pins the server's linearization itself,
     * on every run and every tier — where the JDBC fleet (Tier&nbsp;D) coordinates that chain across nodes.
     */
    static void assertContiguousHistory(RepositoryService service, String projectId) {
        List<Version> history = service.getHistory(projectId, Branch.DEFAULT);
        assertNull(history.get(0).previous(), "the root version has no parent");
        for (int i = 1; i < history.size(); i++) {
            assertNotNull(history.get(i).previous(), "non-root version must link to a parent (index " + i + ")");
            assertEquals(history.get(i - 1).id(), history.get(i).previous(),
                    "each version must chain to its immediate predecessor (index " + i + ")");
            assertTrue(history.get(i).sequence() > history.get(i - 1).sequence(),
                    "version sequence must strictly increase (index " + i + ")");
        }
    }

    /**
     * The reverse-determinism algebra axiom {@code (o⁻¹)⁻¹ = o} (spec §4.2, §8) asserted on the <em>real</em> committed
     * operations rather than {@code AlgebraAxiomsTest}'s synthetic samples: for every operation the run linearized,
     * inverting it twice must return an equal operation. Complements {@link #assertHistoryReversesToBase} (the
     * cancellation axiom on the whole chain) with the per-operation reverse-idempotence law the merger's rerecord phase
     * relies on — so a reverse that is forward-faithful but structurally lossy (loses an index, a recorded old value)
     * is caught even when the chain still cancels.
     */
    static void assertReverseIsDeterministic(List<AbstractOperation> operations) {
        for (AbstractOperation op : operations) {
            assertEquals(op, op.reverse().reverse(),
                    "(o⁻¹)⁻¹ must equal o for a committed operation: " + op);
        }
    }

    /**
     * Detector self-agreement (from {@code ReservationConflictDetectorTest}), asserted free on each run's real
     * operations: the conflict detector must be <b>symmetric</b> ({@code severity(a,b) == severity(b,a)}) and its three
     * realizations must agree — the reservation detector's per-pair verdict equals the {@link FineGrainedConflictStrategy}
     * pairwise verdict, and over a whole list its inverted-index {@link ReservationConflictDetector#detect} equals the
     * pairwise {@link ConflictDetector} as a set. A divergence means the detector's fast reservation path disagrees with
     * the authoritative pairwise strategy on operations a real workload actually produced. Bounded to a seed-fixed
     * prefix (see {@link #MAX_DETECTOR_OPS}) so the O(n²) pairing stays cheap. (The reservation detector's own
     * inverted-index-vs-brute-force identity is pinned inside the core module, where that reference method is visible.)
     */
    static void assertDetectorSelfAgreement(List<AbstractOperation> operations) {
        List<AbstractOperation> ops = operations.size() > MAX_DETECTOR_OPS
                ? operations.subList(0, MAX_DETECTOR_OPS) : operations;
        if (ops.isEmpty()) {
            return;
        }
        FeatureConflictPolicy policy = FeatureConflictPolicy.defaults();
        ReservationConflictDetector reservation = new ReservationConflictDetector(policy);
        FineGrainedConflictStrategy pairwise = new FineGrainedConflictStrategy(policy);

        // Per-pair: symmetry, and the reservation verdict equals the pairwise strategy's.
        for (int i = 0; i < ops.size(); i++) {
            for (int j = i; j < ops.size(); j++) {
                AbstractOperation a = ops.get(i);
                AbstractOperation b = ops.get(j);
                Severity ab = reservation.severity(a, b);
                assertEquals(ab, reservation.severity(b, a),
                        "the conflict detector must be symmetric: " + a + " vs " + b);
                assertEquals(pairwise.conflicts(a, b), ab,
                        "the reservation detector must match the pairwise strategy: " + a + " vs " + b);
            }
        }

        // Whole-list: the reservation detector's inverted index must equal the pairwise detector as a set. Split the
        // prefix into two sides so both operands carry real, overlapping footprints.
        int mid = ops.size() / 2;
        List<AbstractOperation> incoming = ops.subList(0, mid);
        List<AbstractOperation> local = ops.subList(mid, ops.size());
        ConflictResult indexed = reservation.detect(incoming, local);
        ConflictResult pair = new ConflictDetector(pairwise).detect(incoming, local);
        assertEquals(Set.copyOf(pair.conflicts()), Set.copyOf(indexed.conflicts()),
                "the reservation detector's inverted index must equal the pairwise detector as a set");
    }

    /**
     * The reverse-cancellation axiom (spec §8) checked on the whole accepted history, on the real operations the
     * generator produced rather than synthetic per-type unit cases: applying every committed operation base → head and
     * then applying each one's {@link AbstractOperation#reverse()} in reverse order must restore the base state. Each
     * operation is undone in exactly the context it was recorded against, so a single failure means some generated
     * operation's reverse is not a faithful inverse. Complements the forward serial-replay: one shows the history
     * builds head, this shows it is cleanly invertible. Holds for merge commits too: the merger re-records its
     * rerecord output well-formed against the rebased state ({@code MergeRerecord}), so a rebased op's recorded old
     * value / index match what it lands on and its reverse is faithful (design note finding #3, resolved).
     */
    static void assertHistoryReversesToBase(RepositoryService service, String projectId, VersionId baseVersion) {
        VersionId headVersion = service.headOf(projectId, Branch.DEFAULT);
        Project base = service.resolve(projectId, baseVersion);
        Project rebuilt = base.copy();
        List<AbstractOperation> history = service.getChanges(projectId, baseVersion, headVersion);
        for (AbstractOperation op : history) {
            op.apply(rebuilt); // base -> head
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            history.get(i).reverse().apply(rebuilt); // head -> base, undoing each op in its recorded context
        }
        // An empty `if (!base.equals(rebuilt)) { }` stood here, left over from somebody's debugger breakpoint.
        // Removed rather than kept: it read as a guard and did nothing, and the comparison below is the check.
        assertEqualByValue(base, rebuilt,
                "reversing the accepted commit history did not restore the base state — a reverse-fidelity defect");
    }

    /**
     * An independent reference for the converged state: replaying the whole accepted commit history — the change
     * packages the server linearized from {@code baseVersion} to head, in commit order — onto the base snapshot must
     * reproduce the live head. Equality-to-head (above) shows the replicas <em>agree</em>; this shows they agree on
     * the <em>right</em> state — the serial replay of exactly the packages the server accepted — so a commit-ordering,
     * history-assembly, or non-deterministic-apply bug cannot hide behind unanimous replicas.
     */
    static void assertSerialReplayReproducesHead(RepositoryService service, String projectId, VersionId baseVersion,
                                                 Project head) {
        VersionId headVersion = service.headOf(projectId, Branch.DEFAULT);
        Project replay = service.resolve(projectId, baseVersion).copy();
        for (AbstractOperation op : service.getChanges(projectId, baseVersion, headVersion)) {
            op.apply(replay);
        }
        assertEqualByValue(head, replay,
                "server head is not the serial replay of the accepted change packages from the base version");
    }

    /**
     * Referential integrity of the converged head: no reference may name an element that is not present. A dangling
     * id here means a delete stranded a reference without the merge (or a well-behaved delete) scrubbing it — the
     * failure the adversarial cross-element scenarios guard against. On non-adversarial runs (no shared deletes) this
     * is trivially satisfied.
     */
    static void assertReferentiallyConsistent(Project project) {
        for (ModelElementId ownerId : project.elementIds()) {
            for (Map.Entry<String, List<ModelElementId>> ref : project.element(ownerId).allReferences().entrySet()) {
                for (ModelElementId target : ref.getValue()) {
                    assertTrue(project.contains(target),
                            ownerId + "." + ref.getKey() + " references absent element " + target
                                    + " — a dangling reference survived the merge");
                }
            }
        }
    }

    /**
     * Reference uniqueness of the converged head: no multi-valued reference may name the same target twice. References
     * are unique in the neutral model (every EMF {@code EReference} is {@code isUnique()}), enforced end to end — the
     * recorder skips a duplicate add and the merge trims a synthesized redundant add (set-union). A duplicate here
     * means a duplicate-producing edit escaped both, and would trip a write-through EMF model's "no duplicates"
     * constraint. (The harness drives references only; genuinely non-unique features are the multi-valued attributes
     * exercised by {@link OrderedListConvergenceTest}, which this check deliberately does not touch.)
     */
    /**
     * The containment invariants on the converged head: every element contained at most once, and no containment
     * cycle. Checked with {@link EditGenerator#CONTAINMENT} — the same declaration the actors edited under, so
     * the oracle cannot be measuring a different model shape than the workload built.
     *
     * <h2>What the generator can and cannot put in front of this</h2>
     * The workload builds containment by <b>creating into a parent</b> and tears it down by <b>cascading a
     * delete</b>. Both are covered here, including the shared case where two actors cascade overlapping subtrees
     * and the case where one actor deletes a subtree another actor is editing inside.
     *
     * <p>It also generates a <b>reparent</b> — an already-parented child moved between parents, as one
     * {@link com.humanfactor.emf.repository.operation.ReparentOperation}. Concurrent reparents of one child are
     * graded since that operation exists ({@code ConcurrentReparentIsGradedTest}), so this check is held to the
     * result rather than excused from it.
     *
     * <h2>Why the message names operations</h2>
     * A violation here is a statement about the <em>head</em>, and the head is the replay of every accepted
     * package — so the question it immediately raises is which accepted operations put that edge there. Without
     * them the next step is bisecting a thirty-seed soak by hand. The committed history is already in the caller's
     * hand for the detector layers, so naming the operations that touch the offending elements costs one filter.
     */
    static void assertContainmentInvariants(Project head, List<AbstractOperation> committed) {
        for (IntegrityConstraint constraint : List.of(
                new SingleContainerConstraint(EditGenerator.CONTAINMENT),
                new ContainmentAcyclicConstraint(EditGenerator.CONTAINMENT))) {
            List<IntegrityViolation> violations = constraint.check(head);
            assertTrue(violations.isEmpty(),
                    "the converged head violates " + constraint.name() + ": " + violations
                            + " — a cascade or a concurrent containment edit left the model's ownership "
                            + "structure broken, which no replica-equality check can see because every replica "
                            + "agrees on the broken state"
                            + culprits(violations, committed));
        }
    }

    /** Every accepted operation naming any element the violations named, in history order. */
    private static String culprits(List<IntegrityViolation> violations, List<AbstractOperation> committed) {
        Set<ModelElementId> involved = new LinkedHashSet<>();
        for (IntegrityViolation violation : violations) {
            involved.addAll(violation.elements());
        }
        StringBuilder out = new StringBuilder("\n  accepted operations naming " + involved + ":");
        int index = 0;
        for (AbstractOperation op : committed) {
            index++;
            if (!Collections.disjoint(op.involvedModelElements(), involved)) {
                out.append("\n    #").append(index).append("  ").append(op);
            }
        }
        return out.toString();
    }

    static void assertReferencesAreUnique(Project project, List<AbstractOperation> committed) {
        for (ModelElementId ownerId : project.elementIds()) {
            for (Map.Entry<String, List<ModelElementId>> ref : project.element(ownerId).allReferences().entrySet()) {
                List<ModelElementId> targets = ref.getValue();
                assertEquals(targets.size(), Set.copyOf(targets).size(),
                        ownerId + "." + ref.getKey() + " holds a duplicate reference target " + targets
                                + " — references are unique (set-union), a duplicate escaped the recorder and merge"
                                + culprits(List.of(new IntegrityViolation("duplicate-reference", "",
                                        concat(ownerId, targets))), committed));
            }
        }
    }

    /** The owner and everything it points at — the element set a duplicate-reference report is about. */
    private static List<ModelElementId> concat(ModelElementId owner, List<ModelElementId> targets) {
        List<ModelElementId> all = new java.util.ArrayList<>();
        all.add(owner);
        all.addAll(targets);
        return all;
    }
}
