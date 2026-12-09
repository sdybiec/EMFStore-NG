# The browser torture tiers

*For anyone deciding what the browser client's correctness evidence actually covers, and for anyone adding to
it.*

[The SPA torture design note](spa-offline-torture-test-harness.md) chose the shape: four tiers, W0 through multi-process,
and a build order. This is the companion for the tiers that now exist — what each one can see that no other can,
what the whole apparatus still does not do, and two findings from building it that generalise well past the
browser.

---

## 1. The fact the whole exercise turns on

The SPA's merge, conflict and algebra engine **is** the Java engine. `Merger`, `ProjectSpace` and
`SynchronizationController` are transpiled by J2CL, and a parity gate proves the transpiled engine reproduces the
server-validated Java merger across golden fixtures, through every runtime layer — **by value on all five runners,
and by text on the first**. This said *byte-for-byte*, which no runner enforced until
[the browser digest](the-browser-digest.md) §6 found that out.

So "apply the torture tests to the SPA" is not re-deriving merge correctness in a browser. That would mostly
re-test J2CL fidelity, which the parity gate already covers. It is torturing everything **wrapped around** the
shared engine, which is exactly what the Java harness cannot reach:

- async persistence — IndexedDB snapshots and an OPFS pending log, in place of in-memory and file stores;
- the Web Worker RPC boundary and Web Locks — one writer per workspace, across tabs;
- the host orchestration, including the crash-recovery reopen that replays the pending log onto the snapshot;
- the `fetch` transport;
- crash and recovery realised as worker termination and tab reload, and **multi-tab contention** — the browser's
  real "concurrency on one machine".

> Every tier below exists because of one line in that list. A tier that does not reach a new item on it is not
> earning its runtime.

## 2. Three tiers, and what each alone can see

| Tier | Substrate | Sees what nothing else does | In CI |
|---|---|---|---|
| **engine-soak** | Node. N host actors over in-memory stores and a fake endpoint, driving the **real transpiled engine** | The deep oracles, deterministically — and therefore shrinking | `transpiled-engine`, 59 scenarios, 36 s |
| **browser-storage** | Real Chromium: OPFS, IndexedDB, Workers, Web Locks, one live server, users as isolated **contexts** | Cross-tab shared-store recovery, and the writer-lock identity that has no Java analog | `browser-e2e`, ~8 s |
| **multi-process** | A **separate Chromium process** per user against one live server | Genuine OS-level concurrency and process isolation; attachments; presence staged as a real process death | `browser-e2e`, ~6 s |

The split is not a fidelity ladder with engine-soak at the bottom. engine-soak is the only tier where a failure is *deterministic*,
and that is what makes it the most useful of the three when something goes wrong (§5). browser-storage and multi-process are the only
tiers where a failure can be about the browser at all.

the multi-process tier's uniqueness is worth stating precisely, because "more browsers" undersells it. the browser-storage tier's users are contexts inside
one Chromium — shared process, shared event loop, partitioned storage. the multi-process tier's are separate OS processes sharing
nothing but the server. **Presence is the property that needs the difference**: each peer holds its own WebSocket
in its own process, so a peer leaving can be staged as a real process death rather than a polite close.

## 3. What engine-soak runs, and why it is not "the easy tier"

Nineteen seeded scenarios by default — clean convergence, deep divergence, high contention, adversarial, crash,
adversarial-plus-crash — and forty more under `--soak`, for 59.

```sh
mvn -q -Pweb-engine-mergecore -pl vellum-engine-mergecore package -DskipTests   # once
node vellum-client-web/torture/engine-soak.mjs --soak
node vellum-client-web/torture/engine-soak.mjs --selftest-shrink
```

Determinism is engineered rather than hoped for: a `mulberry32` PRNG, never `Math.random` or `Date`, fixed
element ids, and the transpiled engine preserving Java's map ordering. A given seed produces identical output
across runs.

Its server is not a stub that says yes. It has a linear version chain, real optimistic-commit semantics, and a
`commit` that rejects **both** a stale base *and* a change package that would dangle a reference or duplicate a
target at head. That second rejection makes the referential-integrity guarantee hold **at every commit**, not
only at the converged head — and it means a rejection is a statement about the *client*: a well-behaved client
never produces one.

