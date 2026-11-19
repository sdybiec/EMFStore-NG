# Client diagnostics and metrics

**Status:** §6 steps 1–5 built · **Built:** counters and a snapshot, the state and its listener, the incident
recorder, the pluggable persistent sink, and the fold into `DiagnosticBundle` · **Deferred, with conditions:**
automatic upload (§4 D) · **Audience:** three of them, and telling them apart is most of the
design.

> That line read *"Built: nothing in this note"* until 2026-09-13, which was true when it was written and stopped
> being true in stages. A design note whose status is not maintained becomes a proposal for work already done,
> and the next reader cannot tell which.

Troubleshooting a Vellum client means answering three different questions for three different people. An
application asks *is my work safe right now?*; a developer asks *why did that call behave that way?*; a support
engineer asks *why did it fail on a machine I cannot reach, six hours ago?* IBM's **First Failure Data Capture**
is the reference design for the third: record the exception where it is first thrown, with enough context to
link an effect back to a cause, into files that age out on their own.

The question this note takes is what that should mean here, given what Vellum already has — which turned out to
be both more and less than expected.

## 1. What exists, and what each thing actually covers

| Mechanism | Where | Covers | Does not cover |
|---|---|---|---|
| `DiagnosticsRecorder` (the Sync Trace) | `clientkit/diag` | Timing, propagated `traceId` and outcome of **operations the application wrapped**, in a bounded ring buffer | Anything the application did not wrap; anything after the process exits |
| `DiagnosticBundle` | `clientkit/diag` | A byte-reproducible zip of the trace, selected change packages and a readiness snapshot, for a bug report | Only what a person exports, after the fact, by hand |
| `ChangePackageInspector` | `clientkit/diag` | Pending and committed operations, semantically and as raw wire | — |
| W3C trace propagation | `TraceContext`, `TraceCorrelation` | The `traceId` a client sends is the id the server spans and the audit record carry | Nothing to correlate *from* unless the app recorded it |
| Typed failures | `repository-core`, `repository-client` | Over twenty named exception types — `NodeDrainingException` vs `NodeOverloadedException`, `LockUnavailableException` with its remaining lease, `CommitRejectedException`, `CircuitOpenException`, `SyncNotConvergedException`, `DriftDetectedException` | Nothing records that one was thrown |
| Incident-shaped results | `drift` package | `DriftReport` (both digests plus element-level differences), `HistoryChainMismatch`, `HistoryDivergence` | They are returned to a policy and then dropped |
| Server metrics | `PerformanceMetrics`, `/metrics`, `/healthz`, `/readyz` | The server's view of load, contention, event streams, quotas | Says nothing about any individual client |

### Two facts that decide everything below

**The client modules contain no logging and no counters.** Searching `repository-client` and
`repository-clientkit` main sources for `org.slf4j` returns zero files, and for `AtomicLong`/`AtomicInteger`,
zero occurrences. This is a defensible library decision — a library that picks a logging backend imposes it on
every embedder — but its consequence is rarely stated: **when a Vellum client misbehaves in the field, there is
no trail at all** unless the application built one.

**What diagnostics exist record only what the application remembers to wrap.** `DiagnosticsRecorder.around(…)`
is an app-level wrapper; it was built for the Workbench's Developer perspective
([vellum-rcp-developer-perspective.md](vellum-rcp-developer-perspective.md)) and its own javadoc is explicit that
there is no SDK change and the modeling path pays nothing. That is the right trade for a perspective a developer
opens deliberately. It is the wrong trade for FFDC, whose entire premise is capturing the failure **nobody was
expecting and therefore nobody wrapped**.

> **A diagnostic that must be switched on before the failure is not a first-failure capture.** It is a
> reproduction aid, which is a different and less valuable thing, because the failures that need support are the
> ones that do not reproduce.

## 2. Three audiences, three artefacts

Conflating them is the main design risk, because one capture serves all three badly in different ways.

| Audience | Question | Right shape | Cardinality |
|---|---|---|---|
| Application (on behalf of its user) | Is my work safe? | A small, stable **state**, plus transitions | ~5 values |
| Developer | Why did that call do that? | The Sync Trace and the package it sent | Per operation |
| Support / operations | Why did it fail there, then? | **Incident records**, correlatable to the server | Per incident, deduplicated |

The application's need is the one most often met with the wrong instrument. A counter is not an answer to "is my
work safe" — `commitsRejected=3` is a number a user cannot act on. A state is: `OFFLINE — 4 edits waiting`.

## 3. Options — metrics

**A. Client counters with a snapshot API**, mirroring the server's `PerformanceMetrics`: commits attempted,
stale-base rejections, lock refusals, updates applied, spans received and their operation counts, SSE
disconnects and reconnect attempts, re-authentications, shed 503s, drift checks by outcome, retry exhaustions.

