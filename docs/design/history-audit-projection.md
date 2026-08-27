# Design note — History/audit read-model projection (a first CQRS query side)

**Status:** sketch / proposal (not built) · **Scope:** an async, rebuildable read model over the append-only
version log that answers history, blame, and audit queries without decoding version blobs — the smallest
useful CQRS query side for Vellum · **Related:** spec §6.2 (version tree), §6.3 (history/getChanges), §14.5
(audit, encryption at rest); companion to `docs/design/persistence-and-fleet-coordination.md`.
**Grounded in** `version/Version.java`, `change/{ChangePackage,LogMessage}.java`,
`operation/{AbstractOperation,CompositeOperation}.java`, `server/VersioningEngine.java`,
`server/persistence/JdbcPersistenceProvider.java`.

## Why this, and why it's cheap

Vellum's write side is already event-sourced: the `versions` log is the event store and `resolve` is a fold
(persistence note, §1/§3). Today, history and audit queries are answered by walking `previous` links and
**decoding every version blob** (`VersioningEngine.history:140-150`) — fine for one branch's timeline,
expensive for "every commit that touched element E across all branches" or "commits by author A last week,"
and impossible to index. The version log serves those *badly*, which is exactly the bar for a CQRS
projection.

Everything needed is already carried by a `Version`, so the projection is a pure metadata fold — no new
domain concepts:

- `Version`: `id`, `branch`, `sequence`, `previous`, **`mergedFrom`** (the second parent of a merge),
  `hasSnapshot` (the accessor block on `version/Version` — `id()` through `hasSnapshot()`);
- `ChangePackage`: `size()` (op count) and `logMessage()` → `LogMessage(author, Instant timestamp, message)`
  (`change/LogMessage`, a record of exactly those three components);
- the **changed element ids**: flatten the operations (composites via `subOperationsStar`) to their
  non-null `modelElementId()`.

## The read model

Two denormalized tables plus a checkpoint — all in the same store, `java.sql` only:

```sql
commit_log (
  project      VARCHAR,
  version      VARCHAR,      -- "v7"
  seq          BIGINT,       -- 7  (ordering + projector cursor)
  branch       VARCHAR,
  previous     VARCHAR,      -- "v6"  (null for the root)
  merged_from  VARCHAR,      -- the other merge parent, or null
  author       VARCHAR,
  committed_at TIMESTAMP,    -- LogMessage.timestamp
  message      VARCHAR,
  op_count     INT,          -- ChangePackage.size()
  has_snapshot BOOLEAN,
  PRIMARY KEY (project, version)
)                            -- indexes: (project, seq), (project, branch, seq), (project, author)

commit_elements (           -- the "blame" companion; one row per element a commit touched
  project   VARCHAR,
  version   VARCHAR,
  element   VARCHAR,         -- a ModelElementId changed by this commit
  PRIMARY KEY (project, version, element)
)                            -- index: (project, element)

projection_checkpoint (
  projection VARCHAR,        -- "commit_log"
  project    VARCHAR,
  seq        BIGINT,         -- high-water mark: highest seq projected for this project
  PRIMARY KEY (projection, project)
)
```

Queries the log can't serve well, now one indexed statement each:

- **branch history** — `WHERE project=? AND branch=? ORDER BY seq DESC` (no blob decode);
- **element blame** — `commit_elements JOIN commit_log … WHERE element=? ORDER BY seq DESC` ("every commit
  that touched E, newest first");
- **author activity / volume over time / biggest commits** (`op_count`) / **merge commits**
  (`merged_from IS NOT NULL`).

## The projector

One async consumer per project tails the immutable `versions` rows in `seq` order and upserts metadata.
Nothing here touches the commit path.

```mermaid
flowchart LR
  commit["commit<br/>(command side)"] --> versions[("versions<br/>event store")]
  versions -- "seq > checkpoint, ORDER BY seq" --> proj["projector<br/>(1 per project)"]
  proj -- upsert --> log[("commit_log<br/>+ commit_elements")]
  proj -- advance --> cp[("projection_checkpoint")]
  log --> q["history / blame / audit queries"]
  classDef store fill:#cfe8d4,stroke:#2e7d32,color:#000;
  classDef proc fill:#eef1f5,stroke:#7a869a,color:#000;
  class versions,log,cp store
  class commit,proj,q proc
```

```text
loop (per owned project):
  cp    := checkpoint(project)                       # highest seq projected, -1 if none
  batch := SELECT id, seq, data FROM versions
           WHERE project=? AND seq > cp ORDER BY seq LIMIT N
  for row in batch:                                  # strict seq order
     v := codec.decode(project, row.data)            # decrypts if sealed (see boundary note)
     upsert commit_log       from v metadata         # idempotent, PK (project, version)
     for e in changedElements(v.changePackage()):    # flatten composites → modelElementId()
        upsert commit_elements(project, v.id, e)
     cursor := v.sequence()
  checkpoint(project) := cursor                       # one write after the batch
  if batch empty: wait for a wake / poll interval
```

`changedElements(cp)` is the same flatten-and-collect used by the merge audit log: for each operation, if
it is a `CompositeOperation` expand `subOperationsStar()`, else take it directly, and collect the non-null
`modelElementId()`s into a set.

**Ordering / the one write-path touch.** Version ids are `"v{seq}"` strings, which do *not* sort numerically
(`v10 < v2` lexically), so the projector needs a numeric cursor. The minimal, command-path-neutral change is
to persist `version.sequence()` as an indexed `seq` column on `versions` at insert
(`JdbcPersistenceProvider.insertVersion:213` already has it in hand) — additive, no coupling to the
projection. *No-migration fallback:* walk each branch head backward via `previous` to the checkpointed
version, dedup by version id, sort by `sequence()`; correct but O(new-versions) per tick and branch-count
sensitive. Recommend the `seq` column.

**Idempotency & rebuild.** Upserts are keyed by `(project, version)`, so reprocessing a version rewrites it
identically; a crash after the upsert but before the checkpoint just reprocesses the tail — harmless. The
whole projection is a pure fold of an append-only log, so **rebuild = delete the rows + checkpoint and
restart at seq 0** — replays the entire history. That is the ES/CQRS superpower, free here.

## Considerations that bite in Vellum specifically

- **Encryption-at-rest boundary.** If versions are sealed (`EncryptingVersionCodec`), the projector must
  `decode` → decrypt to read metadata, so `commit_log.message` and `commit_elements.element` hold
  plaintext-derived, possibly sensitive data. The read store must sit **inside the same tenant-key boundary**
  (encrypt it, or partition and key it per tenant) — otherwise the projection is a data-at-rest leak that
  bypasses the seal.
- **Staleness / read-your-writes.** The projection is eventually consistent. Give queries an explicit
  contract: a **version-stamped** query passes the version it needs and is served only when
  `checkpoint(project) ≥ that version's seq`, else it waits briefly or falls back to the command side
  (`VersioningEngine.history`). A client that just committed `vN` and immediately asks for audit blocks until
  the checkpoint reaches `N` (or gets a "pending" marker) — never a torn or missing row.
- **Fleet ownership.** Exactly one projector per project avoids wasted double-processing and checkpoint
  races; gate ownership with a `JdbcLockStore` lease keyed on `"projector:" + project` (reusing the existing
  coordination primitive rather than adding leader election). Because upserts are idempotent, an accidental
  double-owner is *safe*, just wasteful.
- **Branch awareness comes free.** `seq` is a single project-wide counter, so tailing by `seq` yields one
  ordered stream across *all* branches; each version has exactly one `seq` and is projected once, so dedup is
  automatic. `merged_from` lets history render both parents of a merge commit.
- **It is never the source of truth.** Commit validation (the optimistic stale-base check) stays on the
  command side's consistent `resolve`; this projection is a droppable, rebuildable read optimization. Losing
  it costs query performance, never correctness or data.

## What this deliberately is not

- Not synchronous. It does **not** run in the commit transaction — that would couple commit latency to
  projection fan-out and tax the fleet-scaled `commit_latch` critical section. The only write-path change is
  the additive `seq` column.
- Not a materialized head state. This projects *metadata about commits*, not current element state; a
  full-state read model overlaps with snapshots and is a separate (weaker) case (see the CQRS discussion).
- Not a durable event bus. It tails the immutable `versions` rows directly with a checkpoint, rather than
  depending on the best-effort `NotificationTransport`; a transactional outbox is a later option only if poll
  latency proves too high (and would require folding the version insert + outbox insert into one
  transaction).

## Phasing

1. Add the additive indexed `seq` column to `versions` (command path otherwise untouched).
2. Build `commit_log` + the checkpoint; wire the poll-by-`seq` projector with per-project lease ownership.
3. Serve `history` (and new author/volume/merge queries) from `commit_log`; keep `checkout`/`resolve` on the
   command side.
4. Add `commit_elements` for blame; expose version-stamped audit queries with the checkpoint staleness gate.
5. Encrypt/scope the read store to the tenant boundary before any sealed project is projected.
