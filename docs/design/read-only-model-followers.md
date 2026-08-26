# Design note — Read-only model followers

**Status:** built (the pattern ships; this note names it) · **Scope:** how an application serves high-volume,
near-realtime reads of a model stored in Vellum — what it costs, where the ceilings are, and why the CQRS
projection is not the answer to this question · **Related:** [history-audit-projection.md](history-audit-projection.md)
(the projection this note argues you do *not* need here), [realtime-pubsub-notifications.md](realtime-pubsub-notifications.md),
[../chaos-and-replicas.md](../chaos-and-replicas.md), [../capacity.md](../capacity.md),
[../snapshot-cache.md](../snapshot-cache.md); spec §7.2 (update), §10 (realtime), §14.5 (notifications).
**Grounded in** `client/SynchronizationController.java`, `clientkit/realtime/{AutoUpdater,SseCommitNotifier,UpdateGuard}.java`,
`transport/http/server/RepositoryHttpServer.java`, `event/InMemoryNotificationTransport.java`.
**Runnable companion:** `vellum-sdk-emf-sample` — `ModelFollower` and `ReadOnlyFollowerTour`.

## The question

> An application needs high-volume access to a read-only, near-realtime copy of a model stored in Vellum. The
> CQRS projection would add moving parts. What are the considerations for doing this without it?

## The short answer

The projection was never going to serve this. It is a *metadata* read model — commits, authors, touched elements —
and it says so: *"Not a materialized head state. This projects metadata about commits, not current element state"*
([history-audit-projection.md](history-audit-projection.md) §"What this deliberately is not"). Skipping it costs a
high-volume model reader nothing, because it would have given a high-volume model reader nothing.

What does serve this is already the native pattern, and already shipped: **check out once, then tail the deltas.**
A *follower* is a process-local replica that holds the model in memory, applies each commit's operations as they
arrive, and answers its own read traffic without touching the network.

## Why the read side is cheap

`SynchronizationController.update()` (`:151`) with no local pending work is a pure fast-forward:

```
head := headOf(project, branch)
if head == base: done
raw  := getChanges(project, base, head)
apply raw; base := head
```

The replica guarantee is stated in the code, not inferred (`applyRaw`, `:169-176`):

> the span is the exact operation sequence the server applied to advance `base → head`; replayed on a replica that
> is at `base` (the same state), it reproduces `head` by construction

Three consequences fall straight out of that:

1. **Steady-state cost tracks the edit rate, not the model size and not the read rate.** A commit costs a replica the
   operations of that commit. In the sample, one attribute edit against a 205-element model is a 1-operation span.
2. **A follower can never conflict.** It installs no change recorder, so `pendingOperations()` is always empty, and
   `update()` only runs conflict detection when pending work exists. Every update is `UP_TO_DATE` or `UPDATED`.
   This invariant is worth protecting: record edits against a follower and it becomes an ordinary editing client,
   with all the merge machinery that implies.
3. **A missed notification is a latency event, not a correctness event.** Version events carry pointers
   `(project, branch, version)`, and the next update pulls `base → head` whatever the gap. Coalescing, reordering
   and dropping are all safe by construction — which is exactly what the notification design already promises
   ([realtime-pubsub-notifications.md](realtime-pubsub-notifications.md), "Coalesce to the latest head").

## The one thing not to do

**Do not serve reads by re-checking-out.** Polling `checkout` at volume is the architecture that falls over, and the
reason is documented: the transient per-checkout heap peaks at roughly *concurrent-checkouts × model size*
([../snapshot-cache.md](../snapshot-cache.md), sizing step 2), which is why over-budgeting the snapshot cache
*causes* OOM under load rather than preventing it. Checkout is the cold start. It happens once per follower.

## What you are buying into

### Followers per node are capped, and lower than you would guess

The SSE handler blocks on `queue.poll(20s)` in a loop for the lifetime of the connection
(`RepositoryHttpServer.java:900-912`), holding a thread from the fixed worker pool (`:349`). The load shedder's
permit is acquired at `:516` and released at `:529` — around the whole dispatch — so **every open version-event
stream permanently consumes one of `maxConcurrent`**.

