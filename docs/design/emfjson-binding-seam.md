# Design sketch — an EMF-free JSON metamodel from the emfjson shape (the `EmfJson` binding source)

- **Status:** **Built.** The instance-level `EmfJson` lifter and its reverse `EmfJsonLower` are implemented in
  `repository-clientkit-jsonld` (`…clientkit.jsonld.json`) — an id-mode emfjson document lifts to a `JsonLdDocument` and
  on to a `Project` through the existing `JsonLdModelMapping`, and round-trips (`EmfJsonTest` / `EmfJsonLowerTest`),
  landing in the same pipeline as `JsonApi` with no new `ModelMapper`. The companion metamodel side is built too: the
  [Rubric JSON metamodel](rubric-metamodel-grammar.md) loader (`…clientkit.jsonld.rubric`), a
  `RubricMetamodelBindingProvider` for the `rubric-json` format, and `RubricLift` — the schema-driven lift that feeds
  the Rubric's resolved feature kinds into the pipeline (declarative kinds where the Rubric covers a field,
  value-inspection where it does not). The analysis below stands as the rationale. [emfjson](https://emfjson.github.io/about/) (Eclipse EMF.cloud)
  serializes EMF models to JSON instead of XMI: `EObject`→JSON object, `EAttribute`→key/value, `EList`→array,
  `EReference`→nested child or a `$ref`, with a per-object `eClass` type discriminator. Its own site notes the format
  "does not have a formal metamodel description but has the expressive power to support all the features of a metamodel
  like EMF." This note asks whether a *variant* of that shape can be a first-class Vellum JSON format, and what it takes
  to lift it off EMF. The finding: **the emfjson instance shape is a near-perfect structural fit — it answers all six
  points of the ADR 0008 contract in-band — and the work is not reshaping JSON but severing two Ecore couplings
  (type-URI naming, positional references) and supplying the missing metamodel description as a small EMF-free JSON
  schema.** In Vellum's existing binding chain this lands as one more source — an `EmfJson` lifter (like `JsonApi`),
  optionally backed by a companion JSON metamodel — not a new `ModelMapper`.
- **Related:** [ADR 0012](../adr/0012-emfjson-shape-and-rubric-json-metamodel.md) (the accepted decision this note is a
  companion to — the EMF-free JSON metamodel family),
  [ADR 0008](../adr/0008-framework-neutral-model-mapper-seam.md) (the `ModelMapper` seam and six-point
  contract), [ADR 0009](../adr/0009-non-emf-mapper-targets-and-the-live-edit-crdt-boundary.md) (non-EMF mapper targets;
  JSON-LD and plain-JSON bindings),
  [jsonschema-binding-seam.md](jsonschema-binding-seam.md) (the plain-JSON `JsonBinding` seam this extends — same layered
  sources, one rung higher in fidelity), [jsonld-model-mapper-seam.md](jsonld-model-mapper-seam.md) (the identity-first
  sibling both converge toward).

## The one idea: emfjson is Ecore's structural kernel already rendered as JSON

ADR 0008's contract is six requirements: (1) stable, position-independent **identity**; (2) a named **type**; (3) named,
typed **features**, attribute-vs-reference distinguishable; (4) **containment** as a distinguished reference kind; (5)
**multiplicity + ordering**; (6) an identifiable **metamodel**. ADR 0009 scored plain JSON + JSON Schema at **3 ✅ / 1 ❌
/ 2 ⚠️** — identity absent, type and attr-vs-ref under-determined. emfjson sits at a *different* point on that scorecard,
and the reason is structural, not coincidental: **emfjson was built to round-trip EMF, and Vellum's neutral `Project` is
Ecore's structural core with the framework filed off.** They are two renderings of the same model-of-models (MOF/Ecore's
structural kernel), so emfjson carries — in-band, per instance — exactly the feature set Vellum distilled its operation
model from.

