# Design note — Real-time pub/sub for version-event delivery

**Status:** **partly built** — the client edge shipped, the fleet bridge did not. `GET /projects/{p}/events`
is live and READ-gated in `RepositoryHttpServer` (phase 2), the client kit consumes it via `SseCommitNotifier`,
and `ReadOnlyFollowerTour` exercises it against a real server. `DbTailNotificationTransport` (phase 1) is still
a sketch; phases 3 and 4 are built (coalescing queues and async publish, and dropping subscriptions on READ
revocation) and the optional phase 5 is open; see §"What shipped, and what did not". ·
**Scope:** a fleet-capable, client-facing pub/sub binding for
`NotificationTransport` that pushes "your project advanced" hints in real time, so clients pull promptly
instead of polling on a timer · **Related:** spec §7.2 (update), §14.5 (notifications, audit); companions
`docs/design/persistence-and-fleet-coordination.md`, `docs/design/history-audit-projection.md`,
`docs/design/read-only-model-followers.md` (the pattern that consumes this).
**Grounded in** `event/{NotificationTransport,VersionEvent,InMemoryNotificationTransport}.java`,
`server/RepositoryService.withNotifications` (`withNotifications`) and the best-effort publish after append in `commit`,
`client/SynchronizationController.update` (`update`),
`transport/http/server/RepositoryHttpServer.streamVersionEvents` (the shipped SSE endpoint),
`transport/hessian/server/SnapshotStreamServlet.java`.

## The seam already exists — and its semantics are the design

`NotificationTransport` (`event/NotificationTransport.java`) is exactly this facility:
`subscribe(projectId, listener)` + `publish(event)`, with `InMemoryNotificationTransport` as the single-JVM
binding — still the only shipped implementation — and a best-effort `publish` from `RepositoryService.commit`
after a successful append (in `RepositoryService.commit`). Its contract states the load-bearing decision
outright:

> best-effort hints — clients still pull via `update`, which remains authoritative … production binding is
> WebSocket/SSE via the gateway.

Two consequences drive everything below:

- **The event is a pointer, not the truth.** `VersionEvent(projectId, branch, version)` says "project
  advanced to vM." The authoritative path stays pull: `SynchronizationController.update` = `headOf` +
  `getChanges` + integrate (`client/SynchronizationController.update`).
- **Correctness never depends on delivery.** Because a lost, reordered, or coalesced hint is reconciled by
  the next pull, the pub/sub layer can be far cheaper than an at-least-once durable bus — that single fact
  simplifies fan-out, ordering, backpressure, and resumability all at once.

The goal is *latency*, not *guaranteed delivery*: notify clients they are stale fast enough that they pull
now, instead of on a poll interval.

## The gap the current binding leaves: the fleet

`InMemoryNotificationTransport` only reaches subscribers on the same JVM (`Map<projectId, listeners>`). In
the fleet (multiple `RepositoryService` nodes behind the `JdbcCommitCoordinator`), a commit lands on node A
while a client's live connection is on node B — so a hint must cross nodes. That cross-node fan-out is the
whole reason a real pub/sub *binding* is needed, not just the in-memory transport.

```mermaid
sequenceDiagram
    participant C as Client (on B)
    participant B as Node B (SSE)
    participant Store as Shared store (versions log)
    participant A as Node A (commit)
    C->>B: subscribe(project) over SSE  (authorized like READ)
    Note over A,Store: another client commits → append vM
    A->>Store: INSERT versions (vM), advance head
    A-->>A: publish(VersionEvent) — async, best-effort, off the commit path
    Store-->>B: tail sees seq past cursor (or LISTEN/NOTIFY)
    B-->>C: SSE hint "head → vM"
    C->>A: update() = headOf + getChanges (authoritative pull)
    A-->>C: the delta (over the sealed, ACL-gated command path)
```

### Fan-out options (ranked)

1. **DB-tail over the shared store — recommended first, no new infra.** Every node already shares the JDBC
   store. Each node runs a tailer that reads new `versions` rows per subscribed project by `seq` (the same
   cursor the history-audit projection uses) and pushes hints to its *local* connections. The append-only
   log **is** the durable, ordered event source; the "bus" is nodes tailing it. Vendor-neutral, reuses the
   fleet story. Latency = poll interval (~100–500 ms). On Postgres, swap the tail for `LISTEN/NOTIFY` on a
   per-project channel to make it push with no extra service.

   > **This recommendation was taken — twice, for other payloads.** `JdbcAdminEventBus` and
   > `JdbcPresenceRelay` both implement exactly this shape: append to a shared table, per-node tail poller,
   > fan to local subscribers, retention pruning, origin filtering so the publishing node follows the same
   > path as everyone else. `JdbcPresenceRelay`'s javadoc says outright that it *"is the exact shape of
   > `JdbcAdminEventBus`"*. Version events would be the third payload on a pattern with two working
   > implementations — and the most forgiving of the three, because a lost hint is a latency event by
   > construction. That is the strongest argument this ranking could have, and it arrived after the ranking
   > was written.
