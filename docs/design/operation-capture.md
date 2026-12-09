# Operation capture

*For anyone writing a change recorder, and for anyone wondering what an operation has to carry and why.*

Vellum versions **operations**, not snapshots. Everything downstream — merge, rebase, undo, diff, history,
convergence — is a consequence of the operations being *right*, and "right" is a stronger property than "produces
the correct new state".

[Choosing a change recorder](choosing-a-change-recorder.md) is the selection guide: which backend, and what each
cannot do. This is the layer below it — what any recorder has to get correct, whichever one you pick.

---

## 1. An operation is a reversible transformation, and the contract is three sentences

- **Application robustness.** Applying it never throws. When it refers to elements or values that are not there,
  it is a **no-op** — zero effect, not a failure.
- **Reverse determinism.** An operation's reverse's reverse equals the original.
- **Cancellation.** Applying an operation and then its reverse restores the prior state.

The first is easy to under-appreciate. An operation that threw on a missing target would make every merge and
every replay fragile, because both routinely apply operations to states that have moved. Making a miss a no-op is
what lets the algebra be composed freely.

The second and third are the properties the torture harness asserts directly, on every run. They are not
aspirational.

## 2. What a recorder must capture, beyond the new value

**The old value.** Every mutator must read the current value *before* it writes, because an operation that only
knows where it is going cannot be reversed. This is the single most common thing a hand-rolled recorder omits,
and the symptom is not a broken edit — it is a broken *undo*, months later, in a case nobody tested.

**The index, faithfully.** Multi-valued features are ordered and indexed. The reverse of `add v at i` is
`remove v at i`, and *at i* is not decoration: removal is positional, so an operation that recorded only the
value would cancel the wrong occurrence when a value repeats.

> A family of defects this harness found was exactly this shape — value-versus-index fidelity, found in stages,
> each one a place where a value stood in for a position.

**Uniqueness, as metadata rather than behaviour.** A unique multi-valued feature cannot hold the same target
twice; a non-unique one can. The flag is read by the merge's re-record — for a unique feature, a synthesized add
of an already-present target is trimmed, so concurrent identical adds converge to one occurrence rather than a
duplicate.

The design decision worth copying is that the flag **never changes the forward or reverse effect** of a
well-formed operation. Apply stays literal and index-faithful; only the merge consults uniqueness. That keeps the
operation a clean invertible primitive, shareable with the non-unique path, instead of an operation whose meaning
depends on metadata.

## 3. Six families, and why the taxonomy is worth knowing

Attribute, single reference, multi-reference, multi-attribute, feature map, create/delete. Composites group them.

Knowing the list matters for a reason beyond completeness: **every claim about the algebra is a claim about the
families it ran over.** A suite that exercises four of six can assert reverse determinism, cancellation and
detector agreement, and every assertion will be true — of two thirds of the operation set. That is not
hypothetical; it is why the browser harness now asserts which families reached its oracles.

## 4. Two questions an operation answers about scope

`involvedModelElements` answers *which elements does this operation concern* — the right granularity for scoping
history to an element, and too coarse for deciding whether one operation could have produced another.

So there is a finer notion: **which features**. An attribute set on `title` and one on `name` of the same element
are distinguishable, which is what conflict detection needs.

Some operations genuinely write an element wholesale and cannot name a feature — a create brings an element into
existence with all its attributes and references at once. Rather than forcing precision that does not exist, the
model admits a whole-element touch. **A scope vocabulary that cannot say "all of it" will have someone lie in
it.**

## 5. Canonization: the same effect, less history

A recorded sequence is reduced before it is stored, and the reductions are worth knowing because each corresponds
to something a user actually did:

| Reduction | The user |
|---|---|
| **Inverse-adjacent annihilation** | Undid something. Also a create-then-delete of the same element, since a delete *is* the reverse of a create |
| **Sequential-set merge** | Typed twice. `A→B` then `B→C` becomes `A→C`; a round trip `A→B` then `B→A` becomes inert and drops. The two sets need not be adjacent: sets of *other* slots between them are stepped over, since on the neutral model each set writes only its own slot. That is the shape one edit to a bidirectional single reference records, a set per end that moved, so a set and its reversal cancel (design ledger, 2026-12-09) |
| **Inert drop** | Did nothing — a self-valued set, a move to the same index, an empty composite |

Two properties make this safe to do:

**It is semantics-preserving.** The reduced sequence applies identically to the input. It carries no redundant
history, so an undo-then-commit stores a clean version rather than `[op, inverse]`.

**Reduction runs to a fixpoint**, because collapsing one pair can make a new pair adjacent — `[A→B, x, x⁻¹, B→C]`
reduces all the way to `[A→C]`.

And one detail that connects back to §2: annihilation of a multi-valued add and remove is **index-exact**. The
true inverse of `add v at i` is `remove v at i`, which equality against the reverse catches *even when the value
repeats* — the check that a value-only comparison would get wrong.

## 6. The recorder's other job: boundaries

Capturing operations correctly is half of it. The other half is deciding where one *unit of work* ends, because
a composite is the atomic unit conflict detection and merge reason about.

The backends differ **only** in how edits are observed and where that boundary falls — the explicit editing API,
EMF notifications with command-stack boundaries, a transaction's net change as one composite. The operations
they produce are the same operations.

That is the strongest argument for the taxonomy being where it is: a new recorder is a new *observer*, not a new
algebra. And it is why the boundary problem is treated as seriously as the capture problem —
[do, undo, redo](do-undo-redo.md) is largely about the ways a boundary can be wrong while every individual
operation is right.

## 7. If you are writing a recorder

1. **Read before you write.** No old value, no reverse.
2. **Record the index, not just the value.** Removal is positional.
3. **Do not let metadata change apply.** Uniqueness is for the merge; apply stays literal.
4. **Make a miss a no-op**, never an exception.
5. **Emit every family you support** — and if your tests do not exercise all of them, say which ones they cover
   rather than claiming the algebra.
6. **Get the boundary right**, and if you cannot, produce a flat and *honestly ungrouped* record rather than a
   plausible-looking wrong grouping.
