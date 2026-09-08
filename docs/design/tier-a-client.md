# Design note — Building a Tier A client

**Status:** reference — the **Client Core SDK** and a **Tier A CLI frontend** are built, and the RCP UI has
since been built **in this repo** as the Vellum Workbench (`repository-rcp`, the `com.vellum.workbench.*`
bundles); see [vellum-rcp-application.md](vellum-rcp-application.md) and the milestone drill-downs. · **Scope:** what the offline, EMF-native client tier requires,
and the handful of choices that configure each new one — the client-side counterpart to the server/admin
notes. · **Related:** spec §3.1–3.2 (component responsibilities, client tiers), §5 (change recording), §7.4
(offline / crash-durable pending), §9 (operation-based merge), §16 (extension points). **Grounded in**
`client/{ChangeRecorder,ApiChangeRecorder,ProjectSpace,DurablePendingLog,SynchronizationController,
ConflictDetection}.java`, `clientkit/emf/{NotificationChangeRecorder,CommandStackChangeRecorder,
TransactionalChangeRecorder,NotificationTranslator,EmfModelMapper,EmfElementIds}.java`,
`emf/StructuredEmfRepository.java`, `merge/{Merger,HeadlessMergePolicy,AbortOnHardConflictPolicy,
PreferLocalPolicy,PreferIncomingPolicy,InteractiveMergePolicy,MergeAuditLog}.java`,
`cli/Cli.java`, `transport/http/client/RepositoryHttpClient.java`,
`transport/hessian/client/{HessianRpcClient,HybridRepositoryClient}.java`.

---

> **Tier A is defined by one requirement** — an EMF runtime on the client — **and one payoff:** true offline
> capability. Everything else follows.

## The gate — the EMF runtime is the whole cost

Because the model lives and is mutated *locally*, the client can capture edits as operations, hold a pending
list, and merge with no server round-trip. Browsers and non-JVM clients can't — no local EMF, no local change
capture — which is exactly why they fall to Tier B/C behind the REST/JSON gateway (§3.2). So the first decision
is a **gate, not a dial**: accepting a JVM + EMF client footprint is the price of Tier A. If you can't pay it,
you're building a different tier.

## The one structural choice — the SDK *is* the build-out

Every hard problem lives in the reusable, headless, Eclipse-free **Client Core SDK**. RCP, CLI, other JVM IDEs,
and CI bots are thin drivers over it — the core-vs-frontend split (§3.2). Building out a Tier A client is
building (or reusing) the SDK, then wiring a frontend to it.

```
  CLIENT · JVM + EMF runtime · offline-capable
  ┌──────────────────────────────────────────────┐
  │  [ RCP UI ] [ CLI ] [ JVM IDE ] [ bot / CI ]  │   frontends (thin)
  │                     │                          │
  │                     ▼                          │              ┆ offline
  │  ┌────────────────────────────────────────┐   │              ┆ boundary
  │  │  Client Core SDK · headless            │   │              ┆
  │  │  Change Tracker  ProjectSpace  Sync    │   │   commit ·   ┆   ┌────────────┐
  │  │  Merger          Server Access ────────┼───┼── update ───┼──▶│ Server /   │
  │  │  operations · pending list · base ver  │   │   checkout   ┆   │ fleet      │
  │  │  durable across crash / restart (§7.4) │   │              ┆   └────────────┘
  │  └────────────────────────────────────────┘   │              ┆ connectivity
  └──────────────────────────────────────────────┘              ┆ required
```

*The reusable asset is the SDK; frontends differ only in how edits arrive and how conflicts resolve.*

## The SDK feature checklist — six responsibilities, and the forks inside them

These are responsibilities, not a sequence — each is labeled by the type that carries it. Where the codebase
already picked an answer, it's noted.

### Change tracking — `ChangeRecorder` (SPI)

The biggest fork, because it's where the EMF runtime binds in. There's no single right backend, so it's an SPI:

- **API / explicit** (`ApiChangeRecorder`, the metamodel-agnostic default) — edits go through an editing API
  that mutates *and* records in one step. Deterministic, EMF-free, ideal for CLI/bots and headless tests. Not
  transparent — the caller must route edits through the API.
- **Notification** (`NotificationChangeRecorder`) — an `EContentAdapter` turns EMF notifications into
  operations. Transparent (catches every mutation) — what an editor wants. The translation is the subtle part:
  SET vs UNSET vs default value, multi-reference move ordering, cascading containment deletes.