2. **External broker (Redis / NATS pub/sub).** `publish` → topic per project; every node subscribes and
   re-fans to its local sockets. Lower latency, one more dependency. Best-effort semantics mean Kafka-grade
   durability is unnecessary — the version log already is the durable log.
3. **Sticky routing.** Consistent-hash a project's clients *and* commits to one node, eliminating cross-node
   fan-out. Simplest data path, but complicates balancing and failover. Rarely worth it.

## The client edge: SSE

Version hints are **one-way** (server→client); the client's writes already go over the JSON/HTTPS command
API. That asymmetry picks the transport:

- **SSE (Server-Sent Events) — the fit, and what shipped.** Unidirectional, plain HTTP over the existing
  `RepositoryHttpServer` gateway (which already streams NDJSON in `SnapshotStreamServlet` — the same
  chunked-response machinery), trivial to fan a coalesced "head → vM" into.
  *`Last-Event-ID` was the sketch's answer to resumability and it was never built:* the shipped endpoint emits
  no `id:` line and nothing reads the header. It does not need to. Recovery comes from the client pulling from
  its own base — the argument under §"Resumability is free" — and the follower note reports measuring exactly
  that: after an outage it was the reconcile poll, not the push channel, that brought the replicas back. Emit
  `id:` if you want a faster warm reconnect; do not rely on it for correctness, and do not describe it as what
  makes recovery work.
- **WebSocket** — *no longer deferred.* The condition stated here was "only warranted if a future feature is
  genuinely bidirectional (presence, cursors)", and that feature arrived: presence ships over a WebSocket
  channel with cursors, per-element granularity and a cross-node relay. Version events still do not need it,
  which is the part of this bullet that held.
- **Long-poll** — the universal fallback for hostile networks, and note the existing `update` poll already
  *is* a degenerate long-poll, so it is the always-available floor.

## Considerations that shape the binding

- **Authorize `subscribe` like a read.** The interface says so. A client subscribing to project P must pass
  the same per-project READ ACL as a checkout — bind the subscription to its `SessionId` and re-check on
  subscribe. Handle **revocation**: a user whose READ is revoked must have live subscriptions dropped, not
  merely be blocked from future commits (reuse the ACL/revocation hooks). *Both halves ship now: the stream
  gates on `headOf` before it is held, and `RepositoryHttpServer` registers a revocation listener that severs
  the streams a revoked user holds. See §"How the revocation drop works".*
- **Push pointers, never payloads.** Keep events to `(project, branch, version)`. Streaming change packages
  or state over the bus re-introduces fan-out of large, per-tenant-**encrypted** payloads and forces key/ACL
  handling onto the push path. The client pulls content over the authorized, sealed command path — so
  encryption-at-rest and the ACL stay where they already work.
- **Coalesce to the latest head.** A burst of ten commits needs only "head → vM"; one `update` pulls all
  intervening deltas. The transport may freely drop/collapse intermediate events per connection — which also
  means **strict ordering is not required**: a client that sees vM then an older vN just updates to head
  (idempotent).
- **Never couple to the commit path.** `publish` must be async, fire-and-forget, off the
  `commit_latch`-serialized critical section (a slow subscriber must not add commit latency — the same
  off-the-critical-path rule as the CQRS projection). Per-connection bounded queues with
  drop-oldest-and-coalesce on overflow; safe because pull reconciles.

  > **The queue half is built; the async half is not.** `RepositoryHttpServer`'s per-connection queue is now
  > bounded and coalescing — and *more* than this rule asks for, because for this payload coalescing is lossless:
  > a version event is a pointer, so a newer head on a branch **supersedes** an unwritten older one rather than
  > queueing behind it. Ten commits landing while a client is between writes collapse to one frame and the reader
  > learns everything, since one `update` pulls all ten deltas. Plain drop-oldest would have been worse here — it
  > discards a *different* branch's head to make room. Depth is bounded by branches with traffic; a hard cap of 64
  > is the backstop and the only lossy path. It was an unbounded `LinkedBlockingQueue` until an audit compared this
  > note against the presence note, which states the same rule and had honoured it.
  >
  > **`publish` is off the committing thread too, now.** `InMemoryNotificationTransport` hands the event to a
  > single daemon dispatch thread through a bounded, discard-oldest queue and returns; what the committing thread
  > pays inside `commitCoordinator.inCriticalSection` is one queue offer. A subscriber that blocks — a wedged
  > follower's socket write, a listener that pulls — no longer adds commit latency on the hot project, which is the
  > one dimension Vellum cannot scale. `dropped()` is the counter to alarm on: non-zero means subscribers are
  > slower than this node's commit rate, and those clients fall back to learning from the reconcile timer.
