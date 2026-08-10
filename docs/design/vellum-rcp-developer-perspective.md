# Vellum Workbench — Drill-down: Developer Perspective (M10)

- **Status:** Authored (RCP tier in `com.vellum.workbench.dev`, over the kit's `DiagnosticsRecorder`/`ChangePackageInspector`; builds under `-Ptycho`)
- **Parent:** [vellum-rcp-application.md](vellum-rcp-application.md) (§4.3, M10)
- **Grounded in:** `transport/WireCodec.encodeChangePackage`, `client/ProjectSpace.{pendingOperations,onChange}`,
  `client/…/RepositoryHttpClient.getChanges`, `tracing/{TraceContext,SpanContext}`, `client/…/AdminHttpClient`
  (read methods), the unauthenticated `/metrics` scrape.

Diagnostics for **persona #2** (developers exercising client/server features): a change-package inspector, a sync
trace, and a read-only server status. **No server change** — every panel reads existing surfaces; the only new
piece is a client-side diagnostics recorder.

---

## 1. Layout & scope

The Developer perspective keeps the navigator + editors and swaps the auxiliary area for three diagnostic views.

```mermaid
flowchart LR
  subgraph DP["Vellum Workbench — Developer perspective"]
    direction LR
    NAV["Model Explorer"]
    subgraph R[" "]
      direction TB
      ED["Editor area (reflective editors)"]
      subgraph DIAG["Diagnostics (tabbed)"]
        CPI["Change-Package Inspector"]
        TR["Sync Trace"]
        SS["Server Status (read-only)"]
      end
    end
  end
  NAV --- R
  ED --- DIAG
```

| View | Reads | Server change? |
|---|---|---|
| Change-Package Inspector | `ProjectSpace.pendingOperations` + `onChange`; `getChanges(from,to)`; `WireCodec.encodeChangePackage` | none |
| Sync Trace | client-side `DiagnosticsRecorder` + `TraceContext`; SLF4J tap | none |
| Server Status | `AdminHttpClient` read methods; unauthenticated `/metrics` | none |

## 2. Change-Package Inspector

Shows the operations behind commit/update at two levels — **semantic** (the shared `OperationRenderer`) and
**raw wire** (`WireCodec.encodeChangePackage`, the JSON a commit actually sends).

```mermaid
classDiagram
  class ChangePackageInspector {
    +source: PENDING | VERSION(from,to)
    +view: SEMANTIC | RAW_WIRE
    +canonized: bool
    +tree: AbstractOperation[*]
  }
  class Sources {
    +pending: ProjectSpace.pendingOperations()  ~live via onChange~
    +version: getChanges(from, to)
  }
  class Rendering {
    +semantic: OperationRenderer.label(op)
    +rawWire: WireCodec.encodeChangePackage(cp)  ~JSON~
  }
  ChangePackageInspector --> Sources
  ChangePackageInspector --> Rendering
```

```text
inspect():
    ops = source == PENDING ? projectSpace.pendingOperations()
                            : client.getChanges(projectId, from, to)
    if canonized: ops = Canonization.canonize(ops)          // what commit/update actually applies
    if view == SEMANTIC: tree = ops rendered via OperationRenderer (composite → children)
    else:                json = WireCodec.encodeChangePackage(new ChangePackage(ops, log))  // raw wire
    // PENDING source refreshes live on projectSpace.onChange(...)
```

- **Canonize toggle** side-by-side: raw recorded ops vs the canonized set — makes the M5 "preview = payload" and
  the conflict-reduction behavior visible.
- Selecting an op reveals its target `ModelElementId`, feature, and old/new values; drill into `subOperations()`.

## 3. Sync Trace

A bounded, live timeline of every SDK operation, each carrying the **trace id** that also travels on the wire — so
a developer follows one commit from the client entry to the server's span/audit.

```text
record TraceEntry(seq, startMillis, durationMillis, op, projectId, traceId, status, detail)

class DiagnosticsRecorder:                       // app-level wrapper around the action/command layer (no SDK change)
    around(op, projectId, action):
        scope = TraceContext.begin(current traceparent)     // client propagates this id on the request
        t0 = now(); traceId = SpanContext.current().traceId()
        try:    result = action(); status = summarize(result)     // COMMITTED / UPDATED / CONFLICT / error
        finally: emit(TraceEntry(seq++, t0, now()-t0, op, projectId, traceId, status, detail)); scope.close()
    // also: an SLF4J appender tap feeds client-library log lines into the same timeline
```

```mermaid
sequenceDiagram
  participant A as Action (Commit)
  participant R as DiagnosticsRecorder
  participant SDK as client SDK
  participant S as server
  participant TV as Sync Trace view
  A->>R: around("commit", pid, ...)
  R->>R: open trace scope → traceId
  R->>SDK: commit(...)
  SDK->>S: request (traceparent: traceId)
  S-->>SDK: Version / rejection
  SDK-->>R: result
  R->>TV: TraceEntry(op, pid, traceId, duration, status)
  TV-->>A: row appended (click → correlate on server, §5)
```

- Captures login, share, checkout, commit, update, conflict, merge — timings, results, and server responses.
- **Ring buffer** (bounded); **Export** to NDJSON for a bug report.
- Enabled only in the Developer perspective, so the Modeling perspective pays nothing.

## 4. Server Status (read-only)

Polls the admin surface for a configured server; degrades gracefully without operator access.

```text
class ServerStatusPoller:
    metrics()   = httpGet(serverUrl + "/metrics")           // UNAUTHENTICATED — always available
    ifOperator(adminSession):                               // admin port is operator-gated
        readiness = adminClient.nodeReadiness()             // state + probes
        quotas    = { q: adminClient.quotaUsage(q, subject) for q in adminClient.quotaNames() }
        audit     = adminClient.recentAudit(limit)          // recent auth/admin events
        jobs      = adminClient.listJobs()
    refresh on a timer; all READ-only
```

```mermaid
sequenceDiagram
  participant V as Server Status view
  participant M as /metrics (unauth)
  participant AC as AdminHttpClient (operator)
  V->>M: GET /metrics
  M-->>V: request counters, op latencies
  opt operator session
    V->>AC: nodeReadiness / quotaNames+usage / recentAudit / listJobs
    AC-->>V: readiness, quotas, audit, jobs
  end
  V-->>V: render (timer refresh)
  Note over V: no operator → metrics only, with an "operator access for more" hint
```

- The bundled **Local Vellum** (M3, `memory` provider) has an `admin/admin` operator, so the full panel works
  out of the box for the trial; a remote server shows metrics always and the rest when the developer has an
  operator session.
- Strictly read-only — the operator *write* actions (drain, quota edit) belong to the separate operator console.

## 5. Trace correlation (the payoff for persona #2)

A single `traceId` links the three views and the server:

```mermaid
flowchart LR
  CPI["Change-Package Inspector<br/>(what was sent)"] --> ID(("traceId"))
  TR["Sync Trace<br/>(when · how long · result)"] --> ID
  ID --> SRV["server span / audit<br/>(Server Status → recentAudit,<br/>or server logs by traceId)"]
```

Click a Sync Trace row → jump to the change package it sent (Inspector) and to the matching server audit entry
(Server Status), all keyed by `traceId` (the W3C `traceparent` the client already propagates).

**Implemented (authored; kit + server logic tested here).** A commit/update records the version range it produced on
its trace row (`DiagnosticsRecorder.aroundVersioned` — `fromVersion`→`toVersion` — driven by
`WorkbenchSession.tracedVersioned` from the Commit/Update handlers). Selecting the row publishes it as the Sync Trace
part's selection; the Inspector resolves the row to a `TraceCorrelation` and, for a row that has a change package,
switches to a VERSION source — `getChanges(projectId, from, to)` — showing exactly what it sent. Server Status
surfaces the `traceId` and marks the recent-audit rows that belong to the same request.

That audit leg is now **exact**: the `AuditEvent` schema carries a `traceId`, which the server stamps from the
request's propagated `traceparent` at record time (`AdminControlApi`/`AdminService.record` capture
`TraceContext.current()`), threaded through the wire (`AdminHttpServer` ↔ `AdminHttpClient`), the JDBC trail
(`audit_log.trace_id`, with an additive `ADD COLUMN IF NOT EXISTS` migration), and the WORM tamper-evident hash
chain. `TraceCorrelation.matchesAudit` keys on that id (equal `traceId` ⇒ same request produced both the trace row
and the audit entry) and falls back to the resulting-version heuristic only for events with no trace id (background
jobs — retention, tenant lifecycle, campaigns — legitimately carry none). Verified end-to-end by
`AuditTraceIdOverHttpTest` (an operator action inside a client trace scope comes back carrying that scope's id) plus
`TraceCorrelationTest` and `AuditEventTest`.

## 6. Safety & overhead

- **Read-only everywhere** — no mutation; no new server endpoint; operator surface is read-only.
- **Zero cost when off** — the recorder and pollers exist only in the Developer perspective.
- **Bounded** — trace ring buffer; inspector fetches on demand; poller on a slow timer.

## 7. Extensibility

- Contributed diagnostic views (e.g. reservation index, integrity report) via the same auxiliary-area extension
  point (parent §10).
- **Export bundle** — trace NDJSON + selected raw change packages + server readiness snapshot → one zip for a bug
  report.

## 8. Edge cases

| Case | Handling |
|---|---|
| Remote server, no operator | metrics only; readiness/quotas/audit hidden with a hint. |
| Very large change package | inspector renders lazily; raw-wire view paginates. |
| Server down | Server Status shows unreachable; Sync Trace records the failed op + error. |
| Trace overflow | ring buffer drops oldest; Export before it wraps. |
| Offline | Inspector (pending) works; Sync Trace records local-only ops; Server Status unreachable. |

## 9. Testing (M10)

- **Unit (headless):** `DiagnosticsRecorder` times and records op/status/traceId; `WireCodec.encodeChangePackage`
  round-trips the inspector's raw view; canonize toggle matches `Canonization`.
- **Integration:** against the local server — commit → Sync Trace row with a `traceId` that matches the server
  `recentAudit` entry; Server Status reads readiness/quotas.
- **Degrade:** remote server without operator → metrics only, no errors.
- **UI (SWTBot):** inspector semantic/raw/canonize toggles; trace append + export; server-status refresh + hint.

## 10. Steps feeding M10

1. **`DiagnosticsRecorder`** + `TraceEntry` (app-level wrapper, SLF4J tap) — headless.
2. **Change-Package Inspector** (pending + version, semantic + raw via `WireCodec`, canonize toggle).
3. **Sync Trace** view (ring buffer, export, click-to-correlate).
4. **Server Status** view (`/metrics` + `AdminHttpClient` when operator; timer refresh; degrade path).
5. **Correlation** wiring (`traceId` links inspector ↔ trace ↔ audit) + the Developer perspective + tests.

All steps are RCP/app-level over existing read surfaces — **no server or SDK change** — which is what makes M10 the
lowest-risk milestone; it can land any time after M3 (a server to talk to) and M5 (change packages to inspect).
