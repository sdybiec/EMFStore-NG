# ADR 0013 — Enforcing the Rubric grammar: a reusable validator and a repair-vs-reject posture per seam

- **Status:** Accepted (implemented)
- **Date:** 2026-08-19
- **Deciders:** Vellum maintainers
- **Related:** [ADR 0008](0008-framework-neutral-model-mapper-seam.md) (the `ModelMapper` seam and the schema-free
  neutral core this decision must not violate), [ADR 0009](0009-non-emf-mapper-targets-and-the-live-edit-crdt-boundary.md)
  (change capture and merge-semantics axes that constrain where enforcement is convergence-safe),
  [ADR 0012](0012-emfjson-shape-and-rubric-json-metamodel.md) (the Rubric grammar and its `rubric-json` distribution
  artifact, whose declarations this ADR proposes to enforce); companion design notes
  [rubric-metamodel-grammar.md](../design/rubric-metamodel-grammar.md) (the grammar) and
  [offline-torture-test-harness.md](../design/offline-torture-test-harness.md) (finding #4 — reference uniqueness — the
  first instance-conformance enforcement, and the convergence reasoning this ADR generalizes).

---

## Implementation status

All four seams are realized. The validation logic lives once and is invoked at each seam with the posture below:

- **Validator (detect).** `ModelValidator` + `Violation` (neutral, in `repository-core` `…repository.validate`, so both
  the client and the server can run one); `MetamodelBinding.validator()` is the hook; `RubricValidator` is the Rubric
  realization (type/multiplicity/reference-integrity/uniqueness/enum/pattern, strictness knob, import resolver).
- **Ingress repair.** `RubricNormalizer` (dedup references, clamp multi-valued features to `upper`) runs in
  `RubricProjectLift.toProject` — deterministic, convergence-safe.
- **Edit-time guards (reject, fail-fast).** `RubricEditor` wraps a `JsonLdEditor` and rejects an edit that would
  violate the schema (enum/pattern, reference type + existence, upper multiplicity) with `RubricEditException` before it
  is applied; a duplicate reference add is normalized (deduped), not rejected. Covers edits made through the facade only
  — a snapshot-diff binding's direct mutations bypass it, which is why the gates below are the backstops.
- **Pre-commit gate (reject, pre-share).** `SynchronizationController.withPreCommitValidator(...)` returns
  `CommitResult.INVALID` with violations and never contacts the server.
- **Server trust boundary (reject, opt-in per project).** `RepositoryService.withConformance(ConformanceRegistry)`
  validates the resulting state at `commit.validate` and rejects with `ValidationException` and no state change; the
  server stays metamodel-agnostic (it holds the registry, not a metamodel). **Self-provisioned** from a shipped
  artifact via `withConformanceFactory(ConformanceValidatorFactory)`: a client uploads the project's `rubric-json`
  at share (`uploadMetamodel`, ADR 0008 Option B), and the server reconstructs the validator from those stored,
  opaque bytes through the injected factory (cached per metamodel id) — so a governed project is enforced from the
  schema that travelled with it, with no per-project registration. **Client auto-upload at share** closes the loop:
  `BindingArtifactDistribution` (a `MetamodelDistribution.Access` over the `MetamodelBindings` registry) publishes a
  registered binding's `metamodelArtifact()` bytes, so the existing share flow (`WorkspaceActions.shareLocal` →
  `publishMetamodel`) ships the schema automatically — no explicit upload call. It serves the distribution-out
  direction only; download-and-register stays a family-specific concern. **Incremental** at rest: `ModelValidator`
  gained `validate(resulting, change)` (default: full `validate`), which `RubricValidator` overrides to re-check only
  the change's affected closure — the elements the change touched, plus any element referencing one it created or
  deleted (the only cross-element dependency the checks have). The server takes that path only once it has proven a
  project's base version conformant: the first governed commit validates fully (also catching a non-conformant shipped
  base), then each subsequent commit on that proven line validates incrementally, so the per-commit cost is
  proportional to the change rather than the model, with an identical reject decision. The proof marker is per-node and
  per-project; a base a node has not itself validated (a fresh node, another branch, a version another node advanced)
  simply falls back to full validation, which is always correct.

## Context

A [Rubric](0012-emfjson-shape-and-rubric-json-metamodel.md) declares far more about an instance than Vellum currently
enforces. It names classes (abstract, supertypes, an optional intrinsic-identity `idFeature`), features (attributes and
references with `type`, `many`, `ordered`, `required`, `lower`/`upper`, `containment`, `opposite`, and a per-feature
`conflict` token; feature maps over named/wildcard members), enums (literals and values), and custom datatypes (a
built-in base plus a lexical `pattern`/`format`). Today only a slice of that is acted on:

- **Grammar self-validation** — is the *Rubric document* well-formed (acyclic supertypes, known types)? — is done by
  `RubricParser`. This ADR is **not** about that.
- **Feature kinds** (attribute vs reference, containment, ordered) are *consulted* by `RubricLift` to lift plain JSON
  with fidelity, and by `RubricConflictPolicy` to derive the merge conflict policy.
