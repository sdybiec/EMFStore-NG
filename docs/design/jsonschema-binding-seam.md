# Design sketch — making plain JSON Schema first-class (the `JsonBinding` seam)

- **Status:** Implemented in `repository-clientkit-jsonld` (package `…clientkit.jsonld.json`): `JsonBinding` (the three
  answers, keyed by `JsonPath`), `ExplicitBinding` (builder-configured, the house-JSON source), and `JsonLift` — which
  lifts a plain-JSON tree into a `JsonLdDocument` and reuses `JsonLdModelMapping` to reach a `Project`. This realizes
  the "converges on a thin JSON-LD" thesis directly. The sketch below anticipated a standalone `JsonModelMapping`; the
  built form instead lifts-then-reuses, so nothing about the neutral round-trip is re-implemented. The reverse is
  `JsonLower`, so plain JSON round-trips (JSON → Project → JSON; identity/type written back into the bound fields,
  arrays preserved). The **JSON:API** profile source is also built — `JsonApi` (a dedicated lifter, not a field-role
  `JsonBinding`: the profile's fixed `data`/`included`/`attributes`/`relationships` scaffolding needs structural
  unwrapping, so it recognizes the shape rather than being configured field-by-field, and independently supplies all
  three answers), and its reverse `JsonApiLower` lowers a document back to a JSON:API compound document (composed
  `type/id` split, attribute/relationship reconstruction, `data`/`included` split, containment flattened into
  `included`) — so JSON:API round-trips (JSON:API → Project → JSON:API). The `SchemaAnnotationBinding` source is also
  built: it reads an `x-vellum-*` vocabulary (`x-vellum-id`, `x-vellum-type`, `x-vellum-ref`, `x-vellum-containment`,
  plus a schema-level `x-vellum-type` string for a constant type) out of an annotated JSON Schema and answers the same
  `JsonBinding` seam `ExplicitBinding` does — the house-JSON path where the schema *is* the binding declaration and no
  data changes. It is name-keyed (the whole schema tree is scanned once); per-`JsonPath`-position keying (a name that is
  an id here and an attribute there, `$ref` resolution) is the refinement the seam leaves open. The `PositionalBinding`
  source completes the layered chain: the always-answers, low-fidelity fallback for JSON that can be neither annotated
  nor recognized as a profile nor hand-bound — it privileges no field (assigned blank identity for every object, all
  nesting as containment, every scalar as an attribute, nothing as a reference, every node untyped). Like `JsonApi` it
  is a value-inspecting lifter, not a field-role binding, because those decisions read the values the declarative seam
  never sees. All four sketched binding sources (`ExplicitBinding`, `SchemaAnnotationBinding`, `JsonApi`,
  `PositionalBinding`) are now built.
- **Related:** [ADR 0009](../adr/0009-non-emf-mapper-targets-and-the-live-edit-crdt-boundary.md) (option A — plain JSON +
  Schema was *conditional*; this is how the condition is met),
  [jsonld-model-mapper-seam.md](jsonld-model-mapper-seam.md) (the identity-first sibling this converges toward),
  [ADR 0008](../adr/0008-framework-neutral-model-mapper-seam.md) (the `ModelMapper` seam and six-point contract)

ADR 0009 scored plain JSON + JSON Schema against the six-point contract as **three ✅, one ❌, two ⚠️**: containment,
multiplicity/ordering, and metamodel id (`$id`) are clean, but **identity** is absent, and **type name** and the
**attribute-vs-reference** split are under-determined. This sketches how to close all three so a JSON Schema project is a
first-class `ModelMapper` target rather than a conditional one.

## The one idea: a schema is where you declare what the data omits

Raw JSON omits identity, type, and the reference/containment distinction. JSON **Schema** is exactly the place to
*declare* them — which is what JSON-LD does with `@id`/`@type`/`{"@id"}`/`@context`. So every strong fix below is a
JSON-LD construct wearing a schema hat, and the design converges on a single abstraction: a **`JsonBinding`** that
answers, per schema position, the three questions the data cannot. The mapper stays generic; the binding carries the
answers — the same shape as the pluggable
[`FeatureConflictPolicy`](../../repository-core/src/main/java/com/humanfactor/emf/repository/conflict/FeatureConflictPolicy.java)
/ `FeatureJoins` per-feature declarations.

One thing JSON gets *for free* that JSON-LD did not: **arrays are ordered**, matching Vellum's default — so the
ordering/multiplicity point needs no adaptation (unlike the RDF set-default inversion in the JSON-LD sketch).