Practical rule: size both the worker pool and the shed cap as `peak followers + peak request concurrency + headroom`.
A `LoadShedder(256)` with 200 followers leaves 56 permits for real traffic, and the `503`s that follow look like an
overload but are bookkeeping. If follower counts per node get large, the fix is to move the event stream off the
pooled-thread model (async dispatch), not to raise the cap indefinitely.

### The per-connection event queues are unbounded

`connectEvents` registers a plain `LinkedBlockingQueue` and offers into it without a bound
(`RepositoryHttpServer.java:925-935`). The design note's own rule is *"per-connection bounded queues with
drop-oldest-and-coalesce on overflow"* ([realtime-pubsub-notifications.md](realtime-pubsub-notifications.md)) —
that part is not implemented. Events are small pointers, so this is slow-burn rather than sharp, but a wedged
follower accumulates without limit. **Bound and coalesce these before running many followers per node.**

### Fan-out still runs on the committing thread

The HTTP layer subscribes to the bus once per project and then loops `offer` over every connected queue inline. The
only shipped `NotificationTransport` is `InMemoryNotificationTransport`, which dispatches *synchronously on the
committing thread* — `NotificationFanoutBenchmarkTest` exists to measure exactly that commit tax. At high follower
counts on one hot project, you are taxing the one thing Vellum cannot scale: the per-project commit critical section
([../capacity.md](../capacity.md)).

This also inverts a stated assumption: *"Per-project fan-out is small (a few collaborators); the scale axis is many
projects."* Many followers on one project is the opposite shape. Nothing breaks; you are simply off the tuned path.

### Reads scale horizontally; events do not (yet)

The read path is lock-free over an append-only store, so `resolve`/checkout/history/`getChanges` fan out across read
replicas, and replication lag is safe because a replica shows an *older* head, never a wrong one
([../chaos-and-replicas.md](../chaos-and-replicas.md)). But the split is at the **service** level, and the
notification bus is in-process only. A read-service instance over a replica serves `getChanges` fine and will never
learn that a commit happened. **The missing piece for scale-out is the fleet notification transport
(`DbTailNotificationTransport`, a sketch), not the CQRS projection.**

### Two smaller ones

- In-process, `VersioningEngine` takes a per-project write lock on commit (`:82-105`), so resolves on that node
  briefly queue behind a commit. Invisible unless one node both writes and serves heavy reads.
- The snapshot cache is the main read-side lever; watch `vellum_snapshot_cache_hit_ratio` and the *eviction rate*,
  and remember its budget competes with the transient checkout heap above.

## Serving the reads

The applier runs on the SSE reader thread and the reconcile timer; application threads read concurrently. `Project`
implementations are not thread-safe, so the two sides must be separated. Two designs, and the choice is a real one:

| | **Read/write lock** (what `ModelFollower` does) | **Snapshot publish** |
|---|---|---|
| Readers | take a read lock | take nothing — read a `volatile Project` |
| Applier | takes the write lock via an `UpdateGuard` | applies to a `Project.copy()`, then publishes it |
| Cost per commit | none | one model copy |
| Cost per read | one lock acquisition | none |
| Risk | reader/writer contention | copy cost scales with model size |

`ModelFollower` uses a **fair** `ReentrantReadWriteLock` deliberately. With an unfair lock, sustained read load can
starve the applier, and the replica then falls arbitrarily far behind while every read still "succeeds" — the exact
failure this design exists to prevent. Under very heavy read load, prefer snapshot publishing: it removes the
trade-off entirely at the price of one copy per commit, and `Project.copy()` already exists.

Either way, **stamp the answers**. A follower is eventually consistent by construction; `ModelFollower.version()`
lets a consumer say *how* current a reply is instead of implying it is live.

## Two channels, one of them authoritative

Push decides *latency*. The periodic reconcile decides *correctness*. Set the reconcile interval to the staleness
bound you are willing to accept if the push channel stops delivering entirely, and let push do the rest. A failed
reconcile must leave the replica at its last good version — a follower that cleared or failed its model on a
transport blip would convert a latency event into an outage.

This is not theoretical. In the sample's outage scene, the SSE subscription's reconnect backoff was slower than the
250 ms reconcile, so **the safety-net poll is what recovered the replicas**, not the push channel. Pull remaining
authoritative is what made that a non-event.

## The recommended architecture

