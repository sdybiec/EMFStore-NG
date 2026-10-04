# ADR 0017 — Snapshots without a resident project: a blob-backed `Project`, a copy-forward encode, and a streaming digest

- **Status:** **Proposed** — nothing here is built. It is written before the code for the same reason
  ADR 0014 preceded the content-type seam: it changes what a `Project` *is* for every caller of
  `VersioningEngine.resolve`, it changes the input path of the state digest, and **the failure mode of getting it
  wrong is silent** — a project state missing an operation's effect, certified by a digest computed over that same
  missing state. §3 is the part to read first: it records the design the measurements pointed at, **and why it
  cannot be built as it was first described.**
- **Date:** 2026-10-04
- **Deciders:** Vellum maintainers
- **Related:** [ADR 0001](0001-repository-module-split.md) (the `core` / `server` split this must not breach —
  `Project` lives in core and is transpiled),
  [ADR 0008](0008-framework-neutral-model-mapper-seam.md) (the framework-neutral model core whose `Project`
  interface this adds an implementation of),
  [ADR 0015](0015-vellum-in-the-browser-offline-first-spas.md) (the browser tier — anything added to `Project`
  must survive `BrowserSourceClosureTest`),
  [`docs/design/resolving-a-version.md`](../design/resolving-a-version.md) (the two costs in a resolve, and the
  six things called a snapshot),
  [`docs/design/detecting-model-drift.md`](../design/detecting-model-drift.md) (option B — digest where snapshots
  land — whose "the state is already in hand" premise this changes),
  [`docs/design/version-format-migration.md`](../design/version-format-migration.md) (how a format version is
  added and migrated forward).

---

## 1. Context: the 743 MB

A downstream embedder (Sonoteca, a music-library workstation) imports a 44,400-file library through the embedded
server. It ran out of a 2 GB heap, twice. The second failure produced a heap dump, and the analysis of it is the
reason this ADR exists. The live set at the moment of death, as reported by MAT:

| Tenant | Retained | Share |
|---|---:|---:|
| `Snapshot`'s project state — the whole library as a `ModelElement` graph | **743,253,336 B** | 36.8 % |
| `BlobBuffer` — the same library, encoded | 195,306,528 B | 9.7 % |
| `ByteArrayOutputStream` inside `IOUtils.readBytesAndClose` — the same bytes, read *back* | 134,217,768 B | 6.7 % |
| H2's `BackgroundWriterThread` | 265,786,992 B | 13.2 % |
| The embedder's own client-side EMF model (503,497 objects) | ~199 MB | ~9.9 % |
| **Live heap** | **2.019 GB** | |

One of those rows has since been removed, and it is not the subject of this ADR. The read-back was a regression —
a `BYTEA` column handed `setBinaryStream`, which makes H2 spool to LOB storage and then read the whole LOB back; it is
fixed by sizing the buffer exactly from `VersionCodec.sizeOf` and calling `setBytes`
(`JdbcPersistenceProvider.insertVersion`).[^register] The frequency was lowered by raising the embedded server's
snapshot interval from the library default of 5 to 100, and that measurement is the one that makes this ADR necessary
rather than optional:

| Interval | Import allocates | Worst commit | Resolve | Store |
|---:|---:|---:|---:|---:|
| 5 | 5.92 GB | **237 MB** | 66 MB / 64 ms | 182 MB |
| 50 | 1.75 GB | **247 MB** | 66 MB | 29.7 MB |
| 100 | 1.52 GB | **257 MB** | 66 MB | 21.5 MB |
| 250 | 1.14 GB | 6.5 MB | 106 MB / 103 ms | 9.2 MB |

> **The interval does not lower the peak of a snapshot commit.** 237, 247 and 257 MB over the identical project.
> It changes how many commits pay it. The peak collapses at 250 only because the interval then *exceeds the commit
> count*, so no snapshot falls due at all — the cost is deferred, not removed. The library reaches version 100
> eventually, and that commit resolves the whole project, digests it and encodes it, at whatever size it has
> grown to by then.

So the structural problem is the first row, and it is a shape rather than a bug: **a snapshot materialises the whole
project as an object graph, and then encodes it.** Two full representations of the same model exist at once, the
larger of them about 4× the smaller, and both are built to produce a single `INSERT`.

## 2. The four facts that make a different shape possible

These were read out of the code rather than assumed, and each is cited because each one is load-bearing.

