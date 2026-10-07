# ADR 0006 — Offline-first runtime architecture for the Vellum Workbench

- **Status:** **Accepted — implemented.** All six roadmap phases below have shipped; the roadmap is kept as the
  record of the order they were built in, not as remaining work. The speculative-shadow *transport* (Phase 5,
  §10.6) — for a long time the one thing genuinely open — is now built end to end: a WebSocket at
  `/speculation/{id}` behind its own flag, with the shadow keyed per peer and a numbered stream whose gaps drop the
  preview rather than fabricate one. **The display is built too**, in the form a tree/form editor can give it: not a
  rendered foreign model state, but who is editing, what they are changing, and — the part only speculation can
  say — whether their in-flight change *collides* with yours, before they commit. The remaining gap is narrower than
  it was and is named at the end of Phase 5: painting a peer's edit as model state, and remote text carets, both of
  which need an editor this workbench does not have.
- **Date:** 2026-08-13
- **Deciders:** Vellum maintainers
- **Related:** [ADR 0004](0004-offline-client-kit.md) (the offline client-kit these seams live in),
  [vellum-offline-client.md](../design/vellum-offline-client.md) (the offline store/sync/merge spec this realizes),
  [realtime-pubsub-notifications.md](../design/realtime-pubsub-notifications.md) (the version-event SSE push),
  [vellum-rcp-index.md](../design/vellum-rcp-index.md) (the RCP view-models and gateways)

---

## Context

A run of workbench defects were fixed one at a time, each a facet of the same underlying theme:

- a Commit after an idle period failed `no such session` (server session expired) →
  transparent transport re-authentication (`RepositoryHttpClient.withAutoReauthentication`);
- the same expiry broke streaming checkout, blob download, and the realtime SSE subscription →
  recovery extended to every read plus a self-reconnecting SSE stream;
- reopening the Model Repositories view after idling threw `not logged in` →
  the view-model stopped gating on a local session lease that the transport already re-establishes;
- Commit/Update/Sync were offered on a never-shared `LOCAL` project → gated on `isOnServer()`.

Each fix was correct, but they were **reactive**: symptoms of connectivity and session lifecycle surfacing as
unrelated bugs. The workbench is, in effect, becoming an offline-first client — **without an architecture that says
so**. This ADR makes that architecture explicit.

**This is not a greenfield.** Most of the hard machinery already exists (see the map below), and a detailed spec —
[vellum-offline-client.md](../design/vellum-offline-client.md) — already describes the managed store, offline
edit/sync, the one-inbox merge, and a later realtime phase. What is missing is not primitives but **coordination**:
a runtime that models connectivity and session as first-class state, drives the existing pieces from that state, and
presents it coherently. The gaps the survey found are specific:

1. **No connectivity monitor / online–offline state.** Failure handling is per-call and reactive
   (`TransportException`, SSE backoff); nothing detects reachability or drives a mode transition. `ReadinessProbe`
   exists but is used only to poll a *just-launched local* server to readiness, then never again.
2. **No unified client session state.** Login state is split across `UserSession` (a TTL lease that is effectively
   never consulted at runtime), `ServerConnection`, `RepositoryHttpClient.sessionId` (the authoritative token), and
   the RCP `WorkbenchSession` (null vs non-null). There is no single `DISCONNECTED / ONLINE / REAUTHENTICATING /
   OFFLINE` object for the UI to read.
3. **No offline project status.** `ProjectState` is `LOCAL / SHARED / CHECKED_OUT` (provenance only). "Dirty",
   "syncing", "conflicted", and "offline" are computed ad hoc or implicit.
4. **No background push / outbox drain.** Background sync only *pulls* (`AutoUpdater` over SSE; `RealtimeSynchronizer`
   poll, which the RCP does not even wire). Queued commits are never auto-flushed when connectivity returns — Commit
   is always user-driven and blocking.
5. **No last-write-wins auto-resolver.** The merge policy set is rich (interactive, keep-mine, keep-theirs,
   keep-all, abort) but the shipped default is abort-and-surface; there is no non-interactive LWW mode.

## Decision

Adopt an explicit **offline-first runtime** in the RCP client-kit, built on one principle and five coordinated
components. The principle:

> **Local is the source of truth; the network is an enhancement.** Every edit is applied and durably recorded
> locally with no server round-trip on the write path; synchronization is a background reconciliation, never a
> precondition for working. The UI is driven by explicit *connectivity* and *sync* state, so a lost or expired
> connection degrades a badge — never an operation, and never an unhandled exception.

