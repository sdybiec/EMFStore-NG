# Detecting model drift

**Status: analysis and proposal — not built.** Checked against the tree on 2026-09-11. Nothing described in §4
onwards exists; §1–§3 describe what is there today.

*For anyone deciding whether Vellum needs EMFStore's checksum, and for whoever builds it.*

EMFStore computes a checksum of the client's project state after an update and compares it with the server's
checksum for that version, so a client whose local copy has silently diverged finds out. **Vellum has no
equivalent.** This note says precisely what it has instead, what that leaves uncovered, and what adding the
missing piece would cost.

---

## 1. What exists, and what each thing actually catches

There is no digest of *project state* anywhere: not on `Version`, not on `Snapshot`, not on `ProjectSpace`. What
exists is a set of mechanisms that each cover something adjacent.

| Mechanism | Catches | Does **not** catch |
|---|---|---|
| `VersionId` base + optimistic reject | Staleness — my base is not head | Corruption of local state |
| `CommitValidator` (§14.1 trust boundary) | A package that does not fit the base: over the operation ceiling, create-before-use violated, a reference to an element that is not there, a delete of an element that is not there | A diverged local model that still emits *applicable* operations |
| Conformance `ModelValidator` at the commit gate | Instance non-conformance to the metamodel | Structural divergence that is still conformant |
| `BinaryVersionCodec` FORMAT_2 CRC32 | Corruption of a stored version blob **at rest** | Anything client-side |
| Blob content-addressing (SHA-256) | Attachment *bytes* | Project state |
| `MergeAuditExport` digest | Tampering with an exported audit trail | Live state |
| Deterministic export bundles | Bundles that differ when they should not | Live state |

The gap is precise. `CommitValidator.validate(Project baseState, ChangePackage cp)` checks **the package against
the base**, which is a real and load-bearing check — it is the reason a well-behaved client's package is
dangling-free and a malformed one is refused without any state change. It is not a check on the *client's own
model*.

> A client whose local state silently diverged, but which still produces operations that apply cleanly to the
> server's base, commits successfully and propagates the divergence.

## 2. The property is already specified — as a test oracle

This is not unexplored ground. `ConvergenceOracle.assertConverged` asserts exactly EMFStore's property: every
actor's project must equal a fresh checkout of head. Its sibling `assertSerialReplayReproducesHead` asserts the
stronger version — replaying the accepted history reproduces the head the incremental path reached, so the
replicas agree on the *right* state rather than merely on *a* state.

Both run on five substrates, in both the JVM and browser harnesses.

**They do not run in production.** Four of the five latent defects the torture harness found — value-versus-index
fidelity, delete-versus-reference integrity, merge-commit invertibility, reference uniqueness — were state
divergences of exactly the class a checksum catches.

So the question is not "can this property be stated?" It is "is it worth paying for outside a test?"

## 3. Is it worth paying for?

The honest case **for**:

- The harness found four of these in one build-out. They were found because an oracle was looking; nothing in
  production is looking.
- Vellum's offline tier makes the exposure longer than EMFStore's. A client can hold divergent state across days
  offline, then commit it.
- The failure is silent and compounding. A divergence that commits becomes everyone's divergence.

The honest case **against**:

- The five were found and fixed. The engine they were in is now parity-proven byte-for-byte across two languages
  and tortured on five substrates. A checksum's marginal yield today is lower than its yield would have been
  two years ago.
- It costs on the commit path, which is the one path every node serialises on per project.
- It creates a permanent compatibility surface — see §4, which is the real cost.

The tiebreaker is that a checksum is a **detector, not a preventer**, and its value is highest exactly where
confidence is lowest: a new binding, a new client tier, a new metamodel family. That argues for something
opt-in and cheap rather than something universal and expensive.

## 4. Canonicalisation is the whole problem

Not hashing. **Two correct replicas serialise differently**, and a naive digest reports that as drift.

The wire model's feature-keyed maps are unordered, so key *insertion* order is apply-order dependent: an actor
that applied operations in one interleaving and a serial replay that applied them in version order serialise the
same element's references as `{link,refs}` versus `{refs,link}`. Identical models, different bytes. The browser
oracle originally compared bytes and reported correct merges as divergences.

Vellum has already derived the rules, in the torture harness and the shared browser model oracle:

1. **Recursively sort object keys** — key order is not part of a model's value.
2. **Treat the elements array as an identity set** — element order is not semantic.
3. **Preserve value-array order** — multi-valued attributes and references are *indexed*, and their converged
   order is a merge guarantee.

Rule 3 is the trap, and it is worth stating as a rule of its own:

> The tempting one-line fix — canonicalise everything — would also reorder multi-valued features, making the
> digest blind to a genuine ordering divergence. That is one of the few things a state digest would be uniquely
> good at catching. **The fix for a too-strict oracle has to be as narrow as the thing that was wrong with it.**

Measured on the cross-process torture scenario, both replicas hold a multi-valued attribute in the *same
non-obvious order*. Sorting would have discarded that result and never said so.

Two further constraints on the canonical form:

- **It is a permanent compatibility surface.** Once a digest is stored on a version, changing the canonical form
  invalidates every stored digest. That is a version-format migration, and the tree has one of those already —
  it is not free.
