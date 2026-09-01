# Admin campaigns (job orchestration)

Some administrative actions touch a whole fleet's worth of data and take a long time: re-encoding every
version after a key rotation, re-baselining a migration, bulk re-ACLing, deleting a tenant. Vellum runs these
as **campaigns** — tracked, resumable, idempotent jobs (production-readiness PROD-11) — so a node restart, a
transient failure, or an operator cancel never leaves the fleet half-done or double-done.

## The model

- [`Job`](../repository-core/src/main/java/com/humanfactor/emf/repository/api/admin/Job.java) — an immutable snapshot: `type`,
  `target`, `status`, a `completed`/`total` checkpoint into a work-list, a `cancelRequested` flag, and the
  `owner`/`leaseExpiry` fleet lease.
- [`JobStore`](../repository-server/src/main/java/com/humanfactor/emf/repository/admin/job/JobStore.java) — durable, fleet-shared
  storage. [`JdbcJobStore`](../repository-server/src/main/java/com/humanfactor/emf/repository/admin/job/JdbcJobStore.java) makes a
  campaign **survive a restart** (the checkpoint is persisted) and **coordinate the fleet** (an atomic
  `claim` lease, `SELECT … FOR UPDATE`, so only one node runs a job). `InMemoryJobStore` is the reference.
- [`CampaignRunner`](../repository-server/src/main/java/com/humanfactor/emf/repository/admin/job/CampaignRunner.java) — drives a job
  over a work-list, checkpointing after every item.

## Guarantees

| Property | How |
|---|---|
| **Fleet-coordinated** | the runner `claim`s the job's lease first; a second node's `run` returns immediately |
| **Resumable across restarts** | it starts from the persisted `completed` checkpoint — a node that dies is picked up (by itself, or another node once the lease expires) exactly where it stopped |
| **Retryable** | a failing item is retried up to a bound; then the job goes `FAILED` (its checkpoint preserved) |
| **Idempotent** | the step must be idempotent — the item at the checkpoint boundary may re-run after a crash |
| **Cancellable** | an operator's `requestCancel` is observed at the next item boundary |
| **Auditable** | start, each item, and the terminal outcome recorded in the `AuditLog` |

```
PENDING ──claim──▶ RUNNING ──▶ COMPLETED
                      │  └─────▶ FAILED     (retries exhausted; checkpoint kept)
                      └────────▶ CANCELLED  (operator)
```

## Running a campaign

```java
JobStore jobs = new JdbcJobStore(dataSource);           // fleet-durable
CampaignRunner runner = new CampaignRunner(jobs, auditLog, nodeId)
        .withMaxAttempts(3)
        .withLeaseMillis(30_000);

// e.g. re-encode every project after a tenant key rotation
List<String> projectIds = repository.projectIdsForTenant("acme");
jobs.create(Job.pending("reencode-acme-2026-08", "key-rotation-reencode", "tenant:acme", projectIds.size()));

Job result = runner.run("reencode-acme-2026-08", projectIds,
        projectId -> persistence.reencode(projectId));  // idempotent step
```

Every node in the fleet can call `run` with the same job id and work-list; the lease ensures exactly one
executes, and if it dies another resumes from the checkpoint. An operator watches via `jobs.list()` /
`jobs.find(id)` and stops a campaign with `jobs.requestCancel(id)`.

## Fleet coordination in one place

`claim` is the same lease pattern as `JdbcLockStore`: a transaction takes `SELECT … FOR UPDATE` on the job
row, then claims it only if it is not terminal and not under another node's live lease. `checkpoint` doubles
as a heartbeat (it extends the lease) and is a no-op if the lease was lost — so a node whose lease expired
and was taken over stops rather than double-processing. This is what makes a campaign safe to run from every
node without central coordination beyond the shared store.

## Running one against a live node

`ServerLauncher` builds the runner and registers this node's campaign types on `AdminControlApi`, so an
operator starts one over the admin surface or the console rather than by writing the Java above:

```
vellum> campaigns
orphan-gc retention
vellum> campaign-run retention
retention-1756684800000 COMPLETED 3/3
```

Two types ship today, both over "every project in the store": `retention` prunes each branch's history past the
`vellum.retention.keep-versions` window, and `orphan-gc` collects versions no head reaches. `AdminControlApi
.startCampaign` creates the `Job`, then puts the work-list through the runner — lease, per-item checkpoint,
bounded retry, cancellation at each item boundary, and the audit trail. It runs on the calling thread, so the
operator sees the outcome.

Before this the admin API could **list and cancel** jobs that nothing created and nothing ran: a job viewer
over a runner with no caller.

## Who uses it

Campaigns are the execution vehicle for the heavy admin actions:

- **key-rotation → reencode** — re-seal every version under the new key generation;
- **migration / rebaseline** — apply a metamodel migration across projects;
- **bulk re-ACL** — apply an authorization change fleet-wide;
- **tenant-delete** ([PROD-10](design/production-readiness-checklist.md)) — the audited crypto-shred delete
  runs as a campaign so it is resumable and fully recorded.
