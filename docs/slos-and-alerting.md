# SLOs, alerting & security-event shipping

Vellum exposes the metrics an operator needs to run it to a service level (production-readiness PROD-08):
operation-latency histograms and error counters (from the PROD-07 spans, via the `MetricsTracer`), HTTP
counters, and repository gauges — all on the existing `/metrics` endpoint. This note defines the SLOs, the
alerts that page on them, and how security events reach a SIEM.

## Where the signals come from

The `MetricsTracer` decorates the tracing seam: every span's duration feeds a per-operation latency
histogram, and every recorded error a counter — so the alert signals are derived **for free** from the
instrumentation already on the hot path, no second pass.

```java
MetricsTracer metrics = new MetricsTracer(otelTracer);   // decorate OTel, or Tracer.NOOP for metrics-only
RepositoryService service = new RepositoryService(provider).withTracer(metrics);
EncryptingVersionCodec codec = new EncryptingVersionCodec(keyring, tenantOf).withTracer(metrics);
new RepositoryHttpServer(secured, sessions, port, tls)
        .withMetrics(serverMetrics)        // repository gauges
        .withMetricsTracer(metrics)        // operation latency histograms + error counters
        .start();
```

| Metric | Type | Meaning |
|---|---|---|
| `vellum_operation_duration_seconds{operation}` | histogram | latency per traced op — `commit`, `commit.criticalSection` (latch/lock wait), `commit.validate`, `commit.append`, `commit.audit` (conformance under `FLAG`, when it runs on the committing thread), `conformance.audit` (the same validation off-thread — a root span, not nested under a commit), `checkout`, `getChanges`, `cipher.seal`, `cipher.open` |
| `vellum_operation_errors_total{operation}` | counter | errors recorded on an operation's span |
| `vellum_http_requests_total` / `_errors_total` / `_rate_limited_total` | counter | edge request outcomes |
| `vellum_http_route_requests_total{route}` | counter | requests by route: the path as `deploy/api/openapi.yaml` writes it, `rpc` for the Hessian port, `other` for any path the contract does not have. Adds up to `vellum_http_requests_total` |
| `vellum_store_blob_fallbacks_total{question}` | counter | one-field questions (`header`, `state-digest`, `has-snapshot`, `branch`) a stored row could not answer from its columns, so its blob was read; a JDBC store only. A row an older build wrote falls back once and is then filled, so after an upgrade it rises and stops |
| `vellum_projects` / `vellum_versions_total` / `vellum_versions{project}` | gauge | repository size |

## SLOs

| SLO | Target | Alert |
|---|---|---|
| **Commit latency** | p99 `commit` < 500ms | `VellumCommitLatencyHigh` (page) |
| **Commit availability** | commit error ratio < 5% (rejections excluded — those are correct optimistic-concurrency outcomes) | `VellumCommitErrorRateHigh` (page) |
| **Service availability** | HTTP error ratio < 5% | `VellumHttpErrorRatioHigh` (page) |
| **Latch health** | p99 `commit.criticalSection` < 300ms | `VellumCommitLatchWaitHigh` (ticket) |
| **Cipher health** | p95 `cipher.*` < 100ms | `VellumCipherLatencyHigh` (ticket) |

Three more rules fire in the same file without being SLO-derived, and two of them **page**. They are here
because an operator's list of what can wake them at 3am has to be complete, not because they measure a
service level:

| Alert | Severity | For | Fires on |
|---|---|---|---|
| `VellumDeniedKeyOpenSpike` | **page** | 0m | a burst of refused key-opens — wrong key or tampered blob (see [Security-event shipping](#security-event-shipping-to-a-siem)) |
| `VellumAuthFailureSpike` | **page** | 0m | an authentication-failure surge — the credential-stuffing signal |
| `VellumRateLimitingSustained` | ticket | 15m | the edge rate-limiter shedding continuously: an abusive client, or a capacity problem ([capacity.md](capacity.md)) |

Both security rules use `for: 0m` — they fire on the first evaluation that crosses the threshold, because a
spike that has already stopped is still an incident. The other five wait 10–15m to ride out transients.

> **Rejections are not errors.** A stale-base or locked commit rejection is a *correct* response to
> optimistic-concurrency, not a fault — the commit availability SLO measures 5xx-class failures, not 409s.

The rules live in [`deploy/observability/prometheus-alerts.yml`](../deploy/observability/prometheus-alerts.yml);
the dashboard in [`deploy/observability/grafana-dashboard.json`](../deploy/observability/grafana-dashboard.json).
Route `severity: page` vs `severity: ticket` in Alertmanager. Percentiles use `histogram_quantile` over the
`_bucket` series — the reason latency is exported as a histogram, not a gauge.

## Security-event shipping to a SIEM

Administrative audit events already ship to an external sink via
[`ShippingAuditLog`](../repository-server/src/main/java/com/humanfactor/emf/repository/admin/audit/ShippingAuditLog.java) →
[`AuditSink`](../repository-server/src/main/java/com/humanfactor/emf/repository/admin/audit/AuditSink.java). PROD-08 adds
[`SecurityEventShipper`](../repository-server/src/main/java/com/humanfactor/emf/repository/admin/audit/SecurityEventShipper.java),
which turns the two security signals a security team pages on into audit events on the same sink:

- **denied key-opens** — a wrong-key or attack signal (`security.key-open-denied`), fed from each
  `KeyUsageEvent` (only denials forward);
- **authentication failures** — credential-stuffing signal (`security.auth-failure`).

`ServerLauncher` builds the shipper over this node's audit trail, and `RepositoryHttpServer` calls
`onAuthFailure` on every rejected login — so a `security.auth-failure` event lands in the durable log, in the
WORM chain when one is configured, and in whatever the deployment ships that trail onward to. No separate SIEM
destination has to be configured for the events to exist.

The **denied-key-open** half is live too, once a keyring exists: with `vellum.keyring.master` set, the launcher
wraps the tenant keyring in an `AuditingTenantKeyring` whose `KeyUsageLog` is `security::onKeyUsage`, so every
refused seal or open is forwarded as `security.key-open-denied`. It only fires where there are keys to refuse —
a node with no master secret and no encryption at rest produces no key-usage events at all, because it performs
no key operations.

The SIEM alerts on **spikes** — a burst of denied opens, or an auth-failure surge — rather than single
events (see the `vellum-security` rule group). Details carry ids and reasons only, never a secret or model
content, the same discipline as the logs and traces.

## The three pillars, one identity

- **Metrics** (this) — aggregates for dashboards and paging.
- **Traces** ([tracing.md](tracing.md)) — the per-request latency tree behind a metric.
- **Logs** ([logging.md](logging.md)) — the per-event detail.

All three share the request identity (correlation id ≈ trace id), so an alert → dashboard → trace → log
pivot follows one id from the page to the offending line.
