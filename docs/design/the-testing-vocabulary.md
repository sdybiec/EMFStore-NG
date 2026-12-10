# The testing vocabulary

This repository's checks are named, not numbered. A *facet control*, a *corpus floor*, a *positive witness*, a
*scrub*, a *sweep* — each is a real thing with a file behind it, and none of them is a term of art you can look
up somewhere else. They were coined here, one at a time, usually on the afternoon a check was found to be green
and wrong.

That is the reason to write them down, and it is also the reason not to write a dictionary. A definition that
only says what a word means loses the part that matters: **almost every name below is the name of a specific
failure this apparatus produced**, and the word exists so the failure is nameable the next time it happens. So
each entry says what the thing is, where it lives, and — where there is one — what went wrong that made it need
a name.

Two entries at the end are words that are *not* in the tree. They are here because they are the obvious way to
say something the tree says differently, and someone reaching for them should land on the real name rather than
on nothing.

> **Scope.** This is vocabulary, not coverage. What runs and what is gated is
> [verification-map.md](verification-map.md); the method behind the checks is
> [proving-a-test-earns-its-place.md](proving-a-test-earns-its-place.md); the ways the *instruments themselves*
> have been wrong is [testing-the-apparatus.md](testing-the-apparatus.md). This note points at all three and
> duplicates none of them.

---

## The apparatus

### reactor

Maven's own word, not ours: the set of modules one `mvn` invocation builds, in dependency order. It is in this
list because **the default reactor is not the whole tree**. `repository-rcp` is built by Tycho and sits outside
it, so `mvn clean install` never reaches those modules — which is how a version bump once left 26 stale jars
behind and `ContainerBuildTest` failed on the *previous* version's artifacts. "The reactor is green" is a claim
about the modules the reactor contains.

Also the subject of a standing rule: **no edits and no `mvn install` while a reactor build is in flight.** Both
read the tree as they go, and a build straddling an edit reports on something that was never a commit.

### tier

One check with its own substrate. The torture harness's Tier A/B/C/D run the *same* actors and the *same*
scenario behind a one-interface `Backend` seam over four different substrates — in-process, EMF-driven,
HTTP/Jetty loopback, and a JDBC fleet whose nodes coordinate only through the database. The browser tiers are
the same idea for the client: WA in Node, browser-storage in real Chromium, multi-process in a browser process
per user.

The point of the word is that a tier is a *substrate*, not a suite. Two tiers running the identical assertions
are not redundant if they run them over different machinery, and the one thing a tier can never prove is what
its own substrate hides.

### substrate ladder

Tiers arranged by **how honest the storage is**, run as separate tests rather than one parameterised sweep
because each rung costs differently and answers a different question: in-memory provider → durable H2 in process
→ durable H2 in server mode across four nodes → real PostgreSQL over TCP.

The top rung earns its separate gate twice over. Every other test in the tree builds its schema on H2, which is
how **7 of 29 tables came to be uncreatable on PostgreSQL** unnoticed — and it is the rung that **withdrew a
published conclusion**: that the sync lock bounds connection demand independently of writer count, true of
in-memory H2 and false of a real database.

That withdrawal is the point of the ladder, and it is the general warning behind the word: **a substrate too
fast to show a defect reports the defect as absent, in exactly the same shape as a correct result.** It bites in
both directions — one fix cut optimistic throughput tenfold on in-process H2 and changed PostgreSQL not at all.

### seam

The most-used word in this tree, and it means an interface with more than one implementation behind it, chosen
so the thing above can be tested against all of them. `Backend` is the torture harness's; the clientkit's are
`RepositoryGateway`, `MetamodelBinding` and their siblings; `withContainment` / `withOpposites` are *copy seams*
on a conflict surface.

Its guard is the note's own thesis at suite scale. `SeamContractCoverageTest` asserts that every member a seam
declares is exercised by that seam's conformance contract or excluded with a stated reason — written because
`RepositoryGateway` declared twelve members and its contract exercised **four**. The other eight were `default`
methods throwing `UnsupportedOperationException`, so an implementation that simply inherited them was conformant
under all three runs, and two were. **The suite passed *because* the members were missing from it.**

And it had the same hole one level up: `SEAM_LIST` was hand-written, so the original tests *"could say a listed
seam was fully covered and could not say anything whatsoever about a seam nobody had listed."* An instrument for
catching uncontracted seams that is itself a restated list catches only the ones already thought of. The set is
now derived from the sources.

