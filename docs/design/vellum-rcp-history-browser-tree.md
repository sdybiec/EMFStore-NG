# Vellum Workbench — Drill-down: Tree-based History Browser (change expansion + version graph)

- **Status:** **Phases 1–3 prototyped.** The History Browser is a lazy `TreeViewer` whose version rows expand into
  their change package (Phase 1, reusing the commit/update change tree); the **Branches column is the owner-drawn
  version graph** (Phase 2) — lanes, commit dots, parent/merge edges — over a pure, unit-tested `HistoryGraphLayout`
  in the kit; and Phase 3 adds the **polish**: change-row element **names** resolved from the open project's model,
  **pass-through lanes** drawn on expanded change rows in the same lane colours/style as the collapsed graph (so it
  reads as one continuous graph whether collapsed or expanded), a synthetic **Local revision** row (the uncommitted
  pending changes, expandable) atop the graph, and **merge edges drawn dashed**.
  Only **windowed pagination** is deferred (it needs the server-side projection). The live view renders the **full
  version graph** — `HistoryModel`'s all-branches aggregation unions every branch into one newest-first DAG (§5), so
  a real branch shows as a second lane. Implemented in `HistoryBrowserView` + `HistoryTreeContentProvider` +
  `HistoryGraphPainter` + `LocalRevisionRow` (RCP) over `clientkit.history.{HistoryModel, HistoryGraphLayout}` (kit)
  and the reusable `changetree.ChangeNodes` / `ChangeTreeLabelProvider`.
- **Parent:** [vellum-rcp-history-browser.md](vellum-rcp-history-browser.md) (M7). That note designs the data,
  markers, lanes, compare, and element-scope; this one is strictly the **flat-table → tree** view-layer change.
- **Grounded in (the code as it stood when this note was written; §1 describes that starting point):**
  - View — `com.vellum.workbench.ui/src/com/vellum/workbench/ui/HistoryBrowserView.java`, then a flat
    `TableViewer`. **It is now the lazy `TreeViewer`** this note proposes (`SWT.VIRTUAL`, owner-drawn graph
    column), so read the file for the current shape, not this bullet.
  - View-model — `repository-clientkit/…/clientkit/history/{HistoryModel,HistoryRow,HistoryEntry,HistoryMarker,VersionDiff,HistoryGateway}.java`.
  - Reusable lazy tree — `com.vellum.workbench.ui/…/changetree/{ChangeTree,ChangeTreeContentProvider,ChangeTreeLabelProvider}.java`.
  - Reference — EMFStore `org.eclipse.emf.emfstore.internal.client.ui.views.historybrowserview` (inspected; see §8).

![The prototyped tree-based History Browser, collapsed vs expanded. Left: the version graph — a hollow "local" node for the uncommitted Local revision row atop the solid trunk commit dots v0→v3, each with a "trunk" branch label. Right: the same versions expanded into their change packages ("Set name in Library …", element names resolved), with the blue trunk lane running continuously through the change rows via the merged pass-through lanes.](images/history-browser-tree-collapsed-vs-expanded.png)

*Prototype (Phases 1–3): collapsed version graph (left) and versions expanded into their change packages (right), from the `HistoryTreePrototypeTest` SWTBot run under xvfb.*

---

## 1. The reframe: this is mostly a view-layer change

The important finding is that **the model already carries everything a tree needs.** The flat table is a thin
rendering of a richer model.

| Need for a tree | Already present |
|---|---|
| A graph lane per version | `HistoryRow.lane()` — computed in `HistoryModel.refresh()`, **currently unrendered** |
| Parent / merge edges | `HistoryEntry.previous` (parent), `HistoryEntry.mergedFrom` (second parent / merge) |
| HEAD / BASE markers | `HistoryRow.markers()` → `HistoryMarker.{HEAD,BASE}` |
| Branch identity, tags | `HistoryEntry.branch`, `HistoryEntry.tags` |
| A version's own changes (for expansion) | `HistoryModel.compareSingle(id) → VersionDiff.operations()` (lazy, via `changesBetween(previous, id)`) |
| A lazy tree that renders `AbstractOperation`s | `changetree/` — `ChangeTreeContentProvider` (an `ILazyTreeContentProvider`), `ChangeTreeLabelProvider`, the element-aware renderer, the `change_*.svg` icon set, and a filter box — already used by the Commit/Update/Compare dialogs |

