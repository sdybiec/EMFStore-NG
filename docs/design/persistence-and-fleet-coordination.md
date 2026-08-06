# Design note — Persistence: the commit write path, fleet coordination, and the checkout read path

**Status:** as-built (traces the shipped code) · **Scope:** exactly what bytes a commit writes to the
store, how the `Jdbc*` collaborators coordinate multiple server nodes against that one store, and how
checkout/resolve reads the state back · **Related:** spec §6.2 (version tree), §7.1/§14.8 (optimistic
commit), §12 (persistence seam), §13.2 (quotas), §14.5 (encryption at rest).
**Grounded in** `server/VersioningEngine.java`, `server/persistence/JdbcPersistenceProvider.java`,
`server/commit/JdbcCommitCoordinator.java`, `server/lock/JdbcLockStore.java`, `server/commit/JdbcCommitTokenStore.java`,
`server/quota/JdbcKeyedQuota.java`, `server/codec/{JavaSerialization,Encrypting}VersionCodec.java`,
`crypto/{AesGcm,Versioned}PayloadCipher.java`.

## The model being persisted

A project is **not** stored as its current state. It is stored as an append-only history: a set of
immutable `Version`s plus one head pointer per branch (`PersistenceProvider`). Each `Version`
(`version/Version.java:21-28`) holds the `ChangePackage` (the operations + `LogMessage`) that transformed
its predecessor into it, tree links (`previous`, `sequence`, `branch`), and — only at spaced intervals
(default every 5 versions) and at branch points — a full-state `Snapshot`. State at any version is
*derived*: nearest ancestor snapshot, replay the deltas forward.

Most versions carry only a delta (Δ); a few carry a full snapshot (★) — at `v0` (share), every
`snapshotInterval`th version by global sequence (`seq % 5 == 0`), and at each branch point. `seq` is a
single project-wide counter (`versionCount`), so a new branch's first commit takes the next global number
and, being a branch point, is always snapshotted:

```mermaid
flowchart LR
  v0["v0 ★<br/>share"] --> v1["v1 Δ"] --> v2["v2 Δ"] --> v3["v3 Δ"] --> v4["v4 Δ"] --> v5["v5 ★<br/>seq%5==0"] --> v6["v6 Δ"]
  v3 --> v7["v7 ★<br/>branch point"] --> v8["v8 Δ"] --> v9["v9 Δ"]
  mainHead(["main → v6"]) -.-> v6
  featHead(["feature → v9"]) -.-> v9
  classDef snap fill:#cfe8d4,stroke:#2e7d32,stroke-width:2px,color:#000;
  classDef delta fill:#eef1f5,stroke:#7a869a,color:#000;
  classDef head fill:#fff3cd,stroke:#b8860b,color:#000;
  class v0,v5,v7 snap
  class v1,v2,v3,v4,v6,v8,v9 delta
  class mainHead,featHead head
```

Arrows point predecessor → successor (the stored link is the reverse, `previous`); the `feature` branch was
cut from `v3`, so `v3` has two children. **Resolve reads the nearest ancestor snapshot and replays forward:**
`resolve(v4)` = snapshot `v0` + replay `v1 v2 v3 v4`; `resolve(v6)` = snapshot `v5` + replay `v6`;
`resolve(v9)` = snapshot `v7` + replay `v8 v9`. The snapshot cadence is what caps that replay window — a
checkout never replays more than `snapshotInterval` deltas regardless of how long the history is.

The durable schema (`JdbcPersistenceProvider.java:44-50`) is deliberately tiny and vendor-neutral
(`java.sql` only):

```
projects (id PK)
versions (project, id, data BLOB,  PRIMARY KEY (project, id))
branches (project, name, head,     PRIMARY KEY (project, name))
```

The coordination collaborators add a handful of small rows to the same store, covered below.

## 1. What bytes a commit writes

Path: `RepositoryService.commit → engine.commit → VersioningEngine.append → provider.append +
provider.setBranchHead`.

**Build the version** (`VersioningEngine.java:74-95`). `id = "v{seq}"` with `seq = versionCount`;
`previous = base.id`; the change package is carried verbatim; a `Snapshot` is attached only when
`seq % snapshotInterval == 0` or this is a branch point. So a typical commit is a **pure delta**; every
~5th commit additionally embeds a full deep-copied `Project`.

**Encode to bytes** (`JdbcPersistenceProvider.insertVersion:213` → `codec.encode`). The default
`JavaSerializationVersionCodec` writes the `Version` object graph with `ObjectOutputStream`
(`Version`/`ChangePackage`/`AbstractOperation`/`Snapshot`/`Project` are all `Serializable`):

