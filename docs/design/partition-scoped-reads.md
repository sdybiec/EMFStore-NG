# Partition-scoped reads

**Status:** the ask, written down, plus the one step taken and the two measurements this note said step 1
needed. Audited against the tree on 2026-10-25; the step is `ContainmentFragmentingStrategy` reading through
`elementForReading`.

Spec [§14.4](../EMFStore-NG-Specification.md#144-large-model-handling-via-partitioning-tessera) says a
project is split into disjoint, containment-based partitions, that snapshots are stored
file-per-partition, and that "materializing or resolving a version loads only the touched partitions
— bounding checkout/resolve cost for large projects". This note records what of that is built, what
a consumer is blocked on, and in what order the rest has to arrive.

It exists because the gap is not visible from any one file. Everything §14.4 names is present as a
type, so a reader checking whether partitioning is implemented finds `PartitioningStrategy`,
`Partition`, `ContainmentFragmentingStrategy`, `TesseraPartitioningStrategy`, metamodel annotations
and tests for all of them — and none of it is reached by a read.

## What is built

- **Where the cuts fall.** `ContainmentFragmentingStrategy` splits a project into disjoint partitions
  given a `ContainmentPolicy` and a set of fragmenting features, and `TesseraPartitioningStrategy`
  derives both from Ecore annotations. Tested, including disjointness.
- **Per-element laziness.** A resolve from `JdbcPersistenceProvider` lands on a `BlobBackedProject`,
  which holds the snapshot's bytes and decodes an element's body when it is asked for. The index is
  read up front; the bodies are not.
- **A reader that does not promote** (this note's step). `partition(Project)` now reads every element
  through `Project.elementForReading`, so computing partitions over a lazily-resolved project leaves
  it lazy. It previously used the promoting accessor twice over, which materialised the whole project
  — `WhoLeavesALazyProjectLazyTest` had pinned that as a loaded gun with no proven caller, and
  partition-scoped reading is the caller it was waiting for.

## What is not

- **Nothing calls `partition(..)` in production.** Its only callers are tests. The strategy is
  configured, correct and inert.
- **A snapshot is one blob, not a file per partition.** `PersistenceProvider`'s javadoc mentions "a
  file-per-partition or database-backed provider" as a possibility; no provider stores partitions
  separately, and the snapshot index carries no partition for an element. So partition membership is
  not addressable: it can only be *computed*, by walking.
- **Computing it is O(project).** Even without promoting, `partition(..)` reads every id and every
  element's references. Cheaper than materialising, and still a whole-project walk — which is the
  wrong shape for answering "give me this one partition".
- **The wire has no verb for it.** `ServerConnection` offers `checkout(projectId)` and
  `checkoutVersion(projectId, version)`, both answering a whole project. There is no
  `checkout(projectId, partition)`.
- **`EmfModelMapper.toResource` materialises everything the project holds**, and §14.4's
  inter-partition EMF proxies do not exist. A partial project handed to it today would produce a
  resource with dangling references rather than proxies.

## The order the rest has to arrive in

Each step is useless without the one above it, which is why a consumer cannot be given a narrower
question by writing client code.

1. **Addressable membership.** The partition an element belongs to has to be known without decoding
   the element — the snapshot index carrying it, or a catalog stored beside the snapshot. This is the
   step that turns "compute by walking" into "look up", and it is a persistence change, so it needs a
   migration story for snapshots already stored.
2. **A server read that answers one partition.** `PersistenceProvider` and `VersioningEngine` gain a
   read that returns a project holding one partition's members, built from (1) without the walk.
3. **A transport verb and a client API.** `checkout(projectId, partition)` through the wire codec,
   with the existing whole-project verbs unchanged — small projects must not pay for this.
4. **Proxies in the EMF mapper.** Inter-partition references become EMF proxies keyed by
   `ModelElementId`, resolved by fetching the partition that holds the target. Until this lands, a
   client that asks for one partition gets a model it cannot navigate out of.

## Who is asking, and what they are blocked on

Sonoteca (the consumer that asked for the checkout progress seam) states two requirements that are
this feature from two angles: an id index built from partition catalogs rather than by materialising
the library, and opening an entity loading only its partitions. Both are recorded there as half-met —
the half that holds is that browsing reads a search projection and that lookups answer from an index;
the half that does not is that building the index materialises everything. Its own note on the subject
says the ask is upstream, and this is the document it points at.

The measurement that makes it concrete is theirs: **25 seconds of a 35-second launch inside one
checkout**, of which 53–72% of samples were in the decode and 26–45% in EMF materialisation, on a
project of 250,935 elements. Nothing in this repository has re-measured that, and the steps above are
not justified by anything measured here.

## The two measurements this note asked for

Both of the figures the last section called missing have now been taken, by
`WhatAPartitionScopedReadWouldSaveTest` and `WhatCarryingAPartitionWouldCostTheIndexTest`. Neither
justifies the feature; between them they change what the first question is.

### Skew: the saving is the spread, not the partition count

A partition-scoped read loads the partition holding the element asked for, so with shares `p1 … pn` the
expected fraction of the project loaded is **`Σ pi²`**, and `1 / Σ pi²` is the **effective number of
partitions** — the ceiling on the speed-up. `P` equal partitions give `1/P`; one partition holding nearly
everything gives nearly 1 however many tiny ones sit beside it. A count cannot tell those apart.

| corpus | cut | elements | partitions | largest | E[loaded] | effective |
|---|---|---|---|---|---|---|
| `gutenberg.library` (real) | fragment on `patrons` | 30,292 | 23,088 | 23.8% | 5.7% | **17.7** |
| `gutenberg.library` (real) | fragment on `borrowedBooks` | 30,292 | 22,566 | 25.5% | 6.5% | **15.4** |
| `gutenberg.library` (real) | fragment on `writers` | 30,292 | 29,770 | 1.7% | 0.03% | 3,025 |
| declared: near-uniform | 20 × 500, + the catalogue | 10,001 | 21 | 5.0% | 5.0% | 20.0 |
| declared: **the shape Sonoteca describes** | 1 dominant release + 9 + catalogue + files | 10,412 | 12 | 86.4% | **75.0%** | **1.33** |
| declared: one partition | nothing fragments | 5,000 | 1 | 100% | 100% | 1.00 |

Two things follow, and they point opposite ways.

**On a real library, a useful cut is worth about 16×.** The Gutenberg corpus carries real author→book skew and
still lands at 5.7–6.5% loaded on its natural cuts. That is the case for the feature.

**On the shape Sonoteca describes, it is worth 1.33×.** One release holding 86% of the library means a
partition-scoped read loads three quarters of the project — a 25% saving, not an order of magnitude. This is
the note's own warning, with a number on it, and it is the single thing most likely to make the four steps
not worth building.

The `writers` row is the opposite failure and worth keeping in view: a cut so fine that nearly every element
is its own partition. It saves everything and would make the inter-partition proxies of step 4 the whole cost
of navigating the model.

**What this cannot say.** It is not Sonoteca's library — their metamodel is not in this repository (the limit
ADR 0018 §10 records), so their row is *the shape they described* with sizes this test chose. The one number
that settles it is theirs: **their largest partition as a fraction of their project.** The table is the rule
for turning that number into a saving, and the rule is unforgiving — above about 50% in one partition there
is little left to win.

### Index size: it does not choose between step 1's two designs

`SnapshotIndex` is four parallel `int` arrays and no objects, so its footprint is exact.

| | bytes/element | at 250,935 | at 503,497 |
|---|---|---|---|
| the index as it stands | 16.0 | 3.8 MB | 7.7 MB |
| **+ a fifth `int[]` carrying the partition** | +4.0 | +1.0 MB | +1.9 MB |
| a **slot-keyed** catalog beside the snapshot | 4.0 | 1.0 MB | 1.9 MB |
| an **id-keyed** catalog beside the snapshot (36-byte ids) | 40.0 | 9.6 MB | 19.2 MB |

**The measurement this note asked for does not decide the question it was asked for.** A fifth array in the
index and a slot-keyed catalog hold the same four bytes an element; there is nothing to choose between them on
size. What separates them is that a catalog needs its own row and its own migration, and that a slot-keyed one
is meaningless without the index it parallels — so the real question is whether the partition must be readable
*without* the index, not what it costs.

Only the id-keyed form costs materially more: 10× the slot-keyed one, and 2.5× the whole current index, by the
ids and exactly the ids. That is the same finding `SnapshotIndex` reached when it dropped ids to get from
~56 MB to 8, and it is measured here at both a short id shape and a UUID one because the first run of the test
used `e0`-style ids, found 2.2×, and was describing its own fixture.

## What this note does not claim

No step above has been built. Step 1 is still not designed, but the reason has moved: the index-size
measurement it was waiting on turned out not to separate the candidates, so the choice is about migration and
about readability-without-the-index.

**The feature is not settled, and it is no longer waiting on this repository.** The decision rule above is
complete for every value of the one owed number; what it cannot do is supply that number, because their
metamodel, their library and their requirement records are all outside this tree. On the shape they *described*
the answer is "do not build it", and that shape is this test's construction and not their measurement — which is
exactly the distinction the rule exists to stop anyone collapsing.
