# History and diffing

*For anyone building a history view, a compare, or a "what would this update do?" preview.*

The central fact, and the one that decides everything downstream:

> **A diff here is not computed. It is read.**

Vellum stores operations, not successive snapshots, so the difference between two versions already exists — it is
the operations between them. Asking "what changed?" is a fetch, not an analysis.

The Workbench's history browser has two drill-downs of its own
([the view](vellum-rcp-history-browser.md), [the tree variant](vellum-rcp-history-browser-tree.md)). This is the
UI-free layer they and every other client share.

---

## 1. What a diff is, and what it therefore costs

Comparing two versions returns **the operations spanning them**, rendered with the same renderer and the same
counts the commit and update trees use. So a compare view is not a separate feature with its own semantics — it
is the same tree you already know, over a different span.

That has consequences a snapshot-diffing system does not get:

| | Because operations are stored |
|---|---|
| Cost | A compare is a read of a span, not a structural comparison of two graphs |
| Fidelity | Intent survives — a move is a move, not a delete plus an add that happen to look like one |
| Attribution | Every operation already names its target, so "what changed on this element?" needs no matching heuristic |
| Symmetry | The diff of a span and the operations that produced it are the same objects |

**The interesting design work in this area is therefore not diffing.** It is presentation, navigation, and the
cases where operations are *not* available.

## 2. The exception that proves it: snapshot diffing

There is one differ in the tree, for JSON-LD, and its existence is a precise statement of when this approach is
needed: a file was edited **outside** any client, so no operations were recorded, and the only inputs are a
before and an after.

Its properties are worth knowing because they are the properties of snapshot diffing generally:

- **Sound, because matched by identity.** Nodes are matched by their `@id`, not by position — so a reordered or
  reformatted file produces no spurious churn, and a real edit is attributed to the right node. This is exactly
  why identity-bearing JSON is accepted for snapshot diffing and anonymous JSON is not.
- **Coarser, by design.** A changed many-valued feature comes out as remove-all-then-add-all rather than a
  minimal edit script, and a node whose type changed is replaced. The result is *correct* — applying it to the
  before-state reproduces the after-document exactly — just not minimal. Canonicalisation compacts it afterwards.
- **A standing caveat.** Anonymous nodes match across snapshots only while their labels are stable; a re-import
  that renumbers them cannot be matched. That is inherent, not a defect in the differ.

> Recorded operations are a *higher-fidelity* input than any pair of snapshots, and this differ exists precisely
> for the case where nobody had them. Reach for it when the edit happened outside your client — never as an
> alternative to recording.

## 3. Preview is the same computation as apply

"What would this update do?" is answered by computing **exactly what the apply computes** — the canonicalised
span from the local base to head — and simply not touching the workspace.

That sharing is the whole point. A preview implemented separately would be a second implementation of the update
path, and the failure mode of a second implementation is that it is right until it quietly is not.

Two honest limits are stated rather than hidden:

- If head advances between the preview and the apply, **the apply integrates the current span**, not the
  previewed one — or reports a conflict. A preview is a prediction about a moving server.
- A caller who needs that ruled out wants the sync lock, not a preview.

## 4. One call, because two were a staleness bug waiting

An update used to be two round trips — read the head, then fetch the span to it — and not because it wanted two
answers. The span fetch takes an explicit target because its *other* callers are history views, which genuinely
compare two named versions.

Collapsing the update's case into a single call removes the staleness window between the two reads for every
implementation that reads head once. The documentation is careful about what that does *not* buy:

> It does not make the answer a snapshot of a frozen server. Head may advance the instant after it is read.

**A single call narrows a window; it does not close one.** Saying so in the same breath is what keeps the next
reader from assuming the stronger property.

## 5. The history view, as a headless model

A history model lists a branch's versions, marks the branch HEAD and the local BASE, assigns a graph lane per
branch, and compares any two versions — all without a UI toolkit.

The graph layout is the part worth singling out, because of where it deliberately does *not* live:

> The geometry is a **pure reduction** of the displayed rows into per-row shapes, which the painter renders
> verbatim — rather than being computed inside the paint callbacks, the way the EGit-derived renderer it
> descends from does.

Each version sits in its branch's lane. A row carries its dot — with HEAD, BASE, root and merge flags — plus the
line segments crossing that row's cell, decomposed from the parent and merge edges so that **every row draws
independently**: an edge leaves its child's dot, runs as a full vertical through the intervening rows in the
parent's lane, and arrives at the parent's dot.

Two properties fall out of that decomposition, and both are the reason for it:

1. **It is unit-testable without a display.** Version-graph geometry is exactly the kind of code that is hard to
   get right and impossible to check from a screenshot.
2. **It works in either direction.** The same decomposition holds whether the newest version is displayed first
   or last — parent above the child or below it — because no row needs to know what its neighbours drew.

## 6. Two levels of detail, deliberately

The developer-facing inspector shows the operations behind a commit or update at **two** levels: the semantic
rendering (the same one every other view uses) and the **raw wire JSON** a commit actually sends.

Both are read-only over surfaces that already exist, with no server change. The second level matters more than it
looks: when a semantic rendering and the bytes disagree, the disagreement is the bug — and without the raw level
there is nothing to compare the rendering against.

## 7. Exporting history so it can be read elsewhere

An export is **self-contained**: the bundle carries the project's metamodel alongside its history, and on import
the bundled metamodel is registered *before* the history reaches the server.

The division of labour is the design:

- The **server stays metamodel-agnostic** — it exports and imports history and forms no opinion about schemas.
- The **wrapping and registration happen entirely client-side**, in one headless place that owns the session, the
  bundle format and the registry.
- A caller owns only the file dialog, which is why the whole flow is exercised without one.

A history that cannot be read on a machine that lacks its schema is not portable, whatever the file format says.

## 8. For an adopter

1. **Do not write a diff algorithm.** Fetch the span; the operations are the answer.
2. **Use the same renderer for compare, commit and update trees** — they are the same objects, and a separate
   renderer will drift.
3. **Implement preview by not applying**, never by re-deriving.
4. **Treat a preview as a prediction.** If the answer must still be true when you act on it, take the lock.
5. **Keep graph geometry out of paint callbacks.** It is the most testable part of a history view and the least
   testable place to put it.
6. **Reach for snapshot diffing only when nobody recorded operations** — and expect coarser, still-correct
   output when you do.
