# Chaos / fault injection & read replicas

PROD-15 adds a deterministic fault-injection harness for verifying Vellum degrades correctly under
dependency failures, and documents the read-replica topology for scaling the lock-free read path.

## Fault injection

[`FaultInjectingPersistenceProvider`](../src/main/java/com/humanfactor/emf/repository/chaos/FaultInjectingPersistenceProvider.java)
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
