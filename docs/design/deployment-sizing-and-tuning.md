# Deployment sizing and tuning

**Audience:** whoever configures a Vellum deployment — connection pools, datastore choice, sync mode.
**Status:** derived from the benchmark suite in `repository-integration-tests`, measured on one machine.

> **Read the numbers as orders of magnitude, the rules as rules.** Every figure here came from a single machine,
> and the throughput figures are noisy enough that the benchmarks report ranges and medians rather than points.
> The *rules* — how connection demand scales, what collapses where — reproduced across four substrates and are
> what this page is for. Anything you plan to size a purchase against, run on your own hardware first; the
> commands are in [verification-map.md](verification-map.md).

This page states rules and thresholds. It deliberately holds almost no raw numbers, because numbers next to a
rule drift out of date and nothing notices. The measurements live in the javadoc of the benchmark that produced
them, cited here by name, and a guard
([`SizingGuideTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/docs/SizingGuideTest.java))
fails the build when the few values this page *does* quote stop matching their source.

---

## 1. Size the connection pool from the concurrent writer count

**The rule: one pooled connection per concurrent writer, and the pool must be strictly larger than that number.**

Connection demand tracks the concurrent writer count and nothing else. Measured across pool size, fleet width
(1–16 nodes), model size (1–5,000 elements), change-package size (1–100 operations) and network distance
(0–10 ms), peak concurrent connections stayed at roughly one per writer in every case. A wider fleet does not
need a bigger pool; a bigger model does not need a bigger pool; a slower network does not need a bigger pool.
**Only more simultaneous writers do.**

The margin matters. On in-memory H2 a pool exactly equal to the writer count still completes, but on every
durable substrate — file-backed H2 in process, H2 in server mode, PostgreSQL — a pool sized at *exactly* the
writer count falls short, because a writer briefly holds a second connection while its first is still open.
Size above the writer count, not at it.

**Why it is a cliff and not a slope.** The commit path nests: `JdbcCommitCoordinator` borrows a connection, opens
a transaction and takes the project's latch row, then the commit body borrows more from the same pool. Below the
boundary throughput is normal; above it the optimistic path stops making progress almost entirely. There is no
gentle degradation to warn you.

*Measured by* `FleetConnectionPoolBenchmarkTest`, `PostgresLatencyBenchmarkTest`.

## 2. Monitor peak connections in use, not pool errors

**The rule: alert on peak-in-use approaching the pool size. Do not rely on pool error counts.**

There is a band — measured at pool 32 and 64 against 100 writers — where the pool reports **zero** borrow
timeouts, zero errors and nothing exhausted, while throughput is down by orders of magnitude. Borrows wait
seconds without ever failing. Every health signal a connection pool exposes looks fine in exactly the range where
the deployment has already fallen over.

Below that band the pool does report failures, and above it everything is clean. It is the middle that is
invisible, and it is the range a deployment drifts into as its user count grows.

*Measured by* `FleetConnectionPoolBenchmarkTest`.

## 3. `WRITE_DELAY=0` on any file-backed H2 — necessary, and not sufficient

**The rule: every `jdbc:h2:file:` URL carries `;WRITE_DELAY=0`.**

H2's MVStore buffers by default. Measured by sending `SIGKILL` to a committing JVM, the default configuration
lost tens of thousands of **acknowledged** commits — roughly the last fraction of a second of work — and a short
run reopened as *"this database is empty"*. At `WRITE_DELAY=0` nothing was lost across repeated runs. It costs
about 19x in raw commit rate.

**What that buys, exactly.** `SIGKILL` kills the process and leaves the kernel running, so the page cache
survives and is flushed afterwards. `WRITE_DELAY=0` gets the bytes to the operating system promptly, which is
what that probe measured and what it proves: **process-crash durability**.

> **It does not survive power loss.** With the store held open — which is how a server runs — H2 issues **no
> `fsync` at all while committing**, at any `WRITE_DELAY`. The setting moves how many bytes reach the OS, not
> whether they reach the disk. Measured against a modelled page cache in
> [`H2PowerLossDurabilityTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/durability/H2PowerLossDurabilityTest.java):
> 21 acknowledged commits, zero forces, and a power cut loses all of them.

So the rule stands and its old justification — *this is correctness, not tuning* — was too strong. Keep
`WRITE_DELAY=0`: it is strictly better than the default and costs nothing you can recover elsewhere. Do not read
it as a durability guarantee against a machine losing power.

**If you need power-loss durability on H2, set `vellum.db.force-writes=true`.** It binds a filesystem that
forces every write, and preserves every acknowledged commit across a cut at **every** write position swept,
where the unforced store loses data at 37 of them — at a cost of about **3.2 fsyncs per commit**. It needs the
`repository-h2` artifact on the classpath (the stock distribution ships it) and **refuses to start without
it**. See [the-forcing-filesystem.md](the-forcing-filesystem.md).

**Budget it as a throughput cost, not a latency one.** That is a correction: this guide previously said "a few
milliseconds of commit latency rather than a throughput hit", reasoning from the sync count alone. Timed on real
hardware by `ForcedWriteCostBenchmarkTest` (`-Dvellum.bench=true`), forced commits run **flat at roughly
900–1,200 a second at every client count**, while the same store unforced runs 2,000–2,600 and scales with
clients. An fsync serializes on the store file, so concurrency stops buying throughput — call it a steady
**~2.4x** whatever your client count. Per-commit latency is the smaller effect (roughly +0.4 ms on a device
whose fsync is 0.25 ms).

**Size it for your disk, not from these numbers.** The sync *count* is the portable part; the milliseconds are
not. Multiply ~3.2 by your device's fsync latency for a commit's floor, and divide your fsync rate by ~3.2 for
its ceiling. On network block storage (0.5–2 ms) that is a ~2–6 ms floor; on a spinning disk (5–10 ms),
~16–32 ms, which is not an interactive workload. A benchmark host whose fsync is far below a millisecond is
very probably not carrying a barrier to physical media, which is the one condition this setting exists for.

This matters more in Vellum than it would elsewhere. The client fsyncs its pending log per record and the suite
carries a whole power-cut torture axis for the client half. A server that acknowledges a commit and then discards
it on a hard stop undoes that from the other end, **and nothing in the client can detect or repair it** — which
is now a measured exposure rather than a hypothetical one.

A guard checks that every file-backed H2 URL written into this repository's documentation carries the parameter.

*Measured by* the crash probe recorded in `FleetConnectionPoolBenchmarkTest#aSingleNodeOnDurableInProcessH2`
(process crash) and `H2PowerLossDurabilityTest` (power loss).

## 4. Choosing a datastore

Costs measured at one fixed configuration, with only the storage changing:

| change | approximate cost |
|---|---|
| in-memory → durable (fsync) | **~28x** |
| in-process → client/server socket, same engine | **~1.3–1.7x** |
| H2 → PostgreSQL, both durable, both over TCP | **~3–4x** |

**Durability dominates and the socket is nearly free.** Choosing between an embedded database and a server-mode
one is not a throughput decision — make it on operability, backup, and who else needs to reach the data.

**The engine comparison's caveat is now closed, and it went the way the caveat feared.** Both engines were set
to their durable mode, but the two guarantees are *not* equal. H2 at `WRITE_DELAY=0` gives process-crash
durability and not power-loss durability — it issues no fsync while committing (§3). PostgreSQL's default
`synchronous_commit` fsyncs WAL before acknowledging.

So **part of that ~3–4x is a guarantee rather than overhead**, and the two columns are not measuring the same
promise. Read the H2 numbers as the price of a weaker guarantee. If a deployment must survive a machine losing
power without losing acknowledged commits, the measured options are PostgreSQL, or an embedded engine that
fsyncs on commit — see [adding-a-backend-database.md](adding-a-backend-database.md), where this measurement was
the deciding one.

*Measured by* `FleetConnectionPoolBenchmarkTest#aFourNodeFleetOnDurableH2InServerMode`.

## 5. Adding nodes buys availability, not commit capacity

**The rule: scale out for redundancy; scale a hot project's throughput some other way.**

Across 1 to 16 nodes with everything else fixed, throughput was flat and connection demand unchanged. All nodes
serialize on the same per-project latch row, so a hot project has a ceiling that fleet width does not raise.
Different projects take different row locks and do proceed in parallel — spreading load across projects is what
scales.

*Measured by* `FleetConnectionPoolBenchmarkTest#theNodeCountAgainstAFixedPoolAndWriterCount`,
`FleetThroughputBenchmarkTest`.

## 6. Batch operations per commit — the only large throughput lever

**The rule: if throughput matters, increase operations per commit before tuning anything else.**

Holding the commit count fixed and raising the payload from 1 to 100 operations per commit raised operations
landed per second by roughly **37x**. A hundredfold larger package costs only about 2.7x the commit rate; the
per-commit overhead — latch, connection borrows, round trips — is amortized across the batch.

Nothing else measured comes close. Under equal retry policy the choice of sync mode is worth nothing measurable
on throughput at all.

*Measured by* `FleetConnectionPoolBenchmarkTest#theChangePackageSizeAgainstAFixedFleet`.

## 7. Choosing between optimistic commit and locked sync

**The rule: choose on behaviour past the pool boundary and on churn, not on throughput.**

Which path is faster depends on the substrate and on model size, and it reverses: locked is slower on small
models, level in the middle, and **faster** on a 5,000-element model and on PostgreSQL at every network distance.
Treat them as equivalent on speed.

They differ in ways that matter more:

- **Past the pool boundary**, the optimistic path stops making progress while the locked path keeps completing.
  Locked sync carried a writer count well above the pool where optimistic could not. If your writer count is
  unpredictable, or can exceed what the pool was sized for, the locked path is the one that degrades gracefully.
- **Stale-base churn** is 45–60% of optimistic attempts on a contended project, and **zero** under the lock — a
  writer holding the lock cannot have head move underneath it.
- **The cost of the lock** is contention to acquire it: refusals grow steeply with writer count, and each refused
  client waits and retries.

*Measured by* `HundredClientContentionBenchmarkTest`, `FleetConnectionPoolBenchmarkTest`,
`PostgresLatencyBenchmarkTest`.

## 8. The sync lock's lease

The `sync` lock is leased for **30 seconds** (`vellum.sync.lock-lease`). A sync that outlives its lease loses the
project to the next caller and is refused at commit, having done its merge work for nothing.

**A live holder now renews.** Both clients heartbeat the lease every 10 seconds for as long as the critical
section runs, so an honest-but-slow sync keeps the project instead of losing it at an arbitrary wall-clock
boundary. Renewal continues a tenure and cannot resurrect one: the server requires the same token id, the same
owner, and a lease that has not already lapsed. That is why it is a heartbeat rather than a single extension at
the end — by then the lease is gone and the server refuses to revive it. See
[the lease-renewal note](lease-renewal.md) for the mechanism and the operational picture.

**Measured, the lease is not the constraint.** The longest observed *hold* was well under a second even at 5,000
elements with 100 clients contending — hundreds of times inside the lease. What a user waits for is the queue in
front of the lock, not the lock itself. Renewal is therefore insurance against a tail, not a routine cost: an
ordinary sync finishes long before the first heartbeat is due and pays only for scheduling and cancelling one
timer.

Two things to know anyway: acquisition **never blocks** (a contender is refused immediately and must back off,
so there is no queue and no fairness guarantee), and a client that re-acquires — or now that renews — can extend
its hold indefinitely, so an enabled rate limiter is what bounds a misbehaving client. The failure mode when a
lease does expire is safe — the slow client is refused, never two writers — and it is named rather than guessed
at: inside its own lock a client *is* the owner, so a `LOCKED` refusal there has exactly one cause, and it
surfaces as `SyncLeaseExpiredException` (browser: `LeaseExpiredError`) carrying how long the section ran.

*Measured by* `HundredClientContentionBenchmarkTest`.

---

## Reproducing any of this

Commands and gates are listed in [verification-map.md](verification-map.md). In outline: the in-memory and
durable-H2 benchmarks run under `-Dvellum.bench=true`; the PostgreSQL benchmarks additionally need a server named
by `-Dvellum.pg.url` and the `postgres-it` profile.

Before trusting a benchmark that surprises you — your own or one of these — read
[benchmark-harness-failure-shapes.md](benchmark-harness-failure-shapes.md). Every wrong conclusion this suite
produced came from the harness rather than the system, and the shapes are catalogued there.
