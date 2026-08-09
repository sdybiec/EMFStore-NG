# Design note — The server package, decomposed into sub-packages

**Status:** as-built (the package tree matches this note) · **Scope:** how `server` was split from a
72-file catch-all into a small service facade over seven cohesive sub-packages, and the rule for what stays
at the top level · **Related:** [persistence-and-fleet-coordination.md](persistence-and-fleet-coordination.md),
[history-audit-projection.md](history-audit-projection.md); spec §3 (service interface), §7 (optimistic
commit), §12 (persistence seam), §13.2 (quotas), §14.7 (sessions). **Grounded in**
`server/{RepositoryService,SecuredRepositoryService,VersioningEngine}.java` and the sub-packages
`server/{quota,persistence,commit,codec,lock,snapshot,resolver}`.

> **Update — the contract slice moved out (ADR 0001, extraction #1).** The client↔server *contract* —
> `RepositoryEndpoint`, `CommitRejectedException`, the checkout value type `CheckoutResult` (was nested in
> `RepositoryService`), and the lock contract `LockToken`/`LockUnavailableException` (were nested in / beside
> `LockManager`) — has been relocated to a neutral top-level **`api`** package so the client no longer imports
> `server`. Extraction #1b moved the eight `*QuotaExceededException` types out of `server.quota` into
> **`api.quota`** (they are reconstructed by the transport client from an HTTP status, so they are contract, not
> engine), and the admin/DTO slice then moved the `QuotaUsage` value type there too. `server.quota` keeps only
> the quota *engine* (the SPI + `InMemory`/`Jdbc` backends). The same slice promoted the verification DTOs nested
> in `server.codec.IntegrityVerifier` — `Report`/`Problem` — to top-level **`api.backup`** types
> (`IntegrityReport`/`IntegrityProblem`); the verifier *engine* stays in `server.codec`. Finally it relocated the
> **admin-surface DTOs** the operator client reconstructs — `Job`, `JobStatus`, `TenantStatus`, `AuditEvent`,
> `AdminNotConfiguredException` (whole-type moves), plus the ones promoted from stateful admin classes
> (`NodeHealth.State`/`Readiness` → `NodeState`/`NodeReadiness`, `HealthProbe.Result` → `ProbeResult`,
> `AdminControlApi.AclGrant`/`SnapshotInterval`) — into **`api.admin`**; the `NodeHealth` monitor, the
> `HealthProbe` SPI, the `AdminControlApi` service, and the audit/job engines stay server-side. With that the
> whole client tier imports only the neutral `api.*` contract. See
> [ADR 0001](../adr/0001-repository-module-split.md). The
> top of `server` now holds the *implementations* of that contract; the paragraphs below predate the move and
> describe the interface/exception as still living in `server`.

---

> **`server` is a facade, not a bucket.** The top level holds only the service surface; every self-contained
> concern behind it lives in a named sub-package. Where a type lives now tells you what it does.

## The problem

`server` had accreted to **72 files** — nearly double the next-largest package — mixing seven unrelated
concerns next to the core service: quota budgets, distributed locks, version codecs, the persistence SPI and
its schema tooling, snapshot policy, commit-attribution resolvers, and commit coordination. Size was the
symptom; the real cost was that "where does this type live?" had one answer for everything, so the package
stopped carrying intent. Sibling packages (`security`, `crypto`, `signing`, `migration`) already modeled the
pattern — these clusters were the same kind of thing left un-extracted.

## The rule

One cohesive concern per sub-package. A cluster earns extraction when it is a **self-contained subsystem** —
an SPI plus its `InMemory`/`Jdbc` backends and exceptions — that the core service *consumes* rather than *is*.
The top level keeps only the **service surface**: the interface clients call, its secured wrapper, the engine
behind it, the sync/endpoint split, and the one exception that surface throws.

## The map

| Package | Files | Concern |
|---------|------:|---------|
| `server` (top) | 5 | the service surface — `RepositoryService`, `SecuredRepositoryService`, `VersioningEngine`, `RepositoryEndpoint`, `CommitRejectedException` |
| `server.quota` | 32 | commit budgets & enforcement — `CommitQuota`/`IdentityQuota` hierarchy, seven per-dimension quotas (branch, project, role, tenant, metamodel-type, operation-type, windowed) each with `InMemory`/`Jdbc` backends, `QuotaUsage`, `OperationClassifier` |
| `server.persistence` | 9 | storage SPI & schema — `PersistenceProvider` (+`InMemory`/`Jdbc`), `PersistenceException`, `SchemaMigrator`/`Migration`/`VellumSchema`/`SchemaMigrationException`, `StoreBackup` |
| `server.commit` | 6 | commit sequencing & idempotency — `CommitCoordinator` (+`Jdbc`/`Local`), `CommitTokenStore` (+`InMemory`/`Jdbc`) |
| `server.codec` | 5 | version serialization & integrity — `VersionCodec` (+`Binary`/`JavaSerialization`/`Encrypting`), `IntegrityVerifier` |
| `server.lock` | 5 | distributed locking — `LockManager`, `LockStore` (+`InMemory`/`Jdbc`), `LockUnavailableException` |
| `server.snapshot` | 5 | snapshot cadence — `SnapshotPolicy`/`ConfigurableSnapshotPolicy` (+`InMemory`/`Jdbc`), `SnapshotSource` |
| `server.resolver` | 5 | commit attribution — `TenantResolver` (+`Map`/`Single`), `RoleResolver` (+`Acl`), feeding the quota subsystem |

## Coupling kept honest, not hidden

Most clusters (quota, lock, resolver, commit) are code-independent of their siblings — only javadoc links
crossed the boundary. Two are genuinely two-way coupled to the persistence layer, and the split keeps those
edges as **explicit back-imports in both directions** rather than pretending they don't exist:

- `server.codec` — the codecs throw `persistence.PersistenceException`; `IntegrityVerifier` scans a
  `persistence.PersistenceProvider`; and `persistence.JdbcPersistenceProvider`/`StoreBackup` consume the
  codecs and verifier.
- `server.snapshot` — `JdbcSnapshotPolicy` throws `persistence.PersistenceException`, and `SnapshotSource`
  exposes `RepositoryService.CheckoutResult` (the core service implements `SnapshotSource`).

Naming the owner (`persistence`, `codec`) makes the dependency direction legible where the flat package hid it.

## What stayed at the top, and why `commit` did not

`commit` is a judgment call worth recording. The versioning engine *calls* the coordinator to sequence every
write, so it reads as core — but commit coordination is a **store-backed subsystem** (an SPI with `Jdbc`/`Local`
backends and a durable idempotency ledger), exactly the shape that earns a sub-package. It is a collaborator
of the service, not part of the service surface, so it moved. The five that stayed are the surface itself:
the client-facing interface, its auth wrapper, the engine, the sync/endpoint split, and the rejection it
raises.

## Preserved behavior

Seven extractions, each its own reviewable commit, each a set of git-detected **renames** (history intact for
`blame`), each proven by the full suite green at **882 tests**. No production code logic changed — only
package declarations, imports, and visibility left as-is (every extracted type was already `public`; the two
cluster-internal keyed-quota classes stayed package-private within `server.quota`).

## Bottom line

`server` went from a 72-file dumping ground to a five-file facade over seven named subsystems. The invariant
now holds structurally: the top level is what a client talks to, and everything it *uses* to answer —
budgets, storage, coordination, codecs, locks, snapshots, attribution — sits in a package that says so.