| Contract point | emfjson (id-mode) | Note |
|---|---|---|
| (1) identity | ✅ `@id` | present *when configured for id-based refs* — see coupling 2 |
| (2) type | ✅ `eClass` | present, but as an Ecore `nsURI#//Fragment` — see coupling 1 |
| (3) attr vs ref | ✅ | scalar ⇒ attribute; `$ref`/nested EObject ⇒ reference |
| (4) containment | ✅ | nested/inlined ⇒ containment; `$ref` ⇒ cross-reference |
| (5) order + multiplicity | ✅ | ordered JSON arrays — matches Vellum's default (no RDF set-inversion, unlike JSON-LD) |
| (6) metamodel id | ⚠️ | the `EPackage` nsURI(s) the `eClass` values name — present but EMF-coupled |

So the emfjson shape scores ~**6/6 on structure** where plain JSON scored 3/6 — it *does not need the identity, type, and
attr/ref repairs the plain-JSON sketch is mostly about*. What it needs instead is decoupling (points 2 and 6 lean on
Ecore) and a portable metamodel description (point 6 has no formal artifact). That is the whole of the work.

Framed against the three candidates in play: **JSON-LD** is identity-first but RDF-rooted (narrow — a linked-data
serialization, set-semantics, no native feature-kind/multiplicity). **OpenAPI / JSON Schema** is broad and well-tooled
but a *validation schema*, not an instance format (missing identity, under-determined type/attr-ref). **emfjson** is the
one that carries the full modeling feature set *as instances* — the expressiveness JSON-LD lacks and the instance
encoding OpenAPI lacks — at the cost of Ecore coupling and no metamodel description.

## The two couplings to sever

**Coupling 1 — type naming.** `eClass` is an Ecore `nsURI#//Fragment` that must resolve against an `EPackage.Registry`.
Decouple to an opaque `{metamodelId, typeName}` where `metamodelId` is a canonical string/IRI Vellum persists (exactly
what [`ModelMapper.metamodelId()`](../../repository-clientkit/src/main/java/com/humanfactor/emf/repository/clientkit/mapping/ModelMapper.java)
already is) and needs no EMF registry to read. A pure vocabulary swap; the JSON position is unchanged.

**Coupling 2 — reference addressing (and this one is not optional for Vellum).** emfjson's *default* cross-references are
EMF resource fragment paths (`//@children.2`), which are **positional**. Positional references are actively hostile to
operation-based merge: insert one element on a branch and every downstream reference renumbers, so object identity does
not survive concurrent edits — precisely what contract point (1) exists to prevent, and the failure ADR 0008 already
rejects for path-keyed trees. emfjson supports **id-based references** (`{"$ref": "<id>"}`); a Vellum variant must
*mandate* that mode and forbid fragment paths. This decoupling is simultaneously a merge-correctness requirement — it is
the single most important rule of the format.

Sever those two and the emfjson shape is an EMF-free, merge-safe instance format answering five of the six points in-band.

## The sixth point — options for the "formal metamodel description"

emfjson has none; Vellum needs `metamodelId()` **and** needs `toModel` to resolve type/feature *names* back to feature
*kinds* (is `authors` ordered? containment? single-valued?). Once Ecore is gone, that knowledge must come from somewhere.
Three options, increasing fidelity — the same layering the plain-JSON seam already uses:

| Option | Where feature-kind knowledge lives | Trade-off |
|---|---|---|
| **A — Self-describing instances** | in-band markers per value (containment / ordered / ref), JSON-LD-style but richer | zero external metamodel; verbose — every instance re-states its structure; the "metamodel" is only ever the union of what instances happen to show (no closed schema, no validation, nothing distributable) |
| **B — Companion JSON metamodel** ([Rubric](rubric-metamodel-grammar.md)) | a small plain-JSON schema declaring classes, features (kind + eType + bounds + ordered), enums, datatypes, inheritance | **literally the "JSON-based metamodel with no coupling to EMF" the question asks for.** Its canonical id *is* `metamodelId()`; it is the `toModel` resolution target; and it is a distributable artifact exactly like an `.ecore` — shippable through the existing metamodel-catalog seam ([`MetamodelDistribution`](../../repository-clientkit/src/main/java/com/humanfactor/emf/repository/clientkit/mapping/MetamodelDistribution.java) B(i)/B(ii)) under its own `MetamodelArtifact.format` tag (`rubric-json`, media type `application/vnd.vellum.rubric+json`). Strongest fit; the cost is defining and versioning a schema language |
| **C — Convention / inference** | inferred from instance shape (nested ⇒ containment, `$ref` ⇒ cross-ref, array ⇒ many, scalar ⇒ attribute) | runs schema-free but *lossy*: cannot distinguish ordered-vs-unordered many, required-vs-optional, opposite/bidirectional refs, or an inlined cross-ref. This is one rung above what `PositionalBinding` already does (it keeps identity + type + ref instead of discarding them) |