**Fact 1 — `writeElement` is self-contained.** `BinaryVersionCodec.writeElement` writes an element's id, type,
attributes, references, maps, feature maps and multi-valued attributes through `BinaryVersionCodec.writeStr` and
`BinaryVersionCodec.writeValue`, both of which write the value inline — `out.writeUTF(s)` behind a null flag. **There
is no string table, no offset table, no back-reference and no shared dictionary anywhere in the element body.** An
element's bytes depend on nothing outside that element.

> This is the enabler. It means an unchanged element's bytes can be copied from one blob into the next
> **byte-for-byte, without decoding it into a `ModelElement` at all.**

**Fact 2 — the project body is count-prefixed.** `BinaryVersionCodec.writeProject` writes `out.writeInt(ids.size())`
and then each element. A copy-forward encode must therefore know the final element count *before* writing any element.
It can: the count is the base's count, plus creates, minus deletes, and the guarded invariant behind
`structuralVersion` is that only `CreateDeleteOperation` changes a project's id set. `Project.structuralVersion()`
exists for exactly this class of consumer, and `InMemoryProject.addElement` / `InMemoryProject.removeElement` bump it
only when the key set actually changes.

**Fact 3 — the digest's order is not the blob's order.** `BinaryVersionCodec.writeProject` iterates
`Project.elementIds`, whose order is the backing map's (a `LinkedHashMap`, so insertion order). `ProjectDigest.of`
iterates `ProjectDigest.idsInCanonicalOrder`, which is a `TreeMap` keyed by id string — **sorted**. Rule 2 of the
canonicalisation ("elements are an identity set, so they are ordered by id") is deliberate and is not negotiable. So a
streaming digest over a blob needs some way to visit the blob's elements in id order.

**Fact 4 — the digest already streams, and does not need the project resident.** `ProjectDigest.of` writes each
element's wire form straight into the hash through `DigestSink` and keeps none of it: *"The wire map is built, written
straight through to the hash in canonical key order, and dropped. No sorted copy of it and no string of it: this is
the line the whole change is for."* — `ProjectDigest.of`'s own comment. The digest needs **one element at a time**, in
id order. It does not need the graph.

## 3. The correction: "encode directly from the change package" cannot be built as stated

The framing this ADR started from was:

> *Stop materialising the snapshot to encode it. Encode directly from the applied change package, so the 743 MB
> object graph never exists.*

The destination is right and the mechanism is not, and the reason is worth more than the conclusion.

A change package names the operations. To write a snapshot blob you need the bytes of **every** element in the
resulting project, not just the ones the package mentions — which fact 1 says you can copy forward from the base blob.
So far so good. The problem is applying the operations at all:

- `AbstractOperation.apply(Project)` takes **the whole project**. It resolves elements by
  id through `Project.element`, and a reference operation touches both ends of the link.
- To avoid materialising, you would need to know, *before applying*, which elements an operation will touch — a
  prefetch set — and apply onto only those.
- Two methods look like they would tell you, and neither promises it. `AbstractOperation.involvedModelElements` is
  documented as *"Used to scope a project's history to a single element"* — a **history** scope, not an
  apply-closure. `AbstractOperation.involvedFeatures` is documented as *"Every place this operation **writes**"*, and
  writes are not reads: an operation that reads the far side of a link to find an insertion index involves an
  element its `involvedFeatures()` need not name.
- Relying on either would be an invariant asserted in prose with nothing holding it — the shape of a defect this
  codebase has already been bitten by once: an invariant stated in a comment that a later operation type quietly
  falsified, found only because something else went looking.

And the two javadocs say so themselves, which is the part that should settle it. `involvedModelElements()` names the
scope it was written for; `involvedFeatures()` goes further and warns that *"an override must include everything the
operation writes"* — a rule about **overrides**, enforced by nothing, on a method whose default is a wildcard. **An
invariant documented for one purpose cannot be borrowed for another**, least of all one where the cost of being wrong
is silent.

And then the failure mode, which is why this is a refusal and not a preference:

> `apply` is documented **"robust; may be a no-op"**. An operation whose target element is
> absent from the project does not throw. So a prefetch set that missed one element produces a **silently skipped
> mutation**. The commit then computes `ProjectDigest.of(state)` over that same wrong state and stores the two
> together, so the blob and its digest agree perfectly — the one check designed to catch state divergence is
> computed from the divergence. The symptom would reach a user as the *client* being reported as drifted, months
> later, by a server that is wrong.

