# Admin control — API, CLI, UI

PROD-18 gives operators a single, audited control surface over the fleet, layered so the substance (an
authenticated API + a CLI) lands first and a thin UI rides on top.

## The operator API

[`AdminControlApi`](../src/main/java/com/humanfactor/emf/repository/admin/AdminControlApi.java) ties together
the fleet controls built across the backlog behind **one operator auth tier** and a **complete admin-action
audit trail**:

| Command | Subsystem | Built in |
|---|---|---|
| `nodeReadiness` / `drainNode` | `NodeHealth` | PROD-04 |
| `listJobs` / `cancelJob` | `JobStore` (campaigns) | PROD-11 |
| `tenantStatus` / `suspendTenant` / `resumeTenant` / `deleteTenant` | `TenantLifecycle` | PROD-10 |
| `placeLegalHold` / `releaseLegalHold` | `TenantLifecycle` + `LegalHoldRegistry` | PROD-16 |

Every call resolves the session, checks it holds the **server-operator role** (a username set, distinct from
project ACLs), and records an `AuditEvent` — so who did what privileged action, and when, is always on the
record. A command against a subsystem the deployment didn't wire is refused, not silently ignored.

```java
AdminControlApi admin = new AdminControlApi(sessions, Set.of("alice-ops"), auditLog)
        .withHealth(nodeHealth)
        .withJobs(jobStore)
        .withTenants(tenantLifecycle);
```

## The CLI

[`AdminCli`](../src/main/java/com/humanfactor/emf/repository/admin/AdminCli.java) drives the API from a
terminal. `execute(String)` runs one command and returns its output, so it is fully unit-testable; a `main`
wires it to stdin/stdout.

```
> login alice-ops <pw>
logged in as alice-ops
> status
node: state=RUNNING ready=true checks=2
> jobs
reencode-acme reencode RUNNING 40/120
> hold acme
legal hold placed on acme
> delete acme acme
error: tenant 'acme' is under legal hold; release it first
> release acme
legal hold released on acme
> delete acme acme
deleted (crypto-shred) acme
```

Privileged commands require an operator login first; each flows through the API's operator-auth check and
audit — the CLI adds no privilege of its own.

## Observability

Grafana over the PROD-08 metrics is the observability half of admin control — the dashboards and alerts in
[`deploy/observability`](../deploy/observability) and [slos-and-alerting.md](slos-and-alerting.md). Operators
watch there and act through the API/CLI here.

## The thin UI (last)

Options and considerations for that UI — and the admin HTTP transport it needs first — are worked through in
the design note [`docs/design/admin-operator-ui.md`](design/admin-operator-ui.md).

A control UI is a thin client over `AdminControlApi` — it adds no capability the API lacks, only presentation:
a node/drain view, a campaign-jobs table with cancel, a tenant list with suspend/delete/legal-hold, all
gated by the same operator role and producing the same audit trail. Building the API and CLI first means the
UI is a rendering exercise, not a second implementation of the control logic — and every privileged path is
already tested at the API level.