- **Command-stack** (`CommandStackChangeRecorder`) — groups edits per editing-domain command, so composite
  boundaries and undo/redo grouping come for free. It pulls in the editing domain, so it must stay separable to
  keep the SDK Eclipse-free.

  It does **not** only catch command-routed edits, and the earlier wording here said so. It wraps the notification
  recorder, so every mutation is still recorded; commands decide only where the boundary falls. An edit made
  outside any command is flushed as its own unlabelled entry when the next command starts — which is what the
  stack's start signal buys, and what a plain `CommandStackListener` cannot do, since it hears only that something
  finished and would sweep the stray edit into that command's composite.

  It also requires a `VellumCommandStack` in its constructor rather than any `CommandStack`. A plain
  `BasicCommandStack` cannot say when a command begins, cannot suppress a nested command's boundary, and reports a
  failed command exactly as it reports a flushed stack; none of those is detectable at runtime, so the degradation
  could not be bounded and is refused instead. The requirement is on *editors that have a command stack* — see
  [choosing-a-change-recorder.md](choosing-a-change-recorder.md), which is also where the JSON-LD recorders sit,
  since they are not `ChangeRecorder`s.

  **Undo is a pop, not a compensating transaction.** An undo removes the pending entry its command recorded
  (`ProjectSpace.dropLastRecorded`, which refuses if that entry is not on top) rather than appending the inverse
  operations the undo fires. Two consequences follow, and both are contract:

  - **Undo and redo are top-of-stack only, and the stack is discarded when it stops describing the log.** An applied
    span — `update`, `resolve`, `revert` — calls `CommandStack.flush()` when the recorder resumes, so the workbench's
    Undo action greys out rather than offering to unwind an edit whose base has moved. That would be a merge dressed
    as an undo.
  - **A refused pop is two situations, not one.** If the entry is *gone* from the log it was almost certainly
    committed — the ordinary edit-commit-undo cycle — so the undo compensates with the inverse and redo stays
    available. If the entry is *still there but buried*, a non-command edit landed on top and the stack has stopped
    describing the log; the undo compensates, and what happens to the entries underneath is
    `CommandStackChangeRecorder.undoAfterDivergence`. `DISCARD_HISTORY` (the default) drops them rather than offer a
    pop that cannot land; `KEEP_COMPENSATING` keeps them, demoted so they are never popped again — the demotion is
    the safety, since after a divergence an entry's operation can be *value-equal* to a compensation recorded for a
    different command, and an unguarded pop would remove that one instead. Collapsing the two refusals breaks the
    common case to defend against the rare one; a third refusal, the ledger disagreeing with the stack about which
    command is being undone, discards under both settings.

  This replaced compensating transactions plus canonization. The old path leaned on `reverse()` equality holding for
  every operation shape — the assumption that fails for a rebased index-bearing operation — and, in the SWT editor,
  called `canonizePending()` on every undo, which rewrites the *durable* log in place. `doCommit` refuses to do that
  precisely because it opens a window where a crash loses uncommitted offline work.
- **Transactional** (`TransactionalChangeRecorder`) — records the **net** change of a committed EMF Transaction
  as one composite: however many fine-grained edits a transaction fires, they become one pending append → one
  durable write. The batch is translated at the boundary against the transaction's committed state, so an
  element created within it is captured with its final state and the redundant intra-transaction edits to it are
  dropped (a value set five times, a child added then removed, costs only what survives). The natural boundary
  for high-volume or programmatic editing; opt-in `coalescing()` additionally merges repeated edits to
  *pre-existing* elements. Pure over EMF core — the transaction binding is a four-line post-commit
  `ResourceSetListener` the caller registers, so `org.eclipse.emf.transaction` stays out of the SDK.

The four share one `NotificationTranslator` (SET/UNSET, multi-reference ordering, cascading containment deletes);
they differ only in *where the composite boundary falls* and *how much intra-boundary churn collapses*.

![The four ChangeRecorder backends side by side — ApiChangeRecorder (explicit, EMF-free), NotificationChangeRecorder (default), CommandStackChangeRecorder, and TransactionalChangeRecorder — each an observe→boundary chain converging on the ProjectSpace pending list, with the shared NotificationTranslator feeding the three notification-based backends.](../diagrams/change-recording-backends-comparison.svg)

