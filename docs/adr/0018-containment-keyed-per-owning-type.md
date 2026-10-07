# ADR 0018 — Keying containment and fragmentation per owning type, not per feature name

- **Status:** **Accepted — all four phases built**, with one staleness form deliberately not covered and
  named in §13. The collision audit, the owner's opt-out, the `(type, feature)` key and the published-policy
  audit exist (§10–§13). Nothing further is outstanding, and the recommendation in §6 is unchanged by the building. The record exists because the collapse it
  is about has already produced one wrong result in a downstream embedder, and because the fix everyone reaches
  for first — ask the metamodel owner to rename the feature — is the one this ADR argues against: it makes a
  library's internal key an authoring constraint on somebody else's domain model.
- **Date:** 2026-10-06
- **Deciders:** Vellum maintainers
- **Related:** [ADR 0001](0001-repository-module-split.md) (the `core` / `server` split that makes the server
  EMF-free, which is *why* the key is a string),
  [ADR 0008](0008-framework-neutral-model-mapper-seam.md) (the framework-neutral model core where
  `ContainmentPolicy` lives),
  [ADR 0009](0009-non-emf-mapper-targets-and-the-live-edit-crdt-boundary.md) (the JSON-LD target, whose ownership
  is per element and therefore cannot be expressed by any name-keyed policy),
  [ADR 0012](0012-emfjson-shape-and-rubric-json-metamodel.md) (Rubric, the third metamodel family, which has
  classes and so could qualify),
  [`docs/config-reference.md`](../config-reference.md)
  (`vellum.soft-conflicts.containment-features`, the operator-written form of the same set).

---

## 1. Context: a downstream metamodel had to rename a reference

Sonoteca, a music-library workstation embedding Vellum, gave `Recording` an inverse reference to the
`AudioContent` its performances are heard on, and named it `audioContents`. `ReleaseTrack.audioContents` already
existed and is **containment**. The new one was a plain cross-reference.

Its partitioning suite went red: every `AudioContent` was a member of two partitions — the `Release` partition
that really contains it, and the `Artist` partition reachable through `Artist` → `Recording`. 900 duplicated
elements, each shared between one over-claiming root and some other root.

The mechanism is documented and deliberate. `EcoreContainmentPolicy` says it in its own javadoc: the engine is
metamodel-agnostic and keys on feature **names**, while Ecore declares containment per `EReference` per
`EClass`; the collapse is in the **owning** direction, so *a name that is containment anywhere is containment
everywhere*. `ReleaseTrack.audioContents` made the name containment, and the cross-reference inherited it.

The fix applied downstream was to rename the inverse. That worked, and it is the wrong division of
responsibility: **Tessera's key leaked into a domain metamodel as a naming restriction**, discovered at 900
duplicate elements rather than stated anywhere, and the characterisation test now guarding it lives in the
embedder rather than here — so every other client has no such guard.

## 2. Why the key is a bare name, and why that is not an oversight

`ContainmentPolicy` is one method:

```java
boolean isContainment(String feature);
```

The server cannot do better on its own. It stores metamodels as **opaque `.ecore` bytes** so that only
`repository-clientkit-emf` and `repository-emf` depend on EMF at all; `docs/config-reference.md` states the
consequence for `vellum.soft-conflicts.containment-features` — the server "cannot read
`EReference.isContainment()` for itself". The vocabulary that crosses the client/server boundary is therefore
strings, and `EcoreContainmentPolicy.published` emits them comma-separated precisely so that a published policy
and an operator-written config line are interchangeable.

So the question this ADR asks is not "why doesn't the engine read Ecore". It is **what key can cross that
boundary**, given that the boundary stays.

The key is shared more widely than the partitioner. Consumers today: `ContainmentFragmentingStrategy`,
`SingleContainerConstraint`, `ContainmentAcyclicConstraint`, `ContainmentEdges`, `Merger`, `ConflictSurface`,
`ApiChangeRecorder`, `ControllerSyncGateway`, `JsonLdEditor`, `RubricEditor`, `RepositoryService`,
`PersistenceProvider`, `ServerLauncher`. Changing the method's arity is a change to all of them, which is the
main cost in every option below.

## 3. The structural finding: two fail-safe collapses that do not compose

The two collapses run in **opposite** directions, each individually fail-safe for its own consumer.

