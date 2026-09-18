# Design note — Diagram editing over the Tier B view protocol

**Status:** **not built — a design, and deliberately a small one.** Tier B's view protocol
(`editsession/{ViewCommand,ViewSnapshot}`, `editsession.server/EditViewProtocol`) is built and proven, and it
edits a *tree*: nine semantic gestures, a whole-model render per dispatch, every command routed into the
session's recorder. This note is what a **canvas** would additionally need, and the argument that most of it is
one decision plus an extension to an existing vocabulary rather than a second protocol. · **Scope:** the view
protocol and its conflict semantics; not rendering, not a palette, not a layout algorithm. · **Related:**
[tier-b-buildout.md](tier-b-buildout.md), [tier-bc-client.md](tier-bc-client.md),
[customizing-conflict-detection.md](customizing-conflict-detection.md),
[reserved-structure-metamodel.md](reserved-structure-metamodel.md),
[realtime-pubsub-notifications.md](realtime-pubsub-notifications.md); spec §3.2, §8.5. **Grounded in**
`editsession/{ViewCommand,ViewSnapshot,SessionEvent}.java`,
`editsession/server/{EditViewProtocol,EditSession,EditSessionHost}.java`,
`transport/http/server/EditViewHttpServer.java`,
`conflict/{ReservationConflictDetector,ReservationContributors}.java`,
`server/SoftConflictService.java`, `server/SecuredRepositoryService.java`.

---

> **One decision drives the note: where notation lives.** Everything else — chattiness, conflict semantics,
> what a crash loses — is downstream of it, and the codebase has not made it yet.

## What is already there, stated exactly

The protocol edits semantics, and nothing in the tree models a diagram. Worth pinning, because the word
*layout* appears throughout [reserved-structure-metamodel.md](reserved-structure-metamodel.md) and means
**resource partitioning** — which `.xmi` a model element is written into — not geometry. There is no position,
no size, no bendpoint, no notation model. The slate is clean, which is why the first decision is a free choice
and also why it is worth making on purpose.

What the protocol does have, and what a canvas can use unchanged:

| Built | Why a canvas wants it |
| --- | --- |
| `beginGroup` / `endGroup` | a compound gesture (create + place) needs one bracket, and this is it |
| `SessionEvent.REMOTE_ADVANCED` | a peer moved the branch head — the collaborative canvas's refresh trigger |
| the presence channel | an *ephemeral, READ-scoped* channel already documented in `SecuredRepositoryService`, with its own `presence_updates` table, and a user may hold it **and** a version-event SSE at once |
| `EditSessionHost` multiplex | one session per client, isolated, capped, drain-aware — unchanged by a canvas |

## 1. Where notation lives

Three positions, and the trade is the same one GMF and Sirius make:

- **In the Vellum model.** Geometry as ordinary elements and attributes. Versioned, merged, branched and
  audited for free. Paid for in every drag becoming recorded operations in the pending list, and every layout
  difference becoming a merge candidate.
- **Outside it.** A per-view or per-user store. Drags cost nothing and history stays semantic. Layout then does
  not branch, does not merge, is not in history, and two people cannot share an arrangement through a commit.
- **Split**, notation versioned *separately* from semantics, referencing semantic ids.

**The recommendation is the split, and the reason is specific to this codebase rather than to diagrams.**
`ReservationConflictDetector` grades a same-feature edit by two actors as a conflict. That is right for a title
and wrong for an `x`: two people nudging one node should be last-writer-wins, not a merge prompt. A separate
notation partition can carry its own `FeatureConflictPolicy` — see
[customizing-conflict-detection.md](customizing-conflict-detection.md) — without weakening the semantic rules,
and the contributor seam (`ReservationContributors`) is already the place that choice is expressed.

Putting notation in the main model forces one of two bad outcomes: the semantic policy loosens to accommodate
coordinates, or the canvas reports conflicts nobody can act on.

## 2. Ephemeral state must never reach the recorder

Selection, hover, marquee, in-flight drag position, armed tool. Per-view, per-user, and worthless a second
later.

**Today there is no channel that does not record.** Every `ViewCommand` ends in `applyTo(SessionEditor)`, which
routes into the session's recorder; a drag expressed in the existing vocabulary would land sixty operations a
second in the pending list and commit them. So a canvas needs a second path that is explicitly *not* an edit —
and the shape to copy is the presence channel, which already exists for exactly this reason and is already
scoped READ.

The rule worth writing into the protocol rather than into a comment: **a command either records or is
ephemeral, and which one is a property of the command type, not of the caller.**

## 3. Whole-model render has to go

`EditViewProtocol.dispatch` re-renders the entire model and returns it, on every call. That is a deliberate and
good property for a tree — the view can hold no stale model if it is handed the whole authoritative one each
time — and it does not survive a drag.

Two options, and they are not equivalent:

- **Delta render** — changed elements only, against a render version the view echoes back. Keeps
  request/response.
- **Viewport render** — what is on screen. Cheaper for a large diagram, and it makes the render *lossy*, so the
  "the view holds no model" invariant weakens to "the view holds no model it did not just receive".

Either pushes the protocol toward GLSP's asynchronous `UpdateModel` and away from the request/response shape it
has now. That is a real cost: the current shape is why `EditViewHttpTransportTest` can assert a round trip at
all.

## 4. The gestures a canvas adds

Place, move, resize · bendpoint add/move/delete and edge routing · reconnect source/target · z-order · drop
into container.

**Two of these are not what they look like.**

*Drop into container* is a notation move **and** a semantic reparent. It is the same `reparent` operation whose
move-vs-move grading and cycle detection this repository has spent real effort on, and a canvas makes it a
**common** gesture rather than a rare one. Two users dragging into each other's containers compose a containment
cycle, and — settled deliberately, see the ledger entry of 2026-09-17 — that is a **soft conflict the server
reports after the fact**, not something the merge prevents. *A canvas must render that state.* It cannot assume
it is impossible, because the system's own answer is that it is possible and advisory.

*Create from palette* is two facts — a semantic create and a notation placement — and they must land atomically
or a crash leaves an element with no shape. `beginGroup`/`endGroup` is the bracket; the note is that the bracket
must span both partitions if notation is split, which is the one place the split costs something real.

## 5. Delete needs two verbs

"Remove from diagram" and "delete from model" look identical in a UI and are different operations. The current
`delete` means only the second. This is small and is listed because getting it wrong is silent: a user removing
a shape and finding the element gone from every other view has no way to tell which verb fired.

## What this note does not decide

- **Rendering, palette, routing algorithms.** A view concern; out of scope by the same line Tier B draws.
- **Whether notation is one partition or one per diagram.** That is a fragmentation question and belongs with
  `tessera`, not here.
- **Undo across the split.** If notation and semantics are separate partitions with separate histories, what a
  single Ctrl-Z means is genuinely unresolved, and it is the strongest argument the *other* way — for putting
  notation in the model and paying the conflict cost.

## The smallest honest first step

Notation in a separate partition with its own conflict policy; a non-recording ephemeral channel modelled on
presence; delta render; and semantic-plus-notation creation bracketed by the existing group commands. That is an
extension to `ViewCommand` and one new channel — not a new protocol, and not a second model.

Everything above is a design. Nothing in it is built, and the tier it extends is itself
[deferred rather than shipped](tier-b-buildout.md) — it forgoes offline by construction and introduces
stateful, memory-bound sessions into an otherwise stateless server. A diagram surface makes both of those
costs larger, not smaller.
