# Harvesting EMFStore's client test coverage

**Status:** all three tiers landed (conflict/merge + operation semantics + notification recording). 68
harvested cases across 19 classes plus a topology torture metamodel, all green.

The original EMFStore client suite (`eclipse-emfstore/org.eclipse.emf.emfstore.core`) carries ~579
`@Test` methods of hard-won edge-case coverage. This note records how — and how far — that coverage can be
harvested into Vellum, and what the first slice found.

## Posture: harvest scenarios, not code

Two constraints both point to the same method — **re-derive each case in Vellum's idiom; never copy code.**

1. **License.** EMFStore is **EPL v1.0**; Vellum is **EPL-2.0** as of 2026-09-21 (this clause previously read
   "Vellum is internal", which stopped being true then). Copying test source would still make a
   derivative-work question, and **this note does not settle it** — EPL-1.0 and EPL-2.0 are different
   licenses and whether upstream source may be carried across is a legal call, not one a design note makes.
   The method is unchanged and does not depend on the answer: the *catalog of situations they thought to
   test* is the asset, and re-expressed in our own words and API it carries no upstream code at all, which
   is the posture that needs no compatibility argument in the first place.
2. **API model.** EMFStore tests drive typed EMF `EObject`s through a recording workspace
   (`actor.getNonContained_1ToN().add(useCase1)` inside an `EMFStoreCommand`, then assert on the
   *recorded* operation). Vellum's core is metamodel-agnostic and operations are *constructed* directly
   (`new MReferenceMoveOperation(id("actor"), ONE_TO_N, id("uc2"), 1, 2)`). Every case is a rewrite anyway.

## What maps, and how well

| Upstream bundle | Methods | Vellum target | Value |
|---|---:|---|---|
| `conflictdetection.test` | 167 | `FineGrainedConflictStrategy` / `ConflictDetector` / `Merger` | **highest** |
| `recording.test` | 126 | operation apply/reverse → `operation`; recording → `emf.NotificationChangeRecorder` | high |
| `changetracking.test` | 127 | `emf.NotificationChangeRecorder` / `CommandStackChangeRecorder` (topology tests) | high |
| `api.test` | 104 | client API surface | medium |
| `client.test` | 55 | mixed; EMF-`Resource` persistence is not applicable | low–medium |

The operation taxonomies line up nearly 1:1, and Vellum already has a notification→operation recorder, so
even the recording/changetracking families have a real target — not just the pure-operation tests.

**Not harvestable:** the `ESTest` framework, mocks, and Hessian-server / UI / EMF-`Resource` machinery
(they assume an Eclipse workspace + JUnit 4). Their *patterns* — a `Create`/`Add`/`Update` DSL and the
topology-torture metamodel — are worth adopting, and are the substrate below.

## The substrate

`src/test/java/.../harvest/HarvestSupport.java` re-creates the two things that make the upstream suite
effective:

- **Topology feature conventions** mirroring EMFStore's purpose-built `TestElement` metamodel — a 1:1
  reference, a 1:N/N:1 opposite pair, N:M, and containment. This is *why* the upstream suite catches edge
  cases; the constants let harvested Vellum tests exercise the same cardinalities.
- **Terse builders/helpers** over `InMemoryProject` plus `detect(...)` / `between(...)` conflict shims —
  the Vellum analog of the upstream DSL, so a harvested case reads as a scenario, not boilerplate.

## Proof-of-concept slice (landed)

Two categories, faithfully re-derived to Vellum's semantics:

- `MultiReferenceMoveHarvestTest` (4) — from `MultiReferenceMoveOperationTest`: move reorders the list, the
  reverse restores order, plus two spec §4.2 robustness cases the harvest makes natural to pin (absent value
  → no-op; same-index → identity).
- `AttributeConflictHarvestTest` (6) + `ReferenceConflictHarvestTest` (7) — from
  `ConflictDetectionAttributeTest` / `ConflictDetectionReferenceTest`: same-feature-different-value conflict,
  symmetry, different-feature and different-element non-conflicts, the raw fine-grained truth table, and the
  multi-reference add/remove/move × value-overlap severity table.

All 17 passed on the first run, which is the useful signal: the translations match Vellum's actual behavior
rather than a hoped-for one.

## Tier 1 — conflict/merge (landed)

Twenty more cases finishing the conflict-detection catalog and the two-phase merge family, all green
first-run:

- `MultiReferenceConflictHarvestTest` (6) — from `ConflictDetectionMultiReferenceTest`: the full
  add/remove/move × same/different-element severity table.
