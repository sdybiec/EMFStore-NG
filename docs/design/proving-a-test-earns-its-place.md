# Proving a test earns its place

A test that passes tells you almost nothing on its own. It might be checking the thing you meant; it might be
checking a tautology; it might be checking nothing at all because the loop it lives in never ran. All three print
the same word.

This note is the method Vellum uses to tell them apart. It is not a testing style guide — it says nothing about
naming, mocking or structure. It is narrowly about one question: **what evidence do we have that this test would
notice the defect it claims to cover?**

Everything here was learned by finding tests in this repository that failed the question. The
[audit ledger](design-note-audit-ledger.md) records the cases; this is the method distilled out of them.

The instruments that apply this method — the falsification harness, the scans that decide what to probe, the gates
that run them — are themselves untested code, and they produced more wrong answers here than the tests they were
auditing did. [Testing the apparatus](testing-the-apparatus.md) is the companion note for that layer; read it
before trusting a "not caught", a candidate count, or a CI job's existence.

## 1. Falsification — the primary instrument

**Break the thing on purpose and watch the test go red. Until you have, you have a passing test and no evidence.**

The mechanics are dull and the discipline is the whole point:

1. Change the production code (or the fixture, or the config) so the behaviour the test names is genuinely wrong.
2. Run the test.
3. It must fail, and the failure message must name the defect you injected — not something adjacent.
4. Restore. Confirm the tree is byte-identical (`git status`, and diff against a backup for untracked files).

**A "not caught" result is the one you must never accept on sight.** It is what a real defect looks like — and
equally what a broken experiment looks like. Two of twelve falsifications in one sweep came back green and both
were invalid: one had deleted a method and failed to compile, so `mvn -q … install` failed silently and the test
ran against the previously installed jar; the other had broken a method with no callers anywhere in the
repository. Before recording a test as unable to fail, confirm the build succeeded and the injected code runs.

Step 3 is not a formality. A test can fail for the wrong reason and look like it worked. Two examples from this
tree, both caught only because the message was read rather than the exit code:

- Falsifying a the multi-process tier clause by opening a second workspace on the wrong branch aborted the run with
  `WorkspaceBusyError` — the production single-writer lock tripping first. The defect never reached the clause it
  was aimed at, so that clause remained unproven despite a red run.
- Falsifying the RCP suite by renaming a menu label produced `BUILD SUCCESS` — because the patch script's
  occurrence count was wrong and nothing had been modified. A clean tree passing is indistinguishable from a
  suite that missed the defect.

**Corollaries worth stating separately**, because each cost real time here:

- **A falsification must change behaviour, not source.** Moving a commit without moving the edit that produced it
  leaves an empty pending log, so the commit becomes a no-op: source changed, system did not, test correctly
  passed. Before believing "not caught", confirm the injected defect altered what actually ran.
- **A guard must not read the state it is guarding.** The first anti-vacuity floor written for the browser-storage tier was
  `SOAK ? 43 : 34`. Forcing `SOAK` false dropped the nine soak clauses *and* lowered the floor — the defect moved
  the goalposts with it. Key the guard on the *request* (`process.argv`) and compare it against what was *done*.
- **Restore without side effects.** `git checkout` rewrites mtimes, which downstream freshness guards read as a
  real change; and it cannot restore an untracked file at all. Back up with `cp -p` and restore from the backup.