| Collapse | Direction | Safe for | Unsafe if inverted |
|---|---|---|---|
| `EcoreContainmentPolicy` / `RubricContainmentPolicy` | a name that is containment anywhere is containment everywhere | delete closure — over-owning keeps a child inside its parent | under-owning strands the child silently |
| `ContainmentFragmentingStrategy` ("fragmenting wins, here rather than in the caller") | a name that fragments anywhere fragments everywhere | disjointness — a fragment target is never also pulled into its parent | overlapping partitions |

§1 is the interaction, not a failure of either rule. Over-owning is safe for the delete closure and **unsafe for
disjointness**, and both consumers read the same name-keyed set. There is no collapse direction that is
fail-safe for every consumer of this policy.

That is the argument that the key itself has to carry more information. "Pick the better direction" is not
available; it has already been picked twice, correctly, in opposite directions.

## 4. The precision exists upstream and is discarded downstream

Worth stating plainly because it bounds the cost of §5's options: **the metamodels already express this per
reference.** The loss is in the adapter.

```java
// TesseraPartitioningStrategy.partition
if (policy.isFragmenting(reference)) {
    fragmenting.add(reference.getName());   // ← per-reference answer, flattened to a name
}
```

`EcoreContainmentPolicy.featuresOf` does the same with `reference.getName()`. A downstream `FragmentationPolicy`
— Sonoteca's reads an `EAnnotation` on the reference — answers per `EReference` and is then flattened one line
later. So no metamodel owner needs to declare anything new for a more precise key; the information is already
being asked for and thrown away.

The three metamodel families line up exactly with the three available levels of precision, which is the other
reason the arity is the right thing to discuss:

| Family | Ownership is declared | Can qualify by type? |
|---|---|---|
| Ecore | per `EReference` on an `EClass` | yes |
| Rubric ([ADR 0012](0012-emfjson-shape-and-rubric-json-metamodel.md)) | per `Feature` on a `Clazz` | yes |
| generic JSON-LD ([ADR 0009](0009-non-emf-mapper-targets-and-the-live-edit-crdt-boundary.md)) | per **element**, via reserved attributes | no — needs *more* than a type |

`ContainmentPolicy`'s arity is currently pinned at the least precise of the three, although two of the three can
do better and the third needs better still. `RubricContainmentPolicy`'s javadoc already records the same lossy
collapse in the same direction, independently — so this is a property of the seam, not of the Ecore binding.

## 5. Options considered

### A. Status quo — bare feature name, collapse toward owning

Keep it. The collapse is documented, deliberate and fail-safe for the delete closure.

Rejected as the whole answer: §3 shows it is not fail-safe for partitioning, and §1 shows the cost lands on a
downstream metamodel as a rename, discovered by accident. It remains the right **fallback** for an element whose
type is unknown (option C) and for an operator-written config line (§7).

### B. Qualify by the owning type — `isContainment(String type, String feature)`

The information is already at hand at both call sites: `ContainmentFragmentingStrategy` holds `element` in both
loops when it tests the feature, and `ModelElement.type()` exists, is written by `BinaryVersionCodec`, travels in
`WireCodec`, and is already read server-side by `SiblingUniquenessConstraint` and the type-based ACL in
`SecuredRepositoryService`. Nothing needs plumbing and no new dependency appears.

The client expands over concrete classes where EMF lives — both scans already use `getEAllReferences()`, so
inherited containment is already enumerated per subclass — and the server keeps doing exact match on a flat set.
That property is the one to protect: **the server stays dumb.**

Costs, honestly:

- **Set size.** Sonoteca goes from ~40 names to a few hundred `Type.feature` pairs. Trivial as a `Set<String>`,
  unusable as a hand-written config value — so the precise form comes from publishing only, and
  `EcoreContainmentPolicy.published`'s interchangeability with the operator-declared form is partly given up.
  That is a real loss and belongs in the docs, not in a surprise.
- **`type()` is the bare `eClass().getName()`.** Two packages that both declare `Track` still collide. Closing
  that means `nsURI#Class.feature`, which changes `type()`'s contract and therefore the wire format, the ACL and
  sibling uniqueness. Not worth it: the within-metamodel case is the one that occurs, and the cross-package case
  can be audited (option D).
- **Null type fails open.** `ModelElement.type()` "may be null in metamodel-agnostic tests". An exact
  `(type, feature)` match on a null type answers *not containment*, which is the **unsafe** direction. The
  fallback to the name-only collapse for a null type has to be written deliberately rather than arrived at.