- `DeleteConflictHarvestTest` (4) — from `ConflictDetectionDeleteTest`: a delete conflicts with any op that
  edits the element or names it as a reference value; unrelated edits do not.
- `AttributeMergeHarvestTest` (4), `SingleReferenceMergeHarvestTest` (2), `MultiReferenceMergeHarvestTest`
  (2), `DeleteMergeHarvestTest` (2) — from the `merging/*MergeTest` family, run against Vellum's `Merger`:
  collision → decision → policy resolution, with disjoint edits riding along.

**Skipped (no Vellum analog):** `MultiAttribute*` and `*MapTest` — Vellum has no multi-valued-attribute or
map operation type; the single-valued attribute and reference tables cover the modelled cases.

## What Tier 1 surfaced

More divergences pinned by tests — all cases where Vellum's model is finer or simpler, now explicit:

- **Graded vs binary multi-reference verdicts.** EMFStore distinguishes add/add at the *same* index (no
  conflict) from a *different* index (conflict); Vellum grades every add/add of the same element `SOFT`
  (auto-mergeable) regardless of index, and treats different-element interactions (except remove/remove) as
  `SOFT` rather than the upstream binary conflict/no-conflict.
- **Remove/remove converges.** EMFStore's `conflictRemoveRemoveSameObject` flags two removes of the same
  element; Vellum converges them to `NONE` (idempotent, order-independent).
- **Incoming wins existence in a delete merge.** Vellum's Merger always applies the incoming ops and only
  chooses whether to re-apply the local ones, so a remote delete removes the element under *either* policy —
  accept-local keeps the local edit as (now inert) pending but does not resurrect the element. A deliberate
  simplification relative to EMFStore's resurrect-on-accept-mine; documented in `DeleteMergeHarvestTest`.

## Tier 2 — operation semantics (landed)

Eighteen cases from `recording.test`, targeting the per-operation-type edge cases Vellum's generic
`OperationApplyTest`/`AlgebraAxiomsTest` do not pin (not the invariants they already cover):

- `AttributeOperationSemanticsHarvestTest` (4), `SingleReferenceOperationSemanticsHarvestTest` (4) — from
  the `AttributeOperationTest` / `SingleReferenceOperationTest` families: **unset** (set to `null`), setting
  a previously-unset value, reverse and double-reverse of each, and a two-edit chain reversed in order.
- `MultiReferenceOperationSemanticsHarvestTest` (4) — from `MultiReferenceOperationTest`: add/remove of
  **several** values at once, the apply/reverse round trip, remove-all "unset", and index clamping on an
  out-of-range add.
- `CreateDeleteSemanticsHarvestTest` (3) — from `CreateDeleteOperationTest`: the create/delete round trip
  over a **multi-element subtree** (`complexDelete` / `clearContainmentTree`), state restored on reverse,
  and delete-absent robustness.
- `CompositeOperationSemanticsHarvestTest` (3) — from `CompositeOperationTest`: reverse undoes the
  sub-operations in reverse order, `subOperationsStar` flattens nesting, and a nested composite applies all
  its leaves.

**Skipped (no Vellum analog):** `MultiAttribute*` / `MultiReferenceSet*` (no multi-valued-attribute or
explicit set-reference operation type), and the recording-layer tests (`OperationRecorderTest`,
`OperationManagerTest`, `SimpleOperationObserverTest`) — those belong with Tier 3.

**Finding:** unlike Tiers 1's conflict/merge, Tier 2 surfaced *no* divergences — every operation-semantics
case passed first-run against Vellum's algebra, confirming it faithfully implements the same apply/reverse
contract (including `null`-unset and subtree create/delete) for the modelled operation types.

## Tier 3 — notification recording (landed)

Thirteen cases from `changetracking.test`, run against Vellum's `emf.NotificationChangeRecorder`: edit a
live EMF model and assert the operations the recorder translates the notifications into. This is the one tier
that needed **new infrastructure** — `src/test/resources/models/topology.ecore`, a `Node` metamodel whose
references deliberately span a plain 1:1, a 1:1 / 1:N / N:M opposite pair, and containment (the analog of
EMFStore's `TestElement`) — plus `NotificationHarvestSupport`, which installs the recorder over a live
resource and reads back the pending operations.

- `AttributeNotificationHarvestTest` (3), `SingleReferenceNotificationHarvestTest` (2),
  `MoveNotificationHarvestTest` (1) — the one-sided cases: a set/unset/change or a move records exactly one
  operation of the expected shape.
- `TopologyNotificationHarvestTest` (5) — from the `Topology1to1/1toN/Nto1/NtoN` tests: editing a
  bidirectional reference.
- `ContainmentNotificationHarvestTest` (2) — from `ContainmentNotificationTest`: containment add/remove.

**Findings (recorder behaviour the harvest pinned):**

- **Bidirectional edits record both sides.** EMFStore records one op per bidirectional edit and relies on EMF
  to maintain the opposite on replay. Vellum's operations do not auto-maintain opposites (opposite metadata
  is for the conflict detector), so the recorder records *both* notifications EMF fires — and that is exactly
  what makes replay reproduce the bidirectional state (`bothRecordedOperationsReplayToTheBidirectionalState`
  confirms it). A 1:1, 1:N, N:1, or N:M edit is therefore two operations.
