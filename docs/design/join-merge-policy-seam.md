# Design sketch — the `JoinMergePolicy` seam (CvRDT-on-selected-features)

- **Status:** Tier A implemented in `repository-core` (`JoinSemilattice`, `JoinSemilattices`, `FeatureJoins`,
  `JoinMergePolicy` + `JoinMergePolicyTest`) and wired into the workbench's automatic-resolution path
  (kit `PolicyMerge` composes it in front of the policy's fixed choice; kit `RegisterJoin` is the persistable UI
  vocabulary; RCP `ConflictPolicyService` persists per-workspace declarations and builds the `FeatureJoins`; the
  **Vellum ▸ Conflicts** preference page declares them via a feature/convergence table). Tiers B and C are built in
  `repository-core` too — B as `TimeBasedLwwPolicy` and `LwwFeatures`, with commit times on `Decision`; C as
  `SynthesizingMergePolicy` over the widened `MergeResolution` — each with tests, and neither is wired into the
  workbench or the kit yet. The tier sections below are the sketches they were built from
- **Related:** [ADR 0009](../adr/0009-non-emf-mapper-targets-and-the-live-edit-crdt-boundary.md) (phase 1 — "the cheap
  CRDT slice, inside existing seams"), [ADR 0006](../adr/0006-offline-first-client-architecture.md) (the merge runtime)

This sketches the seam ADR 0009 authorizes as its smallest CRDT slice: resolve a *designated* feature by a supplied
**semilattice join** so concurrent writes converge deterministically with **no conflict surfaced** — reusing the
existing merge-policy seam. It states the exact contract, gives the interfaces, and — honestly — marks the line
between what lands with **no core change** and the **bounded core change** a value-synthesizing join needs.

## The one theorem that shapes everything

The existing resolution vocabulary is binary. A policy resolves a
[`Decision`](../../repository-core/src/main/java/com/humanfactor/emf/repository/merge/Decision.java) by returning a
[`MergeChoice`](../../repository-core/src/main/java/com/humanfactor/emf/repository/merge/MergeChoice.java) —
`ACCEPT_LOCAL` or `ACCEPT_INCOMING` — and
[`Merger`](../../repository-core/src/main/java/com/humanfactor/emf/repository/merge/Merger.java) keeps one side's
operations and drops the other's. It has no way to apply a *third*, synthesized value.

A join `⊔` produces `join(local, incoming)`. So:

> **A join resolves a decision within today's seam iff `join(local, incoming) ∈ {local, incoming}`.**

That single test cleaves the CRDT zoo cleanly:

- **Registers over a total (or side-collapsing) order** — LWW-register, grow-only max, boolean-OR flag: the join
  *always* equals one operand, so it maps to a `MergeChoice`. **Ships on the existing seam, no core change.**
- **Value-synthesizing joins** — OR-set (union of adds minus tombstones), PN-counter (per-actor sum), RGA sequence:
  the join is a *new* value that is neither side. It **cannot** be an accept-a-side, and needs the resolution
  vocabulary widened (below).

The seam is designed so a `JoinMergePolicy` is *exact* for the first class and *escalates* (never silently corrupts)
for the second.

## The algebra — `JoinSemilattice<V>` (core, `merge` package)

The CvRDT merge function, framework-neutral, with the three laws that make convergence order-independent.

```java
package com.humanfactor.emf.repository.merge;

/**
 * A bounded join-semilattice over values of type {@code V}: the least-upper-bound merge of a state-based CRDT (CvRDT).
 * {@link #join} MUST be commutative, associative, and idempotent — the three laws that make replica convergence
 * independent of the order and multiplicity in which updates arrive. A feature merged by a lawful join never needs a
 * surfaced conflict: any two concurrent values reconcile to a single deterministic result.
 */
@FunctionalInterface
public interface JoinSemilattice<V> {

    /** The least upper bound of {@code a} and {@code b}. Commutative, associative, idempotent. */
    V join(V a, V b);

    /** True when {@code join(a, b)} equals one of the operands — the feature is a register, resolvable by side-choice. */
    default boolean selectsaSide(V a, V b) {
        V j = join(a, b);
        return j.equals(a) || j.equals(b);
    }
}
```

## The registry — `FeatureJoins` (mirrors `FeatureConflictPolicy`)

Which features are join-merged, keyed by feature name — the identifier an operation already carries
(`FeatureOperation.featureName()`). Deliberately shaped like the existing
[`FeatureConflictPolicy`](../../repository-core/src/main/java/com/humanfactor/emf/repository/conflict/FeatureConflictPolicy.java)
so the two read as siblings: one declares *how a feature conflicts*, the other *how it converges*.

```java
package com.humanfactor.emf.repository.merge;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** Per-feature join semantics: the features whose concurrent writes converge by a {@link JoinSemilattice}. */
public interface FeatureJoins {

    /** The join for {@code feature}, or empty when the feature is not join-merged (the default — normal conflict handling). */
    Optional<JoinSemilattice<Object>> joinFor(String feature);

    static FeatureJoins none() {
        return feature -> Optional.empty();
    }

    static Builder builder() {
        return new Builder();
    }

    final class Builder {
        private final Map<String, JoinSemilattice<Object>> joins = new HashMap<>();

        /** Declares {@code feature} converged by {@code join} — its concurrent writes reconcile with no surfaced conflict. */
        @SuppressWarnings("unchecked")
        public <V> Builder join(String feature, JoinSemilattice<V> join) {
            joins.put(feature, (JoinSemilattice<Object>) join);
            return this;
        }

        public FeatureJoins build() {
            Map<String, JoinSemilattice<Object>> byFeature = Map.copyOf(joins);
            return feature -> Optional.ofNullable(byFeature.get(feature));
        }
    }
}
```

## The policy — `JoinMergePolicy` (a `HeadlessMergePolicy` decorator)

Intercepts a decision whose conflict is entirely one joinable single-valued feature and resolves it by the join;
delegates **everything else** to a fallback policy (interactive UI, `AbortOnHardConflictPolicy`, …). It changes which
side is kept — never the `Merger` — so it composes with the existing two-phase merge untouched.

**Never aborts, but never silent.** The join is invoked defensively: a join that *throws* on the two operands — a
mis-declared `MAX`/`MIN` over incomparable or mismatched types, the classic `ClassCastException` — is caught and the
decision delegated, exactly like a value-synthesizing or null-operand decision. The declarer's contract (comparable
values) is a correctness preference, not a crash risk; a bad declaration degrades to the policy/wizard, it does not
break the merge. It is also **surfaced**: `JoinMergePolicy` takes an optional `MisfireListener` (default no-op) fired
with the offending feature, the two values, and the cause, so the broken declaration is discoverable rather than
invisibly inert. The kit `PolicyMerge` threads it through; the RCP `ConflictPolicyService` both logs it (via
`System.Logger`, deduped per feature+cause-type, value *types* not values) and records it into a kit `JoinMisfireLog`
(aggregated per feature, types-not-values) that the **Join Diagnostics** view renders — the product's in-app
equivalent of the Eclipse Problems view, which it ships without (`org.eclipse.ui.ide` is not in the RCP product).
A `JoinDiagnosticsAutoReveal` service (started in `postStartup`) activates that view once per empty→non-empty
episode (`VIEW_ACTIVATE` — brought to front and focused) so a first misfire is unmissable without opening it by hand.

