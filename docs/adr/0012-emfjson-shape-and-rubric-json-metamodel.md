# ADR 0012 — An EMF-free JSON metamodel family: the emfjson instance shape and the Rubric grammar

- **Status:** Accepted — implemented in `repository-clientkit-jsonld`: the value-inspection tier, the Rubric grammar
  and its gate, the declarative lift/lower tier, the derived merge policy and SDK discovery (see *Implementation
  status*).
- **Date:** 2026-08-18
- **Deciders:** Vellum maintainers
- **Related:** [ADR 0008](0008-framework-neutral-model-mapper-seam.md) (the `ModelMapper` seam and the six-point
  structural contract this ADR admits a third framework family to),
  [ADR 0009](0009-non-emf-mapper-targets-and-the-live-edit-crdt-boundary.md) (the JSON-LD/JSON bindings and the three
  axes — structural projection, change capture, merge semantics — this decision is scored against),
  [ADR 0011](0011-headless-vellum-sdk.md) (the headless SDK that discovers these bindings by `ServiceLoader`);
  companion design notes [emfjson-binding-seam.md](../design/emfjson-binding-seam.md) (why the emfjson *shape* is a
  binding seam, not an EMF coupling) and [rubric-metamodel-grammar.md](../design/rubric-metamodel-grammar.md)
  (the Rubric grammar, its JSON Schema meta-schema, and the `rubric-json` distribution format).

---

## Context

[ADR 0008](0008-framework-neutral-model-mapper-seam.md) made Vellum's framework boundary a `ModelMapper<M>`: a
framework model `M` projects into the neutral `Project` when it satisfies a six-point **structural contract** — stable
position-independent identity, a named type per object, named typed features (attribute vs reference), containment,
multiplicity + ordering, and an identifiable metamodel. [ADR 0009](0009-non-emf-mapper-targets-and-the-live-edit-crdt-boundary.md)
then applied that contract to two non-EMF targets — JSON-LD and plain JSON — and reframed adaptability along three axes:
**structural projection** (the ADR 0008 contract), **change capture** (observe live operations vs diff two snapshots),
and **merge semantics** (how a per-feature conflict policy is derived). The plain-JSON binding
(`repository-clientkit-jsonld`, package `clientkit.jsonld.json`) is layered: `PositionalBinding` and
`SchemaAnnotationBinding` are two answers to the same three questions (what is a node's identity, its type, its
feature kinds), one by convention and one by declaration.

[emfjson](https://github.com/eclipse-emfcloud/emfjson-jackson) is a Java library that serialises EMF `EObject`s to
JSON. The *library* is EMF-coupled, but the *shape* it emits — `@id` for identity, a `type`/`eClass` discriminator,
scalars and arrays for datatype features, and `{"$ref": id}` for cross-references — is a plain, self-describing JSON
convention that no EMF runtime is needed to read. Vellum consumers asked two related questions: can we ingest
emfjson-shaped documents without dragging in EMF, and can we describe a metamodel *itself* in JSON so that a client
with no `.ecore` and no Ecore runtime can still lift plain business JSON with full fidelity (resolving foreign-key
references, unordered sets, and untyped contained children that value-inspection alone cannot)?

The gap value-inspection leaves is concrete: a cross-reference written as a bare foreign-key id — the way ordinary
business JSON writes it, `"author": "w1"` — is indistinguishable from a datatype string. Without a schema it lifts to
a `Literal`, not a `Ref`. Closing that gap needs a metamodel; requiring that metamodel to be an `.ecore` file would
reintroduce exactly the EMF coupling ADR 0004/0008 worked to remove.

## Decision

Admit a third **framework family** through the ADR 0008 seam — an EMF-free JSON family — and build it as two
cooperating tiers that share one target (`JsonLdDocument`) and one downstream (`JsonLdModelMapping.toProject`),
adding **no new neutral surface** to `repository-core`:

1. **The emfjson instance shape as a value-inspection binding.** `EmfJson`/`EmfJsonLower` (package
   `clientkit.jsonld.json`) lift and lower the emfjson shape by inspecting values alone — `@id`→identity,
   `type`/`eClass`→type, scalar→`Literal`, `{"$ref": id}`→`Ref`, nested object→`Embedded` — with zero schema and zero
   EMF. This is the emfjson *shape* decoupled from the emfjson *library*: a fourth peer to
   `PositionalBinding`/`SchemaAnnotationBinding` on the same three-questions seam.

2. **Rubric — Vellum's EMF-free JSON metamodel grammar — as a declarative binding.** A **Rubric** (a Vellum-native
   manuscript term: the rules, written in, that a scribe follows) is a JSON document
   `{ "$grammar": "vellum/rubric/1", "id", "name", "imports", "datatypes", "enums", "classes" }` that describes a
   metamodel with no Ecore and no EMF. Features are discriminated by an `attr`/`ref`/`featureMap` key; a `Rubric`
   resolver answers the ADR 0008 questions from the schema rather than from value shapes. `RubricLift`/`RubricLower`
   consult it to close the three gaps value-inspection cannot: a bare foreign key under a `ref` feature lifts to a
   `Ref`, a `many` feature declared `ordered: false` lifts to an unordered set, and an untyped contained child is
   typed from its containment target — and `lower(lift(json)) ≡ json` for any id-mode JSON the Rubric covers.

