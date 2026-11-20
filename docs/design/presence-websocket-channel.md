# Design note — Server-side WebSocket channel for presence

- **Status:** **Built** — phases 1–6 and the production wiring are all done; see §"Phasing", which has been kept
  current while this header was not. Originally written as a plan, and the framing sections below still read that
  way in places; §"Audited against the code" records what that cost.
- **Date:** 2026-08-14 (written); audited against the code since
- **Depends on:** [realtime-pubsub-notifications.md](realtime-pubsub-notifications.md) (the version-event SSE push),
  [ADR 0006 §Phase 5](../adr/0006-offline-first-client-architecture.md) (the client-side presence model)
- **Scope of this note:** what it takes to give the workbench's already-built `PresenceRegistry` a live
  cross-client source. Written as a plan; it is now a description of shipped code.

## What already exists — and what it leaves open

The client edge of presence is **done and tested** (ADR 0006, Phase 5):

- `com.humanfactor.emf.repository.clientkit.realtime.PresenceRegistry` — the client-side model of who is editing a
  project: per-project, TTL-expiring (a peer that stops re-announcing fades out), observable via `addListener`.
- `com.humanfactor.emf.repository.client.workspace.realtime.Presence` — the record it holds:
  `(String username, ModelElementId structureNode, Instant since)`.

What is missing is the **wire**: a live source that feeds one client's `announce` into every other client's
registry. The realtime design note already reserved this — *"presence/awareness … a separate ephemeral channel (a
later WebSocket feature)"* — because presence is **bidirectional** (each client both announces and receives), and the
version-event channel is deliberately one-way SSE. This note scopes that WebSocket channel.

## Why WebSocket, and why on Jetty only

Version events are one-way (server→client), so they ride SSE over the existing gateway. Presence is not: every client
is both a publisher (I moved to node X) and a subscriber (who else is here). A single long-lived, bidirectional,
low-latency connection per (client, project) is the natural fit — a WebSocket.

The server has two HTTP hosts today:

- `com.sun.net.httpserver` (`RepositoryHttpServer` + `JdkServerExchange`) — the **default**, JDK-only. It has **no
  WebSocket support**.
- **Jetty 12 / EE10** (`JettyHttpServer` + `VellumServlet` + `JettyServerExchange`) — the production host, a
  `provided`, opt-in dependency. Jetty ships a first-class WebSocket container.

So the presence channel is a **Jetty-only** capability, exactly as the rest of the Jetty binding is opt-in. A
JDK-default deployment simply has no presence, and the client degrades silently (the "who's here" decoration shows
nothing). This keeps the JDK-only core free of a WebSocket dependency and matches the existing
`Import-Package: …;resolution:=optional` discipline. For the bundled single-node **Local Vellum** (the demo target),
turning on the Jetty host is a one-line launcher choice.

New server dependency (`provided`, like the rest of Jetty): `org.eclipse.jetty.ee10.websocket:jetty-ee10-websocket-jetty-server`
(the Jetty-native API, chosen for its connector-level backpressure/limits control — matching what `JettyConnectors`
already does — over the portable `jakarta`-server variant).

## The endpoint

```
GET /presence/{projectId}      Upgrade: websocket
```

