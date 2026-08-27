# Design note — The server package, decomposed into sub-packages

**Status:** as-built, audited against the code (see [Audited against the code](#audited-against-the-code) for
what had drifted) · **Scope:** how `server` was split from a 72-file catch-all into a small service facade over
cohesive sub-packages — seven at the time of the split, eight today — and the rule for what stays at the top
level · **Related:** [persistence-and-fleet-coordination.md](persistence-and-fleet-coordination.md),
[history-audit-projection.md](history-audit-projection.md); spec §3 (service interface), §7 (optimistic
commit), §12 (persistence seam), §13.2 (quotas), §14.7 (sessions). **Grounded in**
`server/{RepositoryService,SecuredRepositoryService,VersioningEngine}.java` and the sub-packages
`server/{quota,persistence,commit,codec,lock,snapshot,resolver,tag}`.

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

Counts are current. Where they differ from the extraction commits, the reason is almost always the `api.*`
relocation described in the update block above — contract types left for `api`, engines stayed — or a
subsystem that has grown since. Both are called out in the last column.

| Package | Files | Concern |
|---------|------:|---------|
| `server` (top) | 6 | the service surface — `RepositoryService`, `SecuredRepositoryService`, `VersioningEngine`, `SoftConflictService` (server-side model-integrity checks, spec §8.5), `RepositoryReachableBlobs` (the production blob keep-set walk), and `ChannelReauthorization` (the shared periodic re-gate for held-open channels). `RepositoryEndpoint` and `CommitRejectedException` were here at the split and are now in `api` |
| `server.quota` | 23 | commit budgets & enforcement — `CommitQuota`/`IdentityQuota` hierarchy, seven per-dimension quotas (branch, project, role, tenant, metamodel-type, operation-type, windowed) each with `InMemory`/`Jdbc` backends, `OperationClassifier`. Was 32: the eight `*QuotaExceededException` types and `QuotaUsage` are contract, and moved to `api.quota` |
| `server.persistence` | 13 | storage SPI & schema — `PersistenceProvider` (+`InMemory`/`Jdbc`), `PersistenceException`, `SchemaMigrator`/`Migration`/`VellumSchema`/`SchemaMigrationException`, `StoreBackup`, plus the read-cache layer added since (`SnapshotCache` SPI + `BoundedSnapshotCache`, `CachingPersistenceProvider`, `CachingProviderFactory`) |
| `server.commit` | 6 | commit sequencing & idempotency — `CommitCoordinator` (+`Jdbc`/`Local`), `CommitTokenStore` (+`InMemory`/`Jdbc`) |
| `server.codec` | 6 | version serialization & integrity — `VersionCodec` (+`Binary`/`JavaSerialization`/`Encrypting`), `IntegrityVerifier` (its `Report`/`Problem` promoted to `api.backup`), and `ProjectHistoryBundle` (the whole-history export format, spec §13.4) |
| `server.lock` | 4 | distributed locking — `LockManager`, `LockStore` (+`InMemory`/`Jdbc`). `LockUnavailableException` moved to `api` with the lock contract |
| `server.snapshot` | 5 | snapshot cadence — `SnapshotPolicy`/`ConfigurableSnapshotPolicy` (+`InMemory`/`Jdbc`), `SnapshotSource` |
| `server.resolver` | 5 | commit attribution — `TenantResolver` (+`Map`/`Single`), `RoleResolver` (+`Acl`), feeding the quota subsystem |
| `server.tag` | 2 | named version tags — `TagStore` SPI + `InMemoryTagStore`; a label bound to a `VersionId`, unique per project, re-tagging moves it. **Added after the split**, by the rule below rather than by it: a store-backed subsystem the service consumes, so it arrived as its own package instead of at the top level |

## Coupling kept honest, not hidden

Most clusters (quota, lock, resolver, commit) are code-independent of their siblings — only javadoc links
crossed the boundary. Two are genuinely two-way coupled to the persistence layer, and the split keeps those
edges as **explicit back-imports in both directions** rather than pretending they don't exist:

- `server.codec` — the codecs throw `persistence.PersistenceException`; `IntegrityVerifier` scans a
  `persistence.PersistenceProvider`; and `persistence.JdbcPersistenceProvider`/`StoreBackup` consume the
  codecs and verifier.
- `server.snapshot` — `JdbcSnapshotPolicy` throws `persistence.PersistenceException`, and `SnapshotSource`
  exposes `CheckoutResult` (the core service implements `SnapshotSource`). That type was
  `RepositoryService.CheckoutResult` when this was written; extraction #1 promoted it to the neutral
  top-level `api.CheckoutResult`, so this edge no longer points back at the service at all.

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
`blame`). No production code logic changed — only package declarations, imports, and visibility left as-is
(every extracted type was already `public`; the two cluster-internal keyed-quota classes stayed
package-private within `server.quota`). Each was proven by the full suite green **at 882 tests, the count as
of those commits** — `6fd240a`, the first of them, records it in as many words. That is a historical record of
what the extractions preserved, not a current figure; the reactor is far past it. Read the suite size off the
build, never off this line.