```mermaid
flowchart TB
  subgraph ui[RCP UI]
    editor[Reflective editor] ; repos[Model Repositories] ; statusbar[Connectivity + sync badges]
  end
  subgraph runtime[Offline-first runtime — clientkit]
    conn[ConnectivityMonitor<br/>ONLINE / OFFLINE / CHECKING]
    sess[ClientSession<br/>state machine]
    sync[SyncEngine<br/>pull + outbox push]
    status[ProjectSyncStatus<br/>SYNCED/DIRTY/SYNCING/CONFLICTED/OFFLINE]
  end
  subgraph existing[Existing primitives — already built]
    space[ProjectSpace + DurablePendingLog<br/>+ write-ahead CommitToken]
    ctrl[SynchronizationController<br/>commit/update/sync]
    merge[Merger + HeadlessMergePolicy set<br/>+ MergeAuditLog]
    push[AutoUpdater + SseCommitNotifier]
    poll[RealtimeSynchronizer]
    http[RepositoryHttpClient<br/>auto-reauth]
  end
  editor --> space ; repos --> status
  conn --> sess --> sync --> ctrl --> space
  conn --> status ; sync --> push ; sync --> poll ; sync --> merge
  sess --> http ; conn -.probes.-> http
  runtime --> statusbar
```

### 1. ConnectivityMonitor (new) — the missing keystone

A single, workspace-wide reachability signal with an explicit state machine, replacing today's scattered per-call
reaction. It is *passive-first* (learns from the outcome of real calls) and *actively confirms* only when in doubt.

```mermaid
stateDiagram-v2
  [*] --> Online
  Online --> Offline: call fails (TransportException) / SSE drop past backoff
  Offline --> Checking: heartbeat tick or user "Reconnect"
  Checking --> Online: GET /readyz 2xx
  Checking --> Offline: probe fails
  Online --> Online: any 2xx (confirms reachable)
```

- **Inputs:** every gateway/transport call reports success/failure to the monitor (a thin `CallOutcome` sink), and a
  low-frequency heartbeat probes `GET /readyz` (reusing `ReadinessProbe`) only while `OFFLINE` or `CHECKING` — never
  a busy poll while healthy.
- **Output:** a `Connectivity` value (`ONLINE`/`OFFLINE`/`CHECKING`) plus a change event. The status bar shows it;
  the `SyncEngine` subscribes to it (reconnect → drain); handlers read it instead of guessing from `session == null`.
- Distinguishes **"not connected"** (no server chosen) from **"connected but unreachable"** (offline) — a
  distinction the workbench cannot currently make.

### 2. ClientSession — one session state machine

Collapse the three disconnected notions of "logged in" into a single object that the UI and handlers read, with the
transport re-auth folded in as an internal transition (not a separate concern the UI must know about).

```mermaid
stateDiagram-v2
  [*] --> Disconnected
  Disconnected --> Authenticating: connect(creds)
  Authenticating --> Online: login ok
  Authenticating --> Disconnected: bad credentials
  Online --> Reauthenticating: 401 (server session expired)
  Reauthenticating --> Online: re-login ok  (transparent)
  Reauthenticating --> Expired: re-login refused (revoked)
  Online --> Offline: ConnectivityMonitor → OFFLINE
  Offline --> Online: ConnectivityMonitor → ONLINE
  Online --> Disconnected: logout
  Expired --> Authenticating: user re-enters credentials
```

- `Reauthenticating → Online` is exactly what `RepositoryHttpClient.withAutoReauthentication` already does; the state
  machine just *names* it so the UI can show a transient "reconnecting" rather than a failure. The local
  `UserSession` TTL becomes advisory (a display hint), never a gate — the fix already applied to
  `ModelRepositoriesModel` generalized.
- One consumer surface (`WorkbenchSession` grows from a nullable holder into a state publisher); enablement
  expressions and handlers key off the state, not ad-hoc null checks.

### 3. ProjectSyncStatus (new, derived) — offline as first-class status

Keep `ProjectState` (`LOCAL`/`SHARED`/`CHECKED_OUT`) as **provenance**; add an orthogonal, *derived*
`ProjectSyncStatus` for **liveness**, computed from pending state + connectivity + last sync result:

`SYNCED` · `DIRTY` (pending, not yet pushed) · `SYNCING` · `CONFLICTED` · `OFFLINE` (dirty while unreachable).

It is a projection, not new stored state — `DIRTY` = `space.hasPendingOperations()`, `OFFLINE` = `DIRTY ∧ monitor
OFFLINE`, `CONFLICTED` = last update returned `CONFLICT`. The Model Explorer / Repositories rows render it as a
badge. This is the code encoding of the `Dirty`/`Conflicted` lifecycle the offline spec (§7.1) draws but the enum
never captured.

### 4. SyncEngine — unify pull, and add the outbox push

One component owns background synchronization, subsuming today's two half-wired mechanisms and adding the missing
half:

- **Pull (exists):** `AutoUpdater` over `SseCommitNotifier` remains the primary push-pull. Wire
  `RealtimeSynchronizer` as the **fallback safety-poll** when SSE is unavailable or the server has notifications
  disabled (the opt-in from the live-events work) — the offline spec's "L1 event-driven pull" with a poll backstop.
- **Push / outbox (new):** the durable pending log *is already* the outbox. When the `ConnectivityMonitor`
  transitions `OFFLINE → ONLINE` (or a project leaves `CONFLICTED` after a merge), the engine attempts
  `SynchronizationController.commit`/`sync` for projects the user has marked for auto-push, reusing the **write-ahead
  `CommitToken`** so a retried commit is de-duplicated exactly-once. Commit stays user-initiated by default; the
  engine only *drains what the user already committed-intent* — it never invents commits. All pushes run through the
  existing `UpdateGuard` and never merge silently.

### 5. Optimistic UI + conflict policy — formalize what's implicit

- **Optimistic editing already holds:** `ApiChangeRecorder`/`NotificationChangeRecorder` apply the edit to
  `project()` *then* record, so the editor reflects changes with no server round-trip and is never "dirty" in the
  Eclipse sense. We formalize the convention — *edit → local apply → durable record → badge DIRTY → background
  reconcile* — and add the status badges (component 3). We explicitly **do not** adopt optimistic *commit* (showing a
  commit as done before the server confirms); versioned history must reflect the server, and the idempotent-retry
  path already makes a lost ack safe.
- **Conflict policy becomes a per-project choice**, surfacing the policy set that already exists: *Ask* (interactive
  Merge Wizard, the default), *Keep mine* (`PreferLocalPolicy`), *Keep theirs* (`PreferIncomingPolicy`). Add a
  **Last-write-wins** option as a thin policy over the existing `Merger` seam. Note honestly: a *true clock-based*
  LWW needs per-operation authorship/timestamp metadata the operations do not yet carry, so v1 LWW is
  **side-preference LWW** ("local wins" / "remote wins"), with clock-based LWW deferred until operations gain that
  metadata. Every auto-resolve is recorded in the existing `MergeAuditLog`, so a silent resolution is never
  unaccountable.

### Map: existing primitive → role in this architecture

| Concern | Reuses (already built) | New coordination |
|---|---|---|
| Local durable state | `ProjectSpace`, `DurablePendingLog`, `WorkspaceStore` snapshot+replay | — |
| Crash-safe commit | write-ahead `CommitToken`, `SynchronizationController` ordering | outbox drain trigger |
| Session recovery | `RepositoryHttpClient.withAutoReauthentication` | `ClientSession` state machine |
| Reachability | `ReadinessProbe` (`/readyz`) | **`ConnectivityMonitor`** |
| Background pull | `AutoUpdater` + `SseCommitNotifier`; `RealtimeSynchronizer` | `SyncEngine` unifies + poll fallback |
| Background push | pending log = outbox; `CommitToken` dedup | **`SyncEngine` outbox drain** |
| Conflict resolution | `Merger`, `HeadlessMergePolicy` set, `MergeSession`, `MergeAuditLog` | per-project policy incl. LWW |
| Status in UI | `ProjectState`, `ProjectNode.hasUncommittedChanges()` | **`ProjectSyncStatus`** badges |

## Options considered

1. **Keep patching reactively (status quo).** Rejected: the last five fixes show the cost — each connectivity/session
   edge case resurfaces as a new unhandled failure, and there is no place to put "what happens when the server comes
   back." Low immediate cost, unbounded long-tail cost and a confusing UX (raw stack traces on idle).