The oracle mirrors the Java one layer for layer — convergence to the serial-replay head, referential integrity,
reference uniqueness, serial replay, reverse cancellation, INV-1, the algebra axiom, detector self-agreement, and
well-formedness at every accepted version (since 2026-12-09, the counterpart of the Java `WellFormedness` check) —
and the algebra and detector layers drive the transpiled bundle **directly** over the real operations the run produced, through
`applyOps` / `reverseOps` / `conflictSeverity`. So those checks run the same operation algebra and conflict
detector the server validates, transpiled to JS.

### Two mid-commit crash scenarios, and why they are two

The server accepts the commit and the ack is lost — a tab reload, a worker death, a dropped connection mid-RPC.
On reopen the durable pending still sits at the old base while the head has already advanced by that very commit.
Recovery must be exactly-once, and **how** it gets there depends on the operation:

- **An idempotent op** (an attribute set) is handled by the algebra: reconciling recognises the pending is already
  in head and converges without re-committing. Building this found a real engine gap — the merge's rerecord left
  a single-valued no-op in the merged pending, which re-committed as a redundant empty version. Fixed by
  extending the normaliser's no-op elision, in the shared merge core, so desktop and CLI gained it too.
- **A non-idempotent op** — a bag (non-unique) multi-valued add — cannot be deduped by the algebra at all, because
  re-applying it legitimately appends again; that is correct for two *different* actors. Exactly-once here comes
  only from the durable commit token, and recovery must **commit first rather than update first**, so the token
  dedups before any local re-merge could double-apply.

One mechanism cannot cover both cases, which is the whole reason there are two scenarios rather than one with a
parameter.

## 4. Semantic equality, and the discipline of not over-fixing

Convergence is asserted as **semantic value equality**, not byte equality. The wire model's feature-keyed maps are
unordered, so key *insertion* order is legitimately apply-order-dependent: an actor that applied ops in one
interleaving and a serial replay that applied them in version order can serialise the same element's references
as `{link,refs}` versus `{refs,link}`. Identical models, different bytes. The first oracle compared bytes and
reported those as divergences.

The fix sorts object keys recursively and treats the element list as an identity set — **while preserving
value-array order**, because a multi-valued attribute or reference *list* is indexed, its converged order is a
merge guarantee, and these checks are among the few things that would notice two replicas settling on different
orders.

> The tempting one-line fix — canonicalise everything — would have discarded a real result and never said so. On
> the cross-process scenario both replicas hold the same non-obvious list order; sorting would have made that
> unobservable. **The fix for a too-strict oracle has to be as narrow as the thing that was wrong with it.**

That definition now lives in one shared module for browser-storage and multi-process. It had to: both tiers previously answered the same
question with a local `JSON.stringify`, and the two had already drifted — one compared two attributes, the other
whole elements, and neither canonicalised anything. One definition means a weakness found in one tier cannot
survive in the other.

There is a corollary worth carrying about the wire format itself: the merge-algebra parity gate *does* compare
bytes, and only holds because its fixtures do not exercise cross-order feature insertion. That is a latent
brittleness as that corpus grows.

## 5. Reading a failure — and why engine-soak is where you take it

engine-soak captures a run as its spec plus its generated steps, and a captured plan **replays without consuming any
randomness** — the intents are already fixed in the steps, and the oracle is pure. So replaying a plan is a
stable pass/fail predicate, and a classic delta-debugger (`ddmin`) removes steps while the run still fails,
converging on a minimal reproducer that is itself a runnable regression fixture.

That is the architectural payoff of having a deterministic tier at all: **a non-deterministic failure in browser-storage or multi-process
is shrunk by capturing its seed and plan and replaying it in engine-soak.** The tier that cannot see browser bugs is the
tier where you go to understand one.

`--selftest-shrink` holds the shrinker to that claim without waiting for a real regression. It plants a known
fault — a reference edit pointing at a non-existent element, which the rejecting server must refuse — sweeps
seeds in a fixed order for the first failing plan, shrinks it, and asserts the minimal plan still fails, is far
smaller, and is deterministic across two shrinks. A ~70-step plan reduces to a **single** orphan-reference edit.

