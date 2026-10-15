# Detecting model drift

**Status: built — options B and C, and the browser tier verifies.** Checked against the tree on 2026-09-11 and
rewritten the same day when B and C were implemented; the three browser items §9 recorded as owed were closed
the following day and are marked below. §1–§3 describe what was there before; §5 marks which options exist; §9 is
what shipped, what closed since, and what is still owed.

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

- The five were found and fixed. The engine they were in is parity-proven across two languages and tortured on
  five substrates. A checksum's marginal yield today is lower than its yield would have been two years ago.
  (This bullet said *byte-for-byte*, which was not true when it was written: every parity runner compared parsed
  values, and a serialisation divergence was invisible to all five. Found by
  [the browser digest](the-browser-digest.md) §6 and now partly closed — one runner compares text. The case
  against is weaker than this bullet claimed, which is worth noting in the place the argument was made.)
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
  canonicaliser a new parity obligation, and the merge-parity corpus a place where it must be exercised. **Both
  are now done, and the warning in this bullet's original wording is why the second one was needed.** It said the
  corpus compares bytes and holds only because its fixtures do not exercise cross-order feature insertion, so a
  digest must not inherit that brittleness — exactly right, and the fix is a *second* corpus built the opposite
  way round: pairs reaching one model by two insertion orders, asserting digests equal **and** raw encodings
  unequal, with negative controls that must digest *differently* so that a canonicaliser which sorted everything
  fails. The merge corpus gained a state-digest stage on top (`32/32 fixtures digest to the Java value`); the
  cross-order corpus is what makes that stage mean something. See [the browser digest](the-browser-digest.md) §7.

There is useful prior art in-tree: `ChangePackage.canonize()` already canonicalises an *operation* sequence
(normalise each, then annihilate inverse-adjacent pairs, merge sequential attribute sets, drop inert ones). A
state canonicaliser is the same idea one level up, and should live beside it rather than in a harness.

## 5. Four options

### A — Server-computed digest stored on every `Version` — *not built*

The server canonicalises and hashes the materialised state at each commit, stores it on the version, and returns
it in version summaries. Clients verify after checkout and after update.

- **Strongest.** Covers checkout, update, and history reads.
- ~~**Cheaper than it looks**: the server *already materialises base state* for `CommitValidator`, so the marginal
  cost is canonicalise-and-hash rather than a fresh materialisation.~~ **Measured, and it is not.** Both halves of
  that sentence are true and the conclusion drawn from them was wrong. The base *is* already materialised, and the
  marginal cost *is* canonicalise-and-hash — but canonicalise-and-hash is **4.5× the entire commit critical
  section** on the real dataset (239 ms against 43.7 ms for resolve + validate + append over 30,292 elements).
  "Marginal" described where the cost sits in the call, not how big it is, and the bullet let the first stand in
  for the second. See §6 for the table.
- **And it lands on the commit critical section** — the per-project row every node serialises on. The measured
  rule is that a hot project's ceiling is exactly that row; taxing it taxes every writer of that project. The
  measurement above is what that tax turns out to be: roughly a sixfold reduction in per-project write throughput.
- Adds a stored field, and more of one than assumed: `Version.stateDigest()` delegates to the snapshot, and
  `BinaryVersionCodec` FORMAT_3 writes the digest only when a snapshot exists. A digest on *every* version needs a
  version-level field and FORMAT_4 — so option B did not quietly pay A's storage cost in advance.

### B — Digest only where a snapshot is already materialised · **BUILT**

The snapshot policy already decides where full state exists (`SnapshotPolicy`, per-project interval). Digest
there and nowhere else.

