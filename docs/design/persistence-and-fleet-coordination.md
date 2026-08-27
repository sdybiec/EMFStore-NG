# Design note — Persistence: the commit write path, fleet coordination, and the checkout read path

**Status:** as-built (traces the shipped code) · **Scope:** exactly what bytes a commit writes to the
store, how the `Jdbc*` collaborators coordinate multiple server nodes against that one store, and how
checkout/resolve reads the state back · **Related:** spec §6.2 (version tree), §7.1/§14.8 (optimistic
commit), §12 (persistence seam), §13.2 (quotas), §14.5 (encryption at rest).
**Grounded in** `server/VersioningEngine.java`, `server/persistence/JdbcPersistenceProvider.java`,
`server/commit/JdbcCommitCoordinator.java`, `server/lock/JdbcLockStore.java`, `server/commit/JdbcCommitTokenStore.java`,
`server/quota/JdbcKeyedQuota.java`, `server/codec/{Binary,JavaSerialization,Encrypting}VersionCodec.java`,
`version/{Version,Snapshot}.java`, `crypto/{AesGcm,Versioned}PayloadCipher.java`.

## The model being persisted

A project is **not** stored as its current state. It is stored as an append-only history: a set of
immutable `Version`s plus one head pointer per branch (`PersistenceProvider`). Each `Version`
(`version/Version`'s field block) holds the `ChangePackage` (the operations + `LogMessage`) that transformed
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

The durable schema (`JdbcPersistenceProvider.init`) is deliberately tiny and vendor-neutral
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

**Build the version** (`VersioningEngine.append`). `id = "v{seq}"` with `seq = versionCount`;
`previous = base.id`; the change package is carried verbatim; a `Snapshot` is attached only when
`seq % snapshotInterval == 0` or this is a branch point. So a typical commit is a **pure delta**; every
~5th commit additionally embeds a full deep-copied `Project`.

**Encode to bytes** (`JdbcPersistenceProvider.insertVersion:289` → `codec.encode`). The default is the
`BinaryVersionCodec` — an explicit, class-shape-independent format. It does **not** serialize the Java object
graph; it writes each field by hand under a self-describing header. (Its versioning, decode dispatch, and the
FORMAT_1→FORMAT_2 migration are their own note — [version-format-migration.md](version-format-migration.md);
here we care about the *byte layout*.) Every blob opens with a 3-byte header — `'V' 'C'` magic + a format byte
— and the current `FORMAT_2` appends a trailing CRC32 over the whole blob so at-rest corruption surfaces as a
decode error instead of a silently-wrong version:

```
[ 'V'(0x56) 'C'(0x43) 0x02 ][ …version body… ][ CRC32 ]
```

The body (`writeVersion:177`) writes each `Version` field explicitly and in order — `id`, `branch`, `seq`,
`previous`, `mergedFrom` — then the `ChangePackage`: its `LogMessage` (author, timestamp, message), a count,
and each operation under a one-byte **type tag** (`OP_ATTR`, `OP_SINGLE_REF`, `OP_MULTI_REF`, `OP_MOVE`,
`OP_CREATE_DELETE`, `OP_COMPOSITE`) so decode reconstructs the right operation class. It ends with a
`hasSnapshot` boolean and, when set, the full project:

```
Version{ id="v3", branch="main", seq=3, previous="v2", mergedFrom=null,
         changePackage = [ OP_ATTR(e,title,old→new), OP_MULTI_REF(...), … ] + LogMessage(author,ts,msg),
         hasSnapshot=false }                      ← delta-only commit (typical)
                                                  ← every ~5th / branch point: hasSnapshot=true + the project below
```

Because the layout is owned by the codec, not the domain classes, `Version`, the operation classes, and
`Project` can be refactored without breaking `decode` of history already in the store. The previous default,
`JavaSerializationVersionCodec` (a plain `ObjectOutputStream.writeObject` over the `Serializable` object
graph), survives only as a **decode-only** legacy format that `decode` still recognizes by its `0xAC 0xED`
stream magic.

**Serializing a snapshot's deep copy.** A `Snapshot` holds a *deep-copied* `Project`: `Snapshot.of(project)`
stores `project.copy()` and `state()` hands back a further fresh `copy()` (`version/Snapshot.of` / `.state`), so a
snapshot never aliases live project state. That deep copy is **in-memory cloning, not serialization** — it is
what isolates the snapshot; turning it into bytes is a separate step that happens only at a byte-backed store.
(The in-memory provider skips it entirely and keeps the copied `Project` as a live object.)

When a snapshotted version is encoded, `writeProject:364` walks `snapshot.state()` *structurally* rather than
serializing an object graph — element count, then each element as its id, type, typed attributes, and
reference edges:

```
project  : [ elementCount ]                     then, per element:
element  : [ id ][ type ]
           [ attrCount ]   then per attribute:  [ name ][ tagged value ]
           [ refCount ]    then per reference:  [ feature ][ targetCount ][ target id … ]
           [ mapCount ]    then per map feature: [ feature ][ entryCount ][ key value · cell … ]
           [ fmCount ]     then per feature-map: [ feature ][ entryCount ][ member · cell … ]
           [ maCount ]     then per multi-attr:  [ feature ][ valueCount ][ tagged value … ]
value    : [ type-tag ][ payload ]              V_STRING | V_INT | V_LONG | V_BOOL | … | V_REF | V_JAVA
cell     : [ present? ][ isRef? ]  then  ref → [ id ]  |  datatype → [ tagged value ]
```

The trailing `mapCount` block holds the element's map-valued features (EMF `EMap`s): each entry is a **key**
— a tagged value that is a datatype or, for an EObject key, an element id under the `V_REF` tag — and a
**value cell** that is either a reference id or a tagged datatype value. The `fmCount` block that follows holds
the element's feature-map features (EMF `FeatureMap`s): an ordered list of entries, each a **member** (the
group member feature's name) and a **cell** (a reference id, or a datatype value). The `maCount` block holds
the element's many-valued attributes: an ordered list of tagged datatype values per feature. All three are
additive — an element without them writes a `0` count (four zero bytes) — and all were folded into the
`FORMAT_2` element body in place (there is no `FORMAT_3`).

Attribute values carry a **type tag** (`writeValue:448`): JDK-stable types (`String`, the boxed primitives)
are written explicitly, and only an exotic value escapes to `V_JAVA` — a single `ObjectOutputStream` blob for
that one value, not the model. So a snapshot is stored as its *shape* — element ids, types, typed attributes,
reference edges — in the codec's own stable format, and the class-shape independence that protects the rest of
the blob protects the snapshot too. On decode, `readProject` rebuilds a fresh `InMemoryProject` and
`Snapshot.of` re-copies it, so a decoded snapshot is as isolated as an encoded one. Under
`EncryptingVersionCodec` this whole structure — snapshot bytes included — is the plaintext that then gets
sealed.

**The full FORMAT_2 layout**, header to trailer (offsets grow downward; multi-byte integers are big-endian,
`java.io.DataOutput`):

```
┌─ HEADER · 3 bytes ─────────────────────────────────────────────────
│ 0x56 'V'   0x43 'C'   0x02 format
├─ BODY · writeVersion ──────────────────────────────────────────────
│ str    id
│ str    branch
│ i32    seq
│ str    previous
│ str    mergedFrom
│ ChangePackage:
│   u8      logMessage present?  →  str author · inst timestamp · str message
│   i32     operationCount
│   op ×N   u8 tag + tag-specific fields
│           OP_ATTR = str elementId · str feature · val old · val new
│           OP_MAP  = str elementId · str feature · val key · cell old · cell new
│           OP_FEATUREMAP = str elementId · str feature · u8 isAdd · i32 index · str member · cell
│           OP_MULTI_ATTR = str elementId · str feature · u8 isAdd · i32 index · i32 n · val ×n
│           OP_MATTR_MOVE = str elementId · str feature · val value · i32 oldIndex · i32 newIndex
│           (OP_SINGLE_REF / OP_MULTI_REF / OP_MOVE / OP_CREATE_DELETE /
│            OP_COMPOSITE each have their own field layout)
│ u8     hasSnapshot?
│ Project — present only when hasSnapshot:
│   i32     elementCount
│   elem ×M str id · str type
│           i32 attrCount · [ str name · val value ] ×attrCount
│           i32 refCount  · [ str feature · i32 n · str id ×n ] ×refCount
│           i32 mapCount  · [ str feature · i32 m · [ val key · cell ] ×m ] ×mapCount
│           i32 fmCount   · [ str feature · i32 k · [ str member · cell ] ×k ] ×fmCount
│           i32 maCount   · [ str feature · i32 v · [ val ] ×v ] ×maCount
├─ TRAILER · 4 bytes ────────────────────────────────────────────────
│ u32    CRC32 over header + body
└────────────────────────────────────────────────────────────────────

primitives (big-endian):  u8 = 1B · i32 = 4B · i64 = 8B
  str   u8 present-flag, then if present  u16 length + modified-UTF-8 bytes   (writeStr)
  inst  u8 present-flag, then if present  i64 epoch-seconds + i32 nanos       (writeInstant)
  val   u8 type-tag, then payload:  V_NULL → –   V_STRING → u16+UTF-8         (writeValue)
        V_BOOL → u8   V_INT → i32   V_LONG/V_DOUBLE → 8B   V_FLOAT/V_SHORT/V_BYTE/V_CHAR → 2–4B
        V_REF  → str id  (an EObject map key, carried as its element id)
        V_JAVA → i32 length + ObjectOutputStream blob  (escape for exotic values only)
  cell  u8 present-flag, then if present  u8 isRef-flag  then  ref → str id  |  datatype → val  (writeMapValue)
```

The `op ×N` tag list gains `OP_MAP = 7` (a map put/update/remove): element id, feature, the key (a datatype
value, or an EObject key as a `V_REF` element id), and the old/new value cells. It also gains
`OP_FEATUREMAP = 8` (an add/remove of one feature-map entry): element id, feature, an add/remove flag, the
entry index, and the entry itself — its member-feature name and value cell. Finally `OP_MULTI_ATTR = 9` (an
add/remove of datatype values on a many-valued attribute) carries an add/remove flag, an index, and the tagged
values; and `OP_MATTR_MOVE = 10` moves one value from an old to a new index — the datatype analogues of
`OP_MULTI_REF` and `OP_MOVE`.

Everything above the trailer is what `EncryptingVersionCodec` sees as plaintext; the CRC32 is over the
`FORMAT_2` header and body, so it also covers the format byte itself.

**A worked decode.** The 127-byte blob below is a *real* `FORMAT_2` encoding — produced by the codec, not
hand-written — of a small version: `id=v1`, `branch=main`, `seq=1`, `previous=v0`, no merge parent; a change
package logged `("al", epoch 1 700 000 000 s, "init")` whose one operation sets element `e`'s `name` from
`null` to `"Zed"`; and a snapshot holding that one element (`e : Node`, `name="Zed"`, no references, no maps,
no feature maps, no multi-attributes).

```
0000  56 43 02 01 00 02 76 31 01 00 04 6d 61 69 6e 00
0016  00 00 01 01 00 02 76 30 00 01 01 00 02 61 6c 01
0032  00 00 00 00 65 53 f1 00 00 00 00 00 01 00 04 69
0048  6e 69 74 00 00 00 01 01 01 00 01 65 01 00 04 6e
0064  61 6d 65 00 01 00 03 5a 65 64 01 00 00 00 01 01
0080  00 01 65 01 00 04 4e 6f 64 65 00 00 00 01 01 00
0096  04 6e 61 6d 65 01 00 03 5a 65 64 00 00 00 00 00
0112  00 00 00 00 00 00 00 00 00 00 00 2c 50 1f a6
```

Read left to right against the layout above (byte offsets in decimal):

| Bytes | Hex | Field | Value |
|------:|-----|-------|-------|
| 0–2 | `56 43 02` | header | `'V' 'C'` + FORMAT_2 |
| 3–7 | `01 0002 7631` | str id | present · len 2 · `"v1"` |
| 8–14 | `01 0004 6d61696e` | str branch | `"main"` |
| 15–18 | `00000001` | i32 seq | 1 |
| 19–23 | `01 0002 7630` | str previous | `"v0"` |
| 24 | `00` | str mergedFrom | absent → null |
| 25 | `01` | logMessage present? | yes |
| 26–30 | `01 0002 616c` | str author | `"al"` |
| 31–43 | `01 · 00000000 6553f100 · 00000000` | inst timestamp | present · epoch 1 700 000 000 s · 0 ns |
| 44–50 | `01 0004 696e6974` | str message | `"init"` |
| 51–54 | `00000001` | i32 operationCount | 1 |
| 55 | `01` | op tag | OP_ATTR |
| 56–59 | `01 0001 65` | str elementId | `"e"` |
| 60–66 | `01 0004 6e616d65` | str feature | `"name"` |
| 67 | `00` | val oldValue | V_NULL → null |
| 68–73 | `01 0003 5a6564` | val newValue | V_STRING `"Zed"` |
| 74 | `01` | hasSnapshot? | yes |
| 75–78 | `00000001` | i32 elementCount | 1 |
| 79–82 | `01 0001 65` | str element id | `"e"` |
| 83–89 | `01 0004 4e6f6465` | str element type | `"Node"` |
| 90–93 | `00000001` | i32 attrCount | 1 |
| 94–100 | `01 0004 6e616d65` | str attr name | `"name"` |
| 101–106 | `01 0003 5a6564` | val attr value | V_STRING `"Zed"` |
| 107–110 | `00000000` | i32 refCount | 0 |
| 111–114 | `00000000` | i32 mapCount | 0 — no map-valued features |
| 115–118 | `00000000` | i32 fmCount | 0 — no feature-map features |
| 119–122 | `00000000` | i32 maCount | 0 — no many-valued attributes |
| 123–126 | `2c 50 1f a6` | u32 CRC32 | checksum of bytes 0–122 |

`decode` first checks the trailing CRC32 against bytes 0–122, then reads the body left to right into exactly
this `Version` (`readVersion` → `readChangePackage` → `readProject`). Flip any byte in 0–122 and the checksum
no longer matches `2c 50 1f a6`, so `FORMAT_2` rejects the blob instead of decoding a corrupted version. (The
three trailing `00000000` counts are the EMap, FeatureMap, and multi-attribute extensions — every element body
now ends with all three, so an element without them grows by twelve bytes over the pre-EMap encoding.)

**The golden blob, decoded.** The checked-in format-lock fixture `version-format-2.b64` (499 bytes) is the
`FORMAT_2` encoding of the test's *canonical* version — richer than the example above: a merge parent, all six
operation tags, and a two-element snapshot with a reference edge (its four elements each carry trailing
`mapCount = 0`, `fmCount = 0`, and `maCount = 0`, +48 bytes over the pre-EMap 451). `theFormat2GoldenBlobIsStable`
asserts it decodes to that version and re-encodes to these exact bytes. Its envelope:

| Bytes | Field | Value |
|------:|-------|-------|
| 0–2 | header | `'V' 'C'` + FORMAT_2 |
| 3–7 | str id | `"v3"` |
| 8–14 | str branch | `"main"` |
| 15–18 | i32 seq | 3 |
| 19–23 | str previous | `"v2"` |
| 24–28 | str mergedFrom | `"v1"` — a **merge parent** (was null in the example above) |
| 29–67 | ChangePackage log | present · author `"alice"` · 1700 s + 500 ns · `"commit message"` |
| 68–71 | i32 operationCount | 8 |

The eight operations (bytes 72–346) exercise every tag, including the subtree-carrying create/delete and the
recursive composite:

| Bytes | Tag | Decoded operation |
|------:|-----|-------------------|
| 72–97 | OP_ATTR | `e1.title: "old" → "new"` (V_STRING) |
| 98–121 | OP_ATTR | `e1.count: 1 → 2` (V_INT) |
| 122–137 | OP_ATTR | `e1.flag: null → true` (V_NULL → V_BOOL) |
| 138–167 | OP_SINGLE_REF | `e1.author: null → a1` (bidirectional, opposite `books`) |
| 168–202 | OP_MULTI_REF | `e2.items: add [i1, i2] @ 0` |
| 203–229 | OP_MOVE | `e2.items: move i1 from 0 → 1` |
| 230–300 | OP_CREATE_DELETE | create a 2-element subtree: `c1:Book{title=T}`, `c2:Writer{name=A}` |
| 301–346 | OP_COMPOSITE | representative `e1`, two sub-ops: `e1.x: a→b`, `e1.y: c→d` |

Then the snapshot (`hasSnapshot=1`, `elementCount=2`), whose first element carries a reference
edge — the case the small example omitted:

| Bytes | Element | Decoded |
|------:|---------|---------|
| — | element[0] | `lib : Library` · `name="Grimm"` · ref `writers → [w1]` |
| — | element[1] | `w1 : Writer` · `name="Jacob"` · no refs |

> **Offsets are the pre-EMap layout.** The byte ranges in these two tables predate the EMap, FeatureMap, and
> multi-attribute extensions. With them, **each of the four elements** — the two in the `OP_CREATE_DELETE` subtree
> and the two in the snapshot — now ends with a trailing `mapCount = 0`, `fmCount = 0`, and `maCount = 0` (twelve
> bytes), so every range from `OP_CREATE_DELETE` onward shifts, `+12` per preceding element. The cumulative growth
> is `+48`, so the CRC32 (over the whole body) lands at **bytes 495–498** and the blob is **499 bytes** — which is
> what `theFormat2GoldenBlobIsStable`'s byte-for-byte re-encode guarantee now pins in place release to release.

**The legacy Java-serialized golden, decoded.** The third fixture, `version-legacy.b64`, is the *same*
canonical version written by the old default codec — but it is **not a Vellum format at all**. It is a raw JDK
Object Serialization stream (`ObjectOutputStream.writeObject`); `decode` recognizes it by its `0xAC 0xED` magic
— distinct from binary's `'V' 'C'` — and routes it unchanged to `JavaSerializationVersionCodec` (legacy,
decode-only). Its first 96 bytes:

```
0000  ac ed 00 05 73 72 00 2e 63 6f 6d 2e 68 75 6d 61
0016  6e 66 61 63 74 6f 72 2e 65 6d 66 2e 72 65 70 6f
0032  73 69 74 6f 72 79 2e 76 65 72 73 69 6f 6e 2e 56
0048  65 72 73 69 6f 6e 00 00 00 00 00 00 00 01 02 00
0064  08 49 00 08 73 65 71 75 65 6e 63 65 4c 00 06 62
0080  72 61 6e 63 68 74 00 12 4c 6a 61 76 61 2f 6c 61
```

Those bytes are the JDK's `TC_CLASSDESC` for `Version` — the class descriptor the protocol emits, not a field
layout Vellum chose:

| Bytes | Hex | JDK stream element |
|------:|-----|--------------------|
| 0–1 | `ac ed` | STREAM_MAGIC |
| 2–3 | `00 05` | stream version 5 |
| 4 | `73` | TC_OBJECT |
| 5 | `72` | TC_CLASSDESC |
| 6–7 | `00 2e` | class-name length 46 |
| 8–53 | `636f6d…` | `"com.humanfactor.emf.repository.version.Version"` |
| 54–61 | `00…01` | serialVersionUID = 1 |
| 62 | `02` | flags = SC_SERIALIZABLE |
| 63–64 | `00 08` | field count 8 |
| 65–75 | `49 0008 "sequence"` | field `int sequence` |
| 76–94 | `4c 0006 "branch" 74 0012 "Ljava/lang/String;"` | field `String branch` |