A design whose correctness rests on a prefetch set being complete, over an `apply` that cannot complain when it is
not, is not a design. **The fix has to be one that needs no claim about operations at all.**

## 4. Decision: a lazy, blob-backed `Project`

Add an implementation of `Project` that is backed by **(a stored blob + an offset index + an overlay)** instead of a
resident map:

| Part | What it holds | Size on a 500,000-element project |
|---|---|---|
| **base** | the previous snapshot's blob, as bytes or as a positioned reader over the stored blob | ~195 MB, or ~0 read through a channel |
| **index** | `id → (offset, length)` into the base body | ~20 MB |
| **overlay** | the `ModelElement`s that have been created or handed out for mutation since the base | the cohort, not the project |
| **tombstones** | ids removed since the base | the deletes |

It answers `Project`'s seven methods: `contains` (index ∪ overlay, minus tombstones), `element` (overlay, else decode
the base's byte range), `addElement` / `removeElement` (overlay / tombstone), `elementIds`, `structuralVersion`,
`copy`.

**Why this and not the streaming encode:** the lazy project needs **no claim about what an operation touches**,
because the project answers every query an operation can ask, whatever it asks. An element the operation reaches for
is decoded on demand; one it never mentions is never resident. There is no prefetch set to get wrong, and therefore no
silently-skipped mutation and no self-certifying digest. It also fixes the **read** path, which a streaming encode
does not touch at all: `VersioningEngine.resolve` materialises the whole project on every checkout, every conformance
check and every merge, and that cost is the dominant one in the resolve measurements above (66 MB whether the replay
is 5 deep or 200 deep — *"the dominant cost is materialising the project, which happens either way"*).

Four things follow, and they are the decision as much as the class is.

**4.1 The encode copies bytes forward.** `writeProject` gains a fast path that, for an element present in the base and
not in the overlay, copies its byte range from the base instead of calling `writeElement`. Fact 1 says the bytes are
identical; fact 2 says the count must be computed first. The fast path is **optional by construction**: the codec
probes for a narrow capability (`ByteBackedProject`, giving `bytesOf(id)`) and falls back to the generic
`writeElement` walk for any `Project` that does not offer it, so **correctness never depends on the fast path
existing.** The guard that matters is a seeded differential asserting the two paths produce **byte-identical blobs**,
because a copy-forward that drifted by one byte would store a decodable blob with wrong content — the same
silent-damage shape `BlobBuffer.array()`'s exact-fullness guard exists for.

**4.2 The digest streams over the index.** Fact 4 says the digest wants one element at a time in id order; fact 3 says
the blob is not in id order. Sorting the index's keys gives the order — it is the same `TreeMap` of 500,000 id strings
`idsInCanonicalOrder` already builds today, and it is the only sorted structure needed. The digest then pulls each
element in turn, encodes it into the hash, and drops it.

**4.3 `Project` has two implementations and no contract suite.** `InMemoryProject` (core) and `EmfProject`
(`repository-clientkit-emf`) both implement it, plus a `Counting` double in the integration tests, and **there is no
shared conformance suite holding them to the same behaviour** — each has its own tests. A third implementation whose
whole point is to be *indistinguishable* from the first is not something to add on top of that, so phase 2 below
writes a `ProjectContract` and runs it against `InMemoryProject` first. If it finds a disagreement between the two
existing implementations, that is a finding, not a delay.

**4.4 Reads must not promote.** This is the one place the design can quietly undo itself. `element(id)` has to promote
into the overlay, because `apply` mutates the element it is handed in place and a mutation to a transient decoded copy
would be lost. But a whole-project walk calls `element(id)` 500,000 times — so a walk would promote the entire project
into the overlay and materialise exactly what this ADR removes. So `Project` grows **one** method for the two walkers,
**with a default** so that neither existing implementation nor the test double has to change:

```java
/**
 * Visits every element for READING, in unspecified order. The visitor must not retain or mutate what it is
 * handed. The default is the obvious walk; an implementation that decodes elements on demand overrides it so
 * that a read-only walk does not make the whole project resident.
 */
default void forEachElement(Consumer<ModelElement> visitor) {
    for (ModelElementId id : elementIds()) {
        visitor.accept(element(id));
    }
}
```