Against ADR 0009's three axes the family scores: **structural projection** ✓ (both tiers target `JsonLdDocument`,
then the existing `JsonLdModelMapping`, so the six-point contract is already satisfied); **change capture** =
`SNAPSHOT_DIFF` (a JSON document is a snapshot, not a live `EObject` graph to observe); **merge semantics** = a
`FeatureConflictPolicy` *derived from the Rubric* — `RubricConflictPolicy.of(rubric)` reads each feature's conflict
token (`ordered`/`unordered`/`keyed:attr`/`join:*`) into the core policy, so a Rubric carries its own merge behaviour
without core learning anything about Rubrics.

The grammar has two independent enforcements of one spec: a **JSON Schema meta-schema**
(`docs/design/rubric.schema.json`, Draft 2020-12) is the design- and CI-time contract, and `RubricParser` is the
runtime gate (structural rules + semantic checks — type-ref resolution, inheritance cycles, feature-name collisions,
import aliases). A Rubric is distributed under its own format tag: `rubric-json`, media type
`application/vnd.vellum.rubric+json`, extension `.rubric.json`, carried as a `MetamodelArtifact`.

The whole family is discovered exactly like the EMF and JSON-LD families: `RubricMetamodelBindingProvider`
(`framework() = "rubric"`) is a `MetamodelBindingProvider` registered via `META-INF/services`, so
`MetamodelBindings.forMetamodel(artifact)` hands back a `RubricMetamodelBinding` for any `rubric-json` artifact with
no compile-time coupling.

## Options considered

### A. Ingest raw emfjson through the emfjson library

Reuse emfjson-jackson directly: load the `.ecore`, register the package, deserialise to `EObject`s, map through the
existing EMF `ModelMapper`. Rejected — it reintroduces the EMF runtime coupling that ADR 0004/0005 made *opt-in* for a
reason. A headless SDK consumer who only has JSON would be forced to carry EMF, Ecore, and a registered package just to
read a document whose shape needs none of them.

### B. Plain JSON + a general-purpose JSON Schema, nothing new

Lean entirely on the existing `SchemaAnnotationBinding` and a standard JSON Schema. Rejected as insufficient — a
general JSON Schema validates instance *documents*; it is not a *metamodel*. It has no first-class notion of a
containment reference vs a cross-reference, no per-feature conflict/merge policy, and no cross-metamodel import/qualified
-name story. It cannot, on its own, tell the lifter that `"author": "w1"` is a reference, which is the whole gap.

### C. JSON-LD only — make every consumer supply a `@context`

Require callers to express their metamodel as a JSON-LD context and route everything through the existing JSON-LD
binding. Rejected as too heavy for the common case: business JSON in the wild is *not* JSON-LD, and asking every
integrator to author and maintain a `@context` (with IRI term definitions, `@container` directives, etc.) to lift a
flat foreign-keyed document is a large tax for a small shape. JSON-LD remains the right target for genuinely linked-data
sources; it is the wrong *authoring surface* for an ordinary application metamodel.

### D. The emfjson-decoupled shape + Rubric — **chosen**