### C. Record ownership on the edge, in the data

What generic JSON-LD already does: reserved attributes on the child naming its owner and the feature.
`ContainmentPolicy`'s javadoc names this as the case it cannot express — "two elements under the same feature
name can differ, and no declaration keyed on feature names can express that".

Most correct and most expensive. Every creation site must get it right, existing projects need migration, and
Ecore becomes a second source of truth unless it is demoted to advisory.

One variant that looks cheaper and is not: a containment flag on the **operation**. Operations describe edits;
the partitioner and the integrity sweep walk *stored state*. Unless the flag is persisted onto the element, it
answers a different question.

Right answer if ownership ever has to be per element rather than per type. Since one of the three families is
already there, a future unification of the three bindings picks this by default.

### D. Keep the name key; make the collapse loud instead of silent

`EcoreContainmentPolicy.of` and `RubricContainmentPolicy.of` each hold the whole metamodel and can see both
maps, so either can report the collision at derivation — in the library, where every client gets it, rather than
in one embedder's test.

It can be sharper than "any collision". Sonoteca's experience is that **five** names were already used for both
a containment and a cross-reference with a green suite, and the sixth broke it; the distinguishing shape is
whether the cross-reference's target is reachable inside a *different fragment root* rather than at the project
root. That is computable from the metamodel alone, with no data. Promoting it here turns an embedder's
unmeasured hypothesis into the library's stated rule.

Does not remove the rename. Makes it immediate, explained, and the library's statement rather than the
application's discovery.

### E. An explicit opt-out in the metamodel

The narrowest answer to the objection in §1: a declaration the derivation honours — `collapse="no"` on the
partitioning annotation, or a sibling annotation — producing an exception list beside the collapsed set. The
engine stays name-keyed and untouched.

The exception is itself name-keyed, so it is expressive only because the owner is asserting it; a wrong
exception fails open. But the metamodel owner is the right party to assert it, and the declaration then sits
next to the feature instead of in a downstream test.

### F. Opaque interned feature handles

The client assigns each `(EClass, EReference)` a stable id at share time and publishes the mapping; operations
and stored references carry the id. Collisions impossible by construction; the engine parses nothing.

Costs the wire format, the stored form, the operator-writable config, and the readability of audit logs and
every debugging session — and ids must be stable across metamodel evolution or the mapping must be versioned.
The right design for a greenfield engine. Recorded because it is what B approximates, and deferred unless the
wire format is being broken for another reason anyway.

## 6. Decision

1. **Now: D + E.** Report the dangerous collision at derivation, in both bindings, with the "points into another
   aggregate" refinement; and give the metamodel owner an explicit opt-out so the library never forces a rename.
   Both are local to the two bindings and neither touches the wire or the policy's arity.
2. **Next: B.** `isContainment(String type, String feature)`, expanded over concrete types client-side, bare
   names kept as the degraded operator fallback, and the null-type fallback to the name collapse written on
   purpose rather than inherited.
3. **C if** ownership ever needs to be per element — at which point it wins without argument, because one of the
   three families is already there.
4. **F only if** the wire format is being broken for an unrelated reason.
5. **A is retained** where B cannot answer: unknown type, and the operator-written config line.

The ordering is deliberate. Step 1 removes the authoring constraint this ADR objects to; step 2 removes the
ambiguity. Doing 2 first would fix the key and still leave the metamodel owner discovering it at 900 duplicates.

## 7. Consequences

- **Stored projects need no migration.** Partitions are derived, so a key change re-partitions rather than
  rewriting anything. But the integrity constraints' verdicts change, and a project that read clean may begin
  reporting violations — correctly. That wants a one-off audit, not a silent flip.
- **A stale published policy becomes a new failure mode.** Anything that moves derivation client-side means the
  server can be checking an older vocabulary than the metamodel in use.
  `APublishedContainmentPolicyIsWhatTheServerChecksTest` exists and would have to cover both the richer
  vocabulary and "the policy is older than the metamodel".
- **The operator-written config gets coarser, relatively.** `vellum.soft-conflicts.containment-features` stays a
  comma-separated name list and keeps collapsing; the docs must say so rather than implying parity with a
  published policy.
- **The guard belongs here regardless of which option lands.** An embedder's characterisation test makes one
  application responsible for a library invariant and leaves every other client unguarded. Moving it into the
  bindings is worth doing on its own and is step 1's deliverable.