*What it is not:* a health model. It is the substrate the other two options read.

**B. A state machine with a listener** — `ONLINE`, `DEGRADED`, `OFFLINE`, `REAUTHENTICATING`, `DRIFTED`,
`BLOCKED` — projected from (A) plus the existing seams (`ConnectivityMonitor`, `AutoUpdateListener`, the
reauthentication notification).

*What it is not:* a replacement for exceptions. It answers "what is true now", not "what happened".

**C. Export in the server's `/metrics` text format**, so one scraper and one vocabulary covers both sides.

*What it is not:* free — it commits the client to a wire format for its counters, which is a compatibility
surface like any other.

> **A counter nothing compares is decoration.** Each one needs a named consumer — an indicator, an alert, or a
> support question it answers. The cost of a counter is not the increment; it is that it must go on being true.

## 4. Options — first-failure capture

**A. On-demand export** — what exists. Zero standing cost, and useless for anything already past.

**B. Automatic capture, memory only.** The SDK records incidents itself rather than waiting to be wrapped, into
a bounded, deduplicated ring. Survives a support call; does not survive a restart.

**C. Automatic capture, persisted, with retention** — FFDC proper. Survives the restart, which is the case that
matters, and brings every question in §5 with it.

**D. Automatic upload — deferred, with conditions.** Incidents sent from the client without a person exporting
them. Not built, and not to be built until there is a reason (below). When it is, it has to meet every one of
these:

1. **Opt-in per deployment, off by default,** and the client can report whether it is on (§5.7).
2. **To the deployment's own Vellum server, never a third party.** Every client already talks to that server, and
   it already holds the audit record, the metrics and the trace correlation, so this adds no new destination.
3. **Content-free records.** An `IncidentRecord` is a kind, a site, facts (project, version, digests), first and
   last seen, and a count, and those can travel. Its `summary` is an exception's message, and nothing guarantees a
   message carries no model content or user names, so it is dropped or scrubbed before it leaves the machine.
   Model content never travels (§5.2).
4. **Deduplicated and bounded at both ends:** one row per kind with its count, as the recorder already keeps them
   (§5.4); a rate limit and a quota on the receiving endpoint; and server retention bounded by size as well as age
   (§5.5).
5. **Queued while offline and sent on reconnect,** through the pluggable sink rather than a second implementation for
   the browser tier (§5.6).
6. **An upload that fails never affects the client** (§5.3).

**What would make it worth building:** a support case that stalls because a user could not, or would not, export a
`DiagnosticBundle`; or more deployments than bundles collected by hand can serve. **What it costs:** a server
endpoint that accepts client-written data, with authentication, rate limit and quota; server-side retention; the
summary scrub; the offline queue; the browser tier; and a published API. Days, not hours.

> This option read *"Turns a diagnostic into an egress path. Not without an explicit per-deployment opt-in, and
> arguably not at all"* until 2026-11-19. A review found that the objection assumed a third-party destination, which
> a self-hosted system need not have, and that the incident records the client already keeps are content-free
> except for one field. The opt-in it asked for stays, as condition 1. The "arguably not at all" was a position
> nobody had argued, so it is now a decision waiting on evidence.

## 5. The considerations that actually decide it

### 5.1 First failure is not first symptom, because Vellum retries by design

This is the sharpest difference from a classic FFDC, and it is a property of this system rather than a detail.
`SyncRetry`, the SSE reconnect loop and the load-shed 503 path all mean that a **correct** client throws and
recovers routinely. The nightly soak has already produced two incidents of exactly this shape: a shed 503 on a
control call, and a pooled socket the server had closed.

Capture at every throw and the record fills with successful retries. Capture only where an exception surfaces
and the context is gone.

> **Record at the throw, persist at the escape.** Keep the throw-site detail in memory; write it out only when
> an incident leaves the retry envelope — and put the retry count in the record, because *failed immediately*
> and *failed after seven retries* are different defects with different causes.

### 5.2 Data protection is the binding constraint — not disk, not CPU

An incident capture naturally wants the change package and the model state. That is customer data, and the tree
has already settled this shape twice: the operator audit record stores a canonical form's **length and digest,
never the form**, expressly so the audit log does not become a second copy of the data for tenants whose data
must be shreddable; and `canonicalForm` is gated like a checkout rather than like a digest, because it is not
lossy — it *is* the model, as text.

A file on a laptop holding model content for seven days contradicts both. Default to element ids, operation
types, counts and digests; put content behind a switch a support engineer has to ask for.

### 5.3 The capture must not be able to destroy the failure it is capturing