…and it continues like that for **3423 bytes — 6.9× the 499-byte FORMAT_2 blob for the identical version** —
because the stream inlines the fully-qualified class name, serialVersionUID, and field descriptors of *every*
type in the object graph. Reading down it, the class names appear one after another:

```
Version · ChangePackage · VersionId · Snapshot · List · LogMessage · Instant ·
AttributeOperation · FeatureOperation · AbstractOperation · ModelElementId · …
```

That is the whole reason the binary codec exists (PROD-01): a Java-serialized blob is **coupled to class
shape** — rename, move, or re-field any of those classes and `readObject` can no longer decode history already
in the store. `BinaryVersionCodec` writes the same version as its *structure* under a codec-owned format (the
layout above), so the domain classes stay free to change; the legacy format survives only so old blobs keep
reading until `reencode` (eager or on-read) rewrites them into `FORMAT_2`.

**Optional seal** (encryption at rest). If configured with `EncryptingVersionCodec.withCodec(...)`, those
Java-serialized bytes are the *plaintext* and the `data` column holds ciphertext:

```
AesGcmPayloadCipher.seal        :  [ 12-byte nonce | ciphertext | 16-byte GCM tag ]
+ VersionedPayloadCipher header :  [ 4-byte gen# ][ 12-byte nonce | ciphertext | 16-byte GCM tag ]
```

