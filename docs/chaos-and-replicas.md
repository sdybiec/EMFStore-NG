# Chaos / fault injection & read replicas

PROD-15 adds a deterministic fault-injection harness for verifying Vellum degrades correctly under
dependency failures, and documents the read-replica topology for scaling the lock-free read path.

## Fault injection

[`FaultInjectingPersistenceProvider`](../repository-server/src/main/java/com/humanfactor/emf/repository/chaos/FaultInjectingPersistenceProvider.java)
is a `PersistenceProvider` decorator that arms a countdown of failures on the read or write path and throws a
`PersistenceException` for each — a flaky/failed datastore, reproducibly. Use it in CI (or a staging chaos
run) to assert the behaviors that matter:

```java
FaultInjectingPersistenceProvider flaky = new FaultInjectingPersistenceProvider(store);
flaky.failNextWrites(2);   // the next two appends fail, then recover
flaky.failNextReads(1);    // the next read fails
```

`ChaosFaultInjectionTest` proves, under injected faults:

- **a failed commit leaves no partial state** — the append fails, the commit throws, and the branch head does
  **not** move (the coordinator's critical section either completes or it doesn't);
- **a read failure is surfaced, not corrupting** — a failed checkout throws; the next one succeeds against an
  intact store;
- **the PROD-12 `Retry` recovers a transient blip** — two injected failures then success, wrapped in a retry;
- **the PROD-12 `CircuitBreaker` trips under a sustained outage** — after the threshold it opens and fails
  fast, sparing the sick datastore.

The same decorator pattern extends to the keyring/HSM (wrap `TenantKeyring`) and, at the process level, to
node kills and network partitions in a staging harness (kill a pod, partition the DB) — the assertions are
the same: correct degradation, no corruption, fail-closed crypto.

## Read replicas — scaling the lock-free read path

Vellum's read path — `resolve` / checkout / history / getChanges — is **lock-free** over an append-only
store, so it scales horizontally across replicas. The topology:

```
        writes (serialized by the commit coordinator)          reads (lock-free, fan out)
clients ───────────────▶  write service ──▶ PRIMARY ══replication══▶ REPLICA ◀── read service ◀─── clients
```

- **Writes** go to a service over the **primary**. The commit path does *strongly consistent* reads (it must
  read the current branch head from the primary to run the optimistic base check), so writes are not split
  off to a replica.
- **Reads** — checkout/history/getChanges — are served by separate **read-only** services over **replicas**
  that trail the primary by the datastore's replication lag.

**The split is at the service level, not the storage seam.** A blanket read-router under the provider would
wrongly send the commit's own internal reads to a lagging replica; instead, route *client read traffic* to
read-service instances (a read-only Deployment + Service, or a read endpoint) and keep the write path on the
primary. `ReadReplicaRoutingTest` demonstrates the topology end to end (replication simulated with
`StoreBackup` — the append-only "copy a log" model).

### Replication lag is safe here

Because the store is append-only, a replica never shows a *wrong* value — only a slightly older head. That
makes replicas ideal for history browsing, diffing, mining, and analytics. A client that must **read its own
just-committed write** should read from the primary (or wait for the version id to appear on the replica);
everything else tolerates the lag.

### Sizing

- Read replicas scale checkout/history throughput linearly — add replicas for read-heavy fleets.
- Writes do **not** scale with replicas; they are bounded by the per-project commit ceiling
  ([capacity.md](capacity.md)). Replicas relieve the primary of read load so it can spend its capacity on
  commits.

## Game-day catalog