## The seam — `JsonBinding` (the three answers)

**This is the shipped interface**, not the sketch. The original sketch is preserved below it, because the
difference between them is the substance of what building this taught.

```java
package com.humanfactor.emf.repository.clientkit.jsonld.json;

public interface JsonBinding {

    /** The metamodel id (schema / ontology IRI) Vellum persists with the project. */
    String metamodelId();

    /** How the field {@code name} at position {@code at} maps. */
    Field field(String name, JsonPath at);

    /** A fixed type name for the object at {@code at} when no {@link Kind#TYPE} field supplies one, else null. */
    default String typeConstant(JsonPath at) { return null; }

    /** The field name identity is written into when lowering back to JSON, or null to omit it (positional). */
    default String idField(JsonPath at) { return null; }

    /** The field name the type is written into when lowering back to JSON, or null to omit it. */
    default String typeField(JsonPath at) { return null; }

    enum Kind { ID, TYPE, ATTRIBUTE, REFERENCE, CONTAINMENT }

    record Field(Kind kind, String referenceTargetType) {
        public static Field of(Kind kind) { return new Field(kind, null); }
    }
}
```

<details>
<summary>The original sketched seam, and why it changed</summary>

The sketch proposed three per-object questions — `Optional<String> identity(JsonObject, SchemaPath)`,
`Optional<String> type(JsonObject, SchemaPath)`, `FieldKind fieldKind(String, SchemaPath)` — plus a
`JsonModelMapping implements ModelMapper<JsonDocument>` parameterized by the binding, holding a `MappingReport`.

**Every one of those signatures changed.** The built seam asks *one* question about a field, and `ID` and `TYPE`
became `Kind`s alongside `ATTRIBUTE`/`REFERENCE`/`CONTAINMENT` rather than separate per-object methods. That is
the interesting difference, not a cosmetic one: identity and type stopped being things you *ask an object for*
and became **roles a field plays**, which is what makes a binding a static declaration over schema positions
rather than a visitor over data. `SchemaPath` became `JsonPath`; a `metamodelId()` was added (the sketch put the
schema `$id` on the mapper, but the binding is what knows it); and the lowering direction needed
`idField`/`typeField`/`typeConstant`, which the read-only sketch had no place for.

`JsonModelMapping` was never built, and should not be: `JsonLift` lifts plain JSON into a `JsonLdDocument` and
reuses `JsonLdModelMapping` to reach a `Project`, so no second `ModelMapper` re-implements the neutral
round-trip. That is the "converges on a thin JSON-LD" thesis of this note arriving as code.

</details>

## Shortcoming 1 — Identity (the gate; the other two depend on it)

| Option | Mechanism | Trade-off |
|---|---|---|
| **1A Declared key** | a keyword (`x-vellum-id`) or convention field names the id property | free when the JSON already carries ids (most API/business JSON does); breaks if the key is *mutable* or only unique per-container (needs a parent-qualified composite) |
| **1B Sidecar map** | mint a UUID on import; persist *locator → id* (JSON Pointer / content hash) beside the project | works for anonymous JSON, but the locator is brittle — paths break under reordering, hashes break under edits; heuristic-diff quality |
| **1C Write-back** | 1B, but write the id *into* the document, converting anonymous JSON to keyed JSON once | durable and edit-surviving; mutates doc shape (watch `additionalProperties:false`, other consumers). Literally skolemizing JSON — adding the `@id` it lacked |
| **1D Map/keyed collection** | a map-shaped collection (`{"book-1": {…}}`) — the JSON object *key* is the id | natively stable; only when the schema is map/keyed-array shaped |

**Resolver chain:** declared key (1A) → collection key (1D) → write-back (1C) → sidecar (1B) as the bounded worst case.
The payoff is specific and large: **once identity is stable, snapshot-diffing an externally-edited file is *sound*** (match
by id, no heuristic) — the property that makes Vellum better than a text VCS. Key *stability* is a schema-author
responsibility (mutable keys, per-container uniqueness) to surface as loudly as `FeatureConflictPolicy.unordered(...)`
surfaces its own.

## Shortcoming 2 — Type name (under-determined by `oneOf`/`anyOf`)