- **Resumability is free — no durable per-subscriber mailboxes.** The version log is the backlog and pull is
  the recovery. On (re)connect, hand the client the current head (or it presents its last-seen version) and
  it pulls from its known base. No per-client durable queues are built. *An earlier draft credited
  `Last-Event-ID` with the self-healing; it is unbuilt, and the pull is what does it — which is the stronger
  claim anyway, since it holds even when the push channel is down entirely.*
- **Topic granularity = project (or project+branch).** Per-project fan-out is small (a few collaborators);
  the scale axis is *many projects*, so index subscriptions by project and fan only to interested local
  connections.

## Binding sketch

A fleet `NotificationTransport` implementation plus an SSE endpoint on the gateway. **The second half of this
sketch shipped and the first did not** — read the `DbTailNotificationTransport` block as a plan and the gateway
block as a near-description of `RepositoryHttpServer.streamVersionEvents`, which differs in one respect: it does
not emit `id:` / honour `Last-Event-ID`.

```text
DbTailNotificationTransport implements NotificationTransport:
  subscribe(project, listener):
     require session holds READ on project           # authorize like a checkout
     register listener under project (this node only)
     ensure a per-project tail cursor exists (start at current head's seq)
  publish(event):
     # best-effort local hint; the durable path is the tail below
     fan to local listeners for event.project (async, bounded, coalescing)

  tail loop (per owned/subscribed project):           # the cross-node bridge
     new := SELECT id, seq FROM versions WHERE project=? AND seq > cursor ORDER BY seq
     if new: cursor := max(seq); fan latest "head → vLast" to local listeners
     # or, on Postgres: LISTEN project_<id>; on NOTIFY, do the same fan

Gateway SSE endpoint  GET /projects/{p}/events  (Accept: text/event-stream):
     authorize READ on p for the session
     on each VersionEvent for p: write  "id: vM\n" + "data: {branch,version}\n\n"
     honor Last-Event-ID on reconnect (client resumes by pulling from its base)
```

Commit-side wiring is unchanged: `RepositoryService.withNotifications(new DbTailNotificationTransport(...))`
and the existing best-effort `publish` at `RepositoryService.commit`. The tail (or `LISTEN/NOTIFY`) — not
`publish` — is what carries a hint across nodes; local `publish` is a latency shortcut for same-node
subscribers.

## What this deliberately is not

- **Not a delivery guarantee.** At-most-once by design; the client's `update` is the authority and the
  reconciler. Do not add per-subscriber durable queues or acks — the version log already is the durable log.
- **Not a state channel.** It carries version pointers, not model content; content moves over the sealed,
  ACL-gated pull path.
- **Not on the commit critical section.** The only commit-path code is the pre-existing best-effort
  `publish`; the cross-node bridge is a separate tailer, off the latch.
- **Not presence/awareness.** Cursors and who's-online are a separate ephemeral channel, out of scope for
  version-event delivery. *That channel is no longer "later": presence ships over its own WebSocket endpoint
  with cursors, per-element granularity, READ-gated handshakes and a cross-node relay. The scope boundary
  drawn here held — the two never merged — but it is a boundary between two built things now, not between a
  built thing and a plan.*

## Phasing

1. Implement `DbTailNotificationTransport` (tail the shared `versions` by `seq`, reusing the history-audit
   `seq` column) and wire it via `withNotifications`; keep `InMemoryNotificationTransport` for single-node.
   — **not built.** Two working templates now exist; see the fan-out ranking above.
2. ~~Add the SSE endpoint to `RepositoryHttpServer`~~ — **built**, at `GET /projects/{p}/events`, on the same
   chunked-response machinery, authorizing READ before the stream is held. It does **not** emit `Last-Event-ID`
   and does not need to; see §"The client edge".
