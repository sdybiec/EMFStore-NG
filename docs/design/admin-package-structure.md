# Design note — The admin package, decomposed into operator subsystems

**Status:** as-built (the package tree matches this note) · **Scope:** how `admin` was split from a 39-file
catch-all into a four-file control surface over six operator subsystems, the dependency order the split
followed, and how package-private test seams were preserved · **Related:**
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

| Package | Files | Concern |
|---------|------:|---------|
| `admin` (top) | 4 | the control surface — `AdminControlApi` (the operator API), `AdminService`, `AdminCli`, `AdminNotConfiguredException` |
| `admin.audit` | 8 | the audit trail — `AuditLog` SPI (`InMemory`/`Jdbc`), `AuditEvent`, the `AuditSink` chain (`JsonLines`/`Shipping`), `SecurityEventShipper` |
| `admin.retention` | 10 | history caps & pruning — the `RetentionPolicy` family (`KeepAll`/`MaxHistoryLength`), the `QuotaPolicy` family (`MaxVersions`/`Unlimited`/`QuotaExceededException`), `RetentionExecutor`, and the `ArchiveSink` (`InMemory`) pruned versions are archived to |
| `admin.job` | 6 | campaign/maintenance jobs — `Job`/`JobStatus`, the `JobStore` SPI (`InMemory`/`Jdbc`, row-locked claim lease), `CampaignRunner` |
| `admin.health` | 4 | health & drain — `HealthProbe`, `NodeHealth` (nested `State`/`Readiness`, the drain lifecycle), `MaintenanceMode`, `ServerMetrics` |
| `admin.event` | 4 | the admin event bus — `AdminEvent`, `AdminEventBus` (`InMemory` + the JDBC DB-tail fan-out the console streams) |
| `admin.tenant` | 3 | tenant lifecycle — `TenantLifecycle` (nested `Provisioning` SPI), `TenantStatus`, `TenantNotWritableException` |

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
git-detected **renames** — including the three relocated tests — with history intact for `blame`, and each
proven by the full suite green at **882 tests**. No production logic changed: only package declarations,
imports, and the deliberate choice to move three tests rather than widen visibility.

## Bottom line

`admin` went from a 39-file catch-all to a four-file control surface over six named subsystems. The invariant
matches its siblings' (`server`, `transport`): the top level is the surface an operator drives, and every
subsystem it *coordinates* — audit, retention, jobs, health, events, tenancy — sits in a package that says so.