### harness

The program that *builds and runs* the workload — `TortureHarness`, `BarrierRunner`, `wa-harness.mjs`, the
benchmark runners. Deliberately distinct from the **oracle**, which judges the result. A harness that also
decides whether it passed is the shape [benchmark-harness-failure-shapes.md](benchmark-harness-failure-shapes.md)
catalogues eight versions of, and the finding there is worth restating: *of every wrong conclusion the
performance suite produced, all were the harness and none was a defect in Vellum.*

### oracle

The separate judgement about whether a run was correct. `ConvergenceOracle` (Java) and `model-oracle.mjs`
(browser) are the two, and both are layered — eight layers on the Java side, which is why a failure names
*which* claim broke rather than just "diverged":

| Layer | What it claims |
|---|---|
| convergence | every actor's project equals the server head |
| referential integrity | no reference names an absent element |
| reference uniqueness | no multi-reference names one target twice |
| serial replay | replaying the whole accepted history onto genesis reaches the same head the incremental path did |
| reverse cancellation | history forward, then inverses back-to-front, lands on genesis |
| INV-1 | the accepted version chain is contiguous, single-parent, strictly increasing |
| algebra axiom | `(o⁻¹)⁻¹ == o` for every committed operation |
| detector self-agreement | `conflictSeverity(a,b) == conflictSeverity(b,a)` |
| well formed at every version | each accepted version, replayed onto the one before, has referential integrity, unique references and map keys, one container per element, at most one target in a single-valued reference, and each unique feature-map member's value at most once; the Java side's `WellFormedness` asks the same of every version |

There is a second sense, worth knowing because it reads oddly at first: the WA harness calls its rejecting
server a **commit-time oracle**. The server materializes what a package would produce at head and refuses it if
that state would dangle a reference or duplicate a target — so a rejection is not contention, it is a *finding*
about the client that produced the package.

An oracle is only as good as the facets it compares. See **facet control**.

### fixture

A committed input-plus-expected-output pair, on disk as JSON, generated by a Java writer and replayed by
everything downstream. `vellum-client-web/parity/merge/` holds 32 of them; `vellum-client-web/parity/digest/`
holds 8. A fixture is the unit the **corpus floors** count.

### corpus

The whole directory of fixtures, treated as a thing with properties of its own — a size, a set of operation
families, a set of value kinds, a polarity balance. Every one of those is asserted, because every one of them
has silently changed at least once. See **corpus floor**.

### soak

The same harness, longer and wider, behind a flag. `--soak` takes the WA harness from its default scenarios to
59, and engine-soak runs 79. Not a different check — a bigger sample of the same one, which is why a floor that
reads the soak flag is itself a defect (see **anti-vacuity**: `SOAK ? 43 : 34` is in the ledger as *the guard
read the state it guarded*).

### torture tiers

The concurrent-divergence suites specifically: N actors editing offline, colliding on commit, rebasing, and
being required to converge. Java Tier A–D and the three browser tiers. They are **not** part of
`run-ci-tiers.mjs --all` and have to be asked for by name.

`BarrierRunner` is the real-thread half — a `CyclicBarrier` lines every actor up at the top of each round so the
commits genuinely race, producing interleavings the single-threaded logical scheduler cannot. Its 60-second
barrier timeout exists because of a specific 72-minute hang: `barrier.reset()` breaks the generation the failing
actor can see, but a peer that had not parked yet arrives afterwards, parks on the *fresh* generation, and waits
for parties that have all exited. The run hangs instead of failing, and the real exception stays in an
`AtomicReference` nobody reads.

### actor, round, drain, quiescent

The shape of a torture run, and you need all four to read a failure line. An **actor** is one simulated user with
its own client, its own seeded RNG and its own pending log. A **round** is one pass in which every actor edits
and some fraction commits — `syncProbability` decides which. **Draining** is the bounded loop afterwards in
which everyone syncs and rebases until they reach one head, and it runs **single-threaded and uncontended** on
purpose. **Quiescent** is the state the oracle is allowed to judge: convergence is asserted against a server
nobody is still writing to, so a failure means divergence rather than a race the oracle lost.

Losing a commit race mid-round is contention and not a failure — the pending carries forward to the next round.
Failing to converge *after* the drain is the failure.

### shrink (delta-debugging, `ddmin`)