**Fan out at the edge, not at Vellum.** One follower per application node: check out once, hold the model, tail via
SSE, serve that node's read traffic locally. Vellum then sees *N* long-lived connections and *N* small deltas per
commit, where *N* is your node count — not your request rate. Reads become memory-speed and stop crossing the
network at all.

This is what the RCP workbench already is, minus the editor. The headless version is `AutoUpdater` + `SyncGateway`
+ a `ModelMapper`, which is small precisely because the kit was factored for it.

If consumers are numerous and cannot each hold a model, put a **read tier** in front: read-replica-backed read
services for checkout/history/`getChanges`, writes on the primary, and a small number of followers feeding whatever
cache the consumers actually hit.

```mermaid
flowchart LR
  curator["editing client<br/>(records changes)"] -- commit --> V[("Vellum<br/>version log")]
  V -- "version event (pointer)" --> F1["follower<br/>app node 1"]
  V -- "version event" --> F2["follower<br/>app node 2"]
  V -- "getChanges(base→head)" --> F1
  V -- "getChanges(base→head)" --> F2
  F1 --> R1["local reads<br/>(no network)"]
  F2 --> R2["local reads<br/>(no network)"]
  classDef store fill:#cfe8d4,stroke:#2e7d32,color:#000;
  classDef proc fill:#eef1f5,stroke:#7a869a,color:#000;
  class V store
  class curator,F1,F2,R1,R2 proc
```

## Gaps to close before running this at volume

All three are smaller than building the projection:

1. **Bound and coalesce the per-connection event queues** (`RepositoryHttpServer.connectEvents`) — the design already
   specifies this; the code does not do it.
2. **Set the worker pool and shed cap from an explicit follower budget**, or move the SSE endpoint off the
   pooled-thread model. Today an open stream costs a thread *and* a shedder permit for its whole life.
3. **Build the fleet notification transport** if followers must attach to read replicas. This is the only genuine
   blocker to scaling followers beyond one node's event fan-out.

## When you would actually want the projection

Only if the queries are about *history* rather than *current state*: "every commit that touched element E", "commits
by author A last week", blame, audit. Those are what
[history-audit-projection.md](history-audit-projection.md) answers, and a follower answers none of them. Confirm
which shape the access pattern really has before spending anything.

## The runnable proof

`vellum-sdk-emf-sample` carries both halves:

- **`ModelFollower`** — the follower itself: one checkout, an `AutoUpdater` over the version-event stream, an
  `UpdateGuard` that takes the write lock, a periodic reconcile that swallows transport failures, and a
  `read(Function<Project,T>)` accessor with counters.
- **`ReadOnlyFollowerTour`** — three followers (search indexer, reporting, catalog API) against a real loopback
  server, asserting: replicas converge over push; a read burst causes round-trips bounded by the *reconcile
  cadence* rather than the read count; a commit costs a delta not a model; **reads keep answering after the server
  is stopped outright**, with the version stamp frozen; and the replicas catch back up unaided when it returns.

`ReadOnlyFollowerTourTest` runs it under `mvn test`. A representative transcript:

```
1. Curator shared a 205-element catalog at v0
2. Three followers attached — one checkout each, and that is the last checkout any of them makes
3. Curator committed v1 — all three followers converged over the push channel
4. Served 20203 reads across the three replicas in 59 ms (61000 elements visited); server
   round-trips during the burst: 0 — all of them the background reconcile timer, none of them a read
5. That commit cost each replica 1 operation(s) to apply, against a model of 205 elements
6. Repository stopped.
   Reads kept answering while it was down; every replica still stamps v1 — stale, never wrong
7. Repository back on the same port; curator committed v2 while the followers held a dead stream
8. All three recovered with no intervention and no re-checkout — first to deliver: reconcile
   totals — reads 25209 · server round-trips 7 (pushed 3, reconciles 4, failed while down 1)
```

**~25,000 reads against fewer than ten round-trips** is the asymmetry the pattern exists to produce. The read count
is fixed by the tour; the round-trip count drifts by a couple between runs, because it is set by elapsed time against
the reconcile cadence — which is the point, and is what the burst assertion checks. Timings are from one machine and
are not a performance claim; the *ratio* is the structural property, and the test asserts it.

Which channel wins the recovery race also varies: the reconcile interval is 250 ms and the SSE reconnect backoff is
usually slower, so the safety-net poll typically gets there first. Either outcome is correct — that is what having
two channels, only one of them authoritative, buys.
