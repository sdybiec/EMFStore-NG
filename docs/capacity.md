# Capacity, load-shedding & autoscaling

PROD-14 adds the node-wide overload protection and the signals to scale a Vellum fleet, and documents the one
hard throughput ceiling the architecture imposes.

## Load-shedding — protect the node from a flood

The per-caller [`RateLimiter`](../repository-core/src/main/java/com/humanfactor/emf/repository/protocol/RateLimiter.java)
bounds a *caller's rate*; the [`LoadShedder`](../repository-core/src/main/java/com/humanfactor/emf/repository/protocol/LoadShedder.java)
bounds the *node's total in-flight work*, regardless of who sent it. Once `maxConcurrent` requests are in
flight, further requests are **shed fast with `503` at admission** rather than queued — a connection flood or
a slow-dependency backup then cannot exhaust the worker pool and take the node down. The client retries
(another node, or after a moment); the node stays responsive.

```java
new RepositoryHttpServer(secured, sessions, 8443, tls)
        .withRateLimiter(new RateLimiter(100, 1_000))   // per-caller rate
        .withLoadShedder(new LoadShedder(256))          // node-wide concurrency cap
        .start();
```

Set `maxConcurrent` from the worker-pool size and downstream capacity — high enough to use the node,
low enough to shed before threads or DB connections are exhausted. Shedding at admission is O(1) and
happens before routing or authentication.

## Autoscaling signals

The shedder's counters are exported on `/metrics`:

| Metric | Meaning | Autoscaling use |
|---|---|---|
| `vellum_inflight_requests` | requests in flight now | scale on sustained high in-flight |
| `vellum_inflight_capacity` | the shed cap | the denominator |
| `vellum_saturation_ratio` | in-flight / cap, `[0,1]` | **the HPA target** — e.g. scale to keep p95 saturation < 0.7 |
| `vellum_load_shed_total` | requests shed since start | a non-zero *rate* means already over capacity — scale out now |

Pair these with the PROD-08 latency metrics: rising `commit` p99 with rising saturation is the signal to add
nodes; rising p99 at *low* saturation points at a downstream (DB/keyring) problem instead, not headcount.

## The per-project commit-serialization ceiling

Vellum serializes commits **per project** through the commit coordinator (single-writer per project —
`LocalCommitCoordinator` in one JVM, `JdbcCommitCoordinator` fleet-wide). This is what makes optimistic
commit correct, and it means:

> **Concurrent writers to one project cannot exceed the throughput of a sequential commit stream for that
> project.** Adding nodes scales *across* projects, not *within* one hot project.

`CommitCeilingBenchmarkTest` measures that sequential ceiling. On the in-memory reference store it runs in the
tens of thousands of commits/s; a JDBC-backed fleet is bounded by the coordinator's `SELECT … FOR UPDATE`
round-trip and the append latency — typically hundreds to low-thousands of commits/s per project. Measure it
against your datastore and treat it as the hot-project limit.

**Mitigations for a genuinely hot project:**

- **Branch to spread writers** — independent branches commit independently; only same-branch head contention
  serializes.
- **Batch** — fold many edits into one change package; the ceiling is commits/s, not operations/s.
- **Shard the model** across projects where the domain allows — cross-project commits do not contend.

The read path has no such ceiling: `resolve`/checkout are lock-free and scale horizontally (see the
read-replica story in [chaos & replicas](design/production-readiness-checklist.md), PROD-15).
