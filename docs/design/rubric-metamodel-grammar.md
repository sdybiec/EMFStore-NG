# Rubric — Vellum's JSON metamodel grammar

> *Rubric* (n.) — in a vellum manuscript, the authoritative rules and headings a scribe set down in red ink; by
> extension, a set of rules to follow. A metamodel is exactly that: the rules a conforming model obeys.

- **Status:** **Built.** Grammar, meta-schema, and format tag are all running code in `repository-clientkit-jsonld`
  (`…clientkit.jsonld.rubric`): `RubricParser` loads a Rubric JSON document into a `Rubric`, enforcing this grammar's
  structural rules (those `rubric.schema.json` validates) at runtime plus the semantic checks the meta-schema cannot
  express (type-reference resolution, inheritance cycles, feature-name collisions); `RubricConflictPolicy` derives a
  `FeatureConflictPolicy` from the per-feature `conflict` hooks; and a `RubricMetamodelBinding` + self-registered
  `RubricMetamodelBindingProvider` bind a distributed `rubric-json` `MetamodelArtifact` — so `MetamodelBindings` resolves
  a checked-out Rubric to a binding whose `conflictPolicy()` is schema-derived and whose `metamodelArtifact()` is the
  distributable bytes. And `RubricLift` / `RubricLower` feed the resolver's feature kinds *into the lift itself* — a
  schema-driven counterpart to the value-inspecting `EmfJson` that resolves plain-JSON foreign-key references, unordered
  sets, and schema-typed untyped children on the way in, writes them back the same way out, round-trips
  (`lower(lift(json)) ≡ json`), and degrades to value-inspection for anything the Rubric does not cover. And
  `RubricProjectLift` / `RubricProjectLower` lift and lower a `featureMap` feature — the one kind a `JsonLdDocument`
  cannot carry — straight onto (and off) the neutral `Project` as an ordered `FeatureMapEntry` list, grafting
  contained/wildcard children in as full elements and rendering them back inline, exact both ways
  (`lower(lift(json)) ≡ json`, feature maps included)
  (`RubricParserTest` / `RubricConflictPolicyTest` / `RubricMetamodelBindingTest` / `RubricLiftTest` / `RubricLowerTest` /
  `RubricProjectLiftTest` / `RubricProjectLowerTest`).
  **Rubric** is Vellum's own JSON metamodel language — the
  companion metamodel [emfjson-binding-seam.md](emfjson-binding-seam.md) names as option&nbsp;B, here given a name of its
  own rather than borrowing EMF's. A Rubric is a small, plain-JSON, **EMF-free** schema that declares the classes,
  features, and datatypes an instance conforms to, so a Vellum `ModelMapper` can resolve type/feature *kinds* (ordered?
  containment? single?) without an `EPackage` on the classpath. It carries Ecore's *structural kernel* and nothing more —
  no `EObject` runtime, no notifications, no reflection API, no OCL — which is exactly why it needs a name that isn't
  "Ecore". Its canonical `id` is the value Vellum persists as `metamodelId()`; the document is a distributable artifact
  exactly like an `.ecore` (its own `MetamodelArtifact.format` is `rubric-json`).
- **Related:** [ADR 0012](../adr/0012-emfjson-shape-and-rubric-json-metamodel.md) (the accepted decision that records
  this grammar and its emfjson-shape sibling), [emfjson-binding-seam.md](emfjson-binding-seam.md) (where this grammar is
  option&nbsp;B; the instance encoding it describes),
  [ADR 0008](../adr/0008-framework-neutral-model-mapper-seam.md) (the `ModelMapper` seam and the
  six-point structural contract this grammar exists to satisfy),
  [ADR 0009](../adr/0009-non-emf-mapper-targets-and-the-live-edit-crdt-boundary.md) (non-EMF mapper targets),
  [jsonschema-binding-seam.md](jsonschema-binding-seam.md) (the sibling that declares *per-instance* what the data omits;
  this declares it *per-metamodel*), [customizing-conflict-detection.md](customizing-conflict-detection.md) and
  [join-merge-policy-seam.md](join-merge-policy-seam.md) (the conflict-policy seams the per-feature `conflict` hook
  drives).

## The one idea: declare exactly the six facts the contract needs, nothing more