3. ~~Coalesce-to-head per connection; async, bounded, drop-oldest; verify commit latency is unaffected.~~ —
   **built, both halves.** The per-connection queue coalesces to the latest head per branch, bounded at 64, which
   for a pointer payload is lossless rather than drop-oldest (`EventSubscriberCoalescingTest`). And `publish` now
   dispatches on a single daemon thread behind its own bounded, discard-oldest queue, so fan-out is off the commit
   critical section (`CommitRobustnessTest.aBlockedSubscriberDoesNotDelayTheCommit`, which parks a subscriber and
   requires the commit to return anyway).
4. ~~Drop live subscriptions on READ revocation.~~ — **built.** `RepositoryHttpServer` registers its own
   revocation listener, finds the streams the revoked user holds on that project, and ends each with an
   `event: revoked` frame. The client sees a definitive close rather than a transient drop, and reconnecting
   re-runs the READ gate and is refused — the SSE analogue of presence's 1008 policy-violation close. See
   §"How the revocation drop works".
5. Optional: swap the tail for Postgres `LISTEN/NOTIFY`, or a Redis/NATS broker, if poll latency proves too
   high. ~~Defer WebSocket until a bidirectional (presence) feature needs it.~~ — that feature arrived and
   took the WebSocket; version events stayed on SSE, which is the outcome this note predicted.

## What shipped, and what did not

Written after auditing this note against the code. The short version: **the client edge is real and the fleet
bridge is not**, and the status line said "not built" for both.

| the note says | reality |
|---|---|
| SSE endpoint, READ-gated (phase 2) | **Built.** `RepositoryHttpServer.streamVersionEvents`, authorized via `headOf` before the stream is held, `: ping` heartbeat on a 20-second poll, `data:` frames per commit. Consumed by `SseCommitNotifier` and exercised in `ReadOnlyFollowerTour`. |
| `Last-Event-ID` resumability | **Not built**, and not needed — the client pulls from its own base. This note credited it twice for recovery that the reconcile poll actually performs. |
| `DbTailNotificationTransport` (phase 1) | **Not built.** `InMemoryNotificationTransport` is still the only implementation, so events remain single-JVM. |
| bounded, coalescing per-connection queues (phase 3) | **Built** — after an audit noticed the presence channel honoured this note's own rule and the version-event channel did not. Coalescing to the latest head per branch, bounded at 64, and lossless for a pointer payload. |
| async `publish` off the committing thread (phase 3) | **Built** — a single daemon dispatch thread behind a bounded, discard-oldest queue. The committing thread pays one queue offer. Watched failing first: restored to inline dispatch, the guard fails on exactly its claim, and six other tests across the reactor turn out to have been publishing and asserting in the same breath. |
| drop subscriptions on READ revocation (phase 4) | **Built** — after this audit found it missing. `VersionEventRevocationTest` is the guard, watched failing first: with the listener disarmed, the revoked reader's stream simply stays open. |
| drop on session expiry / logout | **Built, on both channels** — the audit had named this a shared limitation. `ChannelReauthorization` is the shared policy; `VersionEventRevocationTest` and `PresenceSessionExpiryJettyTest` are the guards. Disarmed, the expired reader receives the next version pointer and the logged-out user keeps publishing her cursor. |
| "presence is a later WebSocket feature" | Presence shipped in full — WebSocket, cursors, per-element granularity, cross-node relay. |
| DB-tail ranked first for fan-out | Vindicated: `JdbcAdminEventBus` and `JdbcPresenceRelay` both implement it. |

### How the revocation drop works

The infrastructure was already there and shaped correctly: `SecuredRepositoryService` fires a listener with
`(projectId, username)` immediately after `authorization.revoke(...)`, which is how presence severs its sockets.
Three things had to change.

**The listener became additive.** It was a single field, and both production wirings had already spent it on
`presenceHub::disconnect` — so registering the SSE drop as a setter would have silently disarmed presence. That is
precisely the failure the drop exists to prevent, arriving through the mechanism meant to prevent it. Listeners now
accumulate on a `CopyOnWriteArrayList`, each one is isolated from the others' exceptions, and the javadoc says why
a setter would be wrong. A user can hold a presence socket *and* an event stream on one project; each channel is
registered by the component that owns it.

**A stream learned who it belongs to.** The registry held bare queues, so a revocation had nothing to match on.
It now holds a small `EventSubscriber` carrying the queue and the username — taken from the authenticated session
via `sessions.resolve(sid).username()`, never from the client, the same rule presence follows.

