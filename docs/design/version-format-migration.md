# Design note — The version-format migration story

**Status:** as-built · **Scope:** how a stored version/snapshot blob's on-disk format is versioned, detected,
and migrated forward without a flag day and without ever forcing a rewrite before a read — the PROD-01
"history stays readable across releases" guarantee · **Related:**
[persistence-and-fleet-coordination.md](persistence-and-fleet-coordination.md) (the write/read paths this
sits under), [server-package-structure.md](server-package-structure.md) (`server.codec` / `server.persistence`);
spec §12 (persistence seam), §14.5 (encryption at rest); production-readiness PROD-01. **Grounded in**
`server/codec/{VersionCodec,JavaSerializationVersionCodec,BinaryVersionCodec,EncryptingVersionCodec}.java`,
`server/persistence/JdbcPersistenceProvider.java`, and the golden fixtures
`src/test/resources/golden/version-{format-1,format-2,legacy}.b64`.

---

> **The wire format is owned by the codec, versioned in the blob, and migrated lazily or eagerly — never on a
> flag day.** A reader always understands every format that was ever written; a writer only ever writes the
> newest. Those two rules are what make a format change safe on a running fleet.

## The stack of formats

A `Version` (its `ChangePackage` plus, at snapshot points, a full-state `Snapshot`) becomes storage bytes
through a `VersionCodec`. Three concrete formats have existed, each still **readable**:

| Format | Header | Written by | Status |
|--------|--------|-----------|--------|
| **Java serialization** | `0xAC 0xED …` | `JavaSerializationVersionCodec` | legacy — decode-only |
| **Binary FORMAT_1** | `'V' 'C' 0x01` + body | `BinaryVersionCodec` (old default) | superseded — decode-only |
| **Binary FORMAT_2** | `'V' 'C' 0x02` + body + CRC32 | `BinaryVersionCodec` (**current default**) | current — read + write |

`BinaryVersionCodec` is self-describing: it writes each field explicitly under a `'V' 'C'` magic + a one-byte
format version, so the domain classes (`Version`, the operation classes, `Project`) can be refactored without
breaking `decode` of history already in the store. `EncryptingVersionCodec` **decorates** any of these — it
seals the base codec's plaintext bytes with the project's tenant key on the way to storage and opens them on
the way back, so encryption at rest is orthogonal to which wire format sits underneath.

## Reading: dispatch, and fail-closed

`decode` never guesses. It first sniffs the two magic bytes — `'V' 'C'` is the binary format, `0xAC 0xED` is a
Java-serialization stream, which is routed to the legacy codec. For a binary blob it then switches on the
third byte:

```
  decode(data):
    0xAC 0xED…                  → JavaSerializationVersionCodec        (legacy read)
    'V' 'C' 0x01 <body>         → read body                            (FORMAT_1)
    'V' 'C' 0x02 <body> <crc32> → verify + strip CRC32, then read body (FORMAT_2)
    'V' 'C' 0x?? …              → reject: "unknown binary version format"
```

Both binary formats share one body layout, so every format reads through the same `readVersion` over a bounded
body region — only the framing differs. Two safety properties fall out: an **unknown format byte is rejected**
rather than mis-read, and within a format an **unknown operation/value tag throws** rather than being skipped
(fail-closed). FORMAT_2's trailing CRC32 turns a blob corrupted at rest into a decode error instead of a
silently-wrong version.

## The three fixtures, decoded — one version, three formats

The dispatch above isn't abstract: the three checked-in golden fixtures are the *same* canonical version (the
one `BinaryVersionCodecTest` builds) written in each format. Their opening bytes — exactly what `decode` sniffs
— and their sizes show the dispatch and the format differences on real bytes:

| Fixture | Size | Opening bytes | Dispatch |
|---------|-----:|---------------|----------|
| `version-legacy.b64` | 3423 B | `ac ed 00 05 73 72 …` | `0xAC 0xED` → legacy `JavaSerializationVersionCodec` |
| `version-format-1.b64` | 447 B | `56 43 01 01 00 02 76 33 …` | `'V' 'C' 01` → read body |
| `version-format-2.b64` | 451 B | `56 43 02 01 00 02 76 33 …` | `'V' 'C' 02` → verify CRC32, read body |

Three things the bytes make plain:

- **The legacy blob is ~7.6× larger** for the identical version, because a JDK serialization stream inlines the
  fully-qualified class name, `serialVersionUID`, and field descriptors of *every* type in the object graph —
  its header is literally `TC_CLASSDESC "com.humanfactor.emf.repository.version.Version" …`, and the class
  names of `ChangePackage`, `Snapshot`, the operation classes, `ModelElementId`, … all follow inline. That
  class-shape coupling — refactor a class and `readObject` can no longer decode stored history — is the whole
  reason the binary format exists.
