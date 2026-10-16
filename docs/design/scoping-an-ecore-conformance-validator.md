# Scoping an Ecore conformance validator, against the promotion constraint

**Status:** scope only — nothing is built *of the validator this scopes*. **The adoption decision it would serve
was taken on 2026-10-16 and the answer is no**: §10 settles the premise, and §11 is the cheaper pair of changes
that replaces it. **Both halves of §11 are now built** — §11.2 here, §11.1 in Sonoteca (D-398) — and §11.1 says
why it did not use this repository's `EmfValidationConstraint` to do it. The rest of this document stands as the
scope to pick up if §10's trigger ever fires — and **§10's trigger has since been asked prospectively and
answered**: [ADR 0019](../adr/0019-optional-per-writer-metamodel-conformance.md) decides *what a governed project
does about a violation* (three postures, chosen per writer, accepting-and-flagging by default) and leaves this
note's scope as the piece that makes any of it reachable for Ecore at all — its slice 2. §3 and §5 below are the
parts ADR 0019 depends on and does not restate.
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

## 10. The premise, settled: Sonoteca does not need governance

**Decision: do not adopt conformance-per-commit.** Not for the embedded library that ships today, and not for the
central server as currently specified. The reasoning is five facts and one judgement, and the judgement is marked.

**Fact 1 — there is exactly one writer, and it is the editing domain.** Every write Sonoteca makes is *recorded*
from an EMF model mutation. One file in the product mentions Vellum's operation types at all,
`VellumChangeHistory`, and it reads them to draw the History page. Nothing builds a `ChangePackage` by hand: not
the import applier, not Backfill, not the merge or split wizards, not the metadata mappers.

**Fact 2 — the ungoverned commit path is already a trust boundary.** `CommitValidator` runs on *every* commit,
governed or not, from the engine's id index rather than a materialised project: the package is bounded, every
operated element exists in the base or is created earlier in the package, a delete targets something that exists,
a create targets something that does not, and no operation may *leave* an edge naming an id that neither exists
nor is created anywhere in the package. Referential integrity against the base is enforced today.

**Fact 3 — so conformance adds metamodel semantics only, and most of those are unreachable.** Through generated
EMF API, a feature that the class does not declare cannot be set, a value of the wrong type cannot be assigned, and
an abstract class cannot be instantiated: those are compile-time properties of the generated model code, not
runtime hopes. What stays reachable is the short list EMF permits at runtime and reports only when you ask it to —
**an unset required feature, a many-valued feature past its upper bound, and a datatype or OCL constraint**.

**Fact 4 — and that short list is checked by nothing today, which is a real gap with a cheap fix.** Nothing in
Sonoteca constructs an `EmfValidationConstraint`, a `Diagnostician` or an `IntegrityChecker`; the L2 validation job
checks domain rules of its own. So the remainder of Fact 3 is unchecked — and the instrument for it already exists
on the shelf, needs no commit-path cost, and fits the surface Sonoteca already shows problems in. §11.

**Fact 5 — the cost is the one this line of work has been paying all month.** 4.5× the garbage per commit before
the validator walks anything, on the path where both import `OutOfMemoryError`s happened; the promotion hazard of
§3, which every existing walker in Vellum would have walked into; a per-node `lastConformant` that makes the first
commit after every restart and every promotion a *full* validation; and a new runtime failure class — a refused
commit that is structurally well-formed — with no surface in the product to show it.

**The judgement:** enforcing at commit time what one trusted writer cannot express, at that price, is the wrong
trade. Conformance validation is a defence against writers you do not control. Sonoteca controls its only writer.

### When this flips, written as a trigger rather than a feeling

Adopt the scope above when a **writer that is not this build** can commit:

- an HTTP or RPC endpoint that accepts change packages from something other than the product (a scripted importer,
  an integration, a third-party client);
- a central server taking commits from **product builds of different versions** — which is the multi-user case of
  09 §6.2 the moment two installations are not upgraded together;
- a hand-written migration or repair tool that constructs model state directly rather than through the editing
  domain. (The existing `LibraryMigration` and the promotion path both *share* rather than commit, and conformance
  is enforced only on commits, so they would be caught late and confusingly — one more reason §11's instrument is
  the better fit for them.)

## 11. What replaces it: two cheap changes, neither of them a validator on the commit path

**11.1 Put EMF's own validation into the sweep that already exists.** `EmfValidationConstraint` is built, and it is
the complete answer to Fact 3's remainder — intrinsic constraints, required features, bounds, and any registered
`EValidator`. It materialises the project, which is exactly why it belongs on a schedule and not on a commit: the
semantic sweep has a scheduler, the Problems view has a surface, and detection latency for "a required feature is
unset" is measured in minutes without consequence.