The [Component Failure Impact Analysis](resilience.md#component-failure-impact-analysis-cfia) predicts, for every component, how each vital
service degrades when it fails. A prediction is only worth as much as the exercise that confirms it, so each
CFIA row names a **game-day** — a repeatable fault-injection scenario with a hypothesis and a pass
criterion. The stable IDs below are the referents for the `GD-*` chips in that matrix; grep this file for an
ID to find the scenario it points at.

Each scenario states its **hypothesis** (the CFIA-predicted impact it is confirming), its **injection**
(how the fault is armed — the in-process harness above, a keyring/HSM wrap, or a staging process/network
fault), and its **pass criterion** (what "degraded correctly, no corruption" means for that component).
The detection signal each scenario should also confirm fires is listed per component in
[slos-and-alerting.md](slos-and-alerting.md).

### Infrastructure

| Game-day | Target | Hypothesis | Injection | Pass criterion |
| --- | --- | --- | --- | --- |
| **GD-DS-FAILOVER** | Shared JDBC datastore | Global outage on commit + read; connected clients queue locally | Kill the primary mid-commit, then promote the replica (the topology above) | Head does not move on the failed commit (no partial state); reads resume on the promoted replica within the RTO target; measured RPO ≤ target ([backup-restore-dr.md](backup-restore-dr.md)); opened offline clients keep committing to OPFS and sync after promotion |
| **GD-BLOB-OUT** | Blob store | Scoped degrade — model commits/reads succeed, blob content unavailable | Mount the blob backend read-only (or wrap it to throw on write) | Metadata-only commits succeed; blob checkout returns metadata without content; no history corruption; blob write-error alert fires |
| **GD-HSM-OUT** | HSM / key service | Global common-mode outage on encrypt (commit) + decrypt (checkout); auth unaffected | Wrap `TenantKeyring` to throw on wrap/unwrap (the decorator pattern noted above) | Crypto **fails closed** — no plaintext is written or served — and the codec decrypt-failure alert fires; nothing fails open; recovery on HSM return needs no data repair |
| **GD-IDP-OUT** | External IdP (LDAP/OIDC) | New logins fail (degraded); existing sessions keep working | Black-hole the IdP endpoint in staging | Sessions in `JdbcSessionStore` keep committing/reading; the `ldap,local` break-glass chain admits a local operator; login error-rate alert fires |
| **GD-NODE-KILL** | Server node / process | Total outage single-node; degraded capacity behind replicas | `SIGKILL` a node under load in staging | Behind a load balancer, in-flight requests retry and succeed elsewhere while the node drains; no request is served partial state; capacity dip recovers within SLO |
| **GD-LB-FAILOVER** | Load balancer / ingress | Global outage — nothing reaches the fleet | Drop the active LB / ingress in staging | Health-checked failover (or DNS backstop) restores external reachability within the probe-recovery target; the synthetic external probe catches the gap |

### Logical services

| Game-day | Target | Hypothesis | Injection | Pass criterion |
| --- | --- | --- | --- | --- |
| **GD-COORD-WEDGE** | Commit coordinator | One project's writes serialize and time out; other projects unaffected | Hold a project's advisory lock / stall its critical section | Blast stays scoped to the one project; callers time out cleanly (no indefinite hang); the watchdog breaks the abandoned lock; other projects commit normally; lock-wait alert fires |
| **GD-SESS-FLUSH** | `JdbcSessionStore` | Mass logout — authenticated requests 401 until re-auth | Invalidate / flush the session table | Re-auth is graceful and bounded (not a hard wall); no history is touched; the "401 on valid credentials" alert fires |
| **GD-CONTRACT** | RepositoryService facade | Any request path can surface a fault; an authz regression is a security blast | Ship a seeded authz/contract regression to a canary | Contract tests and the authz-decision audit catch it before fleet rollout; rollback restores correct behavior; no over-broad grant reaches production |
| **GD-CANARY** | VersioningEngine | A merge/versioning defect ships to every node (common-mode by code) | Deploy a canary carrying a divergence and run it against the merge-parity oracle | The divergence oracle flags the bad version before fleet-wide rollout; append-only history makes the affected versions recoverable; rollback is fast |
| **GD-RL-STORM** | Rate limiter / load shedder | Degrade under load; a fail-open removes protection, a fail-closed manufactures an outage | Drive a traffic storm past the configured limit | The system **sheds** load rather than collapsing; the admin port stays reachable (isolation holds); both fail-open and fail-closed paths behave as configured; shed-rate alert fires |
| **GD-CACHE-COLD** | SnapshotCache | Performance-only degrade — checkout replays from the store | Evict / cold-start the cache under read load | Checkout stays correct, only slower; latency degrades within SLO and never errors; DB read-amplification alert bounds the blast |
| **GD-SSE-DROP** | SseCommitNotifier | Live updates stop; edits continue (best-effort realtime) | Drop the version-event SSE stream | Clients fall back to polling head and keep editing; no data lost; the reconnect-storm alert does not trip a cascade |
| **GD-PRESENCE-DROP** | PresenceHub | "Also here"/cursors vanish; core edit loop untouched | Kill the presence WebSocket hub / stall the relay | Commit, checkout, and auth are unaffected; the UI degrades to no-presence cleanly; presence never blocks editing |

### Human & process

| Game-day | Target | Hypothesis | Injection | Pass criterion |
| --- | --- | --- | --- | --- |
| **GD-KEY-CEREMONY** | Key custodian | A key event can't proceed without the custodian (latent human SPOF) | Run a rotation/recovery drill **without** the primary custodian present | M-of-N custody (quorum / split key) completes the ceremony; no single person is required; expiry alerting gave lead time |
| **GD-RESTORE** | Backup / restore readiness | Without a proven restore, the datastore SPOF has no bounded recovery | Timed point-in-time restore into a clean environment | Restore succeeds and publishes a **measured RTO/RPO** ([backup-restore-dr.md](backup-restore-dr.md)); backup freshness monitoring confirmed current |
| **GD-GAMEDAY** | On-call / operator | On-call latency multiplies every component's MTTR | Unannounced game-day firing one scenario above | Detection-to-mitigation meets the MTTR target; primary/secondary paging both engage; the runbook for that scenario is current |

The datastore-level scenarios run today against the in-process harness: `ChaosFaultInjectionTest` already
exercises the GD-DS-FAILOVER **partial-state** assertion (a failed commit does not move the head) and the
transient-blip **recovery** assertions (`Retry` rides two failures, the `CircuitBreaker` trips under a
sustained outage), and `ReadReplicaRoutingTest` stands up the promotion topology GD-DS-FAILOVER depends on.
GD-HSM-OUT extends the same decorator pattern to `TenantKeyring`. The process- and network-level scenarios
(GD-NODE-KILL, GD-LB-FAILOVER, GD-IDP-OUT, GD-RL-STORM) run in a staging chaos harness, not JUnit, but assert
the same three things: correct degradation, no corruption, fail-closed crypto.

### Pairwise game-days

The single-component scenarios above assume each countermeasure is available when its component fails. The
[pairwise pass](resilience.md#pairwise-pass--where-two-failures-compound) shows that assumption is exactly
where availability leaks: the dangerous cases are the pairs where a failure lands *together with the failure
of its own mitigation*, where two components share one root cause, or where the first failure's load tips the
second over. These game-days inject the sharpest of those couplings — each fires **two** faults at once and
asserts the compound stays bounded.

| Game-day | Pair | Hypothesis | Injection | Pass criterion |
| --- | --- | --- | --- | --- |
| **GD-PAIR-NOFAILOVER** | Datastore × failover path | Killing the primary is only recoverable if the replica/backup is healthy | Kill the primary while the replica is artificially lagged **and** the latest backup is marked stale | The failover path's *own* failure is detected and paged — recovery is never silently assumed; the operator is driven to the tested restore (GD-RESTORE), not a dead replica |
| **GD-PAIR-IDP-SESS** | External IdP × `JdbcSessionStore` | IdP-out is survivable only because existing sessions live on — remove both and all auth is gone | Black-hole the IdP **and** flush the session table together | The `ldap,local` break-glass chain is reachable and admits a local operator — the auth floor holds when both the IdP and live sessions are gone |
| **GD-PAIR-CAP-SHED** | Node loss × shedder fail-open | Reduced capacity with no load-shedding is a metastable collapse, not a dip | `SIGKILL` a node under load **with the shedder forced fail-open** | The system does **not** enter metastable collapse — either the shedder is proven to fail *closed*, or the drill demonstrates why fail-open is unacceptable; the admin port stays reachable throughout |
| **GD-PAIR-HSM-CUSTODY** | HSM × key custodian | HSM recovery that needs a ceremony stalls if the custodian is also unavailable | Run GD-HSM-OUT recovery **without** the primary custodian (composes with GD-KEY-CEREMONY) | M-of-N custody completes the recovery ceremony; the crypto stop is bounded by the quorum's response, not one person's availability |

These compose the single-component injections rather than introducing new machinery: GD-PAIR-NOFAILOVER
layers a lag/stale-backup condition onto GD-DS-FAILOVER, GD-PAIR-CAP-SHED runs GD-NODE-KILL with GD-RL-STORM's
shedder forced open, and GD-PAIR-HSM-CUSTODY runs GD-HSM-OUT recovery under GD-KEY-CEREMONY's
custodian-absent condition. The compound pass criterion is always the same shape as the single-component one
— bounded blast, no corruption, fail-closed crypto — held under *two* simultaneous faults instead of one.