- **Reference uniqueness** is *enforced* — the first and only instance-conformance rule so far — at the lift (dedup),
  the edit producers, and the merge (design-note finding #4).

Everything else a Rubric declares is **unenforced against instances**: multiplicity (`lower`/`upper`/`required`), type
conformance (a reference target's class; an attribute's datatype/enum), abstract-class non-instantiation, containment
discipline (single parent, acyclic), opposite/bidirectional consistency, enum membership, datatype `pattern`/`format`,
`idFeature` identity, and keyed-feature key uniqueness. Nothing rejects or repairs a model that violates them.

Three architectural facts constrain any answer:

1. **The neutral core is schema-free by design** ([ADR 0008](0008-framework-neutral-model-mapper-seam.md)).
   `InMemoryProject` and the operation algebra carry no metamodel — that is what makes the SDK EMF-optional and
   binding-pluggable. Schema enforcement therefore cannot live *inside* the operations; it must live at a boundary that
   holds a `Rubric`.
2. **The server is metamodel-agnostic.** It runs a change-package validator at the commit trust boundary
   (`RepositoryService` `commit.validate`, spec §14.1), but that validator is *structural* — use-before-create,
   delete-of-unknown, dangling references — and knows nothing of types or multiplicities. No Rubric reaches the server;
   the distributable `rubric-json` artifact (`MetamodelBinding.metamodelArtifact()`) is client-side only.
3. **Schema knowledge lives in the binding, which has no validation hook.** `RubricMetamodelBinding` exposes
   `mapper()`, `conflictPolicy()`, and `metamodelArtifact()`, but `MetamodelBinding` declares no `validate`, and no
   `RubricValidator` exists.

So "enforce the grammar" is really: *where does instance-conformance checking live, and what does it do when a model
fails?*

## Decision

Adopt a **single reusable validator, invoked at several seams, with the enforcement posture chosen per seam** — and
sequence the work so each step is independently useful.

1. **Build a pure `RubricValidator` first.** `List<Violation> validate(Project | JsonLdDocument, resolver)` where the
   `resolver` resolves imported metamodels (`alias:Type`) and a strictness knob decides whether an undeclared
   type/feature is a violation or a graceful pass-through (Rubric already degrades on unknown types at lift). It is
   read-only and decides nothing about what to *do* with a violation — that is the caller's posture. This is the EMF
   analogue of `Diagnostician`/`EValidator`, pinned by a conformance-TCK contract so every binding validates
   identically. Add a `default Optional<...> validator()` (or `validate(...)`) hook to `MetamodelBinding` so the seam
   is uniform across binding families, EMF included.
2. **The load-bearing rule — posture follows the merge horizon:**
   - **Repair (normalize) at any seam the merge can see** — ingress/lift and operation apply. A deterministic repair
     (dedup, clamp to `upper`, fill `defaultValue`) keeps replicas convergent because every replica repairs
     identically. This is exactly how reference uniqueness already works: the merge *drops* a redundant add, it does
     not reject.
   - **Reject only where a single actor sees the failure before it enters shared history** — ingress of untrusted
     external data, and the client-side pre-commit gate. A reject *at or after* the merge boundary is unsafe: if one
     replica's rebased state validates and another's does not, they diverge or a client wedges.
3. **Sequence the enforcement seams:** validator (step 1) → ingress repair (generalize the lift's dedup to clamp,
   defaults, coercion) → a client-side pre-commit gate (reject a non-conformant workspace with diagnostics, before it
   is shared) → and only then, as a distinct larger decision, **opt-in** server-side validation for repos that need
   conformance-at-rest against untrusted clients.

The through-line: enforcement logic exists once; the posture is a per-seam policy, with repair everywhere the merge can
observe it and reject only pre-share.

## Options considered

**A — a standalone `RubricValidator` (chosen as the core).** Read-only, reusable at every seam, testable in isolation,
and the piece every other option composes. Enforces nothing on its own — which is the point: it separates *detecting*
violations from *acting* on them. Cost: designing the `Violation` vocabulary and the resolver/strictness surface.

**B — ingress / lift repair (chosen, after A).** Extend the dedup: coerce dirty external instance data to a conformant
model as it enters (drop past `upper`, dedup, fill defaults, type-coerce scalars). Matches Rubric's purpose of ingesting
plain business JSON and its graceful-degradation contract. Posture is repair, so it is convergence-safe. Cannot catch
what ingress does not see (edits made later).

**C — edit-time guards in the binding's editor/recorder (implemented).** Reject or normalize an edit that would
violate the schema (the dedup pattern generalized to multiplicity/enum/type), giving fail-fast UX. Realized as
`RubricEditor`, a schema-aware facade over the neutral `JsonLdEditor`. Weaker for Rubric specifically: its change
fidelity is `SNAPSHOT_DIFF`, so an edit made outside the facade (a direct model mutation) is not seen — this posture
pays off most for a live-recorder binding (EMF), and the pre-commit gate (D) and server boundary (E) remain the
backstops for what it misses.

**D — a client-side pre-commit gate (chosen, after B).** Run the validator over the workspace (or change package)
before `commit()`, reject posture, with diagnostics. Well-placed: the client holds the Rubric and the
`SynchronizationController` is already the choke point; the failure is seen by one author pre-share, so reject is safe.
Catches everything the validator can, at the last moment.

**E — server trust-boundary validation (implemented, opt-in).** Runs the validator inside `commit.validate` — the only
option that defends against a buggy or malicious client and guarantees conformance-at-rest. The server stays
metamodel-agnostic: `withConformance` registers validators per project, or `withConformanceFactory` reconstructs one
from the project's **stored** `rubric-json` artifact (uploaded at share via `uploadMetamodel`, cached per metamodel id)
— so a governed project self-provisions from the schema that shipped with it, no per-project registration. Per-project
opt-in and off by default, so the agnostic contract holds for ungoverned projects; the per-commit cost falls only on
governed ones — and is **incremental**: after a project's base is proven conformant (the first governed commit validates
fully), later commits re-check only the change's affected closure via `ModelValidator.validate(resulting, change)`, so
the cost tracks the change, not the model, while the reject decision is unchanged. Schema-version skew is bounded by
treating a metamodel id as immutable (a new schema is a new id, hence a fresh cache entry), so tightening a schema means
a new id rather than bricking existing data.