> A debugging aid with no passing self-test is a claim, not a tool — and this one is only ever reached when
> something has already gone wrong.

## 6. Two anti-vacuity findings that generalise

Both are about a suite that was passing, truthfully, while covering less than its summary line implied.

### The claims were true, and they were about two thirds of the operations

engine-soak ran for its whole life emitting **four operation families of six**. The feature-map family was never generated
at all; the multi-attribute family appeared only inside one hand-written scenario. Meanwhile the summary line
claimed the accepted history was serial-replay-, reverse-cancellation-, INV-1-, algebra- and detector-sound,
without qualification.

> All five claims were true. All five were about two thirds of the operation set.

The suite now asserts which families actually reached the oracles — **across the suite**, not per scenario, and
the distinction is deliberate. Which families a single seeded run emits is a property of that interleaving; two
of the nineteen fixed seeds genuinely do not reach every family, and raising the generator's probabilities until
they happened to would be fitting the workload to the seed list rather than verifying anything. The suite-wide
union is deterministic given fixed seeds, so it is a real assertion rather than a softened one, and the
per-scenario counts print beside it so a future narrowing stays visible.

The same defect had a second instance one tier up: the multi-process tier's cross-process scenario passed for months while exercising
one family in six through the browser stack, so cross-process convergence was *proven* for scalar attribute
writes and *assumed* for everything a real editor does. Each family's clause was then falsified by dropping its
operation and confirming that check, and only that check, went red.

### And a third instance, in the word "six" itself

Both fixes above were stated against a set of six families, and **the set was wrong**. `WireCodec` encodes
**eleven**: those six plus `map`, `moveAttr`, `moveFeatureMap`, `moveRef` and `composite`. So the engine-soak tier's constant was
`OP_FAMILIES`, documented as *"the six operation families the engine defines"*, and its summary line read *"a
committed workload spanning all 6 operation families (asserted, not assumed)"* — asserted, not assumed, and a
breadth claim over 6 of 11 that read as exhaustive because of the word *all*. the browser-storage tier's oracle carried the identical
claim under a constant called `ALL_FAMILIES`.

The two tiers were fixed differently, on purpose:

- **browser-storage and multi-process were widened.** Their scenarios now build change packages from all eleven families — in the browser-storage tier's
  convergence, cross-tab recovery and branch-isolation checks, and in the multi-process tier's per-process edits on both trunk and a
  non-default branch. **browser-storage 40/40, multi-process 22/22**, and under `--soak` **browser-storage 52/52, multi-process 22/22** (later 42/42 and 55/55
  once element-keyed maps joined them). Two construction details
  carry the weight: every indexed feature holds two values, because *a move over a one-entry feature is a no-op
  that still reports as driven*; and every actor edits a disjoint feature, because two actors writing one indexed
  feature converge by merge policy, which would make the assertion a test of the policy instead of the families.
- **engine-soak was renamed first**, to `GENERATED_FAMILIES`, and widened afterwards. Doing it in that order is the point:
  a rename makes the missing half visible while it is still missing, where a widening under the old name would
  have gone from one true-sounding claim straight to another with nothing in between to say which you were
  reading. The generator now emits eleven of them too — **19/19 base, 59/59 soak.**

> **A constant called `ALL_` is a completeness claim, and it should be one or be called something else.** Renaming
> is the cheap half and it is not the fix; it is what keeps the missing half visible while the fix is owed.

#### The widening shipped with the browser-storage tier's soak red, because the soak was not run

browser-storage has **two** workloads: the always-on checks, and a separate builder behind `--soak`. Widening the first and
the `DRIVEN_FAMILIES` constant left the second building six-family packages against an assertion that now
compares against eleven — so `SOAK: the parked round-1 package spanned the six families these tiers drive` was
failing, with its label still saying *six*. Nothing caught it for two commits, because the base tier was run and
the soak was not, and `40/40 ✓` is what a half-widened tier looks like from the outside.

> The assertion did its job perfectly: it was written to notice exactly this, and it noticed. **A check can be
> correct, red, and invisible at the same time** — the gap was in what was executed, not in what was asserted.

