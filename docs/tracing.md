# Distributed tracing

Vellum instruments its hot paths with spans through a small **tracing seam** and propagates **W3C Trace
Context** across the wire (production-readiness PROD-07), so a single request is a connected trace — from the
client, through the gateway, into the commit critical section and the cipher — correlated with the PROD-03
log ids.

## The seam (JDK-only, no-op by default)

Exactly like the [logging](logging.md) story, the core carries **no tracing framework**. It depends only on
its own tiny interfaces:

- [`tracing/Tracer`](../repository-core/src/main/java/com/humanfactor/emf/repository/tracing/Tracer.java) — `Span start(String name)`.
- [`tracing/Span`](../repository-core/src/main/java/com/humanfactor/emf/repository/tracing/Span.java) — `attribute(...)`, `recordError(...)`, `end()` (AutoCloseable).
- [`tracing/TraceContext`](../repository-core/src/main/java/com/humanfactor/emf/repository/tracing/TraceContext.java) — the current [`SpanContext`](../repository-core/src/main/java/com/humanfactor/emf/repository/tracing/SpanContext.java) on the thread + W3C `traceparent` propagation.

The default is `Tracer.NOOP`: the core is instrumented for free and records nothing until a deployer wires a
real tracer. A deployer supplies a thin **OpenTelemetry adapter** (below) — the same shape as supplying an
SLF4J binding at deploy time. [`RecordingTracer`](../repository-core/src/main/java/com/humanfactor/emf/repository/tracing/RecordingTracer.java)
is the in-memory reference implementation (and the template for that adapter).

## What is traced

`RepositoryService.withTracer` turns on spans for the client-facing operations, with nested children for the
commit critical section:

```
commit                       project, branch, ops
└─ commit.criticalSection    (coordinator latch + lock/head checks)
   ├─ commit.validate        (trust-boundary validation)
   ├─ commit.append          (engine append + persistence)
   │  └─ cipher.seal         (EncryptingVersionCodec, if encryption at rest is on)
   └─ commit.audit           (conformance validation under the FLAG posture, §14.1 — after the append,
                              so no verdict it reaches can refuse the commit; absent under OFF and REJECT,
                              and absent when the audit runs off-thread: see conformance.audit below)
checkout                     project, branch/version
getChanges                   project, from, to

conformance.audit            (a root span, not nested under a commit: the FLAG validation of an already
                              committed version, on the executor given to withAsyncConformanceAudit — ADR
                              0019 slice 5. Its absence from the commit trace is the point; the commit it
                              belongs to returned before this started, so there is no parent to attach to.
                              A commit trace carrying commit.audit instead means the validation ran inline:
                              either no audit is attached, or that one hit back-pressure)
```

`EncryptingVersionCodec.withTracer` adds `cipher.seal` / `cipher.open` spans, so cipher latency is visible
nested under the commit or checkout that drove it. Spans carry **ids and counts only** — never model content
or secrets, the same discipline as the logs.

## Propagation over the wire

`RepositoryHttpClient` stamps the W3C `traceparent` header on every request (from the active trace or a fresh
root). `RepositoryHttpServer` continues that trace on its own thread — `TraceContext.begin(inbound)` — inside
the same scope that establishes the correlation id, so server-side spans join the client's trace. When no
trace arrives, a new one is minted whose **trace id derives from the correlation id**, so `correlationId`
(logs) and `traceId` (trace) cross-reference for one request.

`TracePropagationTest` proves this end to end: a client opening a trace sees that exact trace id continued on
the server thread during the commit it drives.

## Runtime sampling (an incident knob)

[`SamplingTracer`](../repository-core/src/main/java/com/humanfactor/emf/repository/tracing/SamplingTracer.java) wraps the wired
tracer and samples **whole traces** at a runtime-mutable rate — `vellum.tracing.sample-rate` (`0` off, `1`
every trace, `N` ~1-in-N), retunable live through the operator control surface (`POST /admin/config`, see
[config-reference](config-reference.md)) with no restart. The decision is **head-based and coherent**:
deterministic in the trace id, so every span of a trace shares it (a sampled trace is never missing spans), and
an upstream `traceparent` with `sampled=0` is always honored. A dropped trace returns `Span.NOOP` — recording
nothing, exactly like an unwired tracer. The launcher wires it in front of the `MetricsTracer` whose
operation-latency histograms feed `/metrics`, so raising the rate captures a problem and lowering it spares the
collector.

## Wiring an OpenTelemetry exporter

A deployer bridges the seam to OpenTelemetry and exports to an OTLP collector. Sketch:

```java
// Deploy-time dependencies: io.opentelemetry:opentelemetry-sdk + opentelemetry-exporter-otlp.
io.opentelemetry.api.trace.Tracer otel = openTelemetry.getTracer("vellum");

Tracer bridge = name -> {
    // Continue the parent from Vellum's TraceContext (already populated from the inbound traceparent).
    io.opentelemetry.api.trace.Span span = otel.spanBuilder(name).startSpan();
    return new Span() {
        public Span attribute(String k, String v) { span.setAttribute(k, v); return this; }
        public Span attribute(String k, long v)   { span.setAttribute(k, v); return this; }
        public void recordError(Throwable t)       { span.recordException(t); span.setStatus(ERROR); }
        public void end()                          { span.end(); }
    };
};

RepositoryService service = new RepositoryService(provider)
        .withTracer(bridge);
EncryptingVersionCodec codec = new EncryptingVersionCodec(keyring, tenantOf).withTracer(bridge);
```

Point the SDK's OTLP exporter at your collector (Tempo, Jaeger, Honeycomb, …); Vellum's `traceparent`
propagation means the collector stitches Vellum's spans onto whatever upstream started the trace. Because
Vellum already derives its trace id from the correlation id, a log line and its trace share identity — jump
from a slow-commit log to its trace and see `commit.criticalSection` vs `commit.append` vs `cipher.seal`
latency directly.

## Relationship to metrics and logs

- **Logs** ([logging.md](logging.md)) — one structured line per event, tagged `correlationId`/`project`/…
- **Metrics** (`/metrics`) — aggregate counters/gauges for dashboards and alerts (PROD-08).
- **Traces** (this) — the per-request causal tree, for latency attribution across the fleet.

All three share the same request identity, so you can pivot between them for one request.