Take the emfjson *shape* as a zero-schema value-inspection binding (covers documents that already carry `$ref` and
`type`), and add **Rubric** as a compact, EMF-free, Vellum-native metamodel grammar for the declarative case (covers
plain business JSON that does not). Two tiers, one target, one downstream, no new core surface, and each tier degrades
gracefully into the other's territory (an undeclared feature under a Rubric falls back to value-inspection). This is
the layered philosophy ADR 0009 already chose for the plain-JSON seam (`PositionalBinding` → `SchemaAnnotationBinding`),
extended one rung: *convention → annotation → full grammar*.

## Consequences

- **A metamodel need never be Ecore.** A consumer can describe a metamodel in a single `.rubric.json` file and lift
  plain business JSON with full structural fidelity — references, ordering, containment typing — with no EMF, no Ecore
  runtime, and no `.ecore` artifact on the classpath. This widens ADR 0008's reach from "any framework satisfying the
  contract" to "any metamodel *expressible* in the contract," authored in JSON.
- **Two tiers, chosen by what the caller has.** Have a document already in the emfjson shape → `EmfJson` reads it with
  no schema. Have plain business JSON and a metamodel → author a Rubric and `RubricLift` reads it with full fidelity.
  The tiers are peers, not a fallback chain the caller must understand; each is a complete binding.
- **Merge policy travels with the metamodel.** Because `RubricConflictPolicy` derives a `FeatureConflictPolicy` from
  the Rubric's own conflict tokens, a Rubric is self-contained for the merge axis — `repository-core` stays a plain,
  metamodel-agnostic value and learns nothing about Rubrics (the layering `FeatureConflictPolicy`'s own javadoc calls
  for).