*The four backends over the SPI (spec §5.4): each observes edits its own way and draws the composite boundary at a
different point, all converging on the ProjectSpace pending list; the three notification-based backends share one
`NotificationTranslator`, while the API recorder needs no observer. [Rendered
diagram ↗](../diagrams/change-recording-backends-comparison.svg).*

*Consideration:* where the composite boundary falls — per notification, per command, or per transaction. The
command stack and transaction give it; the others need an explicit `beginComposite()` / `endComposite()` bracket.
Serious clients wire more than one backend — hence the SPI.

### The EMF binding boundary — `EmfModelMapper`

Keep the core EMF-agnostic — operate on the SDK's `Project` / `ModelElement` abstraction with a thin adapter
(`EmfModelMapper`, `StructuredEmfRepository`) mapping EClass/EObject to it. That keeps the operation algebra,
merge, and canonization unit-testable without EMF, and keeps "Eclipse-free" reachable. The cost is a mapping
layer and one hard invariant: **stable element identity across the offline boundary** (`EmfElementIds` —
intrinsic `xmi:id` vs synthetic). Operating on raw `EObject`s throughout saves the mapping but couples the whole
SDK to EMF and forfeits headless testing.

### The offline workspace — `ProjectSpace` · `DurablePendingLog`

Offline is the defining property, so this is non-negotiable, not a fork: the pending-operation list and base
version must **survive a client crash or restart** (§7.4). An append-only, length-prefixed, crash-consistent
sidecar does it.

> **REQUIRED** — an in-memory-only pending list is not a Tier A workspace.

*Considerations:* append-then-fsync ordering, torn-record recovery, and recovery *normalization* — empty pending
must drop any stale commit token.

### Sync — commit / update / sync — `SynchronizationController`

The considerations here are Tier-A-specific precisely because these clients retry over flaky and offline links:

- **Idempotent commit** — a durable, client-generated token so a retry after a lost response returns the
  *already-committed* version, not a duplicate.
- **Conflict grain** — coarse (cheap, more false conflicts) vs fine-grained per-feature; a pluggable
  `ConflictDetection` (`AlwaysConflictDetection` / `FineGrainedConflictDetection`).
- **Canonize first** — reduce the pending sequence before sending so a churny offline session doesn't ship
  redundant operations.

### Merge & rerecording — `Merger` · `HeadlessMergePolicy`

The interactive decision UI is a *frontend* concern, so the SDK must be drivable with no UI — a
`HeadlessMergePolicy` SPI: abort-on-hard-conflict (safest for bots), prefer-local, prefer-incoming, or a
supplied resolver; `InteractiveMergePolicy` for RCP. The *rerecording* half is where operation-based versioning
earns its keep — local pending ops are re-expressed against the new base rather than re-diffed from state. For
automation, keep a durable, integrity-checked merge audit (`MergeAuditLog`) of what the policy decided.

### Server access — the transport stub

A transport-pluggable client stub (`RepositoryHttpClient` HTTP/JSON, `HessianRpcClient`,
`HybridRepositoryClient` streaming) behind a seam. Tier A considerations: retry + idempotency for the flaky
link, streaming checkout for large models, and a session that survives reconnecting to a *different* fleet node.

## The chooser — configuring a new Tier A client

Given the SDK, a new client is two decisions: which change-recorder backend fits how its edits arrive, and which
merge policy fits its autonomy. Offline is always yes — that's what Tier A means.

| Client | Change recorder | Edits arrive via | Merge policy | Offline |
|--------|-----------------|------------------|--------------|---------|
| **RCP editor** *(reference)* | `Notification` (+ command-stack grouping) | command stack | `Interactive` (decision UI) | yes |
| **CLI** *(scriptable)* | `ApiChangeRecorder` (explicit, EMF-free) | editing API | `Headless` — abort-on-hard-conflict | yes |
| **Other JVM IDE** | `Notification` / command-stack | command stack | `Interactive` | yes |
| **CI · bot · migration runner** | `ApiChangeRecorder` (generate-and-commit) | editing API | `Headless` — prefer-local / -incoming / resolver | yes |
| **High-volume / transactional editor** | `Transactional` (net change, `coalescing()` optional) | EMF Transaction commit | `Interactive` or `Headless` | yes |

## Bottom line

You don't rebuild the features — you **reuse the SDK and configure two things**: the recorder backend and the
merge policy. The genuinely hard, once-only engineering — faithful operation capture, durable pending,
idempotent sync, operation-based merge and rerecording — lives in the SDK. The recurring choices for each new
Tier A client are small by design. That's the whole point of the core-vs-frontend split.