The soak workload now carries those eleven, and the two families that add nothing needed oracles of their own:
`map` is additive with a fresh key per round, so it takes the same exactly-R form as the lists; the three move
families each reorder their own per-round seeded pair, so the oracle is that all R reorderings survived. The
floor moved with the suite — 34→40→42 and 43→52→55 — and the stale value is worth noting for how it failed: it still
caught the case it was written for (a `--soak` that does not take effect lands on 40, under the old 43), but its
margin had become slack worth 9 clauses. *A floor is a claim about the size of the suite, so it goes stale
exactly when the suite grows.*

#### And a fourth instance, which the rename was built to make cheap

The engine gained a twelfth family. `ReparentOperation` names a move between containers as one operation, so two
actors moving one child can be paired by the conflict detector — and none of the tiers above generate one. Every
sentence that said *all eleven* became a breadth claim over 11 of 12, in the same shape as the word *six*, and
nothing went red: a coverage assertion compares a run against a declared list, and both numbers were still 11.

This is what the rename was for, and it worked as intended. `GENERATED_FAMILIES` and `DRIVEN_FAMILIES` are named
for the workload, so neither constant became a lie — only the surrounding prose, which is the cheap half to fix.
The costly half is that **no check noticed**, because a list compared against itself cannot. So engine-soak's
denominator is no longer written down: it is read off `WireCodec.decodeOp`'s switch, which is the closed set of
tags the engine can decode. The summary line now prints a fraction the codec controls, and the next family the
engine gains turns `11 of 12` into `11 of 13` on the next run, with no edit and nobody having to remember.

> A coverage list can only tell you the workload narrowed. Whether the *engine* widened underneath it is a
> different question, and it needs a number from somewhere the workload does not control.

The browser tiers' own claims were corrected to name what they do not drive, and were not widened: driving a
reparent means teaching a scenario to move an element between containers while keeping the containment forest's
invariants across the move. That is a workload change, not a list entry, and it is owed rather than done.

#### Widening engine-soak needed a change to the model, not to the probabilities

The three move families reached the oracles in **2–3 of 19** scenarios on the first widened run, because every
indexed feature started empty and `moveWithin` returns `null` — emitting nothing — for a list of fewer than two
entries. Raising their roll probability would have bought more *attempts* at a list still too short. What fixed
it was seeding the genesis model with two entries in every indexed feature, after which they reach **13–16 of
19**. Seeding is also what makes a move meaningful under contention, which is the only kind this tier is for: two
actors can reorder a list that exists at the shared base; they cannot both reorder one that one of them is still
creating.

Each of the five new families was falsified by dropping its generation and confirming the coverage assertion
names that family and only that family. One existing oracle had to change with the model: the token-crash
scenario asserted `tags.length !== 1`, which was really an assertion about genesis and went red the moment
genesis seeded the indexed features — reporting a double-apply that had not happened. It now counts occurrences
of the added value, which is what the scenario means and is immune to the baseline moving.

#### And the soak overturned a measurement the base run had already settled

The adversarial workload now writes **victim-valued keyed-map entries**, which put a long-standing comment to
the test: keyed maps went unscrubbed in the harness's delete path *only because nothing produced one*, and the
comment promised that a future generator producing them would fail loudly rather than pass silently.

A scrub was written, and then the 19 base scenarios were run with it and without it. Fourteen committed packages
carried a ref-valued map entry, nine deletes were committed against a head already holding one, and **zero
states dangled either way**. Zero-either-way reads as unfalsifiable code, so the scrub came out — and the removal
survived exactly as long as it took to run `--soak`, where three of the forty extra scenarios died naming the
exact edge: `server rejected an invalid change package (e0.index map value references absent victim-0)`.

> **A measurement over a workload is a claim about that workload.** "Removing it changed no outcome" was true of
> the 19 base scenarios and false of the suite, and from inside the smaller run the two are indistinguishable.
> Telling them apart is what the wider workload is *for*.