- **Nothing above improves generic JSON-LD**, which option B cannot serve at all. That family needs option C,
  already has it, and will keep its own answer until the bindings are unified.

## 8. Implementation phases

1. **Collision audit in both bindings** (`EcoreContainmentPolicy`, `RubricContainmentPolicy`): report a name used
   for both containment and a cross-reference, refined to the dangerous shape of §5-D, with the embedder's five
   tolerated cases as the test corpus.
2. **The opt-out** (§5-E) and its documentation, so a metamodel owner has a declaration to reach for the moment
   phase 1 tells them anything.
3. **Arity change to `(type, feature)`** across the consumers listed in §2, client-side expansion over concrete
   types, null-type fallback written explicitly, `published` emitting the pair form.
4. **Docs and the published-policy staleness check** (§7), including the config-reference note that the operator
   form is the coarse one.

Phases 1 and 2 are independent of 3 and are worth shipping alone; 3 is not worth starting before 1, because
phase 1 is what tells a metamodel owner they are affected at all.

## 9. References

- `ContainmentPolicy` — the one-argument seam this ADR is about, and its own note on the JSON-LD case it cannot
  express.
- `EcoreContainmentPolicy`, `RubricContainmentPolicy` — the two name-keyed derivations and their identical
  collapse notes.
- `TesseraPartitioningStrategy`, `ContainmentFragmentingStrategy` — where fragmentation is flattened to a name,
  and where "fragmenting wins" is made structural.
- `ModelElement.type()`, `BinaryVersionCodec`, `WireCodec`, `SiblingUniquenessConstraint`,
  `SecuredRepositoryService` — the element type that already crosses the boundary and is already consumed
  server-side.
- [`docs/config-reference.md`](../config-reference.md) — `vellum.soft-conflicts.containment-features`, and why the
  server cannot derive containment itself.

## 10. What building phase 1 changed in this document

Phase 1 is `ContainmentCollapse` in `repository-core` beside the seam it audits, plus
`EcoreContainmentPolicy.collapse` and `RubricContainmentPolicy.collapse`. Four things the building settled that
§5-D had left to the implementer, two of them because a test failed.

**§5-D's refinement is about the cross-reference's target, not the name's.** A collision is a shared *name*, and
the two declarations need not share a target type. What decides danger is whether the **cross-reference's**
target — or any subtype of it, since the reference may hold any — is reachable by real containment elsewhere.
Worth stating because the first corpus written for this got it wrong in the obvious direction: it made the five
tolerated cross-references point at types another class contained, and the audit correctly called all six
dangerous. The fixture was wrong, not the rule. "The name is containment, so its target is owned" is true of the
containment declaration and says nothing about the other one.

**The subtype half is load-bearing.** A cross-reference typed at a supertype can still hold the owned subclass,
so comparing declared types alone calls the dangerous shape tolerated. Both bindings walk it — `isSuperTypeOf`
in Ecore, a transitive `superTypes` walk in Rubric, seen-guarded because a parsed hierarchy is not promised
acyclic.

**It reports and does not refuse, and it does not log either.** Refusing is the rename this ADR objects to,
with the library imposing its key as an authoring constraint; phase 2 is where the metamodel owner gets an
opt-out. A logged warning was the tempting middle and was rejected on this repository's own evidence: five bnd
`Unused Import-Package` warnings were printed on every build for months and what finally surfaced them was an
IDE, not a person reading build output. So the report is a value a client asserts on, and the bindings' own
tests assert that the audit works — which is §7's "the guard belongs here regardless".

**Two defects found by testing rather than by review**, both worth recording because each was invisible to
reading:

- *The Rubric audit diverged from the Rubric policy.* Registration of containment names went through the
  audit's own "which classes does this own" helper, so a wildcard-only feature map — containment with no named
  target — registered no owner and produced no collision, while `RubricContainmentPolicy.of` was collapsing that
  very name. The audit now asks through `holdsChildren`, the same predicate the policy uses, so the two cannot
  see different sets. Caught by a wildcard fixture, not by inspection.
- *A guard passed under the mutant it was named for.* The test asserting that audit and policy agree about
  inherited containment put the supertype in the same `EPackage`, where the supertype reports the containment on
  its own behalf — so switching the audit to `getEReferences()` left it green. The difference only bites when the
  declaring class is outside the packages handed to the scan, which is the ordinary case for a metamodel
  extending a shared base. Rewritten to that shape, it fails under the mutant.

