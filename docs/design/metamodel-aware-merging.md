# Design note — Giving the merge the metamodel, and merging off the live model

*For anyone deciding what to build next in conflict detection and merging, or reviewing why.*

**Status:** proposed 2026-12-10; **step 1 built** 2026-12-10 (see [§8, As built](#8-as-built)): the schema carries
containment, opposites and uniqueness, and commit validation enforces the structural rules. Steps 2 to 4 are not
built. It answers options 2 and 3 of the design review that followed the merge defects of 2026-12-08 to 2026-12-10.

The short version: of the fifteen merge defects found in those three days, every one that reached head did so because
the merge or the server could not see the metamodel, or because the merge ran on the user's live EMF model. Most of
what the merge needs already exists in this repository, in pieces, derived three separate ways and never handed to the
merge or to the server's commit check. This note proposes handing it over (option 2), and moving the merge off the live
model onto a neutral overlay whose result is then applied to the live model as a diff (option 3).

---

## 1. What went wrong, sorted by cause

Each row is a defect the design ledger records with its date. The causes are the three this note is about:

- **M** — the merge or the server needed a metamodel fact it did not have, and guessed or went without;
- **L** — the merge ran on the live EMF model, which writes both ends of a pair, cannot hold an edge to an absent
  element, and orders lists its own way, while head is the neutral model, which does none of those;
- **V** — the server accepted a head that was structurally broken, because it validates what operations name and not
  the state they leave.

| defect | M | L | V |
| --- | :-: | :-: | :-: |
| A kept reference to an element the other user deleted stranded every later commit | | ✓ | |
| Two moves that nest each other hung the workbench client; the merge could not tell containment on the neutral model | ✓ | ✓ | |
| Two users citing one item in a feature map failed the next live update | ✓ | ✓ | |
| An item cut and never pasted left dangling references at head | | | ✓ |
| An insert into the many end of a pair landed at the end of the list on a live replica | | ✓ | |
| Reordering one end of a many-to-many pair reordered the other end | | ✓ | |
| A set to the value already held reordered the opposite list | | ✓ | |
| A live merge dropped the second end of a recorded pair as a no-op, leaving half a pair at head | | ✓ | ✓ |
| A set and its reversal on a single-with-single pair raised a conflict over edits that changed nothing | ✓ | | |
| A resolved conflict on one end of a pair left half a pair at head, under either policy | ✓ | | ✓ |
| A rejected take left the base's partner in place for a later edit to overwrite | ✓ | | ✓ |
| A merged delete lost the commit-time scrub's edges in the live rewind, and head kept them | | ✓ | ✓ |
| The rewind's restore put a feature-map entry in the wrong place, and head kept entries naming deleted items | | ✓ | ✓ |
| The browser engine's soak held a reference member's value twice in one feature map | ✓ | | ✓ |
| The pair closure rejects edits that did not lose, about 1% of the edits it should keep (measured) | ✓ | | |

Two things follow. **Every V row would have been refused at commit by a server that knew the metamodel**, so a
schema-aware server alone would have kept head well formed through all of them, whatever the client did. And **no L row
can happen on the neutral model**, so a merge that never ran on the live model would have had none of them; the
workbench would instead have needed one correct way to apply a neutral result to a live model.

The fixes made this week are each local and each tested; this note does not propose undoing them. It proposes removing
the conditions that kept producing them.

## 2. What already exists

| fact about the metamodel | where it exists today | who reads it | what the merge does instead |
| --- | --- | --- | --- |
| which references are containment | `ContainmentPolicy`, derived per type (`Type.feature` pairs) from Ecore or Rubric, published with a project ([managing-metamodels.md](managing-metamodels.md) §9) | integrity constraints, partitioning, the delete closure | asks the live model whether a move would close a cycle; on the neutral model the answer is always no |
| which lists are unordered, which are keyed | `EmfModelMapper.conflictPolicy(EPackage…)` → `FeatureConflictPolicy` ([customizing-conflict-detection.md](customizing-conflict-detection.md)) | the conflict detector, when a client wires it | — |
| bounds, multiplicity, types, enum literals | `ConformanceSchema`, projected from `.ecore`, transpiled, fetched by clients, interpreted by `SchemaModelValidator` on server and browser alike (ADR 0019 slice 6) | commit-time conformance validation, **opt-in per project**, and the dry run | reads single-or-list off any operation on the feature (`Merger.writerOf`) |
| which references are opposites | `eOpposite` in the `.ecore`; on each recorded operation as `bidirectional` and `oppositeFeature` | `OppositeReservations`, **opt-in**, off by default | infers the ends of one edit from mutual naming (`Merger.closeRejectionOverPairs`) |
| which lists and feature-map members are unique | `isUnique` in the `.ecore`; on each recorded operation as a `unique` flag, set by the EMF recorder and by nobody in the browser unless the app does | the merge's set-union on multi-valued and feature-map adds | trusts the flag, so a browser app that omits it gets duplicates |

So the facts are all there, and three derivations of them already exist. What is missing is **one description that
carries all of them, travels to every client and to the server, and is handed to the merge and to commit validation.**
The server keeps metamodels as opaque `.ecore` bytes and does not depend on EMF (ADR 0001, ADR 0008 Option B), which is
why `ConformanceSchema` exists as data: it is the one of the three that already crosses that boundary.

## 3. Option 2 — the merge and the server get the metamodel

### 3.1 One structural description

Extend `ConformanceSchema.Feature` with what the merge and validation need, **per type**, since a feature name can be
containment on one class and a cross reference on another (the ADR 0018 collision):

| field | from Ecore | used by |
| --- | --- | --- |
| `containment` | `EReference.isContainment()` | containment policy, cycle and single-container checks, the merge's cycle refusal |
| `opposite` | `eOpposite.getName()` | opposite reservations, the pair closure, partner release, opposite-consistency validation |
| `unique` | `isUnique()` | set-union in the merge, uniqueness validation |
| `ordered` | `isOrdered()` | order-insensitive detection |
| `group` | `ExtendedMetaData.getGroup(f)` | feature-map member uniqueness and validation |
| `key` | the conflict-policy derivation | keyed detection |

The existing projector (`EcoreModelValidator`'s schema) fills them; `ConformanceSchemaCodec` carries them, as additive
fields an older reader ignores. `ContainmentPolicy` and `FeatureConflictPolicy` become *views* of the schema rather than
separate derivations, so the three cannot disagree. A project with no schema — a raw neutral or JSON-LD project — keeps
today's behaviour exactly: every reader falls back to what it does now.

### 3.2 The server refuses a broken head

`SchemaModelValidator` gains the structural rules the well-formedness check found violated: whole opposite pairs,
unique references and feature-map members, a single container, and single-valued references holding one value. It
already runs at commit for a project with a schema; these become part of what it checks, scoped to the elements the
package touches and the elements their edges name, so the cost follows the package and not the model.

A refused commit is a typed refusal with the violations, as conformance refusals are now, and the dry run answers the
same question before a commit is attempted. This is the part that protects every client at once, including old ones and
ones nobody has written yet: whatever a merge does wrong, head stays well formed.

What it does to a client: a client whose merge produces a broken package gets a refusal where it now gets a silent
success. Before this ships, the merge must not produce one in any case the torture, soak and property tests reach, or
the server will start refusing real users' syncs. The well-formedness check, now asserted on every committed version
in every randomized harness, is the evidence for that.

### 3.3 The merge reads the schema instead of guessing

| today | with the schema |
| --- | --- |
| single-or-list read off any operation on the feature | read from `Feature.many` |
| ends of one edit inferred from mutual naming, over-rejecting about 1% of the edits it should keep | the opposite pairs are known; the edit's ends still have to be grouped, see §6 |
| a cycle-closing move refused only on a live model | refused on any model, from `containment` |
| set-union only when the operation carries `unique` | from the schema, the operation's flag kept as a fallback for projects without one |
| opposite reservations off by default | on whenever the schema declares a single-valued opposite |
| canonization steps over other slots' sets because they commute on the neutral model | unchanged: that rule is about the neutral model, not the metamodel |

### 3.4 The browser stops depending on the app

`ApiChangeRecorder` stamps `bidirectional`, `oppositeFeature` and `unique` from the schema when it records, as the EMF
recorder does from `EReference`. The engine soak's generator had to be changed on 2026-12-10 to set `unique` by hand;
with the schema, an app could not get this wrong. The browser already fetches `ConformanceSchema` for validation, so
this is a new reader of data it has, not a new transport.

### 3.5 Risks

- **Metamodel evolution.** A merge across a metamodel change must use the schema at the incoming head, as the project
  settings already do. Which schema version a package was recorded under may need to travel with it.
- **Transpile size.** The schema and its readers are already in the transpile closure; the new fields are data.
- **Name-keyed policies.** Moving the readers to per-type answers changes behaviour where homonyms exist. The
  conservative collapse that `conflictPolicy` does now must stay available until every reader asks per type.

## 4. Option 3 — merge off the live model

### 4.1 What happens now

`SynchronizationController` calls `merger.merge(projectSpace.project(), …)` on the model thread. On the workbench that
project is the live EMF model. The merge rewinds the local batch on it, applies the incoming span, and re-applies what
it kept, re-recording each operation against what the live model then holds. Every L row in §1 is a place where the
live model answered differently from the neutral one, and the merge now carries the compensations: `Echoes`, the
rewind's missed-edge restore and its neutral shadow, and the live model's own guards for opposites, unique lists,
cycles and removed elements. Each is tested; together they are the most intricate code in the merge, and the defects
kept arriving one shape at a time.

### 4.2 The proposal: a neutral overlay, then a diff

1. **The merge runs on an overlay**, a copy-on-write neutral `Project` over the live model's neutral reading. An element
   is copied into the overlay the first time the merge writes it; everything else is read through. On the overlay
   every operation has neutral semantics, so nothing echoes, nothing is refused for an absent target, and the rewind is
   exact. The rewind shadow built on 2026-12-09 is this idea at its smallest.
2. **The result is validated** with the option 2 rules, over the overlay's touched elements, before anything reaches the
   live model. An invalid result is an aborted merge.
3. **The overlay is applied to the live model as a diff**, element by element, in an order a live model can hold:
   creations first, then each touched element's attributes, references, maps and feature maps set to the overlay's
   values, then deletions. The live model writes opposite ends itself as it goes; because the target was validated as
   having whole pairs, those writes agree with the target rather than fighting it.

**What it removes.** `Echoes`, the rewind's edge restore and shadow, and every merge-only guard in the live model. The
live/neutral difference is confined to one component, the diff applier, with one property to test: applied to a live
model, any well-formed target leaves the live model's neutral view equal to that target.

**What it adds.** Failure atomicity, which the merge does not have now: an aborted or invalid merge leaves the live
model and the pending work untouched, because nothing was written to it. That matters most to the offline user whose
pending work is weeks old.

### 4.3 Costs, from what has been measured

- **A full neutral copy** of a 628,146-element live model costs 0.99–1.22 s, 804–887 ms of it on the display thread
  (ledger, 2026-12-09, staging). That is why the overlay copies on write: its cost follows the elements a merge touches.
- **The delta journal** brought staging from that full copy to within noise of not staging at all, by doing exactly
  this — touching what changed. The overlay is the same economy applied to the merge.
- **Reads through to the live model** happen on the model thread, as the merge does now. The overlay does not move the
  merge off that thread; moving it would need the live model's state for the touched elements read up front, which the
  operations' footprints make possible and which is a later step.
- **The diff applier** costs in proportion to touched elements. Its list writes must preserve EObject identity — a
  reparent moves the object, a reorder moves within the list — so an open editor keeps its objects.

None of these were measured for this design. The first build step is a benchmark of overlay plus diff against today's
in-place merge on the large model, in one run, as `BaseSnapshotStagingBenchmarkTest` does for staging.

### 4.4 The browser

The browser engine already merges on a neutral model, so it has no L rows. It does merge in place, so the overlay would
give it failure atomicity too, at the cost of a copy on write it does not pay now.

## 5. How the two fit together, and in what order

They are independent and reinforce each other: option 2 makes a broken head impossible to commit, and option 3 makes a
whole class of ways to produce one impossible to write. The proposed order puts protection first:

1. **Validation at the server (§3.2), behind the existing per-project schema.** It protects every client at once and
   it is the smallest change. The randomized harnesses already assert the same rules on every version, so they say in
   advance whether any client would be refused.
2. **The overlay and the diff applier (§4.2), behind a switch**, the way live models were introduced
   (`vellum.structuredSpaces`): the workbench suite runs both paths, and the switch is removed when the overlay path
   has run green through a release.
3. **The schema's new fields and their derivation (§3.1)**, with `ContainmentPolicy` and `FeatureConflictPolicy`
   becoming views of it.
4. **The merge reads the schema (§3.3)**, and the browser recorder stamps flags from it (§3.4). Each guess it replaces
   is removed only once a falsification shows the schema-backed rule catching what the guess caught.

**What proves each step.** The well-formedness check on every committed version, already failing by default in every
randomized harness; replica equals head whenever a replica has nothing pending, which the referrer-index guard showed
by probe on 2026-12-09 and should now assert; and the parity tiers, which hold the browser and the server to one
result.

## 6. What this does not fix

- **Edit boundaries.** The merge sees operations, not the user's edits, so it still has to group the ends of one edit
  to reject them together. The schema says which features are paired; it does not say which operations were one
  gesture. The ~1% over-rejection stays until the recorder marks edit boundaries (option 4 of the review).
- **Domain rules.** A race limited to six entries is still a domain rule; the reserved settings model and
  `KeyedUniquenessConstraint` remain where those live.
- **Cycles from neutral merges.** Accepted at head on 2026-09-17. With the schema the merge could refuse them on every
  client; whether it should is a decision below, not a consequence of this note.

## 7. Decisions needed

1. **Should the server refuse a structurally broken head for projects that publish a schema?** It changes the contract
   for every client: a sync that succeeds today could be refused.
2. **Should a containment cycle become a refusal everywhere**, overturning the 2026-09-17 decision, once the merge can
   avoid composing one on every client?
3. **Should the merge move to an overlay**, accepting a new live-model writer (the diff applier) in exchange for
   removing the merge's live compensations and gaining failure atomicity?
4. **Does a package record the schema version it was recorded under**, so a merge across a metamodel change knows which
   rules applied to each side?

## 8. As built

### Step 1 — validation at the server (2026-12-10)

**What was built.** Four of §3.1's fields, the ones §3.2's rules read: `ConformanceSchema.Feature` gained
`containment`, `opposite` (the other end's name, for cross-reference pairs only), `unique` and `uniqueMembers` (the
members of a feature-map group that hold each value at most once). `ordered`, `group` and `key` were left for step 3,
which is the step that has a reader for them. The projector is `EcoreSchemas`, not `EcoreModelValidator` as §3.1 says;
it is the one the server and the browser already share. `ConformanceSchemaCodec` writes each field only when it is
known, so a schema projected before this change encodes byte-identically and reads back as *unknown*, never *false*.

`SchemaModelValidator` enforces, for a project whose schema carries the facts:

| rule | code |
| --- | --- |
| an element has at most one container | `multiple-containers` |
| a paired reference is named back by its target | `half-pair` |
| a unique list names each target once | `duplicate-reference` |
| a unique feature-map member holds each value once | `duplicate-feature-map-entry` |
| a feature-map entry, a map key and a map value name elements that exist | `dangling-reference` |

"A single-valued reference holds one value" needed nothing new: the existing upper-bound check already reports it.
Incrementally, the scope widened in three ways: a reference edit's old and new targets are re-checked (the stale end
of a broken pair sits on an element the package never touched); a delete re-checks whatever named the deleted element
through any of the four edge kinds, where it used to read plain references only; and the container scan runs only
for a package that edits containment.

**Decision 1 was answered by the existing posture, not by this step.** Validation runs under the server's
`ConformancePolicy`, whose default is `FLAG_EVERY_WRITER`: violations are recorded and nothing is refused. So for
every existing deployment these rules add findings, not refusals. A refusal happens only where an operator has chosen
`REJECT_EVERY_WRITER` for a project with an uploaded metamodel. Whether the default should move is still open.

**Evidence that an honest merge is never refused.** The randomized and scripted live-model harnesses now commit to a
server under `REJECT_EVERY_WRITER` with the harness's own metamodel uploaded (`GovernedServers`): the journal
property test, the referrer-index guard, the pair-closure measurement, the merge-order cases, the cut cases and the
structured-EMF convergence test. All 34 tests pass, every commit accepted.

**And that the server does refuse a broken merge.** Run against the same harnesses with a fix removed:

| injected | refused as | tests failing |
| --- | --- | --- |
| no partner release in the merge | `half-pair` | 3 |
| no missed-edge restore in the rewind | `dangling-reference` | 7 (6 refused at the commit) |

Each of the eight new validator checks was disabled in turn and each failed at least one test in
`StructuralConformanceRulesTest`. One stayed green on the first pass: widening the delete's referrer scope to maps
and feature maps, which no test exercised. A test now deletes an element named only through those, and the injection
fails it.

**The browser.** The validator is transpiled. Two conformance parity fixtures were added (a clean control and one
case per new violation); the transpiled validator agrees on all ten fixtures and thirty violations.

**Not covered.** The torture tests and the browser soaks still commit to ungoverned servers, so for them the
evidence is the well-formedness check, which asserts the same rules after the fact; containment cycles are not
refused (decision 2); the cost of the widened incremental scope on a large model is not measured; nothing ran on
Windows.
