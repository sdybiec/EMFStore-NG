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

## 8. One thing keyed by metamodel type that is not distribution

Quotas can be scoped by **metamodel type**: a cap on how many operations may touch elements of a given type, so
churn on one kind of element is bounded independently of another. It is worth naming here only to keep it apart
from its neighbour — the per-*operation*-type quota keys by the kind of change, this one by the kind of element
changed.