Turning a failure into a **minimal reproducer**. A run is captured as its spec plus its generated steps, and a
captured plan replays without consuming any PRNG, so `runScenario(bundle, spec, steps)` is a stable pass/fail
predicate. A classic delta-debugger removes steps while the run still fails, converging on the smallest plan
that still breaks — which is itself a runnable regression fixture.

The reason it matters is the division of labour between tiers: a failure in a *non-deterministic* browser tier
is captured and shrunk **in the deterministic Node tier**, which is what makes WA worth having as its own tier
rather than a smaller copy of the others.

`--selftest-shrink` validates the machinery without waiting for a real regression — it plants a known fault,
sweeps seeds for the first failing plan, shrinks it, and asserts the result. That is the same instinct as the
canary: an instrument that only ever runs when something is already broken has never been shown to work.

### fault axes

The independent dials that inject failure into a torture run, called *chaos axes* in the browser README and
*axes* in the Java one: crash mid-edit, power cut, node death, lost answer on the Java side;
`crashProbability` and the adversarial `victims` pool in the browser. "Axes" rather than "modes" because they
compose — adversarial-plus-crash is its own scenario.

They are **zero by construction in `BarrierRunner`**, and that is a design decision rather than an omission:
real threads racing one base plus an injected fault would confound *lost the race* with *lost the machine*.

### sweep

Overloaded, and both senses are live in this repository:

1. **The CI sweep** — `node vellum-client-web/run-ci-tiers.mjs --all`, which derives its roster from the six
   gate workflows' YAML and runs the 50 checks locally. "Run the sweep" in a commit message means this.
2. **An audit sweep** — a pass over a whole corpus of *documents*, recorded in the
   [ledger](design-note-audit-ledger.md). "The audit sweep found eleven" means this.

No attempt is made here to retire either. They are both established; knowing there are two is the whole
mitigation.

### ledger

[`design-note-audit-ledger.md`](design-note-audit-ledger.md) — **append-only**, and the append-only part is the
whole design. It records which documents have been read against the code, what each audit found, and
deliberately **the wrong turns as well**: an injection that was botched, a claim withdrawn, a conclusion the
substrate was too fast to support.

Two conventions in it are worth knowing because they are load-bearing rather than decorative. Entries state
**what a run cannot say** as well as what it can — a table of passes under a commit message about something
those checks never reach invites exactly the wrong inference. And its header arithmetic is *checked*, not
asserted: `LedgerCoverageTest` recomputes the file count, the note count and the outstanding count in both
directions on every build, because the header had drifted once while claiming completeness.

### vitest

Not a Vellum coinage — the npm test runner used by the ten web packages, the way JUnit is used by the Java
modules. Listed only because it appears beside invented names and reads like one.

---

## The guards

### falsification

**Break the production code on purpose and confirm the named check goes red.** The primary instrument here, and
the reason is blunt: a passing test is evidence about the code only if it would have failed without it, and
nothing else establishes that.

A replay reports **three** outcomes, not two — caught, not caught, and *failed for an unrelated reason* — because
a test that goes red for the wrong cause looks exactly like a test that caught the defect.

### canary

The control that makes a *not-caught* verdict mean something. When an injection is not caught, the harness
patches the same production file with a deliberate **syntax error** and re-runs the same build and test path.
That run must fail. If it does, an edit to that file demonstrably reaches that run, and "not caught" is a fact
about the test. If it does not, the verdict is **INCONCLUSIVE** — never "NOT CAUGHT".

Semantics-free on purpose: it asserts nothing about the subject, only that an edit reaches the run, which is the
single property every *"the experiment did not run"* failure violated. It runs only on the not-caught path,
where it is free — a red needs no positive control.

### anchor

What a manifest row stores instead of a diff: **the exact line to replace**. Replaying a row means injecting
`replacement` in place of `anchor` and requiring the named test to fail for the named reason.

Both forms go stale, and the asymmetry is the argument: a diff decays *silently* on any nearby edit, while an
anchor either still occurs **exactly once** in its file or it does not. That is cheap enough to ask on every
commit without compiling anything, so breaking an anchor is not a mistake — code moves — but it is paid for in
the same commit. Two guards sit on the shape itself: every anchor must resolve exactly once, and `replacement`
must differ from `anchor`, so a row cannot inject nothing.

Not hypothetical maintenance: `mvn versions:set` rewrote `project.build.outputTimestamp` during the 0.2.0 bump
and broke a row that way.

