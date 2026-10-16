# Managing metamodels

*For anyone shipping a Vellum client that has to open a project someone else created.*

A versioned Vellum project is a graph of ids, feature names and values. That is enough to merge, to version and
to store — and it is not enough to *render*, *validate* or *edit*. Those need the schema the model conforms to,
and the person opening the project may never have seen it.

So a metamodel has to have an identity, has to be able to travel, and has to be findable again on the other
side. This note is about those three things, and about the one place getting the order wrong was silently
serving the wrong schema.

---

## 1. The invariant everything else is built around

**The server stores a metamodel as opaque bytes and never parses it.** It keeps a string identifying the schema
and a blob containing it, and forms no opinion about either.

That is what keeps the platform framework-neutral: an Ecore, a Rubric grammar and a JSON-family schema are all
just bytes with a name, and adding a family does not touch the server. Every piece of interpretation is
client-side, which is also why nearly everything below lives in the client kit.

## 2. Identity: one id per project, derived rather than declared

A project's metamodel id is **derived at share** from the project's own reserved structure — the distinct
namespace stamped on each model node when it was imported — rather than typed in by a user or configured. It is
recorded with the share, so a later open resolves the schema from the stored id with no prompt.

Deriving beats declaring here for the ordinary reason: a declared id can disagree with the model, and nothing
would notice until someone opened it against the wrong schema.

### Where an nsURI stops being enough

That id is an EMF-shaped string, and two things eventually did not fit it:

- **An EMF-free family has no nsURI at all.** A Rubric model conforms to a Rubric grammar; a plain JSON model
  conforms to nothing downloadable but still has a *kind*.
- **A single stable nsURI cannot carry a version.** An upgradable-model pipeline has to know the package *and
  version* a stored model was written at in order to plan an upgrade to a newer one — and the nsURI is the part
  that deliberately does not change.

Hence a **metamodel-neutral content type** stored alongside: for EMF it *is* the nsURI; for other families it is
whatever that family needs to turn its kinds and versions into a string. The server still stores an opaque
string, so the generalisation is entirely client-side.

> **Two different things are called a content type, and conflating them would be a real bug.** This one is
> *schema identity*. The RCP separately has an Eclipse content type used for *editor routing* — which editor
> opens this file. They are different axes; the schema type may at most be used to derive the editor one.

## 3. Three ways a metamodel travels

| | Scope | Answers |
|---|---|---|
| **Per-project attachment** | This project | "What is *this* project's schema?" |
| **Server-wide catalog** | An nsURI, shared by every project using it | "What schemas does this server know?" — what an app lists when offering a choice |
| **Export bundle** | One export file | "Can this history be re-imported somewhere that never had the schema?" |

They are complementary rather than layered. The bundle makes an *export file* self-contained; the attachment
makes the *server* able to hand a client a schema it lacks; the catalog de-duplicates, so identical bytes are
stored once and many projects share one entry.

## 4. Which one to read first — and the defect that settled it

Both the attachment and the catalog can answer "what schema does this project use?", so a client has to pick an
order. Reading the catalog first looks obviously right: it is the shared, de-duplicated, canonical copy.

It is wrong, and the way it failed is worth the whole section.

Two projects shared models under the **same metamodel namespace**, the second having evolved that metamodel. The
catalog's namespace pointer is **append-only**, so the second share was refused — correctly — and the client fell
back to attaching the schema per project, which is also correct. What was not correct is that the *read* path
consulted the catalog first.

> So the second project's true schema sat on the server, in its own attachment, while every checkout of it
> registered the first project's older revision instead. Share reported success, and the model opened against the
> wrong metamodel.

The rule is not the bug and the fallback is not the bug. **The keys are what settle it:**

- an attachment is keyed by *this project*;
- a catalog entry is keyed by *an nsURI shared by every project that uses it*.

Only the first can never be wrong for the question being asked. And catalog-first was already wrong before the
namespace became append-only: while the pointer was last-write-wins, sharing A then B left the catalog at B's
revision and *A's* checkout silently registered it. Append-only merely reversed which revision you got and made
it permanent — which is the only reason the defect became reproducible enough to find.

> A last-write-wins shared pointer produces a wrong answer that changes; an append-only one produces a wrong
> answer that stays. The second is the one you can catch.

## 5. Finding it again on the client

Four pieces, each with one job:

