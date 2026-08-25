# Resilience: retry, circuit breakers, TLS rotation, pool tuning

Vellum's dependencies — the shared DB, the keyring/HSM — can blip. PROD-12 adds the primitives to ride out a
transient failure, shed load off a sick backend, rotate a TLS cert without downtime, and size the connection
pool. All in a JDK-only `resilience` package.

## Retry with backoff — transient failures

[`Retry`](../src/main/java/com/humanfactor/emf/repository/resilience/Retry.java) retries a **transient**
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

[`CircuitBreaker`](../src/main/java/com/humanfactor/emf/repository/resilience/CircuitBreaker.java) trips after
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

[`ReloadableSslContext`](../src/main/java/com/humanfactor/emf/repository/resilience/ReloadableSslContext.java)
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
[backup-restore-dr.md](backup-restore-dr.md). A pairwise pass (which two simultaneous failures compound)
and quantified RTO/RPO per SPOF are the natural next iterations.
