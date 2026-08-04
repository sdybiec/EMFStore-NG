# Design note — Real-time pub/sub for version-event delivery

**Status:** sketch / proposal (not built) · **Scope:** a fleet-capable, client-facing pub/sub binding for
`NotificationTransport` that pushes "your project advanced" hints in real time, so clients pull promptly
instead of polling on a timer · **Related:** spec §7.2 (update), §14.5 (notifications, audit); companions
`docs/design/persistence-and-fleet-coordination.md`, `docs/design/history-audit-projection.md`.
**Grounded in** `event/{NotificationTransport,VersionEvent,InMemoryNotificationTransport}.java`,
`server/RepositoryService.java:51,164`, `client/SynchronizationController.java:74-92`,
`transport/{RepositoryHttpServer,SnapshotStreamServlet}.java`.

## The seam already exists — and its semantics are the design

`NotificationTransport` (`event/NotificationTransport.java`) is exactly this facility:
`subscribe(projectId, listener)` + `publish(event)`, with `InMemoryNotificationTransport` as the single-JVM
binding and a best-effort `publish` from `RepositoryService.commit` after a successful append
(`RepositoryService.java:164`). Its contract states the load-bearing decision outright:

> best-effort hints — clients still pull via `update`, which remains authoritative … production binding is
> WebSocket/SSE via the gateway.

Two consequences drive everything below:

- **The event is a pointer, not the truth.** `VersionEvent(projectId, branch, version)` says "project
  advanced to vM." The authoritative path stays pull: `SynchronizationController.update` = `headOf` +
  `getChanges` + integrate (`client/SynchronizationController.java:74-92`).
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
2. **External broker (Redis / NATS pub/sub).** `publish` → topic per project; every node subscribes and
   re-fans to its local sockets. Lower latency, one more dependency. Best-effort semantics mean Kafka-grade
   durability is unnecessary — the version log already is the durable log.
3. **Sticky routing.** Consistent-hash a project's clients *and* commits to one node, eliminating cross-node
   fan-out. Simplest data path, but complicates balancing and failover. Rarely worth it.

## The client edge: SSE

Version hints are **one-way** (server→client); the client's writes already go over the JSON/HTTPS command
API. That asymmetry picks the transport:

- **SSE (Server-Sent Events) — the fit.** Unidirectional, plain HTTP over the existing
  `RepositoryHttpServer` gateway (which already streams NDJSON in `SnapshotStreamServlet` — the same
  chunked-response machinery), auto-reconnect with `Last-Event-ID` set to the last version seen (free
  resumability), trivial to fan a coalesced "head → vM" into.
- **WebSocket** — deferred; only warranted if a future feature is genuinely bidirectional (presence,
  cursors). Version events don't need it.
- **Long-poll** — the universal fallback for hostile networks, and note the existing `update` poll already
  *is* a degenerate long-poll, so it is the always-available floor.

## Considerations that shape the binding

- **Authorize `subscribe` like a read.** The interface says so. A client subscribing to project P must pass
  the same per-project READ ACL as a checkout — bind the subscription to its `SessionId` and re-check on
  subscribe. Handle **revocation**: a user whose READ is revoked must have live subscriptions dropped, not
  merely be blocked from future commits (reuse the ACL/revocation hooks).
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
- **Resumability is free — no durable per-subscriber mailboxes.** The version log is the backlog and pull is
  the recovery. On (re)connect, hand the client the current head (or it presents its last-seen version) and
  it pulls from its known base; a dropped SSE connection self-heals via `Last-Event-ID`. No per-client
  durable queues are built.
- **Topic granularity = project (or project+branch).** Per-project fan-out is small (a few collaborators);
  the scale axis is *many projects*, so index subscriptions by project and fan only to interested local
  connections.

## Binding sketch

A fleet `NotificationTransport` implementation plus an SSE endpoint on the gateway:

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
and the existing best-effort `publish` at `RepositoryService.java:164`. The tail (or `LISTEN/NOTIFY`) — not
`publish` — is what carries a hint across nodes; local `publish` is a latency shortcut for same-node
subscribers.

## What this deliberately is not

- **Not a delivery guarantee.** At-most-once by design; the client's `update` is the authority and the
  reconciler. Do not add per-subscriber durable queues or acks — the version log already is the durable log.
- **Not a state channel.** It carries version pointers, not model content; content moves over the sealed,
  ACL-gated pull path.
- **Not on the commit critical section.** The only commit-path code is the pre-existing best-effort
  `publish`; the cross-node bridge is a separate tailer, off the latch.
- **Not presence/awareness.** Cursors and who's-online are a separate ephemeral channel (a later WebSocket
  feature), out of scope for version-event delivery.

## Phasing

1. Implement `DbTailNotificationTransport` (tail the shared `versions` by `seq`, reusing the history-audit
   `seq` column) and wire it via `withNotifications`; keep `InMemoryNotificationTransport` for single-node.
2. Add the SSE endpoint to `RepositoryHttpServer` (same streaming machinery as `SnapshotStreamServlet`),
   authorizing `subscribe` like a checkout and emitting `Last-Event-ID`.
3. Coalesce-to-head per connection; async, bounded, drop-oldest; verify commit latency is unaffected.
4. Drop live subscriptions on READ revocation.
5. Optional: swap the tail for Postgres `LISTEN/NOTIFY`, or a Redis/NATS broker, if poll latency proves too
   high. Defer WebSocket until a bidirectional (presence) feature needs it.