~~This is one constraint added to a checker that is already assembled, not new machinery.~~ **That last sentence
was wrong and this document's own Fact 4 says so**: nothing in Sonoteca constructs an `IntegrityChecker`, so
there was no assembled checker to add a constraint to.

**Built on the Sonoteca side, 2026-10-16** (Sonoteca D-398), and *not* by constructing this class — which is the
part worth recording here, because the next person to read §11.1 will reach for it:

- **The class takes a `Project` and the sweep holds the live EMF graph.** Using it would mean mapping EMF to a
  `Project` and back, a second full copy of the library — the restart `OutOfMemoryError` that Sonoteca's own
  D-262 is about — and its findings come out as `ModelElementId`s, which no Sonoteca view can draw. So the
  semantics transfer and the class does not: leaf diagnostics only, a severity threshold at `WARNING`, the
  offending element out of the diagnostic's `data`.
- **`check(Project)`'s one `diagnostician.validate(root)` per root is also the wrong shape for a budgeted
  caller**, measured on Sonoteca's model: **better than half of its 100 ms display-thread budget over a
  5,000-track library**, warm, in a call that cannot yield. `Diagnostician.VALIDATE_RECURSIVELY` (public since
  EMF 2.14) lets the caller iterate instead and ask about one object at a time — **a couple of microseconds an
  object, a hop in single-digit milliseconds** — which is what made the pass schedulable at all. Anything here
  that ever wants to validate incrementally wants that lever too. (No millisecond figure, on purpose:
  Sonoteca's `SemanticSweepScaleTest` prints them because three runs on one machine gave 60.9, 54.3 and
  54.8 ms, and an earlier unwarmed probe said 89–130. Its D-398 records quoting those as facts twice.)
- **One hazard this class is exposed to as written.** It builds a fresh `Diagnostician` and context per `check`,
  so it is safe today; a caller that cached either across calls would get a false *"an object may not circularly
  contain itself"* about the root, because `EObjectValidator.validate_NoCircularContainment` marks the first
  object it is given in a context and complains if asked about that one again.

**11.2 Detect metamodel skew, which is the valuable 5% of governance and costs nothing.** What a central server
genuinely cannot trust is not a client's *structure* — `CommitValidator` has that — it is a client's *vintage*: a
build generated from an older `.ecore` committing into a library shared under a newer one. ADR 0008's metamodel id
is precisely the handle for that, and the check is a string comparison with no resolve, no walk and no validator:
the committing client declares the metamodel id it was generated from, and the server refuses a mismatch.

**Built, 2026-10-16.** The seam is `RepositoryEndpoint.commitDeclaring(…, declaredMetamodelId)`, and
`RepositoryService` refuses a mismatch with `CommitRejectedException.Reason.METAMODEL_SKEW`. What it is:

- **A string comparison against the project row**, `equals` and not normalised — a metamodel id is an opaque token
  the embedder chose (ADR 0008 Option B), so trimming or lower-casing would be the server inventing an equivalence
  nobody declared. No resolve, no walk, no validator, O(1) per commit.
- **Before the lock and head checks**, which is the order a client needs: those two mean "retry differently", this
  one means "do not retry". A skewed client told to update would merge, retry, be refused again, and loop.
- **Through one commit body.** Every overload — plain, tokened, merge — funnels into the method that performs the
  check, so there is no second path to forget it on.
- **Skipped in both the absent cases**: a client that declares nothing (every client written before the method
  existed), and a project with no recorded metamodel id. The second is every library Sonoteca creates today — all
  of its `share` calls use the three-argument overload — so the check is inert there until the embedder records
  one, which is the remaining half of adopting it.
- **Carried by every transport**, proven by a round trip per wire rather than asserted: the JSON port's
  `X-Declared-Metamodel` header (buffered and streamed), the Hessian map wire's request field, the Hessian RPC
  dialect, and the hybrid's stream header frame. A declaration an endpoint cannot carry is *refused*, never
  dropped — the `commitDeclaring` default throws, because the idempotency token taught that a silently dropped
  capability is worse than an absent one.
- **Counted and exported** as `vellum_commit_metamodel_skew_rejections_total`: one rejection is a misconfigured
  client, a rising rate during a rollout is the rollout.

Tests: `MetamodelSkewAtTheCommitSeamTest` (the rules and the two skips),
`ADeclaredMetamodelSurvivesEveryTransportTest` (arrival, per wire),
`SessionScopedRepositoryCarriesEveryEndpointCallTest` (the guarded adapter, which is also where extending that
guard found lease renewal silently unavailable over every Hessian route — a second instance of the dropped-token
shape, fixed in the same change).

> **Which is the useful shape of this whole investigation.** The question was "should we pay 4.5× per commit to
> enforce a schema?" and the answer is that the expensive mechanism was aimed at a cheap problem. The part worth
> having — *this client is not from the future* — needs a string comparison. The part that costs a resolve per
> commit re-checks what generated code already makes unrepresentable.
