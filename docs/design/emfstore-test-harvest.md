# Harvesting EMFStore's client test coverage

**Status:** proof of concept landed. 17 harvested cases across two categories, all green.

The original EMFStore client suite (`eclipse-emfstore/org.eclipse.emf.emfstore.core`) carries ~579
`@Test` methods of hard-won edge-case coverage. This note records how — and how far — that coverage can be
harvested into Vellum, and what the first slice found.

## Posture: harvest scenarios, not code

Two constraints both point to the same method — **re-derive each case in Vellum's idiom; never copy code.**

1. **License.** EMFStore is **EPL v1.0**; Vellum is internal. Copying test source would make a
   derivative-work/compatibility problem. The *catalog of situations they thought to test* is the asset —
   re-expressed in our own words and API, it carries no upstream code.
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

Recommended order from here:
1. **Finish conflict/merge** (`conflictdetection.test` remainder + the `*MergeTest` family) — highest value,
   same substrate.
2. **Operation semantics** — the rest of `recording.test` (apply/reverse/reverse-apply/cancellation per op
   type), direct-construction style.
3. **Notification recording** — `changetracking.test` topology cases against `NotificationChangeRecorder`
   (needs a small EMF torture `.ecore` to complement the core-level conventions).

Realistic yield across tiers 1–3: on the order of 150–250 high-value cases, most of them edge cases the
current operation/conflict/merge core does not yet hit.