| Option | Mechanism | Trade-off |
|---|---|---|
| **2A Named `$defs`** | an object behind `$ref:#/$defs/Book` → type `Book` (its `$id`/`$anchor` is a globally-qualified name) | deterministic; only behind a *named* ref — inline subschemas need ugly positional synthesis |
| **2B Discriminator** | OpenAPI `discriminator` / `x-vellum-type` names a property whose *value* is the type: `{"kind":"Book"}` → `Book` | deterministic even under `oneOf`; the type travels *in the data* — the JSON `@type`. Needs the field present |
| **2C Structural inference** | validate against each definition, take the match | no annotation, but ambiguous on overlapping shapes, costly, and shape-match ≠ identity — the inference anti-pattern ADR 0008 rejected for the metamodel, recurring at element-type level |

Clarifier that shrinks the problem: **`allOf` is composition (type + mixins), benign** — only `oneOf`/`anyOf` (choice)
are ambiguous. **Chain:** discriminator (2B) → named `$ref` (2A) → treat a non-discriminated `oneOf` as a modeling smell
(prompt or reject; do not infer). 2B + 1A ≈ `@type` + `@id`.

## Shortcoming 3 — Attribute vs reference (imposed, not in the data)

**Presupposes identity** — a foreign key can only become a reference once its target has a stable id — so this is
sequenced *after* shortcoming 1.

| Option | Mechanism | Trade-off |
|---|---|---|
| **3A Declared ref field** | a keyword marks id-valued fields as references: `{"authorId":{"x-vellum-ref":"Person"}}`, resolved against Person keys | reads the split from the schema; real referential integrity (rename/refactor work). Needs identity solved; dangling refs need a policy (soft-ref vs error) |
| **3B Adopt a profile** | reuse an in-data convention — **JSON:API** (`{type,id}` + separate `attributes`/`relationships`), HAL `_links`, JSON Reference | **JSON:API independently solves all three** (type + id + attributes-vs-relationships); path-based JSON Pointers break under reordering unless keyed |
| **3C Duplication heuristic** | all nesting is containment; a repeated id → the second occurrence is a reference | no annotation, but needs identity to detect duplication and misses foreign-key-only refs; fallback only |

**Recommendation:** 3A for house JSON, but foreground **3B** — adopting a profile that already carries `{type, id}` +
relationships collapses all three shortcomings into "use this profile."

## Where a binding comes from

The `JsonBinding` is composed from layered sources, strongest first — the same layering idea as the identity/type/ref
chains, lifted to the whole binding:

1. **`SchemaAnnotationBinding`** — reads a small `x-vellum-*` vocabulary (`x-vellum-id`, `x-vellum-type`,
   `x-vellum-ref`) from the schema. The house-JSON path: annotate an existing schema, change no data. **Built.**
2. **A recognized profile** — answers all three from an in-data convention. **JSON:API is built**, as `JsonApi`
   (plus its reverse `JsonApiLower`) — and note *what shape* it took: not a `JsonBinding` at all, but a dedicated
   lifter. The profile's fixed `data`/`included`/`attributes`/`relationships` scaffolding needs structural
   unwrapping, which a field-role binding cannot express. **HAL was never built**, and on the same evidence
   probably should not be a `JsonBinding` either.
3. **`ExplicitBinding`** — a hand-built config for JSON that can neither be annotated nor moved to a profile.
   **Built**, and it is the seam's reference implementation.
4. **`PositionalBinding`** — the fallback: assigned identity (1B), no cross-references, every scalar an attribute,
   all nesting containment, nothing typed. Always answers. **Built.**

