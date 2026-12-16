# Partition-scoped reads

**Status:** partly built — all four steps are built: addressable membership
([addressable-partition-membership.md](addressable-partition-membership.md), FORMAT_5), a server read that answers
one partition (`PartitionScopedReads`), a transport verb and client API (`RepositoryHttpClient.checkoutPartition`),
and proxies in the EMF mapper (`PartitionProxyResolver`, `PartitionedCheckout`), with the publish path besides. What
keeps it short of built is the consumer's decision, below, about the root partition's fragmenting lists. Checked
against the tree on 2026-12-16. It began as the ask, written down, plus the one step taken on 2026-10-25
(`ContainmentFragmentingStrategy` reading through `elementForReading`), the two measurements this note said step 1
needed, and the consumer's answers to the two numbers those measurements could not supply — their partition
skew, and their inter-partition fan-out.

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

## What was not, on 2026-10-25

Every item below has since been built — membership by step 1, the read by step 2, the verb by step 3 and the
proxies by step 4 — and is kept as the state this note was written against.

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
   migration story for snapshots already stored. *(Built — see
   [addressable-partition-membership.md](addressable-partition-membership.md).)*
2. **A server read that answers one partition.** *(Built — see §"Step 2, as built".)*
   `PersistenceProvider` and `VersioningEngine` gain a
   read that returns a project holding one partition's members, built from (1) without the walk.
3. **A transport verb and a client API.** *(Built — see §"Step 3, as built".)*
   `checkout(projectId, partition)` through the wire codec,
   with the existing whole-project verbs unchanged — small projects must not pay for this.
4. **Proxies in the EMF mapper.** *(Built — see §"Step 4, as built".)* Inter-partition references become EMF
   proxies keyed by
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
`WhatAPartitionScopedReadWouldSaveTest` and `WhatCarryingAPartitionWouldCostTheIndexTest`. Neither justified
the feature by itself, and between them they changed what the first question is. The skew one then got the
consumer number it was explicitly waiting on — see **the consumer's measurement** below, which overturns the
worst row in its table.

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
| **Sonoteca, measured** (added below) | their declared cuts, 100,000 tracks | 627,941 | 21,829 | 0.029% | 0.0090% | **11,090** |

Two things follow, and they point opposite ways.

**On a real library, a useful cut is worth about 16×.** The Gutenberg corpus carries real author→book skew and
still lands at 5.7–6.5% loaded on its natural cuts. That is the case for the feature.

**On the shape Sonoteca describes, it is worth 1.33×.** One release holding 86% of the library means a
partition-scoped read loads three quarters of the project — a 25% saving, not an order of magnitude. This is
the note's own warning, with a number on it, and it was the single thing most likely to make the four steps
not worth building — until the shape was measured rather than described. **It does not hold: their largest
partition is 0.029% and the effective count is 11,090.** The row stays because the rule it demonstrates is
sound and because a description standing in for a measurement is worth keeping visible; it is not a finding
about their library, and the section below is.

The `writers` row is the opposite failure and worth keeping in view: a cut so fine that nearly every element
is its own partition. It saves everything and would make the inter-partition proxies of step 4 the whole cost
of navigating the model.

**What this could not say, and the answer that arrived.** It is not Sonoteca's library — their metamodel is
not in this repository (the limit ADR 0018 §10 records), so their `1.33` row is *the shape they described*
with sizes this test chose. The one number that settles it was theirs: **their largest partition as a
fraction of their project.** They have now measured it, and the next section records what came back.

### The consumer's measurement: there is no dominant partition, and there cannot be one

Reported by Sonoteca on 2026-10-25, measured over their own synthetic library through their own declared
cuts, at four sizes. Their figures, not this repository's:

| tracks | elements | partitions | largest | share | E[loaded] | effective |
|---:|---:|---:|---:|---:|---:|---:|
| 1,000 | 6,319 | 234 | 133 | 2.1% | 0.82% | 121.7 |
| 5,000 | 31,590 | 1,108 | 161 | 0.51% | 0.18% | 565.8 |
| 25,000 | 157,064 | 5,479 | 163 | 0.10% | 0.036% | 2,793.5 |
| 100,000 | 627,941 | 21,829 | 181 | **0.029%** | **0.0090%** | **11,090** |