What clears the edge in the easy cases is the **merge** path — a rebased package carries the `map … newValue:
null` the merger re-recorded — and the soak's longer divergences produce deletes that never take it. Two facts
sit either side of that. Raw `applyOps` of a bare `createDelete` does **not** remove an inbound keyed-map edge,
measured directly against the bundle, so the client really is responsible for the scrub. And the production
client, `ApiChangeRecorder.delete`, has scrubbed keyed maps (key *and* value) since the feature-map omission was
fixed — so this was never a production defect. **The harness's simulated client was simply less well-behaved
than the real one**, which is its own kind of finding: a simulation that models a *worse* client than production
makes every oracle above it weaker, and nothing says so.

#### The same promise, made a second time, and this one was false

The scrub carried a new version of the old sentence: keys went unscrubbed *only because the generator never
produces an element-valued key*, and the referential-integrity oracle "checks both, so a generator that starts
producing them fails loudly rather than passing silently". The generator now produces them — a map keyed by a
victim, in its own `byElement` feature — and **the promise did not hold.**

19/19 base and 59/59 soak stayed green, over **177** committed element-keyed entries at base scale and **2,218**
under soak, **two of them dangling**: a map key pointing at an element the same package deleted, accepted by the
simulated server, which validates with that very oracle.

The clause could not fire. A map **value** is a `MapValue` — `{ref:"<id>"}` — and a map **key** is a tagged
*value* — `{k:"ref", v:"<id>"}` — because `WireCodec` encodes a key with `encodeValue`, where an element id is
just the `ref` kind. The oracle read `entry.key.ref` for both. **Two edge kinds, two shapes, one reader**, so
the check written to catch a dangling key was structurally incapable of seeing one.

Reading the key's real shape turns those two into named failures
(`e2.byElement map key references absent victim-0`); scrubbing keys as well as values on delete turns them green
again. Both halves were falsified separately — drop the key branch of the scrub and the same two scenarios go
red by name.

> The third injection is the one that explains the whole history. **Revert the oracle to the broken shape but
> keep the scrub, and the suite is green.** A wrong check is observable only where the defect it looks for
> actually occurs, so a codebase that never produces that defect preserves the wrong check indefinitely — and
> the check reads as rigorous the entire time.

Production was never wrong here either: `ApiChangeRecorder.inboundMapEntries` matches `viaKey || viaValue`, and
the Java `ReferentialIntegrityConstraint` tests `getKey() instanceof ModelElementId`. Both halves of this finding
are about the simulation, which is the second time in two turns that the harness modelled a client and an oracle
weaker than the ones it stands in for.

#### The same key shape then went through browser-storage and multi-process

Every `map` op the browser tiers drove used a **string** key, so the shape that distinguishes a map key from a
map value had crossed the browser boundary in no tier at all. It does now, in every scenario both tiers run:
the browser-storage tier's convergence check (A), its cross-tab recovery check (B), its branch-isolation check (D) and its soak; the multi-process tier's
trunk and branch contention, per process. **browser-storage 42/42 base and 55/55 soak; multi-process 22/22 base and soak.**

Two choices carry it. **The key names an element the same package creates** — `note${i}` in multi-process, and in the browser-storage tier's soak
the round's own `note-${i}-${r}` — so each package holds a map entry keyed by something that does not exist until
that package is applied, which is the case a rebase is most likely to get wrong. And **the assertions read both
halves of the key**:

```js
(maps[feature] ?? []).find((e) => e?.key?.k === "ref" && e?.key?.v === keyTarget)
```

Checking `v` alone would pass on a key that had decayed into a plain string, carrying the right id under the
wrong tag — which is the failure this whole section is about, rebuilt inside the check that exists to catch it.

Four injections, each naming its own clause. Dropping the op reddens A and B in browser-storage and both "all eleven families"
clauses in multi-process; dropping round 2's put reddens the soak's accumulation clause. **The sharpest is the second:
changing only the key's tag from `ref` to `s` — same feature, same id, same value — fails A and B**, which is the
evidence that these assertions are about the shape and not merely about the entry being present.

#### A family list cannot see a shape inside a family

engine-soak had been generating element-keyed maps since the turn that found the blind oracle, in its soak as well as its
base — that is where the two dangling keys turned up. What it did **not** have was any way to notice if they
stopped. `GENERATED_FAMILIES` is a completeness claim at *family* granularity, and a `map` op is a `map` op
whether its key is a string or an element, so string-keyed `mapPut` satisfies the family on its own.