`ProjectDigest` and the codec's generic path use it; nothing else does; `element(id)` keeps today's promote-on-access
semantics, so **`apply` is unchanged and no operation needs to be audited.** The contract is narrow enough to state in
one sentence, which is the test of whether it is safe to add — and because `Project` is in transpiled core, the
method and its default have to survive `BrowserSourceClosureTest`, which constrains what the signature may name:
`java.util.function.Consumer`, nothing server-side, and no lambda capture the transpiler refuses.

## 5. The three questions this ADR exists to settle

### 5.1 An offset index, not a sorted blob format

The alternative to an index is a `FORMAT_5` that writes a snapshot's elements **sorted by id**, so blob order is
canonical order and the digest can stream the blob directly with no index at all. Rejected; the table says why:

| | Sorted blob (`FORMAT_5`) | Offset index |
|---|---|---|
| Streaming digest | yes | yes (sort the index keys) |
| `element(id)` without a full walk | **no** — records are variable-length, so sorting buys no binary search | yes |
| `sizeOf` without a full walk | **no** | **yes** — see below |
| Works on blobs already in a store | **no** — two eras of format forever | **yes** |

The `sizeOf` row is decisive and was not obvious. The insert path requires an **exact** byte count before encoding,
because `BlobBuffer.array()` refuses a buffer that is not exactly full and the `BYTEA` column must be handed an
array.[^register] `VersionCodec.sizeOf` gets that count by encoding to a counting sink — which over a lazy project
would decode every element and defeat the whole design. **An index carrying each element's *length* makes `sizeOf`
O(changed):** base body size, plus the encoded size of the overlay's elements, minus the lengths of the elements they
replace and of the tombstoned ones. The index is not an optimisation of the lazy project; it is what makes its insert
path survive at all.

The index is built by a **skip-walk**: one pass over the base body that reads each element's framing and advances the
cursor, recording `(id, offset, length)` without constructing a `ModelElement`. No format change in phase 1, and it
works on every blob ever written. A stored index — a `FORMAT_5` trailer, additive exactly as `FORMAT_3`'s digest and
`FORMAT_4`'s chain were — is a named follow-on, to be taken **only if the skip-walk shows up in a measurement**, not
on the argument that it obviously would.

### 5.2 `Snapshot` keeps its shape; what changes is what a `Project` can be

`Snapshot` holds a `Project` and a digest, and already does not care which implementation. So:

- `Snapshot.capturing(state, digest)` is unchanged. The engine passes a lazy project instead of an
  `InMemoryProject`.
- `Snapshot.state()` calls `state.copy()`, and §5.3 makes that cheap, so the method keeps its contract rather than
  losing it.
- `Snapshot.restored(state, digest)` on the decode path is where the real consequence lands: a lazy snapshot
  **retains its blob**. `VersionCodec.decode(byte[])` today hands back a graph and lets the caller drop the array;
  afterwards, the array (or a handle to the stored blob) is what the snapshot *is*. This must be written into
  `Snapshot`'s javadoc, because a caller decoding versions in a loop now retains each one's bytes.
  `CachingPersistenceProvider` is exactly such a caller — and for it this is an improvement rather than a cost,
  since it already prices cached versions with `sizeOf` and today retains the materialised graph, which is the
  larger of the two by about 4×.
- `stateOwned()` — the no-copy read — loses most of its reason to exist once `copy()` is cheap. It is **not removed
  here**; removing it is a separate change with its own callers to check.

### 5.3 `copy()` shares the base, and copies only the overlay

A lazy project's `copy()` returns another lazy project pointing at **the same base bytes and the same index**, with a
deep copy of the overlay and the tombstone set. This is sound because a stored blob is **immutable** — written once,
never edited — and the index is derived from it. Sharing an immutable base is not aliasing live state, which is the
hazard `Snapshot.of`'s deep copy exists to prevent.

The remaining hazard is the inverse one and it is handled in §4.4: an element decoded from the base and *not* promoted
is a detached copy, so a caller that mutated it would lose the mutation. `element(id)` promotes; `forEachElement` is
documented as read-only; those are the only two ways in.

## 6. What this is worth, and what it does not fix

The peak of a snapshot commit on the measured 500,000-element shape, before and after:

| | Today | With this |
|---|---:|---:|
| Materialised project graph | **743 MB** (measured) | **0** — the overlay only, which is the cohort |
| Base blob, resident | 0 | ~195 MB, or ~0 read through a channel |
| Offset index | 0 | ~20 MB |
| New blob — one array, required by `setBytes` | 195 MB (measured) | 195 MB |
| **Snapshot commit peak** | **~938 MB** | **~410 MB**, or **~215 MB** with a channel-read base |