```java
package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.FeatureOperation;

import java.util.List;
import java.util.Optional;

/**
 * Resolves conflicts on join-merged features (ADR 0009) by a {@link JoinSemilattice}, so their concurrent writes
 * converge with no user prompt; delegates all other decisions to {@code fallback}. Only takes over a decision it can
 * resolve <em>exactly</em>: a single-valued register on one joinable feature whose join {@linkplain
 * JoinSemilattice#selectsaSide selects a side}. A value-synthesizing join (set/counter — the join is a third value)
 * is out of reach of today's binary {@link MergeChoice}, so it is delegated, not silently mis-resolved.
 */
public final class JoinMergePolicy implements HeadlessMergePolicy {

    private final FeatureJoins joins;
    private final HeadlessMergePolicy fallback;

    public JoinMergePolicy(FeatureJoins joins, HeadlessMergePolicy fallback) {
        this.joins = joins;
        this.fallback = fallback;
    }

    @Override
    public MergeChoice decide(Decision decision) {
        return registerChoice(decision).orElseGet(() -> fallback.decide(decision));
    }

    /** A side-choice when the decision is one joinable single-valued register and its join selects a side; else empty. */
    private Optional<MergeChoice> registerChoice(Decision decision) {
        Optional<AttributeOperation> local = soleAttributeWrite(decision.localOperations());
        Optional<AttributeOperation> incoming = soleAttributeWrite(decision.incomingOperations());
        if (local.isEmpty() || incoming.isEmpty()) {
            return Optional.empty(); // not a clean 1:1 register write — leave it to the fallback
        }
        AttributeOperation l = local.get(), i = incoming.get();
        if (!l.featureName().equals(i.featureName()) || !l.modelElementId().equals(i.modelElementId())) {
            return Optional.empty(); // different targets — not a single register decision
        }
        return joins.joinFor(l.featureName()).flatMap(join -> {
            Object merged = join.join(l.newValue(), i.newValue());
            if (merged.equals(i.newValue())) {
                return Optional.of(MergeChoice.ACCEPT_INCOMING);
            }
            if (merged.equals(l.newValue())) {
                return Optional.of(MergeChoice.ACCEPT_LOCAL);
            }
            return Optional.empty(); // join is a third value — needs the Tier-B extension; delegate for now
        });
    }

    /** The one attribute write in {@code ops} when that is all it is, else empty (a register decision is 1:1). */
    private static Optional<AttributeOperation> soleAttributeWrite(List<AbstractOperation> ops) {
        if (ops.size() != 1 || !(ops.get(0) instanceof AttributeOperation a)) {
            return Optional.empty();
        }
        return Optional.of(a);
    }
}
```