Mounted on the Jetty host beside the existing routes, at `/presence/*`. (The path is `/presence/{projectId}`, not
`/projects/{id}/presence`, because a servlet path mapping is a prefix, not a mid-path wildcard — a longer prefix than
the JSON servlet's `/*`, so it wins for those paths without colliding with the `/projects/...` JSON routes.) On the
upgrade handshake:

1. **Authorize like a read.** Resolve the `SessionId` from the request (same session auth as every other route) and
   call the same READ gate the SSE endpoint uses — `server.headOf(sid, projectId, Branch.DEFAULT)` — *before*
   accepting the socket. A caller without READ on the project is rejected at handshake (HTTP 403), never upgraded.
2. **Bind the socket to the session and project.** The server remembers `(sessionId, username, projectId)` for the
   life of the socket. The username is taken from the **authenticated session**, never from a client-supplied field —
   presence cannot be spoofed onto another user's name.

This mirrors `RepositoryHttpServer.streamVersionEvents` (which authorizes with `headOf` and then holds the stream),
only bidirectional.

## Wire protocol

Small JSON text frames, symmetric with the "push pointers, never payloads" rule of the version channel — presence
carries only identity + a structure-node pointer + a timestamp, never model content.

Client → server:

```jsonc
{ "t": "announce", "node": "<ModelElementId>", "since": "<ISO-8601>" }   // I am editing at this structure node
{ "t": "withdraw" }                                                      // I am leaving (clean close also withdraws)
{ "t": "ping" }                                                          // keepalive
```

Server → client:

```jsonc
{ "t": "present", "peers": [ { "user": "ana", "node": "<id>", "since": "<ISO-8601>" }, … ] }  // snapshot on change
{ "t": "pong" }
```

- The server **owns the username** and stamps it onto each peer entry from the socket's session; the client's
  `announce` never carries a username.
- The server sends a **full `present` snapshot** on every change (join, move, leave, expiry) — the client's
  `PresenceRegistry` is snapshot-oriented already, and per-project peer counts are small (a handful of
  collaborators), so snapshots are cheaper than a delta protocol and need no client-side reconciliation.
- **Heartbeat / TTL.** The client re-announces (or `ping`s) every **20 s** (`WebSocketPresenceTransport.DEFAULT_HEARTBEAT`
  — this said ~10 s until an audit, while §"Phasing" phase 4 said 20 s in the same document); the server expires a
  peer after 30 s without a frame — the same TTL the client `PresenceRegistry` already applies to its own view, so
  both ends fade a crashed peer out consistently. The 20/30/60 ladder is deliberate: heartbeat under hub TTL under
  socket idle timeout. The heartbeat is also the tick the socket re-authorizes on.

## Server components

Two new server-side pieces, both ephemeral and off every durable/critical path:

- **`PresenceHub`** — the server-side registry: per-project `Map<connectionId, Connection(username, sink, lastSeen)>`
  (this note said `Map<SessionId, …>`; it is keyed by connection, which is why `disconnect` matches on **username**
  — one user may hold several sockets), TTL expiry on read, and fan-out to the connected sockets of that project. Purely in-memory, **never persisted, never
  audited** (presence is ephemeral awareness — distinct from the merge audit trail, which is durable and
  security-relevant). It is the server mirror of the client `PresenceRegistry`, and can reuse the same shape and TTL
  logic.
- **`PresenceEndpoint`** — the Jetty WebSocket endpoint adapting each socket ↔ the hub: on connect (post-auth)
  register with the hub; on `announce`/`withdraw`/`ping` **re-check the handshake gate** (see §"Auth, revocation,
  and session expiry") and then update the hub; on any hub change for the project, push a `present` snapshot to
  this socket. Per-connection **bounded** outbound queue with drop-oldest (a slow client never
  stalls the hub), matching the `q.offer(event)` non-blocking rule the SSE fan-out already follows.

Neither touches the `commit_latch` critical section, the `versions` log, or the ACL store beyond the read check —
presence has no interaction with commit, projection, or audit.

## Auth, revocation, and session expiry

- **READ-gated on connect** (above). A client that never had READ never gets a socket.
- **Revocation drops live sockets.** When a user's READ on a project is revoked, their open presence sockets for that
  project must be closed — reuse the same ACL/revocation hook the realtime note calls for on the SSE side ("a user
  whose READ is revoked must have live subscriptions dropped, not merely be blocked from future commits"). The hub
  drops the peer and re-snapshots the rest.
- **Session expiry → the socket is severed, then reconnected.** *This bullet used to say "the 30-minute
  `SessionManager` TTL closes an idle socket server-side", and that mechanism never existed:* `SessionManager`
  expires **lazily** — a session is found dead the next time somebody resolves it, never removed at a moment
  anything could act on — and it has no way to reach a socket. Nothing closed a presence socket when its session
  died. A client that kept pinging kept publishing its user's name, location and cursor to their colleagues, and
  kept showing them as "here", indefinitely.

  The claim was *approximately* true by accident, for an idle client only: the 60-second socket idle timeout would
  drop a silent socket, and the reconnect would then be denied. **Phase 4's client heartbeat removed even that** —
  its whole purpose is to stop a quiet client being dropped for idleness — so the accident that stood in for this
  bullet was retired two sections below it, by this same note, without anyone noticing the bullet.

  What closes the socket now is `ChannelReauthorization`: the endpoint re-runs the handshake's own
  `PresenceAuthorizer` gate on the client's heartbeat, throttled, and severs on anything but `AUTHORIZED` — leaving
  the hub first, so peers stop seeing the user rather than seeing a ghost until the TTL sweeps. The client then
  behaves as this bullet always described: transparent re-authentication
  (`RepositoryHttpClient.withAutoReauthentication`) plus the capped-backoff reconnect, so a returning user rejoins
  and a genuinely expired one is refused at 401. See `realtime-pubsub-notifications.md` §"The other half: expiry,
  which nothing can announce" — the version-event stream had the identical hole and is fixed the same way, through
  the same class.

  *Distinguish this from the idle-drop that phase 4 tests.* "Idle expiry → reconnect" is about a **silent socket**
  and is a liveness mechanism. "Session expiry" is about a **dead credential** and is a security one. Conflating
  them under one heading is what let the second go unbuilt while the first was tested.

## Client components

- **`PresenceTransport` (kit seam)** — `announce(projectId, node)`, `withdraw(projectId)`, and a subscription that
  feeds incoming `present` snapshots into a `PresenceRegistry`. The interface mirrors `RemoteCommitNotifier`; the
  in-memory fake (already used in `PresenceRegistryTest`'s fan-out test) is the headless double.
- **`WebSocketPresenceTransport`** — the production binding over a new
  `RepositoryHttpClient.openPresenceChannel(projectId, listener)` (bidirectional, the presence analog of the existing
  one-way `subscribeVersionEvents`). It carries the re-auth + reconnect behavior above.
- **RCP surface** — the workbench announces the local user's current **structure-node selection** (from the Model
  Explorer / editor) as they navigate, and paints a "also here: ana, bob" decoration on the affected rows/editor,
  driven by `PresenceRegistry.addListener`. This is a thin, authored-not-compiled layer, gated on the realtime toggle
  and on the server actually offering the endpoint (feature-probe on connect; absent → no decoration).

## Fleet / multi-node

Presence is ephemeral and advisory, so the durable tricks the version channel uses (tail the `versions` log; pull to
reconcile) **do not apply** — there is nothing to tail and nothing to reconcile against. Two honest options:

1. **Per-node presence (v1).** Each node's `PresenceHub` sees only the peers connected to *that* node. For the
   single-node **Local Vellum** and small deployments (all collaborators on one node) this is complete. For a
   multi-node cluster it under-reports (you see who shares your node). Ship this first — it is the whole feature for
   the demo and small teams, and it needs no new infrastructure.
2. **Cross-node fan-out (built — Phase 6).** A `PresenceRelay` relays node-level PRESENT/ABSENT between nodes' hubs.
   No durability, no mailboxes — the relay is best-effort and the client TTL still fades stale peers. This is the same
   "swap in a broker if needed" escape hatch the version channel lists, realized behind the same interface shape as the
   admin event bus: the shipped `JdbcPresenceRelay` fans out over the shared DB (no new infrastructure to run); a
   Redis/NATS binding would drop in behind the same seam if lower latency were ever needed.

## What this deliberately is not

- **Character-level cursors — carried by the channel.** The presence pointer now encodes an optional text **caret** (and
  selection range) *within* an element — `element`, `element#42`, or `element#10-25` — so awareness can be as fine as a
  caret. Because the pointer stays opaque to the server (a caret is a location, not content), this needed no wire, hub,
  or relay change; only the client parses the finer form (`PresenceLocation`), and element-level matching still holds so
  a caret-bearing peer keeps its "also here" on the element. What remains is purely presentational: the workbench's EMF
  editors are tree/form editors with no text caret to publish or paint, so rendering remote carets is the integration
  step when a text-capable editor is added — the channel and client model are ready for it.
  *(The speculation channel's display reached the same wall and went round it: a tree editor cannot paint a peer's
  model state or caret, but it can say who is editing, what, and whether it collides with your pending edits — see
  offline-client spec §10.6. The transferable lesson is to check whether the missing editor is in the requirement or
  only in the picture of it. For a caret it genuinely is in the requirement, so this bullet stands.)*
- **Not a delivery guarantee.** Best-effort, at-most-once, TTL-healed — like the version channel. No acks, no durable
  per-subscriber queues.
- **Not a state or content channel.** Frames carry identity + a node id + a timestamp. Model content moves only over
  the sealed, ACL-gated pull path, exactly as for version events. **This still holds, and the channel that needed
  to break it got its own endpoint rather than this one.** Speculative operation streaming (offline-client spec
  §10.6) carries a peer's uncommitted operations, which is content by definition — there is nothing to pull,
  because nothing was committed. It lives at `/speculation/{id}` behind `vellum.speculation.enabled`, independent
  of `vellum.presence.enabled`, precisely so that running presence does not imply fanning out everyone's
  work-in-progress. Reusing this socket was the tempting option (already bidirectional, READ-gated, re-authorizing,
  severed on revocation) and was declined for that one reason.
- **Not persisted or audited.** Presence leaves no trace; it is the opposite of the durable merge-audit trail.
- **Not on the JDK-default host, and not on the commit critical section.**

## Phasing

1. **Kit seam + protocol — done.** `PresenceTransport` / `PresenceChannel` seam, the `PresenceFrame` wire model +
   `PresenceCodec` (JSON over the transport-layer `Json`, strict decoding), and `PresenceRegistry.replace` for
   applying server snapshots. Covered by `PresenceCodecTest` (round-trips + malformed-frame rejection) and
   `PresenceTransportTest`, which drives two clients through an in-memory server that relays every message across the
   real codec — a faithful loopback of the eventual WebSocket.
2. **Server hub + Jetty endpoint — done.** `PresenceHub` (per-project fan-out, TTL, opaque node pointer, non-blocking
   sink, `disconnect`-for-revocation) and `PresenceWire` (strict frame parse/format over the shared `Json`), both
   core-only and unit-tested; `PresenceEndpoint` + `PresenceWebSocketServlet` (READ-gated at the handshake via a
   `PresenceAuthorizer` seam, server-owned username) mounted on the Jetty host through `JettyHttpServer.withPresence`.
   `PresenceEndpointJettyTest` stands up a real Jetty server and drives two JDK `java.net.http.WebSocket` clients —
   authorized peers see each other, a close drops the peer, presence is per-project, and an unauthorized handshake is
   rejected. The version-event split is preserved: server `PresenceWire` and kit `PresenceCodec` are independent
   implementations of one contract, pinned by this test.
3. **Client binding — done.** `RepositoryHttpClient.openPresenceChannel` (JDK `java.net.http.WebSocket` to
   `ws(s)://host/presence/{id}`, re-auth once on a session-rejected handshake, capped-backoff reconnect with an
   `onReconnect` re-announce, sends serialized off the caller thread) + the kit `WebSocketPresenceTransport` framing it
   with `PresenceCodec` into a `PresenceRegistry`. `PresenceOverJettyTest` (in `repository-integration-tests`) drives
   the **real** kit transport against the **real** server endpoint over Jetty — the strongest pin of the two-sided
   contract. Building it surfaced and fixed a Phase-2 gap: the endpoint's naive async `sendText` dropped back-to-back
   snapshots (a withdraw immediately followed by a re-announce), so `PresenceEndpoint` now serializes outbound frames
   on a single thread with a bounded, drop-oldest queue — the outbound-queue rule made real.
4. **Revocation + expiry — done.** The handshake now distinguishes expired-session (**401**, the client
   transparently re-authenticates and retries) from denied-READ (**403**, the client throws and stops) via a
   `PresenceAuthorizer.Decision`; the client's reconnect loop treats 403 as terminal, so a revoked READ sticks.
   `PresenceHub.Sink.close()` lets `disconnect` actually sever a revoked user's sockets (a 1008 policy-violation
   close), and `SecuredRepositoryService.withRevocationListener` is the wiring point the production launcher passes
   `hub::disconnect` to (fired on `revokeRole`). `PresenceEndpointJettyTest` asserts the 401/403 split and that a
   `disconnect` severs the socket and drops the peer; `PresenceOverJettyTest` verifies idle-expiry → transparent
   reconnect + re-announce end-to-end (a short idle timeout drops a silent socket; the client reconnects and the
   empty rejoin snapshot proves it).
   - **Client heartbeat — done.** `WebSocketPresenceTransport` sends a periodic `ping` (default every 20 s — under the
     30 s hub TTL and 60 s socket idle), so a connected-but-quiet user stays present without the drop/reconnect churn
     every idle window. It is off with a non-positive cadence; `PresenceOverJettyTest` pins it with the mirror of the
     reconnect test — under a short idle timeout, a fast heartbeat keeps the socket alive so the empty rejoin snapshot
     never appears.
5. **RCP surface — done.** `PresenceService` (the RCP counterpart of `AutoUpdateService`) follows the session and
   workspace: while connected it opens a `WebSocketPresenceTransport` to each checked-out server project, announces the
   local user there, and feeds every project's peer snapshot into one `PresenceRegistry`. It <em>feature-probes</em>
   from the connect result — a READ-denied handshake (`AccessDeniedException`) proves presence is available, any other
   connect failure marks it unavailable and the workbench shows nothing (the quiet default). `WorkspaceLabelProvider`
   paints "· also here: ana, bob" on a project row (peers minus self); `ModelExplorerView` refreshes on presence
   changes; `WorkbenchAdvisor` starts/stops it. Authored-not-compiled — verified by review, manifest well-formedness
   (adds the `client.workspace.realtime` import for `Presence`), and the p2 wildcard export.
   - **Per-element granularity — done.** `PresenceService` announces the structure node the local user has selected in
     the Model Explorer — the `DirNode`'s `ModelElementId`, the canonical cross-client pointer — instead of a fixed
     project-level placeholder; navigating re-announces (a project row, or no selection, resolves to a reserved project-root
     marker). The user is at a specific element in at most one project at a time, so selecting elsewhere reverts the
     others to root. `PresenceRegistry.peersAt(projectId, node)` (pinned by `PresenceRegistryTest`) filters the live view
     to a node, and `WorkspaceLabelProvider` paints "· also here" on the exact element row, while the project row keeps
     the at-a-glance "who's in this project".
   - **Character-level cursors — channel + client model done.** `PresenceLocation` encodes an optional caret/selection
     into the same opaque pointer (`element`, `element#42`, `element#10-25`), so presence can be caret-precise with no
     wire/hub/relay change — the server still never interprets the pointer. `PresenceRegistry.peersAt` matches by element
     (a caret-bearing peer keeps its "also here"), and `cursorsAt(projectId, element)` returns the peers whose caret is
     on that element, paired with their parsed location, for a caret-painting editor; `PresenceService.announceLocation`
     lets an editor push its caret (a distinct name from the element-level `announceHere`, so a `null` element stays
     unambiguous). Pinned by `PresenceLocationTest` and `PresenceRegistryTest`.
     Rendering remote carets awaits a text-capable editor (the current EMF editors are tree/form) — the channel is ready.
   - **Editors announce, rows roll up, a decorator draws it — done.** Until this, only the Model Explorer announced, and
     only a structure node, so a user working on a library's books in an editor told nobody anything finer than "in this
     project", and a server without presence looked exactly like a quiet one.
     - *Editors announce.* `EditorPresence` (in `com.vellum.workbench.emf`) listens to the workbench selection service
       after the selection settles, so the active part speaks: the element selected in any model editor — the reflective
       editor says which project it edits, a generated editor's resource carries a `vellum:` URI that names it — with a
       feature-map row unwrapped to its element, or the row selected in the Model Explorer. A multiple selection, an
       element with no id or a local project says nothing and leaves the last location. Still one location per user per
       project; the pointer is still opaque to the server, so nothing on the wire, hub or relay changed.
     - *Rows roll up.* A peer now announces a Book deep inside a model, which no Model Explorer row is. `PresenceRollup`
       (kit) maps an element to the structure nodes it lies within — its model, the model's folders, the project root —
       through `Structure.CONTAINER`, the model node's `Structure.ROOT`, and the metamodel's containment from a
       `ContainmentPolicy`. Feature maps are read by each entry's *member* feature (`borrowedBooks`), because that is what
       `EcoreContainmentPolicy` declares, not the group (`books`). `PresenceService` builds it on the UI thread for
       projects already open — it never opens one for presence — caches it by structural version, and publishes an
       immutable snapshot. Measured on the Gutenberg library: 30,294 elements index in 37 ms.
     - *A lightweight decorator draws it.* "Vellum: who else is here" (`PresenceDecorator`) adds "· also here: …" and a
       person overlay to project, model and folder rows, and "· presence unavailable" to a server project whose server
       has answered that it offers none. It reads only the snapshot, because Eclipse runs lightweight decorators on its
       own thread, and a user can switch it off under Preferences ▸ General ▸ Appearance ▸ Label Decorations. The Model
       Explorer's labels now go through Eclipse's decorators, and `WorkspaceLabelProvider` no longer paints presence
       itself — which supersedes the two paragraphs above on where "also here" is drawn.
     - Pinned by `PresenceRollupTest` (kit), and `PresenceDecoratorTest` and `EditorPresenceTest` (workbench), the
       last including that start-up installs the editors' listener and gives the rollup the workbench's containment.
   - **A Collaborators view — done.** Decorations say who is within a row already in view; nothing answered "where
     is Alice?". `CollaboratorsView` lists each server project someone else is in, each person, and where they are in
     words ("Book Dune in Shelf/Library"): the element named by `NameResolver` and the path of the structure node
     `PresenceRollup` puts it within (`Collaborators`). Double-click, or *Show in Model Explorer*, selects that row
     through `ModelExplorerView.reveal`. It reads rows `PresenceService` builds in the same UI-thread refresh as the
     decorator's snapshot, so the two cannot disagree. A project not open here is never opened to place someone in
     it, and the view says so. A project-level announce sends `PresenceManager.PROJECT_ROOT`, now public, so a peer at
     a project row reads "in the project" rather than as being on an unknown element. Pinned by `CollaboratorsTest`
     and `CollaboratorsViewTest`.
   - **Commit and Update hints — done.** The Commit, Sync and Update dialogs show a line when someone else is
     working right now where the changes land: "alice is working in Shelf/One right now, which these changes touch".
     `PresenceHints` names a peer only when their nearest place, the model or folder they are in, is one the changes
     touch; sharing only a parent folder or the project is too coarse. The UI kit's `CommitDialog` takes the hint as
     an optional string (`HintLine`), so it stays presence-agnostic. Pinned by `PresenceHintsTest` and
     `TheChangeDialogsShowAHintTest`.
   - **Editor-tree decorations — done.** A model editor's tree draws "◂ alice" after the element a peer is on and
     "alice inside" after a collapsed row that holds one. `EditorTreePresence` paints on the editor's SWT tree
     (`MeasureItem`/`PaintItem`) instead of replacing its label provider, so it serves every editor offering its tree
     through `IViewerProvider`, generated or reflective. `EditorPresence` attaches it as parts are shown, and it
     redraws on each presence refresh. Pinned by `EditorTreePresenceTest`, and checked once by screenshot.
   - **A seam for simulating presence — done.** `PresenceService.simulate(projectId, peers)` makes peers present,
     until its handle closes, for everything the workbench shows: every surface reads through
     `PresenceService.othersIn`, which merges them. Nothing simulated is sent anywhere. It lives in the workbench
     service rather than the kit's `PresenceManager`, which learns peers only from a WebSocket. It is what lets
     `ASimulatedPeerReachesEveryPresenceSurfaceTest` drive the real refresh, and `EditorTreePresenceTest` the real
     painting and repaint.
6. **Cross-node fan-out — done.** A `PresenceRelay` seam (the presence sibling of `AdminEventBus`) carries node-level
   PRESENT/ABSENT updates between hubs: `PresenceRelay.none()` is the single-node default, `JdbcPresenceRelay` is the
   fleet-wide binding (publish appends to a shared `presence_updates` table, each node tails it — the exact shape of
   `JdbcAdminEventBus`). A `PresenceHub` given a relay publishes each local change and merges the ones it receives into
   a per-project *remote* view, so a user on one node is visible to peers on another; remote peers carry the same TTL
   (a silent node fades), the client heartbeat's `touch` republishes PRESENT to keep a live remote peer warm, a hub
   ignores its own echoed `origin`, and a user present on two nodes collapses to one entry. Best-effort, no durability,
   no mailboxes — a lost update self-heals via TTL + the next republish. Opt in with `vellum.presence.relay=jdbc` (a
   fleet member only; node-local otherwise). `PresenceHubRelayTest` pins the merge/TTL/echo semantics, `JdbcPresenceRelayTest`
   the DB-tail against H2, and `PresenceFleetOverJettyTest` drives two real Jetty nodes joined by one relay end-to-end.

Phases 1–4 deliver live, cross-client presence on a single Jetty node — the whole feature for the demo and small
teams. 5 makes it visible; 6 scales it out.

**Production wiring — done.** `ServerLauncher` mounts presence on the Jetty repository host and wires
`SecuredRepositoryService.withRevocationListener(hub::disconnect)` when opted in via `vellum.presence.enabled=true`
(off by default, and only on the Jetty host — presence is WebSocket-only; that means an explicit
`vellum.http.provider=jetty` **or** the `auto` default resolving to Jetty, which it does whenever the Jetty jars
are on the classpath, as they are in the standalone distribution). The handshake is
READ-gated by `RepositoryPresenceAuthorizer`, which resolves the session and requires READ through the same
`headOf` the version-event stream uses (unit-tested over the real login/ACL/revoke stack). `PresenceLauncherTest`
boots a node through the actual launcher and proves it end-to-end: two authorized users see each other, a user
without READ is denied at the handshake, and presence is absent when the flag is off.

## Decisions, as signed off

All four were open when this note was written; all four were settled by building it.

1. **Jetty-only — yes.** Presence requires the Jetty host and a JDK-hosted deployment gets none, consistent with
   Jetty being the production host. Shipped that way, behind `vellum.presence.enabled=true` on Jetty. *(Written
   when Jetty was the opt-in host and `vellum.http.provider` defaulted to `jdk`; the default is now `auto`, which
   picks Jetty whenever its jars are present. So the decision's shape is unchanged — presence follows the Jetty
   host — but "a JDK deployment gets none" now describes the lean-embed fallback rather than the common case.)*
2. **Structure-node granularity for v1 — yes, and it went finer.** Shipped at element granularity, then extended:
   `PresenceLocation` carries an optional caret/selection in the same opaque pointer, so the "later refinement"
   this decision deferred is in the channel and the client model already. Only the painting awaits a text editor.
3. **Per-node presence for v1 — yes for the default**, with the fleet relay (`vellum.presence.relay=jdbc`) available
   for multi-node deployments. Both shipped.
4. **Jetty WebSocket API flavour — Jetty-native**, as the note was leaning. `PresenceEndpoint` is built on
   `org.eclipse.jetty.websocket.api` (`@OnWebSocketOpen`/`@OnWebSocketMessage`/`@OnWebSocketClose`), matching the
   connector-level control `JettyConnectors` uses.

## Audited against the code

Fourth note through this exercise, and the most lopsided so far. **The Phasing section is the best-maintained
prose in the repository** — six phases, each marked done as it landed, each naming the tests that pin it, including
the sub-bullets for the heartbeat, per-element granularity and cursors. The detail was tended carefully. **The
framing at the top was never touched again**, and every finding is there.

| where | what was wrong |
|---|---|
| Status and scope | "Proposed (scope)" and "It is a plan, not an implementation", roughly 165 lines above a Phasing section that marks all six phases and the production wiring **done**. The same document, disagreeing with itself about whether the feature exists. |
| §"Auth, revocation, and session expiry" | Claimed the `SessionManager` TTL closed an idle socket server-side. **That mechanism never existed** — expiry is lazy and cannot reach a socket. See the bullet for the full account, including how phase 4's own heartbeat removed the accident that had been standing in for it. |
| §"Wire protocol" | Put the client heartbeat at "~10 s"; it is 20 s, and phase 4 of this same note says 20 s. |
| §"Server components" | Described the hub as `Map<SessionId, …>`. It is keyed by connection id, which is exactly why revocation matches on username. |
| §"Open decisions for sign-off" | All four had been settled by shipping — including the API-flavour question, still recorded as "leaning" toward the option that was then used. |

**What held, and is worth recording because the identical claim failed next door.** §"Server components" specifies
"per-connection **bounded** outbound queue with drop-oldest (a slow client never stalls the hub)". `PresenceEndpoint`
does exactly that — `ArrayBlockingQueue(64)` behind a single-thread executor with `DiscardOldestPolicy` — and phase
3 records that building it is what made the rule real. The version-event stream, whose design note states the *same*
rule, used an unbounded queue until this audit surfaced the asymmetry — it now coalesces to the latest head per
branch, bounded, which for a pointer payload is lossless, and its `publish` was moved off the committing thread in
the same pass. One channel honoured the shared rule and the other did
not, and only reading the two notes against each other showed it. The wire protocol section is also exact: `present`/`pong` frames,
server-owned username, snapshot-on-change, all as described.

**The pattern this note adds.** The previous audits found claims nothing checked. This one found something
narrower and more insidious: a safety property asserted in one section, and **a later phase in the same document
retiring the only mechanism that had been providing it** — phase 4 added the client heartbeat precisely so a quiet
socket would not be dropped, which is what the expiry bullet had been silently relying on. Both edits were correct
in isolation. Nothing connected them, because the connection only exists if you read the note as one argument
rather than as a log of phases. That is what a document is, and it is the part nobody re-reads.
