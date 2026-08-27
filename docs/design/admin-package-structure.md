# Design note — The admin package, decomposed into operator subsystems

**Status:** as-built, audited against the code (see [Audited against the code](#audited-against-the-code) for
what had drifted) · **Scope:** how `admin` was split from a 39-file catch-all into a small control surface over
six operator subsystems, the dependency order the split followed, and how package-private test seams were
preserved · **Related:**
[server-package-structure.md](server-package-structure.md),
[transport-package-structure.md](transport-package-structure.md) (the sibling decompositions),
[admin-operator-ui.md](admin-operator-ui.md), [`../admin-control.md`](../admin-control.md); spec §13.1 (admin
service), §11 (mining/campaigns), §13.2 (quotas), §14.7 (fleet). **Grounded in**
`admin/{AdminControlApi,AdminService,AdminCli,AdminNotConfiguredException}.java` and the sub-packages
`admin/{audit,retention,job,health,event,tenant}`.

---

> **`admin` is a control surface over six operator subsystems.** The top level is what an operator drives;
> each independent concern behind it — audit, retention, jobs, health, events, tenancy — lives in its own
> package.

## The problem

`admin` had grown to **39 files** — the largest package in the repo after the `server` split — and, like the
old `server`, it was not one thing. It held six *independent* operator subsystems (audit logging is not job
scheduling is not retention policy is not health probing), each already carrying the `Interface` +
`InMemory` + `Jdbc` triad shape, all in one flat namespace behind the control API. Size was the symptom; the
tell was that six unrelated concerns answered to the same package.

## The map

Counts are current. Four of them are lower than at the split, all for one reason: the admin/DTO slice of
ADR 0001 moved the value types the *operator client* reconstructs into the neutral `api.admin` package,
leaving the engines here. That slice is written up in
[server-package-structure.md](server-package-structure.md); its effect on this map is noted per row.

| Package | Files | Concern |
|---------|------:|---------|
| `admin` (top) | 3 | the control surface — `AdminControlApi` (the operator API), `AdminService`, `AdminCli`. `AdminNotConfiguredException` was here at the split and is now in `api.admin`, as are `AdminControlApi`'s promoted nested types (`AclGrant`, `SnapshotInterval`) |
| `admin.audit` | 7 | the audit trail — `AuditLog` SPI (`InMemory`/`Jdbc`), the `AuditSink` chain (`JsonLines`/`Shipping`), `SecurityEventShipper`. The `AuditEvent` DTO moved to `api.admin` |
| `admin.retention` | 10 | history caps & pruning — the `RetentionPolicy` family (`KeepAll`/`MaxHistoryLength`), the `QuotaPolicy` family (`MaxVersions`/`Unlimited`/`QuotaExceededException` — this one is retention's own, distinct from the `api.quota` commit-budget exceptions), `RetentionExecutor`, and the `ArchiveSink` (`InMemory`) pruned versions are archived to |
| `admin.job` | 4 | campaign/maintenance jobs — the `JobStore` SPI (`InMemory`/`Jdbc`, row-locked claim lease), `CampaignRunner`. The `Job`/`JobStatus` DTOs moved to `api.admin` |
| `admin.health` | 4 | health & drain — `HealthProbe`, `NodeHealth` (the drain lifecycle), `MaintenanceMode`, `ServerMetrics`. Their nested result types were promoted to `api.admin` — `NodeHealth.State`/`Readiness` → `NodeState`/`NodeReadiness`, `HealthProbe.Result` → `ProbeResult` — so the monitors stay server-side while what they report is contract |
| `admin.event` | 4 | the admin event bus — `AdminEvent`, `AdminEventBus` (`InMemory` + the JDBC DB-tail fan-out the console streams) |
| `admin.tenant` | 2 | tenant lifecycle — `TenantLifecycle` (nested `Provisioning` SPI), `TenantNotWritableException`. The `TenantStatus` DTO moved to `api.admin` |

## Extraction order — audit is the hub

The clusters are mostly independent, with one dependency star: **`audit` is a hub** — `job` (campaigns audit
each step), `retention` (pruning is audited), and `tenant` (lifecycle transitions are audited) all charge
events to `AuditLog`. So `audit` was extracted **first**; the three dependents then back-import
`admin.audit` rather than the reverse. `health` and `event` are self-contained leaves; the control surface at
the top imports from all six. Every cross-package edge is an explicit import, and the only would-be cycle
(`AdminEventBus` ↔ `AdminControlApi`) turned out to be a javadoc link, not a code edge — so there is no cycle.

## Package-private test seams — move the test, not the wall

Every extracted `server` type was `public`, so its tests stayed put. `admin` is different: three types keep
**package-private test seams** — injectable-clock constructors on `SecurityEventShipper` and `CampaignRunner`,
and `JdbcAdminEventBus.tail()` (a DB-tail probe). White-box tests in the flat `admin` test package reached
them by same-package access. Two ways to keep those compiling after the move: widen the seams to `public`, or
move the tests. The split moves the three tests (`SecurityEventShipperTest`, `CampaignRunnerTest`,
`JdbcAdminEventBusTest`) into their sub-package test dirs, keeping the seams package-private. A test that
x-rays internals belongs in the package it x-rays; when that package moves, the test moves with it. The other
admin tests use the public API and stayed where they were.

## Preserved behavior

Six extractions, each its own reviewable commit in dependency order (`audit` first), each a set of
git-detected **renames** — including the three relocated tests — with history intact for `blame`. No
production logic changed: only package declarations, imports, and the deliberate choice to move three tests
rather than widen visibility. Each was proven by the full suite green **at 882 tests, the count as of those
commits** — `90e2e5b`, the first of them, records it in as many words. A historical record of what the
extractions preserved, not a current figure; read the suite size off the build, never off this line.

## Bottom line

`admin` went from a 39-file catch-all to a three-file control surface over six named subsystems. The invariant
matches its siblings' (`server`, `transport`): the top level is the surface an operator drives, and every
subsystem it *coordinates* — audit, retention, jobs, health, events, tenancy — sits in a package that says so.

## Audited against the code

Re-read against `src/main` alongside the [transport](transport-package-structure.md#audited-against-the-code)
and [server](server-package-structure.md#audited-against-the-code) notes, which turned up the same defect
class in all three.

**Four counts were stale, all from one cause, and the note never mentioned that cause.** `admin` (top) 4 → 3,
`audit` 8 → 7, `job` 6 → 4, `tenant` 3 → 2 — every one of them a DTO leaving for `api.admin` in the ADR 0001
admin/DTO slice, which this note does not reference at all. The relocation *is* written up, in
`server-package-structure.md`'s update block; it just changed this note's numbers without changing this note.
**A refactor documented in the note where it started is undocumented in every other note it touched**, and the
only thing that connects them is a reader who happens to have read both. The map now states the cause per row
and links the slice.

**The rows kept naming types that had left.** `AuditEvent`, `Job`, `JobStatus`, `TenantStatus`, and
`AdminNotConfiguredException` were still listed as members of packages they no longer live in — worse than a
wrong count, because a wrong count is at least visibly a number, while a name in a list reads as a fact about
where to look. Same for `NodeHealth`'s nested `State`/`Readiness` and `HealthProbe.Result`, promoted to
`api.admin` as `NodeState`/`NodeReadiness`/`ProbeResult`; the `health` row's *count* was right, so nothing
about it looked stale.

**What was right:** the extraction-order story (`audit` as the hub, the `AdminEventBus` ↔ `AdminControlApi`
would-be cycle being javadoc rather than code), the package-private test-seam narrative and all three
relocated tests, and the `retention` and `event` rows exactly as written. `retention`'s own
`QuotaExceededException` is genuinely distinct from the `api.quota` commit-budget family — now said out loud,
since two same-named exceptions in one repo is exactly the thing a reader will assume is a documentation
error.
