# Diagnosing performance & scaling — symptom → signal → fix

Start from what you observe, read the **discriminating signal** that separates the likely causes, then
follow it to the subsystem and its runbook. This is the router; the model behind it — the request
lifecycles, the cost model, and the seam catalog — is in [server-internals.md](server-internals.md). Signals
are the `vellum_*` metrics (§13.3.1) and tracing spans on `/metrics`; each symptom names the §14.9 benchmark
that reproduces it offline.

## Quick reference

| Symptom | First signal to read | Likely cause | Runbook |
|---|---|---|---|
| Slow checkout / resolve | `vellum_resolve_replay_depth`, `snapshot_cache_hit_ratio` | deep replay (wide interval) or cache miss | [snapshot-cache](snapshot-cache.md) · `SnapshotPolicyCurve` |
| Slow / low-throughput commits | `commit.*` spans, `staleBaseRejectionRatio` | critical-section ceiling or contention | [capacity](capacity.md) · `CommitCeiling` |
| Rising commit rejections | `staleBaseRejectionRatio`, `lock_acquires_rejected_total` | optimistic contention on a hot head | [server-internals](server-internals.md) |
| OOM / high heap | heap vs `cache_resident_bytes`, concurrency | transient checkouts or over-sized cache | [capacity](capacity.md) · `TransientHeapConcurrency` |
| Low cache hit ratio | `resident_bytes` vs budget, `reuse_distance_bytes` | thrash vs no-reuse | [snapshot-cache](snapshot-cache.md) |
| Adding nodes ≠ more throughput | per-node vs aggregate commit rate | per-project serialization ceiling | [capacity](capacity.md) · `FleetThroughput` |
| Slow sync for remote clients | operation latency vs RTT | round-trip tax (round-trips × RTT) | `HighLatencyTransport` |
| Slow update after being offline | `getChanges` span duration | long-divergence merge cost | `LongDivergenceMerge` |
| Every commit slow with many watchers | subscriber count vs commit latency | inline notification fan-out | `NotificationFanout` |
| Storage growing unbounded | version count, storage size | no retention / snapshot spacing | [retention](retention.md) |
| Gradual slowdown / GC pauses | heap over uptime | in-memory provider retains all history | `RetainedHeapByProvider` |

## Discriminating the multi-cause symptoms

The symptoms above with more than one cause need one more signal to disambiguate.

### Slow checkout / resolve

```
vellum_resolve_replay_depth high?
├─ yes → snapshot interval too wide → the replay dominates.
│        Tighten the interval (SnapshotPolicy), or check it is snapshotting at all.  [SnapshotPolicyCurve]
└─ no  → snapshot_cache_hit_ratio low?
         ├─ yes → cache miss → decode/read dominates → size the cache (snapshot-cache.md).
         └─ no  → the model itself is large → resolve is O(model); consider partitioning (§14.4).
```

### Slow / low-throughput commits

```
commit.criticalSection span ≫ commit.validate + commit.append + commit.audit?
├─ yes → contention for the per-project critical section (single-writer).
│        staleBaseRejectionRatio high?  yes → many clients on one hot head → locked sync / finer branching.
│                                       no  → serialization ceiling reached → spread load across projects, not nodes.  [FleetThroughput]
└─ no  → commit.validate high → validate resolves the base → this is a resolve-cost problem (above).
         commit.append high → snapshot creation on this commit → widen the interval.
         commit.audit high → a FLAG-posture conformance validation, inside the critical section and therefore
                             serializing every other writer on the project. It resolves the base, so the same
                             resolve-cost reasoning applies. Two cheaper answers before posture OFF:
                             withAsyncConformanceAudit moves it to its own conformance.audit span off the
                             commit path entirely, and a project whose first commit after a restart is always
                             slow was the in-heap conformance marker, now durable (§14.1).  [ADR 0019]
         commit.audit present on EVERY commit of a node that HAS an audit attached → it is permanently in
                             back-pressure: the per-project queue is full or the executor is refusing work.
                             vellum_commit_conformance_audit_backpressure_total is rising and the audit is
                             asynchronous in name only. Size the executor; do not enlarge the queue, which
                             only widens the window in which a clean report means nothing.  [ADR 0019]
```

### OOM / high heap

```
Which pool? (server-internals.md memory model)
├─ heap tracks history length, steady concurrency → RETAINED: in-memory provider holds all history →
│   move to JDBC + cache, or apply retention.  [RetainedHeapByProvider]
├─ heap spikes with concurrent checkouts → TRANSIENT: concurrent in-flight checkouts × model size →
│   bound with a checkout semaphore / admission; partitioned checkout relaxes it.  [TransientHeapConcurrency]
└─ cache_resident_bytes near the budget and large → CACHE over-provisioned, starving the transient pool →
    shrink the budget (resize) to leave headroom.  [snapshot-cache.md]
```

`cache_resident_bytes` is a **lower bound** on what the cache holds: every entry is weighed at its blob's
length and retains **1.10–1.36×** that, the margin being the offset index
(`HowMuchBiggerAGraphIsThanItsBlobTest`). Add a tenth before comparing it with `-Xmx`.

**Two configurations are out by an order of magnitude instead**, because their reads still materialise the
project: the store's `withEagerSnapshotReads()` opt-out, and `vellum.store.reencode-on-read` while a format
migration is in flight. There, a decoded entry retains **7.9–10.7×** its recorded weight — so the cache can be
the OOM's cause while this gauge reads at a tenth of the heap. Check those two before trusting the gauge, and
see [snapshot-cache.md](snapshot-cache.md) for the measurement.

### Low cache hit ratio

```
cache_resident_bytes pinned at the budget?
├─ yes → evictions_total rising (≈ miss rate) AND reuse_distance mass in (budget, 8×budget]
│        → UNDERSIZED (thrash) → grow the budget (resize).
└─ no  → cold_accesses_total dominates the reuse-distance histogram
         → NO REUSE (scan/mining workload) → the cache can't help; don't grow it, consider bypass.
```
(Full detail in [snapshot-cache.md](snapshot-cache.md).)

### Adding nodes doesn't add throughput

```
Compare hot-project vs spread throughput (FleetThroughput):
├─ one hot project flat as nodes grow, retries/commit climbing → the per-project serialization ceiling is
│   the limit; more nodes add retry tax, not capacity → partition the work across projects.
└─ spread (one project per client) scales → the deployment is routing everyone to one branch → spread load.
```

## Confirm offline, then fix

Every symptom above maps to a §14.9 benchmark that reproduces it deterministically on a representative
model, so a hypothesis can be checked before changing production config: run the named benchmark with
`-Dvellum.bench=true` (see the [benchmark suite](EMFStore-NG-Specification.md#149-performance--concurrency-benchmarks)),
confirm the signal moves as the model predicts, then apply the fix from the runbook and watch the same signal
in production.
