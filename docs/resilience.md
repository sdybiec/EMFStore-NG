# Resilience: retry, circuit breakers, TLS rotation, pool tuning

Vellum's dependencies — the shared DB, the keyring/HSM — can blip. PROD-12 adds the primitives to ride out a
transient failure, shed load off a sick backend, rotate a TLS cert without downtime, and size the connection
pool. All in a JDK-only `resilience` package.

## Retry with backoff — transient failures

[`Retry`](../repository-core/src/main/java/com/humanfactor/emf/repository/resilience/Retry.java) retries a **transient**
failure with exponential backoff, up to a bound. A `retryOn` predicate decides what is transient — a dropped
connection, a momentary timeout — and anything else is rethrown at once.

```java
Retry dbRetry = new Retry(4, 50, 2_000, e -> e instanceof SQLTransientException);
Version v = dbRetry.call(() -> provider.version(projectId, id));
```

**Crypto stays fail-closed.** Retrying a keyring/HSM *reachability* blip is fine; a wrong-key or denied-open
is **not** transient. Keep it out of `retryOn`, so a decrypt failure is a fast, honest error — never retried
into a bypass.

## Circuit breaker — shed load off a sick dependency

[`CircuitBreaker`](../repository-core/src/main/java/com/humanfactor/emf/repository/resilience/CircuitBreaker.java) trips after
N consecutive failures: it **opens** and fails fast (`CircuitOpenException`) for a cooldown, so a failing
backend is not hammered and callers get an immediate error instead of piling onto timeouts. After the
cooldown it goes **half-open** for one trial — success **closes** it, failure re-**opens** it.

```java
CircuitBreaker hsm = new CircuitBreaker("hsm", 5, 10_000);
byte[] sealed = hsm.call(() -> keyring.cipherFor(tenant).seal(bytes));
```

An open breaker **never fabricates a result** — wrapping a crypto call preserves fail-closed: repeated HSM
failures make calls fail fast, never bypass the cipher. Compose the two — retry inside a breaker — so a
handful of transient blips are absorbed, but a sustained outage trips the breaker rather than retrying
forever.

## TLS certificate rotation without downtime

[`ReloadableSslContext`](../repository-core/src/main/java/com/humanfactor/emf/repository/resilience/ReloadableSslContext.java)
holds a hot-swappable `SSLContext`. The HTTPS server binds a configurator that reads the **live** context on
every new handshake, so rotating a cert is a `reload` — no restart, existing connections finish undisturbed.

```java
ReloadableSslContext tls = new ReloadableSslContext(Tls.fromKeyStore(keystore, password));
RepositoryHttpServer server = new RepositoryHttpServer(secured, sessions, 8443, tls, 0).start();

// later — cert renewed on disk:
tls.reload(Tls.fromKeyStore(renewedKeystore, password));   // next connections present the new cert
```

`TlsRotationTest` drives this against a live server: serve over TLS, `reload`, and the server keeps serving
on the new context. Wire `reload` to a filesystem watch or an admin endpoint so a renewed cert (Let's
Encrypt, an internal CA leaf) rolls out fleet-wide with no downtime.

## Connection-pool sizing & health

The `JdbcPersistenceProvider` and the `Jdbc*` coordination stores take any `DataSource`, so pooling is a
deployer choice (HikariCP is the usual pick). Guidance:

- **Size** the pool for `min(db max_connections / nodes, cpu-bound concurrency)`. The commit critical section
  is serialized per project by the coordinator, so commit throughput is bounded by latch contention, not raw
  pool size — oversizing just queues on the DB. Start around `2 × cores` per node and tune from the
  `commit.criticalSection` latency metric (PROD-08).
- **Validate** connections (a lightweight `SELECT 1` / `isValid`) so a pooled-but-dead connection after a DB
  failover is discarded, not handed to a commit. Pair with the `db` readiness probe (PROD-04): a pool that
  cannot get a live connection makes `/readyz` fail, pulling the node from rotation.
- **Bound** wait time (`connectionTimeout`) and wrap DB calls in `Retry` + a `CircuitBreaker` so a pool
  exhaustion or DB blip degrades to fast failures the orchestrator can act on, not hung threads.

## Where these plug in

- **DB** — wrap `PersistenceProvider` / `Jdbc*` store calls in `Retry` (transient SQL) + a per-node
  `CircuitBreaker`; surface breaker-open as a `db` readiness failure.
- **Keyring / HSM** — wrap reachability in `Retry` + `CircuitBreaker`, **excluding** key-denial from
  `retryOn`; surface breaker-open as a `keyring` readiness failure. Fail-closed throughout.
- **TLS** — `ReloadableSslContext` for zero-downtime cert rotation.

## Component Failure Impact Analysis (CFIA)

The retry/breaker/pool patterns above harden individual dependencies; **CFIA** is the structured pass that
asks, component by component, *what breaks and how badly* — and whether each countermeasure is actually
earned. It is single-component availability analysis: assume one component fails in isolation and score its
impact on each **vital service** — commit/sync, checkout/read, auth/login, realtime, admin/ops.

The three things it buys us:

- **Map the blast radius.** For every component, which vital services go to **outage**, which merely
  **degrade**, and which are untouched. The offline-first browser tier ([ADR 0015](adr/0015-vellum-in-the-browser-offline-first-spas.md))
  is a severity reducer here — for a connected-then-disconnected client it turns several write-path outages
  into a local OPFS queue — but it introduces its own *per-user* single points (the OPFS single-writer lock,
  the desktop loopback sidecar).
- **Identify single points of failure.** The hard SPOFs the analysis surfaces are the shared **JDBC
  datastore** (the deepest point — history, sessions, and user records behind one seam), the **HSM / key
  service** (a global common-mode dependency for encrypt-at-rest), the **load balancer** and a single
  **server node**, and two *human* SPOFs — a sole **key custodian** and an unrehearsed **restore**. Scoped
  or correlated single points include the per-project **commit coordinator** (a stuck advisory lock blocks
  one project's writes) and the **`JdbcSessionStore`**, which shares the datastore and so can fail with it.
- **Justify countermeasures.** Each SPOF earns a specific mitigation — replica promotion + tested PITR for
  the datastore, an HA HSM that fails closed with a loud alert, replicas behind a health-checked LB,
  M-of-N key custody, decoupled session storage — and each mitigation is only credible once a **game-day**
  has confirmed it.

That last point is the wiring: every CFIA prediction names a game-day whose ID resolves to a concrete
scenario, hypothesis, and pass criterion in the
[game-day catalog](chaos-and-replicas.md#game-day-catalog). Detection signals per component live in
[slos-and-alerting.md](slos-and-alerting.md); recovery targets (RTO/RPO) in
[backup-restore-dr.md](backup-restore-dr.md).

### Pairwise pass — where two failures compound

Single-component CFIA scores each failure in isolation. The pairwise pass asks the harder question: which
*two* simultaneous failures produce an impact worse than the sum of their parts? Most pairs don't — two
unrelated degradations stay two degradations, and the full N×N grid is mostly empty. The dangerous cells
cluster around three mechanisms, and each is a specific coupling to design out:

1. **The mitigation *is* the second component.** A single-component score quietly assumes the countermeasure
   is available — but the countermeasure is itself a component that can be down. Losing the datastore is
   "recoverable" only if the replica is caught up and the backup restores; losing the HSM is "survivable"
   only while the data-key cache hasn't expired; losing a node is "a capacity dip" only while the redundancy
   it leans on still exists.
2. **Common mode — the pair isn't independent.** Two components can share one root cause and fail together,
   so the availability math must **not** multiply their probabilities as if independent. The
   `JdbcSessionStore` shares the primary datastore, so one DB outage is simultaneously a data outage *and* a
   mass logout. The HSM sits on every tenant's crypto path, so its loss is every tenant at once. A defective
   `VersioningEngine` deploy is one bug across every node.
3. **Cascade — the first failure's load tips the second over.** A degradation that is harmless alone becomes
   a trigger under reduced capacity: an SSE drop sends every client to polling *exactly* when a lost node has
   cut read capacity; a wedged commit coordinator plus aggressive client retries amplifies load; a node loss
   with the shedder failed open is the classic metastable collapse.

| Pair | Single-component view | Compounded impact | Coupling to break |
| --- | --- | --- | --- |
| **Datastore × replica-lag / stale backup** | Datastore outage is "recoverable" | Failover has no healthy target — recovery becomes **unbounded** | Monitor replication lag + backup freshness as first-class SLOs; prove restore (**GD-RESTORE**), so the recovery path's own health is watched, not assumed |
| **HSM × data-key-cache expiry** | HSM blip ridden out by cached keys | Cache lapses mid-outage → hard **fail-closed crypto stop** on commit + checkout | Size the key-cache TTL above the realistic HSM MTTR; alert on cache age approaching TTL |
| **Server node × LB / second node** | One node lost = capacity dip behind replicas | Redundancy exhausted → **total outage** | N+2 capacity across AZ/fault domains; cap concurrent drains during deploys so a rollout never spends the last spare |
| **External IdP × `JdbcSessionStore`** | IdP out = new logins fail (degraded) | Existing sessions gone *and* no new logins → **all-auth outage** | The `ldap,local` break-glass chain is the floor; keep session storage in a failure domain separate from IdP availability |
| **HSM × key custodian** | HSM recovery is a runbook step | The recovery ceremony needs a custodian who is also unavailable → **unbounded** | M-of-N custody (quorum / split key) so recovery never waits on one person |
| **Node loss × rate-limiter fail-open** | Node loss handled by retry-elsewhere | Half capacity with **no shedding** → metastable overload, whole-fleet collapse | The shedder must fail **closed** and shed *before* headroom is gone; test the fail-open path explicitly (**GD-RL-STORM**) |
| **SSE drop × reduced capacity** | SSE drop = clients poll (best-effort) | Every client polls head just as capacity is short → self-inflicted read storm | Cap poll fan-out with jittered backoff; serve head from read replicas so the fallback load lands off the primary |

Two forces cross-cut every pair. The **offline-first tier** is a reducer — a connected-then-disconnected
client rides out several of these write-path compounds on its local OPFS queue — and the **human multiplier**
is an amplifier: slow on-call turns any bounded compound into an SLO breach, which is why on-call latency is
itself a scored component. The pairwise game-days that exercise the sharpest of these couplings live in the
[game-day catalog](chaos-and-replicas.md#pairwise-game-days); quantified RTO/RPO per SPOF is the natural
next iteration.
