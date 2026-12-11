# Design note — Configurable behaviour for dangling references

**Status:** **assessment, then a decision, then built.** EMF offers three behaviours when a reference names an
object no resource being written holds — `THROW`, `DISCARD`, `RECORD` — and the question was what the equivalent
would be here. The finding was that **Vellum already implemented all three, at four different moments, none of
them a choice**, and that exactly one boundary could coherently carry one. That boundary was then changed to
`THROW`, on request and against this note's own recommendation; the section
[What was decided, and what it cost](#what-was-decided-and-what-it-cost) records what that took. · **Scope:** where a
dangling reference can arise and what a policy would cost; not an implementation plan. · **Related:**
[customizing-conflict-detection.md](customizing-conflict-detection.md),
[emfcloud-modelserver-api.md](emfcloud-modelserver-api.md),
[reserved-structure-metamodel.md](reserved-structure-metamodel.md),
[tier-b-diagram.md](tier-b-diagram.md); spec §8.5, §9.3, §14.1, ADR 0008.
**Grounded in** `integrity/ReferentialIntegrityConstraint.java`, `integrity/IntegrityChecker.java`,
`validation/CommitValidator.java`, `merge/Merger.java`, `client/ApiChangeRecorder.java`,
`client/workspace/ConflictSurface.java`, `server/SoftConflictService.java`, `launch/ServerLauncher.java`,
`api/ProjectManagementEndpoint.java`.

---

> EMF's switch sits at `Resource.save()`. Vellum's server has no save: it stores operations and resolved states,
> and metamodels as opaque bytes. So the question is not *which* behaviour, it is **at which of five moments** —
> and four of them are already answered.

## What this tree does today

| Moment | Where | Behaviour | EMF's name for it |
| --- | --- | --- | --- |
| a client records a delete | `ApiChangeRecorder` | scrubs every inbound edge first; scrubs + delete as one reversible `CompositeOperation` | `DISCARD`, **recorded** |
| a client commits a batch that deletes something | `SynchronizationController.commit` (desktop, since 2026-12-09); `WorkspaceHost.commit` through the engine's `scrubDeleted` (browser, since 2026-12-11) | removes each edge still naming an element the batch deletes, from the model and into the batch. This is what catches a delete that did **not** come through `ApiChangeRecorder`: an EMF Cut on the desktop, and in the browser every delete, since an app there writes its own operations | `DISCARD`, **recorded** |
| a commit reaches the server | `CommitValidator` | rejects an operation naming an element not present or created earlier — both reparent parents included — **and, since 2026-09-18, a package that would leave an edge to an element that will not exist** | `THROW` |
| a merge | `Merger.scrubDanglingReferences` | removes each edge naming an element the merge deleted, applies it, and **returns the scrubs so the commit carries them** | `DISCARD`, **recorded** |
| a state, after the fact | `ReferentialIntegrityConstraint` through `SoftConflictService` | advisory, asynchronous, per version: *dangling reference: owner.feature → target* | `RECORD` + report |
| a client's inbox | `ConflictSurface` | the same constraint over the merged preview | `RECORD` + report |

The behaviours differ because the moments differ, and that is the first thing a policy has to respect.

### Vellum's DISCARD is not EMF's, and the difference is load-bearing

EMF's `DISCARD` drops the reference at save and it is gone. `Merger` emits a `MultiReferenceOperation` or a
`FeatureMapOperation` into the change package: the repair is **in history, reversible, and replays identically on
every client**. That is what lets the merge report `isMerged() == true` honestly, and what lets the re-commit
carry the same repair. **Any configurable `DISCARD` must keep that property** — a silent drop puts a hole in the
operation log, which is the one structure everything else here is derived from.

## The gap that makes this a real question

`CommitValidator` checks the ids an operation *operates on*. It does not check reference **targets**.
`CreateDeleteOperation` is handled by registering and deregistering element ids and never inspects the elements'
own references; a `FeatureOperation` is checked for its *owner*, not for what it points at. So a create carrying
a reference to an id that does not exist, or a `MultiReferenceOperation` adding one, **passes the trust boundary
today** and surfaces later as a soft conflict.

**It was demonstrated before it was closed.** A characterisation test ran both shapes through `CommitValidator`
and watched them be accepted; put the *same* absent id in as an operation's subject and watched that be refused,
so the result reported a boundary that discriminates rather than one that is off; and applied the accepted
package to find exactly one `referential-integrity` violation naming both ends. Those tests asserted today's
behaviour deliberately, so that closing the gap would fail them and have to be a decision rather than a side
effect. It was, and they did, and the section below is what the decision cost.

That is the one boundary where all three EMF behaviours are coherent, which is what made it the place a switch
could go — and the only one.

## Four options

**A — leave it.** One behaviour per moment, no switch. The argument is not inertia: three of the five moments
have no sensible alternative. `RECORD` at the trust boundary means accepting packages the server cannot
represent, which is precisely what `CommitValidator`'s create-side rule was added to stop after a power-cut soak
produced one element in two containers.

**B — one policy, at commit-time reference targets.** `THROW` rejects the package; `DISCARD` scrubs and returns
the scrub operations; `RECORD` accepts and leaves it to `SoftConflictService`. **Default `RECORD`**, because that
is today's behaviour and any other default silently changes what existing history means.

**C — a policy at materialization**, in `repository-clientkit-emf`, where a `Project` becomes `EObject`s. This is
where EMF's semantics actually belong — proxy, drop, or throw when building the graph — and it is the cheapest
option by a wide margin: no wire change, no history change, no server change. It cannot stop a dangling reference
being *committed*; it governs only how one is *read*.

**D — a per-moment matrix.** Rejected for the reason ADR 0008 rejects server-side EMF: it multiplies the states
the server must be able to represent, and every combination is a new thing the merge has to be correct about.

**B and C are orthogonal and the recommendation is both**, with B defaulted to today's behaviour. Not D.

## What it would cost here, which is not nothing

**A policy not published at share is a policy the server cannot apply.** The containment policy took exactly this
route: derived on the client, published in the `share` call, read back per project by `SoftConflictService`'s
per-project checker with a node-configured fallback for projects shared before publishing existed. A dangling
policy should ride the same payload — and it must **widen the existing parameter, not add an overload**.
`ProjectManagementEndpoint`'s contract forbids overloads and `default` methods, that is how the idempotency token
was once silently dropped, and it is now enforced by
`ModuleBoundaryTest.theProjectManagementEndpointObeysTheWireConstraintsItsContractNames`.

**Three transports, not one.** HTTP, Hessian and the browser. The containment policy needed all three and the
browser half was a separate change; `OpenApiCoverageTest` and `ClientRouteParityTest` will want the route covered
in both directions.

**It has to be a property of the project, not of the client.** If `DISCARD` emits scrubs, two clients with
different settings produce different operation sequences from the same user gesture, and `HistoryChain`,
`canonicalForm` and `stateDigest` diverge. Contrast the browser's `ConflictPolicyStore`, which *is* per client and
is safe precisely because a merge policy affects what a client proposes and never what the server records. The
distinction is the whole design: **a policy that changes the operation log is project state; a policy that
changes a proposal is client preference.**

**The policy governs acceptance, never resolution.** A version committed under `RECORD` must still resolve under
`THROW`, or `checkoutVersion` starts failing on old history and `FORMAT_4`'s assumption that a version resolves
the same way forever breaks.

**Four edge structures, not one.** References, feature-map entries, map *values*, and map *keys* — a map keyed by
`ModelElementId`, where the key itself is the edge. Three of the four dangled silently once, and the scrub and the
constraint had the same blind spot at the same time, so they masked each other and a single-user, non-concurrent,
well-behaved delete produced a dangling reference that nothing reported. Any new policy code inherits that
requirement whole.

**`DISCARD` at the boundary means the server authors operations the client did not send.** That is new: today the
server validates and appends, it does not write. The scrubs would have to come back in the commit response so the
client's pending list and workspace match the accepted head — which is the problem the merge already solves by
returning scrubs in its merged pending list, so there is a pattern to copy rather than invent.

**`RECORD` is not free just because it is the default.** `SoftConflictService.checkBranch` resolves *every version
on a branch*. Making it an explicitly chosen option invites reliance on the expensive check.

## What was decided, and what it cost

The recommendation above was **B with default `RECORD`** — keep today's behaviour and make the boundary
configurable. The decision taken was `THROW`, unconditionally: a package may not leave an edge naming an element
that neither exists in the base state nor is created anywhere in the package, through any of the four structures
that carry one. `CommitValidator` enforces it; `IntroducedEdges` in core is the shared enumeration, read by the
boundary and by `ReferentialIntegrityConstraint` so the two cannot drift apart.

**The rule needed three corrections, each forced by a test rather than by review.** That is the part worth
keeping, because it is an argument about trust boundaries in general and not about this one.

| Version | What it refused that it should not have |
| --- | --- |
| no target check | *(the original state — the gap this note is about)* |
| a forward walk over targets | **the sample tour's own share.** The EMF notification recorder emits a containment add *before* the create for the element being added; `MultiReferenceOperation.apply` puts an id into a list and asks nothing about it. A forward walk was not a stricter boundary — it was a **new ordering contract**, invented at the boundary and imposed on every recorder at once. |
| a per-operation reading | **the merge's own repair.** `Merger` phase 2b reconciles "so the merged pending is a server-valid, dangling-free package", and it does that by *appending a compensating removal*, not by dropping the offending add. Every rebase past a concurrent delete carries `add x.f → victim` followed by `remove x.f → victim`. |

So the rule is about the package's **net** effect. An add whose target is absent is legitimate when the same
package removes that same edge.

**The second correction is the one to remember.** A boundary sees operations, so a rule written at a boundary
naturally reads operations — and the invariant the system actually maintains was one layer up, in the merge, and
stated in a comment. A trust boundary is exactly where a locally reasonable rule can contradict a contract
maintained elsewhere, and neither the local tests nor the sample tour caught it. The contention torture harness
did, because it is the only thing here that produces a real concurrent delete against a pending add.

### The harness hid it for 72 minutes

`BarrierRunner` unblocked peers with `barrier.reset()` when an actor threw. That breaks the generation the
failing actor can see; a peer that has not parked yet arrives afterwards, parks on the *fresh* generation, and
waits for parties that have all exited. The run hung rather than failed, and the exception that caused it stayed
inside an `AtomicReference` nobody reads — recoverable only from a thread dump. A timed await plus a pre-round
failure check turns it into a named failure in 2.2 seconds. **A hang is strictly worse than a failure**, and the
reason is exactly this: the hang discards the diagnosis.

## What this note cannot say

The `CommitValidator` gap was read from the source when this note was written, and this section said so. It was
then demonstrated, then closed. What remains unsaid is narrower and worth keeping: **whether `THROW` is the right
answer is still not something a test here can settle.** The reactor is green under it, which establishes that
nothing in this tree produces a package the rule refuses — not that no client will. The three corrections above
are three cases where exactly that assumption was wrong, and each was found by running something, not by reading.

The rule also still does not refuse a package that creates a dangling edge by **deleting** an element another
element points at. That needs a check over the resulting state, whose cost on the commit critical path nobody has
taken, and it is the case already repaired by the client's delete scrub and by the merge.

Two further shapes are named and untraced. **Cross-partition references** under `tessera` fragmentation are the
case closest to EMF's, because they are about what is *materialized* rather than what *exists*, and they might
change which option is right; nothing here has been checked against a fragmented project. And `SafePoint` records
a fourth flavour — a commit referencing blob bytes the server does not have, *"a dangling reference the hash-match
guard cannot"* see — which is the same word for a different mechanism and is outside everything above.
