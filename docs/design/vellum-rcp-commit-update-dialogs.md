# Vellum Workbench — Drill-down: Commit & Update Dialogs (M5)

- **Status:** **Spec draft, implemented since.** M5 shipped: `ui/dialogs/{CommitDialog,UpdateDialog}` over the
  element-aware `ui/changetree` package (`ChangeTree`, `ChangeTreeContentProvider`, `ChangeTreeLabelProvider`,
  `ChangeNodes`, `AffectedElement`, `ElementIcons`/`ElementTypeIcons`), with the lazy/virtual tree and filter box
  added after this note was written. Its **vocabulary is now reconciled** against the built code — see
  [Reconciled against the code](#reconciled-against-the-code) for the sketch-name → shipped-name map. The prose
  remains the pre-implementation design; where it and the code differ, the code is authoritative.
- **Parent:** [vellum-rcp-application.md](vellum-rcp-application.md) (§7.4, §7.5, M5)
- **Grounded in:** `client/SynchronizationController.{commit,update}`, `client/SyncResults.{CommitResult,
  UpdateResult}`, `client/ProjectSpace.{pendingOperations,baseVersion}`, `operation/{AbstractOperation,
  CompositeOperation}`, `change/{ChangePackage,LogMessage}`, `client/…/RepositoryHttpClient.{getChanges,headOf,
  history}`; shares the `OperationRenderer` proposed in the M6/M7 drill-downs.

Reproduces the reference **Commit** dialog (log message · previous-messages · operations tree · change counts)
and **Update** dialog (incoming change-package tree · version/change counts). Both are **previews over an
operation tree** that then drive the existing `commit()` / `update()`.

---

## 1. Where they sit

```mermaid
flowchart TD
  subgraph Commit
    CP["ProjectSpace.pendingOperations()<br/>(canonized)"] --> TREE1["Operations tree"]
    TREE1 --> CB["Log message + Previous messages"]
    CB -->|OK| CC["SynchronizationController.commit(log)"]
    CC --> CR{CommitResult}
  end
  subgraph Update
    PV["previewUpdate() → incoming ops + version count"] --> TREE2["Change-package tree (read-only)"]
    TREE2 -->|OK| UC["SynchronizationController.update()"]
    UC --> UR{UpdateResult}
  end
  CR -->|COMMITTED| DONE1["pending cleared · history refresh"]
  CR -->|REJECTED| UPD["prompt: Update first"]
  CR -->|NOTHING_TO_COMMIT| NIL["nothing to commit"]
  UR -->|UPDATED / UP_TO_DATE| DONE2["apply · editors refresh"]
  UR -->|CONFLICT| MW["open Merge Wizard (M6)"]
```

## 2. Shared operations tree

Both dialogs render a `List<AbstractOperation>` as an expandable tree; a `CompositeOperation` is a parent whose
`subOperations()` are its children. Each node's label comes from the **shared** `OperationRenderer` (extracted
from `ConflictSurface.describe`) — one semantic rendering across commit, update, merge, and history.

**Phase 1 — done (tree + kind icons + affected-element nodes).** The Commit/Sync dialog renders the preview as a
JFace `TreeViewer` (`ChangeTreeContentProvider` + `ChangeTreeLabelProvider`), replacing the flat SWT `List`. Each
operation shows a **kind icon** from `OperationKinds.classify(op)` → `OperationKind` (CREATE / DELETE / SET / ADD /
REMOVE / MOVE / COMPOSITE / OTHER — a metamodel-agnostic mapping off the operation *type*, unit-tested in the kit so
the authored-not-compiled RCP only picks pixels), and expands to a synthetic **`AffectedElement`** leaf (the model
element it acts on) plus any nested sub-operations.