2. **Adopt a third-party offline-sync framework.** Rejected: the domain is already solved in-house at the seam level
   (durable log, idempotent commit, CRDT-free operation replay, a full merge engine with audit). A generic framework
   would not understand Vellum's versioned-operation model and would duplicate `ProjectSpace`. ADR 0004 deliberately
   built a presentation- and transport-agnostic kit for exactly this.
3. **This ADR: a coordinating runtime over the existing seams.** Chosen: adds only the missing coordinators
   (`ConnectivityMonitor`, `ClientSession`, `SyncEngine`, `ProjectSyncStatus`) — each SWT-free, headless-testable,
   and small — and drives the substantial machinery already present. It turns the emergent offline client into an
   intentional one without rewriting what works, and it realizes the existing `vellum-offline-client.md` spec at the
   RCP runtime layer rather than leaving it as prose.

## Consequences

**Positive**

- Connectivity and session become **observable state**, so idle/offline transitions degrade a badge instead of
  throwing — the class of bug behind the last five fixes stops recurring by construction.
- A clear home for "server came back" logic (the outbox drain), closing the one functional gap (no auto-push).
- The offline story becomes demonstrable and testable end-to-end (go offline → edit → badge OFFLINE → reconnect →
  auto-drain → SYNCED), extending the multi-user/merge demos.
- Each component is an SWT-free seam with fakes, matching the kit's verifiable-first discipline (ADR 0004); the RCP
  bundles stay thin.

**Negative / risks**

- New always-on background behavior (heartbeat, outbox) must be conservative: probe only when not-healthy, never
  auto-push without the user having committed intent, always route through `UpdateGuard`. Mis-tuning risks
  surprising network activity or a silent push — mitigated by defaults (manual push stays default) and the audit log.
- `ProjectSyncStatus` as a derived projection must be recomputed on the right events (pending change, connectivity
  change, sync result) or it goes stale — it must subscribe, not poll.
- True clock-based LWW is **out of scope** until operations carry authorship/timestamp metadata; shipping
  side-preference LWW first is an honest partial.

## Roadmap (incremental, each phase testable on its own)

- **Phase 0 — done.** Transparent transport re-auth (calls, streams, SSE reconnect); `ModelRepositoriesModel` no
  longer gates on the local lease; server-action gating on `isOnServer()`. (The reactive fixes, retroactively the
  foundation.)
- **Phase 1 — done.** `ConnectivityMonitor` + `ClientSession`: the two state machines, a status-bar indicator, handlers and
  enablement keyed off state. Highest leverage: it names what the Phase-0 fixes did and prevents the next idle bug.
- **Phase 2 — done.** `ProjectSyncStatus` badges: derived status projection + Model Explorer/Repositories decorations.
- **Phase 3 — done.** `SyncEngine` unifies `AutoUpdater` + `RealtimeSynchronizer` (poll fallback); add the outbox drain on
  reconnect with idempotent retry.
