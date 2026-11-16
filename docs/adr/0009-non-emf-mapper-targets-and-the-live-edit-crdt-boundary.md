# ADR 0009 — Non-EMF mapper targets and the live-edit/CRDT boundary

- **Status:** Accepted — a direction-and-boundary record that commits no phases of its own. Of the three follow-ups
  it authorizes, the first two are built: `JoinMergePolicy` through tiers A, B and C, and the JSON-LD `ModelMapper`
  in `repository-clientkit-jsonld`. The third, a live-edit CRDT layer over the presence channel, is left for an ADR
  of its own (see *Implementation phases*).
- **Date:** 2026-08-15
- **Deciders:** Vellum maintainers
- **Related:** [ADR 0008](0008-framework-neutral-model-mapper-seam.md) (the `ModelMapper` seam and the six-point
  structural contract this ADR applies to two new candidates),
  [ADR 0001](0001-repository-module-split.md) (the framework-free `core`; pluggable SPI seams),
  [ADR 0006](0006-offline-first-client-architecture.md) (the offline-first client and realtime/presence runtime this ADR builds the
  live-edit boundary on top of)

---

## Context

[ADR 0008](0008-framework-neutral-model-mapper-seam.md) made Vellum's framework boundary explicit: a `ModelMapper<M>`
projects a framework model `M` into the neutral `Project`, and a framework is adaptable when it satisfies a six-point
**structural contract** — stable position-independent identity (the gate), a named type per object, named typed
features (attribute vs reference), containment as a distinguished reference kind, multiplicity + ordering, and an
identifiable metamodel. EMF is the first implementation; the ADR invited exploration of others.

Two candidates were raised for a deeper feasibility pass — **JSON Schema / JSON-LD** and **CRDT**. Working through
them surfaces that "adaptable framework" was, for EMF, hiding **two axes the EMF case let us conflate**, and the two
candidates each stress a *different* one:

1. **Structural projection** (the ADR 0008 contract) — can the thing become a `Project`?
2. **Change capture** — do we *observe operations*, or must we *diff two snapshots to recover them*? EMF hands Vellum
   fine-grained operations for free through a change recorder on its notification model. A substrate edited
   out-of-band as text emits no notifications, so its operations must be *reconstructed by diffing* — and diff quality
   is bounded by identity (below).
3. **Merge semantics** — Vellum is **detect-and-resolve**: optimistic concurrency, reservation-based conflict
   detection ([`conflict/ReservationConflictDetector`](../../repository-core/src/main/java/com/humanfactor/emf/repository/conflict/ReservationConflictDetector.java)),
   and an explicit three-way merge ([`merge/Merger`](../../repository-core/src/main/java/com/humanfactor/emf/repository/merge/Merger.java))
   whose outcome is a *surfaced, reviewable conflict*. A conflict is a first-class result, not a failure.

JSON is mostly a **change-capture** question. CRDT is entirely a **merge-semantics** question — it is *not a metamodel*
at all, so the ADR 0008 contract barely applies to it. Treating both as "another Ecore" would be a category error;
this ADR records where each actually lands.

### What the core already fixes in place (the facts these decisions rest on)

- **Identity is a random/​named UUID.** [`ModelElementId`](../../repository-core/src/main/java/com/humanfactor/emf/repository/model/ModelElementId.java)
  is a UUID (random, or name-seeded) — stable, position-independent, globally unique. The gate is met by *assigning*
  identity; a substrate that supplies its own stable id maps for free, one that does not needs an identity layer first.
- **Ordering is positional.** Many-valued operations are **integer-index** based
  ([`operation/MultiReferenceOperation`](../../repository-core/src/main/java/com/humanfactor/emf/repository/operation/MultiReferenceOperation.java)
  carries an `int index`). Two concurrent inserts at the same index **do not commute** — which is *why* the detector
  raises a conflict rather than silently interleaving them.