### the skip rule

The replay tool decides which rows need no re-running because nothing they depend on has moved. That is what
keeps a full replay affordable, and it is **the single most dangerous piece of the apparatus**:

> A bug in the skip rule can only cause a row to be skipped that should have been replayed, and the report then
> reads *skipped* rather than anything red.

Everywhere else here, being wrong produces a failure. Here it produces silence. So the rule is checked directly
rather than trusted — `--self-test` runs it against a real row and against the one decay on record, and CI runs
that.

### the falsification manifest

`docs/design/falsification-manifest.tsv`: one row per proven injection, replayed by
`docs/design/tools/replay-falsifications.py`. It exists so "we watched this fail" survives the afternoon it was
true. **A guard whose falsification is not in the manifest is unproven.**

It is budgeted in **wall-clock minutes**, not rows — a row costs about fifteen seconds of every full replay,
forever (`SECONDS_PER_ROW = 15.01`), and a budget guard enforces the ceiling. Raising that ceiling is meant to
be uncomfortable: the file currently holds 355 rows against a capacity of 355, so the next row has to argue for
itself. An expensive injection — anything needing a Tycho build — is guarded in its own test and recorded in the
ledger instead of being added as a row.

A row stores an **anchor** rather than a diff. Both go stale; an anchor's decay is cheap to detect, so the build
can ask on every commit without compiling anything. Full note: [the-falsification-manifest.md](the-falsification-manifest.md).

### probe

How a skip is **earned**. `run-ci-tiers.mjs` decides whether this machine can run a check by making a real,
cheap check of the dependency — a TCP connect to 5432 for the Postgres tier — not by reading a flag and not by
reasoning about the environment.

The rule is stated in `ci-tiers.mjs` and in `CLAUDE.md` because it was learned the expensive way: three checks
were once skipped by inference about the machine, and **two of the three were wrong**. The distinction the word
carries: *the flag says what a check wants; only a probe says whether this machine has it.*

### doc guard

A test that reads `docs/` and fails the build on drift. Four of them carry most of the weight:

| Guard | What it refuses |
|---|---|
| `DocLinksTest` | a note that exists and is linked from nowhere, or a link that resolves to nothing |
| `RenderedTwinsTest` | a note that has moved ahead of its rendered HTML twin, by SHA-256 in `rendered/rendered.lock` |
| `LedgerCoverageTest` | the ledger header's arithmetic disagreeing with the directory |
| `FalsificationManifestTest` | a stale anchor, a budget overrun, or a quoted row count that is not the real one |

They are selected by `@Tag("docs")`, which lets a markdown-only change run 122 tests in 40 s instead of the
integration module's 1245 in 417 s. The tag is **derived, not listed**: `DocReadingTestsAreTaggedTest` fails if a
test names a `docs/` path without the tag, or carries the tag without naming one. Tagging by hand was tried and
was wrong in both directions.

### twin

A **rendered twin** is the HTML page adapted from a Markdown note, in `docs/design/rendered/`. `rendered.lock`
holds one row per page — the rendering, its source note, and the SHA-256 that note had when the pair was last
reviewed **together**.

What makes it a guard rather than a checksum is the meaning assigned to the hash, stated in the lock file
itself: *"a hash here is a claim that a human looked."* Clearing a failure means reading the note's diff and
correcting anything the rendering now contradicts, then re-locking. Re-locking without reading defeats it
entirely — which is why adding a card comes **before** re-locking, never after.

### drift guard

Prose and code that cannot diverge, because they are the same text. The cookbook's recipes are extracted regions
of real compiled source, and the guard fails when the document and the regions disagree — so changing a recipe
without changing the code it documents is a build failure rather than a stale paragraph.

The general form is worth naming separately from **doc guard**: a doc guard checks that a document is *reachable
and in step*; a drift guard removes the second copy altogether, which is strictly stronger and only available
where the content is extractable.

### freshness guard

A refusal, not a failure: a tier that would run against a **prebuilt artifact older than its sources** declines
to run at all. Five parity harnesses, the engine-soak tier and most browser tiers sit behind the transpiled
engine bundle's guard. A sub-second "failure" in one of those tiers is almost always this, and the log says so.

The bundle guard deliberately **over-refuses** — it scans the whole `repository-core` / `repository-client`
source roots rather than the narrower transpile closure the pom declares, so it refuses on files that are not
transpiled at all. The alternative is a second copy of the pom's include/exclude rules in JavaScript, which can
drift silently. Over-refusing costs one ~18-second rebuild.