- **Phase 4 — done.** Conflict policy selection (`ConflictPolicy`, `ConflictPolicyStore`, `PolicyMerge`,
  and the workbench's `ConflictPolicyService`): per-project *Ask / Keep-mine / Keep-theirs / LWW (side-preference)* over
  the existing `Merger`, recorded in `MergeAuditLog`; wire into the auto-drain and `AutoUpdater` paths.
- **Phase 5 — realtime §10 seams.** The four §10 stubs, made real in `clientkit.realtime` and tested:
  - **Admission (§10.4) — done and wired.** `UpdateAdmission` gates *whether* an auto-triggered update applies now.
    `DeferWhileDirtyGuard` holds a peer's commit back while the local project has uncommitted edits and re-attempts
    it on the next commit/revert (`AutoUpdater.retryDeferred`); `IdleOnlyGuard` waits for a typing lull. The workbench
    exposes *Apply incoming updates: Immediately / When my edits are committed* (default immediate), so a peer's
    change never lands mid-edit.
  - **Presence (§10.5) — done, transport included.** `PresenceRegistry` is the client-side ephemeral awareness
    model (per-project, TTL-expiring, observable), and the out-of-band WebSocket this entry called future has
    since shipped end to end: the `PresenceTransport`/`PresenceChannel` seam and its `WebSocketPresenceTransport`
    (with client heartbeat), a READ-gated Jetty `PresenceEndpoint` over `PresenceHub`/`PresenceWire`, cross-node
    fan-out through `PresenceRelay`, and the workbench's `PresenceService` "also here" decoration — plus
    per-element granularity and character-level cursors on the same channel. READ revocation drops the socket.
  - **Speculative shadow (§10.6) — done, transport included.** `SpeculativeShadow` is the discardable
    preview-overlay lifecycle (speculate → reconcile-on-commit → drop-on-abandon), and the channel this entry
    called open has since shipped: `SpeculationFrame`/`SpeculationCodec`, the `SpeculationTransport`/
    `SpeculationChannel` seam with its `WebSocketSpeculationTransport` binding, `SpeculationRegistry` holding one
    shadow per peer, and on the server `SpeculationWire`/`SpeculationHub` behind a READ-gated Jetty
    `SpeculationEndpoint` at `/speculation/{id}`, wired by the launcher on `vellum.speculation.enabled`.

    The decision this entry named — *"the blocker is no longer no bidirectional transport but the decision to
    stream uncommitted ops over it"* — was settled by **not** streaming them over the presence socket. An
    uncommitted operation is model content, so this is the one push channel in the server that breaks "push
    pointers, never payloads"; sharing presence's socket would have made enabling presence enable uncommitted-
    content fan-out with no way to refuse the second and keep the first. So: a separate endpoint, a separate flag
    off by default, the payload relayed uninterpreted (the server validates syntax, never semantics), and
    **node-local always** — relaying it would mean writing uncommitted content into the fleet's shared table,
    which breaks §10.6's *never persisted* and *no trace on abandon* in the one place a trace is permanent.

    The design consequence worth carrying elsewhere: this is the first channel here whose frames are
    **increments rather than snapshots**, so losing one does not leave a stale preview but a *fabricated* one — a
    complete, plausible rendering of an edit that never happened. Hence numbered frames, a receiver that drops the
    shadow on a gap, a reconnect that resets both directions instead of resuming, and a server that announces its
    own refusals. *Best-effort has to mean fail-closed once a channel carries increments.*

    **The display — done, and the premise of the old entry was wrong.** This entry used to say the display needed
    "an editor with somewhere to render a foreign in-progress change", and that the tree/form editors had nowhere.
    That was reasoning from the Google-Docs picture of the feature. A tree editor cannot paint a peer's model state,
    but it can perfectly well say **who** is editing, **what** they are changing, and **whether it collides** — and
    the third of those is the one thing speculation can tell a user that presence cannot, so the most valuable part
    of the display was the part the premise had ruled out.

    `SpeculativeView` is §10.6's rebase: it merges the peer's speculation (incoming) over the local pending edits
    (local) on a `Project.copy()`, under `AbortOnHardConflictPolicy` — and **the abort is the finding, not the
    failure**. On the update path an abort means "stop, a human must resolve this"; here nothing is being applied, so
    it means "this peer's edit is going to collide with yours". A resolving policy would have produced a clean-looking
    preview of a decision nobody made, hiding exactly what the user needs. The view also yields the rows to decorate
    (an operation's whole footprint, so a reference's far end is decorated too) and a present-progressive summary
    through the same `OperationRenderer` the commit/update/merge/history trees use.

    `SpeculationManager` is the orchestration, and it **publishes as well as receives** — which is what makes a
    display possible rather than a viewer with nothing to view. Turning the pending list into an increment stream is
    the subtle part: the list is not append-only (a commit empties it, an undo shortens it, `canonizePending`
    rewrites it in place at the same length), so the rule is a **prefix check**, not a length check. A length check
    would miss the canonize case entirely and leave every peer previewing operations that no longer exist, with the
    numbering perfectly contiguous so the gap rule could never catch it.

    In the workbench: `SpeculationService` (the thin adapter, as `PresenceService` is for presence), the Model
    Explorer's project-row "· editing: ana (collides)" and per-element "· ana is editing: …" decorations, a refresh
    subscription, and a `SPECULATION` bootstrap capability separate from `PRESENCE`. The preference defaults **off**,
    unlike presence: presence publishes a pointer, this publishes the user's uncommitted operations, and it is one
    flag for both directions so nobody can watch others' drafts while publishing none of their own.

    **Still open, and narrower:** painting a peer's edit as model state (the overlay a text or diagram editor could
    render), and remote text carets — the same wall the character-level cursors reached, and the same editor it waits
    on. `SpeculativeView.preview()` hands that renderer the rebased state the day it exists.