What was **not** present when this note was written: the view was a `TableViewer` with `ArrayContentProvider`
and five text columns, and there was **no custom SWT cell-painting anywhere in `repository-rcp`** (no
`SWT.PaintItem`/`MeasureItem`/`OwnerDrawLabelProvider`). So the branch graph was genuinely new ground; the
expansion was largely assembly of existing parts. Both gaps are now closed — `HistoryBrowserView` registers
`SWT.PaintItem`/`SWT.MeasureItem` listeners that delegate to `HistoryGraphPainter`.

## 2. Two orthogonal features

The mockup is really two independent capabilities. Either can ship without the other.

```mermaid
flowchart LR
  subgraph Tree["1 · Vertical expansion (the 'Changes' column)"]
    V["Version row (HistoryRow)"] -->|expand| O["operations (AbstractOperation[])"]
  end
  subgraph Graph["2 · Branch graph (the 'Branches' column)"]
    N["node per version, positioned by lane"] --> E["parent + merge edges between rows"]
  end
```

1. **Expansion** — each version row discloses into its change package (reuse `changetree`).
2. **Branch graph** — a horizontal DAG drawn in its own column, orthogonal to expansion.

## 3. Option axis A — the widget

| Option | What | Trade-off |
|---|---|---|
| A1. Keep `TableViewer`, add a graph column only | Owner-draw the Branches column; no expansion | Cheapest graph, but not the *tree* the mockup asks for |
| **A2. `TreeViewer` + `TreeViewerColumn`s** (recommended) | Roots = `HistoryRow`; children = operations via the existing `changetree` providers; graph in its own column | Matches the mockup; reuses the lazy change-tree wholesale; standard JFace |
| A3. Fully custom `Tree`/`Canvas` | Hand-draw rows, disclosure, graph | Max fidelity, max cost/risk; discards JFace + existing providers |

**A2** is the fit: a small view rewrite that mostly wires together things that already exist.

## 4. Option axis B — where the structure & layout logic lives

The codebase rule (view-models in `repository-clientkit`, TCK-tested; RCP thin) gives a clean split:

- **Expansion children** — no new model. An `ILazyTreeContentProvider` whose *version-row* children are
  `HistoryModel.compareSingle(id).operations()`, then delegate the operation subtree to the existing
  `ChangeTreeContentProvider`/`ChangeTreeLabelProvider`.
- **Graph layout** — add a **pure, headless-tested `HistoryGraphLayout`** in the kit that turns the row list into
  lanes + edge segments + node positions. RCP only *paints* that data. This keeps the hard part testable and off
  the UI thread, consistent with every other view-model here.

```text
// kit, SWT-free, unit-tested against a scripted DAG
record GraphNode(VersionId id, int lane, boolean isHead, boolean isBase, boolean isMerge, boolean isRoot)
record GraphEdge(VersionId childId, VersionId parentId, EdgeKind kind)   // kind ∈ { PARENT, MERGE }
record HistoryGraphLayout(List<GraphNode> nodes, List<GraphEdge> edges, int laneCount)

HistoryGraphLayout layout(List<HistoryRow> rows):
    node per row at row.lane()  (+ HEAD/BASE/merge/root flags from markers/entry)
    for each row r with entry.previous  → PARENT edge r.id → previous
    for each row r with entry.mergedFrom → MERGE  edge r.id → mergedFrom
    laneCount = distinct lanes
// edges reference version ids; the painter maps id → visible row Y (skipping expanded operation rows)
```

## 5. Option axis C — rendering the branch graph (the hard / new part)

![A branch-and-merge version graph rendered by the prototype, collapsed and expanded. Left: an "April" branch (green, lane 1) forks from trunk (blue, lane 0) at v5, commits v6, and merges back into trunk at v7 via a dashed merge edge; v7 is HEAD and v0 is BASE (ringed dots). Right: v5 and v6 expanded into a change row each, with the blue trunk lane running continuously through them via the pass-through lanes.](images/history-browser-tree-branch-merge.png)

*Branch + merge, collapsed vs expanded — driven through the production `HistoryGraphLayout` (kit) and
`HistoryGraphPainter` (RCP) by `HistoryGraphRenderTest`.*