## Bottom line

`server` went from a 72-file dumping ground to a six-file facade over eight named subsystems (seven at the
split; `tag` arrived later, and arrived as a package rather than as top-level files, which is the rule working
after the fact). The invariant holds structurally: the top level is what a client talks to, and everything it
*uses* to answer — budgets, storage, coordination, codecs, locks, snapshots, attribution, tags — sits in a
package that says so.

## Audited against the code

Re-read against `src/main` alongside the [transport note's audit](transport-package-structure.md#audited-against-the-code),
which turned up the same defect class here.

**The table was a fossil of the pre-`api` tree, sitting directly beneath an update block describing the very
moves that invalidated it.** Every relocation in that block — the quota exceptions and `QuotaUsage` to
`api.quota`, `RepositoryEndpoint`/`CommitRejectedException`/`LockToken`/`LockUnavailableException`/`CheckoutResult`
to `api`, `Report`/`Problem` to `api.backup` — shows up as a wrong number in the table below it, and
`server` (top) and `server.lock` still *listed by name* types that had left. Prose and table drifted apart
because only one of them was edited. **An update block is not an update: the map it invalidates has to change
in the same commit, or the note now says two things.**

**Six of eight counts were wrong**, in both directions: `quota` 32 → 23 and `lock` 5 → 4 (types left for
`api`), `server` (top) 5 → 6, `persistence` 9 → 13, and `codec` 5 → 6 (subsystems grew). Only `commit`,
`snapshot`, and `resolver` were untouched. The drift is not decay in one direction, which is worth knowing: a
count can be stale because things left *or* because things arrived, and only one of those feels like rot.

**An entire eighth sub-package was missing.** `server.tag` (`TagStore` + `InMemoryTagStore`) is consumed by
`RepositoryService` and `RepositoryHttpServer` and appears nowhere in the note, while "seven sub-packages"
appeared in the status line and the bottom line. The satisfying part is *why* it exists as a package: nobody
consulted this note when adding it, and it landed in the right shape anyway — a store-backed subsystem the
service consumes, exactly the rule §The rule states. A decomposition rule that holds when nobody is looking
at it has actually been internalised into the code, which is the only place it can do any work.

**Three new top-level types arrived without the note noticing** — `SoftConflictService`,
`RepositoryReachableBlobs`, and `ChannelReauthorization`, the last added days ago by this same programme of
work. Each is arguably service surface, so none violates the rule; but "the top level keeps only the service
surface" is a claim that needs re-checking every time the top level grows, and nothing was re-checking it.

**"882 tests" read as live** when it was a record of the extraction commits. Confirmed genuine — `6fd240a` and
its siblings say so in their messages — and now marked as of-those-commits.