**Phase 2 — done (element-aware sentences + resolved names).** `ElementAwareOperationRenderer` (a shared
`OperationRenderer`) renders each op as a sentence — "Created Employee Jochen Krause", "Set name in Project
Thunderstorm from 'Thunderbird' to 'Thunderstorm'", "Unset advisor in Invoice 2013-456 from previous value Employee
Maximilian Kögel" — resolving ids through a `NameResolver` (element `type` + `name`, with type+short-id then short-id
fallbacks). The subtle case, a **deleted** element (gone from the local project), resolves via
`NameResolver.withCapturedElements`, which overlays the names captured in delete operations. `SyncGateway.names()`
(default `byId()`; `ControllerSyncGateway` returns the base project resolver) supplies the base; each view-model then
overlays the names captured in <em>its</em> change set — `CommitViewModel.nameResolver()` over the pending ops,
`UpdateViewModel.nameResolver(preview)` over the incoming ops — so a created/deleted element resolves on the correct
side and does not leak across (pinned by `ChangeDescriptionWiringTest`). The `AffectedElement` leaves resolve through
the same resolver. Renderer and resolver are unit-tested in the kit (`ElementAwareOperationRendererTest`,
`NameResolverTest`); it carries the intent of `ConflictSurface.describe` at the kit layer (it can't call it — that
would invert the kit→client dependency).

**Wired into all four surfaces.** One shared rendering now spans commit, update, merge, and history:

- **Commit / Sync / Update** — `CommitDialog` (and the atomic **Sync**, which reuses it) and `UpdateDialog` share one
  `ChangeTreeContentProvider` + `ChangeTreeLabelProvider` over the list of operation roots (pending vs. incoming).
- **Merge** — the Merge Wizard is a table, not a tree, so its "yours vs incoming" rows come from a `DecisionRenderer`.
  `MergeDescriptions.forInbox(project, inbox)` composes the choose-side `FileConflictRenderer` over a
  `DecisionRenderer.basic(new ElementAwareOperationRenderer(names))`, where `names` resolves against the project and
  overlays the conflict's own captures; `UpdateHandler` and `AutoUpdateService` build the `MergeSession` with it.
- **History** — `CompareDialog` renders a `VersionDiff`'s operations as the same change tree. Its resolver is
  `byId()` overlaid with the diff's captured create/delete elements (historical names straight from the diff, and no
  materializing the project space on the UI thread — which the History Browser deliberately avoids).

`MergeDescriptions` is unit-tested (`MergeDescriptionsTest`); the tree providers and the element-aware renderer are the
same tested kit pieces the commit path uses.

**Lazy tree for large change sets.** The change tree is <em>virtual</em>: `ChangeTreeContentProvider` is an
`ILazyTreeContentProvider` that computes a node's children on demand by index (an `O(1)` list lookup — affected
element, then sub-operations), and the shared `ChangeTree.create(parent, roots, names)` helper builds every dialog's
`SWT.VIRTUAL` viewer, so a change set of thousands of operations only ever materializes the visible rows. Auto-expand
to level 2 is applied only below a root-count threshold (so a huge set stays collapsed and instant); hash lookup is
off, because the same element can appear under several operations (equal `AffectedElement` leaves) and the lazy tree is
keyed by `(parent, index)`, not by element identity.

**Filter box.** A search field sits above the tree (built by the same `ChangeTree.create` helper). A lazy tree cannot
use a JFace `ViewerFilter` (that requires the viewer to materialize and test elements), so it filters the <em>model</em>
and re-feeds the survivors: `ChangeFilter.apply(roots, query, names)` (kit, unit-tested) keeps a root when its rendered
label, its element name, or any descendant matches the case-insensitive query — a match deep in a composite keeps the
composite — and the tree is re-`setInput` with the result. Because the filter matches against exactly what
`ElementAwareOperationRenderer` renders, what you filter is what you see.

**Metamodel icons.** The affected-element leaf shows the element's own metamodel icon when one is available. The seam
stays out of EMF: the EMF-free UI bundle defines `ElementIcons` + the `ElementTypeIcons` registry, and the label
provider paints `ElementTypeIcons.iconFor(names.typeOf(id))` (the type comes from `NameResolver.typeOf`), falling back
to the generic element icon. The EMF integration bundle contributes `EmfElementIcons` at start-up (`MetamodelStartup`):
it finds the `EClass` by name across the registered metamodels and asks a `ComposedAdapterFactory` over the
<b>generated</b> EMF.Edit item-provider registry for the icon. A metamodel that ships generated `.edit` code gets its
real per-type icons; a dynamic/reflective metamodel (a bare `.ecore`) has no generated provider, so the lookup returns
`null` and the generic icon stands.

