# Proving a test earns its place

A test that passes tells you almost nothing on its own. It might be checking the thing you meant; it might be
checking a tautology; it might be checking nothing at all because the loop it lives in never ran. All three print
the same word.

This note is the method Vellum uses to tell them apart. It is not a testing style guide — it says nothing about
naming, mocking or structure. It is narrowly about one question: **what evidence do we have that this test would
notice the defect it claims to cover?**

Everything here was learned by finding tests in this repository that failed the question. The
[audit ledger](design-note-audit-ledger.md) records the cases; this is the method distilled out of them.

## 1. Falsification — the primary instrument

**Break the thing on purpose and watch the test go red. Until you have, you have a passing test and no evidence.**

The mechanics are dull and the discipline is the whole point:

1. Change the production code (or the fixture, or the config) so the behaviour the test names is genuinely wrong.
2. Run the test.
3. It must fail, and the failure message must name the defect you injected — not something adjacent.
4. Restore. Confirm the tree is byte-identical (`git status`, and diff against a backup for untracked files).

Step 3 is not a formality. A test can fail for the wrong reason and look like it worked. Two examples from this
tree, both caught only because the message was read rather than the exit code:

- Falsifying a Tier-WC clause by opening a second workspace on the wrong branch aborted the run with
  `WorkspaceBusyError` — the production single-writer lock tripping first. The defect never reached the clause it
  was aimed at, so that clause remained unproven despite a red run.
- Falsifying the RCP suite by renaming a menu label produced `BUILD SUCCESS` — because the patch script's
  occurrence count was wrong and nothing had been modified. A clean tree passing is indistinguishable from a
  suite that missed the defect.

**Corollaries worth stating separately**, because each cost real time here:

- **A falsification must change behaviour, not source.** Moving a commit without moving the edit that produced it
  leaves an empty pending log, so the commit becomes a no-op: source changed, system did not, test correctly
  passed. Before believing "not caught", confirm the injected defect altered what actually ran.
- **A guard must not read the state it is guarding.** The first anti-vacuity floor written for Tier WB was
  `SOAK ? 43 : 34`. Forcing `SOAK` false dropped the nine soak clauses *and* lowered the floor — the defect moved
  the goalposts with it. Key the guard on the *request* (`process.argv`) and compare it against what was *done*.
- **Restore without side effects.** `git checkout` rewrites mtimes, which downstream freshness guards read as a
  real change; and it cannot restore an untracked file at all. Back up with `cp -p` and restore from the backup.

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

The second is the sharper lesson: that is the guard which catches test classes the build never runs. A vacuous
version of it is a guard against unrun tests that is, in effect, not running.

Both now carry a floor keyed to the count that existed when it was written — additions never trip it, a scan that
silently stops finding things does. Both floors were then falsified.

### The floor is the weak form. Prefer a content assertion.

A count floor is satisfied by padding. Where you can state what the corpus must *contain*, do that instead — it
subsumes the count and survives the padding:

- The merge-parity corpus asserts at least 19 fixtures **and** that all six operation families are present. That
  second clause was falsified by deleting every `featureMap` fixture and topping the count back up to 19 with
  copies of an attribute one: the count guard is satisfied, and the family guard names `featureMap`.
- Tier WA needed no empty-corpus floor at all, because it already asserts *every op family reached the oracles*.
  An empty spec list commits no families, so that assertion fires on its own. It was never written as an
  anti-vacuity guard; it is immune as a side effect of asserting something about the run's **content** rather
  than its size.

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

**Reconcile a total against its parts.** Tier WA's soak reports 59 scenarios; the source declares 19 base specs
plus 40 soak specs. 19 + 40 = 59 is a third derivation, and it is what proves `--soak` actually took effect.
Likewise WB: 43 checks minus the 34-check fast path leaves exactly the 9 `SOAK:` clauses.

**Treat a skip count as a tripwire, not a free number.** The reactor's 30 skips decompose as 14 bench + 11 torture
+ 5 postgres. A skip count that changes without a corresponding gate change is a finding.

**Read the distribution, not just the total.** Tier WA prints which operation families its committed workload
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

Run by hand, `43/43 checks pass` is read by a person who knows roughly what the number should be. Run unattended,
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

## 6. The checklist

For a new test, or one you are deciding whether to trust:

1. **Has it been watched fail?** Break the behaviour; confirm red; confirm the message names *your* defect.
2. **Did the falsification change behaviour, or only source?**
3. **What happens if its input set is empty?** If that is green, it is vacuous — add a floor, or better, assert
   what the corpus must contain.
4. **Are the two sides independently derived?** A guard reading the same source as its subject is a tautology.
5. **Does it report a number, and does that number reconcile?** Two derivations, or a total against its parts.
6. **If it skips, what does it exit?** And is what it calls a skip really an absent prerequisite?
7. **If it runs unattended, would anyone notice a shorter green?**

## Where to look next

The two guards fixed above were found by sweeping for one shape — an assertion over a discovered set. The same
sweep flagged others that have **not** been evaluated, listed in the companion section of the
[audit ledger](design-note-audit-ledger.md#which-tests-should-be-evaluated-this-way-next). The honest summary is
that this method has been applied thoroughly to the tiers audited so far and not at all to most of the 2,600-test
reactor; the ledger names the specific candidates rather than implying the sweep is complete.