`VELLUM_SKIP_FRESHNESS=1` exists and is never to be set. A green tier against a stale bundle is a result about
code that is not in the tree, which is the entire failure the guard exists for.

### contract (conformance contract, TCK)

An abstract test class that states what **every** implementation of a seam must do, extended once per
implementation so all of them are held to one list. `MetamodelBindingContract`, `EmfMappingContract`,
`RemoteCommitNotifierContract`. The kit ships them as a **TCK** — the in-memory fake, the production HTTP
binding and the Hessian transport all run the same cases, and the live browser tiers run *the same lists* the
in-memory doubles are held to.

`RemoteCommitNotifierContract` is the one worth reading for method rather than coverage. The seam guarantees
"closing the handle stops delivery", and the only test asserting it asserted it against a fake — so neither
shipped binding was checked, and they implement it differently. It also shows how to assert a negative safely:
every *"nothing arrived"* case is **ordered behind a positive one**, with a second watch left open whose
delivery proves the event was really published. Waiting a fixed period and concluding silence passes equally
well when the event simply had not arrived yet.

### double

The in-memory stand-in a contract runs against — a fake server, a fake notifier, a fake store. The rule that
keeps doubles from being a parallel reality is that **the double and the real thing run the same contract**, and
the live tiers exist to run that list against the real thing in a real browser.

The failure a double invites is specific: an implementation can be *conformant by inheriting nothing*. The
shipped fake could not do metamodels or history at all and still passed, because the contract never asked.

### anti-vacuity

A check on the check: evidence that the assertion could have failed. The name is everywhere in this tree
because the failure is: a green over an empty scope is indistinguishable from a green over a correct one.

It takes several concrete forms, and they are not interchangeable:

- a **floor** on the population the check walked (`sources.size() > 500`, `MINIMUM_FIXTURES`)
- a **reconciled tally** — `checks.length` of `checks.length` means nothing if the list got shorter, so the list
  length is itself asserted
- a **polarity requirement** — both a case that should pass and a case that should fail
- a **positive witness** beside an absence claim
- a **named control** where no count can do the job

Two instances worth carrying: an anti-vacuity floor computed as `SOAK ? 43 : 34` read the same flag the defect
corrupted; and a suite whose five soundness claims were all true and all about two thirds of the operation set.

### corpus floor

The anti-vacuity floor applied to a fixture directory, enforced at **load** so every consumer gets the same
definition. `load-bundle.mjs` requires at least 19 fixtures, all eleven operation families, all thirteen
`WireCodec` value kinds, and two named facet controls, or it throws — *"a parity gate over a shrunken corpus
reports a green that means nothing."*

The value-kind floor is the one that shows why families could not stand in for it. **Ten of the thirteen kinds
live in exactly one fixture each**, so deleting one ordinary-looking `attribute` fixture silently removes a
kind. That was measured, not imagined: deleting `attribute-double-formatting` left the gate reporting **31/31 ✓
and exit 0** with `d` and `l` gone from the corpus entirely — and eleven kinds crossed the transpile boundary for
the first time in the browser-digest work, three of them broken.

The loader is also the reason `parity.test.ts` no longer has its own `readdirSync`. It did, and the only thing
it asserted about the result was `length > 0` — so two consumers of one corpus disagreed about what a corpus is,
and one of them would have passed over a single fixture.

### positive witness

The other half of an absence check. A guard asserting *"no file other than the exempted one declares these
tables"* is satisfied exactly as well by a tree that has lost its table definitions entirely. The positive
witness asserts the exempted file still exists **and still contains `CREATE TABLE`** — because an exemption is
only worth granting to a file that is actually the source of truth.

Falsified both ways, each naming its own cause. The general shape: **every absence claim needs a presence claim
beside it**, or the claim is satisfied by the void.

### facet control

A fixture pair that differs in **exactly one facet**, pinned in the corpus **by name** —
`facet-sensitive-element-type` and `facet-sensitive-map-value`.

Named rather than counted, and that is the entire design. The torture-oracle cross-examination can only catch an
oracle blind to a whole facet if some pair differs in exactly that facet; any *count* of negatives is satisfied
by controls of the wrong kind. This was established by deleting both pairs: the gate stayed at `6/6 pairs` and
exit 0, and with them gone, re-breaking the oracle exactly as it had originally been broken — dropping element
`type` and `maps` from its facet list — still reported *"6/6 pairs agree with the digest."*