The pragmatic answer is **B, with C as the schema-free fallback** — matching Vellum's "first-class when bound,
gracefully-degrading-and-loud when not" philosophy.

### What Rubric should and shouldn't contain

The grammar is drafted in full in [rubric-metamodel-grammar.md](rubric-metamodel-grammar.md); in brief, resist full Ecore
parity — a minimal structural profile covers the six-point contract:

- **class** — name, `abstract`, `superTypes` (inheritance)
- **attribute** — name, `eType` (a datatype-vocabulary name), `ordered`, `lowerBound`/`upperBound` (single vs many; multi-valued attributes are a first-class Vellum op, so `upperBound > 1` on an attribute is legal — see `MultiAttributeOperation`)
- **reference** — name, target `eType`, `containment` flag, `ordered`, bounds, optional `opposite` (bidirectional)
- **enum** — name, literals
- **datatype** — a closed vocabulary (string / int / float / bool / date / …) plus a declaration hook for custom conversions (the neutral analogue of `EmfEnums` / custom-datatype factory conversion)

The first design decisions are whether **opposite/bidirectional references** and **custom datatypes** are in or out;
**feature maps / mixed content** are the sharpest edge (emfjson encodes them EMF-shaped; Vellum has `FeatureMapOperation`
but a neutral rendering must be defined, or the profile declares them out of scope).

## How it lands in Vellum — no new mapper

`repository-clientkit-jsonld` already has the machinery
(`…clientkit.jsonld.json`): [`JsonLift`](../../repository-clientkit-jsonld/src/main/java/com/humanfactor/emf/repository/clientkit/jsonld/json/JsonLift.java)
lifts a plain-JSON tree into a `JsonLdDocument` and reuses `JsonLdModelMapping` to reach a `Project` (`JsonLower`
reverses it), fed by a layered `JsonBinding` chain — `ExplicitBinding`, `SchemaAnnotationBinding` (`x-vellum-*`), the
[`JsonApi`](../../repository-clientkit-jsonld/src/main/java/com/humanfactor/emf/repository/clientkit/jsonld/json/JsonApi.java)
profile lifter, `PositionalBinding`. The emfjson variant slots straight in as **one more recognized profile**:

- **`EmfJson`** — *built* — a value-inspecting lifter (like `JsonApi`) that recognizes the `@id` / `type` / `$ref`
  scaffolding and supplies the three answers — identity from `@id`, type from a *decoupled* `type` (falling back to a
  decoupled `eClass`), attr-vs-ref-vs-containment from scalar-vs-`$ref`-vs-nested-object — then hands off to the existing
  lift→map path; `EmfJsonLower` reverses it. High-fidelity, EMF-free instance encoding for free.
- when a **companion JSON metamodel** (option B) is present, that schema *is* the binding declaration — the same role
  `SchemaAnnotationBinding` plays when a schema carries `x-vellum-*` — resolving feature kinds the instance leaves
  implicit. This loader is still proposed.

Either way there is **no new `ModelMapper`** and the neutral round-trip is never re-implemented — the same lift-then-reuse
discipline the plain-JSON seam settled on.

```java
JsonBinding binding = LayeredBinding.of(
        EmfJsonMetamodel.ifPresent(schema),   // companion JSON metamodel → full feature-kind fidelity (option B)
        EmfJson.ifApplicable(document),        // else recognize the emfjson shape in-band (option C, mid-fidelity)
        new PositionalBinding());              // else assigned identity + a fidelity warning
```