**The drop wakes the stream rather than interrupting it.** The stream thread is parked in `queue.poll(20s)` and
belongs to the shared worker pool, so `revoke()` sets a volatile flag and enqueues a sentinel; the loop checks the
flag before it looks at what it polled. Interrupting a pooled thread would be reaching into machinery this class
does not own, and waiting for the next heartbeat would make the drop up to twenty seconds late.

**Why one hook covers the ACL condition** rather than sampling it: roles are totally ordered
(`ADMIN ⊇ WRITER ⊇ READER`), so every grant a user can hold implies READ and no `grantRole` can remove it. Only
`revokeRole` can, and that is exactly where the listener fires.

### The other half: expiry, which nothing can announce

Session expiry is not a second instance of the same problem — it is the opposite kind. `SessionManager` expires
**lazily**: a session is not removed at time T, it is found dead the next time somebody resolves it. There is no
moment at which anything could notify a held-open connection, so no hook can exist to hang a drop on. A channel
that authorizes once and then never asks again will serve a session that died an hour ago, and nothing anywhere is
wrong enough to notice.

So the two mechanisms are complementary, and the split is the design: **push for the event we can hook, poll for
the condition we cannot.** Revocation stays immediate; expiry, `logout` and `revokeUser` are caught within one
interval.

Both channels poll the same way, through `ChannelReauthorization`, and what they re-run is **the gate that
admitted them** — `headOf` for the stream, `PresenceAuthorizer.authorize` for the socket. Re-running the admission
check is what makes "still allowed" mean exactly what "allowed" meant, instead of a second, weaker rule that drifts
from the first. It is throttled because a channel's tick is not evenly spaced: an idle stream ticks on its
heartbeat, a busy one ticks per event, and a presence socket carrying character-level cursors ticks per keystroke.
The interval bounds the cost per connection regardless of how chatty it is, and it bounds the exposure window to
itself. It is a knob on both bindings (`withStreamReauthorizationInterval`, `withPresence(..., reauthorizeEvery)`),
defaulting to the 20 seconds both heartbeats already use.

**The presence side is the one that leaked more.** A stale event stream hands out a version pointer; a stale
presence socket goes on publishing a logged-out user's *name, location and cursor* to their colleagues, and goes on
showing them as "here". The endpoint now leaves the hub before severing, in that order, so peers stop seeing them
rather than seeing a ghost until the TTL sweeps it.

**Every code citation in the header had rotted**, which is worth recording because the sibling
[read-only-model-followers.md](read-only-model-followers.md) was audited the same way and all eight of its
citations held. `SynchronizationController.java:74-92` was cited as `update()`; it is the constructor tail and
the ADR-0013 conformance-gate javadoc, and `update()` is at `:151` — which the follower note cites correctly.
`RepositoryService.commit` was cited as the best-effort publish; line 164 is a javadoc terminator and the
publish is at `:379-380`. The difference between the two notes is not care taken at the time — it is that one
describes code that kept being edited under it while the note stood still, and the other describes code that
was itself written to match the note. The quoted `NotificationTransport` contract text, by contrast, is still
verbatim correct: a quote survives refactoring in a way a line number does not.


## Re-audited — and this time the sweep broke something itself

The [ledger](design-note-audit-ledger.md) revisited this note while auditing
[persistence-and-fleet-coordination.md](persistence-and-fleet-coordination.md), which turned out to carry six
stale line-number citations out of fourteen. The same check was re-run here, and it caught something sharper
than a stale pointer.

`RepositoryHttpServer.java:891-921` was cited as the shipped SSE endpoint. **It was correct when this note was
first audited** — at commit `a71cf91`, line 891 is exactly `private void streamVersionEvents(...)`. It is not
correct now: `streamVersionEvents` sits at 1066, because the four commits that came *out of* this note's own
audit — the READ-revocation drop, the bounded/coalescing queues, moving publish off the committing thread, and
the gap-2 stream detach — added some 175 lines above it.

So the audit that validated this note is the reason the note is now wrong. Not through carelessness: every one
of those commits updated the prose it affected. **A line number is invalidated by edits that have nothing to do
with it** — the citation was broken by code added *above* the thing it points at, which no amount of care while
editing that thing would catch.

That is the argument against the convention rather than against any author, and it is why all of this note's
citations, like the persistence note's, are now method references. `streamVersionEvents` will still be
`streamVersionEvents` after the next four commits.

(The earlier audit had already caught the two genuinely stale ones — `SynchronizationController.java:74-92`
cited as `update()`, and `RepositoryService.java:164` cited as the publish site. Those are fixed the same way.)
