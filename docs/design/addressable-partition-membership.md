# Addressable partition membership in the snapshot index

**Status:** built, and with it step 1 of `partition-scoped-reads.md` — FORMAT_5 readable (`fbe1900`), the write
format (`984ad88`), an assignment computed and stored on the commit path (`9687685`), the declaration
fingerprint **enforced** rather than merely carried, and the copy-forward mode **guarded by a test** instead of
an argument — so both of the silent failure modes this note named are now guards. Partition membership is now addressable: stored per element, keyed by its partition's
root slot, readable without decoding the element — and reachable only under the declaration it was computed
with. Steps 2 to 4 of that note — a server read that answers one partition, a wire verb, EMF proxies — are
untouched. Step 1 of
[partition-scoped-reads.md](partition-scoped-reads.md), which that note said "is not designed". Written against
the tree at `03d08fb`, and **amended twice on building it** — three of its decisions were wrong, and §"What the
building changed" records them rather than quietly restating the design as though it had always said this.

Whether any of it should be built turns on a number that is not in this repository — see that note's decision
rule. This document answers *how*, so the answer is ready if the number says yes, and so that the cost of saying
yes is known rather than guessed.

## What the measurement changed about the question

That note posed the choice as "the index carries it" versus "a catalog beside the snapshot", and said choosing
wanted a measurement of the index's size. The measurement was taken and **does not discriminate**: a fifth
parallel `int[]` in `SnapshotIndex` and a slot-keyed catalog hold the same four bytes an element. Only an
id-keyed catalog costs materially more — 40 B/element against 4, by the ids and exactly the ids.

So the question is no longer size. It is: **must partition membership be readable without the index?** It must
not — every consumer of membership already holds the index, because membership is only useful next to the offsets
it is read through. That settles it for the index, and the rest of this document is that design.

## The shape

One array, appended to the four `SnapshotIndex` already holds:

```java
private final int[] partitionRoot;   // blob order, parallel to offsets/lengths
```

`partitionRoot[slot]` is the **slot of the partition's root element**, not a dense partition ordinal. That choice
buys two things and costs nothing: the array is self-describing (`idAt(partitionRoot[slot])` is the partition's
root id, so no side table is needed and none has to be migrated), and two elements are co-resident exactly when
their entries are equal, which is the only predicate a partition-scoped read needs.

```java
/** The slot whose id names the partition holding {@code id}, or {@link #ABSENT}. */
public int partitionRootOf(ModelElementId id);

/** The id naming the partition holding {@code id}, or empty when this snapshot records no partitions. */
public Optional<ModelElementId> partitionOf(ModelElementId id);
```

**The one wart, stated rather than hidden.** `ContainmentFragmentingStrategy` deliberately keeps a member whose
id the project does not hold — a dangling fragmenting reference does not silently shrink its partition — so a
partition's root is not guaranteed to be *stored*. When it is not, the entry is the smallest member slot instead,
and `partitionOf` names the partition by that element. The alternative, keying always on the smallest member
slot, removes the special case and loses the root's identity, which is what a client API wants to ask for. The
rule is therefore: the root's slot when the root is stored, the smallest member slot otherwise.

## What it costs, measured

`WhatCarryingAPartitionWouldCostTheIndexTest` prices it:

| | bytes/element | at 250,935 | at 503,497 |
|---|---|---|---|
| the index as it stands (four `int[]`) | 16.0 | 3.8 MB | 7.7 MB |
| **+ `partitionRoot`** | **+4.0** | **+1.0 MB** | **+1.9 MB** |

A quarter more index, and the index stays smaller than the blob it describes even with it.

**Why one array in the format, and a second one derived.** "Give me partition P's members" over a slot-keyed
array is a scan of `n` ints. This document argued that was enough, because the scan is three orders of magnitude
below the decode it saves — and that ratio was computed against a partition-scoped read loading a *large*
partition. **The consumer's measured skew closes the gap:** their largest partition is 0.029% of the project, so
a scoped read decodes about 57 elements where the scan walks 627,941 ints — 2.5 MB — and the scan becomes
comparable to the work it exists to avoid. On the shape this note originally assumed, one array was right; on
their real metamodel it is not.

The correction is not a second stored array. The partition-ordered view (`byPartition` + run starts) is
**derived in memory on first use**, so it costs the format nothing, needs no migration, and can be dropped
without a format decision — and `SnapshotIndex.partitionViewFootprint()` reports it separately from
`footprint()`, because a stored-size figure that moved depending on whether anyone had asked a partition
question yet would be the wrong kind of number.

## Where the assignment comes from

