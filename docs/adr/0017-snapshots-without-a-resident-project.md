# ADR 0017 — Snapshots without a resident project: a blob-backed `Project`, a copy-forward encode, and a streaming digest

- **Status:** **Accepted — phases 1, 2, 3, 5, 6, 7, 8, 9, 10 and 11 built**; phase 4 deliberately dropped. Phase 7's
  end-to-end verification is **closed for the mechanism and still owed for the embedder's figure** (§8, §10):
  an import now runs end to end on both arms in this repository and lands in the column §6 predicts, measured;
  what no test here can produce is that import at the embedder's scale on the embedder's machine. Phase 8 is the `has_snapshot` column §9 recorded as a
  decision left open, taken after acceptance because it turned out to be load-bearing rather than incremental:
  without it phase 6's lazy base read happened *after* the walk had already materialised the project. Phase 9
  is the other half of the same correction — the walk's **allocation rate**, which phase 1 chose to pay and
  nobody had counted. It was **1.02× a full decode**, so the lazy path had moved the peak and left the garbage
  exactly where it was. Phase 10 closes §6's last open number, the ~3.5 MB per encode D-216 left unexplained:
  it was not in the writes at all, it was a deep copy of the whole project, taken so that the encoder could
  read it. **Phase 11 is the one this record did not think it needed**, and §8 says why it is the reason to
  distrust the others' framing: phases 1–10 are all about what *this* repository does with a lazy project, and
  the embedder's library still could not be opened twice, because the client-side mapper a checkout exists to
  feed walked the whole project through `element` and promoted every one of its 855,734 elements into the
  overlay. A premise kept in the codec, the resolve, the index pass and the commit, and broken at the point of
  consumption, is not kept — so phase 11 is stated as a property of *every* walk rather than of one method, and
  stating it that way found the same defect in `WireCodec.writeProjectStream` and in both NDJSON checkout
  servlets, all three carrying javadoc asserting bounded memory that was true of what they held and false of
  what they left behind. It is written before the code for the same reason
  ADR 0014 preceded the content-type seam: it changes what a `Project` *is* for every caller of
  `VersioningEngine.resolve`, it changes the input path of the state digest, and **the failure mode of getting it
  wrong is silent** — a project state missing an operation's effect, certified by a digest computed over that same
  missing state. §3 is the part to read first: it records the design the measurements pointed at, **and why it
  cannot be built as it was first described.** **Amended 2026-10-04**: §7's measurement has been made, and it
  changed two things in this record — the overlay is **4.2× smaller** than the illustration it replaced, and §6's
  projection turns out to be **conditional**, worth nothing at the one commit that matters most. §5.4 is the
  decision that follows, and §7.1's swept bulk-edit curve is why it is the only one needed: the import is the only
  measured case where the overlay is the whole project. **Amended again on building it**: §9 records the five
  things the code changed in this document, including two methods this record asked for that turned out to be the
  wrong ones.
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
larger of them about 4× the smaller, and both are built to produce a single `INSERT`. (**The 4× is this
record's figure for the embedder's model and it was measured on 2026-10-15** — on this repository's own models
the graph is **7.9–10.7×** the blob. §5.2's addendum says which half of the 4× transferred and which did not.)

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

### 3.1 The measurement looked for that corruption and did not find it

§7's instrument reports both sets, so the gap is now a number rather than an argument. On a real 42,226-operation
import commit, `involvedModelElements()` named **19,014 of the 23,614** elements the apply asked for — **19.5%
short** — and the mechanism is exact: `CreateDeleteOperation` overrides `involvedFeatures()` to name *every* element
it carries (its javadoc says the inherited default "would therefore account for a deep delete's first element and
silently ignore the rest") and leaves `involvedModelElements()` on that default, which names `elements.get(0)` alone.

**But of the 6,404 ids that commit's apply actually *resolved*, zero were unnamed.** Every short id is an element a
deep create *adds*, and `addElement` adds it whether or not anything made it resident first. So a prefetch set built
from the declared set would have survived this workload intact.

> That is weaker than this section reads like, and saying so is the point. **The refusal above stands on the
> contract, not on a demonstrated corruption.** An import is almost all creates, which makes it the *easiest*
> workload for a declared set to survive; a delete- or reference-heavy one is where the shortfall would be expected
> to bite. What the measurement adds is a **tripwire**: the day an operation type resolves an element it does not
> declare, the fifth assertion in the embedder's `WhatACohortTouchesTest` goes red and names it. Until then this is
> a contract that happens to hold, which is exactly the thing a design should not rest on.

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

  > **Half of this landed on 2026-10-15, by a different route than the sentence above imagines, and the other
  > half is still owed.**
  >
  > What was wrong first: `CachingPersistenceProvider` did not implement `LazySnapshotReads` at all, and
  > `VersioningEngine` probes the outermost provider — so a cache in front of a lazy-capable store made phase 6
  > unreachable for `resolve`, phase 6's only caller, in the default configuration. Neither the operator guide
  > nor the config reference said so.
  >
  > **What landed:** the cache now holds the *blob* for lazy reads and builds the snapshot over the cached bytes,
  > so a resolve pays neither a fetch nor a materialisation, and those entries are weighed at the bytes they
  > retain. Forwarding the capability without caching the bytes was measured first and rejected — 2–18× the time
  > with H2 in process, so with the I/O free (`WhatAResolveCostsByProviderTest`).
  >
  > **What was still owed landed the same day, and the sentence at the top of this bullet is now true of the
  > decode path too.** `BinaryVersionCodec.decode` builds the span index with the real readers — the walk it
  > already performed for `lazySnapshot` — and attaches a `BlobBackedProject` over the blob, so a `version()`
  > cache entry retains the bytes rather than the graph. **Measured: 7.9–10.7× the recorded weight before,
  > 1.10–1.36× after**, which is the same margin as the lazy half and is the offset index
  > (`HowMuchBiggerAGraphIsThanItsBlobTest`). Per cached version that is 5.8 to 9.5 times less retained heap.
  >
  > Three things about the shape of it, because each was a choice:
  >
  > - **The change package stays eager.** A version's operations are what a history read and a replay are made
  >   of; phase 9 already gives the caller that wants neither a `lazySnapshot` returning the snapshot alone.
  > - **Allocation is unchanged, and that is the point.** The index walk decodes every element and drops it, so
  >   a lazy decode asks the allocator for what a materialising one asks for — phase 9 measured 1.02×, and
  >   `WhatTheIndexPassAllocatesTest` now reports the two arms within 0.2% of each other when its comparison
  >   arm is the materialising decode. Peak, not allocation, is what exhausted the heap.
  > - **Two cases still materialise, and `VersionCodec.decodeMaterialised` is how the store asks**: a pending
  >   `reencodeOnRead` migration, because the copy-forward encode would carry the superseded element framing
  >   out of the old blob into the new one, and `withEagerSnapshotReads()`, which this record describes as the
  >   way back if something downstream depends on the materialised implementation — a switch reaching only one
  >   of two read paths would not be that. `WhatADecodedVersionHoldsTest` pins all three rules.
  >
  > **And it cost the cache's own gauge, which is worth recording here because this record asked for the
  > change.** The resolve walk asks `carriesSnapshot` of the snapshot-bearing version every time, and
  > `CachingPersistenceProvider` answers that from a resident version while admitting nothing on a miss. While
  > the next step read the same version eagerly, that probe was warm; once the lazy read replaced it, nothing
  > admitted the version as a decoded entry and the probe missed on every resolve. A hot-head resolve served
  > entirely from memory reported a hit ratio of **0.49** until the probe was changed to one that counts
  > neither hit nor miss (`SnapshotCache.peek`), after which it reports 0.98. Phase 6 moved a read; the
  > statistics still described the read it replaced.
  >
  > **And the ratio is measured now, as of the same day — it is 7.9–10.7×, not 4×.**
  > `HowMuchBiggerAGraphIsThanItsBlobTest` holds eight independently decoded `Version`s and eight blob-backed
  > snapshots of the same version, and reads the retained heap of each against the blob's exact length, over
  > four models from 231 to 30,292 elements and three runs. A decoded cache entry retains **7.9–10.7×** the
  > weight the cache recorded for it; a blob entry retains **1.06–1.36×** — the array plus its offset index, so
  > `residentBytes` is a lower bound on *both* halves rather than exact on one of them. §6's own arithmetic put
  > the index at 1.11× and the synthetic models measure 1.09–1.12, which is the one number in this record that
  > came out where it said it would.
  >
  > **Where the 4× came apart is worth more than the correction.** Of its two per-element halves, the resident
  > one transfers and the encoded one does not: a decoded element costs **1,301–1,636 bytes** here against the
  > dump's 1,476, across two metamodels and a 130× range of size, while an *encoded* element costs **152–164**
  > here against the dump's 372. A blob is what a model's elements contain, and Gutenberg books carry short
  > titles where a Sonoteca element carries paths, hashes and timestamps. So "about 4×" was never a constant of
  > this cache or this codec — it is one model's data — and this record stated it as though it were a property
  > of the two representations. What should be quoted instead is the ~1.5 KB resident per element, divided by
  > the deployment's own bytes per encoded element.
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

### 5.4 The snapshot interval becomes a bound on the overlay, not a count of versions

§7 measured the overlay at a real snapshot and found it was **the entire project**, because the replay window
contained a bulk import. That is not a flaw in the lazy project; it is the lazy project working correctly over a
base blob that predates 23,613 creates. And it inverts a tuning decision the embedder has already taken.

The embedder raised its interval from 5 to 100 so that snapshots would be **rare**, because each one cost ~250 MB
whatever the interval was. Once a snapshot's cost is *overlay + blob* rather than *whole project + blob*, rare is
the wrong goal: a long interval is precisely what lets the overlay grow. The two levers swap places.

> **So the policy should bound the overlay, not count versions.** `SnapshotPolicy.intervalFor(projectId)` is already
> per-project, `JdbcSnapshotPolicy` already reads overrides from the database, and `AdminControlApi.snapshotInterval`
> already exposes them — so the seam exists. What is missing is a policy that says *snapshot when the elements
> touched since the last one exceed N*, which is a number the engine can carry cheaply because the lazy project is
> already holding exactly that set.

Two consequences worth naming now, because they are cheap and they are what the measurement bought:

- **A bulk load should snapshot when it finishes.** At that moment the state is already resident and already
  digested, so the snapshot is nearly free — and it resets the overlay to zero for every commit after it. Without
  it, the first snapshot after an import pays the full project no matter what else this ADR does.
- **An interval far smaller than 100 becomes attractive**, since a cheap snapshot taken often is what keeps the
  overlay small. The number is not chosen here; it needs the replay-depth measurement of §6 re-run against the new
  shape, which that section already says is owed.

## 6. What this is worth, and what it does not fix

The peak of a snapshot commit on the measured 500,000-element shape, before and after:

| | Today | Steady state | First snapshot after a bulk import |
|---|---:|---:|---:|
| Materialised project graph | **743 MB** (measured) | **0** | **0** |
| Overlay — the elements the replay promotes | 0 | ~6 MB (0.84%, measured) | **743 MB** (100%, measured) |
| Base blob, resident | 0 | ~195 MB, or ~0 through a channel | ~0 (it predates the import) |
| Offset index | 0 | ~21 MB | ~0 |
| New blob — one array, required by `setBytes` | 195 MB (measured) | 195 MB | 195 MB |
| **Snapshot commit peak** | **~938 MB** | **~416 MB**, or **~222 MB** | **~938 MB — unchanged** |

**§7's measurement split this table in two, and the right-hand column is the one that matters.** A snapshot whose
replay window contains a bulk import holds every element that import created, so the overlay *is* the project and
this ADR buys nothing at that one commit. §5.4 is what to do about it; the lazy project is not it.

The 743 MB and 195 MB rows are the heap dump's. The overlay percentages are §7's, measured. The index is arithmetic
(roughly 500,000 entries of an id string, a long and an int); the per-element conversions come from the same dump —
**1,476 bytes per element resident** (743,253,336 over 503,497) against **372 bytes encoded** (195,306,528 over
~524,000), which is the 4× between the two representations stated once as a number. **Measured against this
repository's codec on 2026-10-15, the left-hand figure holds and the right-hand one does not**: 1,301–1,636
bytes per element resident, 152–164 encoded, so the ratio here is 7.9–10.7× (§5.2's addendum). The per-element
resident cost is the portable number; the ratio is a property of what the elements contain.

Three things it does not fix, stated plainly because an ADR that only lists wins is an advertisement:

1. **A version row still holds the whole project.** One blob-sized array is the floor while that is true, because
   `setBytes` needs a contiguous array and `setBinaryStream` on a `BYTEA` is the LOB trap §1 describes. The end
   of this road is **element-addressed snapshot storage** — rows per element, or a chunked blob — which is a
   different ADR and a migration. In the steady state this one projects a **2.3–4.2×** peak reduction without
   touching the storage schema, and at the first snapshot after an import, **1.0×**.
2. **The replay still applies every operation.** Deep replay was measured cheap (1.6× the allocation and time of a
   5-deep replay, because materialising dominated) — and once materialising stops dominating, that ratio changes
   and will need re-measuring. A number that was reassuring for the old shape is not evidence about the new one.
3. **It says nothing about the embedder's own ~199 MB of client-side model** — and the embedder has now measured
   it, which is worth recording here because this table is where the figure came from. Its client-side EMF model
   costs **362 bytes an object**, linear across three sizes, which reproduces MAT's 199 MB to within 13% when
   multiplied by the dump's own object count. Projected at the 11.3 objects per file the dump implies (and D-222
   corroborates at 11.81 on the repository side): **392 MB at 100,000 tracks** and **3,920 MB at a million** —
   a tenth of that embedder's steady-state budget at its reference size, and **64% of its whole budget at its
   upper scenario**. So this row is the one that scales worst of all of them, and it is not Vellum's to fix:
   what it would take is a client-side model that is not whole-library, which is the embedder's own decision
   (recorded in its register). Vellum's part is already here — the partitioning that makes such a model possible
   is `TesseraPartitioningStrategy`, and nothing in this ADR obstructs it.

   One piece of it *is* Vellum's, and is named rather than left implied: the client-side change recorder observes
   through an `EContentAdapter`, which EMF propagates to every object in the tree, so every object acquires an
   `eAdapters` list it would not otherwise have — measured at **73 bytes an object, 16.7%** of that model's
   resident total. That is the cost of the observation mechanism rather than of the data, and the alternative —
   deriving operations from the command stack, which `CommandStackChangeRecorder` already brackets — is an ADR
   nobody has written.

   **And one more piece of it was Vellum's, found the way this row was: from the embedder's heap dump.** That
   client-side model is built *out of* a checkout, and until phase 11 the building promoted every element of the
   checkout into the overlay — so the two representations above were resident **at the same time**, measured at
   855,734 `InMemoryModelElement` beside 855,734 `EPropertiesHolderImpl` and an overlay retaining **1.23 GB**. The
   row's "it is not Vellum's to fix" was right about the model and wrong about the sum: the second copy was this
   repository's, on a path that runs only at startup, which is why it showed up as a library that imported once and
   would not reopen.

   It used to name a second gap here
   — "~3.5 MB per encode already measured in the writes themselves and still unexplained" — and that gap is
   closed, by phase 10, which also retracts the sentence: the remainder was never in the writes.
   `writeVersion` asked the snapshot for `state()`, and `Snapshot.state()` deep-copies the whole project, so
   every encode built a second complete object graph in order to read it — **twice per insert**, since `sizeOf`
   runs the same writer to count the bytes before `encodeTo` writes them. Which also corrects caveat 1 above:
   the floor was never "one blob-sized array", it was that plus a project.

## 7. The measurement, made

**How many elements does a commit's operations actually touch?** §6's win is "the overlay, not the project", and
this record first went out saying the overlay had never been measured and that ~100,000 for a 40,000-operation
cohort was an illustration. It has now been measured, on real import cohorts committed through a real embedded
server: `WhatACohortTouchesTest` in the embedding project.

**The instrument is a counting `Project`, not `involvedModelElements()`** — for the reason §3 gives, and because an
instrument that used the proxy would have been measuring the proxy. It wraps the project the operations are applied
to and records every id they reach for. Both numbers are reported; §3.1 is what the gap between them turned out to
mean.

| | 200 files | 2,000 files |
|---|---:|---:|
| Operations in the import commit | 4,228 | **42,226** |
| Distinct elements the apply touched | 2,365 | **23,614** |
| …of which created | 2,364 | 23,613 |
| …of which resolved through `element`/`contains` | 644 | 6,404 |
| Named by `involvedModelElements()` | 1,905 | 19,014 (**19.5% short**) |
| Resolved but never named | **0** | **0** |
| Operations per imported file | 21.14 | **21.11** |
| Elements per imported file | 11.83 | **11.81** |
| **Elements per operation** | 0.559 | **0.559** |
| Overlay at a snapshot whose window holds the import | 2,366 of 2,365 (**100%**) | 23,615 of 23,614 (**100%**) |
| Overlay over one interval of ordinary editing | 18 of 2,365 (0.76%) | 198 of 23,614 (**0.84%**) |

Linear to three figures across a tenfold change in size, which is what makes the per-file numbers usable rather
than anecdotal. Two cross-checks fall out and both hold: 21.11 operations per file is the **21** an independent test
measured when the embedder's 40,000-operation commit ceiling was chosen, and 11.81 elements per file over the
reported 44,400-file library predicts **524,000 elements** against the **503,497** the heap dump counted.

**Three answers, and the third is the one that changed this record.**

1. **The illustration was 4.2× too high.** A commit at the 40,000-operation ceiling touches about **22,400**
   elements, not 100,000 — measured at 23,614 for 42,226. At 1,476 bytes per resident element that is ~33 MB, not
   ~148 MB.
2. **Ordinary editing is nothing at all.** One snapshot interval of it accumulated **0.84%** of the project. This is
   the steady state, and in it the lazy project removes essentially the whole 743 MB.
3. **The overlay at a real snapshot was 100% of the project.** Not reasoned — the run crossed version 100, the
   interval-100 snapshot landed, and the union of what the 100 packages before it touched was 23,615 of 23,614
   elements. Because the import was inside the replay window, and a replay that recreates the library holds the
   library. **At that one commit the lazy project buys nothing**, which is §5.4's subject and the correction §6's
   table now carries.

### 7.1 The bulk-edit curve, swept

The third case — a bulk edit over an existing library — was left as a sentence: *a bulk edit's overlay is the size
of its selection*. `TheBulkEditCurveTest` sweeps it, over real `BulkEdit` runs through the same server. At 2,000
files and 23,665 elements:

| Arm | Targets | Commits | Operations | Elements | Per target | % of project |
|---|---:|---:|---:|---:|---:|---:|
| scalar on an audio file | 1 → 2,000 | 1 | targets + 1 | **= targets** | **1.000** at every size | 0.00% → **8.45%** |
| scalar on a release | 1 → 200 | 1 | targets + 1 | **= targets** | **1.000** at every size | 0.00% → 0.85% |
| the same 1,000 targets, chunked | 1,000 | **10** | 1,010 | **1,000** | 1.000 | 4.23% |
| each target also creates an element | 50 | 1 | 151 | 101 | **2.020** | 0.43% |
| each target shares one element | 50 | 1 | 51 | 50 | **1.000** | 0.21% |

**The slope is exactly 1.000 across three decades**, so the sentence was right and is now a line rather than an
anecdote: a bulk edit's overlay is its selection. A selection that *creates* an element each doubles it; one that
*shares* an element across the selection does not, because the reference is stored on the selected side only.

**Chunking does not reduce the overlay, and that is the row to read twice.** `BulkEdit` cuts 1,000 targets into ten
composites and commits each separately, which is what REQ-VEL-84 asks of it — and the overlay is still 1,000, every
target. A snapshot's replay window spans every chunk, and the overlay is the **union over the window**, not the
largest commit in it. Chunking bounds the change package; it does nothing for residency. A reading of the chunking
decision that expects both is the one mistake this measurement forecloses.

**And the bound turns out to be the metamodel's, not the user's.** The element-type histogram is the denominator,
and it says the library is **wide and shallow**: 17 types at the measured size, the largest (`MetadataSourceRecord`)
**17.6%** of the project, and the largest a user selects from (`AudioFile`) **8.45%**. So a single-type bulk edit of
slope *k* has an overlay of at most ~17.6% × *k*, and the realistic worst case — retag every audio file — is
**8.45%**, about 65 MB on the reported library. There is no selection reachable through the bulk-edit surface that
approaches the project.

> Which settles the shape of §6's table. **The import is the only measured case where the overlay is the project.**
> Ordinary editing is 0.84%, the worst bulk edit 8.45%, a cascading one perhaps a quarter — and the post-import
> snapshot 100%. §5.4 is therefore not one mitigation among several; it is the whole of what this ADR still needs.

**Still owed.** Whether a bulk edit can *cascade* past one type — a retag that also rewrites each file's source
records would be 8.45% + 17.75% ≈ 26% — is arithmetic here rather than a measurement, because no production path
currently does it. The histogram assertion is the tripwire: if a later slice makes one type dominate the library, a
bulk edit over it would approach the project, and the test names the type.

## 8. Phasing

| # | Step | Done when |
|---|---|---|
| 1 | The skip-walk index over a `FORMAT_1..4` snapshot body | the index's `(offset, length)` for every element matches a byte range that decodes to the element the eager path produces, over the seeded corpus |
| 2 | A `ProjectContract` (§4.3) green against `InMemoryProject`, then `BlobBackedProject` with promote-on-`element` | the same suite, unmodified, green against both — and anything it says about `EmfProject` recorded either way |
| 3 | `Project.forEachElement` + `ProjectDigest` over it | the digest of a lazy project equals the digest of the eager project it was built from, for every shape `ProjectDigestTest` builds; `BrowserSourceClosureTest` green (the method is in transpiled core) |
| 4 | `sizeOf` from the index | exact against `encodeTo`, to the byte, including an overlay that replaces a larger element with a smaller one |
| 5 | The copy-forward `writeProject` behind the capability probe | **byte-identical** blobs from the two paths over a seeded differential; and a blob written by the fast path decodes to a project with the same digest |
| 6 | `resolve` returns a lazy project | the peak-residency measurement of §6, re-run; the replay-depth ratio of §6's second caveat re-measured rather than carried over |
| 7 | §5.4: a snapshot when a bulk load finishes, and a policy that bounds the overlay instead of counting versions | **half closed** (§10): `AnImportsPeakFollowsTheBoundedColumnTest` runs an import end to end on both arms and measures which of §6's columns it lands in — bounded, the overlay stays inside the replay window at every scale; unbounded, it is the whole import. The embedder's own import at its own scale is still owed, and is still not producible here |
| 8 | A `has_snapshot` column, so the walk finds the nearest snapshot without decoding it (added after acceptance; §9's open decision) | a counted resolve decodes exactly the versions whose change packages it replays, and **not** the one carrying the snapshot; both walks agree on the state; and a column that disagrees with its blob costs a fetch rather than an answer |
| 9 | The index walk skips what it will not keep, on the same traversal (added after acceptance; phase 1's unpriced cost) | indexing a snapshot behind 10,000 operations costs the same as indexing one behind a single operation, **to the byte**; the per-element figure is a small multiple of the index that is kept rather than a multiple of the project; and every skip lands exactly where the reader would, for every string shape and every block an element can carry |
| 10 | The encode reads the project instead of copying it (added after acceptance; §6's last open number) | the encode copies the project **zero** times and the size count that precedes it zero times, with the counter-arm that the instrument can see a copy; the blob is byte-for-byte what the copying encoder produced; and the encode costs less than the copy it dropped, measured on one project in one JVM |
| 11 | Every whole-project walk reads rather than fetches, the consumer's included (added after acceptance; the embedder's restart `OutOfMemoryError`) | a real `BlobBackedProject` has **zero** resident elements *after* an EMF resource has been built out of it, with the differential that the document is the one an eager project produces; the mapper calls `element` zero times, counted, because nothing else can see the difference; and no production whole-project walk that only reads is left on the promoting accessor |

**Built: 1, 2, 3, 5, 6, 7, 8, 9, 10, 11.** `SnapshotIndex`, `BlobBackedProject`, `ProjectContract`, the streaming
digest, the copy-forward encode behind its probe, a `resolve` that reads its base out of the blob, the bound of
§5.4, a walk that asks a column, a walk that skips what it drops, an encode that reads the project where it
lies, and a consumer that does too. **Phase 4 is dropped** rather than built, for the reason §9 gives.

**Phase 11 is the one this document did not think it needed, and it is the reason to distrust the others' framing.**
Phases 1–10 are all about what *this repository* does with a lazy project, and every one of them holds. The
embedder's library still could not be opened twice, because `EmfModelMapper.toResource` — the client-side mapper,
the thing a checkout exists to feed — walked the whole project through `element` and promoted all 855,734 elements
of it into the overlay while building the EMF form beside them. A premise kept in the codec, the resolve, the index
pass and the commit, and broken at the point of consumption, is not kept. Phase 11 is therefore stated as a property
of *every* walk rather than of one method, and it found the same defect in `WireCodec.writeProjectStream` and in both
NDJSON checkout servlets — all three of which carry javadoc asserting bounded memory, which was true of what they
*held* and false of what they *left behind*.

Phase 7 is three pieces: `SnapshotPolicy.bounded(interval, operations)`, a count `VersioningEngine` keeps per
project and resets when a snapshot is stored, and `JdbcPersistenceProvider.withEagerSnapshotReads()` — the way
back to the materialising read. **Its "done when" is now half closed; the other half is still not closeable here.** It asks for the
embedder's import re-run end to end against its own 44,400-file library, which is the embedder's to run on its own
machine — and §10 records what turned out to be separable from that: the *mechanism* the done-when is about is a
question about overlay size, which an import run end to end in this repository answers. What this repository also
pins, and did from the start, is the arithmetic at every scale (`TheOperationBoundTest`: the
crossing commit arms the next, a snapshot resets the window, small commits accumulate, the interval still fires,
and the worst window stays at 901 operations where unbounded it reaches 4,010) and the differential between the
two arms (`TheLazyAndEagerArmsAreComparedTest`: the same digest both ways, and **5 resident elements of 200**
against a project materialised whole). Until that import runs, the switch is the honest form of the claim: the
peaks can be *compared* rather than asserted, and §6's two columns can be told apart by measurement instead of by
this document saying they differ.

## 9. What the building changed in this document

An ADR that survived its own implementation unchanged would be suspicious. Thirteen things moved, and the first
two are corrections to designs this record asked for by name.

**§4.4's `forEachElement` would have had no caller.** It was specified as a visitor over every element in
unspecified order; the digest needs *canonical* (id) order and so could not use it, and the encoder did not want
it. The method the design actually needs is a non-promoting read **by id** — `Project.elementForReading` — because
only the caller knows which order it wants. Built, found callerless, replaced: the
mechanism-with-no-production-caller shape this codebase sweeps for, caught before it shipped rather than by a later
audit.

**§5.1's `O(changed)` `sizeOf` is dropped deliberately.** `sizeOf` runs `encodeTo` into a counting sink, so once
the encode copies bytes instead of decoding them the count is *already* cheap — and it is still the writer's own
byte count rather than a second answer that could disagree with it. D-216 and D-219 are both about a size that had
to agree with its blob; trading that guarantee for a constant factor is the wrong way round.

**§4.1's "byte-identical blobs from the two paths" holds only for a project nothing has touched.** Element order is
not part of a project's value, and the two implementations order differently once edited — a replaced element keeps
its place in a `LinkedHashMap` and moves to the end of a lazy project's overlay. The differential is therefore per
element: the same ids, and for every id the same bytes. Whole-blob identity is kept as its own test for the
untouched case, and getting *that* to hold changed the index — the offsets were stored in hash order because that
was the order the sort produced, and a lazy project walks those slots to enumerate its ids, so an untouched project
re-encoded to a blob equivalent to its base rather than equal to it.

**§6's index row was wrong in the expensive direction, then came out better anyway.** "Roughly 500,000 entries of
an id string, a long and an int" counted fields and not objects: a real `Map<ModelElementId, long[]>` is nearer
**56 MB**, and the ids are the bulk of it. So the index holds no ids at all — four parallel `int` arrays, with a
candidate's id verified by reading it back out of the immutable blob — which is **8 MB** where this record
projected 21.

**Phase 6 did not make the walk lazy, and the sentence that said so was too kind to it.** This record used to
read: "the cost is one re-read of the snapshot-bearing row, against materialising the project." That is the wrong
way round. The walk held a decoded `Version` as its cursor and tested `hasSnapshot()` on it, so the row it stopped
on — the one carrying the snapshot, every time, by definition — **had already been fetched and decoded**. The
project was materialised, found unnecessary, dropped, and then read again out of bytes. The lazy read was real and
the peak was untouched; the re-read was the cheap half of the cost, not the whole of it.

So phase 8: `versions.has_snapshot`, nullable, with null meaning "ask the blob" — D-207's arrangement, except
that here `false` is a real value, so NULL has to be the sentinel and `wasNull` is what tells them apart. The
question is `PersistenceProvider.carriesSnapshot`, and **its default decodes**: a provider that has not
overridden it is slow rather than wrong, which is the opposite of the catalog defaults that returned empty and let
a durable node serve nothing. It is overridden in three places, and each override is load-bearing: the JDBC store
(the column), the caching decorator (the structural delegation guard refused the build without it), and the chaos
harness (so the read a fault-injection test fails is the read production makes). Measured over a 4,000-element
project with a replay depth of 3: asking allocates 2,588,048 bytes against 5,047,848 for decoding to ask, and the
difference is one decoded project. That figure is allocation **rate**; the peak claim is that no whole-project
`InMemoryProject` is built at all, which is asserted by watching which rows get decoded rather than by weighing
anything.

**And the first version of phase 8 could loop until the heap gave out.** It trusted the column as the authority:
ask, and on "no" fetch, append to the replay, step to the parent. Handed a provider whose `carriesSnapshot`
answered `false` for a snapshot-bearing root — a test double that answers `false` to every boolean it has no
opinion about, written three slices before this method existed — it stepped to a null parent, asked again, got
`false` again, fetched the same row again, and appended it to the replay list until the fork died of `Java heap
space`. A resolve exhausting a heap because a column disagreed with its blob, in the ADR about not exhausting
heaps. The fix is that **the blob stays the authority**: the loop reads `hasSnapshot()` off the version it fetched
anyway, so a wrong column costs one fetch and never an answer, and a parentless version with no snapshot is
refused by name instead of walked past. `carriesSnapshot` is a shortcut, not a source of truth.

> That was found by `WhoTheResolvedBaseIsCopiedForTest`, which is about deep-copying a snapshot and has nothing to
> do with any of this. **Second time in this ADR**, after the torture oracle in phase 6, and both times for the
> same underlying reason: a seam added to an interface that other code already implements is tested by whatever
> already implements it, whether or not that code was written with the seam in mind. The lesson is not "add more
> defensiveness" — it is that the cheap new answer must never become the authority over the expensive old one.

**§5.4's bound could not be a version count, and choosing its unit inverts the tuning.** What a snapshot costs is
elements; what the engine has in hand when it decides is operations. Measured, operations bound elements from
above — 0.559 per operation on the import, 1.000 on the worst reachable bulk edit, and never more than one, since
no operation touches two elements (§7, §7.1) — so operations are a *sound* upper bound on the cost, which a count
of versions is not at any ratio. The consequence is the part this record did not see: the two levers tune in
opposite directions. While a snapshot cost the whole project, making snapshots **rare** was the only lever worth
pulling, and the embedder had just chosen an interval of 100 for exactly that reason. Now that one costs the work
in its window, rare is what lets the window grow — so the interval becomes the backstop and the bound becomes the
number you set. And the bound arms the **next** commit rather than the committing one, because the counter has to
move after the decision for `prepareSnapshot` outside the write lock and `append` inside it to reach the same
answer; a window therefore holds the bound plus one commit, which is still a bound and not a guess.

**Phase 7 needed a way back, and the composition ledger asked for it by name.** §4.3 chose two implementations
behind one interface with no shared contract; what it never said is how a deployment *chooses* between them.
Nothing did. The lazy path is taken whenever the provider is a `JdbcPersistenceProvider` carrying the binary
codec, so the only way to reach the eager path was an encrypting codec or the in-memory provider — by accident
rather than by choice. That is not enough for phase 7's own "done when", which compares two peaks, so
`JdbcPersistenceProvider.withEagerSnapshotReads()` exists and `TheLazyAndEagerArmsAreComparedTest` drives both
arms. `CompositionSurfaceTest` then refused it: this repository requires every `withX` builder to be wired to a
deployment or declared, and this one is deliberately **not** reachable from a deployment. It is declared with its
one caller and with a discharge condition — delete it, do not key it, once the lazy path has run against a real
import — which is a test asking the same question that prompted the switch.

> And the thing that found the most: **the torture harness**. Four `JdbcTortureTest` scenarios went red while every
> digest agreed perfectly, because the oracle's value cross-check was `assertEquals(head, actor.project())` — which
> worked only because `InMemoryProject` happens to implement `equals`. That is not on the `Project` interface, is
> documented nowhere, and the other two implementations do not have it, so the assertion had been comparing
> identities for any other substrate all along. A lazy resolve exposed it; three more sites had the same latent
> dependency. This is the §4.3 gap — two implementations and no shared contract — showing up exactly where it was
> predicted to.

**§6's last open number was a sentence about the wrong place.** D-216 had measured a 746,447-byte blob's encode,
removed ~2.5 MB of buffer copies, shown the walk over an element's accessors to be free, and recorded the
remaining **~3.5 MB as "in the writes themselves" and unexplained** — after three refuted hypotheses, and
explicitly rather than guess a fourth time. Stopping was right. The sentence was wrong: the remainder was never
in the writes. `writeVersion` asked the snapshot for `state()`, and `Snapshot.state()` deep-copies the whole
project — so every encode built a second complete object graph in order to read it, **838 bytes an element, 5.2×
the blob, 91% of the encode's allocation**, and did it **twice per insert**, because `sizeOf` runs the same
writer into a counting sink to get the length before `encodeTo` writes the bytes. Not a rate cost only: a second
whole project resident while the blob is built, which on the library that started this work is another 743 MB,
twice, per snapshot insert — and which makes caveat 1 of §6 wrong in the same direction it was conservative
about everything else.

The fix is `stateOwned()`. It is sound because nothing below it mutates, and the copy exists to protect a caller
that will — which is why the resolve keeps it. `Snapshot.stateOwned()` now says the precondition is that the
caller **only reads**; "exclusive ownership" was one way to have that, and describing it that way is what kept
the encoder paying for a copy it had no use for. After: **131 bytes an element, 0.8× the blob**, with every
remaining byte accounted for — the map and list iterators `writeElement` opens, and the id list `elementIds()`
snapshots once.

> **Four hypotheses and one instrument.** The three D-216 refuted were all guesses about where allocation
> *might* be, and so was the framing it inherited from me. What found this was a JFR allocation histogram in a
> JVM with 2 KiB fixed TLABs — the trick D-216's attempt lacked, since the event fires once per TLAB and small
> TLABs turn 3.5 MB into some 1,700 samples instead of ten — and it named
> `InMemoryModelElement.deepCopy` in its first run, at 91%. The lesson is not that guessing is bad; it is that
> **a measurement with no attribution funds any number of guesses**, and D-216's own figures were an
> attribution problem described as a mystery. The driver is kept as `spikes/s01-encode-allocation`, because the
> next unexplained number will want it.

**Phase 1 priced its own choice in a sentence, and the sentence was wrong by a factor of ten.** It found element
spans with the real readers — every element decoded by the same code a decode uses, then dropped — so that there
would be one answer to "what are these bytes?" rather than two. Right about duplication. The cost was
acknowledged and never counted, and counted it is **535 bytes per element and 199 per operation, which is 1.02×
what a full decode of the same blob allocates.** The index pass cost marginally *more* garbage than the decode it
replaced. So phase 6 moved the peak and left the rate where it was, and that is why phase 8's two arms differed
by 2× when their residency differs by a factor of forty.

The fix keeps the property phase 1 wanted. Every leaf reader takes a `keep` arm: when it is false the reader
advances past the value instead of building it. There is still **one traversal** — one description of the field
order, the block counts and the framing — and only the leaves vary, so nothing can drift. A skipping *reader*
would have been a second traversal; a skipping *leaf* cannot be. The same arm goes through `readOperation`,
whose javadoc had said a real skip "would need a parallel implementation of the operation framing, which is the
one thing this format must not have two of" — a premise that was simply false. And the id's hash now comes out of
the blob rather than a decoded `String`, with an ASCII arm that is not an approximation: modified UTF-8 encodes
every character below 0x80 as itself, so the chars *are* the bytes and `31 * h + c` is the same arithmetic.
**After: 50 bytes per element, 0 per operation, 0.10× a decode** — indexing a snapshot behind 10,000 operations
costs the same as indexing one behind a single operation, to the byte.

**Measuring it found two things it was not looking for.** `indexSnapshot` has **no production caller** — the
resolve goes through the lazy read — so it was a test seam published as API, which is the
mechanism-with-no-caller shape this project sweeps for; it is package-private now, because the question "which
of these two paths does production take?" had to be answered before the measurement meant anything. And the
answer was the second finding: the resolve's own path still paid **211 bytes per operation**, because it returned
a whole `Version` and a `Version` needs its change package. It does not need *that* package — a resolve replays
the versions *after* the snapshot and fetches those itself — so `LazySnapshotReads` returns an
`Optional<Snapshot>`, which removes the cost and the trap together: there is no longer a `Version` with a
conspicuously absent change package to hand anybody.

**And phase 8's falsification found a defect that was not phase 8's.** The mutant that deletes V11's statement
from `MIGRATIONS` while leaving it in `TABLE_DDL` **stayed green** — all 42 tests, including the "expensive half"
guard that boots a node against a migrator-built schema. Because both schema guards compare *tables*, and neither
looks at a column. The comparison written to close that (build the schema both ways, compare
`INFORMATION_SCHEMA`) then named **four columns that were already missing**: `versions.branch`, `prev`,
`merged_from` and `history_chain` — D-207's own header columns, added to `TABLE_DDL` and never given a migration.
On the `vellum.db.migrate=verify` path that `versions` table has `data` and `seq` and nothing else, so
`insertVersion` names columns that are not there and **no commit succeeds at all**. Loud, immediate, and visible
only on the deployment shape the row exists for — which is why nothing saw it for as long as it has been there.
Fixed as V12, and the guard is what keeps it fixed. This is `VellumSchema`'s own javadoc one level down: it was
written because the migrator described eight fewer *tables* than the server writes to, and it had the same hole
for columns.

Falsification mutants this must survive, named now so they are not invented after the fact to fit: the index's length
field off by one; the copy-forward path used for an element that *is* in the overlay; `forEachElement` promoting;
`copy()` sharing the overlay instead of copying it; the count prefix computed from the base's count without the
creates; and the capability probe matching a project whose base has been superseded. For phase 7, the one that
matters is a snapshot at the end of a bulk load that does **not** reset the overlay, which would leave the next
snapshot paying the whole project while every other number looked right.

Phase 10's were run, and four of five are red: the copy returning to `writeVersion`; `stateOwned()` copying
too, so the two accessors stop differing; `state()` <em>not</em> copying, which removes the resolve's protection
and makes the counter-arm vacuous; and `InMemoryProject.copy()` going shallow, which is what the differential
rests on. **The survivor is the interesting one**: swapping `elementForReading` for `element` in `writeProject`
left the whole codec suite green. Not a gap in the usual sense — on a `BlobBackedProject` the generic branch is
unreachable for a base element, because `unchangedFromBase` is true for exactly the elements that would be
promoted, so they all take the copy-forward path, and the two accessors are indistinguishable on every
implementation that exists. Which is an argument for testing the **call** rather than the state: a project that
is not `ByteBackedProject` makes the capability probe miss, every element goes through the branch, and a double
that counts which accessor was reached says what no assertion about residency can. It is red now.

Phase 9's were run, and **two of eight survived, which is where the work was.** One was unkillable and is now
declared so: `skipFully`'s short-skip check cannot fail, because the body is always a `ByteArrayInputStream`
whose `skip` is exact and a truncated body has already been refused by the `FORMAT_2` trailer checksum — written
down in the method as an assertion about an invariant held elsewhere, rather than left looking tested. (The test
written to kill it found that ordering, and now pins it: a short body is refused before a single span is built.)
The other was a real gap: a mutant that skipped four bytes too many past an *escaped* value — anything the
format has no tag for, Java-serialized behind a length — stayed green, because no fixture had one. Two now do,
and with them a mutant that merely *deserializes* the escaped value in order to discard it also dies, on the
allocation figure, since the bytes are consumed either way and nothing else can tell those apart. The six that
were red first time: the string skip one byte short, a block walked only when it is being built, the hash
ignoring non-ASCII bytes instead of decoding them, the hash read one byte off, the walk fetching before it asks,
and the operations collected again.

Phase 8's were run, and all seven are red: the `wasNull` check dropped, so a pre-upgrade row reads as "no
snapshot"; the column not written on insert; the walk fetching before it asks (it decodes `[v8, v7, v6, v5]`
instead of `[v8, v7, v6]`); the blob's `hasSnapshot()` no longer overruling the column; the caching decorator's
override removed; V11's statement removed; and V12's removed. Two of those were red only after the sweep was
re-run against the right guard — the decorator's is enforced in `repository-server` and the migrations' by the
column comparison that did not exist until the first sweep showed it was needed. Worth saying plainly: **the
mutant that found the most was the one that passed.**

Phase 7's were run, that one among them, and all six are red: the bound clause removed from `snapshotDue` (4 of
the suite's 6 tests fail), a snapshot that does not reset the window (2), the counter moved *before* the decision
so that a crossing commit snapshots itself (4), `operationCount` not recursing into sub-operations (4),
`withEagerSnapshotReads` no longer gating the lazy read (2 of 2), and the embedder's launcher wiring the interval
without the bound (1 of its 4). Two tests survive every mutant by design — `the_interval_still_fires_on_its_own`
and `no_bound_is_the_default_and_behaves_as_it_always_did` are the counter-arms, and a mutant to the bound ought
not to move them.

[^register]: The insert-path findings cited here — the `BYTEA`/LOB regression, the exact-size buffer, the snapshot
interval, and the heap-dump budget of §1 — were investigated from the embedding project and are recorded in its
decision register rather than here, because they were found by running its import. The facts they rest on are all in
this repository's code and are cited by type and method above; the register entries are provenance, not authority.

## 10. Phase 7's end-to-end verification, as far as it goes

§8's row 7 was the one open "done when" in this record, and it was written as unclosable: it names the
embedder's 44,400-file import on the embedder's machine. That is still true of the *figure*. It was not true of
the *mechanism*, and separating the two is what this section records.

**What §6's columns actually differ by is one measurable.** The steady-state column has the overlay at
**0.84% of the project**; the right-hand column has it at **100%**, because "a snapshot whose replay window
contains a bulk import holds every element that import created, so the overlay *is* the project". §5.4's bound
exists to move an import from the second to the first. Which column an import lands in is therefore a question
about overlay size — and `BlobBackedProject.residentElements()` answers it exactly, as a count, with no heap
measurement and no GC noise to argue about.

`AnImportsPeakFollowsTheBoundedColumnTest` runs the import end to end — `share`, `commit`, `resolve` over a
real H2 store — at two scales on both arms, in one JVM. Measured:

| arm | commits | overlay | project | overlay |
|---|---:|---:|---:|---:|
| bounded (`bounded(10_000, 500)`) | 10 | 400 | 1,010 | 39.6% |
| bounded | 20 | 200 | 2,010 | **10.0%** |
| unbounded (`fixed(10_000)`) | 10 | 1,000 | 1,010 | 99.0% |
| unbounded | 20 | 2,000 | 2,010 | **99.5%** |

The unbounded arm's overlay is **exactly the number of elements the import created**, at both scales, and grows
by exactly what is added to the import. That is the right-hand column, reproduced rather than quoted. The
bounded arm's stays inside the window `TheOperationBoundTest` pins — the bound plus one commit — and does not
grow with the import.

**Two scales rather than one ratio, because the claim is an asymptote.** A single overlay percentage would be a
fact about the sizes the test picked. "The unbounded overlay grows with the import and the bounded one does not"
is the property, and two points in one run state it — which is also the only form `CLAUDE.md` permits, since it
forbids comparing absolutes across runs.

**The injection is the clearest thing here.** Removing the bound clause from `snapshotDue` — phase 7 undone —
makes the bounded arm read **2,000 of 2,010, 99.5%**: identical to the unbounded arm, in the right-hand column.
So the test distinguishes phase 7 from a comment saying it should help, which is what row 7 asked for in those
words. Two further injections: a window that never resets, and a `SnapshotPolicy` default that is no longer
unbounded — the second matters because it would quietly turn the counter-arm into a second bounded arm and make
the right-hand-column figures unobtainable.

### Two corrections the measurement forced

**"The overlay is the project" is off by the seeds.** The unbounded overlay is 2,000 of 2,010, not 2,010: the
ten elements shared before the import are in the base snapshot and so are never promoted. §6's prose rounds
this to 100% because at 500,000 elements the distinction vanishes; a test cannot round, and the first version
of this one asserted the project total and failed by exactly ten. The measurement is more specific than the
prose, not in conflict with it.

**The bounded overlay is bounded, not constant.** 400 at ten commits and 200 at twenty, because where the
import ends relative to the last snapshot decides the remainder. So the assertion is the window, not equality —
equality would have been a tighter claim than the mechanism makes, and would have failed the moment the import
length changed.

### What is still owed, and by whom

The overlay is a **count of elements**. Converting it to §6's megabytes needs the 1,476 bytes-per-element figure
from the embedder's heap dump, which is a property of that model on that machine. So this section says which
column an import lands in; it does not say what the peak was in bytes at the embedder's scale. Row 7 stays open
for that, and this test is cited beside it rather than in place of it.
