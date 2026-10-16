# Scoping an Ecore conformance validator, against the promotion constraint

**Status:** scope only — nothing is built, and the adoption decision this would serve has not been taken.
**Date:** 2026-10-16.
**Related:** [ADR 0008](../adr/0008-framework-neutral-model-mapper-seam.md) (Option B: the stored metamodel artifact),
[ADR 0013](../adr/0013-enforcing-the-rubric-grammar.md) (the reusable validator, the incremental-validation
contract, and the repair-vs-reject posture),
[ADR 0017](../adr/0017-snapshots-without-a-resident-project.md) (§4.4 and phase 11 — the promotion constraint),
`ResolvesPerCommitBenchmarkTest` (what governance costs per commit),
`WhoLeavesALazyProjectLazyTest` (which walkers promote).

## 1. The question

A project is **governed** when `RepositoryService.commit` can build a `ModelValidator` for it, and a governed
commit resolves the base, applies the change and validates the resulting state — *on every commit*. Measured, that
is 31 resolves against 2 over 30 commits at snapshot interval 25, and **4.5× the garbage per commit**
(`ResolvesPerCommitBenchmarkTest`, re-confirmed 2026-10-16).

Sonoteca is ungoverned, and not by choice: nothing can build a validator for it. This document scopes the piece
that is missing — a validator reconstructed from a stored `.ecore` — and scopes it **against the one constraint
that makes the obvious implementation wrong**: a validator that reads a lazily-resolved project through
`Project.element` materialises the whole library, which is exactly what ADR 0017 exists to prevent.

## 2. What already exists, and what each piece proves

| Piece | State | What it tells us |
|---|---|---|
| `RepositoryService.uploadMetamodel(String, byte[] ecore)` | built | The storage half of ADR 0008 Option B is **already specified for Ecore** — the parameter is named `ecore` and `downloadMetamodel` calls the bytes "opaque `.ecore`". |
| `ConformanceValidatorFactory` | interface only; the field defaults to `NONE` | Nothing in main code can turn those bytes into a validator. The seam is right; the implementation was never written. |
| `RubricValidator` | built, for `rubric-json`, in the JSON-LD client kit | The only `ModelValidator` there is. It is the reference for *shape* (full + incremental, violation vocabulary) and a warning about *access* (§3). |
| `EmfValidationConstraint` | built, in the EMF client kit | The obvious EMF route exists and shows what it costs: it calls `mapper.toResource(project, …)` and runs `Diagnostician` per root — **the whole library as `EObject`s**. |
| Nothing in Sonoteca | — | No call to `uploadMetamodel`, no factory installed. `EmbeddedRepository.share` passes a project and a log message. |

**So the gap is one class plus two lines of wiring, and the hard part is none of that.** It is what the class is
allowed to touch.

## 3. The promotion constraint, stated exactly

`BlobBackedProject` keeps an overlay over the stored bytes. Of its readers:

- **`element(id)` promotes.** It decodes out of the base and *keeps* the result in the overlay, because
  "a handed-out element must be the one that is kept" (ADR 0017 §4.4). A walk through it over N elements leaves N
  elements resident.
- **`elementForReading(id)` does not.** It decodes and hands back, keeping nothing. Its contract says do not retain
  and do not mutate.
- **`contains(id)` does not.** Overlay lookup, tombstone test, then the index — it never decodes at all. Existence
  checks are free.
- **`elementIds()` does not.** Iterating ids is an index walk.
- **`residentElements()` is the instrument.** It is how `WhoLeavesALazyProjectLazyTest` turns "this walker is lazy"
  into an assertion rather than an argument.

**The audit, done for this scope and worth stating plainly: every whole-state walker in this repository reads
through `element(id)`.** All five integrity constraints — `SingleContainerConstraint`,
`ReferentialIntegrityConstraint`, `KeyedUniquenessConstraint`, `SiblingUniquenessConstraint`,
`ContainmentAcyclicConstraint` — and `RubricValidator.validate(Project)`. Two of them are already pinned as
promoting; the others are the same shape and have simply never been asked.

**And the leak is not only in whole-state walks.** `RubricValidator.checkReference` tests the target with
`project.contains(target)` — free — and then reads the target's class with `project.element(target).type()`, which
promotes **the target**. So validating one element promotes its referenced neighbours: a Sonoteca `Release` pulls
in its tracks, each track its contents, each content its files. A per-element validator written in the local idiom
still materialises a connected component.