ADR 0008's `ModelMapper` contract needs six facts about every object: stable **identity**, a named **type**, named typed
**features** (attribute vs reference), **containment** as a distinguished kind, **multiplicity + ordering**, and an
identifiable **metamodel**. The emfjson *instance* shape already carries five of them in-band; the sixth — a portable
description of the metamodel, so `toModel` can turn a type/feature *name* back into a *kind* — has no artifact. This
grammar is that artifact, and it is scoped to *exactly* those six facts. Every construct below exists because an operation
needs it: containment because an element has one container; `ordered` because an ordered feature's operations carry an
index and a `move`; `keyed` because a uniqueness conflict must be raised. Anything Ecore carries that no Vellum operation
consults (derived/transient/volatile flags, `changeable`, OCL constraints, generics, operations/methods) is **out** — the
grammar describes *structure for versioning*, not a programming model.

## The document

A metamodel is one JSON object. `$grammar` pins the dialect version of *this* grammar; `id` is the metamodel's own
canonical identifier — an IRI or reverse-dotted name — and is what a shared/checked-out project persists as
`metamodelId()`.

```json
{
  "$grammar": "vellum/rubric/1",
  "id": "https://example.org/metamodels/extlibrary/1.0",
  "name": "extlibrary",
  "datatypes": { "...": "..." },
  "enums":     { "...": "..." },
  "classes":   { "...": "..." }
}
```

`datatypes`, `enums`, and `classes` are **name-keyed maps** (not arrays): a type is addressed by name, matching how
Vellum's neutral model names element types and features, and making the three namespaces flat and de-duplicated. A
simple type reference anywhere below is just a string naming a built-in datatype, or a key in one of these three maps.
Names are unique across all three maps within a metamodel.

## Datatypes

A closed set of **built-ins** covers the scalar values Vellum attributes carry; they are reserved names, never
redeclared:

| Built-in | JSON form | Notes |
|---|---|---|
| `string` | string | |
| `boolean` | `true` / `false` | |
| `int` · `long` | number (integer) | `long` may be a string when it exceeds 2⁵³ |
| `float` · `double` | number | |
| `decimal` | string | arbitrary precision, to avoid binary-float drift |
| `date` | string | ISO-8601 (`2026-08-18` or full timestamp) |
| `bytes` | string | base64 |

A **custom datatype** wraps a built-in base with a lexical form the binding round-trips through — the neutral analogue
of an EMF custom `EDataType` conversion (`EmfEnums`/factory conversion). It never introduces a new JSON primitive; it
only names a constrained string/number:

```json
"datatypes": {
  "ISBN": { "base": "string", "pattern": "^97[89]-\\d{10}$" }
}
```

`base` is required; `pattern` (a regular expression) and `format` (a free-form hint, e.g. `"uuid"`) are optional
validation the mapper may enforce on `toModel`.

## Enums

An enum is a datatype whose values are a closed list of literals. The array form is the common case; the object form
pins explicit integer values when they matter (wire compatibility, ordinal storage):

```json
"enums": {
  "BookCategory": ["Mystery", "ScienceFiction", "Biography"],
  "Priority":     { "LOW": 0, "NORMAL": 10, "HIGH": 20 }
}
```

An attribute typed by an enum carries the **literal name** as a JSON string in the instance.

## Classes

A class declares its abstractness, its supertypes, and its features. Multiple inheritance is allowed (as in Ecore);
feature names must be unique across a class and all its supertypes. An instance's `type` must name a **concrete**
(non-abstract) class.

```json
"classes": {
  "NamedElement": {
    "abstract": true,
    "features": { "name": { "attr": "string" } }
  },
  "Writer": {
    "superTypes": ["NamedElement"],
    "features": {
      "books": { "ref": "Book", "many": true, "opposite": "author" }
    }
  }
}
```

### Features — attribute or reference

A feature is one entry in the `features` map, keyed by the feature name. Its **kind is discriminated by which target
key it carries** — `attr` for a datatype/enum-valued attribute, `ref` for a class-valued reference — mirroring the
attribute-vs-reference split the instance encoding also makes (scalar vs `$ref`/nested). Exactly one of `attr` / `ref`
is present.

```jsonc
// attribute
"pages": { "attr": "int" }
"tags":  { "attr": "string", "many": true, "ordered": false, "conflict": "unordered" }

// reference (cross-reference by default)
"author": { "ref": "Writer" }
// containment reference
"books":  { "ref": "Book", "containment": true, "many": true }
```