- **Order significance is per-feature declarable.** [`conflict/FeatureConflictPolicy`](../../repository-core/src/main/java/com/humanfactor/emf/repository/conflict/FeatureConflictPolicy.java)
  already lets a feature be declared `unordered(...)` (relaxing ordering conflicts) or `keyedBy(...)` (raising
  uniqueness conflicts), without touching the strategy.
- **The reservation vocabulary is open, and merge policies are pluggable.** A new kind of conflict claim is a new
  `Reservation` + `ReservationContributor`; automatic resolution ships as
  [`merge/PreferLocalPolicy`](../../repository-core/src/main/java/com/humanfactor/emf/repository/merge/PreferLocalPolicy.java)
  / [`PreferIncomingPolicy`](../../repository-core/src/main/java/com/humanfactor/emf/repository/merge/PreferIncomingPolicy.java)
  — deterministic last-writer-wins-style auto-resolvers that already exist.
- **Realtime/presence is in place.** The offline-first client (ADR 0006) already carries a WebSocket presence channel
  down to per-element and character-cursor granularity, plus realtime auto-update — the substrate a live-edit layer
  would sit on.

## Decision

Record three findings and adopt them as direction, **without changing the core**:

1. **JSON-LD is a first-class `ModelMapper` target; plain JSON + Schema is conditional on identity.** Pursue
   `ModelMapper<JsonLdDocument>` as the intended *second* (non-EMF) implementation of the ADR 0008 seam, to prove the
   seam is genuinely framework-neutral. Do **not** treat anonymous JSON as a drop-in: adopt it only where the producer
   supplies stable per-object ids.

2. **CRDT is a merge technology, not a mapper target — keep it on the runtime side of a firm boundary.** Adopt the
   **live-edit composition**: a CRDT (or OT) governs *intra-version* live co-editing in the editor/presence layer;
   Vellum's operation-based versioning governs *inter-version* history. They compose at the **commit** seam — the
   converged live state is snapshotted into one `ChangePackage`. Explicitly **reject** replacing Vellum's merge with
   CRDT convergence.

3. **Ship the cheap CRDT slice first, inside existing seams.** A `MergePolicy` that resolves a designated feature by a
   supplied **semilattice join** gives state-based-CRDT (CvRDT) semantics on *selected* features with no conflict
   surfaced — no core change, reusing the `FeatureConflictPolicy` / merge-policy seams. This is the low-risk entry
   point that does not commit to the full live-edit layer.

## Options considered

### JSON Schema / JSON-LD

The two split precisely on the gate, which makes them a good illustration of ADR 0008's central claim.

**A. Plain JSON + JSON Schema.** Scorecard against the contract: containment (JSON nesting) ✅, multiplicity/ordering
(arrays → ordered features) ✅, metamodel id (`$id` is a URI — a perfect `metamodelId`) ✅; type name ⚠️ (the matching
`$ref` definition, but `oneOf`/`anyOf` make "the type" non-unique); attribute-vs-reference ⚠️ (imposed by the mapper,
not read from the data); **identity ❌ native**. JSON objects are identified by *path* or a convention key. Where the
producer supplies stable ids this is a near-clean fit; where objects are anonymous and edited as free text it inherits
the raw-tree problem *twice*: ids must be minted and re-derived by heuristic matching on re-import, **and** operations
must be recovered by snapshot diff (arrays/moves being the ambiguous case). The fine-grained-operation advantage —
Vellum's reason to beat a text VCS — then degrades to text-diff quality. **Accepted only conditionally** (identity
supplied), **rejected as a general "ingest any JSON" target.** The condition is met by declaring in the *schema* what
the data omits — identity, type, and the reference/containment split — through a `JsonBinding` seam; the options and
the resolver chains are worked out in [jsonschema-binding-seam.md](../design/jsonschema-binding-seam.md), and the seam
is **built** in `repository-clientkit-jsonld` (package `…clientkit.jsonld.json`), with **all four sketched binding
sources delivered**: `ExplicitBinding` (hand-configured), `SchemaAnnotationBinding` (an `x-vellum-*` vocabulary read
from an annotated JSON Schema), `JsonApi` (the JSON:API profile), and `PositionalBinding` (the always-answers,
low-fidelity fallback). `JsonLift` lifts plain JSON into a `JsonLdDocument` and reuses the JSON-LD mapper; `JsonLower`
and `JsonApiLower` lower back, so plain JSON and JSON:API round-trip (JSON to `Project` to JSON).