| | Does |
|---|---|
| **`MetamodelBindings`** | id → binding. Composes explicitly registered bindings with providers discovered on the classpath; an unknown id resolves to *empty*, which is the signal to fall back to the neutral substrate |
| **`MetamodelResolver`** | The lookup seam a host binds over whatever registry it has, so a headless consumer can materialise a model without depending on *how* metamodels are registered |
| **`MetamodelRegistry`** | Resolves a namespace to a package, whether it came from a generated bundle or a schema loaded at runtime, registering every reachable package so a schema and what it references both resolve |
| **`MetamodelStore`** | Makes a user's registrations survive the session |

Two details in that last one are the kind that only show up in use.

**It copies the file rather than remembering the path.** On registration the schema — *and any sibling it
references* — is copied into the store's own directory, so the registration keeps working after the original is
moved or deleted. Each registration gets its own subdirectory keyed by source path, so re-registering the same
file is idempotent and two different files never collide, and the primary stays beside its siblings so a
multi-file schema's relative references still resolve.

**Persistence is best-effort and self-healing.** A copy that has gone missing or no longer loads is dropped on
reload rather than failing the start-up.

Resolution is memoised, so a checkout and every later open share one binding instance.

## 6. Absence is modelled, not special-cased

The seam that fetches and registers a metamodel is bound by a framework layer when one is present. When it is
absent — headless, or an EMF-free family — the step is skipped and share and checkout behave exactly as before.

That skip was itself identified as a design smell worth naming:

> "Skip when unbound" is the framework leaking through a hole shaped like its own absence.

Which is why the neutral content type exists: the EMF-free families genuinely need *some* association, and
modelling "this project's schema is a Rubric grammar" is better than modelling it as "the EMF path did not
apply."

## 7. The browser surface, and why its two endpoints differ

The browser has both distribution options, and the difference between them is the whole design — including in
permissions:

| | Needs |
|---|---|
| **The project's schema** (read) | `READ` |
| **The project's schema** (write) | `ADMINISTER` — the schema a project is governed by is not something a contributor gets to change |
| **The server-wide catalog** | A session only — a metamodel is a *shared* schema, so it is not project-scoped |

One transport detail is deliberately not part of the API. The wire carries the content base64-encoded inside
JSON, because it rides the ordinary request path rather than a binary one — and that encoding **stops at the
gateway**, which takes and returns bytes.

> A caller that had to know about base64 would be a caller that could get it wrong, and a schema is arbitrary
> bytes: it can be UTF-16 or carry a byte-order mark, and neither survives being treated as a string.

This surface exists because the browser could previously *name* the schema it was editing and never fetch it — so
it could not render or validate against it, and an app offering a choice of metamodel had no way to list what the
server held. Both were recorded as known gaps in a route-parity test rather than silently tolerated, which is
what eventually closed them.

**And fetching the bytes turned out not to be enough to validate against them**, which added a third endpoint
(ADR 0019 slice 6). An `.ecore` is only readable with EMF, and EMF does not transpile — so a browser holding the
artifact still had nothing it could do with it. `GET /projects/{id}/conformanceSchema` serves the metamodel as
**data** instead: the same `ConformanceSchema` projection the server's own validator holds, which the shared
`SchemaModelValidator` interprets in both runtimes. `READ`, like the bytes.

The three now divide cleanly, and conflating them is the mistake to avoid:

| Endpoint | Carries | Who can read it |
|---|---|---|
| `metamodelContent` | the project's `.ecore` **bytes**, served opaquely — the server never parses them | anything that has EMF, or wants to store them |
| `conformanceSchema` | the **projection** the server enforces, as JSON | anything at all, including the browser |
| `/metamodels` | the server-wide catalog, by nsURI | a session |

`conformanceSchema` answering `null` is not "unconstrained": a project's validator can be an arbitrary predicate
with no data form, so describing itself is an opt-in capability and `null` means "this server cannot tell you the
rules". The honest fallback is `POST /projects/{id}/validate`, which asks the server for the verdict instead.

## 8. One thing keyed by metamodel type that is not distribution

Quotas can be scoped by **metamodel type**: a cap on how many operations may touch elements of a given type, so
churn on one kind of element is bounded independently of another. It is worth naming here only to keep it apart
from its neighbour — the per-*operation*-type quota keys by the kind of change, this one by the kind of element
changed.

## 9. Reusing a feature name for both containment and a cross-reference

The one thing this project's containment handling asks of a metamodel owner, and the declaration to reach for
when it asks.

### What the engine does with a name

`ContainmentPolicy` keys on a feature **name**, because the server stores metamodels as opaque `.ecore` bytes
and cannot read `EReference.isContainment()` for itself ([ADR 0001](../adr/0001-repository-module-split.md)).
Ecore and Rubric both declare containment per reference per class, so the derivation collapses that onto the
name, **toward owning**: a name that is containment anywhere is containment everywhere.