**What phase 1 does not do.** It does not remove the rename — §5-D said so and it remains true; it makes it
immediate and explained rather than discovered at 900 duplicate elements. It makes no claim where open content
is unnamed: a wildcard collision is reported with no aggregate verdict, because guessing one would be an
unearned answer in the unsafe direction. It is computed from the metamodel alone, so it cannot say whether a
dangerous collision is *exercised* by any stored project — two referrers sharing one target duplicate an element
without any collision at all, and that is invisible here. And nothing in it improves generic JSON-LD, per §7.

**The corpus is the shape of the embedder's history, not its content.** Sonoteca's metamodel is not in this
repository, so "the embedder's five tolerated cases" is rendered as five names each reused harmlessly plus the
sixth that broke its suite, in both metamodel languages. That proves the discrimination works on the two shapes;
it does not reproduce Sonoteca's verdicts, and a run against the real metamodel is still owed.

## 11. What building phase 2 changed in this document

Phase 2 is the §5-E opt-out: an `EAnnotation` under `http://humanfactor.com/vellum/containment/1` with
`collapse="no"` on an Ecore reference, a `"collapse": "no"` key on a Rubric reference, the meta-schema and
loader rule that go with it, and §9 of
[`managing-metamodels.md`](../design/managing-metamodels.md) as the owner-facing documentation.

**§5-E's own constraint settled what the declaration does, and it is not what it first looks like.** "An
exception list beside the collapsed set" reads as though the opt-out removes the name from containment. It
cannot: the same sentence says **the engine stays name-keyed and untouched**, and removing the name is the one
thing that would touch it. It would also be actively harmful — in §1's case, dropping `audioContents` would
strand every `AudioContent` outside `ReleaseTrack`'s delete closure, trading a partition overlap for a silent
loss of ownership, which is the fail-open direction this ADR exists to avoid. So the declaration changes
**nothing derived**: the collapsed set is identical with and without it, and all that moves is the collision's
classification, out of `dangerous()` and into a reported `acknowledged()`. A test asserts both halves together,
because the suppression is the easy half to implement and the untouched set is the easy half to break.

**On the cross-reference, not the containment declaration.** The collapse mis-treats the cross-reference; that
is the edge wrongly walked as owning and the one phase 1's report names. Putting the annotation on the
containment side was the alternative and is worse in a way worth recording: one containment declaration can be
collapsed with any number of cross-references, so an annotation there would acknowledge collisions its author
never saw, including ones a different person adds later.

**More precise than §5-E assumed, and the extra precision is checked.** §5-E expects "the exception is itself
name-keyed, so it is expressive only because the owner is asserting it". An annotation on a reference is per
*declaration*, so an acknowledgement cannot leak to another class reusing the name — asserted directly. It also
makes staleness decidable, which a name-keyed exception could not: `staleAcknowledgements()` lists any opt-out
that suppressed nothing, the rule `SerialVersionUidPinnedTest` applies to its own exemptions. An opt-out left
behind after a rename is not inert — it is a standing permission that will silence the hazard the day the name
is reused.

**Only `"no"`, and the two bindings refuse differently because only one can.** Rubric has a loader, so a
misspelling is a refused document; Ecore has none, so a near miss simply does not match and the collision stays
dangerous. Both avoid the outcome worse than either — silently ignoring a declaration the owner believes they
made.

**Falsified, five injections, each reverted:** ignoring the annotation (3 red), accepting any annotation value
(1), letting an acknowledgement also remove the name from the collapsed set (1, naming the engine-untouched
assertion), the Rubric loader accepting any value (1), and the Rubric audit ignoring the declaration (1).

**No manifest rows, and the reason is the budget rather than the guards.** 359 rows at 15.01 s is 89.81 of the
90-minute ceiling, so a single row would cross it. Raising the ceiling is a decision to raise, not a step in a
change, so the falsifications above are recorded here instead — which is what CLAUDE.md prescribes for a guard
that cannot have a row.

### What phase 2 does not do

It does not make the key more precise — that is phase 3, and §6's ordering is unchanged: step 1 removed the
authoring constraint, step 2 gives the owner the declaration, and the ambiguity in the key itself is still
there. A metamodel owner who declares the opt-out still has a cross-reference walked as containment; they have
only said so deliberately.