- **The transpiled engine must produce the identical digest**, or the browser tier cannot verify. That makes the
  canonicaliser a new parity obligation, and the merge-parity corpus a place where it must be exercised. Note
  that the corpus compares *bytes* and holds only because its fixtures do not exercise cross-order feature
  insertion — a digest must not inherit that brittleness.

There is useful prior art in-tree: `ChangePackage.canonize()` already canonicalises an *operation* sequence
(normalise each, then annihilate inverse-adjacent pairs, merge sequential attribute sets, drop inert ones). A
state canonicaliser is the same idea one level up, and should live beside it rather than in a harness.

## 5. Four options

### A — Server-computed digest stored on every `Version`

The server canonicalises and hashes the materialised state at each commit, stores it on the version, and returns
it in version summaries. Clients verify after checkout and after update.

- **Strongest.** Covers checkout, update, and history reads.
- **Cheaper than it looks**: the server *already materialises base state* for `CommitValidator`, so the marginal
  cost is canonicalise-and-hash rather than a fresh materialisation.
- **But it lands on the commit critical section** — the per-project row every node serialises on. The measured
  rule is that a hot project's ceiling is exactly that row; taxing it taxes every writer of that project.
- Adds a stored field: a schema migration and a format commitment.

### B — Digest only where a snapshot is already materialised

The snapshot policy already decides where full state exists (`SnapshotPolicy`, per-project interval). Digest
there and nowhere else.

- **Nearly free** — the state is already in hand.
- **Sparser**: drift is detected at the next snapshot rather than the next commit, so a divergence can travel a
  few versions before anyone notices. Since snapshot interval is already a per-project operator dial, detection
  latency becomes tunable by the same knob — which is a coherent story rather than a second one.
- No commit-path cost.

### C — On-demand verification at checkout and update

No stored digest at all. The server computes one when asked; the client verifies after applying a span.

- **No schema change, no format commitment, no per-commit cost.**
- Cost is paid only by callers who ask, so it can default off and be switched on for a suspect deployment or a
  new client tier — which is where §3 says the value actually is.
- Detection is late and unsystematic.

### D — A hash chain over the operation history

Fold each committed change package into a running digest; client and server compare chains.

**This does not solve the problem, and it is the attractive wrong answer.** It proves the two sides agree on
*history*, not on *state*. A buggy apply, a transpile divergence, or out-of-band local corruption leaves the
chains identical and the models different — which is precisely the failure mode in question.

> **A history digest is not a state digest.** Two parties that have seen the same operations have not thereby
> been shown to hold the same model; that inference is the thing the checksum exists to stop making.

It is worth building *in addition* — it is cheap, incremental, and catches a genuinely different failure (a
dropped or reordered version in transit). It is not a substitute.

## 6. Recommendation

**B plus C**, with one canonicaliser shared with the torture oracle.

- Digest where snapshots already land (**B**), so the common path costs nothing extra and detection latency is
  tunable by an existing per-project dial.
- Verify on demand at checkout and update (**C**), defaulting off, so the expensive confidence is available
  exactly where §3 says it is worth buying.
- **One canonicaliser**, in the core beside `ChangePackage.canonize()`, used by production *and* by the torture
  oracle — for the same reason the two browser tiers were made to share one value-equality definition: two
  implementations of "are these the same model?" had already drifted, one comparing two attributes and the other
  whole elements, with neither canonicalising anything.

Explicitly **not** A, unless a measurement shows the commit-path cost is negligible against the per-project
ceiling. That is a benchmark, not an argument — and `FleetConnectionPoolBenchmarkTest` is the shape of it.

## 7. What a mismatch should do

EMFStore exposes a policy seam (`ESChecksumErrorHandler`: ignore / log / cancel / autocorrect). Vellum needs the
same, and has a better repair path available than EMFStore does:

> **Base state and pending edits are separate.** So the repair for a corrupt base is *re-checkout the base and
> replay the pending log* — which discards the corruption and loses no uncommitted work. EMFStore's
> autocorrect-by-re-checkout is lossier because it has less separation to work with.

The policy seam should distinguish at least:

| Policy | For |
|---|---|
| Log | Production default while confidence is being established |
| Refuse the commit | A deployment that would rather stop than propagate |
| Repair: re-checkout base, replay pending | The interesting one, and the one Vellum can offer |

And a mismatch report is only useful if it says **what** differs. A boolean tells an operator their model is
wrong and nothing else; the canonicaliser makes an element-level first-difference cheap to produce, and that is
what belongs in the error.

## 8. Scope decisions to make explicitly

A digest that excludes something is a checksum with a blind spot — which is fine, and only fine if it is written
down. At minimum, decide and record:

- **Reserved structure** — in or out? It is model content, so in by default, but it changes on operations a user
  did not make.
- **Attachments** — the `File` node's hash is model content and travels. The bytes are not, and should not be
  digested; a client that never opened an attachment still holds a correct model.
- **Tags** — server-side, movable, not part of the versioned graph. Out.
- **Branch heads** — out; the digest is of a state at a version, not of a project's shape.