**The server must not parse a metamodel** (ADR 0004/0008), and partitioning needs to know which features hold
containment and which of them fragment. That looks like a blocker and is not, because half of it already
shipped: `PersistenceProvider.setContainment(projectId, containmentFeatures)` has the client publish its
containment feature names at share, comma-separated, stored opaquely — with that exact rationale in its javadoc.

The missing half was the symmetric declaration, and it is built (`9687685`):

```java
/** Which of the containment features FRAGMENT, comma-separated. Same syntax, same opacity, null clears. */
default void setFragmenting(String projectId, String fragmentingFeatures) { }
default Optional<String> fragmenting(String projectId) { return Optional.empty(); }
```

### How it reaches the encoder: ambient, and the scope is the guard

`sizeOf` and `encodeTo` are the two methods a store calls, `EncryptingVersionCodec` **decorates** both, and the
insert sizes a buffer from the first and refuses one that is not exactly full after the second. Threading an
assignment through would widen the interface every codec implements and every decorator forwards, to carry
something one format has and one caller can supply. So it arrives the way this codec already reaches its
progress counter — ambiently, through `CurrentPartitioning`, with **one scope around both calls**, because an
assignment visible to only one of them would store a blob the size computation never saw.

**And that scope is where the correctness rule lives.** `JdbcPersistenceProvider.insertVersion` — the single
commit-path write, reached from both `createProject` and `store` — computes the assignment and opens the scope.
A re-encode writes no partitioning *because it never enters one*, not because the encoder tests a flag. The
mistake that remains possible (opening a scope around a migration) is visible at a call site rather than buried
in a condition, and the two findings that put it there agree: phase 2's call-site analysis and the cost
measurement both single out the same two re-encode sites.

### The root version never carries one, and that is the share flow's shape

`RepositoryService.share` calls `engine.share(…)` — which creates the project and writes **v0** — and publishes
the declaration only afterwards, because publishing is an `UPDATE` against a project row that has to exist
first. So v0's snapshot is always written before any declaration exists, and carries no partitioning. Every
later snapshot carries one.

This is harmless — a partition-scoped read reads a head, not a root — and it is asserted in its own test rather
than left to be discovered, because "the commit path assigns partitions" otherwise reads as though the first
one would. **It must not be back-filled:** a declaration published after v0 is not what v0 would have been
partitioned under, and writing today's cut onto it with a fingerprint claiming currency is the stale-declaration
failure with extra steps.

With both, the server builds the strategy it already has without knowing what a metamodel is:

```java
new ContainmentFragmentingStrategy(
        ContainmentPolicy.of(split(provider.containment(projectId))),
        split(provider.fragmenting(projectId)))
```

Client side, the declaration comes from where the content-type does. `TesseraPartitioningStrategy` already
derives fragmenting features from Ecore annotations and `MetamodelBinding.containmentPolicy()` already derives
containment, so the publish is one more field on the share call, beside the content-type of ADR 0014.

## When it is computed, and the two ways it goes silently wrong

This section said: *computed at encode time, on the snapshot being written, by the encoder that is already
walking it.* **That is wrong, and building phase 2 is what showed it.** The sentence treats "encode time" as a
single moment. It is six call sites in `repository-server`, and two of them — `JdbcPersistenceProvider`'s eager
migration and its stale-blob rewrite — re-encode a **decoded historical version**. An encoder that computed an
assignment would compute it there too, under *today's* declaration, for a snapshot written under a different
one: the stale-declaration hazard below, arriving from the other direction, where the fingerprint would record
today's answer and make the blob look freshly correct.

So the assignment is **not** the encoder's to compute. It is supplied by a caller that knows it is storing a
*new* snapshot and can say what the partitions are — `BinaryVersionCodec.encodeFormat5` is that entry point, and
the default write deliberately carries the two fields saying *no declaration* rather than inventing an
assignment at six sites where only some could be right. Which caller, and where the declaration reaches it, is
the next phase's question; what this phase settled is that the answer is not "the encoder".

The partitioner's own half still holds, and is now measured rather than asserted.

### The second walk, priced

`WhatPartitioningAtEncodeTimeCostsTest`, over a 20,301-element catalogue in Sonoteca's shape (701 partitions,
~29 elements each), a 1.69 MB blob, encode at 26.2 ms:

| the second walk runs over | partition | × the encode | µs/element | resident after |
|---|---|---|---|---|
| **eager** `InMemoryProject` — the commit path | 10.7 ms | **0.41×** | 0.53 | n/a |
| **lazy** `BlobBackedProject` — a re-encode of a stored version | 55.9 ms | **2.13×** | 2.75 | **0** |

