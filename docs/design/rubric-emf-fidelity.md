# Rubric and EMF fidelity — what a production Ecore loses, and what to do about it

- **Status:** **Built.** This note was written as analysis — it enumerates the evidence and scores the options so
  each is an incremental decision. Its recommendation was then implemented on 2026-08-28: `transient`, `readOnly`
  and the enum wire spelling are in the grammar, and `EcoreToRubric` is the converter. **Read the amendment at the
  end before trusting the counts in the middle** — building it corrected three of them. One finding is a live
  defect in the Ecore→Rubric conversion (`unique`, below) rather than a grammar question, also recorded in
  [ADR 0012](../adr/0012-emfjson-shape-and-rubric-json-metamodel.md#field-evidence-a-525-feature-production-metamodel).
  Companion to [rubric-metamodel-grammar.md](rubric-metamodel-grammar.md), whose
  *Reserved / out of scope for v1* section this note argues with in one place and agrees with in three.

[Rubric](rubric-metamodel-grammar.md) was designed against fixtures under a deliberate rule — *declare exactly the six
facts [ADR 0008](../adr/0008-framework-neutral-model-mapper-seam.md)'s contract needs, and refuse to grow past them.*
It has now met a metamodel nobody here wrote: two production `.ecore` files (103 classes, 56 enums, 5 custom
datatypes, **525 structural features**) plus the external Texo package they inherit from. This note is what that
contact turned up, and what the grammar might reasonably do about it.

The headline is that the rule held. The multiplicity, ordering, containment, opposite, default-value and identity
machinery converted with no loss at all. What remains is a short, specific list — and the most consequential item on
it is not a missing grammar key.

## The measurement

Every Ecore attribute the two metamodels actually use, and where it landed. Counts are from the source `.ecore`
files; the "carried" column is from the generated Rubric documents.

| Ecore fact | Uses | Carried |
|---|---|---|
| `lowerBound = 1` | 113 | ✓ `required` |
| `eOpposite` | 80 | ✓ `opposite` |
| `defaultValueLiteral` | 77 | ✓ `default` |
| `containment` | 44 | ✓ `containment` |
| `ordered = false` | 21 | ✓ `ordered` |
| `abstract` | 11 | ✓ `abstract` |
| `eKeys` | 6 | ✓ `conflict: "keyed:<attr>"` |
| `instanceClassName` (datatype) | 5 | ✓ `base` + `pattern`/`format` |
| finite `upperBound > 1` | 1 | ✓ `bounds` |
| enum literal `value` | 220 | ✗ |
| `transient` | 20 | ✗ |
| enum literal `literal` | 31 | ✗ |
| `resolveProxies = false` | 26 | ✗ — EMF proxy-loading strategy, not a model fact |
| `unsettable` | 4 | ✗ |
| `changeable = false` | 3 | ✗ |
| `derived` / `volatile` | 3 | ✗ — feature omitted entirely |
| `EAnnotation` (emffrag, CDO `DBStore`) | 5 | ✗ — storage directives for other runtimes |
| `EOperation` | 8 | ✗ — behaviour |

522 of the 525 features emitted. Both documents validate against [`rubric.schema.json`](rubric.schema.json) and load
through `RubricParser`.

## The defect that isn't a grammar gap: `unique` has inverted defaults

`EAttribute.isUnique()` defaults to **`true`** in EMF. `MultiAttributeOperation.unique` defaults to **`false`** in
Vellum — a documented choice, since a Rubric attribute is a bag unless declared otherwise.

The production metamodel has **11 many-valued attributes and not one of them declares `unique`**. All 11 are
therefore sets in EMF, and all 11 became bags in the generated Rubric. The 59 places the file *does* write
`unique="false"` are every one of them on a *single*-valued attribute, where the flag is inert — so the only place
EMF states uniqueness explicitly is the place it cannot matter, and the places it does matter all ride the default
that Rubric inverts.

This is observable, not theoretical. Two users each add `"mixed"` to `Regatta.genderCategories`:

| Path | Result |
|---|---|
| EMF binding — `EmfModelMapper` stamps the flag from `EAttribute.isUnique()` | set-union, one occurrence |
| Rubric binding — no `unique` key, so `false` | two occurrences |

Same metamodel, same edit, different converged state. The grammar can already say the right thing
(`unique: true`); the converter did not say it. **A faithful Ecore→Rubric conversion must emit `unique: true` on
every many-valued attribute the Ecore does not mark `unique="false"`** — the flag cannot be passed through, it has to
be inverted through EMF's default.

Worth noting that this is the third defect this one key has produced: it was also the key the meta-schema rejected
while `RubricParser` accepted it, and the key whose enforcement was scoped to many-valued features while the loader
accepted it on single-valued ones. A flag whose default differs between two systems that must agree is a standing
hazard, not three unlucky coincidences.

## The standing exclusion this note argues with

[rubric-metamodel-grammar.md](rubric-metamodel-grammar.md) already decided most of the remaining list, under
*Reserved / out of scope for v1*:

> **Behavioural Ecore.** `EOperation`s, derived/volatile/transient features, `changeable`, OCL invariants, and
> generics are deliberately excluded — they describe a programming model, not versionable structure.

*(Quoted as it stood. That bullet has since been amended: `transient` and `changeable` were carved out of it, on
the argument this section makes.)*

Three quarters of that holds up against the evidence. `EOperation` (8 uses) and OCL are behaviour; `derived` /
`volatile` (3 uses) are computed views with nothing to version; `changeable` (3 uses) is a statement about the
generated Java setter, which is a programming model exactly as the note says.

**`transient` is misfiled.** The exclusion's own rationale is the argument against it: a transient feature *is not
versionable structure*, which is a fact about persisted state and not about a programming model. XMI does not
serialize it. And Vellum already agrees — `EmfModelMapper.toModelElement` skips transient attributes and references
when projecting an `EObject` into a `ModelElement`, with a comment saying exactly why.

So the position today is that **the EMF binding acts on `transient` and Rubric cannot state it**, which means one
metamodel expressed two ways projects into two different `Project` graphs. 20 features in this metamodel (3
attributes, 17 references) sit on that divergence. That is not a request to support an EMF feature; it is a request
to make two bindings of one model agree.

## The constraint that decides most of the rest

Two rules already in force do most of the work here.

**A declaration must do something.** [ADR 0013](../adr/0013-enforcing-the-rubric-grammar.md) admitted the `unique`
flag only once it reached a seam, and `RubricParser` now *rejects* `ordered` / `unique` / `conflict` on a
single-valued feature precisely because they would be accepted and silently discarded. The grammar therefore
forbids of its authors exactly what a documentation-only key would be doing. **No key should be added here that does
not reach `RubricValidator`, `RubricEditor`, `RubricConflictPolicy`, the merge, or the lift/lower pair.** This alone
disqualifies `interface` — Rubric's `abstract` already prevents instantiation and Vellum draws no further
distinction, so the key would have no seam to reach. (`identifiable.ecore`'s `IdentifiableInterface` is
`interface="true" abstract="true"`; only the second survives, and nothing downstream misses the first.)

**Optional is not the same as backward-compatible.** Under `$grammar: vellum/rubric/1` an unknown key is a parse
concern, but a v1 reader that ignores `transient: true` will *commit data it should not have*. A fact that changes
behaviour needs a version bump or a must-understand marker; a fact that only adds fidelity (an enum's lexical form)
is safely optional. These are different kinds of addition and should not be waved through together.

## Options

**A — grow the core grammar.** Add keys directly to the class/feature model. Cheapest to specify, uniformly
enforced, and each key lands in exactly two places (`RubricParser`'s key-set constants and `rubric.schema.json`),
whose correspondence is now checked exhaustively rather than by fixture. Cost: every key is one a plain-JSON author
must read past, and Rubric's premise is that they do not have to.

**B — a namespaced extension bag.** An `x-`/`ext` object per element carrying uninterpreted facts. Gives lossless
Ecore→Rubric→Ecore round-tripping without growing the interpreted grammar. Rejected here: it re-imports precisely
the `EAnnotation` problem this grammar declined to carry — untyped, uninterpreted, unenforceable — and it needs an
explicit carve-out from the *must do something* rule, which is the rule holding the grammar's shape.

**C — a layered EMF profile.** A companion sub-grammar (`vellum/rubric/emf/1`, or a reserved `profiles` key) that a
consumer may or may not understand. Keeps the core minimal so ADR 0012's scope thesis survives intact, while making
EMF fidelity first-class and *validatable* rather than a blob. Cost: a second grammar to version, enforce and
document. Right answer if a second EMF-specific fact set appears; premature for the two keys below.

**D — no grammar change; fix the converter and report the loss.** Correct the `unique` inversion and have the
converter emit a fidelity report naming every construct dropped. Correct and sufficient for everything Vellum
genuinely does not act on, and it is the right answer for `EOperation`, the tool annotations, `resolveProxies`,
`derived`/`volatile` and `changeable`. It is *not* sufficient where the loss changes behaviour.

## What each candidate would cost

**Reaches a seam, no core change:**

| Candidate | Uses | Where it lands |
|---|---|---|
| `transient` | 20 | An ingress filter in the lift, mirroring what `EmfModelMapper.toModelElement` already does. Deterministic, convergence-safe, and it closes the cross-binding divergence above. |
| enum lexical form | 31 | A rendering table in `RubricLift` / `RubricLower`. Pure fidelity, safely optional, no behaviour change. |

**Core change, disproportionate to the evidence:**

`unsettable` (4 uses) is the one genuine expressiveness gap, and it is expensive for a reason worth stating
precisely: the neutral model **conflates null and unset today**. `EmfModelElement.setAttribute` maps a `null` value
to `eUnset`, and `EmfModelElement.getAttribute` returns `null` for an unset feature. Admitting the third state means
a change to the value domain, an operation or operation flag to carry it, a codec tag, merge semantics for
set-versus-unset, and byte-parity re-established across the transpiled merge core. Four occurrences in 525 features
does not buy that. Leave it recorded as the open question ADR 0012 now makes it, and revisit when a second metamodel
needs it.

**Do not add:** `interface` (no seam, per the rule above), `resolveProxies`, the tool `EAnnotation`s, `EOperation`s,
`changeable`, `derived`/`volatile` — the standing exclusion is right about all of these. Enum integer `value` too:
220 uses, but no consumer that keys on it, and `EmfEnums` stores the literal's `getName()`, which is what the wire
format needs.

## Where this leaves the grammar

Option A restricted to `transient`, `readOnly` and the enum lexical form, each wired to a seam before it is
admitted; option D for `unique` and everything in the *do not add* list. **All of this is now built** — see the
amendment at the end of this note for what changed once it met the compiler. That is two keys, one of which corrects a divergence the
codebase already has and the other of which is a lossless rendering detail. The rule the grammar was built on —
*exactly the six facts, and refuse to grow past them* — survives both, because neither is a seventh fact: `transient`
says which features the six facts apply to, and the lexical form says how one of them is spelled.

The larger finding is methodological and belongs to the [audit ledger](design-note-audit-ledger.md) as much as here.
Nothing in this note was found by reading a document. It was found by running the system against a metamodel from
outside the repository and then enumerating the input rather than inspecting the output — the ledger's own
[method step 9](design-note-audit-ledger.md#method), reached this time in a converter rather than a document.


## Built — and three things the evidence turned out not to say

The recommendation above was implemented: `transient`, `readOnly` and the enum wire spelling are in the grammar
(`RubricParser`, `rubric.schema.json`), each reaching a seam, and `EcoreToRubric` is the converter Option D asked
for. Building it corrected three claims this note made from a hand conversion.

**`readOnly` has no evidence in this metamodel at all.** The note counted "`changeable=false` × 3" and
"`derived`/`volatile` × 3" as separate buckets. They are **the same three features** — `averageAge`, `ageCategory`
and `imageCoordinate` are each derived *and* volatile *and* transient *and* unchangeable. The converter drops a
derived feature entirely, before `readOnly` is ever considered, so the production metamodel yields **zero**
`readOnly` declarations. The key was admitted on the strength of reaching a seam, which it does
(`RubricTransientReadOnlyEnumTest` proves it); it was not admitted on the strength of field evidence, because
there is none. Recorded plainly because this note's whole argument is that evidence should drive the grammar.

**`transient` carries 17, not 20**, for the same reason: three of the twenty transient features are also derived,
and the feature drops out before the flag matters.

**Two platform datatype libraries, not one.** The note treated custom datatypes as the only type-mapping concern.
In fact 38 attributes use the XSD library at `http://www.eclipse.org/emf/2003/XMLType` (`String`, `Int`,
`Base64Binary`, …), whose names carry no `E` prefix. A converter that maps only Ecore's own `E`-prefixed names
emits a Rubric referencing datatypes it never declares — an invalid document. `EcoreToRubric` recognises these by
**namespace** rather than by an enumerated name list, and reports anything it cannot map rather than inventing a
local type.

The `unique` finding stands exactly as written, and is now guarded by
`EcoreToRubricTest.everyManyValuedAttributeCarriesItsUniquenessExplicitly` against the real metamodel, with a
hand-built fixture proving the converter does not simply write `true` unconditionally.

## The other layer: what a `ModelElement` cannot hold

Everything above is about the grammar — what Rubric can *state* about a metamodel. The instance model has its own
limits, and one of them was producing a wrong answer rather than a lossy one.

**A Vellum element carries its type as a bare `EClass` name.** `EmfModelMapper.toModelElement` stores
`eo.eClass().getName()`, and nothing in the neutral model records a namespace per element. `EmfTypes.resolve`
rebuilt from that name by taking the **first match** across the preferred package, the packages reachable from
it, and the resource set's registry. With two metamodels each declaring `Book` — not exotic, since the resolver
exists precisely so a model can reference a type from another metamodel, and the two production `.ecore` files
measured above inherit from a third external package — an element written as `ledger::Book` was rebuilt as
`catalog::Book`, taking that class's feature set with it. Nothing was raised at any layer.

That is a different severity from the rest of this note. Everything else here *loses* a fact; this *invents* one,
and a checkout that returns the wrong model is worse than one that fails, because it looks like it worked.

**An ambiguous name is now refused**, naming both metamodels, keyed on `nsURI` so one metamodel loaded twice is
one candidate rather than a collision. The whole EMF suite passed unchanged, so nothing in the existing corpus
was relying on the first-match behaviour.

**What that does not do is let the model say which class was meant**, and the reason is the same shape as
`unsettable`'s: the fix lives below the grammar. Namespacing `type()` changes the wire format, the operation
stream, the merge and the transpiled engine's byte parity, and 81 production call sites compare a type to a bare
string today. Refusing closes the half that can be closed without moving the wire — the half where the system is
confidently wrong. The representational half stays open, recorded here beside `unsettable` and revisitable for
the same reason: when a second metamodel needs it.

Three further instance-layer limits, none of them producing a wrong answer, all worth knowing:

- **Null and unset are one state** (`EmfModelElement` maps a null value to `eUnset` and returns null for an unset
  feature). This is what makes `unsettable` expensive above — one gap surfacing at two layers.
- **Datatype values are untyped on the wire.** A custom `EDataType` travels as its `EFactory` string, so it
  round-trips exactly when the metamodel is present and its factory is symmetric; a consumer holding a `Project`
  without the metamodel cannot tell an `EDate` from a string that looks like one.
- **Dangling map and feature-map entries are dropped silently** rather than represented as absent-with-a-reason.
