# Vellum Workbench — Drill-down: Tree-based History Browser (change expansion + version graph)

- **Status:** Design note (options + considerations). The History Browser today is a flat `TableViewer`; this note
  scopes converting it to a **tree** — version rows that expand into their change package, plus an owner-drawn
  **branch-graph column** — matching the reference mockup (Changes / Branches / Commit-message).
- **Parent:** [vellum-rcp-history-browser.md](vellum-rcp-history-browser.md) (M7). That note designs the data,
  markers, lanes, compare, and element-scope; this one is strictly the **flat-table → tree** view-layer change.
- **Grounded in (current code):**
  - View — `com.vellum.workbench.ui/src/com/vellum/workbench/ui/HistoryBrowserView.java` (a flat `TableViewer`).
  - View-model — `repository-clientkit/…/clientkit/history/{HistoryModel,HistoryRow,HistoryEntry,HistoryMarker,VersionDiff,HistoryGateway}.java`.
  - Reusable lazy tree — `com.vellum.workbench.ui/…/changetree/{ChangeTree,ChangeTreeContentProvider,ChangeTreeLabelProvider}.java`.
  - Reference — EMFStore `org.eclipse.emf.emfstore.internal.client.ui.views.historybrowserview`.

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

What is **not** present: the view is a `TableViewer` with `ArrayContentProvider` and five text columns, and there is
**no custom SWT cell-painting anywhere in `repository-rcp`** (no `SWT.PaintItem`/`MeasureItem`/`OwnerDrawLabelProvider`).
So the branch graph is genuinely new ground; the expansion is largely assembly of existing parts.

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

| Option | Technique | Trade-off |
|---|---|---|
| **C1. Owner-draw column** (recommended) | `SWT.MeasureItem` + `SWT.PaintItem` (+ `SWT.EraseItem`) on the Branches `TreeColumn`; draw node circles and parent/merge lines from `HistoryGraphLayout` | Full mockup fidelity (lanes, diagonals, merge lines). The EMFStore approach. New ground here — no helper to borrow; must handle theme colors, row height, scrolling, and blank cells for operation rows |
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
  resolve edge crossings. A production `HistoryGraphLayout` may need lane recycling; decide how far to go.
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

## 8. Reference — the EMFStore approach

EMFStore's `…/views/historybrowserview` is the same shape this note recommends: a `TreeViewer` whose roots are
history entries expanding into the change package's operations (grouped by affected model element), with the version
graph rendered in a **custom-painted column** driven by the version DAG (parent + merge links). The mockup mirrors
it. The Vellum difference is the Option-B split — compute the graph layout as pure kit data and keep the SWT painter
thin — so the graph is unit-testable rather than embedded in paint callbacks.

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
