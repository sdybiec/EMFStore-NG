# Design note — Configurable behaviour for dangling references

**Status:** **assessment, nothing built.** EMF offers three behaviours when a reference names an object no
resource being written holds — `THROW`, `DISCARD`, `RECORD` — and the question is what the equivalent would be
here. The finding is that **Vellum already implements all three, at four different moments, and none of them is
a choice**; and that there is exactly one boundary where making it a choice is coherent. · **Scope:** where a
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
| a commit reaches the server | `CommitValidator` | rejects an operation naming an element not present or created earlier — both reparent parents included | `THROW` |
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

**Demonstrated, not inferred.** `DanglingReferenceTargetsCrossTheTrustBoundaryTest` runs both shapes through
`CommitValidator` and watches them be accepted; puts the *same* absent id in as an operation's subject and
watches that be refused, so the result reports a boundary that discriminates rather than one that is off; and
applies the accepted package and finds exactly one `referential-integrity` violation naming both ends. The last
of those is a manifest row — `dangling-target-is-reported-after-the-fact` — because a constraint that quietly
stops reporting turns an admitted edge into an invisible one, and this repository has already had the scrub and
the constraint blind in the same place at the same time, masking each other.

The tests **characterise** rather than complain: they assert today's behaviour, so closing the gap fails them and
has to be a deliberate decision rather than a side effect.

That is the one boundary where all three EMF behaviours are coherent, which is what makes it the place a switch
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

## What this note cannot say

The `CommitValidator` gap was read from the source when this note was written, and this section said so — it was
the load-bearing claim and it had only been *read*. It is now demonstrated and pinned, and the paragraph above
says how. What replaced it is a smaller and more honest limit: the tests establish that the boundary admits a
dangling target **and** that the state check reports it. They say nothing about whether admitting it is right.
That is the decision the note is for, and no test in this tree can make it.

Two further shapes are named and untraced. **Cross-partition references** under `tessera` fragmentation are the
case closest to EMF's, because they are about what is *materialized* rather than what *exists*, and they might
change which option is right; nothing here has been checked against a fragmented project. And `SafePoint` records
a fourth flavour — a commit referencing blob bytes the server does not have, *"a dangling reference the hash-match
guard cannot"* see — which is the same word for a different mechanism and is outside everything above.