- **A falsification aimed at a *difference* has to be checked against both sides.** To show the PostgreSQL gate
  catches what the H2 suite cannot, the injected defect must be one H2 accepts. The first attempt —
  `SELECT DISTINCT … FOR UPDATE` — was rejected by H2 too, so the H2 suite went red and the experiment proved
  nothing about dialect divergence. The replacement (H2's `MERGE INTO … KEY(…)` upsert) passes H2 6/6 and fails
  Postgres, which is the claim. **Running only the side you expect to fail cannot distinguish "this gate is
  necessary" from "this defect is caught everywhere".**
- **A byte-identical restore can still leave a poisoned build.** `cp -p` puts the original mtime back, so the
  restored source is now *older* than the class file the falsified run compiled, and an incremental build keeps
  the broken output. The next run measures the defect you already removed. This produced a false red here — a
  guard reported failing against a tree that was correct — and the false-green direction is identical in
  mechanism. **The tree and the build output are two things, and only one of them is what `git status` reports.**
  Delete the module's compiled output after restoring, or run the pair of measurements from a clean build.

## 2. Vacuity — the failure mode falsification alone will not find

Falsification proves a test *can* fail. It does not prove the test *ran anything*. The most common defect in this
repository's own guards is neither a wrong assertion nor a missing one — it is an assertion over an empty set.

The shape is always the same, and it is seductive because it reads as rigorous:

```java
Set<String> missing = discoverEverything();
missing.removeIf(thisIsFine);
assertTrue(missing.isEmpty(), "these are broken: " + missing);   // ← empty discovery ⇒ green
```

"Nothing is wrong" is trivially true when nothing was examined. Two guards in this tree had exactly this shape and
were **proven** vacuous by making their corpora empty:

| Guard | How it was emptied | Result |
| --- | --- | --- |
| `EverySeamHasAContractTest` | narrowed the discovery suffix to one matching no file | passed **3/3** |
| `EveryTestClassIsRunTest` | added `src` to the prune list, so the walk found nothing | passed **1/1** |
| `CitationStyleTest` | narrowed the `docs/design` walk to a suffix no file has | passed **2/2** |
| `ContainerBuildTest` | made the `.dockerignore` parse recognise no line | passed **5/5** |
| `DocLinksTest` | narrowed the `docs/` walk, leaving only the module READMEs | passed **5/5** |

`EveryTestClassIsRunTest` is the sharpest of them: that is the guard which catches test classes the build never
runs. A vacuous version of it is a guard against unrun tests that is, in effect, not running.

Each now carries a floor keyed to the count that existed when it was written — additions never trip it, a scan
that silently stops finding things does — and each floor was then falsified.

### The same shape one level up: a *selector* that matches nothing

Everything above is about a guard whose corpus is empty. The identical failure exists one level up, in the
command that chooses which tests run, and it is worse because no artefact in the repository records it.

Surefire's `-Dtest` takes class-name and path patterns, not package globs, so
`-Dtest='com.humanfactor.emf.repository.it.docs.*'` matches **nothing**. Surefire says so — *"No tests matching
pattern … were executed!"* — and that message is the guard. It can be switched off:
`-Dsurefire.failIfNoSpecifiedTests=false` turns the refusal into `BUILD SUCCESS` in seven seconds.

That flag was added to this repository's working commands to quiet the complaint, and for several turns the
result was read as a passing run. The counts came from `target/surefire-reports/`, which a *previous* full
reactor build had populated — **stale reports, reported as a fresh measurement.** The numbers happened to be
right, which is the worst case: nothing about the output looked wrong, and the correct pattern
(`-Dtest='com/humanfactor/emf/repository/it/docs/*Test.java'`) produces the same 123.

Three rules come out of it, and the third is the general one:

- **Read the count from the run, not from the directory.** A report file outlives the run that wrote it. `Tests
  run: N` on stdout is a measurement; the same N parsed out of `surefire-reports` is an artefact of unknown age.
- **A `-D…=false` that silences a complaint is a guard being disabled**, whatever it is named. This one is
  literally called `failIfNoSpecifiedTests`; switching it off is switching off *the check that tests were
  specified*.
- **A green from a selector is a claim about the selector too.** Falsification and vacuity checks both assume the
  suite ran. When the thing that failed is the *selection*, every assertion inside is untouched and innocent —
  and every one of them is silent.

### What a probe is worth: it beats reading the code, including your own

These eleven were probed after a code-reading sweep had already sorted them into "no size assertion, so probably
vacuous" and "has one, so probably sound". **The sorting was wrong in both directions**, which is the argument for
running the probe rather than reasoning about it:

- `RenderedTwinsTest` was nominated as the one most likely vacuous and the first to check. It has no size
  assertion and is sound regardless, because its two sides — a directory listing and a lock file — are
  independently derived, so emptying either makes them disagree. `AdrIndexTest` is acquitted by the same
  structure. **Independent derivation is worth more than any floor, and it does not look like a guard.**
- Three of the four defects were in guards that *did* carry floors. Which leads to the two failure shapes below,
  neither of which a "does it assert a size?" reading can see.

**A floor over an aggregate does not guard the parts.** `DocLinksTest` builds its corpus from two independent
walks and floors only the second. The total could never reach zero, so nothing here could ever be caught passing
on nothing — but the floored walk is a dozen module READMEs and the unfloored one is a hundred documents, and
every defect the test exists for lived in the hundred. Floor each independently-discovered half.

**A guard that retypes the fix cannot notice the fix being removed.** `ReflectiveEditorAdapterFactoryTest`
reproduces a real crash and pins its fix — by constructing the fixed object *inside the test*. Deleting the fix
from the production constructor left it green 2/2. It was never a vacuity case; it is the same defect one level
up, both sides derived from one place. The rule from §4 is what catches it: hold the production object, not a
replica of it.

### A claim of absence needs its inputs asserted, and the check for that is mechanical

A guard that ends in "…and nothing else does X" is a claim of absence, and a claim of absence cannot fail on its
own. It has two hidden inputs: **the scan found something**, and **the thing it exempts is real**. Neither is
visible in the assertion.

`SchemaSourceOfTruthTest` — *exactly one production file may contain a `CREATE TABLE`* — had neither. Changing
one filter in its source walk from `"java"` to `"kotlin"` gave **zero files walked, zero offenders,
`Tests run: 1, Failures: 0`**. And its loop `continue`s past the exempted schema file without opening it, so a
tree that had lost its table definitions entirely passes just as happily as a correct one.

The search for this is mechanical rather than a matter of judgement: **find test methods that assert inside a
loop over a derived collection, and assert nothing about that collection's size.** Over the integration tests
that yields 33 candidates, of which the benchmarks and the `List.of(…)`-literal loops discard immediately. Three
of the four remaining were already safe because a *sibling* method in the same class floors the same source —
which is fine, and worth knowing: the floor has to fail the same run, not live in the same method.

**Run the scan over the whole tree, and check afterwards that you did.** The first pass was reported as covering
"the Java doc guards, the conformance tests, the vitest suites"; the glob was one module, so 422 Java test files
and 53 TypeScript ones had never been looked at. Widened, it found two more — including a list called
`shippedProviders()` that named three of the four classes implementing the interface.

### A `List.of(…)` literal is safe from emptiness and not from being wrong

The literal-loop candidates discard for *vacuity* and not for *completeness*. A hand-maintained list cannot
silently become empty, but nothing stops it being short — and a list is usually named for what it claims to be,
so the name goes on being true-sounding while the contents fall behind.

`shippedProviders()` is the worked example: four classes implement `PersistenceProvider`, the list held three,
and the guard reading it asserts that **every shipped provider** overrides the catalog methods rather than
inheriting a default that "stores nothing and reports success". The one it omitted is the one that had actually
committed that defect.

> So the question to ask of a hand list is not "can it be empty?" but **"what is it a list *of*, and what
> reconciles it against that?"** The repair is the same shape every time: derive the real set — here a source
> scan for implementations — and assert the hand list covers it, so the next addition fails on the day it is
> written rather than at the next audit.

### Two consumers of one corpus must not each define what a corpus is

`parity.test.ts` read the fixture directory itself and asserted `length > 0`; the Node runners read the same
directory through a loader requiring ≥19 fixtures, eleven operation families, thirteen value kinds and two named
controls. Neither was vacuous. They simply disagreed, and the weaker one would have passed over a corpus of one.

This is the same drift the two browser tiers had when each answered "are these replicas equal?" with its own
`JSON.stringify`. **A second implementation of a floor is a second definition of the thing it floors**, and the
fix is to import the first rather than to raise the second.

### The floor is the weak form. Prefer a content assertion.

A count floor is satisfied by padding. Where you can state what the corpus must *contain*, do that instead — it
subsumes the count and survives the padding:

- The merge-parity corpus asserts at least 19 fixtures **and** that all six operation families are present. That
  second clause was falsified by deleting every `featureMap` fixture and topping the count back up to 19 with
  copies of an attribute one: the count guard is satisfied, and the family guard names `featureMap`.
- the engine-soak tier needed no empty-corpus floor at all, because it already asserts *every op family reached the oracles*.
  An empty spec list commits no families, so that assertion fires on its own. It was never written as an
  anti-vacuity guard; it is immune as a side effect of asserting something about the run's **content** rather
  than its size.

### A positive assertion needs no anti-vacuity guard at all

`assertEquals(1, blobFileCount(dir))` cannot pass on an empty discovery — zero is not one. Scanning this
reactor's Java test sources for the vacuity shape (613 of them at the time; the corpus has grown since) and
probing what it found, every sound result was sound for
one of exactly two reasons: the assertion was **positive**, or the two sides were **independently derived**. No
floor was involved in either. Floors have been the fix of choice throughout this audit only because the guards
being fixed had neither property. **Reach for a floor third.**

### Best of all: derive the two sides independently

`ACreateConflictsWithNothingTest` scans the source tree for concrete operation types and compares that set against
a hand-written map of operations it grades. An empty scan does not pass — it disagrees with the map. Nothing had
to be added for that; the structure is immune. **Two independently-derived sides cannot both go quiet at once.**

## 3. The metrics that make a green legible

A pass/fail bit is the least informative thing a test run produces. These are the signals Vellum reads instead,
and each has caught something.

**Derive every tally two ways and require agreement.** The reactor's test count is derived from per-module
`Tests run:` lines and independently from per-class ` -- in ` lines; the RCP tier's 76 tests / 39 classes was
confirmed both ways. A single number read off a summary line is a claim, not a measurement.

**Reconcile a total against its parts.** the engine-soak tier's soak reports 59 scenarios; the source declares 19 base specs
plus 40 soak specs. 19 + 40 = 59 is a third derivation, and it is what proves `--soak` actually took effect.
Likewise browser-storage: 52 checks minus the 40-check fast path leaves exactly the 12 `SOAK:` clauses.

Both browser-storage numbers moved when the tiers widened from six operation families to eleven (34 → 40 and 43 → 52), and
the floor did not move with them until the widened soak was actually run. **A stale floor degrades quietly rather
than failing.** It kept working for the case it was written for — a `--soak` that silently does not take effect
still lands on 40, under the old floor of 43 — but its margin had become slack worth 9 clauses: a soak run that
dropped three quarters of its soak assertions would have passed. *A floor is a claim about the size of the suite,
so it goes stale exactly when the suite grows, which is the moment nobody is looking at it.*

**Treat a skip count as a tripwire, not a free number.** The reactor's 30 skips decompose as 14 bench + 11 torture
+ 5 postgres. A skip count that changes without a corresponding gate change is a finding.

**Read the distribution, not just the total.** the engine-soak tier prints which operation families its committed workload
actually reached (`attribute=59 … featureMap=48 createDelete=27`). Two runs producing an identical distribution is
a useful cross-check that a fixed seed list did the same work twice.

**Check the clock and the exit code, not only the output.** Two measurement errors in one session came from
ignoring these:

- A stale log file, ten hours old, was read as a fresh result. What exposed it was an unrelated inconsistency, not
  diligence — and a second stale log happened to carry the *correct* number, so it surfaced nothing. Runs now
  write into a directory named for their start time with start/end stamps inside.
- `node harness.mjs 2>/dev/null | grep -c` returned `0` from the wrong directory: the module-not-found went to the
  bit bucket and an empty grep answered zero. A run that never happened produced a plausible number.

  > **Never suppress the channel that distinguishes "measured zero" from "did not measure."** `2>/dev/null` over
  > output you are about to count, an mtime you never look at, an unchecked exit code — each converts a failed
  > measurement into a confident wrong answer.

**A timing comparison is an assertion about a mechanism only if the mechanism is the sole difference between the
two timings.** It rarely is. `SnapshotCacheBenchmarkTest` asserted "the cache must make a repeat resolve faster
than raw JDBC"; with the cache patched to admit nothing, the run printed *1.3× faster* and that line **passed**,
because two sequential runs differ by JIT and JDBC warm-up as much as by caching. Only the hit-ratio assertion
beside it caught the dead cache. Where a benchmark has a mechanism-specific counter — hits, retries, round-trips,
bytes resident — that counter is the assertion; the clock is an observation.

**Measure cost before calling something expensive.** Nineteen tiers here were kept out of CI on a recorded cost of
"minutes to tens of minutes". Timed, they ran between 2 s and 2 m 49 s. Not one was a trade-off anyone had
weighed; each was a number assumed and repeated. A cost estimate is load-bearing wherever cost is the reason
something is gated, and it decays like any other claim.

## 4. Structural properties that make a suite hard to fool

Falsification is per-test and expensive. These are the properties that make whole classes of vacuity impossible,
and they are worth more than any individual check.

**Two implementations, one list.** Every conformance contract in the TCK is an abstract case list bound twice —
once to an in-memory fake, once to the production implementation over a real wire. Two implementations agreeing is
evidence; one implementation agreeing with itself is not. The contracts additionally ship a **drift self-test**: a
handful of realistic defects injected into the fake, each of which must make the contract fail. That is
falsification made permanent, so the contract's authority does not decay.

**A double must be built from the protocol, not from the client.** A double built to match its client cannot
report that the client does too little — only that it does something differently. Omission is the defect that has
cost this project the most.

**A canary over the exclusion list, in both directions.** `EverySeamHasAContractTest` asserts every seam has a
contract, and separately asserts that every entry on its exemption list is still genuinely unimplementable. An
exemption is a hypothesis about a seam, not a fact.

**Two lists that must agree need something to make them agree.** The `rcp-resolve` workflow installed two modules;
the RCP tree's freshness guard required five. Nothing connected them, so the "authoritative" gate could not have
reached its own check on a cold runner — a defect with a latency of months, surfacing only in the environment
nobody develops in. Derive one list from the other, or at minimum make each name the other.

**Anti-vacuity belongs where the corpus is loaded.** The merge-parity floor lives in `loadFixtures()`, the one
choke point all four fixture-driven runners share, rather than four times over.

## 5. When a test moves into CI, its output has to prove more

Run by hand, `52/52 checks pass` is read by a person who knows roughly what the number should be. Run unattended,
nobody reads it; only the exit code matters. Moving a tier into CI therefore changes what it must guarantee:

- **A count nobody reads needs a floor.** Both browser torture tiers printed `${checks.length}/${checks.length}`
  and exited 0, so a truncated list reported a *shorter* green and passed.
- **A skip becomes a failure, and should.** If the workflow builds the prerequisites two steps earlier, a skip
  means the build did not produce them — precisely the state a green must not describe.
- **A skip code is an interface, and `0` is the wrong one.** Five SPA runners used `SKIP = 0`, and two of their
  skip sites were not prerequisite checks at all: a *failed SPA build* exited zero. Reserve zero for "ran and was
  fine". A build that fails, a dependency that errors, a fixture that will not load — none of those is a skip,
  however convenient the skip path already sitting there is.
- **Fail every step, not the first.** With several tiers in one job, `if: ${{ !cancelled() }}` keeps a first
  failure from hiding the other results. "Which tiers are broken" is the question a red run has to answer.
- **A success message is a claim, and it does not shrink with the run.** Nine live runners were truncated to a
  single check each; all nine exited 0 printing `1/1 checks pass ✓` — under their unchanged success paragraphs,
  which describe everything the exercise is supposed to cover. A number that shrinks is at least visible to
  someone reading; prose that does not shrink is worse than the number it sits above.
- **Before trusting a tier, check that something invokes it.** Four of those nine were in no workflow at all —
  not gated, not disabled, simply absent from every step list — and they went uncounted through a whole sweep
  that moved nineteen tiers into CI, because the sweep was organised by tier name and these have none. A
  `grep` for each runner against the workflows costs seconds and is the first thing to do, not the last.

## 6. The checklist

For a new test, or one you are deciding whether to trust:

1. **Has it been watched fail?** Break the behaviour; confirm red; confirm the message names *your* defect.
2. **Did the falsification change behaviour, or only source?**
3. **What happens if its input set is empty?** If that is green, it is vacuous — add a floor, or better, assert
   what the corpus must contain. If the corpus is discovered in more than one place, empty each place: a floor
   over the total does not guard a part.
4. **Are the two sides independently derived?** A guard reading the same source as its subject is a tautology —
   and so is one that rebuilds the fix inside the test instead of holding the production object.
5. **Does it report a number, and does that number reconcile?** Two derivations, or a total against its parts.
6. **If it skips, what does it exit?** And is what it calls a skip really an absent prerequisite?
7. **If it runs unattended, would anyone notice a shorter green?**

## Where to look next

The guards fixed above were found by sweeping for one shape — an assertion over a discovered set. That sweep
produced a five-tier backlog in the companion section of the
[audit ledger](design-note-audit-ledger.md#which-tests-should-be-evaluated-this-way-next). Tiers 1 to 3 have now
been probed, and so has tier 5: seventeen guards, runners and assertions passed in a state that could not support
their claim, all seventeen fixed and every fix falsified.

Tier 5 was the interesting one, because it is the only tier where the *selection* was the work. Scoring all 613
Java test sources then in the reactor against the ledger's five-criterion rule refuted the ledger's own summary
— 145 tests score two or more, not none — and showed that among the four criteria a scan can actually decide, one carries the signal:
"the subject is **discovered** rather than enumerated" fires on 1% of the corpus and accounts for every vacuity
defect recorded here. That scan yielded five new candidates and one defect. **A selection rule should be measured
for its fire rate before it is trusted to prioritise anything.**

The fifth criterion is the sharper lesson. "This is the only check on the behaviour — no second implementation, no
contract, no oracle above it" cannot be decided as written, so the scan quietly substituted a proxy it *could*
decide (only one test file names the subject), which fires on 63% of the corpus and answers a different question.
The number that came back was real and measured nothing anyone had asked for. **A criterion you cannot decide
gets silently replaced by one you can, and the substitution does not announce itself in the results** — so state
each criterion as something a reader can check by naming an artefact, and record which ones were proxied.

Reworded to name the artefact — a conformance contract, the parity corpus's transpiled surface, a torture oracle,
a second implementation of the same seam — it was then measured: **33% of test classes, not 63%.** The proxy had
over-fired twofold. Two things are worth carrying from that second pass. First, **the instrument needed three
fixes before its number was worth believing**, and all three were visible in its own detailed output and invisible
in its summary line: it counted `AutoCloseable` as a seam, it resolved subjects by stripping a suffix (so
`RepositoryHttpClientBaseUriTest` matched nothing, and a looser rule matched the wrong thing until resolutions had
to be corroborated by the test naming its subject), and it counted 58 helper files that assert nothing. Second,
the most useful thing it produced was an **empty intersection**: no test here is both the sole check on a
production behaviour and has a discovered subject. A measurement that rules out a whole quadrant is worth as much
as one that populates it, and only a real measurement can do it.

What remains unprobed is stated in the ledger rather than implied: the scan is regex-based and covers Java test
sources only, its weakest two criteria over-select, and a scan for one shape cannot find a defect of another —
tier 4's warm-up-not-caching assertion scores zero on it and was found by falsification alone.

The honest summary is that this method has been applied thoroughly to the tiers audited so far and not at all to
most of the 2,600-test reactor. It is also worth recording what the completed tiers cost: about twenty minutes of
machine time for eleven probes, six falsifications and four fixes. **The reason to prioritise rather than sweep is
the reading, not the running** — a probe is cheap, and deciding which tests deserve one is the expensive part.