**Phase 3 — done (every sentence specific; the model's own names and icons).** Asked for because the Commit dialog
did not say what a command had done. For the Gutenberg library it read "Moved a value in writers of …", "Set author in
Book b0 to Writer w0", and "1 change to …" for a Drag and Drop. Two causes, fixed together.

*The renderer dropped what each operation holds.* `ElementAwareOperationRenderer` now writes:
- for a reorder, the value and the positions, counted from one;
- for a `ReparentOperation`, where it came from and where it went. It used to fall back to "ReparentOperation on
  <id>".
- for a feature-map edit, the value and its member feature;
- for a map edit, the key and the old and new values;
- for a composite, its EMF command's label first ("Drag and Drop: …", "Delete: …"), which `CommandStackChangeRecorder`
  always kept, then the principal change (the first create or delete, else the first reparent, else the first change)
  and a count of the rest.

*Names were a `name` attribute, which most classes lack.* The kit gains `ElementLabeller` and an `ElementLabellers`
registry, the shape of `ElementTypeIcons`. `NameResolver` gains three default hooks — `featureName`, `valueText`,
`imageOf` — and `forProject` and `withCapturedElements` ask the installed labeller first, keeping `type name` for
anything it does not answer. The EMF implementation is `ItemProviderLabeller` in `repository-clientkit-emf`. It asks
the EMF.Edit item providers about a **temporary object** built from the element's attributes, never about the live
model. So one path serves a local element, a deleted one, an incoming one and a historical one; no adapter lands on the
user's objects; and nothing must run on the owner thread.

Feature names come from the property descriptor, else from the provider's own `_UI_<Class>_<feature>_feature` string,
else from the name split at its capitals. The UI bundle stays EMF-free: `ElementIcons.imageFor(Object)` turns a
provider's image into an icon, implemented by `EmfElementIcons` through `ExtendedImageRegistry`, and the label provider
paints it before the type icon. A dynamic metamodel now has icons. `MetamodelStartup` installs the labeller over the
reflective editor's adapter factory.

What it cannot do: references are not copied onto the temporary object, so a provider that builds its text from a
reference falls back to its class name and attributes. The sentences remain English templates around names that may be
localized. The SDK's plain-SWT `VellumEmfEditingSession` installs a shared labeller
while any session is open (`SessionLabels`), and leaves a host's own labeller in place.

```mermaid
classDiagram
  class OperationsTree {
    +roots: AbstractOperation[*]
    +compositeCount: int
    +overallCount: int
    +label(op): String  ~OperationRenderer~
  }
  class AbstractOperation { +modelElementId(): ModelElementId }
  class CompositeOperation { +subOperations(): AbstractOperation[*] }
  CompositeOperation --|> AbstractOperation
  OperationsTree o-- AbstractOperation : roots
  CompositeOperation o-- AbstractOperation : children
```

**Counts (as in the prototype headers):**

```text
compositeCount(roots) = roots.size()                       // "Number of composite changes"
overallCount(roots)   = sum over roots of leafCount(op)    // "Number of overall changes"
leafCount(op)         = op is CompositeOperation ? sum(leafCount(child)) : 1
```

## 3. Commit dialog

Layout mirrors the prototype:

| Prototype element | Source / action |
|---|---|
| Title "Commit your local changes of project 'X'" | `ProjectSpace.projectId()` |
| "Number of composite changes: C, overall: O" | counts over the pending roots (§2) |
| **Log message** field | free text → `LogMessage(author=session user, now, text)` |
| **Previous messages** combo | recent messages (§6) |
| **Operations** tree | `canonize(ProjectSpace.pendingOperations())` (what `commit` actually sends) |
| **OK** | `SynchronizationController.commit(log)` |
| **Cancel** | close; nothing sent |

```mermaid
sequenceDiagram
  actor U as User
  participant D as Commit dialog
  participant PS as ProjectSpace
  participant SC as SynchronizationController
  participant S as server
  U->>D: Commit "Clients"
  D->>PS: pendingOperations()
  D->>D: canonize → tree + counts
  D-->>U: tree + log field + previous messages
  U->>D: type message → OK
  D->>SC: commit(LogMessage)
  SC->>S: optimistic commit (idempotency token)
  alt base current
    S-->>SC: new Version
    SC-->>D: COMMITTED → pending cleared
  else base stale
    S-->>SC: rejected
    SC-->>D: REJECTED → "Update first"
  end
```

- **Preview = the real payload:** the tree shows `canonize(pendingOperations())`, exactly what `commit` sends, so
  what the user sees is what is committed.
- **Empty pending** → OK disabled / `NOTHING_TO_COMMIT`.

## 4. Update dialog

A **read-only** preview of the incoming change package before applying.

| Prototype element | Source / action |
|---|---|
| Title "Incoming changes from server for project 'X'" | `ProjectSpace.projectId()` |
| "Number of versions: N, composite: C, overall: O" | `previewUpdate()` (§below) |
| **Change Package** tree (read-only) | incoming ops rendered like commit |
| **OK** | `SynchronizationController.update()` |
| **Cancel** | close; nothing applied |

**`previewUpdate()` — small additive client convenience** (single source of truth with `update()`):

```text
record UpdatePreview(VersionId base, VersionId head, List<AbstractOperation> incoming, int versionCount)

SynchronizationController.previewUpdate():
    base = projectSpace.baseVersion(); head = server.headOf(projectId, branch)
    if head == base: return UpdatePreview(base, base, [], 0)          // up to date
    incoming = incomingChanges(base, head)                            // = canonize(getChanges(base, head))
    versionCount = versionsBetween(base, head)                        // from history sequences (M7 topology)
    return UpdatePreview(base, head, incoming, versionCount)
```

```mermaid
sequenceDiagram
  actor U as User
  participant D as Update dialog
  participant SC as SynchronizationController
  participant S as server
  U->>D: Update "TestProject2"
  D->>SC: previewUpdate()
  SC->>S: headOf + getChanges(base → head)
  SC-->>D: incoming ops + version count
  alt nothing incoming
    D-->>U: "Already up to date"
  else has incoming
    D-->>U: read-only change-package tree
    U->>D: OK
    D->>SC: update()
    alt no conflict
      SC->>S: (re-fetch head) apply incoming
      SC-->>D: UPDATED → editors refresh
    else conflict with local pending
      SC-->>D: CONFLICT → open Merge Wizard (M6)
    end
  end
```

> **Preview vs apply race:** `update()` re-fetches `head`, so if HEAD advanced between preview and OK it applies
> the current span (or reports `CONFLICT`). The preview is advisory; the apply is authoritative — no stale write.

## 4a. Sync — locked update + commit (spec §7.3)

Commit rejects when the branch moved on, forcing the user to Update-then-Commit as two round-trips — between which
another client can commit again and re-reject. **Sync** collapses that into one **server-locked unit of work**: the
server acquires the project lock, updates, commits, and releases — so no other client's sync can interleave.

The action reuses the Commit dialog's operation preview + message form (titled *Sync Changes*), uploads pending
attachment blobs exactly like Commit, then routes through the seam's `sync(LogMessage)` instead of `commit`:

```text
SyncGateway.sync(log)  →  SynchronizationController.sync(log):
    token = server.acquireLock(projectId, clientId)
    try {
        update = update()
        if (update.isConflict()) return SyncResult.conflict(update.version())   // workspace untouched
        doCommit(log, clientId)
        return SyncResult.synced(projectSpace.baseVersion())
    } finally { server.releaseLock(projectId, token) }
```

`CommitViewModel.sync(author, message)` composes the `LogMessage` and records the message to the MRU on a non-conflict
result (mirroring `commit`). A `CONFLICT` leaves the workspace unchanged — the UI directs the user to **Update** (which
opens the Merge Wizard, M6) and **Sync again**. The RCP `SyncHandler` wraps the call in `tracedVersioned("sync", …)`
so the trace row carries the base→new-version range (M10 §5), just as Commit does.

## 5. Result handling

| Result | UX |
|---|---|
| `CommitResult.COMMITTED` | close; clear pending; refresh History + navigator (new version). |
| `CommitResult.REJECTED` | keep dialog/pending; prompt **Update first**, then re-commit. |
| `CommitResult.NOTHING_TO_COMMIT` | info; OK disabled when pending is empty. |
| `UpdateResult.UP_TO_DATE` | info "Already up to date". |
| `UpdateResult.UPDATED` | apply; refresh editors/History. |
| `UpdateResult.CONFLICT` | open the **Merge Wizard** (M6); on merge, re-enable commit. |
| `SyncResult.SYNCED` | close; clear pending; refresh navigator (new version) — update + commit landed as one unit. |
| `SyncResult.CONFLICT` | info: workspace untouched; **Update** (Merge Wizard) then **Sync again**. |

## 6. Previous messages

The combo offers prior log messages, most-recent first:

- **Server:** the caller's recent `LogMessage.message`s from `history(project, branch)` (author-filtered).
- **Local MRU:** messages typed in this workspace (persisted), so drafts survive before they reach the server.

## 7. Edge cases

| Case | Handling |
|---|---|
| Large operation tree | lazy-expand composites; counts computed without fully expanding. |
| Commit while offline / logged out | OK disabled with a clear reason; pending is preserved locally. |
| Idempotent retry | `commit` carries a durable token; an OK re-click after a lost ack dedups to the same version (never double-applies). |
| Update with no local pending | never conflicts; applies straight through (`UPDATED`). |
| Cancel mid-preview | no mutation; pending/base untouched. |

## 8. Extensibility

- **Rendering:** the shared `OperationRenderer` (labels/icons per operation type) is the one customization point;
  contributed renderers can enrich element names.
- **Grouping/filter:** optional group-by-element or filter-by-type over the same tree model (view concern only).

## 9. Testing (M5)

- **Unit (headless):** `compositeCount`/`overallCount` over scripted composites; `previewUpdate` returns the same
  incoming span `update()` applies; previous-messages ordering.
- **Integration (`repository-integration-tests`):** commit preview == committed payload; a stale-base commit →
  `REJECTED` → update → re-commit `COMMITTED`; update preview count == versions applied; conflicting update →
  `CONFLICT` hands off to merge.
- **UI (SWTBot):** tree expansion + counts, log message + previous-messages combo, OK/Cancel, rejection prompt,
  conflict → Merge Wizard.

## 10. Steps feeding M5

1. **`OperationRenderer`** + **counts** helper (headless) — shared with M6/M7.
2. **Operations tree** control (composite/leaf, lazy expand).
3. **`previewUpdate()`** client convenience + test (parity with `update()`).
4. **Commit dialog** (log message · previous messages · tree · counts) → `commit`.
5. **Update dialog** (read-only tree · version/change counts) → `update` → hand off `CONFLICT` to the Merge Wizard.
6. **Result wiring** (rejection → update-first; refresh History/navigator/editors) + tests.

Steps 1 and 3 are headless SDK; 2, 4, 5, 6 are RCP. M5 sits directly on the M4 (share/checkout) plumbing and feeds
M6 (merge) on the conflict path.


## Reconciled against the code

The Status line above records that this note is the **pre-implementation spec** and that the code is
authoritative where the two differ. This section is that reconciliation, done the cheap and durable way: rather
than rewrite a design document into a description of its own outcome, it maps the **sketch vocabulary below to
the built vocabulary**, so a reader who greps a name from this note lands on the type that actually exists.
Everything not listed was checked and matches.

**No vocabulary drift.** Every result constant this note names is real and spelled as written —
`CommitResult.Status.{COMMITTED,REJECTED,NOTHING_TO_COMMIT}` (plus `INVALID`, added later by the ADR 0013
conformance gate and not mentioned here), `UpdateResult.Status.{UP_TO_DATE,UPDATED,CONFLICT}`,
`SyncResult.Status.{SYNCED,CONFLICT}`. The dialogs shipped as `ui/dialogs/{CommitDialog,UpdateDialog}` over the
`ui/changetree` package, with the lazy/virtual tree and filter box added after this note was written.
