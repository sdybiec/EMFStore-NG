# Vellum Workbench — Drill-down: History Browser (M7)

- **Status:** History Browser view + graph markers/lanes done; **Compare / diff** (§7) wired — the History Browser
  context menu's *Compare* renders the attribute-level change log for one selected version (vs its parent) or two
  (the range, ordered older→newer by the kit), over `HistoryModel.compareSingle`/`compareRange` and the shared
  `OperationRenderer`. **Element-scoped history** (§8) wired — the Model Explorer's *Show Element History* filters the
  browser to the versions that touched the selected node's element, over `HistoryModel.rowsInvolving` and the new SDK
  primitive `AbstractOperation.involvedModelElements()`; *Show All Versions* clears the filter. **Read-only
  open-version** (§9) wired — the History Browser's *Open Version (Read-Only)* materializes the selected version via
  `checkoutVersion` and shows it in the reflective editor with no change recorder. **M7 complete.**
- **Parent:** [vellum-rcp-application.md](vellum-rcp-application.md) (§7.6, M7)
- **See also:** [vellum-rcp-history-browser-tree.md](vellum-rcp-history-browser-tree.md) — options & considerations
  for turning the current flat table into a **tree** (change-package expansion + an owner-drawn version-graph column).
- **Grounded in:** `version/{Version,VersionId,Branch}.java`, `change/{ChangePackage,LogMessage}.java`,
  `transport/VersionSummary.java`, `client/…/RepositoryHttpClient.{history,branches,getChanges,checkoutVersion,
  headOf}`, `server/SecuredRepositoryService.{getHistory,getBranches}`,
  `client/workspace/ConflictSurface.describe`; scaling path in
  [history-audit-projection.md](history-audit-projection.md).

Reproduces the reference History Browser: **Changes / Branches / Commit-message** columns, a *Local revision*
row, `HEAD`/`BASE` markers, branch lanes (`trunk`, `April`, …), and version-to-version compare.

---

## 1. Where it sits

The **History Browser** view is bound to a *project + branch* (default) or a *selected element*. All its data comes
from the client SDK; only the graph topology needs a small additive wire field (§4).

```mermaid
flowchart TD
  V["History Browser view"] --> R{scope}
  R -->|project + branch| H["client.history(project, branch) → VersionSummary[]"]
  R -->|selected element| F["filter by ModelElementId (§8)"]
  V --> B["client.branches(project) → String[]"]
  V --> HD["client.headOf(project, branch) → HEAD ids"]
  V --> PS["ProjectSpace: base version (BASE) + pending (Local revision)"]
  V -->|compare A,B| D["client.getChanges(A, B) → AbstractOperation[]"]
  V -->|open version| CO["client.checkoutVersion(project, id) → read-only Project"]
  D --> RND["shared OperationRenderer.describe(op) → 'Set name … from A to B'"]
```

## 2. SDK surface (all existing except the two flagged additions)

| Need | Source |
|---|---|
| history rows | `history(project, branch) → List<VersionSummary>` |
| version row payload | `VersionSummary(id, branch, author, message, operations, hasSnapshot)` |
| branches (lanes) | `branches(project) → List<String>` |
| per-branch HEAD | `headOf(project, branch) → VersionId` |
| BASE / Local revision | `ProjectSpace` base version + pending operations (client state) |
| compare / change log | `getChanges(from, to) → List<AbstractOperation>` |
| open a version | `checkoutVersion(project, id) → Project` (read-only); `hasSnapshot` = fast path |
| accounting (user/time/msg) | `LogMessage(author, timestamp, message)` inside each version's change package |
| **graph topology** *(add)* | `VersionSummary` + `sequence, previous, mergedFrom` — §4 |
| **tags** *(optional add)* | not modelled today — §10 |

## 3. Version model (server-side `Version` is a full DAG)