**The `1.33` row was wrong about their metamodel by three orders of magnitude**, and the reason is structural
rather than a matter of sizes: their cuts are per artist, per release and per unclaimed content, so the
largest partition is the largest *release* or the largest *artist* — a boxed set, a composer with many works
— and **neither grows with the collection**. It went 133 → 181 elements while the project grew 100×. The
"one dominant release holding 86%" shape this test constructed cannot occur there at any library size.

So on the number that settles it, **the answer is build it**: 11,090 effective partitions at 100,000 tracks
against the 15–18 the Gutenberg corpus measures, and a scoped read loading ~57 elements where their checkout
loads 627,941 — which is the 25 seconds this note's previous section quotes. They also report that the
partitions cover the project exactly (Σ members equals the element count at every size), so those are shares
of the whole.

**The rule did its job in the direction nobody expects a rule to.** It was written to stop the feature being
justified by a partition count, and the thing it actually caught was a *description* standing in for a
measurement — this note's own worst row, constructed here from their prose and then nearly used as a reason
not to build. Two predictions were falsified by one cheap measurement: this table's 86%-in-one-release shape,
and (they report) their own guess that an unfragmented root partition would hold roughly one element per
track.

**What their number does not settle.** It is their synthetic generator, which they put at 6.3 objects a track
against the 11.5 their real library reports, so density is understated by 1.8× and where the extra lands is
unmeasured; for skew to bind after that, eight in ten elements would have to fall in one partition. And it
moves the question rather than closing it: at 28.7 elements a partition this metamodel sits nearer the
`writers` row above than the near-uniform one, so **step 4's inter-partition proxies are the cost that
decides**, not the size of any one partition.

### The fan-out, which is step 4's number: a handful everywhere, and one hub

Reported by the same consumer, measured the same way — every partition's members' references, counted by the
distinct partitions they land in. Their figures:

| tracks | partitions | crossing refs | mean | median | p95 | max |
|---:|---:|---:|---:|---:|---:|---:|
| 1,000 | 234 | 5,412 | 3.67 | 3 | 11 | 20 |
| 5,000 | 1,108 | 27,020 | 4.53 | 3 | 13 | 22 |
| 25,000 | 5,479 | 134,552 | 4.77 | 3 | 14 | 22 |
| 100,000 | 21,829 | 537,800 | 4.82 | 3 | 14 | 22 |

**Flat: median 3 and max 22 across a 93× growth in partitions.** One of their releases reaches exactly three
partitions — its artist, its genre, its container. On the `Σ pi²` reading above that is the good case for step
4: following a reference costs a fetch or two, and a partition-scoped read of 57 elements stays a read of
tens.

**Those columns exclude one partition, and the exclusion is the finding.** Their model root's partition
points at **every other partition in the project** — 21,828 of 21,829 — and structurally must: the root's
containment features *are* the fragmenting edges, so every fragment root is a reference out of it. They report
its outbound edges are *exactly* those four lists with no remainder, so "one proxy per partition" is an exact
description of what step 4 would put there rather than a lower bound. Every release partition reaches the
root, so two hops from a release reach everything (seven partitions when the traversal is forbidden to pass
through the root).

**And the first hop turns out to be nearly free, which they corrected after counting the crossings by feature
rather than by partition.** Exactly one feature enters the root's partition from anywhere else: a file
binding's reference to its media root, one per file, 100,000 of them. That target is one of four containments
their own design leaves unfragmented on purpose, so it has no partition and sits in the root's. And what a
cold open loads *is* the root, which they had already established the hard way: their own retracted spike
once read a bounded working set off a counter that could not move, and the finding that replaced it is
mechanical — **bounded residency needs a root that does not enumerate its children**, because an href per
child in the parent's list is how EMF writes cross-document containment, so the root alone is O(the project).
Their later re-run puts a cold open of the largest store at 15.5 MB against a 349 MB model. So the two-hop
reachability is not the alarm it reads like: the only way to pay for it is to iterate one of the root's
fragmenting lists.

**That last point is this note's problem as much as theirs, and it belongs in step 4.** An href per child is
exactly what step 4's proxies would write into the root's resource, so a design that stops at "inter-partition
references become EMF proxies" inherits an O(project) root by construction — the one partition that cannot be
evicted, because everything hangs off it. Their measurement is the warning with a number attached, from a tree
that has already been down this path with EMF's own fragmentation.

**What that asks of step 4's design, concretely.** It is not an argument against proxies; it is a constraint
on the root's lists:

* **The root's own resource must not enumerate its children.** See above: this is the constraint their heap
  measurements arrived at independently, and it is stronger than laziness. A root holding one href per
  partition is O(project) resident whatever the proxies do.
* **Resolving one member must not resolve the list.** An `EList` of 21,829 proxies is harmless if `get(i)`
  fetches one partition and `size()` answers from the index; it is a whole-project load if the list
  materialises on first touch. EMF's resolving lists already behave the first way, so this is a requirement to
  *keep* rather than build — worth stating because the note's step 4 is one sentence and this is the sentence
  it needs.
* **Nine features, and three of them are one relationship.** Their crossing inventory at 100,000 tracks is
  nine references; the four largest are 100,000 each, and three of those four are a track's recording, a
  content's recording and the inverse between them. So the proxy traffic a partitioned read would generate is
  dominated by one modelled relationship, not by breadth — which is the shape under which a per-target
  partition cache is worth more than a cleverer proxy.
* **Iteration is the hazard, and it is the client's.** Nothing in a proxy design can stop a client iterating a
  fragmenting containment; the consumer reports 58 production call sites that name theirs (38 iterate the
  release list, 20 the file fan-out) and has them under a build rule. An earlier figure of theirs was cited
  here for the same point — one tree walk loading every partition — and they have since withdrawn it: it was
  measured with a resolving traversal flag their production code does not use, and with the flag it does use
  the walk loads no partitions at all. The fan-out table above is what replaced it, which is the better
  support anyway: it is this cut, measured, rather than a walk measured under someone else's flag.
* **So a partition-scoped read is worth building and will be easy to defeat.** Both halves belong in the same
  sentence, and neither is a reason to skip a step.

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

## Step 2, as built

`PartitionScopedReads.readPartition(projectId, version, member)` → `Optional<PartitionRead>`, with
`VersioningEngine.readPartition` probing for it. Three departures from the wording above, each because building
it answered a question the note had left open.

**It is a probe interface, not a method on `PersistenceProvider`.** This repository had already decided the
identical question: `LazySnapshotReads` is a separate interface and records why — a capability some providers and
some blobs cannot serve belongs behind a probe, because "a provider that returned a lazy version it could not
actually serve would hand back a project that answers absent for every element". A scoped read needs strictly
more than that one does: a declaration, a FORMAT_5 blob, and a partitioning that is still current. The same
reasoning, more sharply.

**It is addressed by any member, not by the root.** The first implementation took a root, and
`SnapshotIndex.Partitioning.rootOf` answers for *any* element — so asking for a track returned its release's
partition while `PartitionRead.root()` echoed back the track, a result that misdescribed itself. The fix is to
widen rather than refuse, because **step 4 needs exactly this**: it resolves an inter-partition reference "by
fetching the partition that holds the target", and a proxy holds a target id without knowing whether it is a
root. Requiring one would make step 4 look it up first, from an index it does not have. The read reports the
real root.

**It never falls back.** Empty is returned for all five reasons a scoped read cannot be served — no declaration,
no snapshot, a pre-FORMAT_5 blob, a stale partitioning, an unknown element — and the caller reads the whole
project instead. Falling back inside the read would make the feature *unobservable*: every call would succeed
and nothing would say whether it had been scoped, which is how a performance feature comes to be believed
without ever having worked. The fallback belongs in step 3's wire verb, where it can also be counted.

### `PartitionRead` is deliberately not a `Project`

A partition's members are a **fragment**. The failure that makes this a type rather than a comment: a fragment
used as a commit base states that every element outside the partition was deleted — a clean commit, a valid
blob, and a silently destroyed project, the most expensive failure available anywhere in this design. So the
members only leave through `members()`, and no signature in this repository takes a `PartitionRead` where a
project is expected. A test pins that `PartitionRead` must never become one.

### What is measured, and a vacuous assertion caught on the way

The content assertions are the easy half; a read that resolved the project and filtered it would satisfy every
one. The half that matters is that the read decodes the partition and not the project, asserted through the
blob-backed base's `residentElements()` staying at **0**.