That original break is what the controls exist for: the browser oracle compared `id`, `attributes`,
`references`, `multiAttributes` and `featureMaps` while omitting element `type` and `maps`. **A divergence read
as a convergence, in the two tiers whose whole job is to notice one.**

### control

The generic form, used in the same sense as an experimental control: a case included so that a check which
passes everything is caught passing. Facet controls are the named kind; order-sensitive controls are the
polarity kind (see **cross-order**).

### gate, guard, floor, refusal

Four words this tree uses for four different things, consistently enough to be worth reading precisely. Unlike
the entries above, this one is a **reading of established usage rather than a documented convention** — no file
states it — so treat it as a guide to interpreting output, not a rule anyone is enforcing.

| Word | What it does | Failing looks like |
|---|---|---|
| **gate** | decides whether something may proceed — a release, a commit, a merge | a refusal with a reason: `ReleaseGate.java` listing the surfaces that disagree |
| **guard** | a test asserting a property of the tree itself, not of a run | an ordinary red, in the module that owns it |
| **floor** | a minimum on a population, so a shrinking scope cannot pass quietly | a red naming the count and what it should have been |
| **refusal** | a check declining to run because a precondition is unmet | **exits fast, often under a second, and is not a red** |

The last row is the practical payoff, and it is the one this repository gets wrong most often when reading a
sweep: a tier that "fails" in under a second is almost always a freshness refusal. Read the log before calling
it either way.

---

## Words about the model, borrowed by the tests

### parity (and the parity gate)

Vellum ships **one** merge engine and runs it in two languages: Java, and the same source transpiled to
JavaScript by J2CL. A transpile-level divergence is invisible to every Java test and every browser unit suite,
because neither one runs both.

The parity gate is what stands there. It replays one fixture corpus through **five progressively deeper runtime
layers** — the one-shot merge, the Worker RPC boundary, the session loop, the offline store loop, plus the
conflict/resolve checks — so *which* layer diverged is answerable rather than just *that* something did. The
gate has two sides and **either alone proves nothing**; it compares bytes where the torture oracles compare
values; and it is behind the bundle's freshness guard, after a tier once ran green against a bundle two
rebuilds out of date.

### scrub

What a **well-behaved delete** does before it removes anything: walk every inbound reference the actor can see
into the element's containment closure and remove those edges first, *then* remove the element. Mirrors
`EcoreUtil.delete` / `ApiChangeRecorder.delete`.

The point is that a scrubbed change package is **dangling-free by construction**, so a server rejection means
the client misbehaved. The concurrent cases — another actor added an edge while this one was deleting, or two
actors deleted the same element — are not the scrub's job; they are the merger's, on the next sync.

The scrub is also a case study in unfalsifiable code. The workload originally only ever pointed *into* a subtree
from outside, so a scrub handling exactly that case could not be wrong; and with a shared map key, the map-scrub
branch could be deleted entirely and the run stayed green. One key per victim is what made the edge real.

### closure

**Containment closure**: an element and everything beneath it, reached by the walk every consumer shares
(`ApiChangeRecorder.containmentClosure`, mirrored as `containmentClosure` in engine-soak). A delete takes the
closure and removes the whole thing as one operation.

The walk crosses **all four** structures that can hold an id — a plain reference, a feature-map entry value, a
keyed-map value, and a keyed-map **key**. Four, not three, and the count is why it is written once: the
referential-integrity check read three of the four for its whole life, and the map-key case was the one it could
not see, because a key is a tagged value (`{k:"ref", v:"<id>"}`) where a value is a `MapValue` (`{ref:"<id>"}`).

There is a second, unrelated *closure* in this tree — the **transpile closure**, the hand-picked set of sources
J2CL compiles, and Closure the compiler that does it. Same word, no relation.

### cross-order

The digest property: two projects holding the same content in a **different order** must produce the same
digest. The corpus that proves it needs both polarities — at least 3 cross-order cases that *should* match, and
at least 2 order-sensitive controls that *should not* — because **a corpus of only positive cases is passed by a
canonicaliser that sorts the whole document**, and that canonicaliser is wrong. That is precisely the mistake
`ProjectDigest` rule 3 exists to prevent.

### span

