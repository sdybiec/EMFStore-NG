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

## The seam — `JsonBinding` (the three answers) + `ModelMapper<JsonDocument>`

```java
package com.humanfactor.emf.repository.clientkit.json;

import java.util.Optional;

/**
 * The Vellum↔JSON binding: the three facts a schema position must supply that raw JSON omits (ADR 0009 option A).
 * Sourced from custom {@code x-vellum-*} schema keywords, a recognized profile (JSON:API / HAL), or explicit config;
 * composed and layered (see {@code LayeredBinding}) so a document is answered by the strongest resolver that applies.
 */
public interface JsonBinding {

    /** The stable identity of {@code object} at schema position {@code path}; empty when none is determinable. */
    Optional<String> identity(JsonObject object, SchemaPath path);

    /** The type name of {@code object}; empty when unresolved (an ambiguous {@code oneOf} with no discriminator). */
    Optional<String> type(JsonObject object, SchemaPath path);

    /** How the field {@code name} maps: a datatype attribute, a contained child, or a cross-reference to another object. */
    FieldKind fieldKind(String name, SchemaPath path);

    enum Kind { ATTRIBUTE, CONTAINMENT, REFERENCE }

    /** {@code referenceTargetType} is the declared target type name for {@link Kind#REFERENCE}, else {@code null}. */
    record FieldKind(Kind kind, String referenceTargetType) {}
}
```

```java
/**
 * The JSON-Schema implementation of the {@link ModelMapper} seam (ADR 0008/0009), parameterized by a {@link JsonBinding}.
 * {@link #metamodelId()} is the schema's {@code $id}. Identity/type/reference come from the binding, so the mapper is
 * generic over how a given JSON dialect supplies them; a document whose binding leaves objects unidentified degrades
 * gracefully (positional identity) and reports it, rather than silently mis-diffing.
 */
public final class JsonModelMapping implements ModelMapper<JsonDocument> {

    private final String schemaId;     // $id → metamodelId (already ✅ in the ADR 0009 scorecard)
    private final JsonBinding binding;
    private final MappingReport report = new MappingReport(); // fidelity diagnostics (below)

    public JsonModelMapping(String schemaId, JsonBinding binding) {
        this.schemaId = schemaId;
        this.binding = binding;
    }

    @Override public String metamodelId() { return schemaId; }

    @Override public Project toProject(JsonDocument doc) { /* walk objects; use binding for id/type/fieldKind */ }
    @Override public JsonDocument toModel(Project project) { /* inverse; validate against the schema on the way out */ }

    public MappingReport lastReport() { return report; } // which resolver layer each object used
}
```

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
   `x-vellum-ref`) from the schema. The house-JSON path: annotate an existing schema, change no data.
2. **`JsonApiBinding` / `HalBinding`** — recognizes a standard profile and answers all three from it. The zero-config
   path: if your JSON is already JSON:API, it is first-class immediately.
3. **`ExplicitBinding`** — a hand-built config for JSON that can neither be annotated nor moved to a profile.
4. **`PositionalBinding`** — the fallback: assigned identity (1B), no cross-references, type by named `$ref` only. Always
   answers, always reports low fidelity.

```java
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
  `MappingReport` records which layer each object used ("fully keyed" vs "12 objects on positional identity"). Silent
  degradation is the failure mode to design against.
- **The schema pays a second dividend EMF does not.** JSON Schema is a *validation* vocabulary, so it does double duty:
  binding source **and** commit-time integrity check — validate on `toModel`/commit and reject non-conforming documents.
  Bonus reuse: `uniqueItems` / `propertyNames` map straight onto `FeatureConflictPolicy.unordered(...)` /
  `keyedBy(...)`, so the schema also drives the *conflict* policy for free.
- **The reframe.** Write-back ids = `@id`, discriminator = `@type`, declared refs = `{"@id"}`, `$id` = `@context`.
  "First-class plain JSON" and "a thin JSON-LD" converge; the `JsonBinding` seam is what lets Vellum support both a house
  `x-vellum-*` dialect and a JSON:API/JSON-LD profile without committing to either.

## What this sketch commits to (and doesn't)

It commits the **seam** — `JsonBinding` (the three answers), `JsonModelMapping` parameterized by it, the layered binding
sources, and the fidelity report. It does **not** pick a JSON Schema library, define the exact `x-vellum-*` keyword
grammar, implement `toModel`/validation, or specify the sidecar locator format. Those are the module's real work; the
seam is what makes each an incremental decision rather than an architectural one — and what keeps *plain JSON* honest:
first-class **when bound**, gracefully-degrading-and-loud when not.