```mermaid
classDiagram
  class Version {
    +id: VersionId
    +branch: String
    +sequence: int
    +previous: VersionId      %% parent
    +mergedFrom: VersionId     %% merge parent (nullable)
    +next: VersionId[*]        %% children
    +changePackage: ChangePackage
    +snapshot: Snapshot?
  }
  class ChangePackage { +operations: AbstractOperation[*]; +logMessage: LogMessage }
  class LogMessage { +author; +timestamp; +message }
  Version --> ChangePackage
  ChangePackage --> LogMessage
  Version --> Version : previous / mergedFrom / next
```

The server holds the full DAG; the wire `VersionSummary` is a **flattened row** that (today) drops
`sequence`/`previous`/`mergedFrom` — enough for a list, **not** for a graph.

## 4. Required extension — topology on `VersionSummary`

The reference view draws lanes and parent/merge **edges**; that needs each row's sequence and parents. The server
already has them on `Version`; expose them (additive, backward-compatible — old clients ignore the extra fields).

```text
record VersionSummary(                              // + last three fields (NEW)
    VersionId id, String branch, String author, String message,
    int operations, boolean hasSnapshot,
    int sequence, VersionId previous, VersionId mergedFrom)

// server history() already has full Version objects → populate the new fields when rendering the summary.
// client history() parses them → the graph builder has parent + merge edges + ordering.
```

No new endpoint, no new store — only three fields on an existing wire record.

## 5. Row model & markers

**Built as `clientkit.history.HistoryRow`:**

```java
public record HistoryRow(HistoryEntry entry, Set<HistoryMarker> markers, int lane) { }
// HistoryMarker = { HEAD, BASE }
```

The sketch below is the *pre-implementation* row model and differs in shape. It carried each marker as its own
field (`isBase`, `heads`, `isActiveHead`, `local`) and the lane as a `String`; the built form collapses the
marker flags into one `Set<HistoryMarker>` and makes the lane an `int` column index. That is the more useful
factoring — a renderer iterates markers rather than testing four booleans, and a new marker is an enum constant
rather than a new field on every row — but the sketch is kept because the marker *semantics* below (what BASE
means, what the synthetic Local-revision row is) are still exactly what the code implements. The synthetic
local row is `LocalRevisionRow` in the RCP tier.

The original sketch — three of these are computed client-side from `ProjectSpace`/`headOf`:

```text
record HistoryRowVM:   // SKETCHED, NOT BUILT — see HistoryRow above
    summary: VersionSummary            // null for the synthetic Local-revision row
    lane:    String                    // branch → column position
    isBase:  bool                      // summary.id == ProjectSpace.baseVersion   → "BASE" / "*"
    heads:   Set<String>               // branch names whose head == this id (via headOf) → "HEAD: <branch>"
    isActiveHead: bool                 // == HEAD of the branch the working copy is on → "HEAD"
    local:   bool                      // synthetic top row when ProjectSpace.hasUncommittedChanges()

// prototype markers, reproduced:
//   "[HEAD,HEAD: trunk] Version 7"  → isActiveHead && heads={trunk}
//   "[HEAD: April,BASE] *Version 6" → heads={April} && isBase   (* = working-copy base)
//   "Local revision"                → local (pending ops on top of BASE — not a server version)
```

| Prototype column | Source |
|---|---|
| **Changes** (icon + expand) | `summary.operations` count; expand → `getChanges(previous, id)` rendered rows |
| **Branches** (lane tags) | `summary.branch` + any branch whose head is this id; `local` lane for the pending row |
| **Commit Message** | `LogMessage.message` (author + timestamp in columns/tooltip) |

## 6. Rendering the graph

Lane assignment + edges from the topology fields:

```text
buildGraph(rows):
    order rows by (sequence desc)                      // newest on top, as in the prototype
    assign each branch a stable lane (column); Local revision gets its own "local" lane
    for each row r:
        draw node in r's lane
        if r.previous: edge r → previous (same/adjacent lane)          // parent link
        if r.mergedFrom: edge r → mergedFrom (cross-lane, "merge")     // merge link
    decorate nodes with HEAD/BASE/local markers (§5)
```