An FFDC path that throws while recording converts a diagnosable error into a mystery. `NodeHealth.onDrain`
already sets the precedent — a throwing hook is swallowed after the others have run. The same rule, without
exception, and asserted rather than intended.

### 5.4 Deduplicate, or a disconnect storm writes ten thousand files

Key on (type, site, normalised message); keep first, last and a count. This is also what makes the output
readable: one record saying ×4,312 beats 4,312 records, and the count is itself the diagnosis.

### 5.5 Retention needs somewhere to run

A desktop client cannot purge on a timer, because the process may not be running. Purge on startup **and** on
write, and bound by **size as well as age** — seven days of a reconnect loop is not a bounded quantity of disk.

### 5.6 The browser tier has no filesystem, and its transport is the most varied

Persistence has to be a pluggable sink: a file on the JVM, IndexedDB or a download in the browser. The `Sha256`
precedent applies with force — one definition, transpiled, rather than two implementations that will diverge.
Divergence between two implementations of one definition is precisely what
[detecting-model-drift.md](detecting-model-drift.md) exists to catch, and building a second one inside the
diagnostic subsystem would be the same joke told twice.

### 5.7 Off by default, and able to say so

Whatever the default, a client should be able to report **whether capture is on**. *Nobody was looking* is a
different state from *nothing went wrong*, and a subsystem that cannot distinguish them reproduces, inside the
diagnostics, the failure the diagnostics exist to detect.

### 5.8 Price it; do not argue it

Any standing cost on the sync path is a benchmark, not a position — the same discipline that settled option A of
the drift work by measuring it at several times the commit critical section rather than by reasoning about it.

## 6. Proposed order

1. **Counters and a snapshot** (§3 A). Small, unblocks the rest, immediately useful to operations.
2. **State and listener** (§3 B) — the application-facing need, and a thin projection of (1).
3. **An incident recorder in the client** (§4 B): typed, captured at the throw site, deduplicated, bounded, with
   `DriftReport` and `HistoryDivergence` as first-class records rather than values a policy drops.
4. **A pluggable persistent sink** (§4 C) with age *and* size retention, purging on startup and on write,
   recording references and digests rather than content.
5. **Fold into `DiagnosticBundle`**, so one export carries incidents and the counter snapshot beside today's
   Sync Trace — one new consumer for two things that already exist.

Step 4 is the one that makes this feel like FFDC, and it is the one carrying every question in §5.2. Doing
1–3 first means that when persistence arrives, what it persists is already the right thing.

### What each step turned into

| Step | Built as | Where |
|---|---|---|
| 1 | `ClientMetrics` + `ClientMetricsSnapshot` — 19 counters, each naming its consumer | `client.health` |
| 2 | `ClientState` + `ClientHealth.onStateChange` — 7 states, precedence declared | `client.health` |
| 3 | `IncidentRecorder` + `IncidentRecord` — typed, deduplicated, bounded, drift and divergence first-class | `client.health` |
| 4 | `IncidentSink` + `FileIncidentSink` — NDJSON per day, age **and** size, purge on startup and on write | `client.health` |
| 5 | `DiagnosticBundle.addIncidents` / `addClientMetrics` — `incidents.txt` and `client-metrics.txt` | `clientkit.diag` |

Three decisions made in the building that this note had not settled:

**The escape is where persistence happens, and the throw is where the record is made.** §5.1 asked for this and
the sink made it buildable: every throw is deduplicated in memory, and only an incident that leaves its retry
envelope is written out, carrying the occurrence count. Twenty retried disconnects write nothing; the give-up
writes one line saying ×20.

**Retention reads the day out of the filename, never the filesystem's mtime.** Two clocks deciding one thing
agree in production and diverge everywhere else — a backup, a restore, a copy between machines all rewrite mtime
without the incidents inside getting any newer. A test with an injected clock found this by disagreeing with the
filesystem, which is the same disagreement in a form somebody notices.

**The bound turns away rather than evicts.** Evicting the oldest would discard the first failure, which is the
one the idea is named after; so the recorder keeps the first N distinct kinds and *counts what it refused*, and
the bundle prints `NOTE: the bound was reached, so this is not a complete list`. A truncated list that does not
say it is truncated is read as the whole story.

### Wiring it into the workbench: one fact, read once

The RCP already had a reachability signal — `ConnectivityMonitor`, fed by `WorkbenchSession.traced`, which
catches around every server call, classifies the exception and reports the verdict. Underneath it, the transport
had already decided the same thing structurally: `RepositoryHttpClient.exchange` knows whether a round trip
completed without having to read a stack trace to find out. One fact, decided twice, in two modules, by two
copies of the same rule.

What actually got shared is the **rule**, not the state machine:

- `TransportFailures.isUnreachable` in `client.health` is now the single definition of *did the server answer?*
  — a `TransportException` or an `IOException` anywhere in the cause chain means absence; anything else (401,
  403, a quota refusal, a validation error) means the server was there and said no. `ConnectivityMonitor`
  delegates to it rather than carrying its own copy.
- `ClientHealth.onReachabilityChange` reports that verdict, change-only, after the first exchange; the monitor
  `follow(health)`s it, and `RepositoryConnector` wires the two together for every connection.

Two things were deliberately **not** merged. `CHECKING` stays the monitor's own: it is the interval during which
a probe *the monitor started* is in flight, and a health fed by outcomes has no event for "something began" —
every one of its nineteen is something that finished. And `ClientState` is not a source of reachability, because
its precedence (`DRIFTED > OFFLINE > …`) means a client that is both drifted and offline reports `DRIFTED`;
deriving "can we reach the server" from it would silently report a disconnected client as online. Both are
guarded: `ConnectivityFollowsHealthTest.anOfflineAndDriftedClientIsStillReportedOffline` fails if anyone tries.

`traced` still reports outcomes, for any path that does not go through this client. Both report the same truth
and the monitor transitions only on a change, so the overlap is idempotent rather than a second opinion — what
has gone is the second *copy of the rule*, not the second reporter.

The RCP wiring has its own test, `ConnectorWiresHealthToMonitorTest`, which connects to an in-process server,
stops it, and makes a **direct gateway call** — never through `traced`, because a test that went through
`traced` would pass with the health wiring deleted and would be reporting on the path it was not testing.
Deleting `connectivity.follow(health)` fails it on the monitor assertion, with the health assertion above it
still green, which is exactly the line the test is drawn along. It is not in the falsification manifest: a
replay costs a two-minute Tycho build against a manifest budgeted at 15.1 s a row, so it is guarded where it is
cheap to guard rather than counted where it would distort the budget.

### Step 5 reaches a user: the Client Health view

`DiagnosticBundle.addIncidents` and `addClientMetrics` were built with only tests calling them — a fold that
existed in the module and not in the product. The Client Health view in `com.vellum.workbench.dev` is where the
three instruments become visible, and it settles four things the note left to the building:

**Three panes, because they are three questions.** The argument for building three instruments is that *what
now*, *how often* and *what went wrong the first time it did* are asked by three different people. A single
scrolling log would contradict that in the layout while the prose kept asserting it, so the view is a status
line, a counter table and an incident table.

**Capture follows the view; persistence does not.** Opening the view attaches an `IncidentRecorder` and closing
it detaches — the lifetime rule `SyncTraceView` already uses, and cheaper here, because every capture site is on
a path that has already failed and an attached recorder costs a working client nothing. Writing to disk is the
part carrying §5.2, so it stays off until someone chooses a directory, and the status line says which of the two
modes is running.

**Not connected is a state.** There is no client-side health without a client, and nineteen zeroes are
indistinguishable from a perfectly healthy session. The view says so instead.

**One bundle, two buttons.** The Sync Trace view and this one both export, and separately assembled they would
have produced two zips that differ in what they contain — so the first exchange of a support conversation becomes
working out which one arrived. `DiagnosticExport` is the single assembler both call, and what is unavailable is
named in the README rather than omitted: a missing `sync-trace.ndjson` means *nobody was recording*, which is a
much smaller claim than *the client recorded nothing*.

The counter table is built by reflection over `ClientMetricsSnapshot`'s record components, for the reason
`addClientMetrics` is: nineteen hand-written rows are nineteen chances to drop a counter silently when a
twentieth arrives, and a reader has no way to notice an absence.

## 7. What this note does not settle

- **Whether the client should log at all.** Adding slf4j to a library is a decision with an embedder-visible
  cost, and the counter/incident route above deliberately does not require it.
- **The cost of capture on the sync path.** Still unmeasured, and now answerable without a benchmark: **nothing
  was added to any success path.** The capture sites are the `catch` in `RepositoryHttpClient.exchange`, the
  drift-detected branch, the chain-mismatch branch, the bisection's result and the give-up hook — every one of
  them is a path that has already failed. §5.8 says price it rather than argue it, and the honest version of that
  here is that there is no standing cost to price: a benchmark comparing two identical success paths would be
  measuring its own noise. **This is a reviewed claim about five call sites and not a guarded one** — nothing
  fails if a sixth is added on a hot path.
- **Whether `DEGRADED` is one state or several.** The projection in §3 B is a sketch, and the useful version
  will be decided by what an application can actually show a user.
- **Anything about the server side**, which already has its metrics, health probes and audit record; see
  [the-operator-surface.md](the-operator-surface.md).