**The grammar now states itself three times and two are guarded.** `rubric.schema.json` and `RubricParser` are
pinned to each other by `RubricSchemaConformanceTest`; the feature-key table in
[`rubric-metamodel-grammar.md`](../design/rubric-metamodel-grammar.md) is prose and is pinned to neither. The
`collapse` row was added to it by hand, and nothing would have caught its omission. Recorded as a known gap
rather than fixed here, because closing it is a guard over a different document than this phase is about.

## 12. What building phase 3 changed in this document

The key is now `isContainment(String type, String feature)`, derived per owning type client-side, matched as a
flat string set server-side. Five things the building settled or found.

**The arity change touched five call sites, not thirteen.** §2 lists thirteen consumers and warns that "changing
the method's arity is a change to all of them, which is the main cost in every option below". That overstated
it: most of the thirteen *pass a policy around* rather than ask it anything. The actual callers of
`isContainment` are `ContainmentEdges` (three, one per edge-bearing structure) and
`ContainmentFragmentingStrategy` (two), and §5-B was right that both already hold the element — so the cost was
five lines and no plumbing. The arity is also not a break: the pair form is a **default** delegating to the
collapsed one, so every policy that existed still compiles and keeps its exact previous behaviour. Making it
abstract would have forced each implementation to invent an answer, and the obvious invention — exact match
against a set it does not have — is the fail-open one.

**Silence in a precise vocabulary is the whole mechanism**, and it needs stating as a rule because it is the
step that does the work. Asked about `(Recording, audioContents)`: the pair wins if present; otherwise, if *any*
`X.audioContents` is present the set has a precise vocabulary for that feature and `Recording` is not in it, so
the answer is **no**; otherwise the bare name answers coarsely. Per feature, not per set, so an operator's
remaining bare names are not silently turned into not-containment by one pair elsewhere.

**The null-type fallback is written, and it is the one place this change could have lost data.** An exact pair
match against a null `type()` answers *not containment*, which strands a child outside its parent's delete
closure. §5-B named it; it is now a guarded branch in the seam, a clause in the binding TCK, and a partitioning
test over untyped elements.

**Three defects found by falsification, not review.** Each injection was run and reverted:

- *A guard weaker than its name.* Deleting the "silence is an answer" step left all ten policy tests green,
  because for a pure-pair set the fall-through fails anyway. The step changes an answer only when **both**
  spellings of one feature are present — exactly the case `ContainmentCollapse`'s javadoc already said it
  protected, documented and unguarded. A test for it is now there, and the injection reddens.
- *A justification the grammar makes false.* The Rubric supertype walk used nearest-declaration-wins, reasoned
  as "an override may flip `containment`". `RubricParser` **refuses** that document
  (`noRedeclaredInheritedFeature`), so the ordering is belt-and-braces over an unreachable case. The test that
  tried to build it became a test of the refusal instead. EMF permits what Rubric forbids, so the two bindings
  are not symmetric here.
- *A stale claim one module away.* `ContainmentAcyclicConstraint` explained an open gap by saying containment
  is "a fact about types, which `ContainmentPolicy` does not carry". The conclusion still holds and the reason
  no longer does — the policy carries which `(type, feature)` pairs own, just not which types may stand at a
  root. Sharpened rather than deleted.

**The payoff is asserted as a partitioning, not as a predicate.** §1 is a claim about partitions, so
`TypeKeyedContainmentStopsTheOverlapTest` builds the Sonoteca shape, partitions it twice, and shows the
`AudioContent` in two partitions under a name-keyed policy and one under a type-keyed one — the embedder's
characterisation test, moved here, which is §7's objection answered. Two further cases carry it to a booted
node: a published `Node.owns` finds the cycle, and a published `Folder.owns` leaves the same cycle invisible.
The second is what separates phase 3 from a cosmetic change; without it "the server accepts pairs" would be
true and worth nothing.

### The one hazard phase 3 introduces

**A new client publishing pairs to an old server fails open.** `published` now emits `Type.feature`; a server
from before this change matches bare names, finds none of them, and installs its containment constraints
**inert** — reporting nothing, which reads exactly like a clean project. The reverse direction is safe: an old
client publishes bare names and a new server answers them coarsely, as it always did.