Illustrative graph for the prototype (trunk = main lane; a branch `April` merges back):

```mermaid
gitGraph
  commit id: "v0 Initial"
  commit id: "v1"
  commit id: "v2"
  commit id: "v3"
  commit id: "v4"
  commit id: "v5 Fixed Orders Mar"
  branch April
  commit id: "v6 Fixed Orders Apr"
  checkout main
  merge April id: "v7 Added Invoice"
```

> `trunk` = the default branch (`Branch.DEFAULT`). `local` (the uncommitted *Local revision*) is a client-only lane
> above `BASE`, not a gitGraph commit.

## 7. Compare / diff (attribute-level change log)

Select one version (its own change) or two (range) → `getChanges` → the shared renderer.

```mermaid
sequenceDiagram
  actor U as User
  participant H as History Browser
  participant C as client
  participant S as server
  U->>H: select Version 5 and Version 7 → Compare
  H->>C: getChanges(v5, v7)
  C->>S: GET /projects/{id}/changes?from=v5&to=v7
  S-->>H: AbstractOperation[]
  H->>H: OperationRenderer.describe(op) per op
  H-->>U: fine-grained change log<br/>(Set name … from A to B, …) + author/time/message
```

- Single-version changes = `getChanges(summary.previous, summary.id)`.
- **Shared renderer:** extract `ConflictSurface.describe(op, project)` into a client `OperationRenderer` reused by
  the commit dialog, merge wizard, and this compare — one semantic rendering everywhere.

## 8. Element-scoped history ("history of a selected entity")

The brief wants per-element history too. No first-class API today, so two tiers:

- **Now (sample app) — implemented:** client-side filter — `HistoryModel.rowsInvolving(element)` walks the branch
  timeline, fetches each version's own change set (`getChanges(previous, id)`), and keeps those that **involve** the
  selected `ModelElementId`. Involvement is the new SDK primitive `AbstractOperation.involvedModelElements()` — an
  operation's primary element (`modelElementId()`) plus, for reference ops, the referenced elements (the link's other
  end), unioned recursively over sub-operations. Correct, O(history) fetches. Driven from the Model Explorer
  (*Show Element History*); *Show All Versions* clears the scope, and is **enabled only while a scope is set** —
  an `enabledWhen` over `com.vellum.workbench.historyElementScoped` (a `HistoryScopeTester` on the active part),
  proved in the running workbench by `HistoryScopeEnablementLiveTest`. It was offered unconditionally for a long
  time, with `HistoryBrowserView.isElementScoped()` claiming in its javadoc to gate it while nothing called it; the
  [audit ledger](design-note-audit-ledger.md#residency) records how that surfaced and what falsifying the fix found.
- **Scale:** the CQRS read-model in [history-audit-projection.md](history-audit-projection.md) answers "every
  commit that touched element E" without decoding blobs — the efficient backend behind the same view (flagged as
  the projection's first consumer).

## 9. Open a historical version (read-only) — implemented

The History Browser's *Open Version (Read-Only)* (`OpenVersionHandler`, emf bundle) → `checkoutVersion(project, id)`
→ a read-only `Project`, fetched off the display thread, opened in **the editor a live open of the model would
use** (`ModelEditorOpener.openHistorical`), so history looks the way editing does:
- **a generated editor**, when a live open would choose one that can record. The snapshot is handed to it under the
  version's `vellum:` URI (`HistoricalModels`; the factory refuses such a URI with nothing handed over, rather than
  fetch on the display thread), with no recorder. It is marked read-only in the editor's editing domain, which EMF's
  `Set`/`Add`/`Remove`/`Move`/`Replace` commands and property sheet honour, and watched for a change made past the
  domain. The tab reads *model @ version (read-only)*. An editor with no EMF editing domain holding the snapshot is
  closed, and the reflective editor opens instead;