The two measured rows are the heap dump's; the index is arithmetic (500,000 entries of an id string, a long and an
int); the overlay is the thing §7 says is not yet measured. So the ratio below is a **projection with one unmeasured
term**, and the term is the one that decides it.

Three things it does not fix, stated plainly because an ADR that only lists wins is an advertisement:

1. **A version row still holds the whole project.** One blob-sized array is the floor while that is true, because
   `setBytes` needs a contiguous array and `setBinaryStream` on a `BYTEA` is the LOB trap §1 describes. The end
   of this road is **element-addressed snapshot storage** — rows per element, or a chunked blob — which is a
   different ADR and a migration. This one projects a 2.3–4.4× peak reduction without touching the storage schema.
2. **The replay still applies every operation.** Deep replay was measured cheap (1.6× the allocation and time of a
   5-deep replay, because materialising dominated) — and once materialising stops dominating, that ratio changes
   and will need re-measuring. A number that was reassuring for the old shape is not evidence about the new one.
3. **It says nothing about the embedder's own ~199 MB of client-side model**, or about the ~3.5 MB per encode
   already measured in the writes themselves and still unexplained — the walk over an element's accessors costs
   0.05× the blob, the two buffer copies cost ~2.5 MB, and the remaining ~3.5 MB is in `DataOutputStream`'s writes
   somewhere that three refuted hypotheses did not find.

## 7. The measurement this is owed before it is built

**How many elements does a commit's cohort actually touch?** The win in §6 is "the overlay, not the project", and the
overlay's size is the union of the elements the replayed change packages touch. I have used ~100,000 for a
40,000-operation cohort as an **illustration, and it is not a measurement** — it decides whether the gain is 2.7× or
10×, so it should not be quoted as though it were one.

What can be argued now, without measuring: during a **first import** nearly every operation is a create, so the
touched set is the newly-created elements plus a handful of containers, and the lazy project's advantage is close to
total — the base contributes almost nothing to the overlay. During **ordinary editing** the cohort is small in
absolute terms, so the overlay is small either way. The uncomfortable case is a **bulk edit across an existing
library** (retag 50,000 files), where the overlay approaches the project and the lazy project degenerates to the
resident one plus an index. That case needs the measurement, and it is the one that would justify evicting promoted
elements whose operations have already been applied — which is possible precisely because the base is immutable, and
is deliberately **not** designed here.

## 8. Phasing

| # | Step | Done when |
|---|---|---|
| 1 | The skip-walk index over a `FORMAT_1..4` snapshot body | the index's `(offset, length)` for every element matches a byte range that decodes to the element the eager path produces, over the seeded corpus |
| 2 | A `ProjectContract` (§4.3) green against `InMemoryProject`, then `BlobBackedProject` with promote-on-`element` | the same suite, unmodified, green against both — and anything it says about `EmfProject` recorded either way |
| 3 | `Project.forEachElement` + `ProjectDigest` over it | the digest of a lazy project equals the digest of the eager project it was built from, for every shape `ProjectDigestTest` builds; `BrowserSourceClosureTest` green (the method is in transpiled core) |
| 4 | `sizeOf` from the index | exact against `encodeTo`, to the byte, including an overlay that replaces a larger element with a smaller one |
| 5 | The copy-forward `writeProject` behind the capability probe | **byte-identical** blobs from the two paths over a seeded differential; and a blob written by the fast path decodes to a project with the same digest |
| 6 | `resolve` returns a lazy project | the peak-residency measurement of §6, re-run; the replay-depth ratio of §6's second caveat re-measured rather than carried over |

Falsification mutants this must survive, named now so they are not invented after the fact to fit: the index's length
field off by one; the copy-forward path used for an element that *is* in the overlay; `forEachElement` promoting;
`copy()` sharing the overlay instead of copying it; the count prefix computed from the base's count without the
creates; and the capability probe matching a project whose base has been superseded.

[^register]: The insert-path findings cited here — the `BYTEA`/LOB regression, the exact-size buffer, the snapshot
interval, and the heap-dump budget of §1 — were investigated from the embedding project and are recorded in its
decision register rather than here, because they were found by running its import. The facts they rest on are all in
this repository's code and are cited by type and method above; the register entries are provenance, not authority.