## Considerations and trade-offs

- **Reuse emfjson-jackson, or not?** It cannot run headless as-is — it wants an `EPackage`. Two routes: **(a)** a standalone
  reader/writer (zero EMF dependency, more code; keeps the JSON-LD module EMF-free); **(b)** *synthesize a dynamic
  `EPackage` from the JSON metamodel* and drive emfjson-jackson with it — EMF machinery confined to one adapter while the
  **format and metamodel on the wire stay EMF-free**. Route (b) buys Jackson's binding and battle-tested round-tripping;
  the clean split is that the neutral kit and the format spec have no EMF, and only an optional `repository-clientkit-emf`-side
  helper does.
- **Round-trip losslessness (ADR 0008).** `toProject∘toModel` and `toModel∘toProject` must hold *against the JSON
  metamodel*, with no EMF in the loop. Watch the EMF-isms that do not survive decoupling: default values, transient /
  derived features, feature maps / mixed content, wildcards.
- **Merge is the whole point.** id refs + JSON arrays give Vellum stable identity + stable feature addressing +
  ordered-index operations — the ideal substrate, and exactly where JSON-LD (RDF set-default) and default emfjson
  (positional fragments) both fail. This is the decisive advantage of the id-mode emfjson variant and the reason coupling 2
  is non-negotiable.
- **Metamodel distribution symmetry.** A companion JSON metamodel is a distributable artifact just like an `.ecore`; it
  travels through the same catalog / per-project attachment seam (`MetamodelDistribution` B(i)/B(ii)) and the same
  metamodel-id persistence at share time — no new distribution machinery.
- **Fidelity report, as ever.** Every degradation (schema-backed vs inferred kinds, id vs assigned identity) is a chain;
  record which layer each object used, so a mid-fidelity/inferred import is loud, not silent — the same discipline the
  plain-JSON seam calls for. **Owed on both seams:** `MappingReport` is proposed in
  [jsonschema-binding-seam.md](jsonschema-binding-seam.md) and has never been built, so nothing enforces this
  anywhere yet. `RubricLift` gets partway there by construction — it uses declarative kinds where the Rubric covers
  a field and value-inspection where it does not — but which of the two happened for a given field is not recorded
  or reported.

## The honest caveat

If you define a companion JSON metamodel **and** mandate id-refs, you have built something very close to "JSON-LD with a
schema" — which is most of what the existing `x-vellum-*` `SchemaAnnotationBinding` path already is. The genuinely net-new
value of the emfjson route is therefore narrow but real: **(1)** an existing, tested instance *wire* format, **(2)** Java
tooling (emfjson-jackson), and **(3)** a shape modelers arriving from EMF already recognize. If the target embedders care
about none of those three, the schema-annotation path likely meets the need without a new profile. **Decide that fork
first** — it determines whether this is a weekend `EmfJson` lifter (options C / reuse the profile machinery) or a new
metamodel-description spec (option B, Rubric).

## What this sketch commits to (and doesn't)

It commits an **analysis and a shape**: that the emfjson instance format is a 6/6 structural fit modulo two Ecore
couplings; that severing them (opaque type ids, mandatory id-refs) plus a small companion JSON metamodel yields an
EMF-free JSON metamodel that satisfies the ADR 0008 contract; and that it lands as an `EmfJson` source in the existing
layered `JsonBinding` chain, not a new mapper. The Rubric grammar option&nbsp;B rests on is drafted in
[rubric-metamodel-grammar.md](rubric-metamodel-grammar.md), and the instance-level `EmfJson`/`EmfJsonLower` lifter is now
**built** (§*How it lands*). What remains proposed is the option-B metamodel loader (feature-kind fidelity beyond
value-inspection) and its `MetamodelBindingProvider` for the `rubric-json` format. The emfjson route proves the
`ModelMapper` seam a third time (EMF, JSON-LD, now the emfjson shape) with almost no new neutral surface.