Measured, not assumed: disabling `mapPutKeyed` entirely left **19/19 base and 59/59 soak green**, with only the
histogram's `map=18` quietly becoming `map=14` and nothing reading it.

> That is worse than an ordinary coverage hole, because of what the shape is *for*. The only reason
> `referentialIntegrity` can now detect a dangling map key is that something generates the shape. **A guard that
> depends on a workload needs the workload asserted, or the guard quietly reverts to the state it was fixed
> from** — and the reversion is invisible, because the guard is still there and still green.

So the harness gained a second, finer coverage assertion beside the family one: `SHAPE_PROBES`, a list of
name-and-predicate pairs for distinctions the family list cannot express, aggregated across the suite and printed
with counts, exactly like the families.

```
PASS  every op family reached the oracles  (… map=18 …)
PASS  every op SHAPE reached the oracles   (map-key-is-element=15)      # 48 under --soak
```

Both injections that matter now fail by name: removing the intent, and — the one a presence check would miss —
leaving the entry in place while decaying its key tag from `ref` to `s`. The second produces a perfectly valid
map op that is simply not the shape under test, and the probe says so.

Asking what *else* the list was missing found the other half of the same argument immediately. The delete scrub
also removes a keyed-map entry whose **value** is a reference, and that branch is load-bearing — three soak
scenarios die without it. It is load-bearing only while something generates a ref-valued entry, and swapping
`{ref: victim}` for a datatype left **19/19 and 59/59 green**, with the scrub reduced to code that cannot be
wrong because it can no longer run. `map-value-is-reference` is the second probe.

> The generalisation is the useful part: **wherever a guard was added to fix a defect, ask what workload lets it
> fire, and whether anything pins that workload.** Two of the three instances found this way were in corpora
> rather than in this harness, and one of them was hiding the whole of the value-kind sweep — see
> [the merge-parity gates](the-merge-parity-gates.md) §3.

### A floor must not read the flag the defect corrupts

The family assertion catches an empty run, but it cannot see a run that quietly stopped soaking: the nineteen
base scenarios cover all eleven generated families on their own, so a `--soak` whose forty extra specs failed to be added
would report `19/19 scenarios converged ✓` and exit zero. Nobody reads the count on an unattended run.

So there is a floor — and it is keyed on the **command line**, not on the parsed flag:

> A floor written as `soak ? 59 : 19` reads the same flag the defect corrupts, and moves down with it. That is
> how the equivalent guard in the browser-storage tier failed its first falsification. **Compare what was asked for against what
> was built.**

## 7. What this apparatus does not do

**The differential the design note recommended is not built.** Its own corollary was that the strongest browser
oracle runs the *same seeded workload* through the Java Tier-A harness and through the browser substrate and
asserts both reach a byte-identical converged state — because the engine is transpile-identical and the server is
the same, so any divergence is a browser-substrate bug by construction. What exists instead is a browser-side
harness that re-derives the same eight properties independently. That is genuinely weaker: it can tell you the
browser tier is self-consistent, and it cannot tell you the browser tier agrees with the JVM one on a workload
neither was written around.

**W0 remains a corpus, not a sweep.** Feeding Java-torture-generated fixtures through the transpiled bundle was
the cheapest tier in the plan and is still the least developed.

**And two documents in this tree still say browser-storage and multi-process are deferred.** The torture module's own README closes with
"deliberately deferred: the real-browser tiers browser-storage and multi-process", and the design note's prototype-status section
describes engine-soak as a ~300-line prototype running eight default scenarios. engine-soak is 981 lines running 19 and 59; browser-storage and
multi-process are built, and both run in CI on every pull request.

Recorded here rather than corrected in place, for the same reason as the two before it: this is the **third**
instance in as many notes of a claim about *what does not exist yet* outliving the thing it denied. A benchmark
index diagram omitted five classes; a package's javadoc listed five built realizations as follow-on work; two
documents here call two shipped, CI-gated tiers deferred. Nothing in this repository can check a claim of
absence, because there is nothing on the other side of it to disagree.
