# Design note — Naming & hierarchy for models within a project

**Status:** **sketch, since built.** The naming/hierarchy layer it proposes ships as
`client/workspace/directory` — `Structure`, `NodeKind`, `DirNode`, `DirectoryFacade`, plus the collision and
conflict machinery (`Collision`, `OnConflict`, `AutoRename`, `DirectoryConflictResolver`,
`FolderDeletePolicy`, `SearchQuery`/`SearchResult`) — over `emf.StructuredEmfRepository` and
`clientkit.emf.ResourcePerModelMapper`, and is exercised end to end as scene 24 of the Golden Paths tour.
Two of the sketch's own names (`StructuredSync`, `IncrementalCheckout`) are *not* the built ones; the
metamodel's EClass names (`ProjectStructure`, `StructureNode`, `Folder`, `Model`) **are** — they are still what
`structure.ecore` declares. Read the shipped package for the current shape, or
[Reconciled against the code](#reconciled-against-the-code) for the sketch-name → shipped-name map. This note
remains the pre-implementation design; where it and the code differ, the code is
authoritative. · **Scope:** how a project names and hierarchically organizes the
multiple models it holds · **Related:** spec §4.1 (project graph), §14.4 (Tessera partitioning),
§8 (conflict/merge), §6.1 (EMF mapping).
**Validated by** `structure.ecore` + `StructureManipulationSpikeTest` (metamodel loads; create /
rename / move / merge run on the real operation algebra and `Merger`); resource-per-model serialization
implemented as `emf.ResourcePerModelMapper` (`ResourcePerModelSerializationTest` + `catalog.ecore`); and
**wired into share/checkout** as `emf.StructuredEmfRepository` (`StructuredShareCheckoutTest`).

## Problem

A `Project` is a flat set of `ModelElement`s keyed by globally-unique `ModelElementId`. Multiple
models are *permitted* (multiple disconnected containment trees ⇒ multiple roots) but nothing
**names** them or organizes them into folders. We want users to name models and arrange them in a
hierarchy, and we want those names/moves to be **first-class, versioned, mergeable** — not side
metadata.

## Approach in one line

Model the organization as **ordinary elements in the same versioned element graph** — a tiny
reserved *structure metamodel* (`ProjectStructure` / `Folder` / `Model`) — so naming, foldering and
moving ride the existing operation algebra, conflict detection, merge, diff, history and undo/redo
with no new concurrency machinery. Map it to EMF resources and Tessera partitions at the boundary.

This is option **B (+C at the edge)** from the prior analysis.

## The reserved structure metamodel

A small metamodel (`structure.ecore`, nsURI `http://www.humanfactor.com/ProjectStructure/1.0.0`)
loaded **alongside** the domain metamodels the way `person.ecore` already sits beside
`library220.ecore`. Its instances live in the same `Project` as the domain elements.

```mermaid
classDiagram
    class StructureNode {
        <<abstract>>
        +String name
    }
    class Folder {
    }
    class ProjectStructure {
        <<singleton root>>
        +String schemaVersion
    }
    class Model {
        +String metamodelNsUri
    }
    StructureNode <|-- Folder
    StructureNode <|-- Model
    Folder <|-- ProjectStructure
    Folder "1" o-- "*" StructureNode : contents (containment) / container
    Model "1" --> "1" DomainRoot : root (cross-ref, not containment)
    class DomainRoot {
        <<any domain element>>
    }
```

*Figure: [reserved-structure-metamodel.svg](../diagrams/reserved-structure-metamodel.svg) — a pre-rendered
version of the diagram above.*

Sketch (Ecore-ish — as in `structure.ecore`):

```
EPackage structure  nsURI "http://www.humanfactor.com/ProjectStructure/1.0.0"

  abstract EClass StructureNode
    name      : EString                            // the human label (mutable)
    container : Folder [0..1]        eOpposite = Folder.contents   // parent link (the tree edge)

  EClass Folder  extends StructureNode
    contents  : StructureNode [0..*] containment, eOpposite = StructureNode.container

  EClass ProjectStructure extends Folder           // the one guaranteed root — a root folder
    schemaVersion : EString

  EClass Model   extends StructureNode
    metamodelNsUri : EString                        // which domain metamodel this model uses
    root      : EObject [1]                         // NON-containment reference to the model's root
```

> **Why `ProjectStructure extends Folder`:** an eOpposite is a single pairing, so `container` can be
> the opposite of exactly one `contents`. Making the root *be* a `Folder` gives one `contents`/`container`
> pair for the whole tree (rather than a separate root `contents`), which the spike confirmed loads cleanly.

### Identity & invariants

- **The structure root is well-known.** `ProjectStructure` has a fixed, derivable id so any client
  can find it without a lookup:
  `ModelElementId.fromString("structure:root")` (or `deriveFrom(projectId, "structure")`). It is the
  one element guaranteed to be a top-level root; every model/folder hangs beneath it. Solves the
  "which elements are roots?" ambiguity.
- **Ids are opaque and permanent.** A `Model`/`Folder` keeps its `ModelElementId` for life
  (survives commit/checkout/partition/migration). `name` is a *mutable attribute*, never the id, so
  rename/move never dangle. All links (`contents`, `container`, `root`) are by id.
- **`root` is a cross-reference, not containment.** The `Model` element *labels* a domain tree; it
  does not *contain* it. This keeps the domain metamodel untouched (no dependency on `structure`) and
  lets a domain root be re-pointed without moving the whole tree.
- **Invariants** (enforced as `IntegrityConstraint` + hard-checked in `CommitValidator`):
  1. `name` non-empty; unique among siblings of one `Folder`/root (not globally — global uniqueness
     is hostile to merges).
  2. `container`/`contents` is a **tree**: acyclic, single-parent. No folder is its own ancestor.
  3. A `Model.root` points at a live domain element that is a containment root (contained only via
     `Model.root`, not by another domain element).

## How it rides the existing algebra

`contents ⇄ container` is a **bidirectional containment**. The operation layer drives the child's
single-valued **`container`** pointer as the tree edge — the conflict-clean choice, since two moves of
the same node then collide on the one feature `(node, "container")`. A folder's children are *derived*
(scan for nodes whose `container` is that folder); at the EMF boundary `container` is the eOpposite of
`Folder.contents`, so EMF keeps the many-side consistent there.

> **Note (from the spike):** `SingleReferenceOperation`'s `bidirectional` + `oppositeFeature` fields are
> *metadata for the conflict detector* (they tell it the two features are one logical change) — `apply`
> only writes its own feature. So the operation layer treats `container` as the source of truth rather
> than trying to keep both sides in the same op.

Every structural edit is therefore an ordinary operation on an ordinary element:

| Intent | Operation(s) | Conflict unit |
|---|---|---|
| Rename a model/folder | `AttributeOperation(nodeId, "name", old, new)` | `(nodeId, "name")` |
| Move across folders | `SingleReferenceOperation(nodeId, "container", true, "contents", oldFolder, newFolder)` | `(nodeId, "container")` |
| Reorder within a folder | `MReferenceMoveOperation(folderId, "contents", childId, oldIdx, newIdx)` | `(folderId, "contents")` |
| Create a folder | `CreateDeleteOperation(folder, false)` + link into parent | — |
| Create a model | `CompositeOperation([...])` (below) | — |
| Delete a folder | require-empty delete, or `CompositeOperation` cascade | — |
| Cross-model reference | a plain reference by id (no new op) | the referencing feature |

Because these are the *same* operations the merge/diff/history layers already understand, renaming,
moving and organizing are automatically: versioned, diffable (`HistoryBrowser`), reversible
(`reverse()` → do/undo/redo), offline-recordable, and fine-grained-conflict-detected.

## Operation flows

### 1. Create a folder under the root

```
CompositeOperation([
  CreateDeleteOperation(folder = Model.create(newId, "Folder") with name="Fiction", isDelete=false),
  SingleReferenceOperation(newId, "container", true, "contents", oldValue=null, newValue=STRUCTURE_ROOT),
])
```
One atomic, undoable unit: the folder exists and is linked into `ProjectStructure.contents` (the
bidirectional op maintains both sides).

### 2. Create a model in a folder

Create the *structure* `Model` node, create the *domain* root element, and link them — atomically:

```
CompositeOperation([
  CreateDeleteOperation(domainRoot = ModelElement.create(rootId, "Library"), isDelete=false),
  CreateDeleteOperation(modelNode = Model.create(modelId,"Model") name="Grimm", metamodelNsUri=".../Library/2.2.0", isDelete=false),
  SingleReferenceOperation(modelId, "container", true, "contents", null, folderId),   // place under folder
  SingleReferenceOperation(modelId, "root", rootId= null, rootId),                    // label the domain tree
])
```
Subsequent domain edits (adding books, etc.) are ordinary operations on the domain elements reachable
from `rootId`; they are unaware of the structure layer.

### 3. Rename a model or folder

```
AttributeOperation(nodeId, "name", "Grimm", "Grimms' Fairy Tales")
```
Single attribute op. Uniqueness-among-siblings is checked by the integrity/validator layer at commit.

### 4. Move a model across folders

```
SingleReferenceOperation(modelId, "container", true, "contents", fromFolderId, toFolderId)
```
One bidirectional op re-parents the node and fixes both `contents` lists. The acyclicity constraint
rejects a move that would put a folder inside its own subtree.

### 5. Delete a folder

- **Require-empty (default):** validator rejects if `contents` non-empty; else
  `CompositeOperation([ unlink from parent, CreateDeleteOperation(folder, isDelete=true) ])`.
- **Cascade:** compute the requires-closure of the subtree (existing delete-closure machinery), then a
  single `CompositeOperation` of `CreateDeleteOperation(subtreeElements, isDelete=true)` — atomic and
  reversible.

### 6. Cross-model reference

No new operation. An element in model A references an element in model B by its `ModelElementId`, like
any other reference (e.g. a `Book` in one model citing a `Writer` in another). The structure layer is
irrelevant to the operation; it only matters at serialization (below).

## Concurrency & merge behaviour (the payoff)

With `FineGrainedConflictDetection`, structure edits inherit the model-level merge story:

- Two users **rename the same model** → same `(id,"name")` → **hard conflict**, resolved by a headless
  merge policy or the interactive prompt.
- Two users **move it to different folders** → same `(id,"container")` → **hard conflict**.
- One **renames** while another **moves** → different features → **coexist automatically**.
- Rename model *X* vs. rename model *Y* → different elements → coexist.

A cross-model refactor (create a model, move three others under a new folder, re-point a reference) is
one `CompositeOperation` — committed atomically, merged as a unit, undone as a unit.

## Serialization & partitioning (the edge — option C)

> **"Partition" here = Tessera fragmentation.** Throughout this note a *partition* is a **Tessera
> `Partition`** — a fragment of the project graph (one model or subtree) that can be stored and
> stream-checked-out on its own (spec §14.4). It is a distinct concept from the same word elsewhere in the
> design notes: the `(feature, key)` **key partition** in
> [reservation-conflict-detection.md](reservation-conflict-detection.md) (a set-partition in conflict
> detection), a **network partition** (a fault in the production-readiness harness), and **per-tenant
> partitioning** of the audit projection ([history-audit-projection.md](history-audit-projection.md), a
> data-at-rest isolation sense). Same word, four unrelated concerns.

- **Resource-per-model — implemented** as `emf.ResourcePerModelMapper` (companion to the
  `1 Project ⇄ 1 XMIResource` `EmfModelMapper`). `write(project, rs, structurePkg, baseUri)`
  materializes every EObject in one `ResourceSet`, then anchors the `ProjectStructure` root into a
  `project.structure` resource and each `Model.root` domain tree into **its own `XMIResource`** at a URI
  whose path is the folder chain (`Fiction/Grimm.xmi`, `Fiction/Classics/Andersen.xmi`). Setting the
  `container` edge lets EMF's eOpposite nest the structure tree; domain containment nests each model.
  A `Model.root` and any cross-model domain reference are written as cross-resource `href`s and resolved
  by `read(...)`, so the split layout round-trips to one unified `Project`. Verified end to end,
  including a book in one model authored by a writer in another.
  > **Id constraint (from the round-trip):** an element id must be XMI-safe — a **UUID is fine, but an id
  > that looks like a URI is not**. EMF writes a same-resource reference as the bare id (`author="<id>"`),
  > and an id like `grimm:jacob` is then reparsed on load as a `scheme:opaque` URI and fails to resolve.
  > (Cross-resource refs are written `path#fragment`, so a colon *after* the `#` is harmless.) The default
  > `ModelElementId.create()` (random UUID) satisfies this; the constraint only bites hand-picked ids.
- **Partition boundaries.** Make `Model.root` (and/or `Folder.contents`) *fragmenting* in the Tessera
  `FragmentationPolicy`, so each model becomes a `Partition`. A client can then **stream-checkout a
  single model or subtree** via `SnapshotStreamServlet` instead of the whole project.
  (Diagram: [large-model-partitioning.svg](../diagrams/large-model-partitioning.svg) — spec §14.4.)
- **History stays per-project** (unchanged): one linear history/branch set covers all models, so a
  commit can atomically span several — the property that makes cross-model refactors clean.
- **Wired into share/checkout** as `emf.StructuredEmfRepository`: `share(service, projectId, workspace,
  structureUri, log)` reads a structured workspace (entry point = its structure resource, models discovered
  by following `Model.root`) into the one unified `Project` and shares it; `checkout(service, projectId,
  into, structurePkg, baseUri)` resolves the head and materializes it back into split resources. The server
  still versions the single `Project`, so a versioned edit to the structure — e.g. renaming a model —
  **moves its file** on the next checkout (verified end to end). Overloads take a `SecuredRepositoryService`
  + `SessionId`, so the structured flow inherits the per-project ACL (a caller without READ is refused
  before any resource is written); and a `RepositoryHttpClient` overload runs the same flow **over the
  JSON/HTTPS wire** (verified: a workspace shares and checks back out split by model over HTTPS, cross-model
  href included).
- **Incremental checkout — implemented** as `StructuredEmfRepository.incrementalCheckout(service, projectId,
  into, structurePkg, baseUri, from, currentLayout)`. It layers on the *server-side* resolve (nearest-snapshot
  + forward replay of the unified `Project`, whose read cost is bounded by the snapshot cadence — see
  [persistence-and-fleet-coordination.md](persistence-and-fleet-coordination.md) §3, *The checkout / resolve
  read path*); this is the partition-aware layer above it. Re-checking out the head over a workspace already at
  version `from` classifies each instance resource against the diff, returning
  `IncrementalCheckout(version, branch, layout, rewritten, reused, removed)`:
  - the changed element ids from `getChanges(from, to)` (composites flattened via `subOperationsStar`) are
    mapped to their owning resource by `ResourcePerModelMapper.ownership(rs, layout)`, so a **pure content
    edit** rewrites only the one model file that owns the edited element — structure and every other model
    are `reused`;
  - a **structural change** (the set of instance URIs differs — a model renamed/moved/added/deleted) moves
    domain content between files and can stale cross-model `href`s, so *every* current resource is rewritten
    conservatively and any vanished file is reported `removed`.

  The materialized workspace in `into` is always complete and correct; the classification just tells the
  caller what to persist. Verified end to end: a book-title edit marks only the owning model `rewritten`,
  and renaming a model rewrites the tree and reports the old file `removed`. A `SecuredRepositoryService`
  + `SessionId` overload gates the same classification behind the per-project ACL (a caller without READ is
  refused before any resource is written, and the diff read is authorized under the same session); and a
  `RepositoryHttpClient` overload runs it **over the JSON/HTTPS wire** — the diff itself fetched over the
  `getChanges` route, and no round-trip made when a structural change is already decidable from the URI sets
  (verified for both: an incremental checkout rewrites only the edited model, secured and over HTTPS).
- **Incremental update over the sync endpoint — implemented** as `incrementalUpdate(endpoint, projectId,
  workspace, structurePkg, baseUri, from, currentLayout)`. The `RepositoryEndpoint` interface is the
  sync-protocol subset a client drives (spec §7.2) — `headOf` + `getChanges`, but **no checkout** — so this
  cannot re-fetch the head snapshot. Instead it fetches only the delta operations since `from` and **replays
  them onto the workspace's own project**, then rewrites in place, returning the same
  `IncrementalCheckout` classification. This is the genuinely incremental path: the whole project never
  crosses the wire, only the delta. Both the in-process `RepositoryService` and the remote
  `RepositoryHttpClient` implement `RepositoryEndpoint`, so the one overload runs in-process or over the wire
  (verified both: an in-process rename replays and reports the old file `removed`; a content edit over HTTPS
  replays in place, rewriting only the edited model).
- **Client-side sync loop — implemented** as `update(controller, workspace, structurePkg, baseUri,
  currentLayout, policy)`. This drives the full `SynchronizationController` loop (spec §7.2, §9) — pull,
  apply, or **merge** incoming changes against local pending edits under a `HeadlessMergePolicy` — over the
  client's unified in-memory project, then re-materializes the split resources to match. Which files changed
  is computed by **diffing the project the resources currently hold against the integrated project**, not
  from the server delta: this stays correct across a merge, where the delta alone would miss the transformed
  local-pending edits. Returns `StructuredSync(result, layout, rewritten, reused, removed)`; on `UP_TO_DATE`
  or an aborted `CONFLICT` nothing is rewritten (only a completed `UPDATED`/`MERGED` pull re-materializes;
  an aborted merge leaves the workspace exactly as it was). Verified: a plain pull re-materializes only the
  pulled model, and a non-conflicting merge re-materializes **both** the locally-edited and the
  remotely-edited model while leaving the structure resource reused.
- **Interactive conflict resolution — implemented** as `resolve(controller, workspace, structurePkg,
  baseUri, currentLayout, resolver)`. Where the sync-loop overload resolves the whole merge by one fixed
  `HeadlessMergePolicy`, this drives an `InteractiveMergePolicy` that asks the caller's `resolver` to decide
  **each** hard conflict (spec §9.1) — the seam an interactive merge UI implements — so one sync can keep the
  local side of one collision and take the incoming side of the next. Returns
  `ConflictResolution(sync, decisions)`: the re-materialized `StructuredSync` (only the models a kept edit
  touched are rewritten) plus the `Decision`s presented, in order, for review/log/replay. A resolver that
  returns `null` aborts, leaving the workspace untouched. Verified: resolving a hard `Mermaid.title`
  collision in favor of the local side rewrites only the Andersen model and keeps the local value; an
  aborting resolver leaves the split resources at their original content.
- **Merge audit log — implemented** as a `resolve(...)` overload taking a `MergeAuditLog` (`merge` package:
  `MergeAuditLog` / `InMemoryMergeAuditLog` / `MergeAuditEvent`, mirroring the crypto `KeyUsageLog` seam).
  Each sync records one append-only `MergeAuditEvent`: the outcome (`merged` / `updated` / `up-to-date` /
  `conflict`), timestamp (from an injectable `Clock`), the base version moved from→to, every hard conflict
  with the element ids involved and **the side that was kept** (`ACCEPT_LOCAL` / `ACCEPT_INCOMING` /
  `ABORT`), and which resources the resolved merge rewrote. This is the provenance trail for *which side of
  a collision a client discarded* — a merge silently drops one side of every hard conflict. Verified: an
  `ACCEPT_INCOMING` resolution logs one `merged` event naming the conflict, the kept side, and the rewritten
  Andersen file; an aborted merge logs one `conflict` event with an `ABORT` choice and an unchanged base.
- **Merge-audit export — implemented** as `InMemoryMergeAuditLog.export()` → `MergeAuditExport` (`merge`
  package). The trail exports to a portable, self-contained bundle: the ordered events, their deterministic
  `canonical` serialization, and a `digest` (SHA-256 by default; `export(algorithm)` selects another) that
  **seals** the canonical form. A recipient who holds the digest out of band recomputes it and detects any
  alteration — a flipped conflict choice, a changed outcome, a dropped record — via `verify(expectedDigest)`;
  `isIntact()` checks internal self-consistency. Unlike the crypto-signed `CustodyBundle`, this is an
  integrity checksum, not an attributable signature — enough to make an audit trail portable and
  self-verifying. Verified: an untouched export verifies against its own digest and is deterministic, while a
  trail with one flipped choice — or a dropped record — no longer matches the original seal.
- **Merge-audit import — implemented** as `InMemoryMergeAuditLog.importFrom(export, expectedDigest)` and
  `importFrom(export)`, the inverse of export: consolidating a received trail into a local store, seal
  checked on the way in. `importFrom(export, expectedDigest)` is the trusted path — it appends only if the
  events reproduce a digest held out of band, so a trail forged and re-sealed still fails (it can't reproduce
  the original digest); `importFrom(export)` is the trusted-channel convenience, checking only self-
  consistency (it catches transit corruption but not a wholly re-sealed forgery). A failed check throws
  `MergeAuditIntegrityException` and leaves the log untouched. Verified: a verified export imports intact and
  round-trips to the same seal; a re-sealed forgery — though self-consistent — is rejected against the
  original digest; and a corrupted export (stored digest ≠ its canonical form) is rejected by the
  self-consistency import.
- **Merge-audit merge — implemented** as `MergeAuditExport.merge(parts…)` — consolidating several trails
  into one (merging merge-audit logs). The parts' events are unioned (exact-duplicate events, e.g. from
  overlapping exports, collapse to one), ordered by timestamp (a stable sort — equal timestamps keep the
  parts' given order), and re-sealed. Each part's own seal is checked for self-consistency first; a corrupted
  part is rejected with `MergeAuditIntegrityException`. This is how a consolidation store folds many clients'
  trails into one authoritative, time-ordered history. Verified: two trails merge into one time-ordered,
  self-verifying export; a shared event across overlapping exports appears once; and a corrupted part is
  rejected.

## Validation rules (where enforced)

| Rule | Soft (`IntegrityConstraint`) | Hard (`CommitValidator`) |
|---|---|---|
| `name` non-empty / length / charset | warn | reject |
| sibling-unique name | warn (surface as soft conflict) | reject |
| tree acyclic, single-parent | — | reject |
| `Model.root` resolves & is a domain root | warn | reject |
| delete-folder require-empty (if that policy) | — | reject |

## Read / browse API (follow-on)

Add a structure read alongside the existing head/history/branches routes in `RepositoryGateway` and a
`tree` command in `Cli`: walk from `STRUCTURE_ROOT` over `contents`, returning `(id, name, kind,
children)`. Cheap, because structure is just elements already in the checked-out `Project`.

## Deliberately out of scope (note for later)

- **Per-folder ACLs.** ACLs are per-`projectId` today. The folder tree is the natural place to later
  scope/inherit permissions; the structure nodes already carry the identity to hang them on.
- **Per-model history.** Not proposed — it would be a deep change to the per-project versioning engine
  and loses atomic cross-model commits.

## Open questions

1. Sibling-uniqueness by exact name, or case-insensitive / normalized?
2. Delete-folder: require-empty vs. cascade as the default (or a per-call flag)?
3. Should `Model.metamodelNsUri` be authoritative for validation/migration routing, or derived from
   the domain root's type?
4. Do we allow a model to sit directly under `ProjectStructure` (no folder), or force a default folder?


## Reconciled against the code

The Status line above records that this note is the **pre-implementation spec** and that the code is
authoritative where the two differ. This section is that reconciliation, done the cheap and durable way: rather
than rewrite a design document into a description of its own outcome, it maps the **sketch vocabulary below to
the built vocabulary**, so a reader who greps a name from this note lands on the type that actually exists.
Everything not listed was checked and matches.

| In this note | Built as |
|---|---|
| `ProjectStructure` | **still `ProjectStructure`** — it is an EClass in `structure.ecore`, not a Java type. The client-side Java view of the same tree is `client.workspace.directory.{Structure,DirNode}`; `Structure` is a constants holder (`STRUCTURE_ROOT` + the feature names), not a rename of this EClass. |
| `StructuredSync`, `IncrementalCheckout` | **no equivalent** — neither name exists; the behaviours they stood for live in `DirectoryFacade` and the ordinary checkout path |
| `Folder` / `Model` / `File` | **still those EClasses** in `structure.ecore`. The client-side Java view flattens them to the `NodeKind.{FOLDER,MODEL,FILE}` enum on `DirNode` — a projection of the metamodel, not a replacement for it. |
| `StructureNode` | **still `StructureNode`** (the abstract EClass). `DirNode` is the client-side record that stands in for one, carrying `(id, name, kind, path)`. |

Verified unchanged: `Structure.STRUCTURE_ROOT` (exactly that constant), `Structure`'s feature names
(`NAME`/`CONTAINER`/`CONTENTS`/`ROOT`/`METAMODEL_NS_URI`/`CONTENT_TYPE`/`SCHEMA_VERSION`), and both validating
tests plus their `structure.ecore` / `catalog.ecore` fixtures. The shipped package adds collision handling this
sketch does not describe: `Collision`, `OnConflict`, `AutoRename`, `DirectoryConflictResolver`,
`FolderDeletePolicy`, `SearchQuery`/`SearchResult`.
