# Health, readiness & node drain

A deployed Vellum node exposes two cheap, unauthenticated probes and a two-phase drain lifecycle
(production-readiness PROD-04), so an orchestrator can run rolling deploys without severing in-flight work.

## The two probes

| Probe | Question | Failing action | Cost |
|---|---|---|---|
| `GET /healthz` | Is the **process** alive? | orchestrator **restarts** the node | trivial — never touches a dependency |
| `GET /readyz` | Should the load balancer **send traffic** here? | LB **pulls the node from rotation** (no restart) | one lightweight probe per registered dependency |

Both are handled before authentication, rate-limiting, and request-counting — exactly like `/metrics` —
so an orchestrator polling them every second adds no measurable load and needs no credentials.

The distinction is the whole point: a node whose store or keyring blipped, or that is **draining**, is
*live but not ready*. Restarting it would be wrong — you want it kept running and simply taken out of
rotation until it recovers or finishes draining.

### `/readyz` body

```json
{ "ready": true, "state": "RUNNING", "checks": [ { "name": "db", "healthy": true, "detail": "ok" } ] }
```

`ready` is `true` iff the node is `RUNNING` **and** every probe is healthy. A failure returns `503` with
the same shape, the offending check `healthy:false` and a short `detail`:

```json
{ "ready": false, "state": "RUNNING",
  "checks": [ { "name": "db", "healthy": false, "detail": "IllegalStateException: store unreachable" } ] }
```

## Wiring probes

[`admin/health/NodeHealth`](../repository-server/src/main/java/com/humanfactor/emf/repository/admin/health/NodeHealth.java) holds the state;
[`admin/health/HealthProbe`](../repository-server/src/main/java/com/humanfactor/emf/repository/admin/health/HealthProbe.java) is one cheap
dependency check. A deployer registers a probe per critical dependency and hands the `NodeHealth` to the
server:

```java
NodeHealth health = new NodeHealth()
        .addReadinessProbe(HealthProbe.of("db",      provider::projectIds)) // a cheap store round trip
        .addReadinessProbe(HealthProbe.of("keyring", keyring::ping));       // HSM / keyring reachable

new RepositoryHttpServer(secured, sessions, port, tls)
        .withHealth(health)
        .withGracefulStopSeconds(30)   // let in-flight exchanges finish on stop()
        .start();
```

A probe is healthy iff its action returns without throwing; any exception (with its type) becomes the
unhealthy `detail`. Keep probes to a single lightweight round trip — they run on every scrape.

## The drain lifecycle

Drain is **two-phase** so a rolling deploy never drops a request or a lock mid-flight:

```
RUNNING  ──beginDrain()──▶  DRAINING  ──completeDrain()──▶  DRAINED
```

1. **`beginDrain()`** — `/readyz` immediately reports not-ready, so the load balancer stops routing **new**
   traffic. New commits (`share`, `commit`, `commit-stream`) are refused with `503`
   (`NodeDrainingException`, which the client reconstructs) — but **reads and in-flight requests are
   untouched**.
2. Wait for in-flight work to drain (the server's `withGracefulStopSeconds` window).
3. **`completeDrain()`** — runs the registered `onDrain` hooks **exactly once**: release held `sync` locks,
   deregister from service discovery. Locks are released only *here*, in phase two, because an in-flight
   commit may still hold one until it finishes.

```java
health.onDrain(() -> locks.releaseAllHeldBy(nodeId)) // give back sync locks
      .onDrain(() -> discovery.deregister(nodeId));   // leave the pool

// SIGTERM handler:
health.beginDrain();                 // stop taking new commits; LB drains us
server.stop();                       // graceful-stops, finishing in-flight exchanges
health.completeDrain();              // release locks, deregister
```

Only `RUNNING` accepts new commits; the drain gate is enforced in the HTTP router, so it holds for every
transport binding in front of the same service.

## Orchestrator manifests

### Kubernetes

`/healthz` drives the **liveness** probe (restart on failure) and `/readyz` the **readiness** probe (pull
from Service endpoints on failure). Drain is triggered **in-process** by the node's shutdown hook — no
special endpoint — and Kubernetes already removes a `Terminating` pod from Service endpoints the moment it
is deleted, so new traffic stops regardless. The `preStop` `sleep` simply holds the pod open long enough for
that endpoint removal to propagate and in-flight connections to drain before `SIGTERM`.

```yaml
livenessProbe:
  httpGet: { path: /healthz, port: 8443, scheme: HTTPS }
  periodSeconds: 10
  failureThreshold: 3
readinessProbe:
  httpGet: { path: /readyz, port: 8443, scheme: HTTPS }
  periodSeconds: 5
  failureThreshold: 2
lifecycle:
  preStop:
    exec:
      command: ["/bin/sh", "-c", "sleep 30"]   # hold for endpoint removal + connection drain
terminationGracePeriodSeconds: 45              # > preStop sleep + in-flight drain window
```

The node wires the lifecycle to `SIGTERM` (which Kubernetes sends after `preStop`):

```java
Runtime.getRuntime().addShutdownHook(new Thread(() -> {
    health.beginDrain();     // refuse new commits; /readyz already not-ready
    server.stop();           // graceful-stop finishes in-flight exchanges
    health.completeDrain();  // release sync locks, deregister — once
}));
```

### Load balancer / reverse proxy

Point the upstream health check at `/readyz` so a draining or dependency-starved node is removed from the
backend pool automatically:

```
# HAProxy
option httpchk GET /readyz
http-check expect status 200
```

## What is logged

Drain transitions and probe flips are visible in the structured logs (see [`logging.md`](logging.md)),
correlated by the same request ids — so an operator can see exactly when a node left rotation and when it
finished draining.