- **FORMAT_1 and FORMAT_2 are byte-identical** except the format byte (`01` → `02`) and FORMAT_2's trailing
  CRC32: `447 + 4 = 451`, and after the 3-byte header both continue the same (`01 00 02 76 33 …` = the `id`
  string `"v3"`). Upgrading a FORMAT_1 blob is exactly that — stamp the byte, append the checksum — which is
  all `reencode` (eager or on-read) does to it. A legacy blob, by contrast, is fully re-encoded from its
  decoded `Version`, not patched.
- **All three decode to the identical `Version`** — which is precisely what the golden-lock tests assert
  (`theFormat2GoldenBlobIsStable`, `theFormat1GoldenBlobStillDecodes`, `theLegacyGoldenBlobStillDecodes`).

The full field-by-field decode of each blob — the binary body walked byte by byte for a minimal version and for
this golden one, and the JDK class-descriptor header — lives in
[persistence-and-fleet-coordination.md](persistence-and-fleet-coordination.md) §1; this note keeps the view at
the header/dispatch level that the migration turns on.

## Writing: the newest only, after every reader can read it

The codec writes exactly one format — today FORMAT_2. FORMAT_1 and Java serialization are **decode-only**: the
encoder never produces them again. This is enforced by golden fixtures that double as a format lock
(`BinaryVersionCodecTest`): `theFormat2GoldenBlobIsStable` asserts the canonical version both decodes from the
checked-in FORMAT_2 golden **and** re-encodes to it byte-for-byte (an accidental wire change breaks CI and
forces a conscious decision — the PROD-01 guarantee), while `theFormat1GoldenBlobStillDecodes` and
`theLegacyGoldenBlobStillDecodes` keep the two older formats decodable.

The flip from FORMAT_1 to FORMAT_2 followed the only safe order for a fleet:

1. **Teach every reader the new format first.** Ship the `decode` dispatch (FORMAT_2 understood everywhere)
   while still writing FORMAT_1. No node can yet produce a blob another node can't read.
2. **Then flip the default write.** Once no reader will choke on FORMAT_2, make it the format `encode` emits.

Reversing that order would let a new node write a blob a lagging node can't decode. Because the steps landed as
two separate commits, the fleet was always in a readable state between them.

## Migrating: two paths, both optional, neither blocking a read

Old blobs are never rewritten *before* they can be read — FORMAT_1 stays decodable indefinitely. Upgrading a
store to FORMAT_2 is therefore a background concern with two complementary paths:

| | **Eager — `reencode(projectId)`** | **Lazy — `withReencodeOnRead()`** |
|---|---|---|
| Trigger | an explicit batch pass | a side effect of an ordinary read |
| Scope | every version of a project at once | each stale blob as it is read (`version` one row, `versions` the whole history batched) |
| Detection | unconditional decode + re-encode | the codec's cheap `shouldReencode` header sniff — skips blobs already current |
| Encryption | **also re-keys** (reads under the sealing key, re-seals under the current key) — the key-rotation path | **not applied** — ciphertext hides the inner format, so encrypted stores use the batch pass |
| Failure | surfaces (it is an operation) | best-effort — a failed rewrite never fails the read; the blob stays FORMAT_1 to retry next read |
| Default | on demand | **off** — reads stay read-only unless a store opts in (e.g. stays off on a read replica) |

The staleness decision lives on the codec, which owns the format: `VersionCodec.shouldReencode` defaults to
`false` (a single-format codec never migrates), `BinaryVersionCodec` overrides it with a 3-byte sniff
(anything not already FORMAT_2 is stale), and `EncryptingVersionCodec` returns `false` on purpose — the stored
bytes are ciphertext and re-sealing is non-deterministic, so it can't cheaply decide and defers to the batch
pass. On-read rewrites are deterministic and idempotent, so concurrent readers converge on the same bytes.

## The invariants

- **Every format ever written stays readable.** New formats are additive; old ones become decode-only, never
  unreadable.
- **Writers only emit the newest format**, and only after every reader understands it — enforced by the golden
  format-lock and the ship-readers-first rollout.
- **Migration is never forced and never on the read path's critical success.** A blob is upgraded eagerly by
  choice or lazily as a best-effort read side effect; either way a read of an old blob just works.
- **Encryption is orthogonal.** The wire format underneath the seal evolves independently; format migration for
  encrypted stores rides the same batch pass that re-keys them.

## Bottom line

Vellum treats the version blob format the way it treats the model: an append-only history where nothing already
written is invalidated. A one-byte version in a self-describing header, a decode that dispatches and fails
closed, a golden-locked single write format, and two optional migration paths together let the on-disk format
evolve — gaining a corruption-detecting checksum, and able to gain more — without a flag day and without ever
making stored history unreadable.