**B. JSON-LD (RDF).** JSON-LD is a serialization of RDF, which is *identity-first*, and that single property clears
the gate: **`@id`** → stable global IRI (making even out-of-band snapshot diffs *sound*, matched by id with no
heuristic); **`@type`** → type name; **`{"@id": …}` vs an embedded node** → the reference-vs-containment distinction
read *from the data*; **`@context` / governing ontology (or SHACL shape) IRI** → `metamodelId`. Two designed
adaptations, both already expressible: RDF predicates are **unordered sets**, so default them to
`FeatureConflictPolicy.unordered(...)` with `@list`/`rdf:List` → ordered features (the policy seam, built for EMF's
`isOrdered()`, turns out to be the RDF knob too); and RDF is a **flat graph**, so synthesize a containment spine (the
document/named-graph contains its nodes) and treat the rest as references — cheap because containment is a
*distinguished* reference kind, not a separate mechanism. **Chosen as the intended second implementation** — the
cleanest non-MOF target, and cleanest for exactly the reason the contract gates on.

### CRDT — three interpretations, three verdicts

"Adapt Vellum for CRDT" is ambiguous; the feasibility differs wildly by reading, so the options *are* the readings.

**C. Embed CRDT *values* inside a Vellum model** (a text field backed by a sequence CRDT). Vellum treats attribute
values opaquely; the reservation vocabulary and merge policies are pluggable, so a feature can be declared
never-hard-conflicting and merged by its datatype's join. **Easy, shallow, low-risk** — "store CRDTs in Vellum," not
"make Vellum a CRDT." **Accepted as the cheap first slice** (see Decision 3), because a `JoinMergePolicy` over a
semilattice feature is exactly CvRDT-on-selected-features and needs no core change.

**D. Replace Vellum's merge with CRDT convergence** (never surface a merge). **Rejected.** Three walls: (1) the ops
**aren't commutative** — integer-index list ops would have to become position-identifier ops (RGA/Logoot/fractional
index), a *parallel* operation algebra, not an adaptation; (2) convergence needs **causal metadata** (version
vectors/dots) and **tombstones**, where Vellum is linear-per-branch and carries just enough metadata to *detect*
concurrency — retrofitting per-element vectors and tombstones is the deepest storage/protocol change; (3) decisively,
**automatic convergence discards the product** — LWW silently drops a writer's value and OR-set add-wins silently
resurrects a concurrently-deleted element, which in a *model* repository is semantic corruption, not a cosmetic
glitch. Vellum surfaces conflicts precisely because model edits carry *intent* a lattice-join cannot reconstruct.
Full-CRDT Vellum is a different product that has given up reviewable, intent-preserving merges.