(`AesGcmPayloadCipher.seal`, `VersionedPayloadCipher.seal`.) The 4-byte big-endian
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
`RepositoryService.commit` (`server/RepositoryService.commit`); the quota reserve/confirm wraps it in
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

- **Commit coordinator** (`JdbcCommitCoordinator.inCriticalSection`): while A holds the `commit_latch` row lock, B
  blocks on the same row; B unblocks only after A's `c.commit()`, by which point A has advanced the head, so
  B's head check sees it and B is correctly rejected as stale. The row lock gives check-then-append the
  isolation of a distributed transaction without needing one.
- **Lock store** (`JdbcLockStore.tryAcquire`): acquisition takes a `FOR UPDATE` row lock and decides
  free/expired/self → claim, live-and-other → deny; locks are **leased** (`expires_at`) so a crashed node's
  lock self-expires, and `token_id` is a random 64-bit value so a stale token cannot release a newer lease.
- **Token store** (`JdbcCommitTokenStore.find`): keyed by `(project, token)`, so a retry landing on
  *any* node returns the same version instead of appending a duplicate — exactly-once under loss/failover.
- **Keyed quota** (`JdbcKeyedQuota.reserve`): concurrent reservations serialize on the subject row and
  cannot together overrun the limit; two-phase reserve→confirm/cancel means a rejected commit charges
  nothing.