Shared modifiers, with defaults chosen to match Vellum's operation model. **The *Applies to* column is enforced,
not advisory** — see [the list-only modifiers](#the-list-only-modifiers-are-rejected-on-a-single-valued-feature)
below:

| Modifier | Applies to | Default | Meaning |
|---|---|---|---|
| `many` | both | `false` | single- vs multi-valued. Multi-valued **attributes** are legal (Vellum has `MultiAttributeOperation`) |
| `ordered` | **many only** | `true` | ordered ⇒ operations carry an index and a `move`; `false` ⇒ set semantics. Vellum's default is ordered, and JSON arrays are ordered — so the default needs no inversion |
| `unique` | **many attribute only** | `false` | mirrors EMF's `EAttribute.isUnique()`: a **set** (no duplicate values) when `true`, a **bag** (the default) otherwise. Opts a many-valued attribute into the set-union semantics references always have — enforced at ingress (dedup), edit-time (skip the duplicate), validation (`duplicate-attribute`), and the merge (a redundant same-value add is dropped, mirroring reference uniqueness / finding #4). A reference is always unique, so this is an attribute-only knob |
| `transient` | any feature | `false` | not part of the persisted state (Ecore's `transient`). A transient feature is **excluded from the projection** by `RubricLift`, exactly as `EmfModelMapper.toModelElement` excludes it — so it is never versioned, diffed or merged. Admitted because without it one metamodel expressed two ways projected into two different `Project`s |
| `readOnly` | any feature | `false` | may not be edited through the editing seam (Ecore's `changeable=false`). `RubricEditor` rejects a `set`/`add` on it pre-share, the posture ADR 0013 assigns to that seam |
| `required` | both | `false` | lower bound ≥ 1 |
| `bounds` | both | derived | `[lower, upper]`, `upper` an integer or `"*"`; overrides `many`/`required` when both are given |
| `default` | attribute | none | value applied when the instance omits the feature |
| `containment` | reference | `false` | a distinguished reference kind: one container per object. Nested/inlined in the instance |
| `opposite` | reference | none | the feature name on the target class that is this reference's inverse (bidirectional) |
| `collapse` | **non-containment reference only** | none | the only value is `"no"`. Declares that this reference's *name* is also containment on some other class, that the owner has seen what the name-keyed `ContainmentPolicy` does with it, and that they accept it (ADR 0018 §5-E). It changes **no** derived containment — the collapsed set is identical with and without it — only whether `RubricContainmentPolicy.collapse` still reports the collision as dangerous. Any other value is refused by the loader rather than ignored, because a misspelling that read as absent would leave the owner believing they had declared something |
| `id` | — | — | *class-level, see below* |
| `conflict` | **many only** | `"ordered"` | the per-feature conflict policy — see below |

### The list-only modifiers are rejected on a single-valued feature

`ordered`, `unique` and `conflict` each describe a **collection**. On a single-valued feature none of them has a
meaning, and until the loader enforced it, all three were accepted and then silently discarded:

| Modifier | Where it used to vanish |
|---|---|
| `conflict` | `RubricConflictPolicy` begins `if (!many) return;` |
| `unique` | `RubricEditor` consults `Attribute.unique()` only on the many-valued add path; a single-valued set never reaches it |
| `ordered` | ordering is a property of a sequence; the policy builder returns before reading it |

A declaration that validates, parses and *does nothing* is the worst of the three possible outcomes, because the
schema author has no way to discover their intent was dropped. `RubricParser` now rejects all three, naming the
offending key. Rejecting is the fix rather than honouring any of them: "raise a conflict when two writers set this
scalar differently" is already the default, and a last-writer-wins register belongs to the
[`JoinMergePolicy`](join-merge-policy-seam.md) seam, not to a per-feature keyword the policy builder ignores.

These are **loader** rules, not meta-schema ones. Expressing "only when `many`" in JSON Schema needs conditional
keywords `rubric.schema.json` deliberately stays clear of, so they join the semantic rules it disclaims — and are
pinned in `RubricSchemaConformanceTest`'s parser-only list, which also asserts the schema still *accepts* them, so
the structural/semantic boundary cannot move silently in either direction.

## Identity

Every Vellum element has a stable `ModelElementId`; the instance encoding supplies it (the id-mode `@id`). A class may
optionally declare that identity is carried by one of its **own attributes** rather than an extrinsic id — the neutral
analogue of Ecore's `eIDAttribute`:

```json
"Book": { "id": "isbn", "features": { "isbn": { "attr": "ISBN" } } }
```

`id` names an attribute feature whose value is the element's stable identity. When absent, identity is the extrinsic
`@id` the binding assigns and persists — which is the default and the recommendation, because an *intrinsic* id is only
safe when it is immutable (a mutable business key breaks operation-based merge exactly as a positional reference does).
The grammar lets a metamodel *declare* an intrinsic id; it does not make one mandatory.

## The conflict-policy hook (optional)

Because the grammar already knows a feature's ordering and multiplicity, it is the natural place to also declare its
**merge** behaviour — the dividend the JSON-Schema sketch noted (`uniqueItems`→`unordered`). `conflict` on a many-valued
feature maps onto the existing seams; it is an open, extensible vocabulary, not a closed enum:

| `conflict` value | Maps to | Effect |
|---|---|---|
| `"ordered"` (default) | the default fine-grained tables | order is significant; concurrent inserts at the same index conflict |
| `"unordered"` | `FeatureConflictPolicy.unordered(f)` | *lowers* severity — order is insignificant. **Author's assertion**: safe only when true |
| `"keyed:<attr>"` | `FeatureConflictPolicy` keyed + server `KeyedUniquenessConstraint` | *raises* severity — two elements sharing `<attr>` under this feature conflict. Always safe |
| `"join:<lattice>"` | the [`JoinMergePolicy`](join-merge-policy-seam.md) seam | auto-resolve by a CvRDT join (`gset`, `gcounter`, `lww`, …) instead of flagging |

Declaring `keyed`/`join` *raises or resolves* and is always safe; declaring `unordered` *lowers* and is the schema
author's responsibility to assert truthfully — the grammar surfaces that asymmetry as loudly as the seams do.

`conflict` is one of the three **list-only** modifiers, and like `ordered` and `unique` it is rejected outright on
a single-valued feature rather than accepted and ignored — see
[The list-only modifiers](#the-list-only-modifiers-are-rejected-on-a-single-valued-feature) for why, and for what
to reach for instead.

### Where the grammar's two statements of itself had drifted

The grammar exists twice — as `rubric.schema.json` and as `RubricParser` — and `RubricSchemaConformanceTest` pins
them to each other. It still missed a key. **`unique` was accepted by the parser and absent from the schema's
`attribute` definition**, which sets `additionalProperties: false`, so a Rubric declaring it parsed cleanly and
failed its own grammar's meta-schema.

The test missed it for a reason worth generalising: its correspondence walked **two fixtures**, so it could only
compare the keys those fixtures happened to use, and neither used `unique`. Adding a third fixture would have
fixed that one key and left the next one exposed. Asking whether each *present* key agrees cannot find an *absent*
one — the same shape as the audit ledger's method step 9.

The fix enumerates both definitions and compares them as **sets**: the parser's accepted keys are now named
constants (`ATTRIBUTE_KEYS`, `REFERENCE_KEYS`, …) rather than string literals at each call site, and the test reads
the meta-schema's declared `properties` for the matching definition. It is fixture-independent by construction, and
was fault-injected in both directions — removing `unique` from the schema again, and adding a key the schema
declares that the parser would reject.

## A worked example — ExtendedLibrary

The Eclipse ExtendedLibrary sample, in full, as Rubric JSON — abstract supertype, containment tree, a cross-reference
with an opposite, an enum, a custom datatype, and one keyed feature:

```json
{
  "$grammar": "vellum/rubric/1",
  "id": "https://example.org/metamodels/extlibrary/1.0",
  "name": "extlibrary",

  "datatypes": {
    "ISBN": { "base": "string", "pattern": "^97[89]-\\d{10}$" }
  },

  "enums": {
    "BookCategory": ["Mystery", "ScienceFiction", "Biography"]
  },

  "classes": {
    "NamedElement": {
      "abstract": true,
      "features": {
        "name": { "attr": "string", "required": true }
      }
    },

    "Library": {
      "superTypes": ["NamedElement"],
      "features": {
        "books":   { "ref": "Book",   "containment": true, "many": true,
                     "conflict": "keyed:isbn" },
        "writers": { "ref": "Writer", "containment": true, "many": true }
      }
    },

    "Book": {
      "id": "isbn",
      "superTypes": ["NamedElement"],
      "features": {
        "isbn":     { "attr": "ISBN", "required": true },
        "pages":    { "attr": "int", "default": 0 },
        "category": { "attr": "BookCategory" },
        "author":   { "ref": "Writer", "opposite": "books" }
      }
    },

    "Writer": {
      "superTypes": ["NamedElement"],
      "features": {
        "books": { "ref": "Book", "many": true, "opposite": "author" }
      }
    }
  }
}
```

A conforming instance (the emfjson id-mode shape the companion note describes) reads its type from the decoupled
discriminator and its identity from `@id` (or, for `Book`, optionally its intrinsic `isbn`):

```json
{ "@id": "b1", "type": "Book", "name": "Analytical Engine",
  "isbn": "978-0000000001", "pages": 410, "category": "ScienceFiction",
  "author": { "$ref": "w1" } }
```

## What each construct buys — mapped to the six-point contract

| Contract point | Grammar construct |
|---|---|
| identity | the extrinsic `@id` (default) or a class-level `id` attribute |
| named type | a key in `classes`; the instance's `type` resolves against it |
| named typed features, attr vs ref | the `features` map; `attr` vs `ref` discriminator + target-type name |
| containment | `"containment": true` on a `ref` |
| multiplicity + ordering | `many` / `bounds` / `ordered` |
| identifiable metamodel | the document's `id` → `metamodelId()` |

Everything the contract requires is declarable; nothing the contract does *not* require is in the grammar. That is the
whole design rule.

## Cross-metamodel references — `imports` and qualified names

A metamodel may reuse types declared in **another** metamodel — a shared `org` metamodel's `Person`, a common
`money` metamodel's `Currency`. Two constructs cover it, and nothing else changes.

**`imports`** is a top-level map from a local **alias** to the imported metamodel's canonical `id` (the same string it
persists as `metamodelId()`). The alias is local to this document — the same imported metamodel can be aliased
differently by different importers:

```json
"imports": {
  "org": "https://example.org/metamodels/org/2.1"
}
```

**A qualified name** — `alias:Type` — names a type from an imported metamodel, and is valid **anywhere a type is named**:
an `attr` (an imported datatype/enum), a `ref` target, or a `superTypes` entry. An unqualified name resolves locally (a
built-in, or a key in this document) exactly as before, so every existing metamodel stays valid unchanged.

```jsonc
"reviewer":   { "ref": "org:Person" }          // cross-metamodel reference
"superTypes": ["org:NamedEntity"]              // extend an imported class
"salary":     { "attr": "money:Amount" }       // imported datatype
```

**Resolution** (a loader step, not expressible in JSON Schema): an unqualified name → a built-in or a local
`datatypes`/`enums`/`classes` key; a qualified `a:T` → look up alias `a` in `imports` for the metamodel id, resolve that
metamodel through the same catalog / attachment seam that distributes any metamodel (§ MetamodelDistribution), then `T`
in *its* declarations. **Imports are non-transitive**: to use a third metamodel's types, import it directly — an alias
only ever names a metamodel this document lists.

**What this composes — and what it does not.** This is **schema-level composition within one project**: the importing
metamodel is the project's persisted `metamodelId()`, its graph is one project, and an element typed by an imported class
carries a **qualified `type`** (`"type": "org:Person"`) so the loader resolves the right class. A cross-metamodel
`$ref` is an ordinary same-graph id reference — identity is a metamodel-agnostic `ModelElementId`, so nothing about merge
changes. Two things stay out of scope: a cross-metamodel reference **may not declare an `opposite`** (a bidirectional
pair needs both ends declared, and you do not own the imported metamodel — so cross-metamodel refs are unidirectional in
v1.1; the meta-schema enforces this by typing `opposite` as a single-segment identifier), and **cross-*project*
references** — a `$ref` into a *different* checked-out project — are a separate, larger feature, not this.

### A worked example — extlibrary importing `org`

The imported metamodel:

```json
{
  "$grammar": "vellum/rubric/1",
  "id": "https://example.org/metamodels/org/2.1",
  "name": "org",
  "classes": {
    "Person": {
      "features": {
        "fullName": { "attr": "string", "required": true },
        "email":    { "attr": "string" }
      }
    }
  }
}
```

The importing metamodel — a qualified supertype, a qualified (unidirectional) reference, and local references
side-by-side:

```json
{
  "$grammar": "vellum/rubric/1",
  "id": "https://example.org/metamodels/extlibrary/1.1",
  "name": "extlibrary",
  "imports": {
    "org": "https://example.org/metamodels/org/2.1"
  },
  "classes": {
    "Writer": {
      "superTypes": ["org:Person"],
      "features": {
        "books": { "ref": "Book", "many": true, "opposite": "author" }
      }
    },
    "Book": {
      "features": {
        "name":     { "attr": "string", "required": true },
        "author":   { "ref": "Writer", "opposite": "books" },
        "reviewer": { "ref": "org:Person" }
      }
    }
  }
}
```

A `Book`'s `reviewer` points at an element typed by the imported class — its instance carries the qualified type:

```json
{ "@id": "p1", "type": "org:Person", "fullName": "Ada Lovelace", "email": "ada@example.org" }
```

## Feature maps — ordered mixed content

A **feature map** is EMF's mechanism for *mixed content*: a single feature holding an **ordered, heterogeneous**
sequence where each entry belongs to one of several *member* features — the interleaving of text and elements in
document-like models (`"The " <b>quick</b> " fox"`), or an XSD group. Vellum already versions this natively — the core
stores each entry as a `FeatureMapEntry(memberFeature, value)` and edits the sequence with an index-addressed
`FeatureMapOperation` (add / remove) plus a `FeatureMapMoveOperation` — so the grammar only has to *declare* the map and
its members, and the instance only has to render the ordered entry list.

> **Built.** A `featureMap` is the one feature kind a `JsonLdDocument` has no slot for, so `RubricLift` *omits* it and
> `RubricProjectLift` lifts it directly onto the neutral `Project`: the ordinary structure lifts through the document
> pipeline, then a schema-guided second pass appends one `FeatureMapEntry` per array element to the owner's
> `featureMap(name)` — a scalar for an `attr` member, a reference for a `ref` member, and for a **containment** `ref` or a
> **wildcard** member the contained child is lifted through the same pipeline and grafted into the project, the entry
> referencing it by id. `RubricProjectLower` reverses it — lowering each entry back into this ordered single-key-object
> array, rendering a contained child inline through `JsonLdModelMapping.nodeOf` (it lives off the document containment
> spine) — so `lower(lift(json)) ≡ json` holds with feature maps (`RubricProjectLiftTest` / `RubricProjectLowerTest`).

**Declaration** — a third feature kind, discriminated by a `featureMap` key (alongside `attr` and `ref`). Its value is a
name-keyed map of **members**; each member is a datatype `attr` or an object `ref` (optionally `containment`) — exactly
the two entry-value kinds a `FeatureMapEntry` carries. Members take *no* multiplicity or policy modifiers: the map is the
ordered container, so cardinality and ordering live on the map, not the member.

```json
"Paragraph": {
  "features": {
    "content": {
      "featureMap": {
        "text":     { "attr": "string" },
        "bold":     { "ref": "Bold",     "containment": true },
        "emphasis": { "ref": "Emphasis", "containment": true }
      }
    }
  }
}
```

**Instance encoding** — the feature-map feature's value is an **ordered array of single-key objects**, each
`{ "<member>": <value> }`. Order is global across the array (that is the whole point of mixed content), and the value is
a scalar for an `attr` member, or a nested object / `{ "$ref": … }` for a `ref` member — the same value forms ordinary
features use. Each array element is exactly one `FeatureMapEntry`:

```json
"content": [
  { "text": "The " },
  { "bold": { "@id": "b1", "type": "Bold", "weight": 700 } },
  { "text": " quick " },
  { "emphasis": { "@id": "e1", "type": "Emphasis" } },
  { "text": " fox." }
]
```

**Merge.** A feature map is inherently ordered, so its entries diff and merge through the index-addressed
`FeatureMapOperation`/`FeatureMapMoveOperation` the core already provides — a `move` preserves a repositioned entry (and
any element it contains) rather than delete-then-re-add. There is no `conflict` knob: `unordered` would contradict mixed
content, and `keyed` does not apply to a heterogeneous sequence.

**Open content — a wildcard member.** Alongside named members, a map may hold a **wildcard** member that admits
elements of *any* allowed type — EMF's `xsd:any` open content. It is a third member shape, `{ "any": <constraint> }`,
where the constraint borrows XSD's namespace tokens with a metamodel standing in for a namespace: `##local` (only this
metamodel's types), `##other` (only imported metamodels' types), `##any` (either). Because the type is *not* pinned by
the metamodel, the **entry element carries its own `type`** — which the loader checks against the constraint and
resolves (qualified names reach imported metamodels exactly as elsewhere):

```json
"content": {
  "featureMap": {
    "text": { "attr": "string" },
    "any":  { "any": "##other" }
  }
}
```

```json
"content": [
  { "text": "See also: " },
  { "any": { "@id": "x1", "type": "org:Person", "fullName": "Ada Lovelace" } }
]
```

A wildcard member contains its elements (open content is containment), and it merges through the same index-addressed
feature-map operations — nothing about the ordered-sequence story changes; only the *type* of an entry's element is
open rather than fixed. What stays out is genuinely *schemaless* content — an element whose type resolves to no
metamodel at all — which cannot be a typed Vellum element and belongs on the untyped/positional fallback, not here.

**What stays out otherwise.** EMF's projected *derived* views of a map (the `text`/`elements` accessors that filter it)
are a read convenience, not storage — the map is authoritative, so they are not declared (like any derived feature).

## The grammar as a JSON Schema meta-schema

The grammar is itself expressed as a JSON Schema (Draft&nbsp;2020-12) in
[`rubric.schema.json`](rubric.schema.json) — a Rubric metamodel document validates against it, so "is this
a well-formed metamodel?" is a machine check rather than prose.

> **The schema and the loader are now pinned to each other** by
> `RubricSchemaConformanceTest` (`repository-clientkit-jsonld`). Before it, the grammar was stated twice —
> declaratively here, imperatively in `RubricParser` — with **no artefact asserting the two agreed**: a rule
> tightened on one side and not the other was invisible until someone hand-validated a document with an
> external tool. "Machine-readable" is not the same as "machine-checked."
>
> The test asserts a **correspondence**, in both directions. A document `RubricParser` accepts must validate
> against this schema (or the schema forbids something the grammar allows); a document the parser rejects *for a
> structural reason* must fail this schema (or the schema permits something the grammar forbids). Semantic
> rejections — unresolved type references, inheritance cycles, `lower<=upper` — are pinned the *other* way:
> parser rejects, schema accepts, by design, because this schema disclaims them in its own `description`. That
> split is where the two definitions are meant to differ, so it is asserted rather than assumed.
>
> The schema reaches the test classpath through a `testResource` mapping over `docs/design`, **not** a copy —
> a third statement of the grammar would reintroduce the drift the test exists to catch. Validation uses a
> small in-repo `MiniJsonSchema` covering exactly the keywords used below; it **fails closed**, throwing on any
> keyword it does not implement, so extending this schema past that subset breaks the build loudly instead of
> silently going unchecked. The meta-schema encodes the whole shape: the closed
top-level (`additionalProperties:false` catches a mistyped key), the `$grammar` `const` pinning the dialect, the built-in
datatype `enum`, the `oneOf` that makes an `enum` an array *or* a value map, and — the crux — the `feature` as a
`oneOf[attribute, reference, featureMap]` where each branch is a closed object requiring exactly one of `attr` / `ref` /
`featureMap`, so a feature carrying more than one, or none, is invalid (a feature-map member is likewise a closed
`attr` / `ref` / `any` shape, the wildcard's constraint pinned to the `##local` / `##other` / `##any` tokens). The
`conflict` string is `pattern`-checked against the known `ordered` / `unordered` /
`keyed:<attr>` / `join:<lattice>` forms; `bounds` is a two-item tuple whose upper is a positive integer or `"*"`; and a
`typeRef` is `pattern`-checked to the local-or-qualified shape (`Type` or `alias:Type`), while `opposite` is a bare
identifier — so a cross-metamodel `opposite` is rejected structurally.

What JSON Schema **cannot** express is called out in the meta-schema's own `description` and stays a loader
responsibility: a `typeRef` actually *resolving* (a declared type, a built-in, or an `alias:Type` whose alias is imported
and whose type exists), `id`/`opposite` naming real features, no inheritance cycle, `lower <= upper`, and an instance's
type being concrete. JSON Schema validates *shape*; those are
*referential/semantic* rules. The split is deliberate — the meta-schema is the fast structural gate, the loader is the
semantic one.

The meta-schema is verified against this note's own example: the ExtendedLibrary document above validates, and a
document with a wrong `$grammar`, an unknown top-level key, a bad identifier, a both-`attr`-and-`ref` feature, an
`attr`-less feature, a bad `conflict`, and a zero upper bound is rejected with a distinct error at each site.

## Distribution — the artifact envelope

An Rubric metamodel ships through the **same** seam that distributes any metamodel: it is a
[`MetamodelArtifact`](../../repository-clientkit/src/main/java/com/humanfactor/emf/repository/clientkit/mapping/MetamodelArtifact.java)`(metamodelId, format, bytes)`
published to the server's catalog / per-project attachment (Option&nbsp;B), which a peer fetches on checkout and a
[`MetamodelBindingProvider`](../../repository-clientkit/src/main/java/com/humanfactor/emf/repository/clientkit/mapping/MetamodelBindingProvider.java)
recognizes by `format` and parses. It needs one thing an `.ecore` already has — a **format tag** — so a provider can
tell *whether it can parse the bytes without opening them*:

| | value |
|---|---|
| `MetamodelArtifact.format` | `"rubric-json"` (alongside the existing `MetamodelArtifact.ECORE = "ecore"`) |
| media type (HTTP `Content-Type` from the catalog) | `application/vnd.vellum.rubric+json` (the `+json` structured-syntax suffix lets generic tooling treat it as JSON) |
| file extension | `.rubric.json` |

The `format` tag / media type is the **out-of-band envelope**; the document's own `$grammar` is its **in-band** dialect
version — the same two-level scheme `.ecore` (envelope) and the Ecore XML's nsURI (in-band) already use. `metamodelId`
on the artifact is the document's `id`. No new distribution machinery: the future Rubric / `EmfJson`
`MetamodelBindingProvider` claims `bind(artifact)` when `format` is `"rubric-json"` and returns empty otherwise, so
the `ServiceLoader` fan-out routes each artifact to the one provider that understands it — exactly as the EMF provider
claims `"ecore"` today.

## Reserved / out of scope for v1

- **Schemaless content and open *attributes*.** The feature-map wildcard member (`any`) covers open *element* content of
  any resolvable type. What remains reserved is genuinely *schemaless* content — an element whose type resolves to no
  metamodel (that is the untyped/positional fallback, not a typed feature) — and EMF's `anyAttribute` (open
  *attributes*, undeclared datatype keys on a class), which would loosen a class's closed feature set and is a separate
  decision.
- **Cross-*project* references.** A `$ref` into a *different* checked-out project (not merely a different *metamodel* —
  those are covered above by `imports`) is a separate, larger feature (referential integrity across repositories) and is
  out of scope. So is a *bidirectional* cross-metamodel reference, which would need the imported metamodel to declare the
  matching end.
- **Behavioural Ecore.** `EOperation`s, derived/volatile features, OCL invariants, and generics are deliberately
  excluded — they describe a programming model, not versionable structure.

  > **Amended 2026-08-28 — `transient` and `changeable` were misfiled here.** Field evidence from a production
  > metamodel (see [rubric-emf-fidelity.md](rubric-emf-fidelity.md)) showed this exclusion's own criterion argues
  > *for* carrying `transient`: a transient feature **is not versionable structure**, which is a fact about
  > persisted state, not a programming model. `EmfModelMapper.toModelElement` already skips transient features, so
  > while Rubric could not say it, one metamodel expressed two ways projected into two different `Project`s.
  > `transient` and `readOnly` (Ecore's `changeable=false`) are now part of the grammar, each wired to a seam —
  > see [the shared modifiers](#features--attribute-or-reference) above. The rest of the bullet stands.

## What this drafts (and doesn't)

It drafts the **grammar**: the document skeleton (`$grammar`/`id`/`datatypes`/`enums`/`classes`), the built-in datatype
vocabulary and custom-datatype form, the class/feature model with its full modifier set and defaults, the identity
declaration, and the conflict-policy hook — enough that an `EmfJson` binding could resolve every feature kind against it
and a validator could check an instance — plus the [meta-schema](rubric.schema.json) that formally validates an
Rubric document, the `imports` / qualified-name syntax for cross-metamodel type reuse, the feature-map rendering for
ordered mixed content (with wildcard open content), and the distribution `format` tag / media type. It does **not**
implement the loader's semantic checks (cross-reference resolution, cycle detection, concreteness, wildcard-constraint
satisfaction), settle schemaless content or open attributes, or define cross-*project* references. Those are the
module's real work; this fixes the shape so each is an incremental decision. The grammar's own rule keeps it honest:
**declare exactly the six facts the contract needs, and refuse to grow past them.**