**The layering is a convention, not a mechanism.** There is no `LayeredBinding` composer: each source knows where
it sits in the chain (`PositionalBinding`'s javadoc calls itself the low-fidelity floor), and a caller picks one.
Two of the four "sources" also turned out not to be sources — `JsonApi` and `PositionalBinding` are
value-inspecting lifters, because both make decisions that read the data the declarative seam never sees. A
composer over a heterogeneous set like that would have to unify a static field-role table with two data walks,
which is a harder abstraction than the problem currently justifies. It stays unbuilt deliberately; the sketched
form below is what it would have looked like.

```java
// SKETCHED, NOT BUILT — LayeredBinding does not exist.
JsonBinding binding = LayeredBinding.of(
        new SchemaAnnotationBinding(schema),   // x-vellum-* if present
        JsonApiBinding.ifApplicable(schema),   // else the profile, if this is JSON:API
        new PositionalBinding());              // else assigned identity + a fidelity warning
```

## Meta-considerations

- **A `Binding` abstraction, not per-document guessing.** One seam carries the three answers; sourcing them is
  pluggable. This is why the mapper stays generic and why "support arbitrary JSON" is the wrong goal — support *bound*
  JSON, and give the rest an on-ramp.
- **Sequence by dependency.** Identity is the keystone; references depend on it; type is semi-independent polish. And
  change-capture fidelity is *entirely* downstream of identity — so identity-first (1A + 1C) is the leverage point.
- **Layered resolvers with a fidelity report.** Every gap is a chain (declared → convention → assigned → error), and
  a `MappingReport` would record which layer each object used ("fully keyed" vs "12 objects on positional identity").
  Silent degradation is the failure mode to design against — **and this is the one part of the design that has not
  been built.** `MappingReport` does not exist. What stands in for it today is coarser and structural: a caller
  chooses `PositionalBinding` explicitly, so *whole-document* low fidelity is a visible decision at the call site.
  What is still missing is the per-object grain — a mostly-keyed document with twelve anonymous objects in it
  currently reports nothing at all. That is exactly the silent degradation this bullet argues against, so it is
  the seam's most load-bearing gap, not a nicety.
- **The schema pays a second dividend EMF does not.** JSON Schema is a *validation* vocabulary, so it does double duty:
  binding source **and** commit-time integrity check — validate on `toModel`/commit and reject non-conforming documents.
  Bonus reuse: `uniqueItems` / `propertyNames` map straight onto `FeatureConflictPolicy.unordered(...)` /
  `keyedBy(...)`, so the schema also drives the *conflict* policy for free.
- **The reframe.** Write-back ids = `@id`, discriminator = `@type`, declared refs = `{"@id"}`, `$id` = `@context`.
  "First-class plain JSON" and "a thin JSON-LD" converge; the `JsonBinding` seam is what lets Vellum support both a house
  `x-vellum-*` dialect and a JSON:API/JSON-LD profile without committing to either.

## What this sketch commits to (and doesn't)

It commits the **seam** — `JsonBinding` (the three answers), a mapper parameterized by it, the layered binding
sources, and the fidelity report. It does **not** pick a JSON Schema library, define the exact `x-vellum-*` keyword
grammar, implement `toModel`/validation, or specify the sidecar locator format. Those are the module's real work; the
seam is what makes each an incremental decision rather than an architectural one — and what keeps *plain JSON* honest:
first-class **when bound**, gracefully-degrading-and-loud when not.

Of those four commitments, three shipped and one did not: **the fidelity report is still owed**, so today the
"gracefully-degrading-**and-loud**" half of that promise holds only at whole-document granularity.

## Audited against the code

Read against `repository-clientkit-jsonld` per the
[audit ledger](design-note-audit-ledger.md). The Status block was already careful — it conceded that
`JsonModelMapping` gave way to lift-then-reuse, and it named what shipped. The body had not kept up with its own
Status block, which is the recurring failure across this doc set: **a note is corrected where the correction is
noticed, not everywhere the claim appears.**

- **The central code block did not compile against reality.** Every signature in the sketched `JsonBinding`
  differed from the shipped one — `identity`/`type`/`fieldKind` vs a single `field`, `SchemaPath` (a type that
  exists nowhere in the repo) vs `JsonPath`, `FieldKind` vs `Field`, and no `metamodelId()`. A reader
  implementing the seam from this note wrote something that would not build. The shipped interface is now the
  code block; the sketch is kept in a fold because the *difference* is the finding: identity and type stopped
  being questions you ask an object and became roles a field plays, which is what turned the binding into a
  static declaration over schema positions.
- **`LayeredBinding` was presented as the composer** in a javadoc comment and a runnable-looking sample. It does
  not exist. Marked as sketched, with the reason it stayed unbuilt — two of the four "sources" are lifters, not
  bindings, so there is no homogeneous set to compose.
- **`HalBinding` sat in the chain as though it were part of the built set**, while the Status block said "all
  four sketched binding sources … are now built" and listed four that do not include it. HAL is now called out
  as never built, with the reason JSON:API's shape suggests it should not be a `JsonBinding` either.
- **`MappingReport` is the design's own answer to its stated failure mode, and it is absent.** The bullet
  asserting it now says so plainly and describes what actually stands in its place.
- Package path in the sample was `clientkit.json`; the code is in `clientkit.jsonld.json` — itself the trace of
  the convergence thesis, since the plain-JSON path lives *inside* the JSON-LD module by design.

**Swept:** `emfjson-binding-seam.md` claimed `MappingReport` "enforces" this discipline for the plain-JSON seam —
an existing-tense claim about a type that has never existed. Corrected there.
