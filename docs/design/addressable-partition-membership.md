# Addressable partition membership in the snapshot index

**Status:** phase 1 built (`fbe1900`); phase 2, the write flip, is not. Step 1 of
[partition-scoped-reads.md](partition-scoped-reads.md), which that note said "is not designed". Written against
the tree at `03d08fb`, and **amended on building it** — two of its decisions were wrong, and §"What the building
changed" records them rather than quietly restating the design as though it had always said this.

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

The missing half is the symmetric declaration:

```java
/** Which of the containment features FRAGMENT, comma-separated. Same syntax, same opacity, null clears. */
default void setFragmenting(String projectId, String fragmentingFeatures) { }
default Optional<String> fragmenting(String projectId) { return Optional.empty(); }
```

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

Computed at **encode time**, on the snapshot being written, by the encoder that is already walking it. The
partitioner now reads through `elementForReading`, so it does not materialise a lazy project (that is the step
`partition-scoped-reads.md` records as taken, and this is the caller it was waiting for).

Two failure modes, both silent, both needing a guard rather than a comment:

**A stale declaration.** The published feature sets change when the metamodel evolves. A snapshot's partitions
are only meaningful under the declaration they were computed with, so the index must carry a fingerprint of that
declaration — a hash of the two comma-separated strings — and `partitionRootOf` must answer `ABSENT` when the
stored fingerprint differs from the project's current one. Trusting a stale assignment puts an element in
another partition's answer, which no later check would catch. **Fail to ABSENT, which falls back to walking.**

**Copy-forward encode.** ADR 0017's copy-forward reuses an unchanged element's *bytes* without decoding them.
`partitionRoot` lives in the index, not the body, so it is not carried by that reuse — and an element whose bytes
did not change can still have moved partition, because a containment edge *elsewhere* moved it. So the array is
recomputed for the whole snapshot whenever the copy-forward path runs, or the fingerprint is cleared. The
tempting optimisation — carry entries forward for elements whose bytes were reused — is wrong for exactly the
case partitioning exists for, and is the one place a wrong answer would be both silent and plausible.

## Format

`BinaryVersionCodec` is at FORMAT_4 (FORMAT_3 added the state digest, FORMAT_4 the history chain), so this is
**FORMAT_5**: the FORMAT_4 body plus, under `hasSnapshot`, the declaration fingerprint and one `int` per element
in blob order. (This note said *varint*. A varint saves about a byte an element against a body that runs 372
bytes an element — a fraction of a percent of the blob, for a new primitive in a format whose every field is
explicit. Corrected rather than followed.) The established order from [version-format-migration.md](version-format-migration.md) applies
unchanged:

1. **Teach every reader FORMAT_5 first**, still writing FORMAT_4. No node can produce a blob another cannot read.
2. **Then flip the default write.** Two commits, so the fleet is readable in between.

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

## What this does not do

It makes membership **addressable**, which is step 1 of four. It does not answer one partition: that is step 2's
server read, step 3's wire verb and step 4's EMF proxies, and until step 4 a client that asks for one partition
gets a model it cannot navigate out of.

And it does not make the case for itself. The cap measurement says a dominant partition of share `s` limits the
whole feature to `1/s²`, and on the shape the asking consumer *describes* that is 1.33×. This design is what to
build if their real number says build it.
