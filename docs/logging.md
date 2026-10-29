# Structured logging & correlation ids

Vellum logs through the **SLF4J facade** with a **correlation id** threaded from the request edge all the
way through the call chain and across the wire (production-readiness PROD-03). One request — a share, a
commit, a checkout — is traceable end to end, and across a node fleet, by a single id.

## What ships in the jar

Only the **SLF4J API** is compiled in (`org.slf4j:slf4j-api`, compile scope). The core carries *no logging
framework* — exactly as the EMF and Hessian bindings are `provided`. With no binding on the classpath SLF4J
is a silent no-op, so the JDK-only core stays framework-free.

A **deployer** turns logging on by adding, at deploy time:

- a binding — e.g. `ch.qos.logback:logback-classic`; and
- a config file — the sample [`src/main/resources/logback.xml`](../repository-core/src/main/resources/logback.xml), which
  emits **one JSON object per line** with the correlation context as top-level fields.

logback-classic does not bundle a JSON encoder in its core; the sample references logback-contrib's
`JsonLayout` (add `ch.qos.logback.contrib:logback-json-classic` + `logback-jackson`), and notes the
`net.logstash.logback:logstash-logback-encoder` alternative. A plain-text fallback appender is included so
the file stays valid without a JSON encoder.

## The correlation context

[`logging/CorrelationContext`](../repository-core/src/main/java/com/humanfactor/emf/repository/logging/CorrelationContext.java)
is a per-thread diagnostic context:

- a **thread-local map** is the source of truth (readable even with no binding present);
- it is **mirrored into SLF4J `MDC`** (best-effort) so every log line on the request thread is auto-tagged.

Fields: `correlationId`, `project`, `tenant`, `session`. **Only ids and names go here — never a secret or
model content.**

```java
try (CorrelationContext.Scope scope = CorrelationContext.begin(inboundId)) {
    CorrelationContext.project(projectId);
    // ... all logging on this thread is now tagged with the id + project ...
}   // close() restores the prior context (nesting-safe)
```

`begin(id)` mints a fresh id if `id` is null/blank; `begin()` always mints. The returned `Scope` is
`AutoCloseable` and restores the enclosing context on close, so scopes nest safely.

## How the id crosses the wire

| Where | What happens |
|---|---|
| **Client** | `RepositoryHttpClient.send` stamps `X-Correlation-Id` on every outbound request, using the active id or a freshly minted one (`currentOrNew`). |
| **Gateway** | `RepositoryHttpServer.dispatch` opens a `CorrelationContext` scope from the inbound `X-Correlation-Id` header — honoring the client's id, or minting one if absent — around the whole request. |
| **Server work** | Everything the request does — commit accept/reject decisions in `RepositoryService`, notification publish, fleet coordination — runs under that scope and logs the same id. |
| **Response** | Every response carries `X-Correlation-Id` back — on **both** ports — set at the request edge so a refusal carries it too. **The case this exists for is a client that sent none:** the scope above mints one for the logs regardless, and until the echo was added the caller had no way to learn the id its failure is filed under. A browser client surfaces it as `VellumError.correlationId`; a cross-origin console reads it because each port's `Access-Control-Expose-Headers` names it. |

`CorrelationPropagationTest` proves this end to end: a client opening a scope with a known id sees that exact
id observed on the *server* thread during the commit it drives.

## What gets logged today

`RepositoryService` logs the commit decision points through SLF4J — never `System.out` / `printStackTrace`:

- `WARN` on a rejected commit (`reason=locked` or `reason=stale-base`, with the expected vs actual head);
- `INFO` on an accepted commit (`project`, `branch`, `version`, `ops` count).

These carry ids and counts only — never the change package contents.

## Header

`X-Correlation-Id` (`CorrelationContext.HEADER`) — carried inbound and outbound. A gateway or mesh in front
of Vellum can set it to tie Vellum's logs to an upstream trace; PROD-07 (distributed tracing) will build the
span layer on top of this same id.

**One thing it does not do yet.** **`traceparent`** is read inbound beside the correlation id and is not
echoed; nothing claims it is, so sending it is a decision about the tracing contract rather than a defect.

The admin port's echo arrived one commit after the repository port's, and the asymmetry this section used to
record is gone. Both ports now echo at the request edge, and the admin port grew its **first** expose list to
go with it — naming only `X-Correlation-Id`, because that is the only response header it sends that a browser
would need permission to read, where the repository port's names six.