- **No extra materialisation** — the state is already in hand. This bullet used to say *nearly free*, and the
  one below it used to say *no commit-path cost*. Both were wrong, in the same way: having the model in hand
  pays for one of the digest's three phases, and "no extra materialisation" is not "no cost". See
  [§10](#10-where-option-bs-cost-actually-sat) — the canonicalise-and-hash ran inside the project's exclusive
  write lock, and on the real dataset that excluded every reader of the project for ~396 ms per snapshot
  version.
- **Sparser**: drift is detected at the next snapshot rather than the next commit, so a divergence can travel a
  few versions before anyone notices. Since snapshot interval is already a per-project operator dial, detection
  latency becomes tunable by the same knob — which is a coherent story rather than a second one.
- Cost on the commit path, now measured and moved off the critical section rather than assumed absent.

### C — On-demand verification at checkout and update · **BUILT**

No stored digest at all. The server computes one when asked; the client verifies after applying a span.

- **No schema change, no format commitment, no per-commit cost.**
- Cost is paid only by callers who ask, so it can default off and be switched on for a suspect deployment or a
  new client tier — which is where §3 says the value actually is.
- Detection is late and unsystematic.

### D — A hash chain over the operation history · **BUILT**

Fold each committed change package into a running digest; client and server compare chains.

**This does not solve the problem, and it is the attractive wrong answer.** It proves the two sides agree on
*history*, not on *state*. A buggy apply, a transpile divergence, or out-of-band local corruption leaves the
chains identical and the models different — which is precisely the failure mode in question.

> **A history digest is not a state digest.** Two parties that have seen the same operations have not thereby
> been shown to hold the same model; that inference is the thing the checksum exists to stop making.

It is worth building *in addition* — it is cheap, incremental, and catches a genuinely different failure (a
dropped or reordered version in transit). It is not a substitute. **It is now built on exactly those terms**, and
the claim above is a test rather than a paragraph: `HistoryChainTest.aStateDivergenceIsNotCaughtAndThatIsThePoint`
corrupts a replica behind the operation layer and *requires the chains to still agree*, asserting the limit
instead of only documenting it. If that test ever fails, the fold has started depending on state and D has turned
into a slower, worse state digest.

**What it cost, and why that is the interesting number.** Folding is **O(the change package), never O(the
model)** — a commit hashes the operations it already holds, with no resolve and no materialisation. That is the
whole reason D sits on the commit path where option A could not: A measured 4.5× the commit critical section
because a state digest needs the state; D needs only what the commit is already carrying.

**Three design decisions the wire format forced**, each of which looked wrong until the alternative was traced
through:

- **The fold is per operation, not per change package.** The obvious design is one value per commit, and it is
  unimplementable on the client: `UpdateSpan.operations()` is a *flat* list, not grouped by version, so a client
  cannot see where one package ends and the next begins. A per-package chain is one only the server could
  compute — *and a checksum only one side can compute is not a checksum.* Per-operation costs nothing more and
  is strictly finer, catching a reordering within a package too.
- **The log message is not folded in.** It looks like free strength. An update span does not carry `LogMessage`,
  so a chain over it would be one the client could never reproduce.
- **The chain is on the version, not on the snapshot.** A state digest is nested under `hasSnapshot` because
  computing one is expensive; a chain is cheap, so *every* version has one. Storage `FORMAT_4` writes it
  unconditionally, and an older blob decodes to null — meaning *this version predates chains*, never *this
  history is suspect*. Nothing recomputes it on read: that would fold this build's answer and present it as
  recorded at commit, which is the one claim a history checksum must not make about itself.

**How it is used.** `withHistoryChainVerification(sink)`, off by default. The head's chain rides on the update
response beside the head digest, so a verifying client makes no extra call per update; the single call it does
make is a seed — the chain for the version it started at. Seeding from the *head* instead would compare the
server's value against itself, which is why that is refused explicitly. A mismatch reports a
`HistoryChainMismatch`, deliberately not a `DriftReport`: folding them into one type would lose the only
information that makes having both worthwhile — **which of the two questions failed.**

## 6. Recommendation — taken

**B plus C**, with one canonicaliser shared with the torture oracle. This is what was built; §9 records the
shape it took and where it stopped.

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

### The benchmark, run — `CommitPathDigestBenchmarkTest`

That sentence has now been cashed. Opt-in (`-Dvellum.bench=true`, `-Dvellum.bench.large=true` for the real
dataset), mean per-phase milliseconds, 120 versions at snapshot interval 25. **Re-measured 2026-10-15** after the
commit path changed under it — see *The premise moved, and so did two of these numbers* below:

| model | resolve | validate | apply | canonical | hash | **commit** | option A adds |
|---|---|---|---|---|---|---|---|
| synthetic (231 el) | 0.206 | 0.031 | 0.116 | 2.798 | 0.614 | **0.094** | +820% / +3,987% |
| synthetic (1,151 el) | 0.646 | 0.179 | 0.650 | 7.641 | 3.667 | **0.478** | +638% / +2,637% |
| synthetic (5,751 el) | 2.949 | 0.812 | 2.867 | 47.688 | 17.335 | **1.666** | +869% / +4,253% |
| real (30,292 el) | 20.916 | 16.287 | 23.937 | 485.132 | 97.738 | **11.579** | +1,033% / +5,421% |

`commit` is the whole `RepositoryService.commit` critical section — validate from the engine's id index, prepare a
snapshot where one is due, append — not `VersioningEngine.commit`, which only appends. The two percentages are
governed / ungoverned: a governed project resolves and advances the state on **every** commit inside
`enforceConformance`, so option A adds only canonicalise-and-hash to it; an ungoverned project resolves only where
a snapshot is due, so option A must add the **resolve and the apply** as well.

#### The premise moved, and so did two of these numbers

The first run of this benchmark (**2026-10-04**, recorded below) measured a commit path that resolved the base
unconditionally for `CommitValidator`. It no longer does: §14.1's structural check is answered from
`VersioningEngine.elementIdsAt`'s index, and the resolve happens only where the project is governed or a snapshot
is due. `ResolvesPerCommitBenchmarkTest` measures what that is worth — 2 resolves over 30 commits at interval 25
ungoverned, against 31 governed.

Two consequences, and the second was a defect in this note rather than a staleness:

- **`commit` fell by roughly 4x** while every other column rose, because this run is on a slower machine (the
  canonical form went 170 → 485 ms on the real dataset, the hash 68.6 → 97.7). A commit that got ~4x cheaper on a
  machine ~1.4–2.9x slower is the structural change showing through the noise, not a tuning win.
- **The two percentages were computed on the old premise and were wrong in both arms.** The ungoverned increment
  omitted the resolve it must now pay; the governed denominator omitted the resolve it does pay, which overstated
  that arm by about 2x. Both are corrected in the benchmark, which records the expressions it replaced.

| the 2026-10-04 run, for comparison | resolve | validate | apply | canonical | hash | **commit** |
|---|---|---|---|---|---|---|
| synthetic (231 el) | 0.077 | 0.012 | 0.048 | 0.881 | 0.497 | **0.374** |
| synthetic (1,151 el) | 0.292 | 0.049 | 0.239 | 3.900 | 2.381 | **0.971** |
| synthetic (5,751 el) | 1.708 | 0.446 | 1.351 | 19.082 | 12.175 | **3.859** |
| real (30,292 el) | 11.442 | 4.369 | 9.795 | 170.404 | 68.553 | **43.710** |

Its percentages are deliberately not carried across: they were derived the old way, and reproducing them beside
corrected ones would invite exactly the comparison that is invalid.

**The answer is no, and not narrowly — and it got less narrow.** The condition this note set was *negligible*;
canonicalise-and-hash is **583 ms against an 11.6 ms commit** on the real dataset, roughly 50x the thing it would
be added to, where the first run put it at 4.5x of a 43.7 ms commit. The gap widened precisely because the commit
path got cheaper: *removing work from the denominator is a worse outcome for option A than making the numerator
slower would have been.* A digest on every commit would cost a hot project an order-of-magnitude reduction in
write throughput, on exactly the row §3 identifies as the per-project ceiling.

**What the measurement also says, which the argument could not.** Splitting the digest into its three phases
turns "option A is expensive" into something more useful — a statement about *which* part is expensive, and
whether it has to be:

- **Wire encode: ~15%.** The model in a canonical representation. A digest cannot avoid this; it is what a digest
  *is*.
- **Serialising that to text: ~68%.** Materialising an 8.9 MB `String` that is hashed once and discarded. Nothing
  requires the canonical form to exist as a string — a streaming writer feeding the hash directly would remove
  most of this. This is the term worth attacking if A is ever wanted.
- **Hashing: ~17%,** at a steady 87 MB/s. That is `Sha256`, the portable implementation, which exists because
  J2CL does not emulate `MessageDigest` — the browser genuinely needs it. The server does not: the JDK computes
  the identical digest (asserted, not assumed) **2.4× faster**, taking the real dataset's 97.7 ms to 40.0 ms.

The three shares moved between the two runs (12/60/29 → 15/68/17) and the *conclusion did not*: the serialisation
is still the term worth attacking and the encode is still the floor. Worth stating, because a reading that only
survives one machine's split is not a finding about the code.

Even with both fixed, the floor is the encode, and the encode alone is comparable to the commit it would join. So
the conclusion holds — but it now rests on a number, and the number names its own escape route rather than
closing the question by assertion.

### Option A is not the only route to a digest on every version

`SnapshotPolicy.intervalFor` is contractually `>= 1`, and `VersioningEngine.append` snapshots when
`seq % intervalFor(projectId) == 0`. **At interval 1 that is always true**, so every version snapshots — and
every snapshot already carries a digest. A project configured that way reaches option A's coverage through an
existing per-project dial: no new field, no FORMAT_4, no migration.

This note evaluated A as a schema change and never noticed that option B's own dial already arrives at the same
destination. That is worth recording as a gap in the options analysis, not just as a tip.

The natural follow-on assumption — *then interval 1 performs like the option A benchmark* — is wrong, and wrong
in the direction that matters. Measured the same way (`whatEveryVersionCoverageCostsThreeWays`), **re-measured
2026-10-15**:

| model | commit @25 | commit @1 | digest | A = @25 + digest | interval 1 vs A | *was (2026-10-04)* |
|---|---|---|---|---|---|---|
| synthetic (231 el) | 0.370 | 2.882 | 0.885 | 1.255 | 2.30× | *1.21×* |
| synthetic (1,151 el) | 0.452 | 8.850 | 4.827 | 5.279 | 1.68× | *1.16×* |
| synthetic (5,751 el) | 1.237 | 62.938 | 26.722 | 27.960 | 2.25× | *1.11×* |
| real (30,292 el) | 8.634 | 384.807 | 170.633 | 179.267 | **2.15×** | ***1.18×*** |

Both right-hand columns buy the same thing. Interval 1 is the **more** expensive of the two, because it adds a
full snapshot to every commit on top of the digest. Option A stores 71 bytes per version; interval 1 stores the
whole model.

**The reason given for that used to be a double resolve, and no longer is.** This note said `append`
materialised the snapshot *independently* (`resolve(base)`, then apply) rather than sharing the resolve the
critical section had just done for validation. Both halves have moved: the snapshot is now captured *before* the
write lock and handed to `append`, which re-materialises only on the counted fallback where a prepared value does
not fit (`preparedSnapshotFallbacks`); and this arm is ungoverned, so its critical section does not resolve for
validation at all. At interval 1 there is now exactly one resolve per commit and nothing to share it with.

**And the margin moved the opposite way to what that correction predicts**, which is why the table was re-run
rather than reasoned about: interval 1 went from 1.18× option A to **2.15×** on the real dataset. Losing a double
resolve should have made interval 1 relatively cheaper. It did not, because the same change removed the
*unconditional* resolve from the `commit @25` column — at interval 25 an ungoverned project now resolves on 5
versions in 121 rather than all of them — and that shrank option A's own baseline by more than it shrank interval
1's. *A ratio has two ends, and an improvement at the end nobody was watching moves it the other way.*

One term does move the other way: at interval 1 the base is always a snapshot, so `resolve` never replays. That
makes the digest's *share* of a commit look better while the commit itself gets slower — **the ratio improving
and the system degrading are the same event**, which is why the table reports absolute milliseconds beside it.

So if an application ever does want a digest on every version, interval 1 is the route that needs no code and
option A is the cheaper one — the reverse of how the two were ranked when this note was written.

> **Caveat on the absolute numbers.** `commit @25` for the real dataset measures 22.5 ms here and 43.7 ms in the
> table above — the same quantity, a 1.9× spread across two JVM runs, most likely heap state, since each model is
> built after the previous ones have filled the heap. The *conclusions* are insensitive to it (the digest is 5–11×
> the commit either way), but no single absolute figure here should be quoted to two significant figures.

### Triggering the check on a digest existing, rather than on asking whether one does

Option B stores a digest where a snapshot lands, so most versions have none — and the natural reading of that is
that a client must poll version by version to find the ones it can verify against. It does not: `VersionSummary`
already carries `hasSnapshot` and `stateDigest` on every row `history()` returns. The map was always available;
it was just never on the path that needed it.

**The real cost was elsewhere, and it was worse.** `stateDigest` cannot answer "no". It returns the stored digest
where option B put one and otherwise *resolves the whole model and digests it* — the ~240 ms measured in §6. The
client's automatic post-update check called it on every update, and most heads are not snapshots, so the check
nobody watches was buying a full server-side materialisation per update, per client. The browser's documented
`unverified` outcome ("the server returns null where option B stored none") was unreachable for the same reason:
nothing on the server ever returns null.

Two changes, and the split between them is the point:

- **`storedDigest`** — the cheap question, as `?stored=true` on the existing route (a query parameter, not a new
  route: same question about the same thing at two prices). Null means *no digest is stored*, which is ordinary,
  as distinct from the interface default's `UnsupportedOperationException`, which means *this endpoint cannot
  answer*. The default is unchanged, so no existing caller's verification silently weakens.
- **`UpdateSpan.headDigest`** — the head's stored digest, riding along with the span. Free exactly when option B
  already paid: the server has just looked that version up. Carried on the up-to-date answer too, which closes a
  gap that had nothing to do with cost — `update()` returns early when the head has not moved, *before* the drift
  check, so an idle client polling an unchanged project verified nothing, indefinitely. That is the replica whose
  state has had the longest to rot with nothing overwriting it.

**The client keeps its old guarantee unless it asks not to.** `withDriftDetection` still verifies after every
update, now using the pushed digest when one arrived (a round trip saved, and on a non-snapshot head a resolve
saved) and falling back to the pull when none did. `withOpportunisticDriftDetection` is the new, weaker mode:
check whenever it is free, never pay. Making the cheap behaviour the default would have converted every existing
deployment's "checked after every update" into "checked occasionally" without anyone choosing it.

> **A check that quietly stopped running is indistinguishable from one that keeps passing.** That is why the
> cheaper guarantee is a second method rather than a better default — and why the test that matters most here is
> the one asserting the *old* mode still fires when no digest was pushed.

The up-to-date path is the one exception, and deliberately: it verifies only when free, in both modes. Turning an
idle poll into a server-side resolve would be a cost nobody asked for in exchange for a check nobody requested.

**Both update overloads check.** `update(HeadlessMergePolicy)` had no drift check on any of its three outcomes, so
a client routed through it was unverified on paths where the plain `update()` would have verified — *which
overload a caller picks is a statement about how conflicts should be handled, not about whether its replica is
checked*, and nothing made that difference visible. All three outcomes now check, and the merged one needs no
special handling: a rebase leaves the merged operations pending, and the check declines while edits are pending.

### What a drift check compares, and the two wrong answers before the right one

A digest check asks whether this workspace's **base state** matches what the server says that version is. The
code compared the **working copy** — the base *plus* whatever the user has recorded and not yet committed — so
two entirely healthy situations were reported as corruption: an ordinary uncommitted edit (the user's unsaved
draft, named back to them as a divergence) and every successful merge (after a rebase the working copy is head
plus the merged local edits, and is *meant* to differ).

The first fix declined the comparison whenever edits were pending. It removed the false alarms and took the
detector with them: a client holding a draft open — the normal condition of an editor — was never checked at all.

> **Suppressing a check that lies is not the same as making it tell the truth**, and the gap between the two is
> exactly the population the feature exists to protect.

The real fix reconstructs the base state by undoing the pending operations on a copy, using the `reverse()`
cancellation contract every operation already owes. The comparison is then meaningful in every state, and the
case that decides it is the one no previous arrangement could see: **a corrupted replica held by a client that
also has uncommitted work**. Comparing the working copy reported that — and reported a healthy client the same
way; declining reported nothing — including for a client that was genuinely corrupt. Only the two answers
together separate a detector from a coin.

The cost is one model copy, paid only when something is pending; with a clean workspace the working copy already
*is* the base state and is used directly, which is the case the automatic checks hit.

> **A detector is characterised by the pair of answers it gives, never by either one alone.**

### The diagnostic gap: a next step nobody could take

EMFStore's checksum errors are the reason this feature exists, and the complaint about them was never that the
check was wrong — it was that *a checksum failed and nothing would tell you where*. `ProjectDigest.differences`
answers that, and `DriftReport` carries it, and `DriftDetectedException`'s message **is** the full element-level
detail. That much was already true.

Two places it was not.

**The report named a step the product did not provide.** When the element comparison finds nothing — the digests
disagree for a reason element-level diffing cannot see — `detail()` said to "compare `ProjectDigest.canonicalForm`
on both sides". There was no route to the *server's* side of that comparison. The original complaint, reproduced
inside the feature built to answer it, in precisely the case where the cheap explanation had already run out.
`RepositoryEndpoint.canonicalForm` now exists (`GET /projects/{id}/canonicalForm?version=`), gated on READ like a
checkout because the canonical form **is** the model as text, not a lossy function of it.

**And the whole diagnostic path assumed a running client that could still reach the server.** A support engineer
holding a customer's exported model had no route to either question. The admin CLI now has `digest`, `canonical`
(to stdout or a file — it is megabytes) and `diff <project> <from> <to>`, wired through `AdminControlApi` like
every other operator capability: absent a repository the commands refuse **by name**, because an empty diff reads
as "the versions agree", which is the false negative this whole area is arranged against.

> **A failure report that names a next step is making a claim about the product, and it is the kind of claim that
> rots silently.** Rename the route and the message keeps printing, still confident, now pointing at nothing. So
> `StateInspectionRoutesTest` parses the route and the CLI verb *out of the message* and exercises them, rather
> than writing them down a second time where both copies could go stale together. Falsified: renaming the route
> fails the test by name.

## 7. What a mismatch does

EMFStore exposes a policy seam (`ESChecksumErrorHandler`: ignore / log / cancel / autocorrect). Vellum now has
the same, and a better repair path than EMFStore does:

> **Base state and pending edits are separate.** So the repair for a corrupt base is *re-checkout the base and
> replay the pending log* — which discards the corruption and loses no uncommitted work. EMFStore's
> autocorrect-by-re-checkout is lossier because it has less separation to work with.

The policy seam should distinguish at least:

| Policy | For | Built as |
|---|---|---|
| Log | Production default while confidence is being established | `DriftAction.LOG` |
| Refuse | A deployment that would rather stop than propagate | `DriftAction.REFUSE` → `DriftDetectedException` |
| Repair: re-checkout base, replay pending | The interesting one, and the one Vellum can offer | `DriftAction.REPAIR` |

There is deliberately **no `IGNORE`**. Ignoring drift is *not installing a policy*, which is the default, and it
is a different state from installing one that discards the answer: the first says nobody is looking, the second
says somebody looked and threw the result away. A deployment should be able to tell those apart about itself.

And a mismatch report is only useful if it says **what** differs. A boolean tells an operator their model is
wrong and nothing else; the canonicaliser makes an element-level first-difference cheap to produce, and that is
what belongs in the error.

## 8. Scope decisions, made explicitly

A digest that excludes something is a checksum with a blind spot — which is fine, and only fine if it is written
down. Decided, and recorded in `ProjectDigest`'s javadoc where somebody changing it will read them:

- **Reserved structure — in.** It is model content. Note the consequence rather than hiding it: a
  reserved-structure edit moves the digest even though no user made it.
- **Attachment bytes — out.** The `File` node's hash is model content and is digested with the rest of its
  element; the bytes it points at are not. A client that never opened an attachment still holds a correct model.
- **Tags — out.** Server-side, movable, not part of the versioned graph.
- **Branch heads — out.** The digest is of a state at a version, not of a project's shape.
- **A value's Java type — in**, which was not on the original list and had to be decided. `WireCodec` tags each
  value so its exact type round-trips on both transports, so `Integer 1` and `Long 1` are different content and
  two honest replicas never disagree about which they hold. Had either transport widened types, this strictness
  would have produced false drift instead — so it is pinned by a test rather than left as a property nobody
  stated.

## 9. What shipped, and what it cost

`ProjectDigest` in `repository-core` is the one canonicaliser. It is built on `WireCodec.encodeProject` rather
than walking the model directly, which was not the original plan and is better than it: the hard part of "what is
this value?" is already solved there and already tested, with a **kind tag so a value's exact Java type
round-trips** on both transports. A second answer to that question is the thing that drifts, and this feature
exists to detect drift — reproducing it inside the detector would have been a poor start.

**B.** The versioning engine attaches the digest at every snapshot capture; `Version.stateDigest()` and
`VersionSummary.stateDigest` carry it; the version codec gained `FORMAT_3`, which is `FORMAT_2`'s framing plus one
field, still reading every older format. The commit path is untouched — the state was already in hand.

> **The digest was originally computed inside `Snapshot.of`, and the browser build refused it.** That placement
> was the better invariant — a snapshot that cannot exist without a digest beats one a caller must remember to
> attach — and it is unavailable: `Snapshot` is copied into the browser closure and transpiled, and J2CL has no
> `MessageDigest`. `BrowserSourceClosureTest` failed the moment the import appeared. So the invariant moved to the
> engine rather than being abandoned, and is asserted there. **§4's parity obligation is not a future concern; it
> is already a constraint on where this code can live**, and it arrived as a build failure rather than as a
> paragraph.

**C.** `RepositoryEndpoint.stateDigest` computes on demand, returning the stored value where B already paid for
it. `SynchronizationController.withDriftDetection(policy)` verifies after `update`, and `verifyNoDrift()` is public
so the same check can run after a checkout, which this class does not perform.

**The oracle uses the shipped canonicaliser.** `ConvergenceOracle` now asserts digest equality, with
`InMemoryProject` value equality kept as a *cross-examination* rather than the primary check: two definitions of
"the same model" run over the same pair on every torture run, and a disagreement between them is a finding.

### Three things worth knowing

**The endpoint methods throw rather than returning empty.** "This endpoint cannot compute a digest" and "this
version digests to nothing" are different facts, and an `Optional` collapses them — after which drift detection is
switched on, verifies nothing, and reports success. A check that does not run must not look like a check that
found nothing wrong.

**`FORMAT_2` blobs upgraded to `FORMAT_3` gain the format and not the digest.** Recomputing during the upgrade
would look like a free improvement and would be a different lie: it would digest state as *this* build
canonicalises it and store it as though it had been taken at capture. That is precisely the claim a drift detector
must not make about itself.

**The canonical form is pinned by a golden test.** It is produced by the shared `Json` writer, so a change to
number formatting or string escaping anywhere would silently change every digest and make unchanged history
report drift. `ProjectDigestTest.theCanonicalFormIsPinned` spells out the whole string so that fails loudly
instead, naming the compatibility surface §4 warns about.

### Closed since

The three browser items this section recorded as owed are done. They are kept here rather than deleted, because
the order they closed in is the interesting part: the *canonical form* had to be made portable before the hash
was worth writing, and the hash had to exist before the browser could be asked to verify anything.

- **The transpiled engine produces an identical digest.** `Sha256` is pure 32-bit integer arithmetic with its own
  UTF-8 encoder — SHA-256 is defined over 32-bit words, so the algorithm's natural type is also the portable one —
  pinned to published FIPS 180-4 vectors *and* cross-examined against `MessageDigest`. `ProjectDigest` joined the
  browser closure with it, and the gate reports **`state-digest parity: 32/32 fixtures digest to the Java
  value`** on every run. Getting there first required fixing the canonical form itself: eleven of the thirteen
  `WireCodec` value kinds had never crossed the boundary, and **three were broken** — `d` and `l` rendered
  differently in the two runtimes, and `t` could not be decoded in the browser at all. See
  [the browser digest](the-browser-digest.md).
- **The browser client verifies.** `RepositoryEndpoint.stateDigest` is reachable from the browser,
  `WorkspaceHost.verifyAgainstServer` compares, and the `ClientRouteParityTest.KNOWN_GAPS` entry is gone — that
  list is asserted in both directions, so naming a route that is now reached fails the test. The result is
  three-valued on purpose: `unverified` (the server holds no digest for this version, which option B makes the
  *common* case) is **not** a variant of `agreed`, because a check that did not run must not look like a check
  that found nothing wrong. It digests the **base** state rather than the working project, since the working
  project carries uncommitted edits the server has never seen.
- **The browser oracle is now cross-examined rather than merely duplicated.** It is still a second
  implementation, and that is now a decision rather than a debt: `ProjectDigest` is the authority, and the oracle
  exists because *a divergence report has to be readable*, where a digest mismatch says only that two
  64-character strings differ. A fifth parity stage runs both over the cross-order corpus and fails when they
  disagree. **The first time it ran, they did** — the oracle compared id, attributes, references, multiAttributes
  and featureMaps, omitting element `type` and `maps`, so two replicas whose elements had different types were
  reported as *equal* by the two tiers whose entire job is to notice a divergence. That is the dangerous
  direction, and it is the argument for holding two definitions together rather than merging them: *two
  definitions of "the same model" disagreeing is itself a finding.*

### Still owed

- ~~**Option A is still not built, and still should not be** until a measurement shows the commit-path cost is
  negligible against the per-project ceiling. That is a benchmark, not an argument.~~ **Done — and it answered
  no.** `CommitPathDigestBenchmarkTest` puts the digest at ~50× the commit critical section on the real dataset
  (4.5× when first run, against a commit that then resolved unconditionally);
  §6 carries the table and the phase split. Option A stays unbuilt, now on a measurement rather than a position.
  What is owed *instead* is smaller and conditional: if an application ever wants A badly enough to pay for it,
  the two terms to attack are the 60% spent materialising the canonical form as a string (stream it into the
  hash) and the 29% spent in the portable `Sha256` (the server can use `MessageDigest` for 4×). Neither is worth
  building speculatively.
- ~~**Option D remains worth building separately.** It catches a genuinely different failure — a dropped or
  reordered version in transit — and is not a substitute for any of this.~~ **Built.** See §5 D. It is not a
  substitute for any of this, and that is now asserted by a test that requires a state divergence to go
  *unnoticed* by the chain.

## 10. Where option B's cost actually sat

Option B shipped described as free, and §5 said so twice. The question neither bullet asked is the one that
decides whether a placement is acceptable: **who is blocked while the digest is computed, and for how long.**

`VersioningEngine.append` computed `ProjectDigest.of(state)` inside the per-project **exclusive write lock**.
So at every snapshot version, every checkout, update, history walk and resolve of that project waited for a
canonicalise-and-hash. That is invisible to a throughput measurement — the commits are not slower in aggregate —
and invisible to every test in the tree, because no test had a reader watching a writer.

### Measured — `CommitLockHoldBenchmarkTest`

The probe is the cheapest read in the engine, `versionCount`: it takes the read lock and then does almost
nothing, so its latency is very nearly the exclusion itself. Interval 5, 22 commits, so four snapshot commits
per run.

| Model | Digest | Reader stall, in-lock | Reader stall, prepared |
|---|---|---|---|
| synthetic, 231 el | 1.70 ms | 2.14 ms | **0.14 ms** |
| synthetic, 1,151 el | 11.12 ms | 10.34 ms | **0.18 ms** |
| synthetic, 5,751 el | 59.03 ms | 58.78 ms | **0.17 ms** |
| **real, 30,292 el** | **396.29 ms** | **396.64 ms** | **0.38 ms** |

Two readings, not one. The in-lock stall **tracks the digest** — on the real dataset to within 0.1% — which is
the mechanism identifying itself rather than a correlation. And the prepared stall is **flat** while the model
grows 130×, which is what "the work is no longer inside the lock" looks like as a number; a mere optimisation
would have scaled.

### The change: capture and digest before taking the lock

`VersioningEngine.prepareSnapshot(project, branch, base, baseState, changePackage)` captures the snapshot the
commit will store and digests it, outside the lock. `RepositoryService.commit` calls it with the base state it
has **already resolved for validation**, after validation passes — a commit about to be refused should not pay
for a snapshot. `append` then uses the prepared value only if it still describes the commit being appended
(project, branch, base and sequence all match), and otherwise recaptures in-lock and counts the fallback.

This is sound because a snapshot's state is a pure function of (base state, change package) and its digest a
pure function of that state. Neither reads anything a concurrent commit could change, so **mutual exclusion
buys them nothing**. Two details are load-bearing:

- **The identity is carried with the snapshot, not just the snapshot.** A prepared value is right for exactly
  one commit. `resolve` materialises from the nearest ancestor snapshot, so storing a stale snapshot does not
  merely mislabel a digest — it becomes *what the server serves as that version's state*, with an intervening
  commit's edits silently dropped. The check is in `append` rather than left to callers.
- **Only the engine can mint one.** `PreparedSnapshot`'s constructor is private and `prepareSnapshot` is its
  only producer, which keeps "the digest describes the state stored beside it" a property of one call site. A
  caller able to assemble one could pair any state with any digest, and a digest that lies is worse than none:
  it makes a corrupt version *certify itself* to every client that verifies against it.

### What it does not do

**The cost is relocated, not removed.** The writer still pays it, and the prepared path does slightly *more*
total work, since it resolves the base itself rather than reusing the resolve the engine was going to do
anyway. Callers inside a per-project commit coordinator still serialise their own writes behind it. What stops
paying is every reader of the project — which is the availability quantity, and the reason a benchmark
reporting only total time would have called this change a regression.

**The race it creates is real and bounded.** Preparation reads the sequence, releases the lock, and something
else may append before the commit does. Only a commit that *lands on* a snapshot version can be affected —
at the default interval, one in five of the commits that lose the race — and the identity check turns that
into a slow path rather than a wrong answer.