- **otherwise the reflective editor's read-only mode**, as before (`ReflectiveModelEditorInput` carrying a `version`;
  `ReflectiveModelEditor.initHistorical` maps the snapshot with **no editing domain and no change recorder**).

Either way nothing it shows flows back to the workspace or server. Until 2026-11-27 every version opened in the
reflective editor, because the generated editor could load only the live, recorded model. The project id is the browser's bound project; the
metamodel URI is prompted (prefilled from the M2 registry), and a historical version opens **beside** the live editor
(the input's `version` makes it value-distinct). `hasSnapshot` picks the materialized-snapshot fast path server-side;
otherwise the server folds the log. Streaming (`checkoutVersionStream`) stays available for very large versions.

## 10. Branches & tags

- **Branches — supported.** Lanes come from `branches()`; *Checkout Branch* uses `checkoutVersion`/branch;
  *Create branch* = commit onto a new branch name (a branch head is just `Branch{name, head}`). No extension.
- **Tags — optional extension.** Not modelled today. A tag is a named, immutable pointer to a `VersionId`
  (unlike a branch head, which moves). Minimal addition (flagged, like the ACL/topology extensions): a server
  `tags(project) → Map<name,VersionId>` + `tag(project, name, versionId)`, rendered as a non-moving label in the
  Branches column. Deferred; branches cover the prototype's lanes.

## 11. Refresh & liveness

- The view refreshes on **commit / update / merge / checkout** for its project (workspace events).
- The **Local revision** row reflects the `ProjectSpace` pending set live as the user edits — it appears when
  there are uncommitted changes and disappears after a successful commit.

## 12. Extensibility

- **Columns/decorations:** contributed label/column providers (author avatars, tag badges, CI status).
- **Backend:** swap the timeline source for the projected read-model (§8) behind the same view — the browser
  binds to `VersionSummary[]`, not to how it was produced.

## 13. Edge cases

| Case | Handling |
|---|---|
| Local project (never shared) | history shows only the Local-revision row; server columns empty. |
| Detached / merge parents | `mergedFrom` draws the cross-lane merge edge; missing parent (v0) has none. |
| Large history | page/lazy-load rows (`history` returns summaries; changes fetched on expand only). |
| Compare across branches | `getChanges(a, b)` where a, b are on different lanes — allowed; renderer is topology-agnostic. |
| Element history, element deleted | include the delete op; stop the timeline at creation. |

## 14. Testing (M7)

- **Wire:** `VersionSummary` round-trips the three new topology fields (server render ↔ client parse).
- **Unit:** graph builder (lane assignment, parent/merge edges, HEAD/BASE/local markers) over a scripted DAG;
  element-scope filter over change packages.
- **Integration (`repository-integration-tests`):** commit a line of versions + a branch + a merge → assert
  history rows, lanes, markers, and that `getChanges(a,b)` renders the expected attribute-level log.
- **UI (SWTBot):** columns, expand-to-changes, Compare, Checkout version (read-only editor), Local-revision
  appears/clears around a commit.

## 15. Steps feeding M7

1. **Topology extension** — add `sequence/previous/mergedFrom` to `VersionSummary` (server render + client parse)
   **+ wire test**. Pure SDK, green in isolation.
2. **`OperationRenderer`** — extract the shared op→text renderer (client) used by commit/merge/history.
3. **Graph builder** (headless) — rows → lanes/edges/markers; unit-tested over a scripted DAG.
4. **History Browser view** — columns, graph lanes, expand-to-changes, Compare, Checkout-version.
5. **Element scope + refresh** — element filter; workspace-event refresh; Local-revision row.
6. *(optional)* **Tags** — the small server surface (§10) + Branches-column badge.

Steps 1–3 are pure server/SDK/headless (land before any UI); 4–6 are RCP.