**E. CRDT as the live co-editing layer, Vellum as the versioned system of record** ("Google-Docs-in-the-editor,
Git-underneath"). While N users co-edit the *same checked-out version* live, their keystroke-level edits converge
through a CRDT in the editor/presence layer with no round-trip; on **commit**, the converged state is snapshotted into
one Vellum `ChangePackage` = one version, and history/branching/review/conflict-detection *between versions* are
untouched. The CRDT governs **intra-version live concurrency**; Vellum governs **inter-version history** — different
scopes, no collision. It is **additive** and lands on the presence/realtime work ADR 0006 already shipped. **Chosen as
the architecture** for live collaboration.

## Consequences

**Positive**
- ADR 0008's seam gets a concrete **non-EMF proof**: `ModelMapper<JsonLdDocument>` exercises the contract with a
  substrate whose identity, type, references, and metamodel id all come from a different world (IRIs, `@context`),
  turning "the core is framework-neutral" from a claim into a second passing TCK.
- The **identity gate is validated empirically**: JSON-LD adapts and plain JSON does not, and the *only* structural
  difference that matters is `@id`. That is the ADR 0008 thesis, confirmed by two real candidates.
- The **live-edit/history boundary is named**: collaboration questions now have a place to land (the CRDT layer at the
  editor/presence scope) that does not threaten the versioned core. "Can we do Google-Docs editing?" and "can we keep
  reviewable merges?" stop being in tension.
- A **cheap, shippable CRDT slice** exists inside current seams (`JoinMergePolicy` for semilattice features), so value
  can be delivered before committing to the full live-edit layer.

**Costs / risks**
- **JSON-LD change capture bifurcates by design — both paths are now built (was the open risk; now resolved).** The
  cost this bullet flagged was that high-fidelity capture needs a real editor while file ingestion falls back to a
  snapshot diff. Both are delivered: `JsonLdEditor` emits precise operations as edits happen (the mapper is easy; the
  editor was the real work), and `JsonLdSnapshotDiffer` reconstructs operations from a before/after pair for files
  edited out-of-band — *sound* because `@id`-matched, coarser by design. The remaining distinction is inherent, not a
  gap: editing through Vellum is high fidelity, ingesting an externally-edited file is sound-but-coarser. Nothing about
  the JSON-LD change-capture story is outstanding.
- **The RDF adaptations are real design, not zero-cost.** Defaulting predicates to unordered and synthesizing a
  containment spine are decisions a naive mapper would get wrong; they must be part of the JSON-LD mapper's contract,
  not an afterthought.
- **The live-edit layer (E) is a substantial build**, even though it is additive: mapping the reflective editor's live
  model to a CRDT document, reconciling CRDT→`ChangePackage` at commit, and choosing per-feature granularity (which
  features are CRDT-backed). It is deliberately out of scope for this ADR beyond naming the boundary.
- **Semilattice merge (C/3) narrows applicability by design.** A `JoinMergePolicy` is only correct for features whose
  value type genuinely forms a join-semilattice; declaring it for one that does not silently drops intent — the same
  responsibility caveat `FeatureConflictPolicy.unordered(...)` already carries, and it must be documented as loudly.

**Neutral / watch-items**
- **Positional ordering is the recurring seam.** It is the ADR 0008 caveat for EMF, the array caveat for JSON, and the
  wall for full-CRDT (D). If a *position-identifier* ordered-feature variant is ever built (dense/fractional index),
  it would simultaneously improve concurrent-insert merges for *every* target — a possible future ADR, not this one.
- **`PreferLocal`/`PreferIncoming` are already LWW-shaped.** The distance from today's auto-merge policies to
  CvRDT-on-a-feature is smaller than it looks; the honest gap is per-datatype convergence (OR-set, RGA) and
  commutativity across arbitrary delivery orders, not the *idea* of automatic resolution.

## Implementation phases

None committed by this ADR — it records direction and a boundary. The concrete, independently-shippable follow-ups it
authorizes, smallest first:

1. **`JoinMergePolicy` (CvRDT-on-selected-features). — Tiers A + B + C DONE.** A merge policy that resolves a designated feature
   by a supplied semilattice join, over the existing `FeatureConflictPolicy` / merge-policy seams. No core change.
   Sketched in [join-merge-policy-seam.md](../design/join-merge-policy-seam.md). Delivered end-to-end for the register
   joins (max/min/boolean-or/-and):
   - **Seam + policy** in `repository-core` — `JoinSemilattice`, `JoinSemilattices`, `FeatureJoins`, `JoinMergePolicy`
     (a `HeadlessMergePolicy` decorator that resolves a joinable register and delegates everything else) with law and
     end-to-end `Merger` tests.
   - **Wired** into the workbench's automatic-resolution path: kit `PolicyMerge` composes it ahead of the policy's fixed
     choice and records the actual per-decision side in the merge audit.
   - **Declared** by the user: kit `RegisterJoin` (persistable vocabulary) + RCP `ConflictPolicyService` persistence,
     surfaced in the **Vellum ▸ Conflicts** preference page as a feature/convergence table.
   - **Robust + observable:** a mis-declared join that throws is caught and delegated (never aborts the merge), surfaced
     through a `MisfireListener` → the `System.Logger` warning, the kit `JoinMisfireLog`, and the **Join Diagnostics**
     view (auto-activated on the first misfire).

   Tier **B** (time-based LWW) is **DONE**: `Decision` now carries optional per-side commit metadata (the timestamps
   the ADR flagged as the blocker), `Merger.merge(...)` has an overload that stamps decisions with the local/incoming
   commit times, and `TimeBasedLwwPolicy` (declared via `LwwFeatures`, the sibling of `FeatureJoins`) keeps the later
   writer for a declared single-valued register — a `HeadlessMergePolicy` decorator that composes ahead of / behind Tier
   A (`new JoinMergePolicy(joins, new TimeBasedLwwPolicy(lww, fallback))`). Tier A's register-extraction is shared
   through a `RegisterConflict` helper, and a missing-metadata declaration is surfaced to an `UnavailableListener`
   (mirroring Tier A's misfire hook). Tie-breaks are configurable (default: keep the committed incoming); true
   cross-client tie commutativity would need a totally-ordered tiebreak key (a Tier-B refinement). Tier **C**
   (value-synthesizing joins: OR-set, PN-counter, RGA) is **DONE** too, resolving the blocker the ADR named — the
   binary `MergeChoice` cannot express a *third* value. `MergeResolution` (choice **or** synthesized operations) is the
   richer resolution; `HeadlessMergePolicy.resolve(...)` defaults to wrapping `decide(...)` so every existing policy is
   unchanged, and the `Merger` applies any synthesized operations on top of the incoming base and adds them to the new
   pending list. `SynthesizingMergePolicy` (over the same `FeatureJoins`) claims a register only when the join yields a
   value that is neither operand, emitting an `AttributeOperation` that moves the incoming value to the join; a
   side-selecting join is left to Tier A. The three tiers compose over one registry —
   `new JoinMergePolicy(joins, new TimeBasedLwwPolicy(lww, new SynthesizingMergePolicy(joins, fallback)))` — because
   every decorator now delegates through `resolve(...)`, preserving synthesis downstream. **All three
   `JoinMergePolicy` tiers are complete**; the only remaining ADR 0009 item is architecture E (the live-edit CRDT
   layer), scoped to its own future ADR.
2. **`ModelMapper<JsonLdDocument>` in a new opt-in kit layer** (mirroring `repository-clientkit-emf`): `@id` → identity,
   `@type` → type, `@context`/ontology IRI → `metamodelId`, predicates default-unordered with `@list` → ordered, a
   synthesized containment spine, and the ADR 0008 round-trip conformance test. Sketched in
   [jsonld-model-mapper-seam.md](../design/jsonld-model-mapper-seam.md). **DONE** — built in `repository-clientkit-jsonld`
   (`JsonLdDocument` + `JsonLdModelMapping`, round-trip TCK), the seam's first non-EMF proof. **JSON-text expansion into
   a `JsonLdDocument`** (`JsonLdExpander`, `@context`/`@graph`/`@list`) is also built, as is the **plain-JSON
   `JsonBinding`** from [jsonschema-binding-seam.md](../design/jsonschema-binding-seam.md) — all four binding sources
   (`ExplicitBinding`, `SchemaAnnotationBinding`, `JsonApi`, `PositionalBinding`), with `JsonLift`/`JsonLower` and the
   JSON:API `JsonApi`/`JsonApiLower` giving plain-JSON and JSON:API round-trips. The **change-capturing editor**
   (`JsonLdEditor`) is also built: JSON-LD-shaped edits (set/clear a literal or single reference, add/remove a
   many-valued reference, add a contained child or root, remove a node + its subtree) each mutate a live `Project` and
   record the exact Vellum operation in one step — the JSON-LD analogue of EMF's `NotificationChangeRecorder` /
   `ApiChangeRecorder`. A replay test proves the captured operations, applied to a fresh baseline, reproduce the edited
   document exactly, so the fine-grained change capture is preserved rather than degraded to snapshot-diff quality. The
   editor's surface now also covers **many-valued attributes** (`addLiteral`/`removeLiteral`/`moveLiteral` →
   `MultiAttribute`/`MAttributeMove` operations, with scalar↔list migration and `@vellum:ordered` upkeep so a
   JSON-array attribute round-trips), and **mixed literal/node predicates** (`appendMixedLiteral`/`appendMixedReference`/
   `removeMixedAt`, maintaining the mapper's `@vellum:shape:` interleaving string, with scalar↔list migration and a
   delegate-to-plain-edit path when only one kind is present), and **tagged language/datatype literals**
   (`setTaggedLiteral`/`addTaggedLiteral`/`removeTaggedLiteral`/`appendMixedTaggedLiteral` — the tag rides in the
   mapper's self-describing literal envelope, so a tagged value stores and reads back through the ordinary literal
   operations with no new operation kind). The editor's edit surface is now **complete** across the mapper's
   representations. The **out-of-band snapshot differ** (`JsonLdSnapshotDiffer`) is also built — the coarser,
   no-live-editor ingestion path: it projects a before/after `JsonLdDocument` pair and diffs the two `Project`s
   element-by-element keyed by `@id` (sound because identity-matched, not positional), reconstructing the operations
   for a file edited outside Vellum. Coarser by design (a changed many-valued feature is remove-all-then-add-all, a
   `@type` change is a replace), but correct — applying the diff to the before-snapshot reproduces the after exactly,
   and `ChangePackage.canonize()` compacts it. **Both halves of the JSON-LD change-capture bifurcation now exist**, so
   this follow-up is fully **DONE**.
3. **Live-edit CRDT layer over the presence channel (architecture E).** The large, additive build — scoped in its own
   ADR when prioritized.

## References

- Seam applied: [ADR 0008](0008-framework-neutral-model-mapper-seam.md) —
  `repository-clientkit/.../clientkit/mapping/ModelMapper.java`, `ModelMapperResolver.java`
- Ordering / conflict / merge facts:
  [`operation/MultiReferenceOperation.java`](../../repository-core/src/main/java/com/humanfactor/emf/repository/operation/MultiReferenceOperation.java),
  [`conflict/FeatureConflictPolicy.java`](../../repository-core/src/main/java/com/humanfactor/emf/repository/conflict/FeatureConflictPolicy.java),
  [`conflict/ReservationConflictDetector.java`](../../repository-core/src/main/java/com/humanfactor/emf/repository/conflict/ReservationConflictDetector.java),
  [`merge/Merger.java`](../../repository-core/src/main/java/com/humanfactor/emf/repository/merge/Merger.java),
  [`merge/PreferLocalPolicy.java`](../../repository-core/src/main/java/com/humanfactor/emf/repository/merge/PreferLocalPolicy.java),
  [`merge/PreferIncomingPolicy.java`](../../repository-core/src/main/java/com/humanfactor/emf/repository/merge/PreferIncomingPolicy.java)
- Identity: [`model/ModelElementId.java`](../../repository-core/src/main/java/com/humanfactor/emf/repository/model/ModelElementId.java)
- Realtime/presence substrate: [ADR 0006](0006-offline-first-client-architecture.md)