The through-line: **every coordination point is a row in the shared DB taken with `SELECT … FOR UPDATE`** —
the per-*project* latch serializes commits, the per-*subject* quota rows meter them, the lock and token rows
enforce sync-exclusivity and exactly-once — all against the same store the version blobs live in.

## 3. The checkout / resolve read path

Path: `SecuredRepositoryService.checkout → RepositoryService.checkout → engine.requireBranch +
engine.resolve`; reconstruction in `VersioningEngine.resolve` (`server/VersioningEngine.resolve`).

1. **Authorize + read the head.** `guard(sid, projectId, READ)` (ACL, no DB lock), then `requireBranch` →
   `SELECT name, head FROM branches WHERE project=? AND name=?`. This single point read is the *only*
   race-exposed read on the path. (`checkoutVersion` skips it and resolves a caller-given id.)
2. **Resolve = nearest snapshot + forward replay.** Read the target version
   (`SELECT data FROM versions WHERE project=? AND id=?`), walk back via `previous` (one SELECT per hop)
   until a version `hasSnapshot`, take `snapshot.state()` (a fresh deep copy — `version/Snapshot.state`),
   then apply the intervening change packages forward.
3. **Decode each blob** — the exact inverse of §1's encode. `BinaryVersionCodec.decode` sniffs the header and
   dispatches on the format byte (verifying `FORMAT_2`'s CRC32), still reading `FORMAT_1` and — by the
   `0xAC 0xED` magic — legacy Java-serialized blobs (see
   [version-format-migration.md](version-format-migration.md)). Under encryption, `EncryptingVersionCodec`
   first reads the 4-byte generation stamp, dispatches to that generation's key, and GCM-opens
   `[nonce | ct | tag]` — the tag is verified, so a wrong key or tampered blob raises `CipherException`, never
   silent garbage.
4. Return `CheckoutResult(project, head, branch)`.

**Read cost is bounded by the snapshot cadence, not history length:** a checkout reads 1 branch row + (hops
to nearest snapshot ≤ `snapshotInterval`) version rows, so a head with 10,000 versions still costs ~5 reads
+ ~5 replays. The snapshot spacing chosen on *write* (§1) is what makes the *read* cheap.

This section is the *server-side* resolve — it reconstructs the one unified `Project`. The
**client-side, partition-aware** layer sits directly on top: `StructuredEmfRepository` materializes that
resolved `Project` back into split resources, and its incremental checkout re-checks a head into a workspace
already at an older version, rewriting only the model files a diff actually touched instead of the whole tree
(and, over the sync endpoint, replaying only the delta so the project never crosses the wire). See
[reserved-structure-metamodel.md](reserved-structure-metamodel.md) — *Incremental checkout*.

**The read path takes no locks** — no latch, no `FOR UPDATE`, each SELECT on its own autocommit connection —
and is still consistent, because of append-only immutability:

- Versions are immutable once written, and the walk descends a **fixed head id** through **immutable
  `previous` links**. A concurrent commit appending vN+1 and advancing the head cannot alter the ancestry of
  the vN already latched. So once step 1 reads a head id, everything reachable is frozen; resolve gets a
  clean point-in-time view with zero coordination.
- That is *why* checkout does not enter the commit coordinator: writes must serialize among themselves,
  reads run fully concurrent with commits and with each other. Fleet-wide, reads scale by just adding nodes
  (or replicas); the only shared-state touch is the single-row head lookup.

**Reencode caveat.** The `data` column is mutated only by re-encoding a version to a form that decodes to the
same plaintext — `reencode()` (`JdbcPersistenceProvider.reencode`), the eager batch pass that re-seals each
blob under a new key during rotation and/or upgrades its format, and the opt-in reencode-on-read path that does
the same lazily as a best-effort side effect of a read (see
[version-format-migration.md](version-format-migration.md)). A checkout interleaving with a key rotation reads
either the old-key or new-key ciphertext of a version, and **both open**, because the codec dispatches by the
blob's own generation stamp and the keyring keeps the superseded generation until the pass completes. The
plaintext is identical either way; only the sealing key (or wire format) differs.

## Invariants (the load-bearing facts)

- **Append-only, immutable versions.** Nothing rewrites a version's identity or links; `data` is rewritten
  only by re-encoding (the `reencode` batch or the opt-in reencode-on-read), and only to a form that decodes to
  the same plaintext — a re-key or a format upgrade.
- **Insert-before-advance.** A version row exists before any head points at it; a crash yields at worst an
  unreferenced orphan.
- **One latch serializes commits per project; reads take no latch.** Writers coordinate; readers don't.
- **Coordination = shared rows under `SELECT … FOR UPDATE`.** Latch, locks, tokens, and quotas are all
  rows in the same store, so a fleet of nodes is one logical server with no extra moving parts.

## Audited against the code

Read against `repository-server` and `repository-core` per the [audit ledger](design-note-audit-ledger.md).
The prose is accurate — the write path, the fleet-coordination collaborators, the read path, and the
encryption framing all describe what the code does. **The citations were another matter: six of fourteen
`File.java:NN` references pointed somewhere else.**

| Cited | Claimed | Actually at |
|---|---|---|
| `VersioningEngine.java:74-95` | "build the version" | `append` (~172-190); 74-95 is `provider()` and `lockFor()` |
| `VersioningEngine.java:101-115` | `resolve` | `resolve` is at 238; 101-115 is the tail of a lock helper and the head of `share` |
| `RepositoryService.java:144-167` | the `inCriticalSection` commit body | 333; 144-167 is the `withLockManager` setter |
| `JdbcPersistenceProvider.java:44-50` | the durable schema | the DDL is in `init` at 62-70; 44-50 is `withCodec` |
| `JdbcPersistenceProvider.java:257` | `reencode()`, "the eager batch pass" | `reencode` is at 338. **257 is `rewriteOnRead`** — the *lazy* on-read upgrade, the other mechanism, which the same sentence contrasts against |
| `JdbcKeyedQuota.java:51-82` | the reservation transaction | `reserve` starts at 67; the citation opens in a javadoc for a different method |

The other eight were right, which is what makes this worth recording rather than shrugging at. **A line
number is a claim with a half-life**, and this note carries fourteen of them against six files under active
development. That half of them survived is luck, not process — nothing recomputes them, and unlike a wrong
class name they cannot be caught by grepping for a symbol that does not exist. The mechanical triage that
found defects in six other notes is structurally blind to this entire class.

The `reencode`/`rewriteOnRead` case is the one to remember: a stale line number does not merely fail to
resolve, it silently resolves to *something else*, and here it landed on the exact mechanism the surrounding
sentence was distinguishing itself from. A reader following the pointer would have concluded the note
confused the eager and lazy paths, when the prose had them right.

**Fixed by removing the failure mode, not the instances.** All fourteen citations are now method references
(`VersioningEngine.append`, `JdbcPersistenceProvider.init`, `AesGcmPayloadCipher.seal`, …). A method name is
as precise as a line range for navigation, survives every edit that does not rename it, and — unlike a
number — *is* checkable by the same grep-for-a-missing-symbol pass that covers the rest of the note. This is
the same move the sibling notes need: prefer the citation the tooling can verify.

Worth contrasting with [read-only-model-followers.md](read-only-model-followers.md), whose own audit note
observes that its line numbers were "the thing you would expect to rot; they did not." They did here. Two
notes, same convention, opposite outcomes — which is the argument that the convention itself is the problem
rather than the diligence of either author.