**That assertion was vacuous when first written, and an injection caught it.** It took its own
`lazySnapshotAt` and inspected that project's residency after calling the read through the engine — but the read
builds its own lazy project, so the instance under observation was never the instance touched. It passed, and it
went on passing when `elementForReading` was swapped for `element` (which promotes every member into the
overlay) — the exact mistake it existed to catch. Moved to the seam, where `PartitionReads.of` takes a snapshot
the test holds, it fails that injection with `expected: <0> but was: <26>`.

No timings are asserted. The container's measured noise floor is ~7% and monotone, which is larger than any
saving a fixture of this size could demonstrate; the element counts are exact and `PartitionRead` reports the
snapshot's size beside the partition's, so the ratio is available from the read itself.

## Step 3, as built

`GET /projects/{id}/checkout-partition?branch=…&member=…` → `RepositoryService.checkoutPartition` →
`VersioningEngine.readPartition`, with `RepositoryHttpClient.checkoutPartition` returning
`Optional<PartitionCheckout>`. The existing `checkout`, `checkoutVersion` and both streaming variants are
untouched, and a test asserts the unscoped verb still returns every element **on the same fixture** as the scoped
one — a new route that narrowed the old one would pass every test of itself.

**Gated on READ, the same permission as `checkout`**, because this returns a subset of what `checkout` returns.
Anything weaker would be a hole in that gate reachable by asking for every partition in turn.

### The negative is a 200, not a 404