That direction is deliberate and it is the safe one for a delete closure — treating an edge as owned keeps a
child inside its parent rather than stranding it. It is *not* safe for partitioning, which is the whole of
[ADR 0018](../adr/0018-containment-keyed-per-owning-type.md): a plain cross-reference that happens to share a
containment name is walked as if it owned its target, so the target joins a second partition.

This is not hypothetical. A downstream workstation gave one class an inverse reference whose name was already
containment on another, and 900 elements became members of two partitions each. It was found by that
application's own suite, which is why the detection now lives here instead.

### What you will be told, and when

Both bindings audit their own derivation:

```java
ContainmentCollapse collapse = EcoreContainmentPolicy.collapse(myPackage);   // or RubricContainmentPolicy.collapse(rubric)
assertTrue(collapse.dangerous().isEmpty(), collapse::explain);
```

Nothing is logged and nothing is refused — the report is a value, so the assertion is yours to place. `dangerous()`
is the list worth failing on: a name used both ways *where the cross-reference's target is itself contained
somewhere*, which is the shape that duplicates. `tolerated()` holds the reuses whose target is never contained,
where over-owning moves a root element into one partition instead of two. Both are reported; only the first is
worth acting on.

### Since phase 3, the engine can ask per type

The policy derived from your metamodel now answers two questions:

```java
policy.isContainment("ReleaseTrack", "audioContents");   // true  — the real owner
policy.isContainment("Recording", "audioContents");      // false — the cross-reference, told apart
policy.isContainment("audioContents");                   // true  — the collapsed question, unchanged
```

So a dangerous collision reported by the audit is **no longer acted on** by the partitioner or the integrity
constraints: they ask with the element's type in hand, and a type your metamodel does not declare as owning is
not owning. The reuse is still reported, because the key is still a name at the operator surface and the report
is what tells you the two declarations exist at all.

Two consequences for you:

- **A published policy is now `Type.feature` pairs**, derived over your concrete classes (inherited containment
  included, abstract classes excluded — an instance never reports an abstract type). It is no longer something
  to write by hand; `vellum.soft-conflicts.containment-features` stays a bare-name list and stays coarse.
- **Do not concatenate the two.** A bare name beside the pairs for the same feature matches every type and
  restores exactly the collapse the pairs remove. If you need the coarse answer for a feature, leave it
  unqualified; if you need the precise one, qualify every type that owns through it.

An element whose type is unknown — `type()` is permitted to be null — falls back to the collapsed answer, which
over-owns. That direction is deliberate: over-owning keeps a child inside a parent, and the opposite error
strands it.

### The declaration, if you have looked and it is fine

You are the right party to decide, and the library does not force a rename. Mark the **cross-reference** —
the declaration being over-owned, not the containment one:

**Ecore** — an `EAnnotation` on the reference:

```xml
<eStructuralFeatures xsi:type="ecore:EReference" name="audioContents" eType="#//AudioContent" upperBound="-1">
  <eAnnotations source="http://humanfactor.com/vellum/containment/1">
    <details key="collapse" value="no"/>
  </eAnnotations>
</eStructuralFeatures>
```

**Rubric** — the `collapse` key:

```json
"audioContents": { "ref": "AudioContent", "many": true, "collapse": "no" }
```

Three things to know about it:

- **It changes no containment.** The collapsed set is identical with and without the declaration, so your
  delete closure is unaffected. All it moves is the collision's own classification, out of `dangerous()` and
  into `acknowledged()`, where it stays visible.
- **It is per declaration, not per name.** An acknowledgement on `Recording.audioContents` says nothing about
  another class reusing the name, which will still be reported.
- **A stale one is reported.** Delete the declaration when the collision it covered goes away:
  `staleAcknowledgements()` lists any that suppress nothing, because an opt-out left behind becomes a standing
  permission the day somebody reuses the name again.

Only the exact value `"no"` counts. Rubric's loader **refuses** anything else; Ecore has no loader to refuse in,
so a near miss there simply does not match and the collision stays dangerous. Either way a typo does not quietly
become an acknowledgement.

### What this does not fix

The key is still a name. Two packages that both declare `Track` collide in `type()` terms, open content in a
Rubric feature map has no named class to judge, and generic JSON-LD records ownership per element and cannot be
served by any name-keyed policy at all. ADR 0018's later phases are about the key itself; this section is about
the one case where you are entitled to say "I know, and it is fine".