> The fix for that one line is `elementForReading(target).type()`. The better fix is not to decode the target at
> all: the type is the second field of an element's framing in the blob, and `SnapshotIndex` already reads an id's
> hash at an offset without constructing anything. A `typeAt(offset)` would answer every reference-type check from
> the bytes. That is a named follow-on, not a prerequisite.

## 4. Three shapes

### Shape A — EMF's `Diagnostician` over a materialised resource

What `EmfValidationConstraint` does today. Map the `Project` to an EMF `ResourceSet` and validate each root.

- **Gets:** everything EMF checks, free — intrinsic constraints, datatype bounds, and any registered `EValidator`,
  including generated and OCL constraints. No semantics to re-implement and none to get wrong.
- **Costs:** the entire library as `EObject`s, per commit. That is the restart OOM (#262) and ADR 0017 phase 11,
  on the commit path, at ~1.5 KB per element resident *plus* the EMF representation on top.
- **Verdict:** correct and unusable on the commit path. Keep it where it is — a scheduled sweep, which Sonoteca
  already has a scheduler for (the semantic sweep, #217) and a surface for (the Problems view, L2, #71).

### Shape B — a per-element Ecore interpreter against `elementForReading`

Load the `.ecore` into an `EPackage` once per metamodel id (the factory is already cached per id), then validate
**only the affected elements**, reading each with `elementForReading` and answering existence with `contains`.

What it can check without materialising anything, per element:

- the type resolves to an `EClass` in the metamodel, and that class is not abstract;
- every declared attribute's value is of the declared `EDataType`, within any declared bounds, and present when
  `lowerBound >= 1`;
- every declared reference's cardinality is within `[lowerBound, upperBound]`;
- every reference target **exists** (`contains`) and **is of a conformant class** (`elementForReading(target).type()`,
  or a `typeAt` lookup);
- no feature is set that the class does not declare;
- the containment back-pointer, if this codec keeps one, names an owner that holds the element.

What it **cannot** check this way, and this is the honest part of the scope:

- **anything an `EValidator` or OCL constraint says.** Those are written against `EObject`s. Running them means
  Shape A.
- **global invariants** — keyed uniqueness, sibling uniqueness, containment acyclicity, "exactly one container" —
  because each is a property of the *whole* state, not of an element. §5 is about this.
- **Costs:** the per-element work is proportional to the change, not the library; promotion is zero by
  construction and provable with `residentElements()`.

### Shape C — B on the commit path, A on a schedule

Governance then means: **per-element conformance is enforced at commit; global invariants are swept.** A commit
cannot introduce a mistyped attribute, an unknown class, a dangling reference or an out-of-bounds multiplicity. A
commit *can* introduce a duplicate key, and the sweep finds it afterwards, in a surface that already exists for
exactly that.

**This is the recommendation**, and the honest cost of it is a weaker promise than "the metamodel is enforced":
two classes of violation are detected late. Say that in the operator guide rather than discover it.

## 5. The referrer problem, which is the only genuinely hard part

A create or a delete changes the validity of elements the change never names. Delete an `Artist` and every
`Recording` that referenced it becomes dangling; create one and nothing else moves. `RubricValidator` handles this
by scanning the whole resulting state whenever the change is structural — and an import creates thousands of
elements per cohort, so on Sonoteca's library *every import commit* would take that scan.

Three ways out, in increasing cost:

1. **Scan, but non-promoting.** Keep the O(library) walk and do it through `elementForReading`, so it costs time
   and garbage but no residency. At 4,601 elements the index pass is 50 bytes an element; a referrer scan reading
   every element is more. **Measure it before choosing anything else** — if a scan of the real library fits the
   commit budget, this is the whole answer and the other two are speculation.
2. **Make the change carry its referrers.** A delete is only conformant if nothing references the deleted element
   — and the *client* knows what references it: the EMF editing domain maintains opposites, so the command that
   deletes an `Artist` already visits its `Recording`s. If the change package must include those updates, the
   server validates locally and the scan disappears. This moves a burden to the client and needs a rule the client
   can be held to, which is a bigger change than it sounds and a better one than it sounds.
3. **A reverse-reference index in the blob.** A `FORMAT_6` trailer, additive exactly as the digest and the chain
   were. ADR 0017 §5.1 already states the bar for this kind of thing: take it "only if the skip-walk shows up in a
   measurement, not on the argument that it obviously would." So: option 1 first, and this only if 1 fails.

## 6. The decision rule, written before the numbers

- If a **non-promoting referrer scan** of a real Sonoteca library fits inside the commit budget, build Shape C with
  option 1 and stop.
- If it does not, the next step is option 2 (a client-side rule), not option 3 (a format change), because option 2
  removes the scan and option 3 only makes it cheaper.
- If per-element validation alone cannot fit the commit budget, **governance is not adoptable on the commit path at
  this scale** and the answer is a sweep-only posture — which is what Sonoteca has today, named honestly.

## 7. What to measure first, and in what unit

**Peak and residency, not allocation.** `ResolvesPerCommitBenchmarkTest` is denominated in
`getThreadAllocatedBytes`, and its 4.5× governance ratio is a garbage ratio: it was re-run on 2026-10-16 after two
changes that cut what a resolve *retains* and it did not move by more than run noise, because a lazy read allocates
what a materialising one allocates. A validator's promotion shows up in **residency**, so the instruments are
`residentElements()` for the invariant and a retained-heap arm (or `TransientHeapConcurrencyBenchmarkTest` pointed
at a governed commit) for the budget.

Three measurements, in order:

1. **`residentElements()` after a governed commit** on a blob-backed base, at 4,601 and 30,292 elements, for each
   shape. Shape B's answer must be "the affected elements and nothing else". This is a unit test, not a benchmark.
2. **A non-promoting referrer scan** over the real dataset: time and garbage per structural commit.
3. **An import-shaped governed commit** — thousands of creates in one package — because that is the commit shape
   Sonoteca's worst case has, and the one both OOMs came from.

## 8. The tests this would need

- A `residentElements()` guard per shape, in the pattern `WhoLeavesALazyProjectLazyTest` established: the claim is
  "this validator leaves a lazy project lazy", and it is an assertion or it is an argument.
- The `ModelValidator` contract test both ways: the incremental result must equal the full result on a conformant
  base (ADR 0013's stated contract: the incremental result must equal the full one on a proven base), including for structural changes.
- A `ConformanceValidatorFactory` test over the *actual* Sonoteca `.ecore`, asserting it builds a validator — the
  factory returning `Optional.empty()` is indistinguishable from an ungoverned project at the commit path, so a
  factory that silently fails to parse would look exactly like today.
- The negative case nobody will write by accident: a governed commit that **must be refused**, end to end, with the
  violation reaching the surface Sonoteca shows it on.

## 9. Where the code lives

The server stays metamodel-agnostic (ADR 0001, ADR 0008): it holds the factory and hands it opaque bytes. So the
Ecore factory **cannot** live in `repository-server`, which has no EMF dependency and must not acquire one. It
belongs beside `EmfModelMapper` in an EMF module — `repository-emf` or the EMF client kit — and the assembler
installs it: for Sonoteca, `EmbeddedServerLauncher`, with `withConformanceFactory(...)`.

Two prerequisites on the Sonoteca side, neither of them hard and neither of them optional:

- **`uploadMetamodel` at share.** `EmbeddedRepository.share` must upload the `.ecore` the product generated from,
  or the project has no recorded metamodel and is ungoverned whatever the server can build.
- **A migration for existing libraries.** A library shared before this has no stored artifact; recording one is a
  write, and a library whose stored state does not conform to the uploaded metamodel will have its *first* governed
  commit refused. That ordering — upload, then validate what is already there, then enforce — is the migration, and
  it is where a real adoption would actually fail.

## 10. What this does not decide

Whether Sonoteca should adopt governance at all. For an embedded single-user library the EMF editing domain
already enforces the schema on the way in, so what governance buys is enforcement against a *different* writer:
sync, promotion, a future central server, or a bug in the product's own command stack. That is a real thing to want
and it is not free — 4.5× the garbage per commit before the validator does any work. **The premise is worth
settling before the measurements**, because if the answer is "the client is the only writer and it is trusted", none
of the above needs building.
