# Design note — Production-readiness assessment

**Status:** **assessment / roadmap — since executed.** This note identified the gaps; the work it prioritised
was then done and tracked in
[production-readiness-checklist.md](production-readiness-checklist.md): **all 18 tracked items done**, and of
the 57 acceptance criteria beneath them **all are complete**. The last outstanding one was the
reproducible/container build under PROD-18, which the audit sweep had downgraded and which is now fixed and
guarded (`ContainerBuildTest`). Read this note for *why* each capability was
judged P0/P1/P2 and the two deep-dives on the sharpest risks; read the checklist for current state. The "not
built" this line used to carry described the day it was written. See
[Reconciled against the code](#reconciled-against-the-code) for the item-by-item map. · **Scope:** what administrative and operational
capability Vellum still needs to run as a production service, prioritized P0/P1/P2, with have-vs-need per
item and two deep-dives on the sharpest risks · **Related:** the persistence, history-audit, real-time
pub/sub, and admin-UI design notes; spec §12–§14.
**Grounded in** `server/codec/JavaSerializationVersionCodec.java`, `version/Version.java:19`,
`server/Jdbc*` (schema DDL), `admin/*` (AdminService, ShippingAuditLog, RetentionPolicy, ServerMetrics),
`crypto/{EncryptingVersionCodec,TenantKeyring}.java`, `server/commit/JdbcCommitCoordinator.java`.

> Tracked as an issue-ready backlog with checkboxes, ids, acceptance criteria, and dependencies in
> [`production-readiness-checklist.md`](production-readiness-checklist.md).

## The shape of the gap

Vellum's **security and correctness** layer is production-grade; its **operability** layer is thin. The work
to be production-ready is almost entirely day-1/day-2 operational plumbing, not new domain features.

Already production-grade — do **not** rebuild:

- encryption at rest with rotation / escrow / HSM / post-quantum; signed commits + chain-of-custody;
- eight quota scopes with two-phase reservation; fleet-wide commit coordination + idempotent commits;
- per-tenant isolation; a Prometheus exporter and `admin.ServerMetrics`;
- an `admin` package with more ops scaffolding than a young project usually has: `AdminService` (operator-
  gated), `MaintenanceMode` (quiesce a project), a `RetentionPolicy` family (history GC by max length), and
  an admin audit trail with a **shipping** sink (`ShippingAuditLog` → SIEM).

Everything below is the missing operability, in priority order.

## P0 — production blockers (do not ship without these)

| Capability | Have | Need |
|---|---|---|
| ✅ **Durable, evolution-safe blob format** ⚠️ | ~~Java serialization~~ → `BinaryVersionCodec` (default) | **DONE** — explicit versioned format behind `VersionCodec`, golden-blob CI test, legacy fallback + `reencode` migration (deep-dive A) |
| ✅ **Versioned DB schema migrations** | ~~`CREATE TABLE IF NOT EXISTS`~~ → `SchemaMigrator` + `VellumSchema` | **DONE** — a `schema_migrations` ledger, ordered idempotent migrations (V1 baseline + additive V2), `verify()`/newer-schema fail-fast, documented zero-downtime path |
| ✅ **Structured logging** | ~~*none*~~ → `logging` package + slf4j-api | **DONE** — slf4j facade (API compiled in, deployer-supplied binding + JSON `logback.xml`), a `CorrelationContext` id minted at the gateway and propagated across the wire (`X-Correlation-Id`) into commit/coordination logs, carrying project/tenant/session — never secrets or model content |
| ✅ **Health / readiness / drain** | ~~`AdminService.metrics`, `MaintenanceMode` (per-*project*)~~ → `NodeHealth` + `HealthProbe` | **DONE** — unauthenticated-cheap `/healthz` (liveness) + `/readyz` (pluggable DB/keyring probes), a two-phase **node drain** (`/readyz`→503 + refuse new commits, then release locks/deregister once in-flight finishes), k8s/HAProxy manifests in `docs/health-and-drain.md` |
| ✅ **Backup / restore / DR — tested** ⚠️ | ~~append-only store (easy to copy)~~ → `StoreBackup` + `IntegrityVerifier` | **DONE** — portable codec-respecting archive (ciphertext at rest under an encrypting codec) with backup/restore + RPO/RTO runbook, integrity verification of both live store and archive, and an end-to-end **key-DR drill** that recovers a tenant's data *and* escrowed keys from nothing (deep-dive B) |
| ✅ **Configuration & secrets** | ~~Java `withX` builders only~~ → `config` package | **DONE** — layered sources with precedence + fail-fast boot validation, a `SecretsProvider` seam keeping credentials out of files, and a schema-generated `docs/config-reference.md` |

The two ⚠️ items are Vellum-specific sharp edges and have deep-dives below; the other four are standard
survivability plumbing. **All six P0 blockers are now shipped** (blob format, schema migrations, structured
logging, config & secrets, health/readiness + drain, backup/restore/DR) — the release gate is clear, and the
remaining work is the P1/P2 day-2 backlog.

## P1 — operational maturity (soon after launch)

| Capability | Have | Need |
|---|---|---|
| ✅ **Distributed tracing** | ~~metrics only~~ → `tracing` seam | **DONE** — JDK-only span seam (no-op default, deployer supplies an OTel/OTLP adapter) instrumenting commit (criticalSection→validate→append), checkout, getChanges, cipher; W3C `traceparent` propagation continuing the client's trace server-side and deriving the trace id from the PROD-03 correlation id |
| ✅ **Alerting / SLOs** | ~~Prometheus exporter~~ → `MetricsTracer` + deploy artifacts | **DONE** — spans→metrics (`vellum_operation_duration_seconds` histograms + error counters), Grafana dashboard + Prometheus alerts on commit latency/latch wait/cipher/error rates, SLOs (commit p99, availability) with page thresholds, and `SecurityEventShipper` forwarding denied key-opens + auth failures to a SIEM |
| ✅ **Retention *execution* & GC** | ~~`RetentionPolicy` / `retentionCandidates` *identify*~~ → `RetentionExecutor` | **DONE** — archive-then-delete executor that prunes only versions not required to resolve any head (re-baseline behind a snapshot; head stays resolvable + integrity-clean), post-prune orphan GC for insert-before-advance debris, cold-storage `ArchiveSink`, every prune audited |
| ✅ **Tenant lifecycle** | ~~per-tenant keys, tenant quota~~ → `TenantLifecycle` | **DONE** — provision (key/quota/ACL seed) + suspend/resume (reversible write block) + **delete via audited crypto-shred** (destroy every key generation *and* escrow copies → history permanently unreadable, log untouched), guarded by irreversible-confirmation + legal-hold (deep-dive B) |
| ✅ **Admin job orchestration** | ~~synchronous admin calls~~ → `CampaignRunner` + `JdbcJobStore` | **DONE** — tracked, resumable, idempotent **campaigns** (per-item checkpoint, bounded retry, operator cancel, lifecycle audit) that survive restarts and coordinate the fleet via an atomic job lease |
| ✅ **Resilience** | ~~throws / fail-closed~~ → `resilience` package | **DONE** — `Retry` (backoff, crypto stays fail-closed) + `CircuitBreaker` (opens fast, never fabricates a result) around DB/keyring, `ReloadableSslContext` for zero-downtime TLS cert rotation, connection-pool sizing/health guidance |
| ✅ **API docs & deploy artifacts** | ~~—~~ → `deploy/*` | **DONE** — OpenAPI spec for the HTTP transport (drift-guarded), a reproducible non-root Dockerfile with cosign/SBOM guidance, and a Helm chart wired to the health probes, `VELLUM_*` config/secrets, and TLS-rotation keystore |

## P2 — scale, polish, governance

- ✅ **Capacity & load-shedding — DONE.** `LoadShedder` caps node-wide in-flight work and sheds the overflow
  with `503` at admission (beyond the per-caller rate limiter), exporting saturation/shed autoscaling gauges
  on `/metrics`. The **per-project serialization ceiling** (single-writer commit coordinator) is measured by
  `CommitCeilingBenchmarkTest` and documented, with mitigations, in `docs/capacity.md`.
- ✅ **Chaos/fault-injection & read replicas — DONE.** `FaultInjectingPersistenceProvider` drives chaos tests
  (failed commit leaves no partial state, reads surfaced-not-corrupting, PROD-12 retry/breaker recover/trip);
  the read-replica topology (writes→primary, lock-free reads→replicas, split at the service level) is
  demonstrated and documented in `docs/chaos-and-replicas.md`.
- ✅ **Governance — DONE.** `WormAuditLog` (append-only, hash-chained tamper-evident audit trail with a
  retention floor), `ResidencyRegistry` (per-tenant region pinning + guard), and a shared `LegalHoldRegistry`
  that overrides retention *and* crypto-shred *and* audit purge. See `docs/governance.md`.
- ✅ **Supply chain — DONE.** The `supply-chain` CI workflow emits a CycloneDX SBOM per build (via a CI-only
  `-Pci` Maven profile, so `mvn -o` is unaffected), gates the release on HIGH/CRITICAL vulnerabilities
  (Trivy), and signs the release image with keyless cosign + a CycloneDX SBOM attestation. See
  `docs/supply-chain.md`.
- ✅ **Admin control UI/CLI — DONE.** `AdminControlApi` is the operator-tier, audited control surface over
  node drain (PROD-04), campaign jobs (PROD-11), and tenant lifecycle + legal hold (PROD-10/16); `AdminCli`
  drives it from a terminal; Grafana (PROD-08) is the observability half; the thin UI is a documented
  presentation layer over the same API. See `docs/admin-control.md`.

**All 18 production-readiness items (P0 + P1 + P2) are now shipped.**

## Deep-dive A — the serialization / blob-format risk (the scariest P0)

`JdbcPersistenceProvider` stores each `Version` as bytes from `JavaSerializationVersionCodec`
(`ObjectOutputStream.writeObject`), and `Version`/`ChangePackage`/operations declare `serialVersionUID = 1L`.
That means **the on-disk format is the Java class shape**. Rename a field, change a type, reorder an
operation class hierarchy — and `decode` of *historical* versions already in the store can fail or silently
misread. This is not a hypothetical: it turns every routine refactor of a domain class into a potential
unreadable-history incident, and it blocks confident evolution of the very types the product is built on.

Options, roughly in order of robustness:

1. **A versioned, explicit wire format** (e.g., a tagged binary or protobuf-style schema) behind the existing
   `VersionCodec` seam, with a format-version byte and per-version upgraders. The `VersionCodec` indirection
   (already used by `EncryptingVersionCodec`) means this can be introduced without touching the engine.
2. **Serialization-compatibility discipline** — freeze the serialized classes, use `serialPersistentFields`
   / custom `readObject`, and a compatibility test that decodes golden blobs from every prior release. Cheap
   to start, brittle long-term.
3. **Re-encode on read/upgrade** — a migration pass (like `reencode`, but format→format) that rewrites old
   blobs to the new format; pairs with (1) for a clean cutover.

Recommendation: adopt (1) behind `VersionCodec` and keep a golden-blob compatibility test in CI from now on.
Until then, treat any change to `Version`/`ChangePackage`/operation classes as a format-breaking change.

## Deep-dive B — deletion under an append-only log (a design strength, if built)

Append-only immutable history conflicts with right-to-erasure / tenant-delete — you cannot mutate the log to
remove data. Vellum has an elegant escape hatch it should make first-class: **crypto-shredding**. Because
`EncryptingVersionCodec` seals every version with the tenant's key from the `TenantKeyring`, destroying that
tenant's key (all generations) renders the tenant's entire encrypted history permanently unreadable —
effective, irreversible deletion **without touching the append-only log**.

To make it production-grade:

- a first-class, **audited** "delete tenant" operation that revokes + destroys every key generation for the
  tenant (reusing the revocation machinery), records the action in the admin audit trail, and reports what
  became unreadable;
- guardrails: escrow/backup interplay (a shredded key must be gone from escrow too, or it isn't deleted),
  irreversibility confirmation, and a grace/hold window for legal hold;
- a caveat to document: shredding requires the project to have been sealed under a tenant key — unencrypted
  or shared-key data has no crypto-shred path and needs a different story.

This turns the append-only-vs-erasure tension (which usually blocks compliance for event-sourced systems)
into a Vellum advantage.

## Two design strengths that change the priority math

1. **Append-only immutable versions** make backup ("copy a log"), recovery, and integrity verification far
   easier than a mutable store.
2. **Crypto-shredding** (deep-dive B) resolves the erasure/immutability tension that usually blocks
   compliance for append-only systems.

## Sequencing

```text
P0  (survivability, gates everything)
  1. versioned blob format behind VersionCodec + golden-blob CI test   ← unblocks all future refactors
  2. versioned DB schema migrations
  3. structured logging + correlation ids
  4. health/readiness + node drain
  5. backup/restore/DR (incl. key DR), rehearsed
  6. config + secrets management
P1  (day-2 ops)
  tracing · alerting/SLOs + SIEM · retention execution + orphan GC ·
  tenant lifecycle (crypto-shred delete) · admin job orchestration · resilience · OpenAPI + deploy artifacts
P2  (scale + governance)
  load-shedding/capacity · chaos · WORM/residency/legal-hold · supply chain · admin control UI/CLI
```

**Bottom line:** the security/correctness layer is production-grade; the operability layer is the gap. Fix
the **blob-format** and **schema-migration** risks first (they gate every release), add the basic
survivability plumbing (logging, health/drain, backup-DR, config/secrets), then day-2 ops. The admin UI is
real work but it is the last mile — it rides on the admin API these P0/P1 items build out.


## Reconciled against the code

The Status line records that this note is the **assessment that set the roadmap**, and that current state
lives in the checklist. This section is that reconciliation. Unlike the sibling design notes, this one
proposes no vocabulary of its own — a sweep of every type name it cites found **no name that the code does not
still carry**, because the note was written against the code that already existed and named only what it
found. What it *predicted* was capability, and that is what the checklist tracks item by item.

So the reconciliation is a pointer plus one correction:

| This note's P0/P1/P2 line | Where it landed |
|---|---|
| versioned blob format behind `VersionCodec` | `server/codec/{VersionCodec,JavaSerializationVersionCodec}` — PROD-01 |
| versioned DB schema migrations | `server/persistence/SchemaMigrator` — PROD-02 |
| structured logging + correlation ids | `logging/CorrelationContext` (**not** a `CorrelationId` type) — PROD-03 |
| tracing | `tracing/{TraceContext,SpanContext}` — PROD-07 |
| retention execution + orphan GC | `admin/retention/RetentionPolicy` — PROD-09 |
| WORM / legal-hold | `governance/WormAuditLog` — PROD-16 |
| admin job orchestration | `api/admin/Job` — PROD-11 |
| key DR | `crypto/TenantKeyring` — PROD-05 |

The one item this note's "bottom line" would still get wrong today is **deploy artifacts**: PROD-18 shipped
the OpenAPI spec, Helm chart and image *recipe*, but `deploy/Dockerfile` cannot build the current reactor
layout, so that criterion stands at `[~]`, not `[x]`. Everything else in the P0/P1 survivability list is
built and referenced from the checklist entry that claims it.