**Rejected framing — enforce inside the operation algebra / neutral core.** Would violate the schema-free core
([ADR 0008](0008-framework-neutral-model-mapper-seam.md)) and couple every binding family to Rubric. The operations stay
metamodel-free; uniqueness (finding #4) was added at the producers and the merge, not to `InMemoryProject`, and that
precedent holds here.

## Consequences

**Positive.**
- One validator, many seams: enforcement logic is written and tested once; a conformance TCK keeps all bindings honest.
- Convergence is preserved by construction — the repair-at-merge / reject-pre-share rule generalizes the reasoning that
  made reference uniqueness safe, rather than re-deriving it per constraint.
- Each step ships value alone: a read-only validator is useful as a lint before anything enforces; ingress repair
  hardens external ingest; the pre-commit gate protects shared history — without touching the server.
- The server stays metamodel-agnostic by default; schema awareness is an explicit, opt-in escalation, not a baseline
  coupling.

**Negative / costs.**
- A `Violation` vocabulary, a metamodel resolver (for `imports`), and a strictness policy are new surface to design and
  document.
- Two postures for the "same" rule is a subtlety implementers must respect; the ADR's rule (repair where the merge sees
  it, reject only pre-share) is the guardrail, and the TCK should encode it.
- Schema evolution is now a first-class concern: any reject-posture seam must validate against a *known* Rubric version
  and interact with migration, or a schema tightening breaks conforming-yesterday data.
- Server-side enforcement (E), if ever adopted, is a genuine architectural change (metamodel-aware server, version skew,
  per-commit cost) and is deliberately left out of the baseline.

**Neutral.**
- Enforcement stays declarative-only until a constraint is actually wired at a seam. The per-feature **`unique` flag on
  Rubric attributes** is now added *with* end-to-end enforcement (it earns its place only once it does something, per
  finding #4's scoping): `MultiAttributeOperation` carries a `unique` flag (default `false` — an attribute is a bag
  unless declared unique, unlike a reference which is always a set); the merge set-unions a redundant same-value add on
  a unique attribute exactly as it does for a reference; the EMF binding stamps the flag from `EAttribute.isUnique()`;
  and the Rubric seams enforce it — dedup at lift/ingress (`RubricLift`, `RubricNormalizer`), a `duplicate-attribute`
  violation in `RubricValidator`, and a normalize-the-duplicate guard in `RubricEditor`. It sits next to `ordered` in
  the grammar; it does **not** touch `RubricConflictPolicy`, because uniqueness is orthogonal to the ordered/keyed
  conflict axes — it is enforced by the operation flag and the repair/validate/edit seams, not by conflict detection.
  (Note: EMF's reflective `isUnique()` default is `true`, so an EMF multi-valued attribute set-unions at merge unless
  its `.ecore` declares `unique="false"` — the faithful EMF semantics, since a write-through unique `EList` would reject
  a merge-synthesized duplicate anyway.)
- **Amended 2026-08-28 — `unique` reached the parser but not the meta-schema.** Adding the flag "end-to-end" above
  covered the runtime end-to-end and missed the *published* one: `RubricParser` accepted `unique`, the seams enforced
  it, and `docs/design/rubric.schema.json` — which is `additionalProperties: false` — rejected it. A Rubric declaring
  a unique attribute therefore parsed and behaved correctly while failing its own grammar's portable spec. Found by
  generating Rubrics from a production Ecore, not by any test here; fixed by adding `unique` to the meta-schema's
  `attribute` definition, and guarded going forward by an exhaustive key-set correspondence between parser and
  meta-schema. Recorded in this ADR rather than in
  [ADR 0012](0012-emfjson-shape-and-rubric-json-metamodel.md#field-evidence-a-525-feature-production-metamodel)
  (which holds the rest of that finding) because the omission was introduced *here*: a decision that adds a grammar
  key owes the meta-schema the same edit it owes the parser.
