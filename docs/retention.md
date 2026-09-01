# History retention & orphan GC

Vellum's history is append-only, but a deployment still needs to bound growth and clean up crash debris
(production-readiness PROD-09). The [`RetentionPolicy`](../repository-server/src/main/java/com/humanfactor/emf/repository/admin/retention/RetentionPolicy.java)
*identifies* prunable versions; [`RetentionExecutor`](../repository-server/src/main/java/com/humanfactor/emf/repository/admin/retention/RetentionExecutor.java)
*executes* the prune — safely, archiving then deleting, and **never removing a version required to resolve a
branch head**.

## The safety invariant

`resolve(target)` walks back to the nearest ancestor **snapshot** and replays forward — it never follows that
snapshot's predecessor. So the versions a head needs are exactly:

> {the head's nearest snapshot} ∪ {the path from that snapshot up to the head}

Everything **older** than a head's anchoring snapshot is prunable: no resolve will ever replay it. Pruning it
is a **re-baseline** — the snapshot becomes the new effective root. `IntegrityVerifier` knows this: a snapshot
version whose predecessor is absent is a valid re-baseline anchor, not corruption (it matches exactly what
`resolve` does).

The executor computes, over **all** branch heads:

- **required-to-resolve** — each head's nearest-snapshot-to-head chain. Never pruned.
- **reachable** — everything reachable from any head via `previous()` and `mergedFrom()`. Prunable history
  lives here; anything *outside* is an orphan.
- **referenced merge parents** — kept so a retained merge version never dangles.

A policy candidate is pruned only if it is reachable history, **not** required-to-resolve, not a referenced
merge parent, and not a branch head. Anything the policy selects but that fails these tests is **skipped**
(reported in `skippedUnsafe`) — the invariant wins over the policy.

## Two kinds of removal

| | What | Why |
|---|---|---|
| **Retention prune** | policy candidates that pass the safety tests | bound history growth (re-baseline old history behind a snapshot) |
| **Orphan GC** | versions reachable from no branch head | debris of an **insert-before-advance** crash (a version appended, but the branch head never advanced to it) |

Orphan GC runs on the **post-prune** graph, so it also collects versions the prune just stranded — e.g. an
old root left disconnected once the middle history is re-baselined.

## Archive then delete

Every removed version is handed to an [`ArchiveSink`](../repository-server/src/main/java/com/humanfactor/emf/repository/admin/retention/ArchiveSink.java)
(cold storage — object store, WORM bucket; [`InMemoryArchiveSink`](../repository-server/src/main/java/com/humanfactor/emf/repository/admin/retention/InMemoryArchiveSink.java)
is the reference) **before** it is deleted from the live store, so a prune is never a pure loss — the history
can be produced for audit, legal hold, or a cold restore. Every removal is recorded in the `AuditLog`.

```java
RetentionExecutor executor = new RetentionExecutor(store, coldStorage, auditLog);
RetentionExecutor.Report report = executor.execute("proj", Branch.DEFAULT,
        new MaxHistoryLengthRetentionPolicy(100)); // keep newest 100, re-baseline older behind a snapshot
// report.pruned(), report.orphansCollected(), report.skippedUnsafe()

executor.collectOrphans("proj"); // orphan GC only, e.g. on a schedule after crashes
```

## Guarantees, proven

`RetentionExecutorTest` drives a 12-commit history (snapshots at seq 5 and 10) and asserts, after a prune:

- the head still **resolves** to the correct materialized model (safety invariant);
- the store passes **`IntegrityVerifier`** (the re-baseline anchor is a valid root);
- a version **required to resolve** is skipped, not pruned, even when a hostile policy selects it;
- **orphan** rows from a simulated insert-before-advance crash are collected;
- every pruned and GC'd version is **archived** and **audited**.

## How the server runs it

`ServerLauncher` builds the executor over the same store the commit path writes, with the node's audit log and
the legal-hold registry attached. It runs two ways:

- **on demand**, as the `retention` and `orphan-gc` campaigns (see [campaigns](campaigns.md));
- **on a timer**, when `vellum.retention.interval` is set — one daemon thread, one project at a time, first run
  one interval after boot so a restart loop cannot become a prune loop. A failure on one project is audited as
  `retention-sweep-failed` and the sweep continues to the next.

`vellum.retention.keep-versions` (default 50) sets how many recent versions of a branch are off the table before
the safety rules above decide what of the rest can actually go.

`vellum.retention.archive.dir` names the cold-storage destination. Set it and every pruned version is written
to `<dir>/<project>/<versionId>.vv` — via a `.tmp` sibling and an atomic move, so a crash cannot leave a
half-written archive the executor has already deleted the original for — before it is removed from the live
store. Point it at a mounted object-storage bucket, a WORM volume or an NFS export. **Leave it unset and the
sink discards**, so a scheduled sweep is irreversible; that is the default, and it is a choice rather than a
limitation.

### The archive holds what the store held

[`FileArchiveSink`](../repository-server/src/main/java/com/humanfactor/emf/repository/admin/retention/FileArchiveSink.java)
writes through the **same `VersionCodec` the live store uses**. With
[encryption at rest](config-reference.md) on that means the archive is ciphertext sealed with the
tenant's key, so a [crypto-shred](governance.md) makes the archive as unreadable as the live store.

This is not an implementation detail. An archive written in a plain, self-contained form — the obvious choice,
and the one that would make it readable without the server — turns every pruned version into a plaintext copy
of the tenant's history sitting outside the reach of the shred. Retention and tenant deletion would each be
correct on their own terms while the combination made the erasure a fiction. A prune must never create a
recovery path that the tenant's key does not gate.

## Caveats

- Pruning truncates old history: `history()`/`getChanges()` over a pruned range stop at the re-baseline
  anchor. That is the point of retention — the archive holds the truncated tail for audit/restore.
- Retention needs snapshots to anchor the re-baseline; a project with a very large snapshot interval prunes
  less (fewer anchor points). Tune the snapshot interval and the policy together.
