# Design note — Tier B build-out (server-hosted editing)

> **Package note (ADR 0001, extraction #3).** The `editsession` package has since been decomposed for the module
> split: the host, session, and view protocol (`EditSessionHost`, `EditSession`, `EditViewProtocol`) moved to
> `editsession.server`; the wire vocabulary (`ViewCommand`, `SessionEvent`, `ViewSnapshot`) stays in the neutral
> `editsession` core. The host no longer `new`s the client SDK directly — it obtains each session's
> `ProjectSpace`/`ApiChangeRecorder` through the core `EditSessionSdkFactory` seam (implemented by
> `client.ClientEditSessionSdkFactory`), so the server tier never depends on the client tier. Paths below name
> the original flat package; the roles are unchanged.

**Status:** **built** — steps 1–4 (the headless core) plus the concrete transport: `editsession/{EditSession,
EditSessionHost}` hosts N server-side sessions in one JVM (open/reattach/close/idle-evict, isolated, capped via
`protocol/LoadShedder` with backpressure metrics, drain-aware); each session pushes hints to a view
(`SessionEvent`, over `event/NotificationTransport`); the thin view protocol (`EditViewProtocol` + `ViewCommand`)
does framework-agnostic **dispatch** and **render**; a draining node refuses new sessions, relocates open views,
and a view replays uncommitted edits onto another node; `transport/http/server/EditViewHttpServer` and
`transport/http/client/EditViewHttpClient` bind it over HTTP + SSE (dispatch/render as request/response, push
as Server-Sent Events); and a self-contained **browser editor** (`src/main/resources/edit-view.html`, served at `GET /`) renders a
`ViewSnapshot` and dispatches `ViewCommand`s, re-pulling on SSE hints. Proven by
`editsession/{EditSessionHostTest,EditSessionPushTest,EditViewProtocolTest,EditSessionFleetTest}` and
`transport/EditViewHttpTransportTest`. **Tier B is now built end to end** — the browser-side view (spec §1.2's
v1 non-goal) is included as an extension, on top of the same server, protocol, and transport, so nothing about
the tier is left to imagine. The substrate it builds on is done: the Tier A **Client
Core SDK**, the REST/JSON **gateway**, and a **fleet-hardened server** (shared sessions, quotas, pub/sub push,
load-shedding, health/drain, durable audit). This note is the build-out plan — what's reused, what's genuinely
new, and the order to build it. · **Scope:** bringing Tier B up *given* Tier A;
the concurrency + view layer, not the editing machinery. · **Related:**
[tier-a-client.md](tier-a-client.md), [tier-bc-client.md](tier-bc-client.md),
[realtime-pubsub-notifications.md](realtime-pubsub-notifications.md),
[persistence-and-fleet-coordination.md](persistence-and-fleet-coordination.md); spec §1.2, §3.2, §7. **Grounded
in** `client/{ProjectSpace,ChangeRecorder,RealtimeSynchronizer}.java`,
`clientkit/emf/NotificationChangeRecorder.java`, `merge/Merger.java`, `server/SecuredRepositoryService.java`,
`event/{NotificationTransport,VersionEvent}.java`, `protocol/LoadShedder.java`,
`security/{SessionManager,SessionStore}.java`, `admin/{AdminEventBus,NodeHealth}.java`.

---

> **Tier B is Tier A's SDK, relocated to the server and multiplied for concurrent clients.** The shared
> features already live in the Core SDK; the only net-new engineering is the multiplex + view layer.

## The premise — build the substrate once, host and multiply it

Tier B gives a browser *full editing* by moving the EMF runtime to the **server**: change-tracking, the pending
list, and merge run in a server-hosted EMF session — one per connected client — and the browser is a pure view
(the GLSP / EMF.cloud pattern). Crucially, those are the **same** Core SDK components Tier A runs on the client,
so the build-out is a re-hosting, not a reimplementation:

| Concern | Tier A | Tier B | New work? |
|---------|--------|--------|-----------|
| Change tracking | `ChangeRecorder` on the client | same, server-side (`NotificationChangeRecorder`, or `TransactionalChangeRecorder` per dispatched batch) | reuse |
| Workspace | one `ProjectSpace` per checkout | N `ProjectSpace`s, one per client session | **multiplex** |
| Merge / rerecording | `Merger` + a policy | same, driven from the view or a policy | reuse |
| Server access | client → `SecuredRepositoryService` | in-process call to the same service | reuse |
| Offline / durable pending | required (`DurablePendingLog`) | n/a — no offline | drop |
| Session | one user, one process | many clients, one JVM | **multiplex + isolate** |
| View | native UI / CLI | thin browser view over a push channel | **new** |

Everything marked *reuse* is already built and validated behind the CLI. Tier B spends its whole budget on the
three items marked new/multiplex.

## Preconditions — already met by Tier A's design

Whether Tier B is additive or a rewrite was decided when Tier A was built. These re-hostability constraints had
to be baked into the SDK up front even though they only pay off at B, and the repo already honors them:

- **Headless, Eclipse-free** — the SDK depends on EMF core, not the workbench, so it runs next to the
  versioning engine. ✔
- **No static / global state** — N SDK instances coexist in one JVM without colliding. ✔
- **`ProjectSpace` is an explicitly owned object**, and recorders **install *into* a ProjectSpace** — so "one
  session per client" is just "N ProjectSpaces," not a redesign. ✔
- **Recorder backend and merge policy are SPIs** (`ChangeRecorder`, `HeadlessMergePolicy`) — B wires the same
  seams differently: because the browser view dispatches discrete command batches (§ dispatch, below), a session
  can install the `TransactionalChangeRecorder` so each dispatched batch nets to one composite → one durable
  write, rather than the client's `NotificationChangeRecorder`. ✔

Because these hold, Tier B is an extension, not a frontier.

## Inherited from the fleet server — most of the non-editing infrastructure

A multi-client edit host needs far more than editing, and nearly all of it already exists from the
fleet-hardening work — so Tier B inherits it rather than building it:

- **Sessions** — `SessionManager` over a shared `SessionStore` (`JdbcSessionStore`): a login resolves on any
  node, so a browser reconnecting through a load balancer keeps its identity.
- **Backpressure** — `protocol/{LoadShedder,RateLimiter}`: a node-wide concurrency cap and per-caller rate
  limit, exactly what bounds how many live edit sessions a node admits.
- **Push** — `event/{NotificationTransport,VersionEvent}` (server→client version events) and the proven
  DB-tail fan-out pattern of `AdminEventBus`/`JdbcAdminEventBus`: the transport a view needs to receive updates.
- **Rolling deploys** — `admin/health/NodeHealth` drain: a draining node must migrate or quiesce its edit sessions
  before it stops.
- **Audit & quotas** — the same durable, fleet-wide surfaces already guard and record every commit.

So Tier B's *true* remaining scope narrows to the **stateful edit-session multiplex and the view**.

## Net-new components

```
  [ browser view ]  ◀──push (VersionEvent / edit frames)──▶  ┌──────────────────────────────────┐
        │  commands (render + dispatch)                       │  Edit Session Host (per node)     │
        └────────────────────────────────────────────────────│  N × { ProjectSpace + recorder    │
                                                              │        + Merger }  — bounded      │
                                                              │  lifecycle · isolation · eviction │
                                                              └───────────────┬──────────────────┘
                                                                              ▼  in-process
                                                              SecuredRepositoryService → engine
```

**1. Edit-session manager & lifecycle.** Create / attach / detach / evict a server-hosted `ProjectSpace` +
recorder + merger per client. Considerations: an idle-timeout and explicit close; reattach on reconnect (the
same client returns to its session); crash semantics — a lost session drops *uncommitted* edits (there is no
offline pending list by design), so the client must be told to re-open and re-apply.

**2. Concurrency & isolation.** N sessions in one JVM. Considerations: **memory bounding** (a large model ×
many sessions is the dominant cost — cap sessions per node via the existing `LoadShedder`), per-session
isolation (no shared mutable SDK state — already guaranteed), and **affinity/relocation** — either sticky
routing so a client returns to the node holding its session, or the ability to rebuild a session on another
node from the committed base + a replayed edit stream (preferred, since it composes with drain).

**3. Push channel.** The view is downstream of a model it doesn't hold, so both its *own* applied edits and
*remote* commits must stream to it. Reuse `NotificationTransport`/`VersionEvent` and the hint-then-pull shape
the admin console already uses; the view re-renders from authoritative server state on each frame.

**4. Thin browser-view protocol.** Render (server → view: the current model projection) + dispatch (view →
server: edit commands routed into the session's recorder). GLSP/EMF.cloud is the reference shape. This is the
only wholly new surface; keep it a *view*, never a second model — the server session is the single source of
truth.

## Build order

1. **Prove the multiplex headless first.** ✔ **Built** — `editsession/{EditSession,EditSessionHost}` runs many
   server-hosted `ProjectSpace`s in one JVM, driven programmatically (no browser): open / reattach / close /
   idle-evict, bounded per node, each session an isolated SDK instance. `EditSessionHostTest` proves isolation,
   bounding, eviction, reattach, cross-session visibility, and concurrent sessions coordinating through the
   shared repository via the optimistic commit/retry path. The risk is retired before any view work.
2. **Add the push channel.** ✔ **Built** — each `EditSession` exposes a subscribable view stream of
   `SessionEvent`s: local `EDITED`/`COMMITTED`/`UPDATED` transitions, and `REMOTE_ADVANCED` when a peer moves
   the branch head (the host subscribes each project once to the shared `NotificationTransport` and fans
   `VersionEvent`s to matching sessions, suppressing the committer's self-hint). `EditSessionPushTest` proves
   the hint-then-pull loop end to end. A `ProjectSpace.onChange` hook (a no-op for Tier A) turns each recorded
   edit into a hint.
3. **Build the thin view protocol.** ✔ **Built** — `EditViewProtocol` is the framework-agnostic surface over
   the host: **dispatch** routes a `ViewCommand` (create/set/reference/delete/group — JSON-codec'd) into the
   session's recorder, and every call **renders** the authoritative model as a JSON projection; `subscribe`
   maps the session's `SessionEvent`s to JSON for the transport to push. The view holds no model. Proven by
   `EditViewProtocolTest`. **The concrete binding is built too**: `transport/{EditViewHttpServer,
   EditViewHttpClient}` serve it over HTTP + SSE — dispatch/render are request/response, the push channel is
   Server-Sent Events (the hint-then-pull shape the admin console already uses; a WebSocket variant is a drop-in
   where full duplex is wanted, but the view never sends on the push channel). `EditViewHttpTransportTest`
   proves the round trip, SSE delivery, and status mapping (409 stale-commit, 503 at-capacity).
4. **Harden for the fleet.** ✔ **Built** — per-node session caps run through the shared `protocol/LoadShedder`
   (exposing `saturation`/`admitted`/`shed`); the host is drain-aware via `NodeHealth` (`beginDrain` refuses new
   sessions so the LB reroutes, `completeDrain` hints open views to `RELOCATING`); and a view relocates to
   another node by replaying its uncommitted edits onto a fresh session at the committed head.
   `EditSessionFleetTest` proves capping, drain refusal + reattach, relocation hints, and cross-node replay.

Steps 1–2 reuse existing infrastructure almost entirely; step 3 is the genuinely new build; step 4 folds Tier B
into the fleet posture the rest of the server already has.

## Why it stays deferred

Two costs justify B being an extension rather than v1. It **forgoes offline** by construction — the model isn't
on the client — so it is a strictly weaker capability than Tier A for the same editing power. And it introduces
**stateful, memory-bound server sessions** into an otherwise stateless, horizontally-scalable server, which is a
different operational profile (affinity, eviction, per-session memory). The value — browser editing without a
JVM — is real, but it is additive and well-bounded, so it waits until it's wanted.

## Bottom line

Don't build any Tier B feature that already exists in the SDK or the fleet server — that's most of it. Spend the
entire Tier B budget on three things: **multiplexing the SDK into bounded per-client sessions, pushing state to
a thin view, and the view protocol itself.** Prove the multiplex headless before drawing a single pixel. The
invariant that opens the Tier A and Tier B/C notes still governs: **where the EMF runtime lives decides what the
client can do** — Tier B moves it to the server, buys browser editing, and pays for it in sessions and offline.
