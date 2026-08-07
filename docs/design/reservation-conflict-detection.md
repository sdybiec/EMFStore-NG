# Design note — Reservation-based conflict detection

**Status:** built and **wired in** — `ConflictDetector.reservationBacked(policy)` is a drop-in that drives the
real sync seams (the update gate and the `Merger`) through the reservation index; verified equivalent to the
pairwise strategy. · **Scope:** an alternative conflict-detection *engine* that finds conflicts by intersecting
operation footprints (EMFStore's reservation-map idea) instead of the pairwise `conflicts(a, b)` dispatch — why
it's more ergonomic, how it stays a bit-identical drop-in, and how the two domain rules become reservation
*granularity*. · **Related:** [customizing-conflict-detection.md](customizing-conflict-detection.md) (the
`FeatureConflictPolicy` and the two rules it reuses); spec §8.2 (conservative approximation), §8.4–§8.5 (the
relations and the reference-index tables). **Grounded in**
`conflict/{ReservationSet,ReservationIndex,ReservationConflictDetector,ConflictDetector,OppositeReservations,FeatureConflictPolicy,FineGrainedConflictStrategy,Conflict,ConflictResult,Severity}.java`,
`client/FineGrainedConflictDetection.java`, `merge/Merger.java`, `emf/{EmfModelMapper,NotificationTranslator}.java`,
tests `conflict/{ReservationConflictDetectorTest,ReservationBackedDetectorTest,OppositeReservationTest,OppositeSyncPathTest}.java`,
`emf/OppositeMetadataTest.java`.

---

> **Stop asking "does A conflict with B?" pairwise; ask each operation "what state do you claim?"** Conflicts
> fall out of footprint intersection — an O(n) index, not an O(n²) matrix — and the two domain rules become a
> question of *what gets reserved*, not new comparison branches.

## Why a second engine

The shipped detector is pairwise: `ConflictDetectionStrategy.conflicts(a, b) → Severity`, run as an
O(local × incoming) double loop. It works, but a new rule means reasoning about operation *pairs*, and the
`FeatureConflictPolicy` overlay (order-relax, keyed uniqueness) rides on top of that pairwise logic. EMFStore's
reservation-map approach is the ergonomic alternative EMF developers reach for: each operation declares the model
state it lays claim to — its **footprint** — and two change-sets conflict where their footprints **intersect**.
The conflict semantics live *with the operation* ("here is what I touch"), set-intersection composes them
automatically, and it is O(n) build + overlap, not O(n²).

## The footprint — `ReservationSet`

`ReservationSet.of(op, policy)` maps one primitive operation to what it claims, in four dimensions that mirror
the operation taxonomy:

| Dimension | Held by | Claim |
|---|---|---|
| `deletes` | `CreateDeleteOperation` (delete) | the element's existence |
| `uses` | any op | the elements it touches or names (its *refers-to* set) |
| `single` | `AttributeOperation`, `SingleReferenceOperation` | one attribute/reference slot `(element, feature)` + value |
| `multi` | `MultiReferenceOperation`, move | targets touched + kind (add/remove/move) + **orderedness** |

A composite has no direct claim; the detector flattens it to primitives. That's the core vocabulary — every
conflict is two footprints overlapping in one of these dimensions. A fifth, opt-in dimension reserves the
opposite endpoint of a bidirectional reference edit (see [Opposite reservations](#opposite-reservations--the-opt-in-fifth-dimension) below).

## The two rules are reservation *granularity*

This is the point of the exercise: the domain rules from
[the customization note](customizing-conflict-detection.md) need no special comparison code here — they change
*what a footprint reserves*:

- **Order-relax** — a multi claim records whether its feature is ordered (`FeatureConflictPolicy.isOrdered`).
  For an unordered feature the ordering (soft) collisions are dropped, so two edits that differ only in resulting
  order no longer intersect; only presence (add vs remove of the same element) survives.
- **Keyed uniqueness** — a **set-level key partition**: an add of a keyed element reserves `(feature, keyValue)`.
  Two sides adding *different* elements under the same key intersect on that partition → hard.

## Severity comes from the collision's kind

Intersection tells you two footprints overlap; the **kind** of overlap gives the severity, re-expressing §8.4–§8.5
over footprints: a `deletes ∩ uses` overlap is hard; a single-slot overlap with a different value is hard; a
multi overlap resolves through the reference-index tables (shared target → Table 1; different target → Table 2;
soft relaxed to none for an unordered feature). Because those resolvers reproduce the tables exactly, the
verdicts are **identical** to the pairwise strategy — which is the safety property that makes it a drop-in.

**Verified.** `ReservationConflictDetectorTest` runs an exhaustive oracle: for the entire
`{add, remove, move} × {add, remove, move} × {same, different target} × {ordered, unordered}` matrix — plus
attributes, references, deletes, composites, and keyed adds — it asserts the footprint verdict equals
`FineGrainedConflictStrategy.conflicts` under the same policy, both directions. `detect(...)` produces a
`ConflictResult` identical to `ConflictDetector.detect`.

## The inverted index — where O(n) shows up

`detect` builds an inverted index `key → incoming ops`, then resolves each local op only against the incoming ops
that share a key — its **candidates**. The keys are a **sound over-approximation**: every conflict source implies
a shared key —

- delete-vs-use → the **element id**,
- single/multi collision → the **owner element id** (both list it in `uses`),
- shared-target multi → the **target id**,
- keyed uniqueness → the `(feature, key)` **partition**

— so two ops with disjoint key sets *cannot* conflict, and skipping them can't drop a conflict (§8.2: the keying
may over-include, never under-include). Candidates are visited in incoming order, so the result is the identical
*list*, not merely an equal set — proven against a brute-force reference (`detectBruteForce`) and the pairwise
detector. Each op's footprint is compiled **once** and cached by identity (`Footprint`), so an op in many
comparisons is built once, not per pair.

## How it landed — wired in as the candidate finder

Adoption is **hybrid**, matching EMFStore, and it is now the shipped shape: the reservation index is the fast
candidate finder, and the existing severity resolution grades candidates and builds the merge decisions — so
nothing about the hard/soft model or the decision graph changes.

`ConflictDetector.reservationBacked(policy)` is the entry point. It returns a plain `ConflictDetector` whose
`detect` finds candidates through a shared `ReservationIndex` (O(n)) and grades only those with the fine-grained
strategy under `policy`; `requires` and everything else are unchanged. Because it *is* a `ConflictDetector`, it
drops into every sync seam that already takes one — the update gate (`FineGrainedConflictDetection`), the
`Merger`, and the unified `SynchronizationController(server, projectSpace, branch, ConflictDetector, clientId)`
constructor — with **no change to those classes**:

```java
ConflictDetector detector = ConflictDetector.reservationBacked(mapper.conflictPolicy(library));
var controller = new SynchronizationController(server, projectSpace, branch, detector, clientId);
```

The keying that drives candidacy lives in one place (`ReservationIndex`), shared by both the footprint detector
and `reservationBacked`, so the sound over-approximation has a single source of truth. `reservationBacked` ties
the strategy and the candidate policy together by construction (the fine-grained strategy with that policy), so
the index stays sound for what grades the candidates — it is not meant to front an unrelated custom strategy. It
reuses the same `FeatureConflictPolicy` (hand-built or metamodel-derived), so the customization work is shared,
not duplicated. Tests assert `reservationBacked` `detect` equals the pairwise detector across default, unordered,
and keyed policies; that the keying is sound over the whole reference-index matrix (a real conflict always shares
a key); that `requires` is unchanged; and that the gate and the `Merger` see the same hard conflict through it.

## Opposite reservations — the opt-in fifth dimension

EMFStore's `OppositeReservationMap` reserves *both* ends of a bidirectional edit. A bidirectional reference op
implies an edit on the other side: `A.ref = B` makes `B.oppositeRef` point at `A`. When `oppositeRef` is
single-valued, two operations that force the **same** `B.oppositeRef` to **different** owners contradict —
`A.books += book` and `C.books += book` both claim `book.author`, and a book has one author. Neither operation
*names* the other's element, so the structural pass (and the pairwise strategy) miss it — **unless the opposite
operation was itself recorded.** The notification recorder records both ends of a bidirectional edit, so it is
already covered; the gap is the API-recorder direction, where only one end is written.

`ReservationConflictDetector.withOpposites(singleValuedFeatures)` reserves, per bidirectional reference op, the
opposite endpoint `(target, oppositeFeature) := owner` — attach (set / add) claims the owner, detach
(remove / unset) claims *none* — and raises **hard** when two ops claim the same endpoint for different owners
(attach-vs-detach included). It reads the opposite feature now carried on the op (`oppositeFeature`, stamped by
the notification translator from `EReference.getEOpposite()`) and the set of single-valued reference names from
`EmfModelMapper.singleValuedReferenceFeatures(...)`, derived **conservatively** — a many-valued homonym excludes
a name, so a many-valued opposite (which accumulates, not contradicts) is never mistaken for a 1:1 endpoint.

**Why it is opt-in.** This dimension catches *strictly more* than the pairwise strategy, so turning it on breaks
the bit-identical equivalence on purpose — it is a deliberate, stronger check. It is **off by default** (an empty
single-valued set is inert), so the exhaustive oracle and the default `reservationBacked` sync path stay
bit-identical to the pairwise strategy.

**Surfacing it in the sync path.** The opposite claim/conflict logic lives in one place (`OppositeReservations`),
shared by the footprint detector's `withOpposites` dimension and an opt-in overlay on the pairwise
`FineGrainedConflictStrategy(policy, singleValuedOpposites)` — so the two grading paths cannot diverge.
Surfacing it in the sync path was the choice between routing through the footprint detector or teaching the
strategy the rule; **teaching the strategy is the cleaner answer**, because the whole sync path already grades
through it. `ConflictDetector.reservationBacked(policy, singleValuedOpposites)` carries the overlay, and the
reservation index already makes the candidate — the two adds share the target element `book` in `uses` — so the
update gate and the `Merger` surface the opposite conflict with **no change to either**. Reservation-backed with
opposites and the pairwise strategy with opposites then produce identical results (index vs double loop over the
same shared logic), extending the equivalence into the opposite-aware mode.

## Bottom line

Footprint intersection is a more ergonomic engine — declare an operation's claim, and conflicts (and the two
domain rules) emerge from set overlap rather than pairwise branches — and it is O(n) via an inverted index over
reservation keys. It reproduces the pairwise strategy's verdicts exactly (an exhaustive oracle proves it), and it
is now wired in through `ConflictDetector.reservationBacked` as the candidate finder in front of the existing
severity grading — a transparent drop-in for the sync gate and the `Merger`, no change to either. And because the
footprint is declarative, it extends by adding a dimension: the opt-in opposite reservation catches the
bidirectional-endpoint contradiction the pairwise strategy structurally cannot — the same declare-what-you-claim
move, one dimension further — and, sharing its logic with a strategy overlay, it surfaces in the real sync path
(gate + `Merger`) via `reservationBacked(policy, singleValuedOpposites)`, no change to either.