Two results, and they point the same way as phase 2's call-site finding.

**On the commit path the walk is cheap: 41% of an encode that is already happening.** That is the arm where an
assignment would be computed, and the cost is a third of the write it rides along with. Acceptable, and now a
figure rather than an assertion.

**On a re-encode it is 2.13× the encode** — computing an assignment there would roughly *triple* the cost of a
migration pass, at 5.2× the per-element cost of the eager arm, because every `elementForReading` decodes out of
the blob. **Not materialising a project is not the same as not decoding it**, which is the gap this document's
residency argument left open.

So the two findings agree: the re-encode call sites are the ones where an assignment would be *wrong* (phase 2 —
today's declaration over a historical snapshot) **and** the ones where it would be expensive. Computing on the
commit path only is not a compromise between the two; it is what both say.

**The residency claim is confirmed exactly: 0 elements promoted.** Partitioning a lazily-resolved project leaves
it lazy, which is what `ContainmentFragmentingStrategy` reading through `elementForReading` is for, and the test
asserts it rather than reporting it. It also asserts the two arms produce the *same* partitioning — without
that, an assignment would depend on which arm an encode happened to take.

Read the ratios and not the milliseconds: one machine, one shape, one blob's element sizes.

Two failure modes, both silent, both needing a guard rather than a comment:

**A stale declaration.** *(Enforced. See §"The stale declaration, enforced" — the mechanism is stronger than
what this paragraph specified.)* The published feature sets change when the metamodel evolves. A snapshot's
partitions are only meaningful under the declaration they were computed with, so the index must carry a
fingerprint of that declaration — a hash of the two comma-separated strings — and `partitionRootOf` must answer
`ABSENT` when the stored fingerprint differs from the project's current one. Trusting a stale assignment puts an
element in another partition's answer, which no later check would catch. **Fail to ABSENT, which falls back to
walking.**

**Copy-forward encode.** *(Guarded. See §"The copy-forward mode, closed by a test rather than an argument".)*
ADR 0017's copy-forward reuses an unchanged element's *bytes* without decoding them. `partitionRoot` lives in the
index, not the body, so it is not carried by that reuse — and an element whose bytes did not change can still
have moved partition, because a containment edge *elsewhere* moved it. So the array is recomputed for the whole
snapshot whenever the copy-forward path runs, or the fingerprint is cleared. The tempting optimisation — carry
entries forward for elements whose bytes were reused — is wrong for exactly the case partitioning exists for,
and is the one place a wrong answer would be both silent and plausible.

## Format

`BinaryVersionCodec` is at FORMAT_4 (FORMAT_3 added the state digest, FORMAT_4 the history chain), so this is
**FORMAT_5**: the FORMAT_4 body plus, under `hasSnapshot`, the declaration fingerprint and one `int` per element
in blob order. (This note said *varint*. A varint saves about a byte an element against a body that runs 372
bytes an element — a fraction of a percent of the blob, for a new primitive in a format whose every field is
explicit. Corrected rather than followed.) The established order from [version-format-migration.md](version-format-migration.md) applies
unchanged:

1. **Teach every reader FORMAT_5 first**, still writing FORMAT_4. No node can produce a blob another cannot read.
   — done, `fbe1900`.
2. **Then flip the default write.** Two commits, so the fleet is readable in between. — done, `984ad88`.

Both steps landed in that order, and the golden family moved as it has at every previous bump: FORMAT_4's lock
kept its decode half and lost its write assertion, and `version-format-5.b64` now locks what `encode` produces.
There are **two** FORMAT_5 goldens on purpose — that one, which is what a store will be full of and which locks
five bytes that say *nothing*, and `version-format-5-partitioned.b64`, which locks the layout the feature is
for. Writing the fields only when an assignment exists would have produced two incompatible FORMAT_5 layouts,
and nothing short of a byte-exact lock on the empty case would have noticed.

FORMAT_4 and earlier stay decodable indefinitely and read as `ABSENT` — a project shared before this keeps
working and is never rewritten before it can be read, which is the PROD-01 guarantee. A golden fixture per
format locks it, as the three existing ones do.

**Why in the body rather than beside the blob.** A separate row is a second thing to keep in step with the
snapshot it describes, across the copy-forward path and the two migration paths; a field in the blob cannot
drift from the blob. That is the same argument that put the state digest in FORMAT_3.

## What the building changed in this document

Phase 1 is `fbe1900`. Three things moved, and the first two are the corrections above rather than new material.

**The varint became an `int`**, for the arithmetic in the Format section: a saving of a fraction of a percent of
the blob does not buy a new primitive in this format.

**"One array is enough" was right about the wrong project.** The ratio it rested on was computed before the
consumer's skew was known, and their skew inverts it. The second structure now exists and is derived rather than
encoded, which is the shape that costs the format nothing — and that shape only became obvious once the reason
for wanting it was a scan rather than a seek.

**A defect this design would have shipped, found while building it.** `BinaryVersionCodec.shouldReencode` sniffed
`data[2] == FORMAT_4` — "not the format we write". With FORMAT_5 readable but not yet written, that calls a
FORMAT_5 blob *old*, and a read-triggered migration would have re-encoded it as FORMAT_4: **a partitioned blob
rewritten without its partitioning, counted as an upgrade forward.** Nothing would have complained. The blob
still decodes, and a missing array reads as `ABSENT`, which is exactly what a project that never had one reads
as. The test is now `>= FORMAT_4`.

It is worth naming why this document did not catch it. The design reasoned about what a reader must understand
and what a writer must emit, and said nothing about the third thing that touches a format byte — the migration
path that decides a blob is behind. Both of this codec's earlier bumps had the newest readable format and the
newest written format as the same number, so the distinction had never had to exist.

### And what phase 2 changed (`984ad88`)

**The write flip itself was the easy half**; what it taught is in §"Where the assignment comes from" above. The
design's "computed at encode time by the encoder that is already walking it" is not merely incomplete — it is
*wrong for two of the six call sites*, and in the direction that produces a plausible wrong answer rather than a
missing one.

The shape of the mistake is the same one that produced the `shouldReencode` defect a phase earlier, which is why
it is worth naming twice: **this document reasoned carefully about the bytes and barely at all about the code
around them.** The format's readers, its writers, its fields and its migration semantics are all argued for. Who
*calls* the encoder, how many of them there are, and which of them are re-encoding something historical — none
of that appears, and both defects live exactly there. A format design that stops at the format is incomplete in
a way that reads as complete.

**Four guards caught the flip**, across three modules: the codec's self-describing test, phase 1's own
assertion that nothing wrote FORMAT_5 yet, the store's two re-encode-on-read tests, and a launcher wiring test
whose message is about a *setting* failing to reach the store. The last of those is the interesting one — it was
written for a different purpose and caught this correctly without modification, needing only its literal
updated. For a change that alters the bytes of every blob the server will ever store, four is the right number.

## The stale declaration, enforced

The fingerprint was written from the day FORMAT_5 became readable, and for four ledger entries nothing compared
it to anything — the gap this note's §"two failure modes" described and left to a caller. It is closed now, and
**not in the way this note specified.**

The design said `partitionRootOf` must answer `ABSENT` when the stored fingerprint differs from the project's
current one. That is a condition inside an accessor, and it has the shape the write side already rejected: the
guard is a check someone has to remember to be correct about. The first implementation of it was worse still —
the accessors answered unconditionally and the fingerprint sat beside them with a javadoc *asking the caller to
compare*, which puts a correctness rule where a reader of the call site cannot see it.

So membership moved behind a door:

```java
Optional<Partitioning> partitioningUnder(String declarationFingerprint)
```

The comparison is the only way in, and the returned handle's **existence** is the proof the declaration agreed.
That is the same shape as `CurrentPartitioning`'s scope on the write side — the guard is *where* you can get the
answer, not a condition evaluated at each use — and it makes the hazard unreachable rather than merely checked.
`rootOf`, `of`, `membersOf` and `count` live on the handle; there is no ungated path to any of them.

**Done before the first reader, which is the point.** Every caller of these accessors was a test, so the hazard
had no production victim yet. A stale assignment is *internally consistent* — every id resolves, the partitions
are disjoint and covering, the blob is not corrupt — and the only thing wrong is that the cut it records is not
the cut the project declares today. A scoped read over it returns a confidently wrong subset, and a subset is
precisely what a scoped read is supposed to return, so nothing downstream could notice. The cheap moment to make
that unreachable is before anything depends on the loose version.

### Stale is not absent, and a reader can tell

Both reach a caller as an empty optional, and they are different conditions: *absent* means the project never
declared a cut, *stale* means its declaration moved and its stored snapshots still carry the old one — a project
owed a re-partition. `partitioningIsStaleUnder(fingerprint)` separates them, because a fallback that cannot is
how a feature turns itself off while continuing to return correct answers slowly.

### One spelling of the fingerprint, guarded

Enforcement by string equality creates a hazard of its own, and it is worse than the one it replaces: a reader
that normalised the two feature lists even slightly differently — another separator, unsorted, a kept blank —
would compute a fingerprint that never equals a stored one. **Every** snapshot would read as stale, every scoped
read would fall back, and nothing would fail.

`CurrentPartitioning.fingerprintOf` is therefore the only builder, used by the writer and by
`JdbcPersistenceProvider.declarationFingerprint` (which is what a reader asks for the project's current
declaration), and `TheDeclarationFingerprintHasOneSpellingTest` scans every main source for the fingerprint's
syntax and fails if a second file contains it. Order-insensitivity and blank-tolerance are asserted from the
reader's side too, since a false *mismatch* is the direction that costs the feature everything and reports
nothing.

## A stale walk, the third way an assignment goes out of date

The fingerprint named the declaration, and an assignment depends on two things: the declaration, and the walk that
turns it into partitions. On 2026-11-20 the walk changed. `ContainmentFragmentingStrategy` had read
`allReferences()` alone, so an element held through a feature map or a keyed map was contained by nothing, and every
book in an EMF library was a partition of its own. It now walks `ContainmentEdges`, as the integrity checks and the
delete cascade do, and those books are their library's.

An assignment written by the old walk was internally consistent and carried a fingerprint matching the current
declaration exactly, which is the hazard §"The stale declaration, enforced" describes, arriving from a direction
the fingerprint could not see. So the fingerprint now names the walk too: `CurrentPartitioning.WALK`, spelled
`;w=2`. Walk-1 fingerprints carry no walk and match nothing computed now, so they read as stale through the same
door as a moved declaration. A scoped read over one answers empty and the caller reads the whole project. Nothing
is rewritten, and each project's next snapshot stores a walk-2 assignment.

**Bump `WALK` whenever the walk changes which partition any element lands in.** Nothing enforces that, and nothing
can: a test can pin today's walk, not notice tomorrow's. `AStaleAssignmentIsRefusedTest` pins the consequence for
the walk-1 literal that is actually stored.

## The copy-forward mode, closed by a test rather than an argument

The second of the two silent failure modes above, and the one that outlasted the first. For four ledger entries
it was carried as reasoning: the assignment is computed over the whole snapshot by
`ContainmentFragmentingStrategy`, not per element, so byte-level reuse cannot reach it. That is true and it was
never a guard — nothing stopped a later optimisation from carrying entries forward for exactly the elements
whose bytes were reused, which is the change this note calls "wrong for exactly the case partitioning exists
for".

**The case, in one sentence: a track moved between releases.** The two releases' reference lists change; the
track's own bytes do not, because containment is recorded on the parent. So the track is precisely the element
copy-forward reuses verbatim *and* precisely the element whose partition root has moved.

`APartitionIsNotCarriedForwardWithReusedBytesTest` builds that: a FORMAT_5 base recording the track in
release-0, a `BlobBackedProject` over it, the move applied through the project's own mutation path, then a
re-encode. It asserts the outcome — the stored root is release-1, release-1's membership contains the track and
release-0's does not — and, before that, the two things that stop a green from being vacuous:

* the moved track **is** `unchangedFromBase`, while both releases are not, so the copy-forward branch applies to
  the element in question;
* the track's bytes come out of the new blob **byte-identical** to the base's, which observes the reuse rather
  than inferring it from the flag.

**Falsified by injecting the tempting optimisation** — re-encoding with the base's assignment instead of a fresh
one, which is what carrying entries forward would produce. It failed with `expected: <release-1> but was:
<release-0>`, so the assertion is sensitive to the defect and not merely true.

A second test covers the adjacent leak: a copy-forward encode that supplies **no** assignment must not inherit
the base blob's. The base carries one and the default write does not, and a partitioning nobody computed is
worse than none.

And `PartitionsAreAssignedAtCommitTest` has the production half — a real change package of two
`MultiReferenceOperation`s moving the track, with the stored blob read back under the project's own declaration.
What that one *cannot* say is whether the copy-forward branch fired on the commit path, since whether the engine
hands `insertVersion` a byte-backed snapshot is not observable from outside; the codec-level test is what pins
the interaction, and the commit-path test pins the outcome the production path owes either way.

With this, **both** failure modes this note named are guards rather than comments.

## What this does not do

It makes membership **addressable**, which is step 1 of four. It does not answer one partition: that is step 2's
server read, step 3's wire verb and step 4's EMF proxies, and until step 4 a client that asks for one partition
gets a model it cannot navigate out of.

And it does not make the case for itself. The cap measurement says a dominant partition of share `s` limits the
whole feature to `1/s²`, and on the shape the asking consumer *describes* that is 1.33×. This design is what to
build if their real number says build it.