The **live** view now renders the full graph too. `HistoryModel` gained an **all-branches** mode
(`new HistoryModel(gateway, projectId, branch, base, /* allBranches */ true)`, which the History Browser opts into):
instead of one branch's linear ancestry, `refresh()` unions **every** branch's history (`branches()` →
`history(projectId, b)`, deduped by id), orders the union **newest-first** by a stable reverse-topological sort over
the `previous`/`mergedFrom` links (the wire summary carries no timestamp), assigns a lane per branch, and marks every
branch head HEAD. The rows then feed the same `HistoryGraphLayout` as before, so the multi-lane graph appears with no
change to the painter. `VersioningEngine.history(project, branch)` walks only `previous()` (one branch's chain), which
is why aggregating across branches on the client is what surfaces the DAG; a merge parent on another branch is
included as long as that branch still exists.

The live view now shows a real **merge** too. `VersioningEngine.commitMerge(project, branch, mergedFromVersion, cp, log)`
(exposed through `RepositoryService`) is the one production path that mints a version with a second parent — it appends
onto the target branch head with `mergedFrom` set to the merged-in tip, so the resulting version carries the merge edge.
`HistoryBranchGraphLiveTest` seeds `v1 (trunk) → fork feature → v2 (feature) → v3 (trunk) → v4 (merge on trunk,
previous = v3, mergedFrom = v2)`; the aggregated graph is two lanes with a merge, and the painter draws the dashed
diagonal merge edge from the trunk merge commit back to the feature-lane tip.

![The live History Browser showing a real feature branch and merge: the synthetic Local revision row (uncommitted working change) sits atop the graph on a hollow local node; below it v4 (trunk, HEAD) is a merge commit whose dashed green merge edge runs back to v2 (feature, HEAD, green second lane); the feature lane forks from v1 on trunk, above v0 (BASE) — the two-lane branch-and-merge graph rendered by the actual view over HistoryModel's all-branches aggregation against the server.](images/history-browser-branch-live.png)

*The live History Browser over an actual `feature` branch merged back into trunk on the server, with the uncommitted Local revision row atop the branch graph — `HistoryBranchGraphLiveTest`.*

The same live branch-and-merge, collapsed and then expanded, confirms the graph holds together when versions are
disclosed: expanding each version discloses its change package (the `Set name in …` rows), and the trunk lane plus the
dashed feature-merge edge run **continuously** through those indented change rows via the pass-through lanes — the same
behaviour the off-screen render harness shows, now proven in the running view. `HistoryBranchGraphLiveTest` captures
both states from the live tree and they are composed side by side below.

![The live History Browser branch-and-merge graph, collapsed vs expanded. Both are topped by the Local revision row (uncommitted changes) on a hollow local node. Left: v4 (trunk, HEAD merge) with the dashed green merge edge to v2 (feature, HEAD) forking from v1 on trunk, above v0 (BASE). Right: every row expanded into its change package — including the Local revision row's pending edit — with the trunk lane and the feature-merge edge running continuously through the disclosed change rows via the pass-through lanes.](images/history-browser-branch-live-collapsed-vs-expanded.png)

*Collapsed vs expanded, both captured from the live History Browser over the server-side branch-and-merge — `HistoryBranchGraphLiveTest`.*

| Option | Technique | Trade-off |
|---|---|---|
| **C1. Owner-draw column** (recommended) | A `SWT.PaintItem` listener on the tree (+ `SWT.MeasureItem`/`SWT.EraseItem` as needed), gated to the Branches column; draw node circles and parent/merge lines from `HistoryGraphLayout` | Full mockup fidelity (lanes, diagonals, merge lines). Exactly the EMFStore approach (§8) — its `BranchGraphLabelProvider` is a stub and a `PaintItem` listener does the drawing. New ground here — no helper to borrow; must handle theme colors, row height, scrolling, and pass-through lanes for operation rows |
| C2. Glyph / label approximation | Branch chips + box-drawing glyphs (`│ ├ ╲`) via a plain label provider; no true diagonals | No owner-draw; cheap; but an approximation, not the graph |
| C3. Per-row images / SVG | Pre-render each cell to an image | Rejected — doesn't scale, hard to theme |

Recommend **C1**, but with the layout as pure kit data (Option-B split) so the painter stays dumb and testable.

## 6. Option axis D — tree-expansion semantics

What a version row expands into:

| Option | Shape under a version | Notes |
|---|---|---|
| **D1. version → operations** (recommended) | the version's `AbstractOperation`s, each with its own subtree (affected element + `subOperations()`) | Exactly what `ChangeTreeContentProvider` already produces; reuse verbatim |
| D2. version → affected element → operations | group ops by element first | Richer, but a second grouping layer the change-tree doesn't do today |
| D3. version → nothing (leaf) | no expansion; graph only | Drops half the mockup |

Fetch is **lazy on expand** (`compareSingle(id)` only when the triangle opens), matching the existing
`SWT.VIRTUAL` change tree — never load every version's change package up front (the history call ships only the
`operations` *count*, not the ops).

The synthetic **Local-revision** row (top of the mockup) is not a `HistoryEntry`; it comes from the project's
pending operations and expands into the pending change set (the same list the Commit dialog shows).

## 7. Considerations that will bite

- **Selection contract must stay `HistoryRow`.** The enablement `com.vellum.workbench.historyVersionSelected`
  tests `instanceof HistoryRow`, and `compare(List<HistoryRow>)` / the `compareVersions`, `tagVersion`, `removeTag`,
  `clearElementScope` context-menu commands assume `HistoryRow` selections. Operation child-nodes are a *different*
  type, so every handler and enablement must guard against a child selection (or the compare/tag commands break).
- **Graph column vs. tree indentation.** Disclosure arrows live only in column 0 (Changes); the graph is a separate
  column drawn independently. **Operation child rows have no graph node** — decide blank cell vs. a pass-through
  vertical continuation line. The painter must map *only version rows* to lanes and resolve each edge's endpoint by
  **version id → current visible row Y**, because expansion changes the visible row set (row index ≠ version index).
- **The `lane` model is deliberately simple.** `HistoryModel` assigns one lane per branch in first-seen order —
  perfect for the mockup's `local`/`trunk`/`April`, but it won't recycle lanes for many short-lived branches or
  resolve edge crossings. A production `HistoryGraphLayout` may need lane recycling; the reference uses the full
  JGit/EGit commit-graph lane algorithm (§8), so decide how far to go.
- **Lazy loading & performance.** Expanding N versions = N `changesBetween` calls — cache per version id, and reuse
  the change tree's `SWT.VIRTUAL` laziness. Owner-draw fires per visible row on every repaint; keep `PaintItem`
  cheap (precomputed layout, no per-paint allocation).
- **Scale / pagination.** `HistoryGateway.history(project, branch)` returns the whole branch in one call (no
  pagination) and successor ids are not shipped (descendants are reconstructed client-side from
  `previous`/`mergedFrom`). Fine now; a windowed/CQRS read-model is the flagged scale path
  ([history-audit-projection.md](history-audit-projection.md)) behind the same view.
- **Testing the graph needs a richer fake.** `InMemoryHistoryGateway` is linear-only (single branch, no
  `mergedFrom`), so it can't exercise multi-lane/merge rendering. Extend it (and `HistoryGatewayContract`) to seed
  branches + merges — which is *why* the layout should be pure data: unit-test lane/edge assignment directly.
- **Theming & accessibility.** Owner-draw must pull SWT system/theme colors (the UI is theme-aware) — no hardcoded
  RGB. A drawn graph is invisible to screen readers, so keep branch / marker / tag information in a real textual
  column (or the row's accessible name) so it isn't lost.
- **Registration is Eclipse 3.x** (`org.eclipse.ui.views`, id `com.vellum.workbench.ui.historyBrowser`; no
  `.e4xmi`). A `TreeViewer` swap needs no manifest change beyond keeping the same view id and context-menu URI.

## 8. Reference — the EMFStore approach (inspected)

EMFStore's `…/views/historybrowserview` is the same shape this note recommends, and confirms each option choice.
The concrete facts:

- **Widget & selection.** `HistoryBrowserView` hosts a `TreeViewer` (a `TreeViewerWithModelElementSelectionProvider`
  subclass that **overrides `getSelection()` to map tree selection to model elements**) — directly validating the
  selection-contract concern in §7.
- **Columns.** Four `TreeViewerColumn`s: **Changes (250)**, **Branches (150)**, **CommitMessage (250)**, and an extra
  **Author & Date (250)**. Input is `setInput(List<HistoryInfo>)`.
- **Expansion via a shared SCM tree.** The content provider is `SCMContentProvider` — the **same** provider the
  commit/SCM views use — which expands a `HistoryInfo` into its change package's operations. This is exactly the
  Vellum move of reusing `changetree` between the Commit dialog and the History Browser (§1, §6). Change/commit/author
  columns are ordinary `CellLabelProvider`s (`HistorySCMLabelProvider`/`ESBrowserLabelProvider`,
  `LogMessageColumnLabelProvider`, `CommitInfoColumnLabelProvider`), several delegating to an
  `AdapterFactoryLabelProvider` — the analogue of Vellum's element-aware renderer + `change_*.svg` icons.
- **Graph is owner-drawn, not a label provider.** `BranchGraphLabelProvider` is a deliberate **stub**; the graph is
  painted by a **`SWT.PaintItem` listener** on the tree (`viewer.getTree().addListener(SWT.PaintItem, …)`), gated to
  the Branches column, delegating to an EGit-derived `SWTPlotRenderer.paint(event, commit)`. This is Option **C1**
  exactly.
- **Child (operation) rows draw pass-through lanes.** The paint handler walks up `getParentItem()` to find the
  enclosing `HistoryInfo`; for a non-commit child row it renders the **passing lanes in gray** (continuation lines),
  no node — the concrete resolution of the "operation rows have no graph node" question in §7.
- **Lane algorithm is JGit/EGit's.** The `graph/` subpackage (`PlotCommit`, `PlotLane`, `PlotCommitProvider`,
  `AbstractPlotRenderer`, `SWTPlotRenderer`) carries Shawn Pearce's (JGit) copyright, adapted for EMFStore — the real
  commit-graph lane assignment with lane reuse and crossing handling, **not** one-lane-per-branch. `PlotCommitProvider`
  builds the `IPlotCommit`/`PlotLane` layout; `AbstractPlotRenderer` holds the drawing primitives; `SWTPlotRenderer`
  is the SWT binding — the same "layout model vs. thin painter" split this note's Option **B** recommends.
- **Pagination is real.** A `PaginationManager` (~470 lines) pages history rather than loading a whole branch —
  validating the scale concern in §7 (Vellum's `HistoryGateway.history` is unpaged today).

**The Vellum difference** is only the Option-B *placement*: compute the lane/edge layout as **pure, headless-tested
kit data** (`HistoryGraphLayout`, §4) rather than inside the EGit `PlotCommitProvider`/paint callbacks, so the graph
is unit-testable without SWT. Vellum's current per-branch `lane` is a placeholder for that layout; matching
EMFStore's fidelity means adapting a JGit-style lane algorithm (its own independent implementation — note the EGit
plot code carries JGit's EDL/BSD provenance, so port the *approach*, not the source).

## 9. Recommended phasing

```mermaid
flowchart LR
  P1["Phase 1 · Tree + expansion (no drawing)"] --> P2["Phase 2 · Owner-drawn graph column"] --> P3["Phase 3 · Scale & polish"]
```

1. **Tree + expansion, no drawing.** Swap `TableViewer` → `TreeViewer`; version rows expand into operations by
   reusing the `changetree` providers fed by `compareSingle(id)`; show branch / markers / tags as text (columns
   Changes, Branches = chips, Commit-message). Preserve the `HistoryRow` selection contract and guard handlers
   against operation-node selections. Highest value, lowest risk; de-risks the selection/handler work.
2. **Owner-drawn graph column.** Add the pure `HistoryGraphLayout` in the kit (lanes + parent/merge segments,
   unit-tested against a scripted DAG via a branch-capable fake); RCP paints it via `PaintItem`/`MeasureItem`. The
   only genuinely new, higher-risk piece.
3. **Scale & polish.** Change-set caching, merge-edge rendering, the Local-revision pseudo-row and its pending-ops
   expansion, and windowed history if/when the projection lands.

## 10. Testing

- **Kit (headless):** `HistoryGraphLayout` over a scripted DAG — lane assignment, parent/merge edges, HEAD/BASE/root
  flags; a branch+merge fixture in an extended `InMemoryHistoryGateway`, pinned by `HistoryGatewayContract`.
- **RCP (SWTBot):** expand a version → its operations appear (reuses change-tree assertions); the graph column
  renders for a branch+merge history; selecting an operation child does **not** enable Compare/Tag; Local-revision
  row appears/clears around a commit.

## 11. Related

- [vellum-rcp-history-browser.md](vellum-rcp-history-browser.md) — the M7 History Browser (data, markers, lanes,
  compare, element scope, read-only open-version) this note extends.
- [vellum-rcp-commit-update-dialogs.md](vellum-rcp-commit-update-dialogs.md) — the change tree / element-aware
  renderer this note reuses for version expansion.
- [history-audit-projection.md](history-audit-projection.md) — the scale path behind the same view.