There is no way to make it safe from the client side. Publishing both spellings would restore the collapse the
pairs exist to remove (see the resolution order above), and a marker saying "this vocabulary is pair-form" is
something an old server would also ignore. So it is stated here rather than mitigated, and it belongs with
phase 4's staleness check — which is the same shape of problem one step further on: a server checking an older
vocabulary than the metamodel in use.

### What phase 3 does not do

`type()` is a bare class name, so two packages that both declare `Track` still collide. §5-B weighs that and
declines to fix it, because closing it means `nsURI#Class.feature` and therefore the wire format, the
type-based ACL and sibling uniqueness; the within-metamodel case is the one that occurs. The published set
grows from one entry per name to one per declaring type and is no longer hand-writable, so
`vellum.soft-conflicts.containment-features` keeps collapsing and option A is retained there on purpose (§6.5).
Nothing here helps generic JSON-LD, which needs option C. And no manifest rows were filed: 359 rows at 15.01 s
is 89.81 of the 90-minute ceiling, so one more crosses it, and raising the ceiling is a decision to raise rather
than a step in a change.

## 13. What building phase 4 changed in this document

Phase 4 is `PublishedPolicyAudit` in the server, the case §7 asked
`APublishedContainmentPolicyIsWhatTheServerChecksTest` to carry, and the config-reference note.

**Two staleness questions survive the metamodel-agnostic invariant, and one does not.** The server never parses
a metamodel, so the audit asks only what bytes and strings can answer: *is the vocabulary qualified* — a
published policy with no `Type.feature` pairs came from a client older than phase 3 — and *do its declared
names still occur in the stored metamodel*, since asking whether a byte sequence contains `audioContents` is
not parsing. Both halves of a pair are checked, because a pair naming a vanished type is as stale as one naming
a vanished feature.

**The question it cannot answer is the more likely one**, and that is stated in the class and asserted by a
test rather than left to be discovered: a metamodel that has *gained* a containment feature the policy never
heard of is invisible here. The bytes do not say which references are containment in any form this audit is
willing to read, and inferring it from an attribute spelling would be parsing by another name. Settling it
needs the digest of the metamodel the policy was derived from, stored beside the policy — a column, a
migration and a provider method. **Phase 4 does not build that**, and the decision is the scope of the phase
rather than a judgement that the question does not matter; the hazard §12 records makes it the obvious next
thing if anyone wants it.

**The scan needed a positive witness, and finding that out is the useful part.** If the stored bytes are not
text the audit can read — compressed, or an encoding guessed wrong — then no declared name occurs and a naive
scan reports *every* declared feature as missing from the metamodel. The injection shows it exactly: removing
the witness rule turns one unreadable metamodel into `[ReleaseTrack, audioContents, Release, tracks]`, four
findings whose single real cause is the one explanation not among them. So the scan requires that at least one
name be found before any absence is reported, and with no witness the audit says the metamodel was illegible
and makes no staleness claim — "absence of findings here is absence of evidence", in those words, because an
operator who reads a clean result as a clean project has been misled by a check that was working.

**It reports; it does not refuse to run the checks.** A stale policy still checks what it declares. The test
over a booted node asserts both together — the audit calls the policy stale *and* the containment-acyclic
constraint still finds the cycle — because a check that disabled itself on a staleness signal would convert a
reporting problem into a coverage one.

**An operator's configured line is not reported as unqualified**, which is the discrimination that keeps this
from being noise. §6.5 retains the bare-name form for `vellum.soft-conflicts.containment-features` on purpose:
an operator cannot type a few hundred pairs. Reporting a decision as a defect is how a check earns being
ignored, and the injection that removes the distinction reddens.

**The config-reference note went in the wrong place first.** That table is *generated* from
`VellumConfigKeys.SCHEMA`, and `ConfigTest` pins the committed copy to `toMarkdown()` — so editing the markdown
edits generated output. The note belongs in the key's declaration, and the doc was regenerated from it. Two
things bit on the way and are worth knowing: the generated block must be spliced verbatim, and the first
regeneration was written with the platform default charset on a POSIX-locale container, which turned every
`—` into `?` and reported drift in rows nothing had touched.

### What remains true after all four phases

The key is a bare class name, so two packages declaring `Track` still collide (§5-B weighs and declines that).
The operator form still collapses, by design. Generic JSON-LD is still unserved and still needs option C,
which it already has in its own form. And a new client publishing pairs to a pre-phase-3 server still fails
open — §12's hazard, unmitigable from the client, and the strongest argument for the digest this phase left
unbuilt.