Wiring is a one-liner where a merge policy is already chosen — wrap the existing headless/interactive policy:

```java
HeadlessMergePolicy policy = new JoinMergePolicy(
        FeatureJoins.builder().join("priority", JoinSemilattices.maxInt()).build(),
        new AbortOnHardConflictPolicy());        // or the interactive RCP prompt
```

## What lands with no core change — and what needs a bounded one

**Tier A — value-lattice registers. Ships on the seam above, zero core change.** A join whose result is always one of
the two operands (`selectsaSide` true). Concrete CvRDTs this covers: grow-only max (`max(a,b)`), boolean-OR flag,
enum-max (a "highest state wins" workflow status). Their concurrent writes are single-valued-slot edits, which the
detector already classifies **hard** (two writes to one slot), so they reach the policy as a `Decision` — exactly
where `JoinMergePolicy` intercepts them.

**Tier B — time-based LWW-register. Needs the `Decision` to carry commit metadata (small seam extension).** A true
last-*writer*-wins register tiebreaks by `(timestamp, actorId)`. Those live on the `ChangePackage`/`LogMessage`, but
`Decision` today exposes only the operations, not their commit time or author. Options, cheapest first: (a) carry a
value-order LWW instead (deterministic and replica-independent, but not chronological); (b) widen `Decision` with the
originating commit's `Instant`/author so a time-LWW join can read it. (b) is additive — a couple of fields — but it is
a core change, so it is called out, not slipped in.

**Tier C — value-synthesizing joins (OR-set, PN-counter, RGA). Needs the resolution vocabulary widened.** The join is
a third value, so accept-a-side cannot express it. The minimal, bounded core change:

```java
// today:   MergeChoice decide(Decision)                       // ACCEPT_LOCAL | ACCEPT_INCOMING
// widened: sealed Resolution = AcceptLocal | AcceptIncoming | Merge(List<AbstractOperation> synthesized)
```

`Merger` phase 2 would apply a decision's `synthesized` operations in place of "incoming then kept-local" for that
component. Everything else — decision grouping, rejection-closure, rerecording — is untouched. This is the honest cost
of OR-set/counter convergence, and it is deliberately **out of scope** for the phase-1 slice.

A nuance worth recording: **OR-set add-wins is already half-free.** Concurrent adds of *different* elements to a
multi-valued feature are classified **soft** and both survive today (a set-union by default); only concurrent add vs
remove of the *same* element is hard. So Tier C's real job is narrower than "implement OR-set" — it is encoding the
add-wins tiebreak for that residue.

## Test sketch

The laws and the seam are both unit-testable with no server:

```java
// 1. The join obeys the semilattice laws (property-style over sampled values).
assertEquals(join.join(a, b), join.join(b, a));                       // commutative
assertEquals(join.join(a, join.join(b, c)), join.join(join.join(a, b), c)); // associative
assertEquals(a, join.join(a, a));                                    // idempotent

// 2. JoinMergePolicy resolves a register decision by the join, with NO fallback consulted.
HeadlessMergePolicy neverCalled = d -> fail("fallback must not run for a joinable register");
var policy = new JoinMergePolicy(FeatureJoins.builder().join("rank", maxInt()).build(), neverCalled);
Decision d = new Decision(List.of(setAttr(e, "rank", 2, 5)), List.of(setAttr(e, "rank", 2, 9)));
assertEquals(MergeChoice.ACCEPT_INCOMING, policy.decide(d));         // max(5,9) == 9 == incoming

// 3. A non-joinable / multi-op decision is delegated verbatim.
var seen = new boolean[1];
var deleg = new JoinMergePolicy(FeatureJoins.none(), d2 -> { seen[0] = true; return MergeChoice.ACCEPT_LOCAL; });
deleg.decide(new Decision(List.of(setAttr(e, "title", "a", "b")), List.of(setAttr(e, "title", "a", "c"))));
assertTrue(seen[0]);

// 4. End-to-end through Merger: two concurrent writes to a maxInt feature converge, no Decision surfaces to the user.
MergeResult r = new Merger().merge(workspace, localOps, incomingOps, policy);
assertEquals(9, workspace.element(e).getAttribute("rank"));
```

Point 4 is the whole value: a feature that would otherwise raise a merge dialog instead converges silently and
deterministically — a genuine CvRDT register, expressed entirely as a merge *policy*.

## Boundary with `FeatureConflictPolicy`

They are complementary, not overlapping. `FeatureConflictPolicy` tunes **whether** a concurrent edit is a conflict
(ordered/unordered, keyed); `FeatureJoins` tunes **how** a feature that *is* a (hard) conflict converges. A join-merged
register should stay a *hard* conflict at detection time — that is what delivers the two writes to `JoinMergePolicy` as
a `Decision`. Declaring it unordered/soft instead would auto-merge it by the detector's own rule and rob the join of
the chance to run. So: leave joinable single-valued features at their default hard classification, and let the *policy*
converge them.