- **The grammar is enforced twice, on purpose.** The meta-schema is the portable, tool-agnostic spec (validates in any
  Draft 2020-12 validator, in CI, in an editor); `RubricParser` is the runtime gate that additionally enforces the
  semantic rules a schema cannot express (cycle detection, cross-reference resolution). Drift between them is a defect
  the round-trip and parser tests are designed to catch — and one that has since happened and been caught, in the field
  rather than in CI (see [Field evidence](#field-evidence-a-525-feature-production-metamodel) below). Two enforcements
  of one spec is a cost this ADR accepted deliberately; the correspondence between them has to be checked
  *exhaustively*, not by sampling, or the second enforcement drifts into being a second opinion.
- **Feature maps stay out of the `JsonLdDocument` path.** `JsonLdDocument` has no feature-map representation, so the
  `featureMap` feature kind — expressible in a Rubric and rendered in the grammar note — is scoped to the neutral
  `Project`/`FeatureMapEntry` path, not the JSON lift/lower tiers. This ADR does not build that pipeline; it records
  that the grammar admits the kind while the JSON binding deliberately does not carry it.
- **New surface to maintain.** A grammar version (`vellum/rubric/1`), a meta-schema, a parser with semantic checks, and
  a distribution format tag are now part of Vellum's contract with third parties. Grammar evolution is versioned by the
  `$grammar` token; the meta-schema's `$id` (`https://vellum.dev/schema/rubric/1.json`) pins v1.
- **No `repository-core` change and no EMF dependency added.** The entire family lives in
  `repository-clientkit-jsonld` (plus a `rubric-json` constant on `MetamodelArtifact` in `repository-clientkit`). The
  non-RCP reactor and the RCP suite are unaffected — this is additive.

## Implementation status

Built and green in `repository-clientkit-jsonld`:

- **Value-inspection tier** — `clientkit.jsonld.json.EmfJson` / `EmfJsonLower` (emfjson shape ⇄ `JsonLdDocument`,
  no schema). Tests: `EmfJsonTest`, `EmfJsonLowerTest`.
- **Grammar model + gate** — `clientkit.jsonld.rubric.Rubric` (record + resolver: `feature`, `effectiveFeatures`,
  `isConcrete`, `lineage`) and `RubricParser` (structural + semantic validation, `RubricException`). Test:
  `RubricParserTest`.
- **Declarative tier** — `RubricLift` / `RubricLower` (schema-driven lift/lower, `lower(lift(json)) ≡ json`). Tests:
  `RubricLiftTest` (incl. the contrast proving value-inspection alone misses the plain-JSON reference), `RubricLowerTest`.
- **Merge derivation** — `RubricConflictPolicy.of(Rubric)` → `FeatureConflictPolicy`. Test: `RubricConflictPolicyTest`.
- **SDK discovery** — `RubricMetamodelBinding` (`MetamodelBinding<JsonLdDocument>`, `SNAPSHOT_DIFF`, Rubric-derived
  conflict policy, `rubric-json` artifact) and `RubricMetamodelBindingProvider` (`framework() = "rubric"`), registered
  via `META-INF/services`. Test: `RubricMetamodelBindingTest`. `MetamodelArtifact.RUBRIC_JSON` added in
  `repository-clientkit`.
- **Grammar spec** — the meta-schema `docs/design/rubric.schema.json` (Draft 2020-12) and the design note
  `docs/design/rubric-metamodel-grammar.md`.

## Field evidence: a 525-feature production metamodel

The decision above was made against fixtures. It has since been exercised against a metamodel nobody here wrote: a
reader asked whether their EMF model would survive being expressed as a Rubric and supplied two production `.ecore`
files plus the external package they inherit from. That is the first evidence for or against option D's central
claim — that "exactly the six ADR 0008 facts, and nothing more" is enough grammar for a real metamodel.

**The input.** 103 `EClass`, 56 `EEnum`, 5 custom `EDataType`, **525 structural features** (370 attributes,
155 references), plus an external Texo `identifiable` package supplying a common supertype.

**The result.** 522 of the 525 features emitted. Both documents validate against `rubric.schema.json` and load
through `RubricParser`.

| Ecore construct not carried | Count | Why |
|---|---|---|
| `EOperation` | 8 | Behaviour. Out of scope by construction — the ADR 0008 contract is structural. |
| `EAnnotation`, tool-specific | 5 | `de.hub.emffrag` (×3) and CDO `DBStore` (×2) — storage directives for a particular runtime, not facts about the model. |
| `derived` / `volatile` feature | 3 | Computed, not state: nothing to store, diff or merge. |
| `unsettable` | 4 | **The one genuine expressiveness gap** — see below. |
| `changeable = false` | 3 | Now carried as `readOnly` — but these are the same three derived/volatile features above, so the metamodel exercises it zero times. |

Three of those four buckets are the scope decision working as intended rather than failing: each names a kind of
statement the grammar declined to carry on purpose, and the metamodel used them sparingly enough that declining cost
it 16 declarations out of ~540.

**`unsettable` is the exception, and it is decision-relevant.** Ecore's `unsettable` makes a single-valued feature
tri-state — set to a value, set to `null`, or *not set at all*, with `eIsSet`/`eUnset` distinguishing the last two.
Rubric has no word for it, so an unsettable feature round-trips as an ordinary nullable one and the third state is
lost. This is a real fact about instances, not behaviour or a tool hint, so it is inside the family of things the
grammar claims to carry. It is left open rather than fixed here because `$grammar` versioning makes it purely
additive (`unsettable: true` on an attribute, absent = today's semantics), and because four occurrences in 525
features is not yet evidence about how common the construct is.

**Two things Rubric carried better than the source.**

- **`eKeys` became a merge policy.** Six containment references declared `eKeys` in Ecore, where it is a list-lookup
  hint the runtime may use. They emitted as `conflict: "keyed:<attr>"`, which `RubricConflictPolicy` reads into a
  `FeatureConflictPolicy` the merge actually acts on. The same author intent, in a place where it does more.
- **Cross-package inheritance came out declarative.** `imports` plus qualified type names carried **58** external
  supertype uses (44 + 14) across the two documents, with no classpath, no registered `EPackage`, and no resolution
  step — the property that made an EMF-free metamodel worth having.

The 5 custom datatypes reduced without loss to `base` plus `pattern`/`format` (`decimal`, `date`, and three
constrained strings, one with `format: "time"`).

**Since resolved, in code.** The grammar now carries `transient`, `readOnly` and an enum wire spelling — each
wired to a seam before admission, per the grammar's own rule — and `EcoreToRubric` (in `repository-clientkit-emf`)
is the converter this evidence called for, with a fidelity report naming every construct it cannot carry. Building
it corrected two counts below: the three `changeable=false` features are **the same three** that are
`derived`/`volatile`, so this metamodel yields **no** `readOnly` declarations at all and `transient` carries 17
rather than 20. See [rubric-emf-fidelity.md](../design/rubric-emf-fidelity.md) for the full amendment.

**One fact the grammar can state and the conversion got backwards.** `unique` has **inverted defaults** between the
two systems: `EAttribute.isUnique()` defaults to `true` in EMF, while `MultiAttributeOperation.unique` defaults to
`false` here — a bag unless declared otherwise, decided deliberately in
[ADR 0013](0013-enforcing-the-rubric-grammar.md). The metamodel has 11 many-valued attributes and **not one declares
`unique`**, so all 11 are sets in EMF and all 11 became bags in Rubric. The 59 places the file does write
`unique="false"` are every one of them on a *single*-valued attribute, where the flag is inert — the only place EMF
states uniqueness explicitly is the place it cannot matter, and every place it does matter rides the inverted default.

This is observable, not theoretical: two users each adding `"mixed"` to `Regatta.genderCategories` converge on one
occurrence through the EMF binding (which stamps the flag from `EAttribute.isUnique()`) and two through the Rubric
binding. Same metamodel, same edit, different converged state. The grammar can already say the right thing; a faithful
conversion must emit `unique: true` on every many-valued attribute the Ecore does not mark `unique="false"` — the flag
cannot be passed through, it has to be inverted through EMF's default. Recorded here rather than fixed, because the
converter is not a repository artifact; the requirement on any converter is.

That makes three defects from this one key — the meta-schema rejecting what the parser accepted, the enforcement
scoped to many-valued features while the loader accepted it on single-valued ones, and now the inverted default. A
flag whose default differs between two systems that must agree is a standing hazard, not three coincidences.

**One converter gap worth separating from a grammar gap.** The Texo package carries a sixth annotation —
`id=true` on `IdentifiableInterface.dbId` — and that one Rubric *can* hold, as a class's `id` key. The generated
document does not use it. That is a defect in the one-pass conversion, not in the grammar, and keeping the two
apart is much of what this exercise was for: "the grammar cannot say it" and "this converter did not say it" have
opposite remedies.

**What it cost the grammar to be checked this way.** Generating and loading these documents found **two defects in
the grammar's own enforcement** that no fixture had reached, both instances of the ADR's "enforced twice" cost
coming due:

| Defect | Meta-schema | `RubricParser` | Runtime |
|---|---|---|---|
| `unique` on an attribute | **rejected** (`additionalProperties: false`) | accepted | honoured |
| `ordered` / `unique` / `conflict` on a **single-valued** feature | accepted | accepted | **silently discarded** |

The first is straightforward drift: [ADR 0013](0013-enforcing-the-rubric-grammar.md) added the `unique` flag and its
enforcement without adding it to the meta-schema, so a Rubric that parsed and behaved correctly failed its own
grammar's published spec. The second is worse in kind — a declaration that validates, parses, and does nothing, with
no route by which the author could discover it: `RubricConflictPolicy` opens `if (!many) return;`, and `RubricEditor`
consults `unique()` only on the many-valued path. Both are fixed (`unique` added to the meta-schema; all three
list-only modifiers now rejected by the loader on a single-valued feature), and the correspondence between the two
enforcements is now checked by enumerating the parser's accepted key sets and the meta-schema's declared
`properties` and comparing them as sets, in both directions, rather than by walking fixtures — which is why neither
defect was caught earlier.

## References

- [ADR 0008](0008-framework-neutral-model-mapper-seam.md) — the `ModelMapper` seam and the six-point structural contract.
- [ADR 0009](0009-non-emf-mapper-targets-and-the-live-edit-crdt-boundary.md) — the three axes and the layered plain-JSON binding.
- [ADR 0011](0011-headless-vellum-sdk.md) — the headless SDK and `ServiceLoader` metamodel-binding discovery.
- Design note [emfjson-binding-seam.md](../design/emfjson-binding-seam.md) — the emfjson shape as a binding seam.
- Design note [rubric-metamodel-grammar.md](../design/rubric-metamodel-grammar.md) — the Rubric grammar, meta-schema, and format tag.
- Design note [rubric-emf-fidelity.md](../design/rubric-emf-fidelity.md) — the field evidence above in full, and the options for what (if anything) the grammar should do about it.
- [emfjson-jackson](https://github.com/eclipse-emfcloud/emfjson-jackson) — the library whose emitted shape this family decouples.
