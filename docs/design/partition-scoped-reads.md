# Partition-scoped reads

**Status:** the ask, written down, plus the one step taken. Audited against the tree on 2026-10-25;
the step is `ContainmentFragmentingStrategy` reading through `elementForReading`.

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

## What this note does not claim

No step above has been built. Step 1 is not designed — "the index carries it" and "a catalog beside
the snapshot" are two different changes with different migration costs, and choosing between them
wants a measurement of the index's size. Nothing here says a partition-scoped read would be fast
enough to matter: a project whose partitions are mostly one large one would save nothing, and
Sonoteca's own shape (one partition per release, plus a catalogue and a files partition) has not been
measured for skew.