- **Containment add/remove is asymmetric.** An add folds the container-side opposite (`parent`) into the
  containment notification — two ops (`Create` + `MultiReference` add). A remove clears the container with its
  own SET notification — three ops (`SingleReference` `parent → null`, `MultiReference` remove, `Delete`).
- **No-opposite edits stay single.** A plain single reference, an attribute, and a move each record exactly
  one operation.

## What the harvest surfaced (the point of doing it)

A behavioral **divergence** that is easy to miss without the upstream cases as a foil:

- **Convergent same-value edits.** EMFStore reports a conflict when two clients set the *same* feature to the
  *same* value (`noConflictAttributeSameValue` / `noConflictSingleReferenceSameValue` both assert a conflict
  bucket). Vellum deliberately returns `NONE` — a convergent edit is not a conflict. Vellum's behavior is
  arguably better; the value of the harvest is that it *forces the decision into the open* and pins it with a
  test, rather than leaving it implicit.
- **Finer severity than the upstream binary.** EMFStore's detector answers conflict/no-conflict; Vellum
  grades `HARD`/`SOFT`/`NONE`, so an ADD/ADD index collision is `SOFT` (auto-mergeable) where upstream is
  binary. Harvested cases are written to the graded verdict.

## Effort calibration & next tiers

The slice took a small, bounded effort per case once the substrate existed: read the upstream scenario,
map the EMF manipulation to direct operations, assert Vellum's semantics. Substrate is a one-time cost and
is now paid.

All three planned tiers are complete:
1. ~~**Conflict/merge**~~ — **done** (Tier 1): the `conflictdetection.test` catalog and the `*MergeTest`
   family, 37 cases total including the POC.
2. ~~**Operation semantics**~~ — **done** (Tier 2): the `recording.test` operation edge cases, 18 cases.
3. ~~**Notification recording**~~ — **done** (Tier 3): the `changetracking.test` topology cases against
   `NotificationChangeRecorder`, over a new `topology.ecore`, 13 cases.

**Total: 68 harvested cases**, and — as important as the count — a documented set of behavioural divergences
and recorder properties (graded vs binary conflict verdicts, convergent same-value/remove edits, incoming
wins a delete merge, both-sides recording of bidirectional edits, the containment add/remove asymmetry) that
are now pinned by test rather than left implicit.

**Deliberately not harvested** (out of scope for these tiers): the `ESTest` framework/mocks, the UI and
Hessian-server bundles, EMF-`Resource` persistence, `MultiAttribute`/`Map`/`MultiReferenceSet` operation
types (no Vellum analog), and the recorder *plumbing* tests (`OperationManagerTest`, `SimpleOperationObserverTest`)
as distinct from the notification-translation tests harvested in Tier 3.

## Audited against the code

Read against the harvest packages per the [audit ledger](design-note-audit-ledger.md). **No findings.**

The headline count is exact. `find … -name '*HarvestTest.java'` returns **19** classes; `@Test` methods across
them total **68** — precisely "68 harvested cases across 19 classes". Of every countable claim checked in this
sweep, this is the only one that matched to the digit, and it is worth asking why: the number describes a set
whose members all live in one place, share one naming convention, and are counted by a command anyone can
re-run in seconds. The counts that rotted elsewhere described sets scattered across packages and modules, where
re-deriving the number is a small research project rather than a one-line check.

**The lesson is not "be more careful with numbers."** It is that a claim's durability depends on how cheap it
is to re-verify. Where a count is one `find` away it stays true; where it costs ten minutes it drifts. So state
counts about sets that are cheap to enumerate, and for sets that are not, point at the code that enumerates
them instead.

The `~579 @Test methods` attributed to the upstream EMFStore suite is not checkable from this repo — correctly
hedged with a `~`, and about an external project — so it is recorded here as unverified rather than confirmed.