"This project cannot serve a scoped read" is a normal answer. Every tempting status says something false: a
**404** claims absence and is indistinguishable from a mistyped project id, a **409**/**412** claims a conflict
the caller could fix when the correct next action is simply a different call. So the route answers `200` with
`scoped: false` and the client switches on the flag — which also makes the fallback *countable* rather than
inferred from a status it would share with real failures. `snapshotElementCount` rides along beside the members,
so the response reports the size of what it did not send.

### The fallback is counted, which is what step 2 deferred here

`RepositoryHttpClient.scopedCheckoutFallbacks()`. Step 2 refused to fall back on the grounds that a silent
fallback makes the feature unobservable; this is where that debt is paid. The fallback itself is the caller's and
is deliberately two calls rather than one convenience method, so the code says which of the two answers it got.

### The limitation step 3 discovered: most heads cannot be scoped

**`VersioningEngine`'s default snapshot interval is 5, and a partition-scoped read is index-based — only
snapshots carry an index. So four branch heads in five answer the negative.**

This was found by step 3's HTTP test failing: it committed once against a service built the ordinary way and got
`scoped: false`. It is a property of the feature as built, not of the fixture, and it is now pinned by a test
that walks v1–v4 answering empty and v5 answering present. It also retroactively justifies step 2's refusal to
fall back silently: a deployment at the default interval would otherwise be indistinguishable from one where
partitioning works.

Closing it is not a transport problem. Answering a *delta* head would mean applying the operations since the last
snapshot to a scoped base, which needs to know which deltas touch the partition — a design question in its own
right, and not one this note has asked yet.

### Hessian: recorded as debt, not as not-applicable

`checkout` **is** served over the Hessian port, so a partition variant missing there is an asymmetry rather than
a boundary. It is in `HessianSurfaceParityTest`'s `KNOWN_GAPS` with the real reason: `checkout` reaches that port
through the snapshot-stream servlet rather than as an RPC method, so a partition variant is an extension to
`SnapshotStreamProtocol`'s wire format — its own piece of work with its own compatibility question (an old client
meeting a new header). Calling it not-applicable would have been a rationalisation, which is precisely what that
map's docstring warns against.

### A structural correction step 3 forced

`PartitionRead` and `PartitionCheckout` live in `repository-core`'s `api` package, beside `CheckoutResult`. Step 2
put `PartitionRead` in `repository-server`'s `partition` package because that was where its only consumer was —
and `repository-client` depends on core alone, so a client API was impossible until it moved. They are API value
types over core types; `PartitionReads` and `PartitionScopedReads`, which touch `SnapshotIndex`, stayed where they
were.

## Step 4, as built

`PartitionProxies` makes the proxy, `EmfModelMapper.toResourceWithProxies` installs them, and
`PartitionProxyResolver` resolves one by fetching the partition holding its target.

### The gap was worse than this note said

The note describes it as "a client that asks for one partition gets a model it cannot navigate out of". The
mapper was harsher. `toResource` wired references with `if (target == null) continue`, so an edge whose target
the project did not hold was **silently dropped** — a fragment arrived *looking complete*, with its outbound
edges simply absent. That is strictly harder to notice than a model that admits it has edges it cannot follow,
and it is the condition the first new test would have caught.

### Navigation needs no new API, which was found by a test failing

An ordinary `eGet` resolves the proxy. The second test asserted `eIsProxy()` after a plain `eGet` and got false,
because EMF resolves on access by default — so a caller follows an inter-partition reference with the same call
it would have made anyway, knowing nothing about partitioning. `eGet(feature, false)` is how a test observes the
unresolved state, and the transparency is now pinned by its own test rather than discovered twice.

### Opt-in, so the whole-project path is untouched

`toResourceWithProxies` is a separate entry point, not a flag on `toResource`. The two callers want opposite
things from the same situation: in a full checkout an absent target is an anomaly the validator refuses; in a
fragment it is the point. Step 3's rule — the existing verbs must not change — applies to the mapper too, and a
test asserts the old entry point still drops.

### One fetch per partition, through EMF's URI map

A proxy URI is `vellum-partition:/<project>/<version>/<element>#<element>`. The element is in the **path** and
not only the fragment because `EcoreUtil.resolve` strips the fragment before asking the resource set for a
resource — so a resource cannot see which element was wanted, and a scoped fetch needs one. (Any member
addresses the partition, which is what step 2's widening exists for; this is the caller it was widened for.)

The cost is that two proxies into one partition by different targets name different resources. After the first
fetch the resolver installs a **URI map entry for every member** of the partition it just loaded, pointing each
member's resource URI at the resource already holding it — EMF consults the URI map in `getResource`, so later
proxies into that neighbour land in the same resource. Three edges into one partition cost one fetch and yield
one `EObject` per element, asserted by a counting fetcher rather than assumed.

**The version is in the URI** and never taken from the branch head at resolution time. A resolve is a second
server call, later; resolving against "now" would mix a fragment from version N with a neighbour from the
present — a torn read no later check could spot.

### The limitation that cannot be designed away

A proxy must be an instance the reference will accept, and an **abstract or interface reference type cannot be
instantiated**. Guessing a concrete subtype would put a type on the wire that resolution later replaces:
harmless once resolved, and a lie before, to anyone inspecting `eClass()`. So those edges still drop — but
`FragmentResult.unproxyable()` counts them and `complete()` says whether any were lost. Reporting one
unproxyable edge is not the same as dropping it without a word, which is the whole distance step 4 travels.

### What step 4 does not do

**It does not make a fragment writable.** A model assembled this way must not be a commit base, for the reason
`PartitionCheckout`'s contract gives, and nothing here changes that.

**It is not wired into a client.** `PartitionProxyResolver.Fetcher` is the seam, and a real caller would back it
with `RepositoryHttpClient.checkoutPartition`. The browser client's recorded gap named step 4 as its blocker;
step 4 existing does not by itself close that entry, which still needs the call wired on that side.

## The browser client, and a blocker that was misdiagnosed

`RepositoryEndpoint.checkoutPartition(projectId, {branch|version}, member)` — the route, from the browser,
returning `PartitionCheckoutResult` with `scoped: false` as a normal answer. The route-parity guard's recorded
gap for this client is **closed and its entry removed**.

**Its stated reason was wrong, and worth correcting rather than quietly dropping.** The entry read: *"neither
client has the fault-in layer that resolves them (step 4 of partition-scoped-reads.md, which does not exist on
either side) … so this waits on step 4."* Step 4 landed and that did not unblock this client, because **step 4
is the EMF proxy layer and this client has no EMF**. Its project is an opaque `WireCodec` value the transpiled
engine opens a workspace from, so nothing in TypeScript sees an element lookup to intercept.

### What the browser can and cannot do, now that the route is wired

**It can read one partition** without the server materialising the project — the whole saving, reported by
`snapshotElementCount` beside the fragment's own size.

**It can fetch the partition holding an id it could not resolve**, by calling the same method again with that id
and the same `version`. The fetch *is* the resolution. A test pins this, including that the second call carries
the version rather than the branch, because a moved head would mix two versions into one model.

**It cannot resolve a reference automatically.** There is no proxy to trigger a fetch, and the equivalent
fault-in belongs **inside the transpiled engine** rather than in hand-written TypeScript: the engine is generated
from `repository-core`/`repository-client` and is held to the Java implementation by five parity harnesses, so a
TS-only layer would sit outside the thing that keeps the two honest. That is the real blocker, it is not step 4,
and it is a larger piece of work than this note has scoped.

### The lesson about recorded blockers

A debt entry naming its blocker is better than one offering an excuse — that was the point of writing it that
way. But a *named* blocker can be the wrong one, and then satisfying it looks like progress and is not: step 4
closed, the entry still applied, and only wiring the client showed why. **A blocker is a claim about causation
and deserves the same scepticism as a measurement.**

## What this note does not claim

**Steps 2, 3 and 4 are built — see the "as built" sections above — and this paragraph said "No step above has
been built" for all three of them.** It was written before any of them existed and never re-read, which is
worth recording here rather than quietly deleting: a status line that contradicts its own document is how a
question goes unasked, and one did. Nothing on a running server could publish the fragmenting half of a
declaration, so `declarationFingerprint` was always empty, so **no production server could serve a scoped read
or even stamp a partitioning** — the feature was dormant end to end, reachable only from a test that called
`setFragmenting` past the service. Four steps were built and nine ledger entries went by without that being
noticed, while this section said the steps did not exist.

## The publish path, as built

`POST /projects/{id}/declaration` publishes both halves and `GET` reads them back, on both clients and over
Hessian (`MetamodelEndpoint.declarationOf` / `setDeclaration`). ADMINISTER, like the metamodel upload the
declaration is derived from, because it decides how every later snapshot is cut.

**One call rather than two, and one read rather than two, in both stores.** A declaration is one fact and the
two halves were separately writable and separately readable, so a publish racing a read produced
`fingerprintOf(newContainment, oldFragmenting)` — a pair never published. On the read side that is a transient
decline; on the **write** side it is permanent, because `assignmentFor` stamps a snapshot with a fingerprint of
whatever pair it read, and a snapshot stamped under a pair nobody published can never be matched by any reader.
So the tear is removed rather than tested: one `UPDATE` and one `SELECT` in the JDBC store, one lock across two
maps in the in-memory one, and a bounded race test that fails against the two-call shape.

**It does not re-partition history.** An assignment is computed where a snapshot is stored, so a declaration
governs commits made after it; a scoped read of an older version still declines. Retracting either half returns
the project to unscoped for later commits.

**What the dormancy cost, recorded because it is the lesson rather than the feature:** every test of steps 2–4
published through the provider, which is exactly why they passed while no server could. A test that reaches
around the gap it covers is how four steps shipped unreachable. The end-to-end test now goes through the
routes and asserts the dormancy as its first step, so a regression of the publish path fails rather than
silently returning the feature to answering `scoped: false` forever.

### The two deployment conditions a scoped read needs, found by the browser tier failing

`e2e/run-declaration.mjs` drives the whole arc from real Chromium against the real server dist. Building it
turned up two conditions that no document stated as deployment facts, each of which makes every positive
answer the negative:

**A JDBC store. The in-memory one cannot scope at all.** `PartitionScopedReads` is a probe so that a provider
which cannot serve a scoped read declines rather than guessing, and its own docstring says it: *"an in-memory
provider holding decoded versions can satisfy none of it."* The capability needs a FORMAT_5 blob carrying a
stored partitioning, and the in-memory store holds decoded versions. So **the standalone default server — the
one whose banner says "standalone, in-memory" — cannot serve a scoped read however it is declared.** The
tier's first run published a declaration successfully and still got `scoped: false`, which is the narrower
dormancy underneath the one the publish path fixed: reachable needs a database, not just a declaration.

**Snapshot interval 1 for a test, and an understanding of the default in production.** A scoped read is
index-based and only a snapshot has an index, so at the shipped default of 5 the branch head is a delta four
times in five. This is recorded above as a step-3 limitation; what the tier adds is that it bites a *live
server* exactly as it bites a unit fixture.

Neither is a defect and both are removed in the tier, because the tier is about the verb. They are written
here because a deployment that declares a cut and reads nothing back has no error to go on — the answer is a
normal `scoped: false`, and these are the first two things to check.

**The tier falsified its own positive checks twice before passing**, once for each condition: the publish
succeeded and the scoped read declined, first because the store could not scope and then because the head
carried no snapshot. Those three checks have therefore been watched failing for two distinct real reasons,
which is better evidence that they are not vacuous than any injection would have given.

Step 1 is still not designed, and that part is unchanged: the index-size measurement it was waiting on turned
out not to separate the candidates, so the choice is about migration and about readability-without-the-index.

**The feature is not settled, but it is no longer waiting on a number.** The decision rule was complete for
every value of the one owed figure, and the figure arrived: on the consumer's own measurement the skew cap is
not the binding constraint, and the shape that said "do not build it" was this test's construction from their
prose rather than their measurement — which is exactly the distinction the rule exists to stop anyone
collapsing.

What it now waits on is a decision about step 1's two designs (migration and readability-without-the-index,
not size) and about step 4 — where the consumer's second measurement narrows the question to one thing: the
root partition's fragmenting lists, which hold a proxy per partition in the project and must resolve one
member without resolving the list. Everything else fans out to a median of 3. Nothing above is built.

*(2026-12-16: both "Step 1 is still not designed" and "Nothing above is built" are stale. Step 1 was designed and
built in [addressable-partition-membership.md](addressable-partition-membership.md), and steps 2 to 4 are built, as
their sections say. They stay as written, as the paragraph two sections up did.)*

## Which stores can serve one, and the encryption posture that could not

A scoped read is index-based: it reads spans out of the bytes a snapshot was stored as. That makes "which
stores can serve one" a real question with three answers, and for most of this feature's life the third was
wrong by omission rather than by design.

| store | scopes? | why |
|---|---|---|
| `JdbcPersistenceProvider` | yes | it has the blob, and the codec can point spans into it |
| `InMemoryPersistenceProvider` | no, and declines cleanly | it holds decoded `Version` objects; there is no blob to index |
| `CachingPersistenceProvider` | yes, over a delegate that can | it implements the algorithm itself, from `declarationFingerprint` and `lazySnapshotAt` — it does **not** delegate `readPartition` |

The caching decorator is worth the extra line because it *claims* `PartitionScopedReads` unconditionally. Over
an in-memory delegate it is therefore asked and then declines — one layer deeper than the probe suggests,
because its `lazySnapshotAt` finds a delegate that is not `LazySnapshotReads`. The outcome a client sees is the
ordinary negative either way, which is why the mechanism went unexamined.

### Encryption at rest

**A node with `vellum.encryption-at-rest` could not serve a scoped read at all** — for any project, at any
snapshot interval. `JdbcPersistenceProvider.lazySnapshotAt` opened with
`!(codec instanceof BinaryVersionCodec) -> empty`, and `EncryptingVersionCodec` implements `VersionCodec`
rather than extending that class. Nothing stated this, in either direction, which is the whole of why it
survived: **the write path is scrupulously encryption-aware** — the section above on reaching the encoder is
about the assignment arriving through that same decorator's `sizeOf` and `encodeTo` — so from the only
documented side the feature looked supported, while an operator who turned encryption on got a silent, total
fallback to whole-project reads that the counter recorded and nothing explained.

It works now, and the shape of the fix is the point: **the capability is a question the codec answers**
(`VersionCodec.lazySnapshot`), not a class the store names. That is the probe idiom `PartitionScopedReads` and
`LazySnapshotReads` already use one layer up — a capability is declared by whoever has it. `BinaryVersionCodec`
walks the spans; `EncryptingVersionCodec` opens the cipher and delegates; a Java-serialized blob inherits the
empty default, correctly, because an object graph has no field order to point spans at.

**There is no new exposure, and that is an argument rather than a reassurance.** What a scoped read retains is
plaintext spans over a decrypted blob — and `EncryptingVersionCodec.decode` *is* the lazy read, so every
ordinary resolve on such a node has always decrypted into the same heap and retained **more** of it. This
reads less. A tenant who must keep bytes out of memory altogether does that with `CachingPersistenceProvider`'s
per-project opt-out, as [resolving-a-version.md](resolving-a-version.md) describes for the cache, and
`invalidateProject`'s part in a PROD-10 shred is untouched.

Two things this does **not** make work. Turning the flag on over a store that already holds plaintext is not a
migration path: the codec opens a cipher over bytes it did not seal and throws — and the *whole-project* read
on that node throws identically, so the scoped path is not being held to a different standard. And the
interface default means a decorator that forgets to override `lazySnapshot` silently answers "cannot" on every
encrypted node while every unencrypted test stays green; `EncryptingCodecDelegationTest` refuses that, with an
allow-list for the four defaults that reach the cipher by routing through `encode` or `decode`.