`UpdateSpan` — one GET that returns the head *and* the changes from a given base to it, which is the reason the
type exists rather than two round trips. Distinct from the ordinary English use in these docs ("the corpus spans
every operation family"), which is coverage, not a type.

### golden

Overloaded, like *sweep* and *closure*, and the two senses are not related:

- a **golden corpus** is a set of expected outputs produced by the reference implementation — the parity
  fixtures, generated by the real Java `Merger` — and "agrees with the goldens" is what a parity runner prints;
- a **golden path** is an SDK usage scenario, the short recommended route through an API, exercised by the
  golden-paths tour.

One is a test oracle; the other is documentation that happens to be executable. A commit message saying "the
golden path is green" and one saying "the goldens agree" are claims about different things.

### victim, grove, sprig

Deliberately silly fixture names, recorded here for one practical reason: they turn up in failure output and
read like typos.

A **victim** (`victim-0`, `victim-1`, …) is a member of the adversarial pool — elements that actors both
reference and delete concurrently, which is how delete-vs-reference and double-delete reconciliation gets
produced rather than staged. **Groves** and **sprigs** are the containment forest: three groves, three sprigs,
every sprig starting in `grove-0` on purpose so that concurrent reparents genuinely collide. Sprigs can contain
sprigs, which is what removed the structural reason a containment cycle was impossible.

The naming is not whimsy for its own sake — nothing in the shipped metamodels is called a sprig, so a `sprig-0`
in a stack trace is unambiguously the containment fixture and nothing else.

### fixture, harness, oracle — the division of labour

Worth stating once as a triple, because getting the boundary wrong is the recurring defect: the **fixture** is
the input and the expected answer; the **harness** produces the run; the **oracle** decides whether the run was
right. When one program does two of those jobs, it can agree with itself.

---

## Two words that are not in the tree

The user of a codebase reaches for the obvious phrase. These two are obvious, and neither is what this tree
says. They are recorded here so the reach lands somewhere.

### "unasserted workload" → *the workload asserted* / *inert*

There is no `unasserted workload` in the tree, but the idea is one of its load-bearing ones, and it is written
two ways.

The first is a statement of the rule, in `load-bundle.mjs`: **"A guard that depends on a workload needs the
workload asserted, or the guard quietly reverts to the state it was fixed from."** That is what the value-kind
floor is for — the guard is fine, and it stops meaning anything the moment the workload stops producing the
shape it inspects.

The second is the word **inert**, used for a check that runs on every head and has nothing to look at. The
containment invariants were inert on the torture workload for a long time, and the consequence is exact:
`containmentAcyclic` was made to return `null` unconditionally and the soak stayed **79 of 79 green**. A
workload that cannot produce the shape also cannot notice the check breaking — or, as the same file puts it
about a note that had gone false without anyone noticing, *a workload that cannot produce the shape also cannot
notice the shape changing.*

The repair was not to assert harder. Acyclicity was a **stronger claim than the design makes** — server-side
`containment-acyclic` is a SOFT, advisory conflict — so the assertion was replaced by a *count with a floor*: a
`--soak` run in which no head held a cycle fails. That covers both ways it decays, the generator stopping and
the check stopping, and the same injection now turns the run red.

### "closure guard" → the *freshness* guard, or the containment walk

Two different things answer to this, and neither is called it:

- If the subject is **staleness**, the thing meant is the **freshness guard** on the transpiled bundle — the one
  that scans the whole source roots rather than the narrower transpile closure, and over-refuses on purpose.
- If the subject is **deletes**, the thing meant is the **containment closure walk** and the invariants over it
  (`singleContainer`, `containmentAcyclic`), which are guards in the ordinary sense.

---

## What this note cannot tell you

It cannot tell you whether any given check is *running*. A name in this file is a name, not a gate; several
things described here run only when a person asks for them, and as of 2026-09-16 a branch push triggers no gate
workflow at all. [verification-map.md](verification-map.md) is the document that distinguishes **a check that runs** from
**a check that exists**, and this repository has twice shipped the second while believing it had the first.

It also has no guard of its own beyond the doc machinery every note here is under. A definition can drift from
the thing it defines exactly the way a design note can, and nothing compiles a glossary. Where an entry above
quotes a number — 355 manifest rows, 32 parity fixtures, thirteen value kinds, eight oracle layers — the number
is a reading taken when this was written, and the guarded statement of it lives in the file named beside it.