```
Version{ id="v3", branch="main", seq=3, previous="v2",
         changePackage = [ Attr(e,title,old→new), MultiRef(...), … ] + LogMessage(author,ts,msg),
         snapshot = null }                       ← delta-only commit (typical)
                                                 ← every ~5th: snapshot = full serialized Project
```

**Optional seal** (encryption at rest). If configured with `EncryptingVersionCodec.withCodec(...)`, those
Java-serialized bytes are the *plaintext* and the `data` column holds ciphertext:

```
AesGcmPayloadCipher.seal        :  [ 12-byte nonce | ciphertext | 16-byte GCM tag ]
+ VersionedPayloadCipher header :  [ 4-byte gen# ][ 12-byte nonce | ciphertext | 16-byte GCM tag ]
```

(`AesGcmPayloadCipher.java:38-41`, `VersionedPayloadCipher.java:22,45-50`.) The 4-byte big-endian
generation stamp lets a blob written before a key rotation still open afterward.

**Rows written**, per commit:

1. `INSERT INTO versions (project, id, data)` — `data` = the blob above.
2. `UPDATE branches SET head = ? WHERE project = ? AND name = ?` — advance the branch pointer.
3. If an idempotency token is present: `INSERT INTO commit_tokens (project, token, version_data)` — a
   second serialized copy of the `Version`, keyed by token.

Two subtleties:

- `append` and `setBranchHead` run on **separate connections** (separate autocommit transactions); there is
  no single DB transaction spanning them. Atomicity comes from the enclosing commit-coordinator row lock
  (§2), plus the **insert-before-advance ordering**: a crash between the two leaves an orphan version row
  that no head references — harmless, never a dangling head.
- `next`-links are not persisted; they are recomputed from `previous` on load.

## 2. Fleet-wide coordination against the one shared store

Each node runs its own `RepositoryService`; all point at one `DataSource` and coordinate entirely through
**rows locked with `SELECT … FOR UPDATE`**. You opt in per concern (`withCommitCoordinator`,
`withLockManager`, `withCommitTokenStore`, `withIdentityQuota`, …); swap them back to their in-memory
defaults and the identical engine runs as a single node.

The choreography of one secured commit, in engagement order:

| # | Collaborator | Row / table | Action |
|---|---|---|---|
| ① before section | `JdbcKeyedQuota` | `<quota>(subject PK, committed_*, reserved_*)` | `reserve`: `SELECT…FOR UPDATE` the subject row, check projected ≤ limit, bump `reserved` |
| ② enter section | `JdbcCommitCoordinator` | `commit_latch(project PK)` | `SELECT project … FOR UPDATE` — the per-project distributed mutex |
| ③ in section | `JdbcCommitTokenStore` | `commit_tokens(project, token PK)` | `find(token)` → if present, return the stored `Version` (exactly-once) |
| ④ in section | `JdbcLockStore` | `locks(project PK, owner, expires_at, token_id)` | `heldByOther?` → reject if another owner holds a live sync lock |
| ⑤ in section | — | `branches` | head check: `expectedBase == head?` else `CommitRejectedException.staleBase` |
| ⑥ in section | persistence | `versions` + `branches` | the two writes from §1 |
| ⑦ in section | `JdbcCommitTokenStore` | `commit_tokens` | `record(token, version)` — first insert wins |
| ⑧ exit section | `JdbcCommitCoordinator` | `commit_latch` | `c.commit()` — release the mutex **after** writes are durable |
| ⑨ after section | `JdbcKeyedQuota` | `<quota>` | `confirm` if it landed, else `cancel` — a rejected commit charges nothing |

Steps ②–⑧ are the `commitCoordinator.inCriticalSection(projectId, …)` body in
`RepositoryService.commit` (`server/RepositoryService.java:144-167`); the quota reserve/confirm wraps it in
`SecuredRepositoryService.commit`.

```mermaid
sequenceDiagram
    participant A as Node A
    participant B as Node B
    participant DB as Shared store
    A->>DB: SELECT commit_latch[p] FOR UPDATE (acquire)
    B->>DB: SELECT commit_latch[p] FOR UPDATE (blocks)
    A->>DB: head check (expectedBase == head) ✓
    A->>DB: INSERT versions, UPDATE branches.head
    A->>DB: COMMIT latch txn (release)
    DB-->>B: unblocked
    B->>DB: head check (expectedBase != new head) ✗
    B-->>B: CommitRejectedException.staleBase → update & retry
```

Why N nodes behave as one:

- **Commit coordinator** (`JdbcCommitCoordinator.java:36-64`): while A holds the `commit_latch` row lock, B
  blocks on the same row; B unblocks only after A's `c.commit()`, by which point A has advanced the head, so
  B's head check sees it and B is correctly rejected as stale. The row lock gives check-then-append the
  isolation of a distributed transaction without needing one.
- **Lock store** (`JdbcLockStore.java:36-62`): acquisition takes a `FOR UPDATE` row lock and decides
  free/expired/self → claim, live-and-other → deny; locks are **leased** (`expires_at`) so a crashed node's
  lock self-expires, and `token_id` is a random 64-bit value so a stale token cannot release a newer lease.
- **Token store** (`JdbcCommitTokenStore.java:33-57`): keyed by `(project, token)`, so a retry landing on
  *any* node returns the same version instead of appending a duplicate — exactly-once under loss/failover.
- **Keyed quota** (`JdbcKeyedQuota.java:51-82`): concurrent reservations serialize on the subject row and
  cannot together overrun the limit; two-phase reserve→confirm/cancel means a rejected commit charges
  nothing.

The through-line: **every coordination point is a row in the shared DB taken with `SELECT … FOR UPDATE`** —
the per-*project* latch serializes commits, the per-*subject* quota rows meter them, the lock and token rows
enforce sync-exclusivity and exactly-once — all against the same store the version blobs live in.

## 3. The checkout / resolve read path

Path: `SecuredRepositoryService.checkout → RepositoryService.checkout → engine.requireBranch +
engine.resolve`; reconstruction in `VersioningEngine.resolve` (`server/VersioningEngine.java:101-115`).

1. **Authorize + read the head.** `guard(sid, projectId, READ)` (ACL, no DB lock), then `requireBranch` →
   `SELECT name, head FROM branches WHERE project=? AND name=?`. This single point read is the *only*
   race-exposed read on the path. (`checkoutVersion` skips it and resolves a caller-given id.)
2. **Resolve = nearest snapshot + forward replay.** Read the target version
   (`SELECT data FROM versions WHERE project=? AND id=?`), walk back via `previous` (one SELECT per hop)
   until a version `hasSnapshot`, take `snapshot.state()` (a fresh deep copy — `version/Snapshot.java:27`),
   then apply the intervening change packages forward.
3. **Decode each blob** — the exact inverse of §1's encode. `JavaSerializationVersionCodec` reads the object
   graph; `EncryptingVersionCodec` reads the 4-byte generation stamp, dispatches to that generation's key,
   and GCM-opens `[nonce | ct | tag]` — the tag is verified, so a wrong key or tampered blob raises
   `CipherException`, never silent garbage.
4. Return `CheckoutResult(project, head, branch)`.

**Read cost is bounded by the snapshot cadence, not history length:** a checkout reads 1 branch row + (hops
to nearest snapshot ≤ `snapshotInterval`) version rows, so a head with 10,000 versions still costs ~5 reads
+ ~5 replays. The snapshot spacing chosen on *write* (§1) is what makes the *read* cheap.

**The read path takes no locks** — no latch, no `FOR UPDATE`, each SELECT on its own autocommit connection —
and is still consistent, because of append-only immutability:

- Versions are immutable once written, and the walk descends a **fixed head id** through **immutable
  `previous` links**. A concurrent commit appending vN+1 and advancing the head cannot alter the ancestry of
  the vN already latched. So once step 1 reads a head id, everything reachable is frozen; resolve gets a
  clean point-in-time view with zero coordination.
- That is *why* checkout does not enter the commit coordinator: writes must serialize among themselves,
  reads run fully concurrent with commits and with each other. Fleet-wide, reads scale by just adding nodes
  (or replicas); the only shared-state touch is the single-row head lookup.

**Reencode caveat.** `reencode()` (`JdbcPersistenceProvider.java:186`) is the sole operation that mutates
the `data` column — re-sealing each blob under a new key during rotation. A checkout interleaving with it
reads either the old-key or new-key ciphertext of a version, and **both open**, because the codec dispatches
by the blob's own generation stamp and the keyring keeps the superseded generation until the pass completes.
The plaintext is identical either way; only the sealing key differs.

## Invariants (the load-bearing facts)

- **Append-only, immutable versions.** Nothing rewrites a version's identity or links; `data` is rewritten
  only by `reencode`, and only to a form that decodes to the same plaintext.
- **Insert-before-advance.** A version row exists before any head points at it; a crash yields at worst an
  unreferenced orphan.
- **One latch serializes commits per project; reads take no latch.** Writers coordinate; readers don't.
- **Coordination = shared rows under `SELECT … FOR UPDATE`.** Latch, locks, tokens, and quotas are all
  rows in the same store, so a fleet of nodes is one logical server with no extra moving parts.
