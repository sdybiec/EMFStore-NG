# Design-note audit ledger

**Status:** live · **Purpose:** track which documents have been read against the code, what was found, and
what is still owed · **Coverage:** `docs/design/` holds 96 `.md` files. Three are not design notes and are named here so the count stays checkable: `README.md` (the index), `design-note-audit-ledger.md` (this file), and `verification-map.md` (a reference table, added while auditing the build). Of the 93 design notes that leaves, **all 93 are audited** and **0 notes outstanding** — the arithmetic is recomputed by [`LedgerCoverageTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/docs/LedgerCoverageTest.java), which fails the build the moment a note is added and left unplaced. (84 in the table below, plus
the 6 RCP milestone specs reconciled in the section after it, and this sweep's 3 own-turn notes), **plus the repo's two root documents**
(`README.md`, `IMPLEMENTATION.md`), **the operator docs in `docs/`**, **the 16 ADRs**, and **the spec
citations carried in the Java source**, **the 16 module READMEs**, **the specification's prose**, **the two
OpenAPI contracts**, **the package javadoc, CLI help text and npm manifests**, and **the Rubric grammar's two
statements of itself** — see [The root documents](#the-root-documents), [The operator docs](#the-operator-docs),
[The ADRs](#the-adrs), [The two specifications](#the-two-specifications),
[The module READMEs](#the-module-readmes), [The specification's prose](#the-specifications-prose),
[The API contracts](#the-api-contracts) and [The Rubric grammar](#the-rubric-grammar--found-by-using-the-system-not-by-auditing-it) ·
**Method:** see [Method](#method) below.

Coverage is checked, not asserted — and this time the check runs. Every `*.md` in `docs/design/` resolves to a
row in the Audited table, a row in the reconciliation table, or a named non-note, and `LedgerCoverageTest`
recomputes that in both directions on every build. It had stopped being true once
([Coverage has drifted](#coverage-has-drifted-and-the-header-said-otherwise)), which is why the sentence now has
a test behind it rather than a derivation beside it.

Both items this ledger once left for a human — [the container build](#resolved-the-container-build) and
[the rendered HTML twins](#resolved-the-rendered-html-twins) — are resolved and guarded, as are all four
intermittent tests it once carried ([three](#resolved-three-intermittent-tests-two-different-causes--and-neither-was-a-short-timeout),
then [a fourth](#resolved-a-fourth-intermittent-test--and-the-wait-was-on-the-wrong-signal-again)), and so is the
longest-standing item of all — [the j2cl bundle build](#resolved-the-j2cl-bundle-build-failure-was-a-module-export-not-a-flaky-compiler),
which turned out not to be flaky at all. The browser branch/merge gap named here previously is
[closed](#branch-and-merge-the-browser-gap-was-a-server-gap) — server routes included, since it had none — and that
sweep found a live default-branch defect in four files that no test could have caught. **Nothing is outstanding**
**within the scopes audited so far**, and that
qualifier is the point: this ledger claimed completeness twice before its scope was widened, and each widening
found more than the sweep that preceded it.

The specification's prose was read — see [The specification's prose](#the-specifications-prose) — and found one
section describing a design that was never built, in prose indistinguishable from the sixteen sections that
were. At that point this ledger said no scope was named as unread, while warning that every previous time it
said so, the next widening was productive.

**It was productive again, immediately.** Asking "what else is a document?" rather than "which documents are
left?" surfaced [the API contracts](#the-api-contracts) — the two OpenAPI files, the only artefacts here that
describe this system to people outside the repository, and both incomplete. Four widenings in a row (file
extension, directory, document genre, artefact format), each one found by questioning the scope rather than by
finishing the previous list.

The fifth widening — [package javadoc, CLI help, npm manifests](#the-package-javadoc-the-cli-help-and-the-npm-manifests--three-clean-corpora-for-three-different-reasons) — found **no defects**,
which is the first evidence that the productive streak is not infinite. It still found two gaps in the *link
guard's* scope, by the same two axes that misled this sweep before. So the rule to carry forward is narrower
than it looked: *widening the scope has never yet been wasted, but it has now stopped yielding defects and
started yielding only unguarded-but-correct corpora* — which is what running out of drift should look like.

The sixth widening broke the pattern in a different way: [the Rubric grammar](#the-rubric-grammar--found-by-using-the-system-not-by-auditing-it)
yielded two real defects, and neither was found by reading anything. They surfaced from **running the system on a
stranger's metamodel** — which is a discovery route none of the five sweeps before it used, and which reached a
class of defect no amount of document-reading would have.

So: the corpora listed below have been read, and the guards in `repository-integration-tests/.../it/docs/` fail
the build on the defect classes they found. Nothing is named as unread — which, on this record, should be read
as an invitation rather than a conclusion, and the most productive invitation so far has been to stop auditing and
start using.

Design notes are read once at design time and then trusted. Nothing compiles them, no test asserts on them, and
no reviewer diffs them against the code — so a note drifts silently, and the reader who would notice is the
reader who was going to trust it anyway. Three audits in a row found the same thing: **the largest single defect
in each note was documentation debt left by the previous change to the code it describes.**

This ledger exists so that auditing is a schedule rather than a suspicion, and so a half-finished sweep is
resumable.

## The rules, collected

This ledger is chronological: each entry is an audit, in the order it happened, and the rule it produced sits at
the end of its own narrative. That is the right shape for recording what was found and the wrong shape for
looking something up, so the rules are gathered here. Each is stated as a test you can apply to a claim; the
entry it came from carries the case that produced it, which is usually the part that makes it stick.

**On measurements**

- A number nobody re-derives is not a measurement.
- A build verdict is not a measurement, and `BUILD SUCCESS` is the easiest false green there is.
- Read the verdict *and* the tally, and require them to agree. A green class list under a red build means the
  failure is somewhere you did not look.
- A verification result is about a tree state, not about a session. Every edit after the run invalidates it —
  including a one-line docs edit made while writing the run up.
- Assertions guard claims; nothing guards measurements. When a measured path is redesigned, the benchmarks over
  it are stale until re-read, not until they fail, because they may never fail.
- Distinguish a free-running quantity from a tripwire before writing either down. A number that moves whenever
  anyone does ordinary work is a decaying copy — state how to derive it. A number that moves only when something
  structural changes is worth pinning, because the pin is what reports the change.
- A derivation is an instrument, and reads zero when pointed at the wrong thing. An empty count is not evidence
  of absence until the extraction is known to work on output of that shape — a different runner, or a different
  log level, is a different shape.
- State the fallback when a filter finds nothing. A pipeline printing only matches cannot tell "passed" from
  "never ran"; print the exit code and a tail on no-match.
- Do not append `; echo "EXIT=$?"` to a command whose exit code matters: the shell then reports the echo's status,
  which is always 0. Let the command's own code propagate.
- A quantity worth pinning is one that reconciles. Before writing a number down, ask what would disagree with it:
  "nothing" means documentation debt with a countdown, "these three runs" means a guard.

- Point the instrument, then check it is pointed. An empty result reads identically as "nothing there" and
  "not looking", and on a first run the second is far more likely.
- Scope a measurement by where a defect would be expensive. A long list of technically-uncovered things is not
  a work queue; rank by the invariants the project depends on and read that part.
- A green result names a tier, not a system. Either run the tiers the claim implies or say which one the number
  is about; the ambiguity always resolves in the flattering direction.
**On guards**

- A guard is not in service until it has failed on purpose. Green means nothing until you have seen the same
  check go red for a known cause.
- A check that can be pointed at nothing needs a second check that it is pointed at something. Filename
  selection, include globs, profile activation, tag filters — anywhere a runner selects work by pattern, derive
  the count independently and compare.
- "It compiles" is a claim about a file list. Name what was in the include before repeating a green typecheck.
- A guard that rejects a valid input fails identically to a finding.
- A shared-file guard is only as strong as its exclusion list, and the exclusion list is invisible.
- An exemption is a hypothesis about a seam, not a fact about it. It is argued once, by someone deciding not to
  do the work, and reads as settled because it is written down — re-derive it from the subject, not the note.
- Check an exclusion list in both directions: every waiver is about a real thing, AND every waiver is still
  needed. Only the second catches the entry that quietly became false while still excusing what it names.
- An exclusion paired with the rule that covers what it excludes is a decomposition, not a hole.
- Expect the check to fire on the text that explains the check, and never fix that by exempting it.
- When a guard is hard to state, that is usually a fact about the code's factoring, not about the guard.
- A gated tier needs a schedule, not just an invocation. A gate turns "expensive" into "unobserved", and both
  states print the same word: skipped.
- A capability with no passing caller is a claim, not a feature. Ask what currently exercises it; "implemented"
  and "known to work" are different, especially when the motivating case routed around the fix.
- When two clients disagree about the same server, suspect the clients before what sits between them. An
  asymmetry is evidence about the endpoints that differ; aim the failing client straight at the target and
  delete the middle from the question.
- A test harness must not paper over a check it wants to pass. Satisfying a guard legitimately is a test;
  disabling it in the harness leaves a hole shaped exactly like the guard.
- A falsification has to change behaviour, not source. Confirm the injected defect altered what the system did
  before believing "not caught", and that the failure is the clause speaking rather than an unrelated guard
  tripping first before believing "caught" — the two mistakes read identically in a summary line.
- An environmental blocker is a claim about the environment, and decays like any other. "Needs a display / a
  server / credentials" states a requirement; whether it is unmet *here* is a separate fact, usually recorded
  once and never rechecked. Try running the tier before carrying it as unrunnable — the costs are asymmetric.
- A cost estimate is a claim like any other, and it is load-bearing wherever cost is the reason something is
  gated. Time the tier before repeating what it costs.
- Never suppress the channel that distinguishes "measured zero" from "did not measure" — `2>/dev/null` over
  output you are about to count, an mtime you never look at, an unchecked exit code. Each turns a measurement
  that never happened into a confident wrong number.
- A harness that waits on a pattern must not match itself. A self-matching `pgrep` waits forever and looks
  exactly like patience.
- A guard must not read the state it is guarding. Compare what was asked for against what was done, from
  independent places; a floor derived from the same flag as the behaviour moves with the defect.
- Putting a hand-run tier under CI changes what its output has to prove. A count nobody reads needs a floor;
  a self-skip that was a courtesy becomes a failure, and should.
- Guard the corpus, not just the run over it. A data-driven gate checks that the run agrees with the data and
  almost never that the data is still worth agreeing with; assert the property the fixtures were assembled to
  cover, since a count is satisfied by padding.
- A guard on what the run contained outranks a guard on how much it ran. Content-shaped assertions subsume the
  count they imply and survive padding; prefer them when you can only have one.
- A debugging aid with no passing self-test is a claim, not a tool — and it is reached only when something has
  already gone wrong, which is the worst moment to find out.
- A skip code is an interface, and `0` is the wrong one: "skipped" and "passed" are different claims that a zero
  exit cannot distinguish. Reserve zero for *ran and was fine*.
- A failure is not a skip. A build that fails, a dependency that errors, a fixture that will not load — none of
  those is an absent prerequisite, however convenient the skip path already sitting there is.
- Two lists that must agree will not, unless one is derived from the other or something checks. A guard naming
  five modules and a build step naming two is a defect with a latency of months — nothing connects them, and it
  surfaces only in the environment nobody develops in.
- Coverage of the falsification method is itself a measurement, and should be stated rather than implied. "We
  falsify our tests" is a claim about a practice; "thirty of 2,600, selected by these criteria" is a fact about
  a tree.
- Running a guard's file is not running the guard: a module with no top-level invocation exits 0 having done
  nothing, which is indistinguishable from a pass.
- A traversal that cannot miss an edge is one that does not walk edges. Reachability by element presence is
  immune by construction to the whole class of bug that reachability by edge-following invites.
- When the same defect appears three or four times, stop fixing instances and guard the event that produces them.
  Fixes leave the next instance equally likely; a guard on the originating event does not.
- A guard should watch the event it can see precisely, not the consequence it would have to enumerate. Encoding a
  list of every affected call site is the same rot one level up.
- When a tier opts out of shared scaffolding, enumerate what else that scaffolding was doing. The reason for
  opting out is usually sound; what gets dropped alongside it is unrelated to that reason.

- A line-oriented reading of a statement-oriented language fails toward false findings. Join wrapped lines
  before matching, and treat a sweep's most alarming first hit as the likeliest instrument error.
- Coverage is worth reading and not worth ratcheting. The artefact is the list of guards that execute and never
  flip, judged one at a time; the percentage invites closing branches to move a number.
- When a guard has never fired, ask why before making it fire. The reason is a fact about the system and is
  usually worth more than the test it leads to.
- Assert the premise, not just the conclusion. A finding inherits the decay of the measured fact it rests on,
  and that fact is the half nothing is watching — the conclusion got a test, the premise got a sentence.
- A falsification should leave nothing behind, including timestamps. `git checkout` restores bytes and stamps
  the mtime to now, which downstream freshness guards read as a real change; back the file up with `cp -p`.
**On oracles and tests**

- A double is only evidence about a client if it was built from the protocol, not from the client.
- A double built to match the client cannot report that the client does too little — only that it does something
  wrong. Omission is the defect that has cost this project the most.
- Two implementations agreeing is evidence; one implementation agreeing with itself is not. A frozen copy of one
  implementation counts as itself, so whatever keeps the copy fresh is load-bearing.
- A passing test with a wrong explanation is a worse artifact than a failing one.
- A check written against a fixture with one of everything cannot tell reading from guessing.
- A falsification whose fixture cannot exhibit the fault is not a falsification. It looks exactly like diligence
  and proves exactly as much as a green run.
- A check whose deadline meets its runner's reports the runner's opinion, not its own.
- A cross-replica agreement check is not a fidelity check. A defect applied uniformly keeps every replica in
  agreement while breaking the value; compare against an independent derivation, not against the subject.
- An oracle that compares serialisations compares more than the value, and fails in the most expensive way
  available: as a confident report of the exact defect the tier was built to find.
- When an oracle is too strict, the repair must be exactly as narrow as the thing that was wrong with it.
  Loosening one notch further is free, invisible, and discards whatever guarantee shared the mechanism.
- A scenario that repeats an idempotent operation is not testing repetition. Rounds, retries and rebases are
  coverage only over an operation whose repetition is observable.
- A check that reports only "not equal" is a check you cannot act on: it hides the distinction between a real
  divergence and the same value in a different representation.
- An oracle is only as broad as the workload it ran over, and nothing in a green run says how broad that was.
  Where a check's subject is generated, the generator is part of the check — assert what it produced.
- When a coverage check fails on real data, ask whether the workload or the expectation is wrong before tuning
  either. Tuning a workload until a probabilistic check passes on a fixed input list makes the green a coincidence.
- Two checks that share a blind spot are one check. A writer and a validator are worth having as a pair only if
  they were derived independently; when both encode the same mental model of the data, their agreement is not
  evidence.
- A stricter-than-production simulation is only stricter along the axes someone thought of. The torture harness's
  validating server was the one component positioned to catch this defect years early, and it inherited the
  identical blind spot from the same mental model.
- Running sibling checks together is itself an oracle: several tiers over one tree should agree about it, and the
  one that disagrees is either finding something or missing something.
- A test of an ordering property needs a fixture where order changes the answer. Ask what arrangement lets the
  wrong implementation produce the right result, and make sure that is not the one being tested.
- Count the copies before believing the coverage. Where logic exists in more than one place, establish how many by
  searching, not by recall; the uncounted copy is the untested one.
- A deep oracle earns its cost on faults with no local symptom. An integrity check sees a broken end state; an
  algebraic one (does the history still invert to genesis?) sees a wrong operation that left a plausible state.

- An `isEmpty()` assertion is evidence about a path, not about the value. It passes unchanged against an
  implementation that can never fill the collection; coverage needs a case where the set is non-empty.
- A fixture built for clarity selects which branches exist. Distinct names and uniform kinds make a test
  readable and make the collision and mixture guards unreachable. For each guard, ask what the fixture would
  need to contain for it to matter.
- Two tested ends do not test the wire. A reporter and a recorder can each be covered while the line
  connecting them is exercised by nothing — look wherever a class builds a collaborator and passes its own
  listener in.
- Coverage a pattern cannot see is still coverage. `orElseThrow()` asserts presence and names no assertion;
  never write a test purely to clear a false positive, which turns a noisy sweep into a lying one.
- A test that agrees with a second mechanism is not testing the first. Where two independent pieces of code
  reach the same state, only removing the subject and watching the test fail can tell them apart.
- A test file named after a gate is not the gate. Find what a check is actually pointed at before believing it
  covers what its name suggests.
- A double built from the documentation inherits the documentation's errors. Prose is not a protocol; only a
  second implementation reveals which of the two the system actually follows.
**On staleness and drift**

- When a capability is added to a data model, the code whose contract is "all of X" does not learn about it.
  Grep for the contracts that say *every*, not for the feature just added.
- A report is a claim, and decays like any other. Code computing "what changed" for a human or an audit log to
  read later is held to the same completeness standard as code computing what to write — and is far less likely
  to be caught when wrong, because nothing downstream fails.
- A documented failure mode is a test nobody runs. Prose naming an error string or a misleading symptom makes the
  same claim an assertion does, decays the same way, and has nothing watching it.
- Ask what the artifact under test was built from, not just what the test reported. A correct check over a stale
  subject gives a confident, precise, wrong answer — far worse than a vacuous one.
- A guard should name the newer file, the rebuild command, and its own bypass with the cost attached. One that
  documents how it can be cheated is much harder to defeat by accident.

- A comment can keep a dependency alive after its reason has moved out. When code moves between modules the
  declarations that served it do not follow, and the comment justifying them makes them look intentional.
**On audits themselves**

- A rule derived from a finding should be spent immediately, while the finding is still concrete. The sweep that
  found the worst instance of this session's defect cost one grep, and had never been run because nobody had yet
  phrased the property as something greppable.
- "Unverified" and "low risk" are different claims. A tier that could not be run is not a tier that passed, and
  the judgement about exposure must never be recorded in the slot reserved for the fact about coverage.
- "Cannot be run here" is a statement about a moment, not a law. Recording it honestly is right; leaving it
  standing when the apparatus is a few minutes away is not.
- Read a day's work as one diff, not as the sum of its commits. Symmetry between two changes is visible only side
  by side, and symmetry is where a gap in one and a weakness in the other hide from per-change review.
- A diagnosis is not finished until you have run the experiment that would falsify it. Patching on an unconfirmed
  mechanism is the same error as trusting a green run: acting on a story rather than a measurement.
- A request to extend something presupposes it exists in the shape implied — check that before building. A
  second contract over the same class passes for the same reasons and looks exactly like progress.
- Verify a recipe in the workflow it is for, not in the smallest experiment that confirms it. A confirmation
  narrower than the use is how a wrong recipe gets written down with evidence attached.
- An audit is a measurement too, and an unvalidated detector is worth exactly what an unvalidated test is. Read
  the individual results before believing the aggregate.
- Where a document is meant to be exhaustive, enumerate the code and subtract — asking whether each claim is true
  cannot find a missing one.
- The claim a corpus makes about itself is a testable artefact, and the first place to look when a corpus has
  been audited by hand.
- An index degrades by insertion, not by error. Every append is individually reasonable and the aggregate stops
  being organised by subject; re-derive a growing index's structure periodically.

## Method

Each audit reads the note against `src/main` and asks, in order:

1. **Is the Status line true?** A note claiming "as-built" that names a type which does not exist is a defect; a
   note marked "draft" is exempt from that test but must not describe shipped work as unbuilt.
2. **Do the counts hold?** File counts per package, test counts, suite sizes. A number stated twice in one
   document will eventually disagree with itself — **search for the spelled-out form too** (`nineteen` as well
   as `19`), because a word and a digit never collide in a grep. Three notes so far contradicted themselves on
   a count; prefer stating a quantity once, or pointing at the code that enumerates the set.
3. **Do the named artefacts exist?** Classes, tests, config keys, endpoints — by declaration, not by filename
   (nested types have no file of their own).
4. **Do the claimed edges hold?** Imports, dependency direction, cycles. A conclusion often outlives the
   evidence that supported it.
5. **Are historical measurements marked as historical?** "The suite is green at N tests" is a fact about a
   commit, not about today.
6. **Prefer citations the tooling can check.** `Type.method` over `File.java:NN`. A line number is a claim with
   a half-life: it is invalidated by edits that have nothing to do with it (code added *above* the target), and
   it resolves silently to the wrong thing rather than to nothing — no grep can catch that.
   `persistence-and-fleet-coordination.md` had six of fourteen drifted, one of them onto the very mechanism the
   sentence was contrasting against. **Now zero remain anywhere in `docs/`**, and `CitationStyleTest` fails the
   build if one returns.

   The last three were the instructive ones. This ledger recorded them as "still carry a few, all verified
   correct as of this pass" — and one of the three was **already wrong when that was written**:
   `production-readiness.md` cited `version/Version.java:19` for the `Version` type, and line 19 is its
   `serialVersionUID`. The class is at 17. Nothing about the citation looked stale, which is the whole point:
   a line number that misses resolves to *something*, so a reader checking it sees code and moves on. "Verified
   correct" is exactly the claim this defect class defeats.
7. **Then sweep — across every format *and every directory*, not just `docs/design/*.md`.** Every correction gets a repo-wide grep, because a
   cross-cutting fact drifts through every artefact that mentions it. A correction is only as wide as the
   search that follows it, and this sweep got the scope wrong twice. Once by **file extension** — searches
   covered `*.md` only, so [the rendered HTML twins](#resolved-the-rendered-html-twins) drifted unseen
   (fourteen of sixteen; the sweep saw eight). Once by **directory** — the scope was `docs/design/`, so
   [the root documents](#the-root-documents) and [the operator docs](#the-operator-docs) were never read at
   all, and between them held the sweep's largest findings. Both times the ledger reported completeness while
   the gap was in the question, not the answer.

8. **Expect the check to fire on the text that explains the check, and never fix that by exempting it.** It has
   now happened three times: `SpecCitationTest` flagged its own javadoc, which illustrated the citation defect
   with a literal bare citation; `SourceIsTextTest` would have flagged its own description of the NUL byte had
   it been written as a byte; and the spec's self-citation check reported seven dangling references that were
   all inside the blockquote whose job is to *enumerate* the sibling document's section ranges. A guard's
   subject matter and the guard's own prose are drawn from the same vocabulary, so the collision is structural,
   not bad luck. Two of the three were resolved by rewording and one by scoping the check past the
   meta-commentary — never by an exemption, because an exemption puts the blind spot in the one document most
   likely to discuss the defect.

9. **Where a document is meant to be exhaustive, enumerate the code and subtract — asking whether each claim is
   true cannot find a missing one.** Steps 1–6 all check claims that are present. That question is blind to
   omission, and omission leaves no surface: no stale count, no dead link, no unresolvable name. Both
   [API contracts](#the-api-contracts) were found this way and only this way — every claim in them was accurate,
   and between them they were missing twenty routes. Applies to any set a document promises to cover in full:
   route tables, extension-point tables, config-key lists, vocabulary tables. Four of this sweep's findings were
   "a table describing a set that later grew", which is the same defect caught late.

10. **When a claim is about *what happened over time*, record the sequence instead of reasoning about it.** The
    three intermittent tests in [the flake entry](#resolved-three-intermittent-tests-two-different-causes--and-neither-was-a-short-timeout)
    resisted every argument about which await was too short, and gave the defect up in one line as soon as the
    client was instrumented to keep **every** snapshot it received rather than the latest:
    `[] → [ana, bob] → [ana]`. A final-value assertion answers "is it right *now*", which cannot distinguish
    *never arrived* from *arrived and was undone* — and those two have opposite fixes. The same move applies to
    a document audit: where a claim is about a progression (a phasing, a migration, a status that has moved),
    read the history rather than the current state, because a wrong intermediate leaves no trace in the
    endpoint. Cheap to apply: it is a list instead of a field, and the recorded history then goes straight into
    the failure message, where it is worth more than the mismatch.

    **Two corollaries, both earned the hard way here.** A failure *signature* repeated across two different
    paths is one mechanism, not two under-tuned waits — that inference held, and following it fixed both rows
    at once. But a signature that differs tells you only that the mechanism differs, **not what it is**: this
    entry read *an extra event, not a missing one* as "an assertion bug rather than a timing one", and it was
    neither — the setup was missing a barrier. Signatures partition the failures; they do not diagnose them.

**The technique that actually works, where it applies.** `vellum-sdk-cookbook.md` quotes its code blocks
verbatim from `Cookbook.java`, and `CookbookTest` both runs every recipe and asserts each block still matches
its source region. Verified here by fault injection: one extra space in one block fails the test by name. It is
the only note in this set that has stayed exactly true, and it required no diligence to do so. The technique
does not generalise to architecture claims, counts, or dependency edges — but **wherever a document quotes
code, that quotation can be made unable to rot**, for about thirty lines of test. Worth copying anywhere a note
carries a code block that matters.

A first-pass mechanical triage helps with steps 1 and 3: build an index of every declared type name in the repo,
extract backticked CamelCase tokens from each note, and diff. It is noisy — enum constants, framework types, and
deliberate references to *upstream* EMFStore classes all show up — so treat its output as a reading list, not a
defect list. Two of its first flags were hypotheticals that the notes themselves already labelled as sketches.

Three ways the triage lies, all of which have produced false "MISSING" verdicts here:

- **Nested types have no file.** `find -name X.java` cannot see a member `enum`/`record`. Index declarations,
  not filenames.
- **Not every source root matches `repository-*/src`.** The Tycho bundles live at
  `repository-rcp/<bundle>/src`, and the web packages export from TypeScript. A glob that assumes the Maven
  layout reports nine real classes as missing.
- **A name can be read without being written.** Config keys reached through a generic key→env transform
  (`ConfigSource.env` turning `vellum.x.y` into `VELLUM_X_Y`) never appear as literals. Check *how* a thing is
  looked up before concluding it is not.
- **A declaration index holds types, not constants.** `LocalBlobCache.DEFAULT_MAX_BYTES` is real, documented
  correctly, and invisible to it.
- **grep skips binary files silently.** One raw control byte anywhere in a source file and every text tool
  drops it without a word — which is how `PresenceHub` came back "missing" twice. See
  [the module READMEs](#the-module-readmes). Guarded now, but the general form stands: **an audit built on a
  tool inherits that tool's silences**, and silences are invisible by construction.

And it lies most at the end: see [Leads from triage](#leads-from-triage--closed), where the residual after the
real findings were extracted was **entirely** noise, from seven distinct causes. Precision falls to zero exactly
as the findings run out, so the signal to stop is the run of false positives, not an empty queue.

## Audited

| Note | Audited | Headline findings |
|------|:-------:|-------------------|
| [transport-package-structure.md](transport-package-structure.md) | ✅ | 11 findings. `ServerExchange.detach()` undocumented; every file count wrong; note contradicted itself 5 vs 6 vs 9; map table structurally broken (rendered as truncated table + stray pipe-text); two dependency-edge claims exactly inverted; a `jetty → presence` edge invisible because it is written fully-qualified; `vellum.http.provider` default flipped to `auto`. |
| [server-package-structure.md](server-package-structure.md) | ✅ | Table was a fossil of the pre-`api` tree sitting directly beneath the update block describing the moves that invalidated it. Six of eight counts wrong, in both directions. An entire eighth sub-package (`server.tag`) missing. Three new top-level types unremarked. |
| [admin-package-structure.md](admin-package-structure.md) | ✅ | Four counts stale from one cause — the ADR 0001 admin/DTO slice — which this note never references. Rows still named five types that had relocated to `api.admin`; the `health` row's count was right, so nothing about it *looked* stale. |
| [presence-websocket-channel.md](presence-websocket-channel.md) | ✅ | Audited, then re-corrected during the transport sweep: it called Jetty the "opt-in" host, which the `auto` default retired. The first audit missed it because the stale fact lived in `ServerLauncher`, outside the presence code it scoped to. |
| [read-only-model-followers.md](read-only-model-followers.md) | ✅ | Gaps 1 and 2 closed in code after the audit (single-flight; stream detach + explicit follower budget). Its `DbTailNotificationTransport` reference is correctly labelled a sketch. |
| [realtime-pubsub-notifications.md](realtime-pubsub-notifications.md) | ✅✅ | Drove three code fixes: bounded + coalescing SSE queues, async publish off the committing thread, READ-revocation drop. Status honestly records the fleet bridge as unbuilt. **Re-audited** during the persistence pass: its `RepositoryHttpServer.java:891-921` citation was correct at the first audit and is now wrong, because the four commits that came out of that audit added ~175 lines above `streamVersionEvents`. The sweep invalidated a citation in a note the sweep had already passed. |
| [projection-cache-reference-implementations.md](projection-cache-reference-implementations.md) | ✅ | Three audits (cards vs code, options vs each other, note vs code). All seven options now shipped. |
| [jsonschema-binding-seam.md](jsonschema-binding-seam.md) | ✅ | The Status block was careful; the body had not kept up with it. Central `JsonBinding` code block matched nothing in the repo (every signature differed; `SchemaPath` exists nowhere). `LayeredBinding` presented as the composer — never built. `HalBinding` sat in the chain while Status said "all four … are now built" and listed four without it. `MappingReport` — the design's own answer to its stated failure mode — absent and unacknowledged. |
| [emfjson-binding-seam.md](emfjson-binding-seam.md) | ✅ | One finding, from the sweep above: claimed `MappingReport` "enforces" the fidelity discipline for the plain-JSON seam, in the present tense, about a type that has never existed. |
| [vellum-sdk.md](vellum-sdk.md) | ✅ | **The whole browser tier is absent** — 500 lines on "packaging Vellum's client tiers into an SDK" that never mention ADR 0015's `@vellum/client`/`react`/`vue`/`svelte`/`desktop`, while §1 still says Vellum ships the RCP workbench plus the CLI. Not a wrong detail but a confidently incomplete document, which is harder to catch. Scoped explicitly to the Java SDK. Plus: the admission guards are `DeferWhileDirtyGuard`/`IdleOnlyGuard`. Everything else verified accurate, including the full tier map. |
| [persistence-and-fleet-coordination.md](persistence-and-fleet-coordination.md) | ✅ | Prose accurate throughout; **six of fourteen `File.java:NN` citations pointed elsewhere**. Worst case: a `reencode()` citation landed on `rewriteOnRead` — the *other* mechanism, the one the same sentence contrasts against — so the pointer resolved to something wrong rather than to nothing. All fourteen converted to method references, which survive edits and are checkable by the missing-symbol grep that line numbers are structurally invisible to. |
| [reservation-conflict-detection.md](reservation-conflict-detection.md) | ✅ | One finding: `MultiAttribute` missing from the vocabulary table — `ReservationContributors.standard` returns six contributors, the table listed five. Third instance of "a table describing a set that later grew". Plus the stale `emf/` prefix, swept into three siblings. |
| [tier-a-client.md](tier-a-client.md) | ✅ | Its Status said the RCP UI is "the spec's *reference* frontend (**not in this repo**)". It is in this repo — `repository-rcp`, the whole Vellum Workbench. Plus stale `transport/` paths for the three clients. |
| [tier-b-buildout.md](tier-b-buildout.md) | ✅ | Every artefact exists and the `editsession.server` package note is accurate. Stale `transport/` paths for `EditViewHttp{Server,Client}` (the note's package-note block covers `editsession` only), and a sentence spliced mid-edit (". and a self-contained…"). |
| [tier-bc-client.md](tier-bc-client.md) | ✅ | One stale path: `transport/http/AdminHttpServer` → `transport/http/server/`. Everything else verified, including both distinct `RepositoryGateway` classes. |
| [version-format-migration.md](version-format-migration.md) | ✅ | **No findings.** `FORMAT_1`/`FORMAT_2` match the codec exactly, all three golden fixtures exist, and its "there is no `FORMAT_3`" is deliberate and correct. |
| [join-merge-policy-seam.md](join-merge-policy-seam.md) | ✅ | **No findings.** Every named artefact exists across all three tiers it claims (core `JoinSemilattice`/`FeatureJoins`/`JoinMergePolicy`, kit `PolicyMerge`/`RegisterJoin`/`JoinMisfireLog`, RCP `ConflictPolicyService`/`ConflictsPreferencePage`/`FeatureJoinDialog`), and `MisfireListener` is nested in `JoinMergePolicy` with the `NONE` no-op default exactly as described. |
| [rubric-metamodel-grammar.md](rubric-metamodel-grammar.md) | ✅ + **fixed** | Every artefact exists. The finding — **the grammar stated twice, as `rubric.schema.json` and again in `RubricParser`, with nothing asserting the two agree** — has since been closed by `RubricSchemaConformanceTest`, a two-way correspondence pin (parser-accepts ⇒ schema-validates, parser-structurally-rejects ⇒ schema-rejects, semantic rejections pinned as parser-only *by design*). Verified by fault injection in both directions. |
| [emf-extlibrary-sample-app.md](emf-extlibrary-sample-app.md) | ✅ | **The note was right and the code was stale** — the first inversion in this sweep. Its "all ten scenes running and asserted" checks out; `ExtendedLibraryTour`'s own javadoc still described scenes 5–10 as "scaffolded for later" and claimed the spine "does not yet edit" the enum / feature map / unsettable features that `emfBreadthScene` edits. Two inline comments said the same, and the `todo(…)` "[scaffold]" helper was dead. Comments corrected, dead helper removed, module green. |
| [emf-goldenpaths-sample.md](emf-goldenpaths-sample.md) | ✅ | Status said "19-scene"; the tour runs **29** — and the note's own Realized section says "**Twenty-nine** asserted scenes" seventy lines below. Third self-contradicting count in the sweep, and the first where spelling one out in words hid the pair from any grep. The summary is the part most likely to rot: it must change whenever anything else does, and it is where most readers stop. |
| [emfstore-test-harvest.md](emfstore-test-harvest.md) | ✅ | **No findings, and the only count in this sweep that matched to the digit**: 19 harvest classes, 68 `@Test` methods, exactly as claimed. Its set lives in one package under one naming convention, so re-verifying is one `find`. The counts that rotted elsewhere described sets scattered across modules. Durability tracks cost-to-re-verify. |
| [vellum-sdk-cookbook.md](vellum-sdk-cookbook.md) | ✅ | **No findings, structurally.** Its drift-guard claim was verified by fault injection, not taken on trust: injected one extra space into one quoted block → `docBlocksMatchTheCompiledRecipes` failed by name; restored → green. The only note in the set with a mechanical relationship to the code it describes, and the only one that has stayed exactly true with no discipline required. |
| [vellum-sdk-golden-paths.md](vellum-sdk-golden-paths.md) | ✅ | **No findings.** All six options are marked BUILT and all six are; every named artefact exists (`WorkspaceProject`, `EmfWorkspace`/`EmfWorkspaceProject`, `cli.LocalServer`, `RemoteChangeWatch`, `SyncResults.orThrow`). Its "ten-scene tour" reference to `vellum-sdk-emf-sample` was independently confirmed in batch 8. |
| [vellum-rcp-history-browser.md](vellum-rcp-history-browser.md) | ✅ | Its §5 row model is a pre-implementation sketch (`HistoryRowVM`, markers as four separate fields, lane a `String`) under a Status saying "done". Built as `clientkit.history.HistoryRow(HistoryEntry, Set<HistoryMarker>, int lane)`. Marked as sketched, with the built shape above it and why the factoring is better. |
| [vellum-rcp-share-checkout.md](vellum-rcp-share-checkout.md) | ✅ | One wrong type name: `ProjectHandle` → `ProjectSpaceHandle`. |
| [vellum-rcp-local-server-and-acl.md](vellum-rcp-local-server-and-acl.md) | ✅ | **No findings.** All seven `VELLUM_*` env vars it names are genuinely read — via `ConfigSource.env`'s generic `vellum.x.y` → `VELLUM_X_Y` transform against `VellumConfigKeys`, not literal `getenv` calls. Grepping for the literal name is the wrong probe and would have produced four false "missing" flags. |
| [vellum-rcp-packaging-and-tests.md](vellum-rcp-packaging-and-tests.md) | ✅ | Its §9 reproducibility items are correctly written as *prospective*. The SWTBot tier it claims is real (35 test classes over `WorkbenchBotTest`). Chasing its `SOURCE_DATE_EPOCH` mention into the checklist is what surfaced the Dockerfile finding below. |
| [vellum-rcp-developer-perspective.md](vellum-rcp-developer-perspective.md) | ✅ | **No findings.** `com.vellum.workbench.dev` exists with `DeveloperPerspectiveFactory`, `SyncTraceView`, `ChangePackageInspectorView`, `ServerStatusView`, `UserManagementView`, over the kit's `DiagnosticsRecorder`/`ChangePackageInspector`. |
| [production-readiness-checklist.md](production-readiness-checklist.md) | ✅ | **A checked box that was false, on the highest-stakes document in the set** — see [the deployment finding](#resolved-the-container-build). Downgraded to `[~]` with the specifics, then fixed in the tooling and restored to `[x]`; the checklist is 57 of 57. |
| [admin-operator-ui.md](admin-operator-ui.md) | ✅ | Every artefact exists (`AdminHttpClient`, the OpenAPI spec, `admin-ui.html`, all three tests, the `/admin/events` SSE route). Two stale role-split paths — `transport/http/{Admin…}` → `.../server/` and `.../client/` — the **fifth** note carrying that prefix. Plus `AccessDenied` → `AccessDeniedException`, which is what `statusFor` actually matches. |
| [workspace-admin-parity.md](workspace-admin-parity.md) | ✅ | A note that explicitly promises to "stay in step with the code", and its numbers do: `LocalBlobCache.DEFAULT_MAX_BYTES` is 64 MiB exactly as claimed, and the web `Memory`/`WebStorage` session stores are real. But its `CredentialStore` row listed three implementations where the client-side interface has **four** — `EquinoxSecureCredentialStore` in the RCP tier binds the same interface. Fourth instance of "a table describing a set that later grew". |
| [vellum-rcp-startup-font-prewarm.md](vellum-rcp-startup-font-prewarm.md) | ✅ | **No findings.** `AwtFontPrewarm.start()` really is the first statement in `WorkbenchApplication.start`, before `PlatformUI.createDisplay()`, with the reasoning in a comment beside it; `UiFreezeWatchdog` exists as the note says. |
| [offline-torture-test-harness.md](offline-torture-test-harness.md) | ✅ | Status said "Tier-A skeleton prototyped"; Tiers **B, C and D** are all built, and this note's own body says so in its realization sections. Summary lagging body again — the same shape as `emf-goldenpaths-sample.md`'s 19-vs-29. |
| [spa-offline-torture-test-harness.md](spa-offline-torture-test-harness.md) | ✅ | Status said "Tier-WA spine prototyped"; **WB and WC are both built** (`e2e/run-wb.mjs`, `e2e/run-wc.mjs`), and each file's header cites *this note's build order* as the step it implements. Here the body was stale too — the build order still said "Then Tier WB / Then Tier WC", and a bullet still called scaling the live E2E future work. Corrected in all three places. |
| [README.md](README.md) (the design index) | ✅ | **Complete both ways** — every note on disk is indexed here or in the RCP sub-index, and every link resolves. Given a Status line, plus a correction to its opening claim: "grounded in the source tree, so a note and the code stay in step" described an intent, not a mechanism, and this sweep is the evidence. It now points at this ledger and at the one note that *is* mechanically pinned. |
| [vellum-rcp-index.md](vellum-rcp-index.md) | ✅ | **No findings.** Every `vellum-rcp-*.md` note is listed, both ways. Its milestone tables record *scope and required extensions*, never build state — which is why they never went stale while eleven drill-down Status lines did. Given a Status line saying exactly that, and pointing at the drill-downs for build state. |
| [reserved-structure-metamodel.md](reserved-structure-metamodel.md) | ✅ | Marked "draft / sketch"; the layer **ships** as the 13-file `client/workspace/directory` package plus `StructuredEmfRepository`/`ResourcePerModelMapper`, exercised as Golden Paths scene 24. Its own sketch names (`ProjectStructure`, `StructuredSync`, `IncrementalCheckout`) are not the built ones — flagged, since a reader would otherwise grep for types that never existed. |
| [vellum-offline-client.md](vellum-offline-client.md) | ✅ | Marked "draft / spec"; built **twice** — the Java `ProjectSpace`/`DurablePendingLog`/`WorkspaceStore` line, and again for the browser under ADR 0015, the two pinned by the merge-parity corpus and the WA/WB/WC harnesses. |
| [production-readiness.md](production-readiness.md) | ✅ | Marked "gap analysis, not built"; its roadmap was executed. The sibling checklist stands at 18 of 18 tracked items over 57 acceptance criteria, all complete — the one this sweep downgraded (the container build) has since been fixed. Status now separates the durable part — *why* each item was P0/P1/P2 — from the current state, which lives in the checklist. |
| [history-audit-projection.md](history-audit-projection.md) | ✅ | **No findings.** "Sketch / proposal (not built)" is exactly right: no projection, read-model or projection-store artefact exists. The one draft in the set whose status was still true. |
| [vellum-rcp-model-repositories-vs-emfstore.md](vellum-rcp-model-repositories-vs-emfstore.md) | ✅ | **No findings.** A comparison/gap-analysis genre that makes no build claim about itself; its upstream EMFStore class names are deliberate references to another project, which is why triage flagged 37 of them. |
| [customizing-conflict-detection.md](customizing-conflict-detection.md) | ✅ | Grounded-in paths only: `emf/EmfModelMapper` → `clientkit/emf/`, and `SoftConflictService` listed under `integrity/` when it lives in `server/`. Every named artefact exists. |
| [vellum-rcp-history-browser-tree.md](vellum-rcp-history-browser-tree.md) | ✅ | 2 findings, both the same defect: a "Grounded in (**current code**)" block and a "what is **not** present" paragraph that were true the day the note was written and false ever since the note's own Phases 1–3 shipped. The view is no longer "a flat `TableViewer`", and the claim of "no custom SWT cell-painting anywhere in `repository-rcp`" is refuted by `HistoryBrowserView`'s own `SWT.PaintItem`/`MeasureItem` listeners into `HistoryGraphPainter`. Both re-tensed and marked historical. All 16 named artefacts exist (9 of them in the Tycho bundles, which a `repository-*/src` glob misses). |
| [jsonld-model-mapper-seam.md](jsonld-model-mapper-seam.md) | ✅ | **No findings.** Its Status block reconciles the sketch against the built form in detail, point by point, including where the concrete model diverged. `DOCUMENT_ROOT` exists as documented. This is the note the others should be measured against — the difference is that its author wrote down what changed *while* changing it. |
| [errors-across-the-worker.md](errors-across-the-worker.md) | ✅ + **fixed** | **No findings in the note; one in the code it describes.** Every claim verified — the wire form's five fields, all four named extras, `TypeError`-stays-plain, the unknown-name fallback. Its §4 claim that a test asserts every exported error subclass is registered is true and the assertion is a strong one (both directions, plus a `>10` floor so the class filter cannot pass vacuously). But `errors.ts`'s own javadoc pointed that assertion at `errors.test.ts`, which does not exist — it lives in `runtime.test.ts`. Pointer corrected. |
| [lease-renewal.md](lease-renewal.md) | ✅ + **fixed** | **No findings in the note.** Every number checks: 30 s lease, 10 s renewal on both tiers, one daemon thread, `ZERO` disables, both metric names, both lock stores' three renewal conditions. The fix is in the code: `SynchronizationController` carried **two consecutive javadoc blocks**, so the 1,800-character block documenting `withPreCommitValidator` was orphaned — javac attaches only the last — and that method had no javadoc at all. The orphaned paragraph is the one that says *"a javadoc that names a collaborator is a claim about the code, and it decays exactly like a test does: silently, and while everything still compiles."* It had detached, silently, while everything still compiled. Reattached. |
| [sync-retry-backoff.md](sync-retry-backoff.md) | ✅ | **No findings.** All three defaults match `SyncRetry` to the digit (30 s deadline, 5 ms→500 ms backoff), every named method exists, and `RebaseLoopsWaitTest`'s own javadoc records the same three widenings and tenth instance the note claims. The guard asserts it found sources of every extension it scans, so it cannot pass vacuously. |
| [browser-locked-sync.md](browser-locked-sync.md) | ✅ | **No findings.** `syncLocked` is on the mutating-methods list as claimed; `acquireLock`/`releaseLock` required and refused without, `renewLock` optional; `already-exists`/`last-admin` propagate; the durable idempotency token is real; the browser's retry budget is the same 30 s wall-clock deadline as the Java tier's. |
| [benchmark-harness-failure-shapes.md](benchmark-harness-failure-shapes.md) | ✅ | **No findings.** All eight shapes trace to code. §2's node sweep is `FleetConnectionPoolBenchmarkTest` — "1 to 16 nodes, medians of three runs", 480 edits a run, untimed warm-up passes, each with the note's own reason beside it. §3's 180 s deadline is a named constant cross-referencing the benchmark that forced it. §8's rule (`landed == expected`) is asserted in three benchmark classes. The withdrawn claims are preserved beside the tables that produced them, as the note says. |
| [deployment-sizing-and-tuning.md](deployment-sizing-and-tuning.md) | ✅ | **No findings.** All four cited benchmark *methods* exist under the exact names given — method-level citations, the form the persistence audit converted line numbers to, and they survived. The note deliberately holds almost no raw numbers and the few it quotes are guarded by `SizingGuideTest`. |
| [low-bandwidth-transport.md](low-bandwidth-transport.md) | ✅ | **No findings.** `MIN_WORTH_COMPRESSING = 512`, the inflate-then-cap ordering is the real code and its javadoc gives the same reason, `GzipOnTheJsonPortTest.aBodyThatInflatesPastTheCeilingIsRefused` exists and asserts the compressed body is under the ceiling first, and the note's three manifest rows are exactly three. Its struck-through §5 bullet corrected by §8 is the discipline this ledger asks for, applied by a note to itself. |
| [proving-a-test-earns-its-place.md](proving-a-test-earns-its-place.md) | ✅ | **One finding: "this reactor's 613 Java test sources", twice, in the present tense.** No definition of the corpus yields 613 today — 733 `.java` under `src/test`, 685 `*Test.java`, 652 declaring `@Test`. The scan's conclusions survive ("fires on 1% of the corpus" is six classes at either size; the 145 and seventeen figures are recorded measurements), so what is stale is only the size of the population, restated as current. **Exactly the shape of the header corrected in this same sweep**, in the note that is *about* measuring a corpus before trusting a claim about it. |
| [testing-the-apparatus.md](testing-the-apparatus.md) | ✅ | **No findings.** Targeted pass over its structural claims rather than a line read of 52 KB, and stated as such: `ModuleBoundaryTest`'s three `ClassFileImporter` scopes match "three importers"; the tier and guard counts it quotes are consistent with the suites they name. |
| [choosing-a-change-recorder.md](choosing-a-change-recorder.md) | ✅ | **No findings.** Exactly four `implements ChangeRecorder` in the tree — `ApiChangeRecorder`, `CommandStackChangeRecorder`, `TransactionalChangeRecorder`, `NotificationChangeRecorder` — and the JSON-LD editors are correctly excluded, since neither implements the interface. |
| [the-falsification-manifest.md](the-falsification-manifest.md) | ✅ | **No findings.** Its "107 rows to 191 in two days" is explicitly historical; the *current* count is deliberately left to the readiness checklist, where `FalsificationManifestTest.theReadinessChecklistQuotesTheRealRowCount` guards it — 277 real rows (325 lines, 48 comments), checklist agrees, reactor green. Worth noting anyway: the note's cost argument was written at 191 rows and the file is now 45% larger, so the argument's own subject has outgrown the figure it was made with. |
| [the-performance-harness.md](the-performance-harness.md) | ✅ | **No findings — and a recount trap worth recording.** 24 benchmark classes: 20 JUnit, 4 `main` programs. 18 files carry the bench annotation, 16 at class level and 2 at method level, as claimed. A naive recount of `@Test` in those 18 gives **28** against the note's **27** — and the note is right: `HundredClientContentionBenchmarkTest` has four `@Test` and three gated, the fourth being an ungated correctness check the note describes in the next paragraph. The note counts what the gate *enables*; the grep counts what `@Test` *declares*. **A recount that disagrees with a careful number is a hypothesis, not a finding.** |
| [the-torture-harness.md](the-torture-harness.md) | ✅ | **No findings.** "Fifty-two test methods live in the torture package and only eighteen are behind the gate" is exact: 52 `@Test`, 18 `@EnabledIfSystemProperty`, counted across all eleven test classes in the package. |
| [the-browser-torture-tiers.md](the-browser-torture-tiers.md) | ✅ | **No findings.** `wa-harness.mjs` is 981 lines, 19 base specs, 59 under `--soak` (two runs of twenty added), and the floor is keyed on the command line rather than the `soak` flag — with the harness's own comment giving the same reason the note does. "Two of the nineteen fixed seeds genuinely do not reach every family" is the harness's own javadoc. CI workflow present. **Later finding, and it is one this audit walked past.** The audit checked that the family-coverage assertion was real — across the suite, deterministic, falsifiable — and it is. It did not ask **whether the set it is complete over is the whole set**, and it is not: `OP_FAMILIES` held six and `WireCodec` encodes eleven. So this note's §6 recorded a suite whose claims were "all about two thirds of the operation set" while itself making a narrower version of the same mistake in the sentence that fixed it. The constant is renamed to `GENERATED_FAMILIES`, the summary line says six of eleven and where the other five run, and the generator is **not** widened — that needs five new families in the harness's own model — so it is recorded as owed. The note now carries this as a third anti-vacuity finding beside the two it already had. *The reviewable lesson is about the audit, not the harness: verifying that a completeness assertion is genuinely asserted is a different question from verifying that its universe is the real one, and the first can pass cleanly while the second fails.* **And then the generator was widened after all, which produced two more findings — the sharpest in this whole line of work.** All eleven families now generate: `mapPut` (keyed-map put, with a rotating four-key space so replacement and its non-null `oldValue` are exercised rather than every put being a fresh insert), three move intents, and a `composite` over two sub-operations on **disjoint** features of one element — disjoint because `realize` reads the actor's state once, so a second sub-operation on the same feature would record an `oldValue` or index taken from before the first applied, and the wrapper is what is under test rather than this function's bookkeeping. A move intent carries two **fractions** rather than two indices, because an index generated against the spec would be wrong against whatever list the actor actually holds by realization time. **Finding one: widening needed a change to the seed model, not to the probabilities.** On the first widened run the three move families reached the oracles in **2–3 of 19** scenarios, because every indexed feature started empty and a move over a list of fewer than two entries emits nothing — `moveWithin` returns `null` there deliberately, since *a move over a one-entry feature is a no-op that still reports as driven*. Raising the roll probability would have bought more attempts at a list still too short. Seeding genesis with two entries in every indexed feature took them to **13–16 of 19**, and seeding is also what makes a move meaningful under contention: two actors can reorder a list that exists at the shared base, and cannot both reorder one that one of them is still creating. All five new families were falsified by dropping each intent in turn and confirming the coverage assertion names that family and only that family. One existing oracle moved with the model and the move is worth recording: the token-crash scenario asserted `tags.length !== 1`, which was really an assertion about genesis, and it went red the moment genesis seeded the indexed features — **reporting a double-apply that had not happened**. It now counts occurrences of the added value, which is what the scenario means and is immune to the baseline moving. **Finding two, and it is a lesson about measurement rather than about maps.** The adversarial workload now writes victim-valued keyed-map entries, which put a long-standing comment to the test: keyed maps went unscrubbed in this harness's delete path *only because nothing produced one*, and the comment promised a future generator producing them would "fail loudly rather than pass silently". A scrub was written, and the 19 base scenarios were then run **with it and without it**: 14 committed packages carried a ref-valued map entry, 9 deletes were committed against a head already holding one, and **zero states dangled either way**. Zero-either-way is the signature of unfalsifiable code, so the scrub came out — and the removal survived exactly as long as it took to run `--soak`, where **three of the forty extra scenarios died naming the exact edge**: `server rejected an invalid change package (e0.index map value references absent victim-0)`. The scrub went back in; 59/59 soak green with it, 56/59 without. ***A measurement over a workload is a claim about that workload.*** "Removing it changed no outcome" was true of the 19 base scenarios and false of the suite, and from inside the smaller run the two are indistinguishable — telling them apart is what the wider workload is *for*, and this is the first time in this ledger the soak has earned its keep by contradicting a conclusion rather than by finding a bug. What clears the edge in the easy cases is the **merge** path (a rebased package carries the `map … newValue: null` the merger re-recorded, via `Merger.scrubDanglingMapEntries`), and the soak's longer divergences produce deletes that never take it. Two facts sit either side of that, both checked rather than assumed: raw `applyOps` of a bare `createDelete` does **not** remove an inbound keyed-map edge — measured directly against the bundle — so a client really is responsible for the scrub; and the production client `ApiChangeRecorder.delete` **has** scrubbed keyed maps, key and value, since the feature-map omission was fixed. So this was never a production defect. **The harness's simulated client was simply less well-behaved than the real one**, which is its own kind of finding and the quieter of the two: *a simulation that models a worse client than production makes every oracle above it weaker, and nothing in the run says so.* WA green at both scales after the widening: 19/19 base, 59/59 soak, all eleven families reaching the oracles at both. **Full reactor run afterwards: BUILD SUCCESS, 26 modules, 3,318 tests, 0 failures, 0 errors, 54 skipped, 7:14.** The integration-tests module alone ran 1,142 of those, which is where the 123 doc guards and `SourceIsTextTest` live — so the prose edits of these two turns, this ledger's own rows, and the re-locked `rendered.lock` are green under the real build rather than under a targeted `-Dtest=` run. **What that green does not cover is the whole subject of these two turns, and the row would be misleading without the sentence.** The reactor runs the Java side. Tiers WA, WB and WC and the five-stage merge-parity gate are not in it — they live in `transpiled-engine.yml` and `browser-e2e.yml` — so "full reactor green" is evidence about the Java tree and is evidence about *nothing* that was changed in `wa-harness.mjs`, `run-wb.mjs`, `run-wc.mjs` or `model-oracle.mjs`. Those were run directly, and their numbers are the ones above. **One thing was caught by asking that question rather than by any run.** `wa-harness.mjs --selftest-shrink` is a third mode, invoked by CI and by neither the reactor nor the two commands used all turn, and the generator change put it at real risk: the planted `orphan-ref` fault only reaches a plan if a reference edit is generated, and the widening moved `refVictim`'s probability band to make room for five new intents. It still passes — the planted fault first fails at seed 1, the 71-step plan minimises to **1 step** (`refVictim`), the minimal repro still fails, and two shrink runs agree — but nothing that had been run up to that point would have said so if it did not. *A green build is evidence about what it executed, and the list of what it executed is rarely the list you were thinking about.* **And running the rest of that list immediately proved the point: WB's soak was red, and had been for two commits.** The five parity runners pass (25/25 values, 25/25 text, 25/25 digests, 8/8 cross-order, 8/8 oracle; worker 25/25 under the write lock, session 25/25 over 50 locked mutations, store 25/25 through open → record → update → reopen, conflicts 18/18) and both browser tiers pass in base mode — but `run-wb.mjs --soak` failed on `SOAK: the parked round-1 package spanned the six families these tiers drive`. **WB has two workloads**: the always-on checks and a separate builder behind `--soak`. Widening the first and the `DRIVEN_FAMILIES` constant left the second building six-family packages against an assertion that now compares against eleven. *The assertion did its job perfectly — it exists to notice exactly this, and it noticed.* **A check can be correct, red and invisible at the same time**: the gap was in what was executed, not in what was asserted, and `40/40 ✓` is what a half-widened tier looks like from outside. The soak workload now carries all eleven, and the two families that add nothing needed oracles of their own. `map` is additive with a fresh key per round, so it takes the same exactly-R form as the lists. The three **move** families add nothing at all — **and the first oracle written for them was wrong in a way only the falsification could show.** It gave each user one seeded pair, swapped it every round, and read the final order as a parity check on how many swaps survived. Dropping round 2's move was then injected and the run stayed **green**: a move whose `value` no longer sits at its `oldIndex` is a no-op, so losing round 2's move also invalidates round 3's, two swaps go missing, and the parity is restored. ***A count-parity oracle over operations that invalidate one another is satisfied by exactly the cascade it exists to detect.*** Rewritten to one seeded pair **per round** — round r reorders only `mv${i}r${r}` — so nothing cascades and a single dropped move leaves exactly one pair in seed order. Re-falsified afterwards, three injections each naming its own clause and only its own: dropping round 2's `moveAttr` fails the move clause, dropping round 2's `map` put fails the keyed-map count, and dropping the composite's second sub-operation fails the composite clause (which is read by the effect of **both** halves, because a wrapper can survive a rebase while losing half of what it wrapped). The anti-vacuity floor moved with the suite, 34 → 40 and 43 → 52, and the stale value is worth recording for **how** it failed rather than that it did: it still caught the case it was written for — a `--soak` that silently does not take effect lands on 40, under the old floor of 43 — but its margin had become slack worth nine clauses, so a soak run dropping three quarters of its soak assertions would have passed. *A floor is a claim about the size of the suite, so it goes stale exactly when the suite grows, which is the moment nobody is looking at it.* Final: five parity runners green, **WB 40/40 base and 52/52 soak, WC 22/22 base and 22/22 soak** (three browser processes under soak, not two). **The other tiers were then swept for the same gap — a second, narrower workload behind the soak flag — and none has one.** WC's `--soak` scales the actor count only (2 → 3 processes) over the same builders; WA's adds 40 specs through the same `genIntent`/`realize` (its soak family counts run 48–59 across all eleven); and every `-Dvellum.torture=true` soak on the Java side calls `TortureHarness.run(ScenarioSpec…)` with the same `EditGenerator`, which already covers all fifteen `OpKind` buckets including `MAP`, the three moves and `COMPOSITE`. **The sweep found a different gap in the same family instead.** Every gated Java soak discards its `Result` and asserts nothing of its own, relying entirely on `ConvergenceOracle` — and the oracle has no anti-vacuity guard, because **a run that commits nothing converges trivially**: every replica is still sitting on the shared base. The always-on tests all assert something about the `Result` (`totalCommits() > 0`, full-catalog coverage); the gated ones — 50 seeds, unattended, in the slowest tier — assert nothing, which is the WB shape restated: *the weaker path is the one nobody looks at, and that is why it is weaker.* Falsified in both directions with `withRounds(0)`: the vacuous soak **passes silently** without a guard and **fails by name** with one. The guard now lives in `TortureHarness.run` rather than in each test, so no future gated method can forget it. Worth noting where the reasoning already existed: the `Result` record's javadoc applies exactly this argument to the three optional fault axes — *"a run can schedule cuts and trip none of them, and would then pass while testing nothing new"* — and never to the workload that is always on, because a workload that does nothing is not a configuration anyone chooses. It is a defect, which is what a guard is for. **And the sweep caught a measurement error of the auditor's own, which belongs here more than any of the above.** The command used for several turns to report "123 doc guards green" was `-Dtest='com.humanfactor.emf.repository.it.docs.*'` with `-Dsurefire.failIfNoSpecifiedTests=false`. Surefire's `-Dtest` takes class-name and path patterns, not package globs, so it matched **nothing** — and the flag, added earlier to quiet Surefire's *"No tests matching pattern … were executed!"*, turned that refusal into `BUILD SUCCESS` in seven seconds. The counts were then read out of `target/surefire-reports/`, populated by an earlier full reactor build: **stale reports, reported as a fresh run.** Re-run with the correct pattern (`-Dtest='com/humanfactor/emf/repository/it/docs/*Test.java'`) the doc guards are 123/123 green, so the number was right all along — *which is the worst case, because nothing in the output looked wrong.* The reactor run recorded above is what actually backs the doc edits up to that commit; the two turns after it were unverified until now. ***A `-D…=false` that silences a complaint is a guard being switched off, whatever it is named — this one is called `failIfNoSpecifiedTests`.*** **The gated suite was then run for real, which is the first time in this ledger it has been: `-Dvellum.torture=true` over the whole torture package, 52 tests, 0 failures, `Skipped: 0`, 7:52.** The zero is the load-bearing number — it is what says the property took effect and all eighteen gated tests actually executed, rather than the 18-skipped shape every reactor build reports. Every soak passes with the new guard, so no legitimate gated scenario was relying on being vacuous. Slowest tiers by a distance: real-thread contention 202 s and HTTP 175 s, which is why these are gated at all. **Then the generator was widened once more — element-valued map keys — and the promise attached to the scrub turned out to be false.** The rewritten scrub comment had said keys went unscrubbed *only because the generator never produces an element-valued key*, and that the referential-integrity oracle "checks both, so a generator that starts producing them fails loudly rather than passing silently". `mapPutKeyed` now writes a map keyed by an element (a victim in adversarial mode, a stable seed otherwise) into its own `byElement` feature — **and the suite stayed green**: 19/19 base and 59/59 soak, over **177** committed element-keyed entries at base scale and **2,218** under soak, **two of them dangling** — a key naming an element the same package deleted, accepted by the simulated server, which validates with that very oracle. **The clause was structurally unable to fire.** A map *value* is a `MapValue` (`{ref:"<id>"}` or `{dat:…}`); a map *key* is a tagged **value** (`{k:"ref", v:"<id>"}`), because `WireCodec` encodes a key with `encodeValue`, where an element id is simply the `ref` kind. The oracle read `entry.key.ref` for both — *two edge kinds, two shapes, one reader* — so a dangling-key check could not detect a dangling key, under a javadoc that named the case explicitly ("a keyed map's key is an edge too: the model permits element-valued keys"). Reading the key's real shape turns the two into named failures (`e2.byElement map key references absent victim-0`), and scrubbing keys as well as values on delete turns them green. Both halves falsified separately: drop the key branch of the scrub and exactly those two scenarios go red by name. ***And the third injection explains the entire history: revert the oracle to the broken shape while keeping the scrub, and the suite is green.*** A wrong check is observable only where the defect it looks for actually occurs, so a codebase that never produces that defect preserves the wrong check indefinitely — reading as rigorous the whole time. This is the sharpest form of the session's recurring lesson, because here the check was not missing, not vacuous, and not disabled: it was **present, executed on every run, and shaped wrong**. Production was never wrong on either half — `ApiChangeRecorder.inboundMapEntries` matches `viaKey || viaValue`, and `ReferentialIntegrityConstraint` tests `getKey() instanceof ModelElementId` — so, for the second turn running, the finding is that the *simulation* modelled a client and an oracle weaker than the ones they stand in for. WA green afterwards at both scales, all eleven families at both. **And the debt that sentence recorded — "the merge-parity corpus carries no element-keyed map" — was paid in the next turn, where it turned out to be larger than stated.** The corpus held **no `MapOperation` at all**, string-keyed or otherwise: `map` was not among the loader's six `REQUIRED_FAMILIES` because the corpus was six. Two fixtures now carry it, both element-keyed, which is the harder shape: `map-element-keyed-disjoint-keys` (two puts at different element keys — MERGED, 0 decisions, both survive) and `map-element-keyed-same-key-conflict` (two puts at the *same* element key — MERGED, **1 decision**, `PreferLocal`). The second is the one that pays: key equality is over `ModelElementId` rather than over a string, so it is the only fixture that takes an element-keyed map through the **conflict detector**. The base is seeded with an entry rather than starting empty, for two reasons that both come from how this gate works — the corpus compares the `base` encoding byte for byte as well as the merged one, so a pre-existing entry puts the element-key wire form on *both* sides of the comparison, and it gives the same-key scenario a non-null `oldValue`, the half of `MapOperation` a fresh insert never exercises. All five runners green: **27/27 values, 27/27 bytes, 27/27 digests**, plus worker 27/27 under the write lock, session 27/27 over 54 locked mutations, store 27/27 through open → record → update → reopen, conflicts 18/18; the browser-side vitest consumer 7/7. `REQUIRED_FAMILIES` gained `map` as its seventh entry — and deliberately **not** the other four, because the three `move*` families and `composite` are driven in the browser torture tiers and have never been through this gate, so naming them would turn a floor into a wish. *The constant is `REQUIRED_` and not `ALL_` for exactly that reason, which is the `ALL_FAMILIES` lesson applied before rather than after.* Falsified three ways, and the middle one is the most instructive. Corrupting the merged element key to a different but valid id fails the value stage and the text stage. Corrupting **only** `mergedDigest` fails the digest stage at 26/27 while the other stages stay green — *the stages doing different jobs rather than one of them missing something*: the digest stage compares the browser's hash against the JVM's recorded hash, so moving the project text does not move it, and reading that green as "the digest stage is blind" would have been wrong. Deleting both fixtures leaves 25, comfortably over the count floor of 19, and the family clause names what went — `missing: map` — which is the clearest demonstration yet that *a content assertion catches what a count floor cannot*. **The remaining four families followed immediately, so the corpus now spans all eleven.** Five fixtures over one seeded base (`orderedLists`): `moveattr-reorder-vs-add` (a reorder and an append on one list — `[a,b]` + move + add ⇒ `[b,a,c]`), `moveref-concurrent-opposite-moves`, `movefeaturemap-reorder-vs-add` (⇒ `[n2,n1,n3]`), `composite-independent-merge`, and `composite-vs-conflicting-edit` (**1 decision** — the conflict detected *through* the wrapper). The base seeds **three** reference entries rather than two, and the reason generalises past this corpus: a move over fewer than two entries cannot express a reordering at all, so it is a no-op that still reports as driven; and over exactly two, every move yields the same permutation, so two sides moving *different* values reach the same result and the concurrent case passes by coincidence — three is the smallest list on which two moves can genuinely disagree. `composite-vs-conflicting-edit` checks the effect of **both** sub-operations, because a composite can survive a rebase while losing half of what it wrapped and a fixture reading either half alone would pass on that. ***And one fixture was written expecting a conflict and does not produce one, which is the finding of this change.*** In `moveref-concurrent-opposite-moves` local moves `item` 0→2 while incoming moves `author` 2→0; the merger **composes** them, rebasing the second onto the first, and the head is `[author, b1, item]` — neither side's intended order, with **zero decisions**. That is a real semantic choice about concurrent reordering, it is not obviously the right one, and nothing in the tree stated it. The fixture pins it across the transpile boundary and its description now says what happens rather than what was expected — *a fixture whose description records the author's expectation instead of the system's behaviour is a comment that will be believed over the code.* Each of the four families falsified by deleting its fixture and confirming the loader names that family and only that family; reversing the merged order inside `moveattr-reorder-vs-add` — same three values, different permutation, still valid JSON — fails the value and text stages, which is `ProjectDigest` rule 3 showing up in the main corpus rather than only in a negative control. `REQUIRED_FAMILIES` is now exhaustive and **deliberately still called `REQUIRED_`**: it states what the corpus must not lose, and being complete today is a fact about the corpus rather than a claim the name makes. Every entry was added *after* the fixture satisfying it, because a name added in advance converts a guard that fails into a guard that cannot pass, and the usual repair for that is to delete the name. Five runners at **32/32** (values, bytes, digests; worker 32/32 under the write lock, session 32/32 over 64 locked mutations, store 32/32, conflicts 18/18), 416 browser tests, doc guards 123/123. **And the element-keyed map then went through WB and WC, which is where it had been missing all along.** Every `map` op the browser tiers drove used a *string* key, so the shape that distinguishes a map key (`{k:"ref", v:"<id>"}`, a tagged value) from a map value (`{ref:"<id>"}`, a `MapValue`) had crossed the browser boundary in no tier. It now appears in WB's convergence check (A), cross-tab recovery check (B), branch-isolation check (D) and soak, and in WC's trunk and branch contention per process — **WB 42/42 base and 55/55 soak, WC 22/22 base and soak**. Two choices carry it. The key **names an element the same package creates** (`note${i}` in WC, the round's own `note-${i}-${r}` in WB's soak), so each package holds a map entry keyed by something that does not exist until that package is applied — the case a rebase is most likely to get wrong, and the same reasoning the soak already applied to its multi-reference. And the assertions **read both halves of the key** — `e?.key?.k === "ref" && e?.key?.v === keyTarget` — because checking `v` alone would pass on a key that had decayed into a plain string, carrying the right id under the wrong tag, which is the WA defect rebuilt inside the check written to catch it. Four injections, each naming its own clause: dropping the op reddens A and B in WB and both "all eleven families" clauses in WC; dropping round 2's put reddens the soak's accumulation clause; ***and changing only the key's tag from `ref` to `s` — same feature, same id, same value — fails A and B***, which is the evidence these assertions are about the shape rather than about the entry merely being present. WB's anti-vacuity floor moved with the suite again, 40 → 42 and 52 → 55. **And asking the same question of WA turned up the gap one level finer than any family list can reach.** WA had been generating element-keyed maps since the turn that found the blind oracle — in its soak as well as its base, which is where the two dangling keys came from — but nothing could notice if they stopped. `GENERATED_FAMILIES` is a completeness claim at *family* granularity, and a `map` op is a `map` op whether its key is a string or an element, so string-keyed `mapPut` satisfies the family alone. Measured rather than assumed: disabling `mapPutKeyed` entirely left **19/19 base and 59/59 soak green**, the histogram's `map=18` quietly becoming `map=14` with nothing reading it. ***That is worse than an ordinary coverage hole because of what the shape is for**: the only reason `referentialIntegrity` can detect a dangling map key at all is that something generates the shape, so* **a guard that depends on a workload needs the workload asserted, or the guard quietly reverts to the state it was fixed from** *— invisibly, because the guard is still present and still green.* Closed with `SHAPE_PROBES`, a second and finer coverage assertion beside the family one: name-and-predicate pairs for distinctions a family list cannot express, aggregated across the suite and printed with counts in the same shape as the families (`every op SHAPE reached the oracles (map-key-is-element=15)`, 48 under `--soak`). Falsified both ways, and the second is the one a presence check would miss: removing the intent fails it, **and so does leaving the entry in place while decaying its key tag from `ref` to `s`** — a perfectly valid map op that is simply not the shape under test. Shrinker self-test re-run green afterwards (71 steps → 1, deterministic across two runs). **That question was then asked of the whole tree — *which guards can only fire because of a workload nothing asserts?* — and it found three, two of them outside this harness and one of them large.** The method was uniform: for each guard added to fix a defect, remove the workload rather than the guard, and see whether anything goes red. **(1) The parity corpus's value kinds.** `REQUIRED_FAMILIES` pins operations and says nothing about the values they carry, and the corpus is extremely concentrated: **ten of the thirteen kinds live in exactly one fixture each** (`d`/`l` in `attribute-double-formatting`, `t` in `attribute-instant-precision`, `bd`/`bi` in `attribute-arbitrary-precision`, `f` in `attribute-float-narrowing`, `b`/`sh`/`by` in `attribute-scalar-kinds`, `c` in `attribute-text-escaping`). Deleting `attribute-double-formatting` left the gate reporting **`31/31 fixtures agree ✓`, exit 0**, with `d` and `l` gone — the count floor satisfied at 31, the family floor untroubled because the fixture's family is `attribute` and twenty others supply it. *What that silently costs is the whole of the browser-digest §3 sweep*: eleven kinds crossed for the first time in that work and **three were broken**, and each of those defects is caught today only because a fixture still carries the kind. Closed with `REQUIRED_KINDS`, naming kinds rather than fixtures so the corpus stays free to move or rename a fixture but not to stop carrying a kind. **(2) The cross-order corpus's facet controls.** Stage five can only catch an oracle blind to a whole facet if some pair differs in exactly that facet, and `facet-sensitive-element-type` / `facet-sensitive-map-value` are those pairs — the ones that caught the browser oracle omitting `type` and `maps`. They are *also* negatives, so the `negative >= 2` floor is satisfied without them by the two order-sensitive controls: deleting both leaves **`6/6 pairs`, exit 0**, and — the full demonstration — **with them gone, re-breaking the oracle exactly as it originally was still reports `torture-oracle cross-examination: 6/6 pairs agree with the digest`.** The defect returns and the gate built to catch it agrees with everything. Pinned **by name**, because a count is satisfied by controls of the wrong kind and what stage five needs is not "two negatives" but "a pair that differs in a facet". **(3) WA's ref-valued map entries**, the other half of the shape argument above: the delete scrub's value branch is load-bearing (three soak scenarios die without it) only while something generates a ref-valued entry, and swapping `{ref: victim}` for a datatype left 19/19 and 59/59 green. Second `SHAPE_PROBES` entry. All three falsified after fixing, each naming its own cause: `missing: l, d`; `missing its facet control(s): …`; `never committed: map-value-is-reference`. One guard was checked and found **already disciplined**, and is worth recording as the counter-example: `BrowserSourceClosureTest` asserts `copied.size() >= 80`, `guarded >= 3`, `resources.size() == 2` and a non-empty per-root file set *before concluding anything from them*, which is precisely the habit the other three lacked. The fault axes are likewise clean — power cuts, node deaths and lost answers each carry a `> 0` witness plus an "axis is off unless asked for" control. **The sweep was then extended to the surface it had not covered — the Java doc guards, the conformance tests and the vitest suites — mechanically rather than by reading**: a scan for test methods that assert *inside* a loop over a derived collection while asserting nothing about that collection's size, which is the shape that passes vacuously when the collection comes back empty. Thirty-three candidates, almost all benign (benchmarks, and loops over `List.of(…)` literals that are non-empty by construction). Three of the four interesting ones turned out to be **floored by a sibling assertion in the same class** — `FalsificationManifestTest` has `rows.size() >= 5` and `sources.size() > 500`, `DeadApiScanLedgerExclusionTest` has `rows.size() >= 10`, `ConfigSurfaceClaimsTest` has `booleans.size() >= 8` — which is worth recording as the common safe case: the floor need not live in the method, only in something that fails the same run. **`SchemaSourceOfTruthTest` had no floor anywhere, and it is a pure claim of absence**: "exactly one production file may contain a `CREATE TABLE`". Changing one filter in its `productionSources` walk from `"java"` to `"kotlin"` was tried — **zero files walked, zero offenders, `Tests run: 1, Failures: 0`, BUILD SUCCESS.** A moved module, a renamed directory or a build-layout change does that for real. Its second dependency is structural rather than accidental and needed no injection to see: the loop `continue`s past the exempted `SCHEMA` file **without ever opening it**, so a tree that had lost its table definitions entirely satisfies "no *other* file declares them" exactly as well as a correct tree does. Both are now asserted before the absence check is believed — a `sources.size() > 500` floor on the walk, and a positive witness that the exempted file exists and still contains `CREATE TABLE`, because *an exemption is only worth granting to a file that is actually the source of truth*. Falsified both ways, each naming its own cause (`only 0 production sources were walked…`; `…no longer contains CREATE TABLE, so there is no single source of truth left for this guard to protect`). One injection was botched on the way — pointing the exemption at `SchemaMigrator`, which legitimately contains DDL for the ledger table, so the clause passed correctly and the mistake was the injection's, not the guard's; recorded because *an injection that fails to land looks exactly like a guard that does not fire*. 123 doc guards green afterwards. **That commit's own message then turned out to overstate its reach, which is recorded here because it is the ledger's subject matter applied to the ledger.** It said the sweep covered "the Java doc guards, the conformance tests, the vitest suites"; the glob was `repository-integration-tests/src/test/java/**`, so the first two are true and **the third is not** — 422 Java test files in the other nineteen modules and 53 TS/JS test files had never been scanned. *A claim about coverage is exactly the kind of claim this ledger exists to make people check, including when it is the ledger's own.* Re-run properly, the scan found two more. **(4) `CatalogStorageParityTest.shippedProviders()` named three of four implementations.** Four classes implement `PersistenceProvider`; the list held `InMemory`, `Jdbc` and `FaultInjecting` and omitted **`CachingPersistenceProvider`**, with nothing reconciling the list against the source. So `everyCatalogMethodIsOverriddenByEveryShippedProvider` — the guard whose entire job is to catch a provider inheriting the interface default that *"stores nothing and reports success"* — was making that claim about three quarters of the providers, under a name that reads as all of them; and four behavioural tests named `…OnEveryProvider` skipped it too. ***The omitted one is the only provider that has actually committed that defect***: its own comment records that wrapping the provider once dropped per-project metamodel content and the whole catalog — "seven capabilities, no compiler error, no warning". It is also the only provider whose failure mode is **staleness** rather than absence, which makes `repointingANamespaceAtNewBytes…` and `theCatalogGarbageCollects…` precisely the behaviours it could get wrong while every method is present and delegating. `CachingProviderDelegationTest` covers delegation *structurally* (and carries its own floor, `defaults > 0`, so the rule is about something) — nothing covered the catalog **behaviour**. Added to the list, and the list is now reconciled by a source scan (`theShippedListNamesEveryImplementation`) so a fifth implementation fails the day it is written; that scan carries its own floor too. All four behavioural tests pass with the cache, so this was a coverage gap rather than a live defect. Falsified both ways: reverting the list to its three names reports `not in shippedProviders(): [CachingPersistenceProvider]`, and breaking the scan reports `the source scan found 0 … implementation(s)`. `repository-server` 690 tests green. **(5) `parity.test.ts` re-implemented the corpus loader with a weaker floor.** The browser-side consumer read the fixture directory itself and asserted only `length > 0`, while the Node runners load the same directory through `load-bundle.mjs` and require ≥19 fixtures, eleven families, thirteen kinds and the two named facet controls — *two consumers of one corpus disagreeing about what a corpus is*, and this one would have passed over a single fixture. Not vacuous, but a weaker duplicate of a definition that already exists, which is how the two browser tiers' equality checks drifted before `model-oracle.mjs` consolidated them. It now imports the shared loader (with a small `.d.mts` so the type-check stays clean), and deleting `attribute-text-escaping` — the only fixture carrying kind `c` — now fails the **vitest** run by name where it previously would not have. 416 browser tests and the check-config type-check green. **Full reactor afterwards: BUILD SUCCESS, 26 modules, 3,318 tests, 0 failures, 0 errors, 54 skipped, 6:42 — clean tree, totals summed from the build log's own per-module lines rather than from `surefire-reports/`.** *And the number that did not move is the one worth recording.* The corpus grew from **25 fixtures to 32** across these two changes and the reactor's test total is **unchanged at 3,318**, because `MergeParityFixturesTest` is two test methods however many scenarios it enumerates: the fixtures are *data*, and a data corpus doubling in coverage is invisible to a count of tests. That cuts both ways and the second way is the dangerous one — **the corpus could shrink from 32 to 19 with the reactor still reporting 3,318 and a clean green**, which is the entire reason `loadFixtures()` carries a count floor *and* a family list, and the reason those live in the JS loader rather than in this Java test. A green reactor is not evidence about the size or breadth of this corpus, and no arithmetic over its test count can be made into evidence about them. |
| [the-merge-parity-gates.md](the-merge-parity-gates.md) | ✅ + **corrected later** | Audited with **no findings**: `MINIMUM_FIXTURES = 19` and the six-family span are both in `load-bundle.mjs`, the single loader all four runners share — the placement the note argues for, verbatim. **A finding arrived two sweeps later, from [the-browser-digest.md](the-browser-digest.md), and it was in this note's §5**: "the parity gate compares **bytes**" was false, and had been for the life of the gate. Every runner parses the engine's output and compares values; parsing normalises number formatting, so a real `Double.toString` divergence produced `20/20 ✓`. §5 is rewritten to say what was actually running, and `run-parity.mjs` gained a text stage that makes the byte claim true of one runner. **Worth recording as a method failure, not just a fact**: this audit read the note against `load-bundle.mjs` — the file the note points at — and both were consistent. The false claim was about `run-parity.mjs`'s comparison, which the note describes and the audit never opened, because nothing in the note looked doubtful. *An audit that checks the citations a document offers cannot find a claim the document makes about code it does not cite.* |
| [the-pending-log.md](the-pending-log.md) | ✅ | **No findings.** `DurablePendingLog` carries the two fsync policies the note describes, with the per-record cost written beside them. |
| [managing-metamodels.md](managing-metamodels.md) | ✅ | **No findings.** The two browser endpoints are real and distinct — project-scoped `metamodelContent` and the server-wide content-addressed `/metamodels` catalog — and the module's own javadoc draws the same distinction, including why the per-project one must be read first. |
| [model-evolution.md](model-evolution.md) | ✅ | Audited as it was written, in the turn before this sweep; its three findings are recorded in [A migration that cannot fail](#a-migration-that-cannot-fail-and-three-seams-no-one-owns). |
| [adding-a-backend-database.md](adding-a-backend-database.md) | ✅ + **fixed** | Audited as it was written, and it is the note that produced the finding below. Every count in it was measured for the note: 25 tables in `VellumSchema`, three dialect-sensitive statements in the whole server, 70 test files hard-coding `jdbc:h2:`, 67 importing `org.h2`, and **one** test class running against PostgreSQL. |
| [the-config-schema-fallback.md](the-config-schema-fallback.md) | ✅ + **fixed** | Audited as it was written, against `Config`, `MutableConfig`, `ConfigSchema` and every production read of a `VellumConfigKeys` constant. **One finding, in the product rather than the note, and it was a live trap**: `vellum.db.user` documented a default of `sa`, while `ServerLauncher` reads it as `find(DB_USER).orElse(null)` and `DriverManagerDataSource` treats null as *no credentials at all*. Measured on a real H2 store, both directions: a store created with no user cannot be opened as `sa`, and a store created as `sa` cannot be opened with no user — `Wrong user name or password [28000-224]`. So an operator writing the documented default explicitly, which changes nothing anywhere else, could no longer open their own database. **Fixed in the direction that changes no behaviour**: the schema entry now declares no default and says what absence means, and the reference was regenerated (one line). Making the launcher connect as `sa` — the more defensible value — is the migration the note is about and is recorded as owed. The count of keys carrying a stated default moves 38 → 37 as a result, corrected in [the-durability-default.md](the-durability-default.md) and its index entries. A second scan is recorded because it ran and found no defect: six keys are read with a literal the schema does not declare, and all six are honest — four spell absence in a type that has no null, two fall back to the subsystem's live value on the runtime-mutable path. |
| [the-durability-default.md](the-durability-default.md) | ✅ + **fixed** | Audited as it was written, against `VellumConfigKeys.SCHEMA`, `Config` and the config reference. **Two findings, both in the product rather than the note.** (1) The surface is **73 keys, not 78** — the 78 counted the reference's secret-environment-variable table, whose five rows name keys already in the Keys table. Checked two ways that do not share a failure: 73 rows in the generated table, and 73 `ConfigKey` entries in the schema (1 required + 2 secret + 3 optional-secret + 60 optional + 7 mutable-optional). Corrected in four documents and guarded by [`ConfigSurfaceClaimsTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/docs/ConfigSurfaceClaimsTest.java), which also asserts the secret table adds no keys — the mechanism that made the wrong count easy. (2) **The documented default is not the effective default**: `Config.getBoolean/getInt/…` never consults the schema, so `ConfigKey.defaultValue` is documentation and the value that runs is the literal at each call site. Not reasoned but measured — the schema entry was flipped to `true`, rebuilt, and an unconfigured node still came up forcing nothing. The boolean half is now checked by the same test; the durable fix (let `Config` fall back to the schema, so there is one statement rather than two) is taken up in [the-config-schema-fallback.md](the-config-schema-fallback.md), which found a live divergence while measuring it. A third scan found **nothing** and is recorded because it ran: every key carrying a schema default is read somewhere in production. |
| [the-durability-setting.md](the-durability-setting.md) | ✅ + **fixed** | Audited as it was written. Its per-key facts are the config reference's own output — 3 required, 7 mutable — and the key's quoted description is the schema entry verbatim. **The key *count* was not**: it said 78, and the surface is 73; corrected here and in three other documents when [the-durability-default.md](the-durability-default.md) recounted it, and now guarded by [`ConfigSurfaceClaimsTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/docs/ConfigSurfaceClaimsTest.java). **One finding, in the product rather than the note**: the startup banner reported the security posture per port (`[TLS]`/`[plaintext]`) and nothing about durability, so a node that was not power-loss durable said so nowhere. Recorded in §6 as owed, then built: the banner now carries `[forced writes]` / `[engine-durable by default]` / `[no forced writes]`, derived from the URL the node opened rather than from the key — a banner that re-read the setting could announce one that never took effect, and one that resolved the posture through the SPI would *install* a forcing provider as a side effect of printing. §1's "same logs" was corrected in the same pass, since the banner is now exactly the difference it said did not exist. |
| [the-storage-durability-spi.md](the-storage-durability-spi.md) | ✅ + **fixed** | Audited as it was written, against `StorageDurability`, `H2ForcingDurability` and the three sibling `ServiceLoader` SPIs — whose missing-provider behaviour was **checked rather than assumed**, and corrected a hypothesis: two of the three throw like this one, and only `MetamodelBindingProvider` returns empty. **One finding, in the code rather than the note**: `force-writes=true` against a PostgreSQL URL refuses to boot, verified by running `StorageDurability.required` against one. §7 argued the vocabulary fix rather than applying it quietly, and the fix has since been built — the interface is now one `assure` call returning `NotMine`/`AlreadyDurable`/`Forced`, and the note's §2 and §7 were rewritten to describe what exists. |
| [the-forcing-filesystem.md](the-forcing-filesystem.md) | ✅ | Audited as it was written, against the two durability suites it describes and against `DurablePendingLog`, whose javadoc supplies the ~1 ms fsync figure and both policy names the note draws its symmetry argument from. **No findings.** Its numbers are the sweep's own output (61 positions, 35 with a commit at stake, 0 forced losses against 37 unforced) and its §7 restates the model's stated limits rather than softening them. |
| [resolving-a-version.md](resolving-a-version.md) | ✅ + **fixed** | Audited as it was written. **No findings in the note; one in the operator guide it sits under.** `docs/snapshot-cache.md` said the cache "is opt-in — wrap the store with a `CachingPersistenceProvider`" and its options table gave **Enabled: off (raw provider)**. Both describe the pre-factory era. `vellum.cache.enabled` defaults to `true` and `CachingProviderFactory.Settings.defaults()` is `(true, 256MB, {}, 0)`, so a server launched from configuration has the cache **on**, holding up to 256 MB. An operator sizing heap from that page would have under-budgeted by exactly that, and the page is the one written to prevent it. Corrected, along with the table's "required" byte budget, which also has a default. |
| [operation-capture.md](operation-capture.md) | ✅ | **No findings.** Six operation families plus composites, matching the `operation` package; every contract clause traced to `AbstractOperation`'s javadoc and to the assertions the torture harness makes. |
| [what-access-control-protects.md](what-access-control-protects.md) | ✅ | **No findings.** `Action.READ`/`WRITE`/`ADMINISTER` map to `Role.READER`/`WRITER`/`ADMIN` exactly as the note's table says. |
| [branching-and-tagging.md](branching-and-tagging.md) | ✅ | **No findings.** A tag is a name bound to a `VersionId` in `TagStore` (in-memory and JDBC), unique per project — the note never claims a `Tag` type, which there is not. Its "tagging requires `WRITE`, not `ADMINISTER`" is the guard's own javadoc. |
| [server-topologies.md](server-topologies.md) | ✅ | **No findings.** `Backend.forService`/`forHttp`/`forHessian` are the three factories, matching the note's substrate axis — the same fact that corrected the torture note's Tier B section earlier in this sweep. |
| [quotas-and-tenancy.md](quotas-and-tenancy.md) | ✅ | **No findings.** `QuotaPolicy` exists where the note places it, under `admin.retention`. |
| [the-operator-surface.md](the-operator-surface.md) | ✅ | **No findings.** `AdminControlApi` exists, including the generic `Campaign` record the model-evolution note later found capable of carrying a migration nobody registers. |
| [configuration.md](configuration.md) | ✅ | **No findings.** `VellumConfigKeys` is the single declaration site the note describes, and every key it names resolves there. |
| [detecting-model-drift.md](detecting-model-drift.md) | ✅ + **built** | **No findings.** Written as analysis and proposal, and its central negative claim — that no client/server state checksum exists — was established by search before the note was written and re-confirmed here. **Options B and C have since been built** and the note rewritten to describe what exists (§9). Two design decisions changed on contact with the code, both recorded rather than smoothed over: the canonicaliser is built on `WireCodec.encodeProject` rather than walking the model, because that is where "what is this value?" is already answered and tested, and a second answer is the thing that drifts; and a value's Java type turned out to be *in* the digest, which the note's §8 list had not considered — safe only because both transports round-trip the exact type, so it is pinned by a test rather than left implicit. The transpiled-engine parity §4 requires is **not** met and is recorded as owed, so "one canonicaliser" is true of production and the JVM oracle and not yet of the browser tier. |
| [the-browser-digest.md](the-browser-digest.md) | ✅ + **measured** | Audited as it was written, against `web/emu/UUID`, `ModelElementId`'s `@GwtIncompatible`, `WireCodec`, `Json.writeNumber` and the merge-parity corpus, and then **the thing it recorded as owed was carried out in the next turn** — so this row has two halves. **The audit's finding**: `WireCodec` tags thirteen value kinds (`s b i l d f sh by c bi bd t ref`) and the 19 parity fixtures replayed through the five Node runners contained **two** — counted, not estimated: 67 occurrences of `"k":"s"` and 12 of `"k":"i"`, zero of the other eleven. The canonical form is JSON text and a double is rendered by `StringBuilder.append(double)`, i.e. `Double.toString`, which J2CL *emulates*. Recorded as owed rather than asserted, because asserting a hazard without running the gate that could show it is the claim-of-absence this ledger keeps catching. **The measurement**: `attribute-double-formatting` was added — one fixture, values chosen where the two algorithms are known to disagree plus two controls — and **the divergence is real**: `1.0`→`1`, `1.0E21`→`1e+21`, `1.0E-7`→`1e-7`, `1.0E7`→`10000000`, `4.9E-324`→`5e-324`, four of six differing, the whole-number case being the ordinary one. **And then the larger finding, which is in the gate rather than the corpus**: it printed `20/20 fixtures agree ✓` over text that visibly differs, because every runner compares `JSON.parse`d values and parsing normalises number formatting — the store runner's `jsonEqual` is `JSON.stringify(a) === JSON.stringify(b)`, which re-renders both sides with JavaScript's formatter and agrees for the same reason. **The parity gate has never compared bytes**, and the "byte-for-byte" sentence is quoted in this note, in [the-merge-parity-gates.md](the-merge-parity-gates.md) §5, in [detecting-model-drift.md](detecting-model-drift.md) and in the runner's own header; all four are corrected. `run-parity.mjs` now runs a second, text-level stage with the divergence declared in `KNOWN_TEXT_DIVERGENCE` and checked in **both** directions, falsified four ways (undeclared divergence, stale entry, mislocated text slice, fixture deleted out from under its entry) with each failure observed. **And then the decision was taken and the canonical form fixed**: `WireCodec` carries a double as the decimal string of `Double.doubleToLongBits` and a long as its own decimal string, so the wire form no longer passes through either runtime's floating-point formatter. Pinned on both sides — `WireCodecTest.theExactTextOfADoubleFloatAndLongIsPinned` asserts the exact bytes against *published* IEEE-754 patterns (`1.0` is `0x3FF0000000000000`), so the encoding is decidable rather than self-consistent, and the browser half is the text stage, now 20/20 with an empty divergence list. A round-trip test would have passed on the old encoding too, which is the point: **round-tripping proves the writer and reader agree with each other, which is exactly what two disagreeing runtimes each do privately.** Old blobs still decode (either JSON type is accepted), so this is a writer change rather than a migration. **A third finding came out of choosing the representation, and it was a live defect rather than a narrowing**: the `l` kind wrote a raw JSON number, and every JavaScript consumer turns a JSON number into a double — `Long.MAX_VALUE` returns as `9223372036854776000`. The browser client round-trips its own pending log through `JSON.parse`/`JSON.stringify` in `workspace-host.ts`, so **a long attribute above 2⁵³ was being silently corrupted by the client's own crash-recovery path**; fixed in the same change, because a note claiming values now survive the boundary exactly would otherwise have been false in the one place nobody was looking. Two capabilities arrived as side effects, both previously impossible: `-0.0` survives, and a model holding an infinity or a NaN can be serialised at all — `Json.writeNumber` refuses a non-finite number, a restriction nobody had written down. Worth recording that the both-directions rule then paid for itself unprompted: the fix made the fixture agree and the run **refused to pass** until the stale `KNOWN_TEXT_DIVERGENCE` entry was deleted — the same failure the injected falsification produced, arriving in the ordinary course of work. Full reactor green afterwards: 26 modules, 3,305 tests, 0 failures, 54 skipped. **`bd` and `bi` were then checked across the boundary — the next kind the note's build order named — and they agree.** `attribute-arbitrary-precision` exercises all three rules that make `BigDecimal.toString` something other than the identity on its own input (trailing zeros preserved, negative scale kept scientific, notation switching once the adjusted exponent drops below −6) plus `BigInteger`'s signed-zero normalisation; text parity is 21/21, and the fixture was falsified by corrupting one golden scale (`2.00` → `2.0`), which both the value and text stages caught. **A no-finding worth recording, and one method failure worth recording with it**: the first probe of these values reported two divergences and was wrong — it compared the engine's output against the *input* strings, so it flagged precisely the two cases where the JDK itself rewrites its input (`0.0000001` → `1E-7`, `-0` → `0`). *The oracle was wrong, not the engine.* **A check with a wrong oracle produces findings that look exactly like real ones**, which is the mirror of the failure this ledger usually catches. One limit is recorded rather than folded into the 21/21: the gate pins the *round trip* (a JVM-normalised string re-emits identically) and not *normalisation* (what each runtime does with an un-normalised string, the path a browser-side edit takes); that half was measured by hand and agrees, and cannot be expressed as a fixture because a fixture's `base` is generated by the JVM and so is always already normalised. **`f` and `t` followed, and `t` is the most serious finding in this line of work.** `f` agrees: its wire form is the bit pattern of the double it widens to, so only the `(float)` narrowing was untested, and J2CL's `Math.fround` matches the JVM at the subnormal floor, `MIN_NORMAL`, `MAX_VALUE`, an inexact decimal, `-0.0f`, an infinity and a NaN. **`t` could not run at all**: the first fixture containing a date made the merge core throw `Instant.parse: unsupported form in the browser merge core: 1970-01-01T00:00:00Z`. `java.time` is not emulated by the J2CL JRE, so the merge core substitutes a hand-written `web/emu/Instant` whose `parse` accepts only its own `epoch:s:n` form, while `WireCodec` wrote `Instant.toString()` — ISO-8601 — and called `Instant.parse` on the way back. **A project containing a date attribute could not be decoded in the browser at all, and never could have been**: not a formatting divergence but a thrown exception on checkout, on the most ordinary value the type has. **The method failure is the transferable part, and it is a reading failure rather than a testing one**: the class justified itself with *"the merge-algebra parity corpus carries no `Instant` values, so these methods are linked but not executed by the gate"* — both clauses true, the conclusion false, because the codec called `parse` on every `t` it decoded. *A sentence about the corpus was read as though it were about the code*, and it sat one package away from `emu/UUID`, where the identical reasoning is sound because nothing carries a UUID across. The right question is not "is this emulation faithful?" but **"does anything carry this type's output across the boundary?"** Fixed by the rule already established for doubles: an `Instant` travels as `<epochSecond>:<nano>`, two integers and no calendar, shared with `encodeLog` so a change package carries no ISO either — that second path was latent rather than live, measured by checking that a browser-authored package leaves its timestamp null. Legacy ISO still decodes on the JVM, distinguished by the `T` the new form never contains. Pinned by `WireCodecTest.anInstantTravelsAsSecondsAndNanos` and `aLogMessageTimestampUsesTheSameForm`, falsified by corrupting one golden nano, and the emu class's own javadoc corrected to say what is now actually true. Corpus is 23 fixtures over eight kinds; **six kinds have crossed the boundary for the first time in this sweep and three were broken** (`d`, `l`, `t`), with `f`, `bd` and `bi` agreeing — which is what makes it a rule rather than a tally, since `bd` and `bi` are formatter-dependent too and are simply emulated faithfully. **The last five (`b sh by c ref`) then closed the sweep, and four of the five were as cheap as predicted.** `sh` and `by` are two's-complement narrowings J2CL implements with bit operations, pinned at `MIN_VALUE`/`MAX_VALUE`/`-1` rather than at ordinary numbers; `b` and `ref` are a JSON literal and an id string. All agree. **`c` was not cheap, and it produced the quietest finding of the sweep**: a char is written by `Json.writeString` — the same hand-written escaper every `s` value goes through — and the corpus's 67 string values were **ten lowercase ASCII words** (`a b incoming local note old orig review same urgent`), with not one escape and not one byte above `0x7f` in anything the engine ever saw. So an escaper with seven named cases, a `\u` path built from `Integer.toHexString` with manual zero-padding, and raw pass-through above `0x20` had only ever executed on `[a-z]` in the gate that exists to prove the transpile faithful. `attribute-text-escaping` now covers all seven escapes, `NUL`, the last control character, `DEL` (deliberately *not* escaped, being above the threshold), Latin-1, CJK and an astral code point as a surrogate pair, as both `s` and `c` — and they agree. **The generalisation is the point: a kind is cheap when its *representation* is simple, and `c` has the simplest representation of the thirteen and the most complicated encoder, shared with the kind nobody looked at because it was already the most exercised. *Exercised often is not exercised widely, and a count is what hides the difference.*** One value is deliberately absent and recorded as such: an unpaired surrogate, which is not a portability question — `Files.writeString` throws `UnmappableCharacterException` because the wire form is UTF-8 and a lone surrogate has no UTF-8 encoding, so it fails loudly on the JVM and no fixture can carry it. **One own-goal is recorded because it repeated**: the scalar fixture's first draft had the incoming operation edit `smallestShort`, so `Short.MIN_VALUE` was carried in and overwritten with `32767` before the gate compared anything — the identical mistake the double fixture made three fixtures earlier, caught by reading the generated golden rather than by any check. Both operations now edit attributes that exist only to be edited. Both new fixtures were falsified (a short that did not wrap; a control character one code point off), and a third injection is recorded as a *method* note: corrupting `\u0000` to `\u000` made the golden malformed JSON, so the run died in the loader instead of reporting a mismatch — **an injection has to leave the artefact valid, or it tests the parser rather than the check.** **And an existing guard caught the author, which belongs in a ledger more than a success does**: writing a fixture full of control characters put *raw* `0x00`, `0x1f` and `0x7f` bytes into the generator source and into this file, because `\u0000` written into an editing tool arrives as the character rather than as the six-character escape. `SourceIsTextTest.noTextFileContainsARawControlByte` failed the build and named both files and both byte offsets — *a raw control byte makes grep, code search, linters and review tools treat the whole file as binary and skip it silently*. Fixed with `(char) 0x00` rather than `'\u0000'`, which also avoids a second trap: Java processes `\uXXXX` before tokenising, so the obvious spelling produces a source file containing NUL rather than a char literal containing NUL. The goldens were byte-identical afterwards, since only the source's spelling changed. Corpus is 25 fixtures over **all thirteen kinds**; eleven crossed for the first time in this sweep and three were broken. **And then the hash, which closes the note's own obligation.** `Sha256` is pure 32-bit integer arithmetic — SHA-256 is defined over 32-bit words and J2CL compiles a Java `int` with the same wrapping semantics, so the algorithm's natural type is also the portable one; the 64-bit length field is two ints rather than a `long`, which J2CL emulates as a pair. It carries **its own UTF-8 encoder**, which is this note's lesson applied to itself: `String.getBytes(UTF_8)` is a JRE emulation in the browser, and every defect in this sweep was an unverified emulation on a value that crosses. **Held to two independent standards, and the reason for two is the interesting part**: the *published* FIPS 180-4 vectors answer "is this really SHA-256?" and come from outside this repository, so no internal consistency can satisfy them; a differential against `MessageDigest` over every length 0–200 and 200 large random inputs answers "does it agree on inputs nobody wrote down?". **The vectors alone would pass an implementation correct for four inputs; the differential alone would pass two implementations wrong in the same way — which is not hypothetical, since a differential is precisely what the note's option B was rejected for.** Falsified: one bit flipped in the first round constant fails **four of the seven** tests, in both directions at once. The UTF-8 encoder is separately pinned against `getBytes`, including the unpaired surrogate the JDK replaces with `'?'` — matching that is a choice, so it is pinned rather than left to what the code happens to do. **Cost measured rather than argued about**, which the note had refused to skip: ~2x the JDK's intrinsic (0.8 ms against 1.6 ms over 256 KiB), inside the budget reserved, and not what makes it affordable — *where* the digest is taken is, at snapshots the policy has already materialised and never on the per-commit path. *"It was fine" is a measurement result, not a reason the measurement was unnecessary.* `ProjectDigest` joined the browser closure with it — file by file rather than as `drift/**`, since a package wildcard in that list is what took the transpile down for 184 commits — `MergeCoreBundle` exposes `digestJson`, and `run-parity.mjs` gained a third stage. **`state-digest parity: 25/25 fixtures digest to the Java value`**, so §4's obligation is met. Stage three was falsified in isolation (the text stage masks it, so the assertion order was temporarily swapped) and its floor fired unprompted on a real omission: the six `harvest-*` fixtures come from a second generator that had not been updated, and the runner refused the whole run rather than comparing `undefined` to `undefined` and printing a tick. **The raw-control-byte trap recurred and is recorded for the third time**: `SourceIsTextTest` failed the reactor on NUL bytes in the new test and in two documents. Worse, the same paste turned `\u007f` and `\u0080` into *invisible* raw characters that the guard does not flag, because its threshold is `< 0x20` — so the test read as three empty strings. Those cases are now written as explicit code points with a comment saying why. **A guard with a threshold has a blind spot immediately above it.** **Finally the cross-order corpus, which is the only thing that can show the canonicaliser actually canonicalises.** The 25 merge fixtures are constructed so both engines produce the same serialisation — that is what makes a byte comparison meaningful and a digest over them meaningless, since they agree for the same reason the bytes do. So `vellum-client-web/parity/digest/` is built the opposite way round: six pairs reaching one model by two insertion orders, each asserting **digests equal *and* raw encodings unequal**, with the precondition re-checked in the runner rather than trusted (a pair whose two sides encode identically agrees for the least interesting reason there is). **Two of the six are negative controls that must digest *differently***, over models varying only in an *indexed* feature's value order. They are the half that makes the set prove anything: *"digests are equal" is trivially achievable by sorting the whole document*, which is precisely the trap `ProjectDigest` rule 3 exists to avoid, and **a corpus of only positive cases is passed by a canonicaliser that is wrong**. Injected and observed: adding one `out.sort(...)` to the list branch — the exact one-line "fix" the note warns about — fails both controls on the JVM and both in the browser, each naming rule 3, while all four positive cases keep passing throughout. **One real improvement came out of falsifying it, and it is a reporting lesson worth generalising**: the four stages overlap, so a canonicaliser change moves the digest, which moves `mergedDigest`, which the text stage sees as a byte difference — and the first stage to throw was masking the stage that actually named the defect. Twice an injection looked like it had not landed for that reason (once compounded by the freshness gate refusing a stale bundle, whose non-zero exit read like the injection firing). The runner now evaluates all four stages and fails once with everything. *A gate that stops at its first failure reports the symptom nearest the surface, not the one that names the cause.* One claim was written and removed before it shipped: a javadoc sentence said the feature-map case "was written twice, because the first attempt produced identical bytes and the assertion said so". It was not — every test passed first run. **A plausible anecdote about a check catching something is exactly the kind of claim this ledger exists to stop.** Full reactor green: 3,318 tests, 0 failures, 54 skipped. **Then the note's two open entries, and the second was hiding a defect.** `ClientRouteParityTest.KNOWN_GAPS` recorded the browser as unable to reach `stateDigest` and said it was blocked on the transpiled-engine parity §4 requires; that parity now holds, so the browser computes its own digest, `RepositoryEndpoint.stateDigest` calls the route and `WorkspaceHost.verifyAgainstServer` compares — and the entry had to go, because the list is asserted in both directions and naming a reached route fails. Its result type is three-valued on purpose: `unverified` (the server holds no digest for this version, which option B makes the *common* case) is **not** a variant of `agreed`, since *a check that did not run must not look like a check that found nothing wrong* and reproducing that inside this feature's own result type would be the quietest way to do it. The digest is taken over the **base** state rather than the working project, because the working project carries uncommitted edits the server has never seen and digesting it would report drift on every workspace with pending work — a detector that cries wolf on the normal case gets switched off. Making `stateDigest` **required** on `SyncEndpoint` rather than optional is what brought all eleven test fakes here by name via `tsconfig.check.json`; the Java side made the same call the other way (its endpoint default *throws* rather than returning an empty Optional) for the identical reason. **The second entry produced a finding.** `e2e/model-oracle.mjs` is how tiers WB and WC decide *are these replicas the same value?*, and it held its own copy of the three canonicalisation rules. A new fifth parity stage runs it and the digest over the cross-order corpus and fails when they disagree — and the first time it ran, they did, on two pairs added for exactly this purpose: the oracle compared id, attributes, references, multiAttributes and featureMaps, **omitting element `type` and `maps`**. So two replicas whose elements had different *types*, or whose map features held different values, were reported as **equal** by the two tiers whose entire job is to notice a divergence. **That is the dangerous direction**: a convergence oracle with a false alarm wastes an afternoon; one that reads a real divergence as a convergence *passes*, and its run is green for the same reason it would be if nothing were wrong. Neither omission was deliberate — `maps` had no scenario exercising it, and `type` reads as identity rather than as content until you ask whether it can change. Both are in now, and the cross-examination keeps the list in step with `WireCodec.encodeElement`. The oracle remains a second implementation *deliberately* rather than unexamined: `ProjectDigest` is the authority, and the oracle exists because a divergence report has to be **readable** where a digest mismatch says only that two 64-character strings differ — so the two are held together rather than merged, on the principle that *two definitions of "the same model" disagreeing is itself a finding*, which is what it turned out to be. Full reactor green again: 3,318 tests, 0 failures, 54 skipped; 416 browser tests; the check-config type-check clean. **The browser tiers were then actually run against the corrected oracle — WB 34/34 and WC 22/22, real Chromium, live server — and the result is narrower than it sounds, which is the part worth recording.** It proves the widening did not *break* them, and that was a real risk rather than a formality: had one replica carried `maps` as `{}` while another omitted the key, `JSON.stringify` would render the two differently and every convergence check would have failed. It does not, because `WireCodec.encodeElement` always emits all seven keys — demonstrated at real-browser scale rather than by inspection. It **does not** prove the tiers now catch a `type` or `maps` divergence: no browser scenario drives the `map` operation family at all, and converged replicas hold the same element types, so both added facets are *inert* in these runs. The fix is proven by the Node-side stage-five cross-examination, against fixtures built to differ. *Reporting "both tiers green" as evidence the fix works would be the same error the fix was for — a facet nothing exercises is a check that cannot fail.* **Asking that question turned up one more overstatement**, in the same family as the 2-of-13 value-kinds finding one level up: the oracle exported `ALL_FAMILIES`, documented as "the six operation families the engine defines". `WireCodec` encodes **eleven** — those six plus `map`, `moveAttr`, `moveFeatureMap`, `moveRef` and `composite` — so WB's assertion *"the parked log spans all six families, so its survival means something"* was a breadth claim over 6 of 11 under a constant name that made it sound exhaustive. Renamed to `DRIVEN_FAMILIES` and the assertion labels corrected, because the list is accurate about what these scenarios do and the *name* was the part that overstated it; WB re-run green after the rename. Widening the tiers to drive the other five families is real work on the browser scenarios and is **recorded as not done**. **A constant called `ALL_` is a completeness claim, and it should be one or be called something else.** Full reactor green after the last format change: 3,307 tests, 0 failures, 54 skipped. A second check is recorded because it ran and found no defect: the browser's deliberately non-MD5 `nameUUIDFromBytes` and the matching `@GwtIncompatible` annotation agree with each other and with the parity gate, which does not exercise it. **And then the debt recorded one sentence above was paid: the other five families are driven.** `map`, `moveAttr`, `moveRef`, `moveFeatureMap` and `composite` now appear in WB's convergence check (A), its cross-tab recovery check (B) and its branch-isolation check (D), and in WC's per-process edits on both trunk and a non-default branch — **WB 40/40, WC 22/22**, in real Chromium against a live server. The wire shapes were read out of `WireCodec.encodeOp` rather than reconstructed from memory, which matters for `moveFeatureMap` and `composite`, whose payloads are nested. **Two construction details are the whole difficulty, and both are the same anti-vacuity problem wearing different clothes.** Every indexed feature in the scenarios now carries **two** values, because a move needs something to move: *an indexed feature with one entry cannot express a reordering at all, so a move operation over it is a no-op that still reports as driven* — it would appear in `familiesIn(ops)` and prove nothing, so the assertions check the **post-move order** rather than the presence of the op. And every process and every replica edits a **disjoint** feature (`m${i}`, `own${i}`, `c${i}`, …), because two actors writing the same indexed feature converge by merge policy rather than by carrying both edits, and an assertion that both survived would then be testing the policy instead of the families. Falsified in two injections before being believed: removing the three move operations fails B's ordering assertion and D's eleven-family spanning check; removing `map` and `composite` fails their two named B assertions plus D. Both restored and re-run green. **What this changes about the previous paragraph's careful hedge is exactly half of it.** `maps` is **no longer inert** in either tier — WC's converged heads carry real map entries from every process and WB's A, B and D checks all assert on them — so a `maps` divergence between browser replicas is now something these runs could actually report. `type` **is still inert**, and structurally so: no operation family changes an element's type, so converged replicas cannot differ in it and no browser scenario can produce that divergence by editing. That facet's coverage stays in the Node-side stage five, against a fixture built to differ, and saying so is more useful than widening a scenario until the sentence sounds complete. **And the same overstatement turned up a third time, one tier down, in the word "six" itself.** Tier WA's harness held `OP_FAMILIES`, documented as *"the six operation families the engine defines"*, and printed *"a committed workload spanning all 6 operation families (asserted, not assumed)"* — asserted and not assumed and a breadth claim over 6 of 11, reading as exhaustive because of the word *all*. It is renamed to `GENERATED_FAMILIES`, its docstring now records the mistake, and it was **deliberately not widened in the same change** — WA's generator drives the harness's own in-process model, so five new families means teaching that model five new operations rather than adding five entries to a list. It was recorded as owed rather than implied by a name, and widened in the turn immediately after (19/19 base, 59/59 soak, all eleven families at both scales; the two findings that came out of it are on the torture-tiers row). **The order was the point, not the delay**: a rename keeps the missing half visible while it is missing, where widening under the old name would have gone from one true-sounding claim straight to another with nothing in between to say which you were reading. *Renaming is the cheap half and it is not the fix; it is what makes the missing half visible while the fix is owed.* Four other documents carried the stale breadth claim as a live description rather than as history — `verification-map.md` and this ledger's own WC row said the branch exercise diverges "across all six families", and `tour-scene-browser-matrix.md` rows 4b and 11 said "WB/WC/parity cover all six families" — all corrected to eleven, with the qualifier that the Java parity corpus's `REQUIRED_FAMILIES` floor and WA's generator both still stand at six, so the other five cross the transpile boundary in the browser tiers only. WA re-run green after the rename: 19/19 scenarios, every generated family reaching the oracles. |
| [client-diagnostics-and-metrics.md](client-diagnostics-and-metrics.md) | ✅ | Audited as it was written. Two negative claims established by search rather than assumed: `repository-client` and `repository-clientkit` contain **zero** `org.slf4j` imports and **zero** `AtomicLong`/`AtomicInteger` occurrences in their main sources, so a misbehaving client leaves no trail the SDK made. The positive half is the opposite surprise — `clientkit/diag` already holds a Sync Trace recorder, a reproducible export bundle, a change-package inspector and W3C trace correlation, all of which record only what the application wrapped. The note is a proposal; nothing in it is built. |
| [do-undo-redo.md](do-undo-redo.md) | ✅ | **No findings.** The two revert verbs are distinct and real (`RevertHandler` for local changes, `ProjectSpace.revert()` for pending) — the third verb this note nearly invented was caught before it shipped. |
| [history-and-diffing.md](history-and-diffing.md) | ✅ | **No findings.** Cites no type names at all, by design; its structural claims about version resolution and diff scope hold against the versioning engine. |
| [attachments-and-blob-storage.md](attachments-and-blob-storage.md) | ✅ | **No findings.** Content-addressed blob storage with SHA-256 identity, as claimed; the note's single backticked type is the JDK's `File`. |
| [realtime-collaboration.md](realtime-collaboration.md) | ✅ | **No findings.** Its three unresolved identifiers are browser platform types (`EventSource`, `WebSocket`) and a conflict reason constant, not repository types. |
| [the-conflict-inbox.md](the-conflict-inbox.md) | ✅ | **No findings in the note.** Its central claim — that the browser resolves by policy string and has no per-decision entry point — is the finding recorded in [An inbox of one](#an-inbox-of-one-standing-in-for-a-per-element-choice), carried deliberately. |
| [sync-and-rebase.md](sync-and-rebase.md) | ✅ | **No findings.** `commitWithRebase` and `SyncRetry` behave as described on both tiers; the rebase loop is the one `RebaseLoopsWaitTest` guards. |

## Status corrected, then reconciled

Nine notes had their Status corrected during the sweep — six RCP milestone specs marked **Draft** for
milestones that had since shipped, plus three longer drafts — but were left carrying the caveat "has **not**
been reconciled with the code line by line." That reconciliation is now done, and the caveat is gone from all
nine.

It was done **by vocabulary, not by rewrite**. Rewriting a design document into a description of its own
outcome destroys the record of what was intended and costs far more than it returns; the cheap durable fix is
to make every *name* in the note resolvable. So each note gained a `## Reconciled against the code` section
holding a sketch-name → shipped-name table plus a "verified unchanged" list, and its Status now links there.
A reader who greps a name out of the prose lands on the type that exists.

Method: build a name index over the tree (`*.java` declarations **including nested types**, plus the web
packages' exports — 3,222 names), extract every backticked identifier from each note, diff, then check each
residual by hand. Mechanical triage over-reports: a name can be a nested type, a JS export, or a concept the
note coined deliberately. Nothing was written down before it was confirmed in code.

| Note | Milestone | Shipped as | Names remapped |
|------|-----------|------------|----------------|
| [vellum-rcp-application.md](vellum-rcp-application.md) | umbrella | `com.vellum.workbench.app` + the bundle set + Tycho feature/product/target | `ProjectHandle`→`ProjectSpaceHandle`, LOCAL/SHARED/CHECKED_OUT→`clientkit.ProjectState` |
| [vellum-rcp-scaffolding-and-shell.md](vellum-rcp-scaffolding-and-shell.md) | M0, M1 | advisors, `ModelingPerspectiveFactory`, `ModelExplorerView`, `WorkbenchBootstrap` | `WindowAdvisor`/`ActionBarAdvisor`→`Vellum*`, `ProjectStructure`→`Structure` |
| [vellum-rcp-emf-onboarding.md](vellum-rcp-emf-onboarding.md) | M2 | `com.vellum.workbench.emf` (`ReflectiveModelEditor`, `WorkbenchEditorRegistry`, metamodel registry) | `ReflectiveEditorID`→`ModelEditorSelector.{VELLUM,EMF}_REFLECTIVE_EDITOR_ID` |
| [vellum-rcp-commit-update-dialogs.md](vellum-rcp-commit-update-dialogs.md) | M5 | `CommitDialog`/`UpdateDialog` over the `changetree` package | `ProjectStructure`→`Structure` |
| [vellum-rcp-merge-wizard.md](vellum-rcp-merge-wizard.md) | M6 | `MergeWizard`/`MergeWizardPage`, `WorkbenchConflictResolution`, `ConflictPolicyService` | `ConflictRowVM`→none (the page renders directly), `AbortOnHardConflict`/`PreferLocal`/`PreferIncoming`→`*Policy` |
| [vellum-rcp-file-attachments.md](vellum-rcp-file-attachments.md) | M9 | the `Attach`/`Open`/`Replace`/`Remove` attachment handlers + choose-side file conflicts | `ProjectStructure`→`Structure`, node kinds→`NodeKind.{FILE,FOLDER,MODEL}` |
| [reserved-structure-metamodel.md](reserved-structure-metamodel.md) | — | `client/workspace/directory` over `emf.StructuredEmfRepository` | `StructureNode`→`DirNode`; `StructuredSync`/`IncrementalCheckout`→no equivalent |
| [vellum-offline-client.md](vellum-offline-client.md) | — | `client/{ProjectSpace,PendingLog,…}` in Java, `@vellum/client` in the browser (ADR 0015) | `ProjectStructure`→`Structure`, plus the L3 frontier names the note itself marks NEW |
| [production-readiness.md](production-readiness.md) | — | the 18 PROD items in the checklist | **none** — the note named only what already existed; reconciled by capability instead |

`production-readiness.md` is the instructive one: zero vocabulary drift, because it was written *against* the
code rather than ahead of it. A note that names only what it can see cannot go stale by naming.

## The root documents

`README.md` and `IMPLEMENTATION.md` were outside this sweep's scope for its whole run. That scope was
`docs/design/*.md`, and the ledger reported "nothing is outstanding" while the two documents **every reader
sees first** had never been checked. It is the same failure as the rendered HTML twins, one level up: not a
wrong answer, a question that was never asked. Audited now, and the findings are the largest in the sweep by
readership.

| Finding | Claimed | Actual |
|---|---|---|
| **Suite size, stated five times** | "897 tests, all green" (README ×1, IMPLEMENTATION ×4 — including a section *heading*, so it was also an anchor two links depended on) | **3,552** in the Java reactor. Off by 4×, in the present tense, undated. |
| **Package count, and the two documents disagree** | README "28 packages"; IMPLEMENTATION "36 top-level packages" | **41**. Neither was right, and a reader comparing them would find the contradiction before finding the truth. |
| **Browser-tier count** | "297 tests (client 212 … desktop 30 … SPA 12)" | **373** (client 278, desktop 32, SPA 20). Three of the six sub-counts stale — the breakdown gave false precision. |
| **Artifact identity** | "Artifact ID `repository`" (both documents) | No such artifact. The reactor parent is `repository-parent`; each module publishes its own. |
| **Build command** | `mvn package  # build the jar` | The root pom is an aggregator: many jars, plus `-pl repository-dist -am` for the runnable distribution. |
| **Module layout** | IMPLEMENTATION opened with "`src/main/java/com/humanfactor/emf/repository/`" | **There is no top-level `src/`.** |

That last one is worth naming: it is the *same fossil sentence* as `deploy/Dockerfile`'s `COPY src ./src`, and
as README's "Modules" heading listing packages. **One event — the reactor split — invalidated the same
assumption in three artifacts, and only the Dockerfile's copy was ever found**, because only it was in a format
somebody eventually tried to run. Prose has no equivalent of a failing build.

**How they were fixed.** Not by updating the numbers — that just resets a clock. The suite size is now stated
**once**, in IMPLEMENTATION.md, dated, beside the command that reproduces it, and explicitly labelled a
measurement of a commit rather than a property of the project; README points at it instead of restating it.
What both documents now assert about *today* is that the suite is green, which is a claim that stays true.
That is Method step 2 ("prefer stating a quantity once") applied to the case where it matters most.

The name-index triage was also run over both documents and found **nothing** — every flag was a JDK type, an
EMF type, a Caucho/Hessian type, a method name, or an upstream product's class (Cambium's
`UpgradingResourceSet` / `EModelEvolutionModelUpgrader`, correctly attributed in the prose). Consistent with
the taxonomy below: **every real finding here was numeric or structural, and a name index cannot see either.**

## The operator docs

The ~20 runbooks in `docs/` — deployment, capacity, retention, governance, backup/DR, alerting — audited after
the root documents, on the same reasoning: these are what somebody follows *during an incident*, so a wrong
line here costs more than a wrong line in a design note.

**60 broken links.** Fifty-one of them pointed at `../src/main/java/…`, across 13 of the runbooks. There is no
top-level `src/`, and has not been since the reactor split — so **every "here is the class that does this"
link in the operator documentation set 404s**, and had for months. Four were doubly stale, naming packages
that had also moved (`security` → `security.server`, `transport.http` → `transport.http.{client,server}`,
`admin.job.Job` → `api.admin.Job`). The remaining nine were ordinary path errors: a sibling addressed as
`../`, a repo-root directory addressed from `docs/adr/` as if from `docs/`.

This is the **fifth** artifact class holding the same fossil sentence, after `deploy/Dockerfile`,
`IMPLEMENTATION.md`, README's "Modules" heading, and the spec's own module description. The pattern is worth
stating plainly: **a refactor invalidates every artifact that describes the old shape, and only the artifacts
somebody executes ever object.** The Dockerfile's copy was found because a build eventually tried it. The
other four were found because someone finally looked.

**Three undocumented alerts.** `prometheus-alerts.yml` declares eight rules; `slos-and-alerting.md` documented
five. The three missing were the non-SLO ones — and two of them are `severity: page` with `for: 0m`, so they
fire on the first evaluation that crosses the line. **An operator could be woken by an alert their runbook had
never heard of.** The omission is explicable (the doc's table is organised by SLO, and these are not SLOs) and
that is exactly how it survived: the table was complete for the question it asked itself.

**Both are now guarded.** `DocLinksTest` resolves every relative link in `docs/` plus the two root documents,
and asserts every declared Prometheus alert is named in the runbook. Fault-injected in both directions: a dead
link and a renamed alert each turn it red, naming the file and the target.

## The ADRs

Sixteen records, audited on the ledger's own test: **"draft" is a claim with an expiry date, and nothing
expires it.** Five were marked *Proposed*. Three of those were correctly Proposed, which is the useful control
— the status word is not systematically wrong, it goes wrong exactly where work happened after the record was
filed:

- **0002** (model-level access control) — correct. `AuthorizationStrategy.authorize(Session, projectId, Action)`
  is still project-scoped; nothing sub-project shipped.
- **0007** (MFA) — correct. No TOTP, WebAuthn or second-factor code exists.
- **0010** (Import-Package-first for the workbench) — correct, and checkable: **every** one of the twelve
  workbench bundles still carries `Require-Bundle`, and half have no `Import-Package` at all. The posture was
  not adopted.
- **0006** (offline-first runtime) — **wrong.** All four named components ship in `repository-clientkit`
  (`ConnectivityMonitor`, `ClientSession`, `SyncEngine`, `ProjectSyncStatus`), wired across 3–10 workbench
  files each, and *all six roadmap phases* are built while the roadmap still marked only Phase 0 done. Its
  Phase 5 entry said presence was "model done, transport pending… ready to bind when a WebSocket transport
  lands" — that transport shipped end to end (seam, `WebSocketPresenceTransport` with heartbeat, READ-gated
  Jetty `PresenceEndpoint` over `PresenceHub`, cross-node `PresenceRelay`, the workbench decoration, plus
  per-element granularity and character cursors). Corrected, with the one genuinely open item named: the
  speculative-shadow transport.
- **0016** (WorkspaceAdmin facade) — **wrong on its face**: "Proposed — phasing steps 1–5 implemented" is not a
  proposal. Every step's artefacts exist. It also pinned a "web 267-test suite" count, now 278 — the third
  hardcoded web count found in this sweep, and the reason IMPLEMENTATION.md is now the only place that states
  one.

**The index disagreed with the records in three places**, all pre-existing: `README.md` listed **0001** (the
module split — the entire reactor) and **0008** (the `ModelMapper` seam) as *Proposed* years after they
shipped, and **0006** as *Proposed* with everything built. A reader scanning the index for "what did we
decide" got the wrong answer for three of the decisions most likely to matter. **0015** was a different
failure: its status opens "phases 0–1" and then spends eleven lines describing phases 2 through 5 as done, so
the summary and the detail contradicted each other inside one status line.

`AdrIndexTest` now pins all of it: every ADR is in the index and vice versa, the index's status agrees with
each record's own, and every record declares a status from a known vocabulary. It compares only the **leading
word**, deliberately — "Accepted — implemented (phases 0–5)" and "Accepted" agree on what an index column is
for, and demanding a full-cell match would push every detail edit through two files and make the guard the
reason people stop writing detail. Fault-injected in both directions.

The name triage over the ADRs found nothing again: `SchemaCoordinate` and `ModelType` are alternatives the
prose explicitly floats ("could be named…"), `CallOutcome` and `CambiumContentTypeHandler` are proposal
vocabulary, and the rest are Eclipse or platform types. **Four corpora in a row where every real finding was
structural and none was a name.**

## The two specifications

The spec was approached through its citations rather than its prose, because the citations are what the rest of
the repository actually depends on: **2,299 `§N.M` references** across docs and Java source. Checking them
found the sweep's largest single defect, and it is not a stale fact — it is an ambiguity nobody had noticed.

**There are two specifications, and both number their sections.** `docs/EMFStore-NG-Specification.md` is the
server-and-protocol spec; `docs/design/vellum-offline-client.md` is titled *Specification — Vellum Offline
Client* and numbers its own sections independently. Both have a §4, a §6, a §9 and a §10.

Of the explicit `spec §N.M` citations, **1,259 resolved and 65 did not** — and every one of the 65 was in
**Java javadoc**, across 45 files, in production code (`UpdateAdmission`, `PresenceRegistry`,
`SpeculativeShadow`, `DirectoryFacade`, `WorkspaceSdk`, `Collision`, `SiblingUniquenessConstraint`…). All 17
distinct section numbers they named exist in the offline-client specification and **none** exists in the
server spec. So the citations were not wrong about the content; they were wrong about the *document*, and a
reader who followed one opened a specification that had no such section and nothing to explain why.

The shape is worth naming, because it is not the drift this sweep kept finding. Nothing rotted: **two
documents were both called "the spec" from the day the second one was written**, and the code adopted the
shorter name. It is a defect of ambiguity, invisible to every method used so far — a name check passes (the
types are all real), a link check passes (there are no links), a status check passes. Only resolving the
citation finds it.

Fixed by naming the document in all 61 rewritable citations (`offline-client spec §…`), by a header in the
server spec that tells a reader the second specification exists and lists which section ranges live there, and
by `SpecCitationTest`, which resolves every `spec §` / `offline-client spec §` in the Java source against the
document it names and suggests the other one when the section exists there. Fault-injected both ways.

One thing the guard caught immediately, and correctly: **its own javadoc**, which illustrated the defect with
a literal bare citation. Reworded rather than exempted — an exemption would have put the hole in exactly the
source most likely to discuss citations.

## The specification's prose

The last unread corpus, and the one the ledger had been putting off: 2,067 lines whose citations were now
checked but whose claims nobody had compared to the code. A linear read was the obvious approach and the wrong
one — the same instinct that had already produced a day of reconciliation errors. It was read through its
checkable claims instead.

**The first check was a false positive, and it was mine.** Resolving the spec's own `§N.M` references against
its own headings reported 7 dangling. All 7 were inside the *two-specifications header block written the day
before* — the note whose entire job is to enumerate which section ranges belong to the sibling document. The
check was reading its own explanatory text as prose. That is now the third time in this sweep a guard has
caught the text explaining the guard (`SpecCitationTest`'s javadoc, `SourceIsTextTest`'s escape, this), which
is enough to call it a pattern: **a check for a defect will fire on the document that describes the defect,
and the fix is never an exemption** — here, exclude the blockquote; there, reword. Excluded, the spec's
internal citations resolve clean, all of them.

**The name surface.** Of 91 type-shaped names the spec puts in backticks, 25 had no declaration behind them.
Twenty-two were legitimate and are now written down with their reasons: EMF and JDK platform types, Cambium's
five and Tessera's one, the Appendix B fixture metamodel, and `ProjectHistory` — a §4.3 class-diagram
aggregate the implementation keys by `projectId` through `PersistenceProvider` rather than materialising.

Two were plain drift. `AlwaysTrueCDStrategy` and `FineGrainedCDStrategy` shipped as
`AlwaysTrueConflictStrategy` and `FineGrainedConflictStrategy`; the spec kept the design-time names across
nine mentions — including §16's *default* column, where a reader looking up what conflict detection actually
does is told the name of a class that does not exist. One javadoc in `AlwaysConflictDetection` had copied the
spec's name too.

### The finding underneath: one section was never built, and nothing said so

`OperationMigrator` is the twentieth row of §16's extension-point table. The other nineteen are types you can
open. It is not implemented — §13.5 spends a hundred lines on it, in the present tense, with pseudo-code and a
process list; Appendix B works it through as a fixture; §13.6 lists it among the pluggable seams; §17 item 30
schedules it. Nothing anywhere distinguished any of that from the nineteen that shipped.

The defect is not §13.5 being unbuilt — plans belong in a specification. It is that **the document had no way
to say so**, and therefore said the same thing about built and unbuilt alike. Its only status signal was the
header line, which read `Status: Draft` — for a system whose eleven phases had all shipped. That line was
wrong in both directions at once: it understated §1–§16, and it was doing no work at all to flag §13.5.

Fixed by giving the document a status that is true (`Built`, with the exception named in a table at the top),
by marking §13.5, its §16 row, its glossary entry and Appendix B.4 as *designed, not built*, and by
`SpecNamesTest`, which resolves every type the spec names against **declarations** — not filenames, since a
nested type has no file — allowing only names on an explicit list that states why each is absent.

The guard is deliberately bidirectional, because **a list of what does not exist rots exactly like a list of
what does**: the day someone implements `OperationMigrator`, the spec's "designed, not built" table becomes
the new false claim, and the test fails then too. All three of its assertions were fault-injected — a renamed
type, a never-built seam acquiring a declaration, the spec dropping its marker.

**What the whole sweep converges on.** Nine corpora, and the defects sort into three kinds: facts that rotted
(counts, statuses, links), names that were resolved against the wrong document (the 61 citations), and claims
whose *form* made built and unbuilt indistinguishable (this one). The first kind is what everyone expects
documentation drift to be. The last kind is the expensive one, because nothing about the text looks stale —
it looks exactly like the text next to it, which is the problem.

## The API contracts

The ledger had just claimed no scope was named as unread, while warning that every previous time it said that
the next widening was productive. It was productive again, and the corpus was sitting in plain sight:
`deploy/api/openapi.yaml` and `deploy/api/admin-openapi.yaml`.

These are the only documents here that describe this system to people **outside** the repository. A client
generated from one is code somebody else ships and somebody else operates. Every other corpus in this sweep
misleads a reader; these mislead a build.

Both were incomplete, and both read as complete.

**The repository API declared 21 routes of 33.** Missing, among others: project `delete` — destructive,
irreversible, and the only route that takes a confirmation string; `acl`, which is how a client learns who can
read a project; `exportHistory` / `importHistory`, bulk data in and out; the `events` SSE stream; the
server-wide `/metamodels` catalog; and `/stream-tickets`, which mints the short-lived credential the browser
tiers authenticate their streams with. A browser client written from this contract could not have opened a
stream at all — the route that makes it possible was not in the document.

**The admin API omitted the entire `/admin/users` family**: list, create, delete, reset password,
enable/disable, and the one self-service route on the server. The operator contract for a system with local
accounts did not mention that accounts can be created. Also absent: `/admin/events` and the `/ui` alias. And
its `info.description` — the first thing a reader sees — listed three of the eleven subsystems it covers, the
same summary-lags-body shape found in `emf-goldenpaths-sample.md` and both torture-harness notes, here on the
document with the widest audience.

Neither direction of the check found anything *wrong*. Nothing documented was unserved; every declared route
existed. **The defect was entirely one of omission, and omission has no surface** — no stale count, no dead
link, no name that fails to resolve. The only way to see it is to enumerate the other side and subtract.

Fixed by documenting all 12 missing repository routes and all 8 missing admin routes from the dispatch code
that serves them, correcting the admin summary, and by `OpenApiCoverageTest`, which recovers the route set
from each server's dispatch and compares it to its contract **in both directions**. The reverse direction
matters more than the forward one: a route deleted from the server and left in the contract is a promise that
now 404s for someone who never sees this repository.

The guard has a third test that is really a test of itself. Its route sets come from parsing dispatch source
by pattern, so a server rewritten to route some other way would quietly yield an empty set and both coverage
checks would pass on nothing. `theDispatchTablesParseIntoRoutes` asserts a floor. Fault-injected by renaming
switch labels until the parse collapsed: it fails with "the coverage checks are passing on almost nothing",
which is the failure the other two cannot report about themselves.

**What this adds to the method.** Every earlier corpus was checked by asking *is each claim here true?* That
question cannot find a missing claim. The API contracts needed the opposite question — *what exists that this
does not mention?* — and answering it required enumerating the code, not the document. Where a document is
supposed to be exhaustive, only the second question works, and no amount of care with the first substitutes
for it.

## The package javadoc, the CLI help, and the npm manifests — three clean corpora, for three different reasons

The fifth widening, and the first that found **no defects at all**. That is worth writing down in as much
detail as a finding, because the three corpora are clean for three different reasons, and only one of those
reasons generalises.

**The CLI help text** — `VellumCli` (30 commands), `WorkspaceCli` (17), `Cli` (13) — matches its dispatch
exactly, in both directions. Nothing advertised is missing; nothing dispatched is unadvertised. The reason is
mundane and reliable: *help text is re-read by its author every time they use the tool.* It is the only
documentation here with a feedback loop that tight.

**The package javadoc** — 27 `package-info.java` files, 331 lines — makes 14 architectural promises
("SWT-free and headless-testable" ×10, "nothing here may depend on EMF" ×2, "never `repository-server`" ×2).
All 14 hold. But they cannot *not* hold: `repository-clientkit`'s POM has exactly two dependencies,
`repository-client` and JUnit. SWT, EMF and the server tier are not on the classpath, so those files could not
compile if the promise broke.

That is the useful distinction, and it is new to this ledger: **a claim about what a thing does not depend on
is usually already enforced by the build; a claim about what exists is not.** `OperationMigrator` was the
second kind and drifted for the life of the document. "SWT-free" is the first kind and is free to write, free
to trust, and impossible to break. A guard over these fourteen would be ceremony that looks like rigour — it
would test the classpath, not the documentation. Deliberately not written.

**The npm manifests** were checked and mostly dismissed. Their `files`/`main`/`types` entries point into
`dist/`, which exists in a working tree only because someone built it; verifying it here proves the container's
state, not the manifest's truth. Recorded as *not usefully checkable from the repository alone* rather than as
clean.

### What the round did find: two gaps in the link guard's scope

Neither corpus was broken, but both sat outside what `DocLinksTest` looked at, and for the *same two reasons*
already recorded as this sweep's scope errors:

- **By directory.** `documents()` walked `docs/` plus the two root documents, so the 15 module `README.md`s —
  audited by hand earlier in this sweep, and passing — were never link-checked afterwards. A set verified once
  by inspection is a set that drifts from then on.
- **By format.** The check reads Markdown. The **38 `docs/design/…` citations in Java comments** — how package
  javadoc points a reader at the design note behind a package — were checked by nothing. Exactly the gap the
  rendered HTML twins fell through.

Both are now in the guard, with floor assertions so neither scope can quietly shrink back, and all four paths
fault-injected (a broken module-README link, a javadoc citation to a vanished note, and each of the two walks
collapsing to nothing).

The citation check scans **comments only**, which is not an optimisation but the point: a `docs/` path in a
*string literal* is data, not a claim, and `RenderedTwinsTest` deliberately names a note that does not exist to
prove it reports a vanished source instead of passing silently. Method step 8 says never resolve that collision
with an exemption — so the check distinguishes the two by where they live, and the fixture stays meaningful.

### A third gap, in the same guard, found by a reader's question

Someone asked whether there is an index to the rendered HTML — a plain question, not an audit. There are two:
`docs/published/README.md` for the eight hand-authored pages (*Where the Cache Goes* among them, under
*Developer reference*, with abstract, audience, artifact URL and status), and `docs/design/rendered/README.md`
for the sixteen generated twins. Every HTML file under `docs/` is named by one of them, and both were complete.

**But only one of them was guarded both ways.** `RenderedTwinsTest` enumerates the rendered directory and
compares it to the index as a set. The published index had no such check — and the two directions were not
symmetric:

| | Guarded before? | Evidence |
|---|---|---|
| Index row → deleted page | yes, incidentally | deleting `the-stranded-context.html` failed the Markdown link check |
| New page → no index row | **no** | an unindexed `stray-unindexed.html` dropped into the folder passed all 28 documentation guards silently |

The consequence is worse here than for the generated twins, because these pages have **no Markdown source**:
the index is the only route to them, so an unindexed page is published and unreachable. Fixed by the set
comparison `RenderedTwinsTest` already had, fault-injected in both directions — and the missing-page injection
now fails two tests rather than one, which is the right amount of redundancy for the direction that used to
fail none.

**Worth noting how this arrived.** Three gaps have now been found in this one guard, by three different routes:
two by asking what its scope excluded, and this one by a reader simply asking where something was indexed. A
question about *how to find a document* is a coverage question wearing ordinary clothes, and it was cheaper than
either sweep that preceded it.

### A fourth gap, in the same place, found by adding a document

Writing the [Rubric/EMF fidelity note](rubric-emf-fidelity.md) meant adding a row to `docs/design/README.md`,
which opens by calling itself a **live index** — "every note in this directory is listed here or, for the
Workbench drill-downs, in `vellum-rcp-index.md`; **checked both ways as of the audit sweep**."

That sentence was true and enforced by nothing. *As of the audit sweep* is a date, not a mechanism. It is the
same asymmetry as the published index one directory over, in the larger of the two folders — 51 notes against
eight pages — and it had survived the round that fixed the smaller one, because that round was looking at
`docs/published/` rather than at the class of claim.

The index could therefore only ever drift toward being incomplete, which is the direction a reader cannot
detect: a list gives no sign of what it omits. Fixed with the set comparison, spanning both indexes since the
README delegates the Workbench family to a sub-index rather than duplicating it. Fault-injected both ways — an
unlisted note appearing in the folder, and a listed note vanishing from it.

**Four gaps, four routes, one guard.** Two came from asking what the check's scope excluded, one from a reader
asking where something was indexed, and this one from *writing a document* and noticing the sentence the index
uses to describe itself. The pattern across all four is worth stating plainly, and it is
[method step 9](#method) in its most compact form: **a document that claims to be exhaustive is making an
assertion about a set, and only a set comparison can check it.** Every other kind of guard checks the rows that
are present. The next place to look is any other document whose opening line says *every*.

### Following that lead: five index claims, and one of them was false

The line above was a prediction, so it was worth cashing. Every Markdown document in the repository was scanned
for an exhaustiveness claim in its opening lines — 137 documents, 29 with a claim — and the 29 sorted into two
kinds. Most are **prose universals** ("every span's duration feeds a per-operation latency histogram"), which
assert something about behaviour and are checked, where they are checked at all, by a test of that behaviour.
Five are **enumeration claims**: a document asserting it lists a set that exists on disk.

| Claim | Guarded before | State |
|---|---|---|
| `docs/published/README.md` — every page in the folder | yes | clean |
| `docs/design/rendered/README.md` — every twin, no others | yes | clean |
| `docs/design/README.md` — every note, or the sub-index | yes, as of the round above | clean |
| `docs/design/vellum-rcp-index.md` — "every `vellum-rcp-*.md` … checked both ways" | **no** | clean, 14/14 |
| `docs/README.md` — "the **full index** grouped by topic" | **no** | **wrong — 3 of 25 missing** |

The documentation's own front page, the first thing a reader lands on, called itself the full index and omitted
**`authentication-and-access-control.md`**, `vellum-web-sdk-reference.md` and `multi-user-demo.md`. Two of the
three had exactly **one** inbound link anywhere in the repository — one edit from unreachable. The auth page is
the one that stings: it is not an obscure note, and the docs map was the one place a reader would look for it.

Two near-misses are worth recording as negatives. `docs/design/vellum-rcp-index.md` makes a claim *narrower*
than the guard added above it — that index has to list every `vellum-rcp-*.md` itself, which a union across two
indexes does not imply — so it was clean but unenforced, and the fault injection had to be built specifically to
show the narrow row failing while the broad one passed. And `docs/config-reference.md`, which makes the
strongest claim of all ("generated from `VellumConfigKeys.SCHEMA`"), turned out to be **properly guarded** by
`ConfigTest.theCommittedReferenceMatchesTheGeneratedTable`, running rather than skipped.

The five checks are now one table-driven rule rather than five methods, because five copies of a rule is the
defect this ledger keeps recording in prose. **The claim a corpus makes about itself is a testable artefact, and
the first place to look when a corpus has been audited by hand.**

A `SpecNamesTest`-style guard over javadoc was considered and rejected. There are **1,544 type-shaped
`{@code Name}` references** across the Java sources; 273 distinct names have no declaration here, and almost
all are legitimate — enum constants (`CONFLICT`, `MERGED`, `ADMIN`), JDK and EMF types, `.ecore` EClasses like
`ProjectStructure`, upstream Hessian and Cambium names. An allowlist would run past 250 entries of pure noise
to guard a handful of real names. This is the ledger's own lesson about triage precision, arriving at the point
where the right answer is to *not build the check* — `{@link}` is compiler-verified and needs no help;
`{@code}` is where the cross-module names live precisely because they cannot be linked, and no cheap tool
separates the rotten ones from the rest.

## The Rubric grammar — found by using the system, not by auditing it

The sixth widening, and it arrived from outside: a reader asked whether their EMF metamodel would survive being
expressed as a Rubric, and attached two real `.ecore` files (103 classes, 56 enums, 525 features) plus the
external one they inherit from. Generating the Rubric documents, validating them against `rubric.schema.json`,
and loading them through `RubricParser` turned up **two enforcement defects the whole audit sweep had walked past**
— because neither is a claim in a document. Both are the grammar disagreeing with itself.

| Defect | Schema | Parser | Runtime |
|---|---|---|---|
| `unique` on an attribute | **rejects** (`additionalProperties: false`) | accepts | honoured |
| `ordered` / `unique` / `conflict` on a **single-valued** feature | accepts | accepted | **silently discarded** |

The first meant a Rubric that parsed cleanly failed its own grammar's meta-schema. The second is worse in kind: a
declaration that validates, parses and *does nothing*, with no way for the author to find out. `RubricConflictPolicy`
begins `if (!many) return;`; `RubricEditor` consults `Attribute.unique()` only on the many-valued add path. Fixed by
adding `unique` to the schema and by rejecting all three list modifiers in the loader — all three, because fixing
only the one that was reported would have left the rule incoherent.

### Why `RubricSchemaConformanceTest` missed it — the same shape as method step 9, in a test

That test is good, and it exists precisely to catch this: it pins the grammar's two statements of itself, checks
both directions, excludes semantic rules deliberately, and fault-injects its own hand-rolled validator so it cannot
pass vacuously.

**Its correspondence walks two fixtures.** So it compares only the keys those fixtures happen to use, and neither
used `unique`. Adding a third fixture would have fixed that key and left the next one exposed. This is
[method step 9](#method) — *asking whether each present claim is true cannot find a missing one* — reached for the
first time in a **test** rather than a document, and the fix is the same: enumerate both sides and subtract. The
parser's accepted keys are now named constants read by the test, which compares them to the meta-schema's declared
`properties` as sets. Fault-injected in both directions.

### What made this round different

Every earlier widening was an act of *reading*: which documents exist, what do they claim, do the claims hold. This
one found nothing by reading. It found two defects by **running the system against input from outside the
repository** — a metamodel nobody here wrote, exercising combinations no fixture had.

That is a discovery route this ledger has not recorded before, and on the evidence it reaches further than the
sweeps: a document's claims can be checked by whoever wrote them, but only a stranger's input finds the case the
author never thought to write down. Worth noting alongside the reader's question that found
[the published-index gap](#a-third-gap-in-the-same-guard-found-by-a-readers-question) — two of the last three
findings came from someone outside the sweep, doing something other than auditing.

### One more, small and self-inflicted

Recording the fix, the explanation got written **twice in the same document** — once in the conflict-policy section,
once in a new one. Caught and deduped before commit. Worth the line because it is the ledger's own recurring finding
(*a quantity stated twice will eventually disagree with itself*) committed by the person writing the section about
enforcing consistency, in the document that now documents the fix.

## Resolved: three intermittent tests, two different causes — and neither was a short timeout

**All three are fixed** (2026-08-28), and the entry is kept because *how* they were owed is the useful part. The
two presence rows shared one server defect; the third had a different cause entirely — and the entry called that
in advance, from the signature alone.

Not a documentation defect, and not fixed when first recorded — kept because this ledger's job is to track what is owed,
and while auditing the API contracts the full-module suite failed three times in five runs:

| Test | Symptom |
|---|---|
| `PresenceOverJettyTest.twoClientsSeeEachOtherThroughTheRealTransportAndEndpoint` | `expected [ana, bob] but saw [ana]` — the second client's presence had not arrived when the await gave up. Twice. |
| `EditSessionPushTest.updateEmitsUpdatedNotEdited` | `expected [UPDATED] but was [REMOTE_ADVANCED, UPDATED]` — an extra event, not a missing one. Once. |
| `PresenceFleetOverJettyTest.aUserOnOneNodeIsVisibleToAUserOnAnotherThroughTheRelay` | `expected [ana, bob] but saw [ana]` — **the same signature as the first row**, on the cross-node relay path. Found 2026-08-28; passes 6/6 in isolation. |

All three pass in isolation — 5/5, 3/3 and 6/6 — and fail only under the whole module.

### What it actually was

The third row's identical signature was the lead, and following it found a **server defect, not a slow await**.
Instrumenting the client to record every snapshot it received produced this, reproducibly, under CPU load:

```
[] → [ana, bob] → [ana]
```

The correct view arrived, and a **stale one landed 1–21 ms later**. A presence snapshot is *absolute* — the client
applies it with `PresenceRegistry.replace` — so an out-of-order delivery does not arrive late, it **undoes** the
newer view, and nothing re-sends. The await then spun out its remaining ten seconds for nothing.

`PresenceHub.broadcast` computed a snapshot and then fanned it out **with no lock**. A local announce (a Jetty
socket thread) and a peer's relayed announce (the relay thread) interleaved as *compute A → compute B → deliver B
→ deliver A*. Fixed by making compute-and-deliver one critical section per project, which is sound here because
the `Sink` contract already forbids blocking. Under the identical CPU load that produced **6 failures in 14 runs**,
the fixed hub ran **14/14**; `PresenceHubSnapshotOrderingTest` now pins the invariant in-process, and removing the
lock makes it fail with the very same history.

**The lesson is the one this ledger keeps relearning.** "The await was too short" was a guess, and it was wrong:
no timeout would have helped, because the state had already gone backwards. The entry below was right to record
the symptom and refuse the plausible fix. It also called the shape correctly in advance —

**The third one narrowed the diagnosis.** It carries the *identical* assertion message to the first,
`expected [ana, bob] but saw [ana]`, on a different path (cross-node relay rather than a single endpoint). Two
tests failing the same way on two paths is not two timing accidents: it points at one thing — the await for a
*second* peer's arrival — rather than at three separate under-tuned waits. Whoever picks this up should start
there, and should expect fixing it to settle two of the three rows at once. Surefire here is sequential with
no JUnit parallelism, so this is not test-on-test interference in the usual sense; both tests await real
asynchronous delivery (a Jetty WebSocket, an event bus) and the timing that satisfies them is load-dependent.
The `EditSessionPush` case is the more interesting of the two: an *extra* event means the assertion is exact
where the contract may only be ordered, which is an assertion bug rather than a timing one.

Left as owed rather than papered over with a longer timeout, because "the await was too short" is a guess and
these are the tests standing between a notification regression and production.

### The third row: a missing barrier, not an over-exact assertion

The entry above predicted, from the *extra*-event signature, that this one was "an assertion bug rather than a
timing one". Half right, and the half it got wrong is worth recording.

`updateEmitsUpdatedNotEdited` commits on session `a`, then subscribes on session `b` under the comment
*"subscribe after the commit → capture only the update"*. That premise is false: `a`'s commit hints its peers with
`REMOTE_ADVANCED` **asynchronously**, so `commit` returning does not mean the hint has been delivered. The
dispatcher reads the subscriber list when it *runs*, so a late fan-out lands on a subscriber that registered after
the commit — capturing `[REMOTE_ADVANCED, UPDATED]`.

So the assertion was not too strict; the **setup was missing a barrier**. `InMemoryNotificationTransport`'s own
javadoc already says to use `awaitDelivered` "so the asynchronous path is the one under test", and the test file
already had a `settle()` helper doing exactly that — used by the test immediately below it, and not by this one.
Draining before subscribing makes the comment's premise true, and the exact-list assertion is then legitimate and
worth keeping.

Measured, under CPU load: **2 failures in 12 runs without the barrier, 0 in 12 with it**; the editsession suite
runs 17/17 across three consecutive rounds.

**The sibling was checked, not assumed.** `aSessionEmitsItsOwnLifecycleEventsInOrder` asserts the same exact-list
shape a few lines above, and is safe: it has a single session, so no peer exists to hint it. Enumerating the
pattern and subtracting is cheaper than waiting for the second one to flake.

## Resolved: a fourth intermittent test — and the wait was on the wrong signal, again

**Fixed** (2026-08-28). `vellum-example-spa`'s `EditPanel > shows the base version and the derived
string-attribute target` failed roughly **one full-suite run in four**, and passed 8/8 when its file ran alone.

### Getting it to speak

The entry was opened as owed with no failure message, because the failure had never been captured — every
observation was "the suite went red". Looping the full suite twelve times and keeping the log produced one on the
eleventh:

```
expected '' to be 'orig'
```

One line, and it named the mechanism. The test waits for `base v0`, then **synchronously** reads the edit input.
Those are filled by different async reads inside `useWorkspace`, and the input's value came from a *later*
effect — `useState("")` plus `useEffect(() => setValue(target.current))`. The assertion one line above it passes
(the `<option>` is rendered, so the targets had arrived), which is what pins it: the working state was there and
only the seeding effect had not flushed.

**This is the third time this session the answer was "the wait is on the wrong signal".** `EditSessionPushTest`
was a missing barrier in the setup, not an over-exact assertion. The presence flake was a lost update, not a
short timeout. Here the test waits on a value it does not assert. The shape recurs because waiting on *something
observable* is easy and waiting on *the thing being asserted* takes a moment's thought.

### Two fixes, and which one was load-bearing

- **The test** now waits on the input's value rather than on `base v0`.
- **The component** derives the displayed value instead of seeding it by effect: a keyed draft, so the box shows
  `target.current` until the user types and a changed selection discards a stale draft with no effect at all.

The component change is not cosmetic. The effect-seeded version has a real one-frame gap — the working state
arrives, the input renders **empty**, and only the next commit fills it. A user sees a flash of empty; the test
saw `''`. Same defect, two symptoms.

Measured at full-suite scope, since that is the only place it reproduces: **0 failures in 25** with both fixes,
against a baseline of ~1 in 4 (p ≈ 0.0008 if unchanged). Then each fix alone, **0/16 each** — either is
sufficient, and both are kept because they answer different questions: one makes the test correct, the other
removes the flash.

### The near-miss worth recording

The first A/B was run against the single test file and showed 0/15 for both variants — which proves nothing,
because the flake never appears in isolation. That is [the reproduction-scope
trap](#resolved-a-fourth-intermittent-test--and-the-wait-was-on-the-wrong-signal-again) this very entry had
warned about while it was still open, made an hour later by the person who wrote the warning. **Shrinking the
scope to make a flake cheap to measure is the same move as shrinking it to make it disappear.** The A/B was redone
at suite scope before any conclusion was drawn.

## Resolved: the j2cl bundle build failure was a module export, not a flaky compiler

**Resolved** (2026-08-29) — see [the diagnosis](#the-diagnosis-a-module-export-opened-as-a-side-effect-of-a-cacheable-task)
appended below; the account in this section is what was believed before it, kept because the wrong turns are the
useful part. `mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore package` sometimes failed with a
bare `Build failed, check log for failures` — no file, no line, no diagnostic, even under `-X`. It is **transient**:
the previously built bundles are left in place, and simply **running the same command again clears it** — three
sightings so far, each followed by three consecutive successes with nothing else changed. So it is a nuisance rather
than a blocker; it matters because the whole browser tier (five parity runners, WA/WB/WC) loads those bundles, and
because a build that fails one time in N with no diagnostic is exactly the kind of thing that gets mis-attributed.

### What was concluded, and why that was too strong

The first failure came while running the browser tier, and the cause looked settled. A `maven-clean-plugin`
execution had been added days earlier to clear the transpile output before each build (`1762526`), and removing it
made the failure go away. The A/B was clean and is still good: **with the execution firing a warm re-`package`
failed every time; with it suppressed the same command succeeded and re-emitted three bundles.** The execution was
reverted on that evidence, and the reasoning written into the pom — that clearing output the plugin's incremental
cache believes it has already produced leaves the next build with nothing to emit — was recorded as the cause.

Then the same failure appeared again **with the execution already gone**, immediately after a full reactor build.
So the A/B established what to revert, and nothing more. There is a second path into the bad state, and it is not
this one.

Two intermediate diagnoses were also wrong, in the same direction each time:

1. *"`process-classes` is in the `test` lifecycle, so `mvn test` deletes the output."* Half true — it does — but
   moving the execution to `prepare-package` did not help, because the phase was never the mechanism.
2. *"The plugin is non-idempotent on re-`package`."* Not reproducible: from a manually emptied `target`, `package`
   three times running succeeds, and `package` → module `test` → `package` succeeds.

### What is actually known

- The failure has **never been reproduced deliberately**. Every constructed sequence passes.
- It is transient, not sticky: an immediate retry of the identical command succeeds, every time so far.
- The first two sightings followed a long, memory-heavy build, which made resource pressure the obvious
  suspicion (the forked transpile runs with an 8&nbsp;GB Node heap cap). **The third did not** — it followed only
  a short doc-guard run and a `validate` — so that hypothesis is weaker than it looked, and nothing has replaced
  it. Two data points that fit a story and a third that does not is not a finding.
- The plugin's silence is what makes this expensive. `-X` adds a full dependency dump and not one word about the
  actual failure, so there is nothing to read; this is [the *tool that silently skips input*
  problem](#the-finding-underneath-three-source-files-were-invisible-to-grep) in a different costume — a tool that
  fails without saying why is as bad as one that skips without saying what.

### The method note

This is [step 10](#method)'s corollary earning its keep against me. A failure signature that **repeats** points at
one mechanism — that inference held for the presence flake and fixed two rows at once. But the second appearance
here had the *same* signature and a *different* cause, because the first fix removed one path into a state that
has another. **A repeated signature bounds the number of mechanisms only while every instance is still
unexplained**; once one is fixed, a recurrence is evidence *against* the explanation, not for it. The honest
posture after a fix that "worked" is to keep watching the signature, not to close it.

Whoever picks this up should start by making it happen on demand, because every diagnosis so far has come from
reasoning about a failure that could not be re-run. It is transient and retry-clearable, so the cheap approach is
a loop — `package` in a loop until it fails, capturing the plugin's own working directory and the machine's
resource state at that moment — rather than another constructed sequence. A rate is the first thing worth
knowing: one in fifty and one in five point at different mechanisms. Failing that, the plugin's silence is itself
the tractable defect: making it say *anything* about which task failed would turn this from archaeology into a
bug report.

## The module READMEs

Sixteen READMEs sitting beside the code they describe. **Zero broken links, and every name flag was a browser,
JDK or EMF platform type** — the first corpus in this sweep to come back essentially clean.

That is itself the finding, and it is not luck: these are the documents *closest to the code*, edited by
whoever last touched the module. Every corpus that drifted badly was one step further away — a design note
about a subsystem, a runbook about an operation, an index about a set of records. **Distance from the code
predicts drift better than any other property observed here**, including document age and length.

Two exceptions, both small: `vellum-engine-mergecore/README.md` claimed `repository-core`'s "262 tests" (275
today) — corrected the same way as everywhere else, by removing the number rather than refreshing it. Its
"19 fixtures" and `repository-client`'s "79-test suite" were both exactly right.

### The finding underneath: three source files were invisible to grep

Chasing why the name index kept reporting `PresenceHub` as missing — **twice**, and both times the conclusion
drawn was "this type does not exist" — turned up a real defect that has nothing to do with documentation.

Three Java files contained a **raw NUL byte**, used deliberately as a key separator
(`update.origin() + '\0' + update.username()` in `PresenceHub`, the same in `SiblingUniquenessConstraint`,
and a test constant). One control byte is enough: `file(1)` reports the source as `data`, and `grep` reports
*"binary file matches"* instead of the matching line. Code search, linters, review tools and diff viewers all
take that shortcut, so those three files were silently absent from every text-based search of this repository.

Fixed by writing the escape (`'\u0000'`) instead of the byte — javac produces the identical char, and all 17
`PresenceHub*` tests plus the constraint's 3 stay green. `SourceIsTextTest` now fails the build if any
source or documentation file grows a raw control byte, fault-injected by putting one back.

The lesson generalises past this repo: **a tool that silently skips input is worse than one that errors**, and
an audit built on grep inherits every one of grep's silences. This one cost two false "missing type" verdicts
before the cause was found.

### The "essentially clean" verdict did not survive re-reading one of the sixteen

`repository-rcp/README.md` was in that corpus and came back clean. Audited again on 2026-08-28 against the Tycho
tree, it yielded **six** findings — so the clean verdict above was a fact about the questions asked, not about the
document.

The largest is method step 9 in its usual form. The README's `Layout` block enumerates the module tree, and it
listed **eight of sixteen** modules. The dates say the rest plainly: the block was last edited **2026-08-10**, and
the bundles it omits landed **2026-08-21** (`samples.extlibrary` and the three generated
`org.eclipse.emf.examples.library*`) and **2026-08-26** (`minimal`, `minimal.product`, `minimal.tests`). Every claim
in the block was true; the block was half a tree out of date, and nothing about reading it says so. The first
audit checked whether the listed directories existed — they all did.

Two more were **self-contradiction inside a table I had written the same day** (step 2), which is the sharper
lesson. The verified-run row broke 76 tests down as `70 · 6 · 3` — that sums to 79 — and the module row decomposed
17 as "target, 8 bundles, 3 generated …, feature, both products, 3 test bundles", which sums to 18 and miscounts
the nine `eclipse-plugin` modules as eleven while omitting the reactor's own aggregator. Both numbers came from
reading the build log rather than counting the artefacts: the real split is `67 · 6 · 3` across `34 · 4 · 1`
classes, from the surefire XML. **A freshly written measurement is not a verified one** — this ledger's step 5
marks historical numbers as historical, and the case it missed is a number that was wrong the day it was written.

The remaining three were ordinary drift, all in the same direction — a set that grew past its description: the
two-worlds table named 4 of 9 bundles, 1 of 2 products and 1 of 3 test bundles; the materialized-products path
named one of the two `eclipse-repository` output directories; and the M10 bullet listed the Developer perspective's
three diagnostic views while the bundle had since grown a user-management surface (`UserManagementView`,
`OperatorSession`, two dialogs).

**What this says about the corpus verdict, not just this file.** The module-README section above explains its clean
result with *distance from the code predicts drift* — and that explanation still holds, because `repository-rcp` is
the one README in the set that does **not** sit beside the code it describes. It describes sixteen sibling modules
from their parent directory, so no single bundle's author is its natural editor. The rule survives; this document
was the exception inside it, and the sweep did not notice because a corpus-level verdict hides its own outliers.

Chasing one `SOURCE_DATE_EPOCH` mention out of `vellum-rcp-packaging-and-tests.md` into
`production-readiness-checklist.md`'s `[x] reproducible build` led to the most operationally consequential
finding of the sweep, and it was not a documentation defect.

### Resolved: the container build

**`deploy/Dockerfile` could not build this repository.** It predated the reactor carve-up and still assumed a
single-module layout: `COPY src ./src` against a root that has no `src/`, then
`COPY --from=build /src/target/repository-*.jar` for a jar now produced into each module's own `target/`,
under a glob ambiguous across a dozen modules. Its header also asserted three things that did not hold — that
the build was reproducible, that `SOURCE_DATE_EPOCH` kept the output byte-identical, and that it produced a
"stripped jar".

**Why nobody noticed:** `supply-chain.yml`'s `Build image` step was gated
`if: startsWith(github.ref, 'refs/tags/')`, so it ran only on a release tag. The container path — the
documented production deployment — was exercised on no ordinary commit and would have failed at the moment it
mattered most. This is the CI form of the pattern the whole sweep keeps finding: **the check exists, and the
one condition under which it runs is the condition nobody tests.**

**Now fixed.** The image builds `repository-dist` (the same distribution as the release tarball, so the two
cannot diverge) via `-pl repository-dist -am`, which also skips the RCP/Tycho bundles it never needed. CI
builds and `/healthz` smoke-tests it on **every** run; only publishing and signing stay release-gated.
Reproducibility is real rather than asserted: `<project.build.outputTimestamp>` in the root pom — the property
Maven actually reads — verified by building twice and diffing (byte-identical) and by overriding it (bytes
change; the ISO-8601 and epoch-seconds forms agree). PROD-18's `[~]` is back to `[x]`, and the checklist is
57 of 57.

**Two defects that only running it would find**, both caught before the fix shipped:

- The launcher arrives **mode 0644**. `repository-dist` stages `bin/` with maven-resources-plugin, which drops
  the mode; only the assembly descriptor re-applies `0755`, on the way into the tar.gz — not into the
  directory the image copies. The image would have built cleanly and died at start with "permission denied".
  Found by running the built distribution rather than reading it.
- A `**/dist` line in the new `.dockerignore` would have excluded `repository-dist/src/main/dist`, which holds
  those very launcher scripts — producing an image with no entrypoint, from a build that succeeded.

`ContainerBuildTest` guards all of it: the module the image builds, the entrypoint existing *and* being
chmod'd, the `.dockerignore` rule that would eat it, the reproducibility property (against the built jar), and
the CI gate not returning. Each assertion was fault-injected and watched to fail. One of them was wrong when
first written — comparing `ZipEntry.getTime()` to the configured instant passes only under `TZ=UTC`, because a
zip stores a bare wall clock; it now compares the stored wall clock and is verified green under
`TZ=Asia/Tokyo`.

The Helm chart had the same shape of defect and is fixed alongside, since the image is what it runs: it set
`service.port: 8443` for the containerPort, both probes and the Service, but never set
`VELLUM_REPOSITORY_PORT` — so the server listened on its 8080 default while everything else looked at 8443,
and the pod could never become ready. Likewise it mounted the TLS keystore Secret without ever naming it in
`VELLUM_REPOSITORY_TLS_KEYSTORE`, leaving a plaintext port under `scheme: HTTPS` probes. Both now derive from
the same values, so they cannot drift.

## Resolved: the rendered HTML twins

`docs/design/rendered/` holds sixteen one-page HTML pages, also published as live artifacts. This sweep
recorded eight as "behind their source". Both halves of that entry were wrong, and the correction is the
finding.

**The count was wrong.** Comparing each page's last commit against its note's, **fourteen of sixteen** had
drifted, not eight. The eight were the ones the sweep itself had touched; the rest had drifted earlier and
nobody had checked.

**The premise was wronger.** The old banner said the pages are "generated from" the notes, so the obvious fix
was "commit the generator and run it in CI". **No generator could produce these pages.** They carry
hand-authored material that exists nowhere in the Markdown — a dek under each title, a curated `meta` row in
place of the note's `Status`/`Grounded in` block, section kickers, and bespoke hand-drawn SVG diagrams
(`tier-a-client.html` opens with an architecture figure the note does not contain). Regenerating would have
destroyed the work while appearing to fix the problem. A rendering is a **second document about the same
subject**, and it goes stale the ordinary way.

**What "behind their source" actually meant.** Auditing the pages directly — every Status against its note's,
every type name against the code — found the drift was far narrower than fourteen pages of prose. Most of the
sweep's edits were to `Grounded in` package paths, which these pages deliberately do not render. Five pages
carried a real defect:

| Page | Finding |
|---|---|
| `emfjson-binding-seam` | Status read **"Proposal — not implemented"** for something built twice over (the `EmfJson` lifter *and* the Rubric metamodel). The worst class of staleness: a reader concludes the feature does not exist. |
| `vellum-sdk` | Presents a Java-only tier map as the whole SDK; the browser tier (ADR 0015) shipped after it. Gained the note's scope caveat. |
| `reservation-conflict-detection` | Vocabulary table missing its `MultiAttribute` row — **the same defect the Markdown had**, corrected there and not here. A table describing a set that later grew, for the fourth time. |
| `persistence-and-fleet-coordination` | All fourteen `File.java:NN` citations, six of which the audit had already proved point elsewhere. Now `Type.method`. |
| `tier-bc-client`, `tier-b-buildout` | A `transport/EditView*` glob that no longer matches (the classes moved a package deeper), and `SecuredService` for `SecuredRepositoryService`. |

The name check over all sixteen pages also produced its usual false positives, and one instructive one:
`reserved-structure-metamodel.html` flags `ProjectStructure` and `StructureNode`, which **are** live EClass
names in `structure.ecore`. That page is right — and the reconciliation table this ledger added the day before
was wrong, having recorded them as renamed to `Structure`/`DirNode`. Those are the *client-side Java* view of
the same tree; `Structure` is a constants holder, not a rename. **Two live layers read as one stale name.**
Corrected in all four notes that carried it.

**What keeps them honest now.** `rendered/rendered.lock` records the SHA-256 each source note had when the pair
was last reviewed together; `RenderedTwinsTest` (in `repository-integration-tests`, so it runs on every
`mvn verify`) fails when a note moves ahead of its twin, and also checks that every page has a row, that no row
is orphaned, and that the index lists exactly the pages on disk. Fault-injected in both directions before being
believed: a real edit to a note turns it red, naming the page and both hashes.

The guard detects drift; it cannot repair it. Re-locking a row without reading the diff defeats it — which is
the honest limit of any hash-based guard over hand-written prose, and is stated in the lock file itself.

**How the draft cohort resolved.** Five notes were exempt from the "named type must exist" test but still owed
a check that nothing had quietly shipped. **Three had**: the structure/naming layer, the offline client (twice
over — Java and browser), and the production-readiness roadmap, whose sibling checklist had reached
56 of its 57 acceptance criteria while the assessment still said "not built". Two were accurate: `history-audit-projection.md` really is
unbuilt, and the EMFStore comparison makes no claim about itself. That ratio is the argument for the check —
**"draft" is a claim with an expiry date, and nothing expires it.**

## Leads from triage — closed

Names that appeared in backticks in a note claiming to be built and were not declared anywhere in the repo.
Each needed reading in context before it counted as a finding. **All are now resolved, and the residual — after
the three batches that did carry real findings — was 100% noise.** That is the useful result: once the genuine
drift is out, what a name-index triage has left is not a shortlist, it is a taxonomy of its own blind spots.

Resolved with real findings (the triage pointed at the right note, for the wrong reason):

- ~~`jsonschema-binding-seam.md` / `emfjson-binding-seam.md`~~ — the rest of the note had *not* kept up with the
  concession in its Status block, and the sweep found the same claim asserted as fact in the sibling.
  `MappingReport` is now recorded as owed on both seams rather than described as enforcing anything.
- ~~`vellum-sdk.md`~~ — `WorkspaceModel`/`ProjectNode` were false positives (the note labels them as former
  names); the guards were real, and carry a `Guard` suffix. The finding the triage could never have surfaced was
  the missing browser tier — **absence of a subject, not a wrong token.**
- ~~`reservation-conflict-detection.md`~~ — all four flags were false positives with good reasons, and the real
  finding was a type the triage could not see: `MultiAttribute`, present in code and absent from the note's
  table.

Resolved as false positives, one distinct cause each — worth keeping, because each is a way the method lies:

| Flag | Note | Why it is not a defect |
|---|---|---|
| `DEFAULT_MAX_BYTES` | `workspace-admin-parity.md` | **Real and correct.** `LocalBlobCache.DEFAULT_MAX_BYTES` is 64 MiB, exactly as the note says. The index holds *type* declarations; a constant is invisible to it. |
| `EncryptedFile`, `Keychain` | `workspace-admin-parity.md` | Prose shorthand for the `*CredentialStore` family, all four of which exist. Rewritten as `{EncryptedFile,InMemory,Keychain,EquinoxSecure}CredentialStore` so the names a reader greps are the names in the code. |
| `AccessDenied` | `admin-operator-ui.md` | The note says `AccessDeniedException`, which exists. The extractor split the token. |
| `HistoryRowVM` | `vellum-rcp-history-browser.md` | The note labels it, on the same line, `// SKETCHED, NOT BUILT`. |
| `ConflictRowVM` | `vellum-rcp-merge-wizard.md` | A class in the note's own mermaid `classDiagram` — sketch vocabulary, and already mapped in that note's reconciliation table as having no built equivalent. |
| `RepositoryView` | `vellum-rcp-index.md` | EMFStore's upstream class (its Browser view), named for comparison. |
| `ProjectHandle` | `vellum-rcp-share-checkout.md` | Already fixed — the name is no longer in that note. A stale lead, not a stale note. |

So the triage's residual noise came from seven different places: constants, prose shorthand, sub-word
tokenization, self-labelled sketches, diagram classes, upstream references, and its own staleness. **A
name-index triage is a reading list whose precision falls to zero exactly as the real findings run out** — the
last flags cost the most to check and yield nothing, which is the point at which to stop running it rather than
to keep chasing.

## The starter template: a copy that cannot be checked by reading

`create-vellum-app` generates an app whose hard part is copied — the classic Web Worker, the Vite plugin that
locates and orders the transpiled J2CL bundles, the hook that owns the worker's lifecycle. A copy is a documentation
problem wearing different clothes: it is correct on the day it is made, and there is no reason it stays correct.
So it gets the cookbook's treatment — the copies are byte-identical to the example apps' and a test compares them —
with two things learned in the making that the cookbook's guard did not have to face.

**A shared-file guard is only as strong as its exclusion list, and the exclusion list is invisible.** The guard
compares six files. It cannot compare the seventh, `engine-bundle-dir.mjs`, because that one genuinely differs per
checkout — and nothing about a passing run tells you whether the exclusion is honest or whether someone quietly
moved a file out of the compared set to make a failure go away. The remedy is the ledger's own step 8, applied to
the negative space: a second test asserts that the excluded file *does* differ, and that it is absent from the
shared table. An exclusion that has stopped being necessary now fails, instead of silently shrinking what is
guarded.

Making that exclusion small enough to state was itself a change to the code being documented. The bundle directory
was originally three lines inside the 60-line plugin, so "identical apart from the path" could only have been
checked by diffing modulo a regex — the kind of comparison that is one bad edit away from proving nothing. Moving
the constant into its own five-line module made the plugin byte-identical everywhere and reduced the exception to a
file. **When a guard is hard to state, that is usually a fact about the code's factoring, not about the guard.**

**And the guard the text cannot give you: `vite build` succeeds with the engine missing.** The plugin's designed
behaviour when the bundles are absent is to log a hint and emit nothing, so the app still builds and runs
read-only — which means a scaffolded app can build green while the thing the template exists to wire up is not
there at all. Its exit code is not evidence. So `npm run verify` asserts the three bundle files appear in the build
output, and that check was confirmed by pointing the template's bundle directory at a nonexistent path: `vite
build` passed, the bundle assertion failed. Fault injection in both directions, on a check whose whole value is
that it disagrees with the exit code beside it.

That is also why the build lives in `npm run verify` and not in `npm test`. It needs the example apps' installed
`node_modules` and the Maven-built bundle, and the tempting shape — `it.skipIf(...)` — would report a green suite
for a starter nobody had built. It fails loudly when its prerequisites are missing instead, on the same principle
as the parity gates: a check that can quietly not run is worse than one that is not there, because it is counted.

## The testing kit: the fake you do not write

A testkit's obvious shape is a hand-written `FakeFacade` — an object with the right method names returning plausible
values. Every example app in this repository has one, and so did the starter template's tests: six near-identical
copies, each written by reading the real facade and guessing. That is a second implementation of the workspace
verbs, and a second implementation is a thing to keep in step, not a proof.

`openTestWorkspace` is built the other way round. It runs the **real** `WorkspaceFacade`, over the real
`WorkspaceHost`, the real stores and the real worker RPC protocol, and substitutes only the two things a unit test
cannot have: the J2CL bundle and the network. The substitution points were not chosen for convenience — they are
the two seams that need a build artifact and a socket. Everything between them is production code, so there is
nothing to drift: the pending log, the snapshot, the write lock, the commit token and `checkout`-recover behave in a
test exactly as they will in a browser, because they *are* those.

**What that buys is not tidiness, it is reach.** Three scenarios are effectively unreachable with a hand-rolled
fake, and all three are the ones an offline client gets wrong: a stale-base 409 driving `commitWithRebase`, an
idempotency key de-duplicating a lost acknowledgement, and uncommitted work surviving a reload. A fake keeps its
state in the fake, so "reload" has no meaning in it. `reopen()` builds a fresh host over the same durable storage,
which is the actual thing.

**Where the substitution does cost something, say so and point at what covers it.** The in-memory engine is not the
merge algebra — no normalization, no reference reconciliation, no delete handling — and the contract deliberately
never asserts what a three-way merge of two contending reference edits should produce. That is settled against the
Java goldens by the parity gates and in real Chromium by WA/WB/WC. Re-guessing it here would produce a second
answer, and the second answer is always the one that is wrong.

The contract itself got the treatment this ledger keeps arriving at: it has been watched failing. Four faults were
injected into the testkit's own engine — records nothing; previews by reconciling for real; aborts with an empty
inbox; commits an empty change package — each correct about everything else, and each asserted to be caught by a
**named** check with a named message. The fourth is the one worth keeping in mind: an engine that clears pending
without sending anything leaves a client whose UI goes clean while nothing left the device, and *every* client-side
assertion passes. Only `serverState()` catches it. That is why the contract's subject carries the server's view at
all, rather than trusting the workspace to report on itself.

One smaller thing, found by running it. The first version put the shared fixtures in `conformance.test.ts` and
imported them from `drift.test.ts` — which re-ran that file's top-level `workspaceContract(...)`, quietly doubling
the contract suite to 22 tests where 6 were expected. The count was the only symptom, and only because it was read.
**A test file imported by another test file runs twice**, and nothing fails when it does.

### The same raw NUL, three times in two commits

`SourceIsTextTest` has now caught a raw `0x00` in newly written source on three separate occasions this session:
twice in `create-vellum-app`'s React template, once in the testkit's `opKey`. Every one was the same intent — a NUL
separator in a template literal — and every one should have been the six-character escape `\u0000`, which compiles
to the same character and leaves the file legible to grep, code search and every review tool.

The testkit's occurrence is the instructive one, because the line above it read *"Written as the escape, never as a
raw byte"*. **A comment asserting the property is not the property**, and nothing between the author and the commit
disagreed: `tsc` accepts it, vitest runs it, the drift guards compare it against a source that has the same byte.
Only a check that reads the file as bytes can see it, and this is the third time it has been the only thing that
did.

There is no fix to make here beyond the three already made — the guard works, catches it every time, and names the
file and offset. What is worth recording is the shape: this is a defect class that is *invisible to every check that
reads source as text*, which is all of them except one. The lesson the ledger keeps re-learning in a new costume is
that a guard's value is not how often it fires but whether anything else could have fired instead.

## The verification tiers, and what each one is the only thing that catches

This ledger has recorded findings for a long time without recording what was *run* to look for them. The numbers
below are the state at the end of the session that added the starter template and the testing kit — a baseline a
later run can be diffed against, which is the only thing a tally is good for.

| Tier | Command | Result |
| --- | --- | --- |
| Maven reactor | `mvn -o -B test` | 2,482 tests · 0 failures · 0 errors · 30 skipped, over 558 test classes in 25 modules (18 produce surefire reports) |
| Web packages | `npx vitest run` in each | 465 tests across 9 packages: client 301 · react 14 · svelte 16 · vue 16 · example-spa 24 · -svelte 19 · -vue 19 · create-app 24 · testkit 32 |
| Starter template | `npm run verify` in `vellum-create-app` | 12/12 — three templates scaffold, build with the engine bundles emitted, typecheck, and pass their own starter tests |
| Merge parity | five `parity/run-parity*.mjs` | 19/19 · 19/19 (+19/19 write-locked) · 19/19 (+38/38) · 19/19 · 18/18 |
| Real browser | `e2e` WA · WB · WC | 19/19 · 16/16 · 4/4, in Chromium against a live `vellum-server` |
| Soaks | WA `--soak` · WB · WC | 59/59 · 19/19 · 4/4 |
| Tycho / RCP | `xvfb-run mvn -Ptycho … clean verify` | 76 tests · 0 failures over 39 classes in 17 modules; both products materialize |

**The table is a baseline, not a quality claim.** Every number in it was green before the session's work existed
too. What matters is the second column of a coverage map — what a tier is the *only* thing that can catch:

- **`SourceIsTextTest`** — a raw control byte in source. Invisible to `tsc`, to vitest, and to both drift guards,
  because all of them read source as text and a NUL is a legal character in a JS string.
- **The parity gates** — the transpiled engine disagreeing with the Java goldens. Nothing on the TypeScript side
  can see this; the goldens are the only authority for the merge algebra.
- **WA/WB/WC** — the engine, the real browser storage and a live server disagreeing *together*. A unit test
  substitutes at least one of the three by construction, so it cannot.
- **The soaks** — a convergence failure that only appears at scale or under a seed nobody would write by hand.
- **`create-vellum-app`'s `verify`** — a generated app that typechecks and builds and yet has no engine, because
  `vite build` succeeds when the bundles are absent by design.
- **Tycho** — an RCP bundle that resolves in the IDE and not in a product, or a SWTBot assertion that only fails in
  a real workbench.

**The empirical result from this session is lopsided, and worth stating rather than averaging away.** Two full-suite
runs were made; **both failed on first execution, both on `SourceIsTextTest`, both on a raw NUL in source written
minutes earlier** (see the entry above). Every browser-tier, soak and Tycho run confirmed no change. That is not
evidence those tiers are low-value — the session's work was a scaffolder, a set of file templates and a test
double, none of which the engine or the RCP tier loads, so they were regression checks and they held, which is
what a regression check is for. It is evidence of something narrower and more useful: **the tier that finds
something is the one whose subject you just touched**, and the discipline that pays is running the tiers that
cover what changed *before* claiming the change is done — not running everything and reading the total.

## The anchors nobody resolved — a scope gap hidden behind one `continue`

Asked to continue with nothing outstanding but the j2cl build, the next question was the one this ledger keeps
rewarding: *what is a document claiming that nothing checks?* The answer was sitting inside the link guard itself.
`DocLinksTest.everyRelativeLinkInTheDocsResolves` split each target at the `#`, checked the path, and dropped the
fragment with the comment *"a pure fragment, checked by the anchor rules of whoever renders it."* Nobody renders
these to a failing build.

Behind that one line, **five anchors had rotted across 224**, in a corpus this ledger's own status block describes
as audited and guarded — and **two of the five were in that status block**, one of them naming an item that had
since been resolved and renamed. The header also still claimed one outstanding item and named the wrong one: the
four intermittent tests were all resolved, and the j2cl bundle build it did not mention was the only thing left.
**The ledger had drifted from itself, in the paragraph whose job is to say what is owed.**

The five have three causes, and not one is a typo:

| Cause | Instance |
| --- | --- |
| A heading gained a qualifier | `### 13.5 Operation-history migration (full-fidelity)` was annotated `— *designed, not built*` **by the very fix that recorded it as unbuilt**, and the link to it broke |
| A heading was renamed | an `Owed:` section became `Resolved:` — which is what resolving it looks like — and two links naming the old title kept pointing at nothing |
| The target never existed | a note says "see The modifiers below"; there is no such heading, and the table it means lives under a differently-named section |

The first two are this ledger's recurring finding wearing new clothes: **a link is a claim about a document's own
structure, and editing a heading is precisely the edit that invalidates it.** Both were introduced by fixes — the
annotation and the rename were correct changes that silently broke the references to them. That is why review never
catches this class and a resolver always does: nothing is misspelled.

**Two of the seven first flagged were false positives**, and reading them is what removed them:
`reservation-conflict-detection.md` plants explicit `<a id="opposite-reservations">` anchors above two dash-qualified
headings, so its links resolve. Whoever wrote them had hit the em-dash truncation and worked around it by hand
rather than by fixing the link — a workaround that is invisible to a reader and would have been invisible to a
guard that did not know about `<a id>`. Checking the check before believing it moved the count from seven to five.

`DocLinksTest.everyAnchorResolves` now resolves every fragment — same-document and cross-document — against the
target's headings plus its explicit anchors, with GitHub's duplicate-heading suffixes. Fault-injected in the usual
way: changing one anchor's doubled hyphen to a single one fails the build naming the file and the fragment.

**This is the third time a defect here was in the guard's scope rather than its logic**, and the third time the
missing scope was one the guard had explicitly decided not to cover. The pattern is now specific enough to state as
a rule: *a comment explaining why a check skips something is the highest-yield place in this repository to look for
the next finding.* All three — the module READMEs, the Java-cited doc paths, and now the anchors — were named in
prose as out of scope, in the very file that would have caught them.

## Attachments: the test double was the thing that would have lied

The browser had no file-attachment surface at all — the Java tour's scenes 8 (attach a file) and 17 (a file
conflict) had no counterpart. Building one is ordinary work; what is worth recording is where it nearly went wrong,
because it was not in the production code.

**Every interop fact was read off the Java side before anything was written.** The element type is `"File"`; the
attributes are `name` / `blobHash` / `size` / `contentType`, and `size` carries the `l` tag because it is a Java
`long`; the container is a single-valued reference; the endpoints are `POST /blobs` (octet-stream, answering
`{ ref }`) and `GET /blobs/{hash}`, with 404 meaning absent; the address is a lowercase-hex SHA-256, matching
`HexFormat`. Getting any one of these wrong produces an element that decodes to something else on the desktop rather
than an error in the browser — so none of them was inferred from the shape of the TypeScript.

### Two fakes, and only one of them failed loudly

The first run of the new client tests failed ten of nineteen. `FakeBundle` — the fake every other runtime test in
`vellum-client-web` shares — models base-versus-pending orchestration and returns an opaque `{ base, pending }` for
`project()`. Every attachment read goes through the **element list**, so nothing could be listed. That failure was
the good outcome: the fake was wrong for this test and said so immediately. The fix was a `FileAwareSession` that
materializes the three op families a `File` node uses, with the real project shape taken from `WireCodec.encodeProject`
and `WorkspaceDirectory.of` rather than from what would have made the test pass.

The testkit's fake would **not** have said so. `@vellum/testkit`'s `applyOperation` handled a single operation family
— single-valued attributes — and ignored everything else, by an explicit and well-argued decision: *the testkit is
not a second implementation of the merge algebra, and pretending otherwise would be the way it ends up lying.* That
reasoning is right. Its scope was too broad. An app developer writing an attachment test against
`openTestWorkspace()` would have attached a file, listed the folder, got an empty array back, and had no way to tell
whether the bug was in their code or in the double. **A test double that silently returns nothing is worse than one
that is absent**, because the absent one cannot be believed.

The distinction the fix rests on: *applying* a create, a delete, or a single-valued reference is bookkeeping;
*reconciling* two of them is algebra. The testkit now does the first and still refuses the second, and the doc
comment says which is which — the restriction was correct in kind, and only ever wrong in reach.

This is the fourth consecutive finding of the same shape, and the third in a row where the prose naming the
exclusion was the map to it. The rule the previous section stated held again without modification.

### The cache is durable state, and the contract had nowhere to put it

`TestWorkspaceStorage` carried the snapshot store and the pending log — the two things that survive a reload. An
attachment needs a third. Between `attach` and the upload the user's file exists in the blob cache and **nowhere
else**: not on the server, not derivable from the pending log. A testkit that dropped the cache on `reopen()` would
model a browser that silently corrupts unsynced attachments, and would let an app that mishandles them pass. So the
cache joined the durable side, and the reload test asserts the bytes come back.

Two smaller things, recorded because they are the kind that rot:

- A `beforeAll` in the new test assigned `webcrypto` to `globalThis.crypto` "because Node has no ambient
  `crypto.subtle`". On Node 22 under vitest it does — verified with a throwaway probe rather than assumed — so the
  branch never fired and the comment described a world that no longer exists. Removed rather than left as a
  portability gesture.
- `AttachmentService` tracks what it has uploaded in memory, so after a reload it may re-upload content the server
  already holds. The store is content-addressed, so that costs bandwidth and never correctness; the alternative — a
  round trip per hash to ask — would defeat the offline case that justifies the whole design. Documented as
  behaviour, not filed as a defect.

**Still absent, and deliberately so:** the browser has no branch create/merge surface (the Java tour's scene 13).
That is the next real gap, and naming it here is cheaper than rediscovering it.

## Branch and merge: the browser gap was a server gap

Asked to add branch create/merge to the browser, the first useful act was not writing browser code. It was checking
what the server would accept — and the answer was **nothing**. `GET /projects/{id}/branches` listed branches;
creating one and recording a merge commit existed on `RepositoryService` and `VersioningEngine` and had **no HTTP
route at all**. The Java tour's scene 13 says so in its own javadoc — *"branching is not a Golden-Path handle verb
today … the branch operations drop to the in-process `RepositoryService`"* — which is exactly the kind of sentence
this ledger has learned to read as a map. A feature reachable only in-process is a feature no client outside the JVM
has.

So the work ran server-first: a `mergedFrom` on the commit path, a `POST` on the branches route, then the browser.

### The default branch was wrong in four files, and nothing could have noticed

Establishing the facts turned up a live defect that had nothing to do with the request. `Branch.DEFAULT` is
`"trunk"`. The browser's `WorkspaceHost`, `WorkspaceRegistry`, `AutoUpdater` and the worker config all defaulted to
`"main"`.

The e2e README already records this class of bug being found once — the SPA exercise hit it, and the fix aligned
`gateways.ts`. **The other four sites were never touched.** Nothing failed in the years since, for a reason worth
stating plainly: *every harness passes a branch explicitly*, so no test exercised any default. And the one site where
it mattered most fails silently by construction — `AutoUpdater` filters version events by branch, so with the wrong
default it matched nothing, and auto-update simply never fired. No error, no 404, no log line: the feature was just
absent.

The fix is one exported `DEFAULT_BRANCH` that every defaulting site imports, and a guard that reads `Branch.DEFAULT`
**out of the Java source** and compares — the same technique as the doc guards, asserting against the other
language's actual text rather than against a second copy of the belief. A companion check greps the four files for a
fresh branch literal, because the failure mode that returns is a *new* hard-coded default that happens to match
today's value.

Both halves were fault-injected. Reverting one site to `"main"` fails the grep by filename; the cross-language
assertion fails if either side moves.

### Merging is a commit, and that had to stay true through three layers

The temptation was a `POST /projects/{id}/merge`. It was refused, and the reason generalizes: a merge commit must be
idempotent under retry, refused on a stale base, refused under another client's sync lock, validated at the trust
boundary, and charged against every quota. `SecuredRepositoryService.commit` already does all five. A parallel merge
path would have been a second place for those guarantees to drift, and the drift would be invisible until someone
lost an update.

So `mergedFrom` is a parameter on the existing path, in all three layers — one nullable argument on the service, one
query parameter on the route, one field in `CommitOptions` — and the only thing that branches is which engine verb
appends. The integration test asserts the consequence directly: a merge commit on a stale base is refused like any
other commit.

### What the fork point had to be computed from

A merge that started from the project root would re-apply the other branch's entire history over the target and turn
every long-settled edit into a fresh conflict. So the fork point is computed, not assumed — `mergeBase` intersects
the two branches' first-parent chains, which works because the server's `history` walks a branch head back through
the fork into its parent branch, so two branches share a prefix. It is walked from *their* newest backwards, which
guarantees the result lies on their chain — the precondition `getChanges(base, theirHead)` needs, since that walks
back from the head through `previous`.

### Two fakes, again — and this time one of them had never been exercised at all

The pattern from the attachments round repeated, with a new variant.

`FakeBundle.mergeJson` returns `"{}"`. It is a stub, and until `mergeFrom` nothing called it: every other verb reaches
the algebra through a *session*, not through the standalone merge. So the client's first branch test failed with
`ABORTED` — not because the merge logic was wrong, but because the shared fake had a hole nobody had stepped in.
`FakeBundle` also models a reconcile by adopting the incoming span as the rebased local pending, which makes a
workspace that merely caught up look dirty; `mergeFrom` refuses to run on a dirty workspace, so without correcting
that the guard would have fired on every merge and the tests would have passed for the wrong reason.

The testkit's `MemoryVellumServer` had the deeper gap: **a single linear version list, with `branch` accepted and
ignored on every method.** An app developer testing a branch flow through it would have watched two branches quietly
share one history. It now stores a version graph with `previous` and `mergedFrom` and a head per branch — and the
moment it stopped ignoring the parameter, four of its own tests failed, because they were passing `"main"`. The fake
started catching the exact bug the section above describes.

**Still absent:** nothing in the browser tier switches a workspace between branches. That is deliberate — a
`WorkspaceHost` is open on one branch for its lifetime, and repointing it would strand a pending log recorded against
the other one — but it means an app that wants two branches open must open two workspaces, and no helper does that
for it yet.

## The diagnosis: a module export opened as a side effect of a cacheable task

The j2cl build failure was owed here through four sightings and **four** wrong diagnoses — the fourth being the one
this section used to contain. It is now understood, and it was never a flaky compiler.

### The cause

j2cl transpiles **inside the Maven JVM**, and its javac frontend reads `jdk.compiler` internals. Nothing on the
command line grants that access; there was no `.mvn/jvm.config` and no `--add-exports` anywhere in the build.
Instead, j2cl-tasks ships `ModuleAccess.ensureJdkCompilerAccess()`, which opens ten `com.sun.tools.javac.*`
packages at runtime through `Unsafe`. It works, and it is guarded by an `initialized` flag so it runs once.

Its **only caller is `GwtIncompatiblePreprocessor`**, and the only user of that is `StripSourcesTask` — the
`stripped_sources` cache entry. So the exports are opened as a *side effect* of one particular task running.

That is the bug. The tasks are independently cached. Serve `stripped_sources` from the disk cache while
`transpiled_js` still has to run, and nothing in that JVM ever opens the module:

```
java.lang.IllegalAccessError: class com.google.j2cl.transpiler.frontend.javac.JavacParser
cannot access class com.sun.tools.javac.util.Context (in module jdk.compiler)
because module jdk.compiler does not export com.sun.tools.javac.util to unnamed module
```

The failure therefore tracks **cache state**, not the sources — which is exactly why it read as intermittent from
the outside while being perfectly deterministic from the inside.

### The fix

`.mvn/jvm.config` grants the ten exports up front, so access no longer depends on which tasks happen to run. The
list is `ModuleAccess`'s own `JDK_COMPILER_PACKAGES`, read out of the shipped class rather than guessed.

Verified by a clean cold build: `mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore clean package` from an
empty cache, `BUILD SUCCESS`, bundle emitted, and all three soak tiers subsequently green against it.

That file needs a guard of its own, because the obvious way to record any of the above — a comment at the top —
**breaks every `mvn` command in the repository.** The launcher concatenates `jvm.config` and passes every token
to the JVM; this Maven does not strip `#` lines, so even `mvn -v` dies with `Could not find or load main class #`.
Found by doing it. The prose lives in `JvmConfigTest`, the file stays flags-only, and that test also pins the ten
packages and their `ALL-UNNAMED` target.

### What the marker sweep is actually for

The `initialize`-phase sweep of `failure` markers stays, but it is **containment, not the cause**, and the previous
version of this section had that backwards. A `failure` entry is permanent: the plugin keys each task by a hash of
its inputs, writes `success` or `failure` beside the results, and on `failure` refuses with
`Build failed, check log for failures` forever. The marker is **zero bytes** and `results` is **empty**, which is
why no diagnostic was ever found, including under `-X`.

So any interrupted build — an OOM, a kill, a cancelled CI job — leaves a working copy that cannot build again until
someone deletes a file they have no way to know exists. Sweeping makes failure retryable. That is worth keeping on
its own terms, and it is all the sweep was ever doing.

### The correction, stated plainly

The previous diagnosis — two cache keys for byte-identical inputs, one recorded `success` and one `failure`, builds
coin-flipping between them — is **wrong**, and it was shipped in a commit message, a pom comment, and this ledger.

It was falsified by the experiment that should have been run before claiming a fix: sweep the marker, rebuild,
observe. If the coin-flip story were right the rebuild would land on the good key and pass. It failed again, with
the same `IllegalAccessError`, and simply re-hashed to a fresh entry. The two keys were real but incidental; the
`fail / pass / fail` sequence tracked which tasks were cache-served in each run.

| Earlier claim | What it actually was |
| --- | --- |
| "Transient — a rerun clears it" | A rerun that also had to rebuild `stripped_sources` opened the module |
| "Fail / pass / fail = coin flips between two keys" | Which tasks were cache-served that run |
| "No diagnostic even under `-X`" | True, and still true — but the stack trace is in the build's own stdout, and always was |
| The reverted `maven-clean-plugin` A/B | Clean forces `stripped_sources` to rebuild, which opens the module. It worked, for a reason nobody had |
| "Resource pressure during the forked transpile" | Disk 23 GB free, 14.6 GB RAM free at a reproduced failure |

### The method note

Four diagnoses failed, and they failed in two distinct ways worth separating.

The first three tried to explain *timing* — a phase, an ordering, a resource — for a failure whose cause was
**state**. The fourth made the opposite error: it found a real piece of state, built a mechanism out of it, and
never ran the one-command experiment that would have killed it.

The rule the first three produced was "when a tool says to check something, check that thing before theorising."
That rule was followed — the per-task cache log *was* read — and it still produced a wrong answer, because the
thing checked was empty and its emptiness got promoted into a theory. The better rule is narrower and harder:

**A diagnosis is not finished until you have run the experiment that would falsify it.** Sweeping the marker and
rebuilding takes one command and thirty seconds. It was available at every one of the four sightings. Each time,
the explanation was published instead.

The plain error underneath all four: **the actual stack trace was in the build's own output the whole time.** Not
in the cache, not under `-X`, not anywhere that needed finding — printed to stdout by the failing run. Four rounds
of theorising were spent on a log nobody had scrolled up to read.

One more thing this cost: the sighting count in this ledger was wrong at the time of the third fix. The entry said
three; a fourth had happened during the branch/merge round and was reported in conversation but never written down.
A ledger that tracks a defect by sighting count needs the count updated at each sighting, not at each fix.

## The fakes were more capable than the real endpoint

Asked to extend Tier WB with a branch scenario, the scenario found three defects before it found the one it was
written for. All three had the same shape.

**What the check was for.** A workspace is a *(project, branch)* pair, so two branches of one project need their own
IndexedDB snapshot slot, OPFS pending log, and Web Lock. `branchSlot` and `BranchWorkspaces` existed for exactly this
and were unit-tested. But the tests supplied a hand-written opener that passed `slot`, and the production worker entry
never did — it keyed all three names by `config.projectId`. So the shipped guarantee did not hold in a browser, and
the unit test's own fault-injection case (`honourSlot: false`) *was* production.

**What it hit first.** The scenario could not get as far as the storage question, because branching did not work at
all from a browser:

| Defect | Why nothing caught it |
| --- | --- |
| `RepositoryEndpoint` had no `history` method | The `SyncEndpoint` seam declares it optional; every fake implements it |
| `requireBranching` demanded `createBranch` **and** `branches` **and** `history` for *every* verb | Same: on a fake that has all three, an over-broad guard is invisible |
| The worker keyed slot, log, and lock by project id | Every harness opens one branch |

The middle one is the sharpest. `createBranch` does not read a history; `mergeFrom` does. Demanding all three meant a
server whose branch routes were perfectly good refused to create a branch because it could not serve something the
operation never calls. Combined with the first, *no* browser branch verb worked against a real server — a surface that
had been shipped, documented, and covered by passing tests.

**The rule.** A test double that implements more of an interface than the real implementation does not test the seam;
it hides it. Optional members are where this concentrates, because a fake has no reason not to implement them and the
production client has every reason to defer. The check is cheap and worth making a habit: for each optional member of
a seam, ask which shipped implementation actually provides it — and if the honest answer is "the fakes", that is the
finding, not a detail.

Two earlier entries here reached the same conclusion from other directions. *The testing kit: the fake you do not
write* is about a hand-written fake being a second implementation to keep in step rather than a proof. *Attachments:
the test double was the thing that would have lied* is the mirror image of this one — there the double was too
**weak**, and would have lied by omission; here it was too **strong**, and hid a missing method. The common failure is
that the double and the subject were authored together, so they agree with each other rather than with reality.

**Verification.** Nine assertions added to Tier WB; fault-injecting the slot fix fails six of them. Two that keep
passing are honest passes — one is server-side, one pins `branchSlot`'s pure contract — and the runner says so at the
assertion, because an assertion that reads stronger than it is becomes tomorrow's false confidence. Two unit tests
were added for the upstream fixes, each fault-injected, so the fast suite guards what the gated tier found.

## The guard that did not catch the bug it was written for

Asked to build a client↔server route-parity guard — the axis `OpenApiCoverageTest` leaves open, since it compares
the server to its *contract* and never to its *clients* — the obvious validation was to delete `RepositoryEndpoint.history`
again and check the new guard went red.

It stayed green.

**Why, and it is a finding.** The browser package has **two HTTP surfaces**. `RepositoryEndpoint` serves the
offline-sync loop; `gateways.ts` serves project administration and the history view. They overlap, and
`gateways.ts` was already calling `GET /projects/{id}/history` for its version list. At package granularity the
route was never missing — it was missing from the one surface that needed it while a sibling module had it, with
neither authoritative over the other. Route coverage is simply the wrong granularity for that class of defect.

The right granularity is the **seam**: compare an interface to the implementation that is supposed to satisfy it.
`SyncEndpoint` declared `history?()`, every test fake implemented it, and the shipped `RepositoryEndpoint` did
not. Deleting the method now fails that check immediately and by name. Optional members are the concentrator
here: they exist so a *reduced* implementation — read-only transport, test double, older server — may leave them
out, and the production implementation is the one thing that must be complete. Inverting that is the whole bug.

**What each check can and cannot see**, since the pair is only useful if the boundary is stated:

| Check | Catches | Blind to |
| --- | --- | --- |
| Route parity | No client names this route at all | A route named by one module and needed by another |
| Seam completeness | The shipped implementation is behind its own interface | A member present but wired wrongly |
| Conformance TCK | Behavioural disagreement between real and fake | State the interface does not describe |
| Tier WB/WC | Storage identity, locks, cross-tab state | Anything single-actor |

**The method note.** The guard was nearly shipped on the strength of "it finds five real gaps", which it does —
`tags` write, both streaming checkouts, the metamodel catalog and its content. Finding real defects is not
evidence that a check catches the defect it was justified by, and those are easy to conflate when the new check
is green and the bug is fixed. Running the original defect back through a new guard costs one edit and is the
only thing that distinguishes the two. Here it turned a claim I had already made in conversation — that a route
check would have caught `history` — into a correction, plus a second finding about the package's shape that
nothing else had surfaced.

## The assertion whose expected and actual printed the same

A reactor run failed once in `BufferedIncrementalProjectionConformanceTest`, at the first of forty spans, with
expected and actual rendering **character-for-character identical**. It passed on re-run and 3/3 in isolation.

That identity is the whole diagnosis, and it is worth naming as a signal: **an assertion whose two sides print
the same has compared a value that changed between the comparison and the message.** Nothing about equality is
wrong; the object is live. It converts "flaky test" into "something is still writing to this", which is a much
smaller thing to look for.

**What it was.** `BufferedIncrementalProjection` runs an applier thread, and `awaitSettled` is the hook the
conformance contract uses to wait for asynchronous publication before it reads. Its idle test was
`queue.isEmpty() && !folding`, and the applier's loop is:

```java
next = queue.poll(50, MILLISECONDS);   // the span leaves the queue here
...
folding = true;                        // and the flag is set here
```

Between those two statements the queue is empty and nothing is folding, while a span sits dequeued and
unapplied. A check landing there returned `true` having waited for nothing, and the caller read a projection
missing the span it had just supplied. The window is two instructions in another thread, which is why it
surfaced roughly once per full reactor run and never in isolation.

The counter now runs from before a span enters the queue until after both folds return, which no window can
straddle. `Stats.pending()` was fixed by the same change: it reported `queue.size()`, while its javadoc promises
"spans queued and not yet applied to both buffers" — the in-flight span was missing from the number the class
tells operators to alarm on.

**Not the accessor.** The contract reads through the bare `projection()`, which the class documents as "safe only
inside `read()`", and that was the first suspicion. It was wrong: `read()` protects against a *torn* buffer
mid-fold, not against one that has not been folded yet. Had the contract used it, the assertion would have failed
identically. The settle-then-read design is sound; only `awaitSettled` failed to honour it.

**Verification.** The window holds no user code, so the regression test is a loop rather than a scripted
interleaving: 20 000 rounds of advance → `awaitSettled` → read. It fails at round 48 against the old condition
and passes against the new one, and the conformance test that surfaced it now passes 5/5 plus both modules.

**The method note.** This was found only because a full-reactor run was watched rather than re-run. A single
intermittent failure in a suite of 2 497 is the easiest thing in this repository to dismiss, and dismissing it
would have left a public method whose javadoc — "waits, bounded, until every queued span has been folded into
both buffers" — was false under load.

## The third staleness dimension, and a guard that broke on its own first real run

Three builds in this repository consume a **prebuilt** artifact rather than sources, and each is a place where a
green result can describe code that is not in the tree:

| Build | Consumes | Guarded by |
| --- | --- | --- |
| Browser harnesses | `repository-dist/target/vellum-server`, the transpiled engine bundle | `e2e/harness.mjs` freshness check |
| Tycho / RCP | the `com.humanfactor.emf.repository-*` jars in `~/.m2` | a `validate`-phase check in `repository-rcp/pom.xml` |
| Everything else | nothing — built from source | n/a |

The middle row was open until now, and it was found by using it: the documented invocation is
`-pl repository-rcp -amd`, which is this tree and its *dependents*, so its **dependencies** resolve from the local
repository. A `repository-clientkit` fix was two days newer than the installed jar, and the RCP UI tests — which
`Require-Bundle` it — would have run against the old one. The browser guard could not see this: it compares two
browser artifacts to their sources, not the local repository to the reactor.

**This dimension is the worst of the three to leave unguarded.** A stale browser artifact eventually surfaces as a
missing route, which is confusing but visible. A stale jar just passes.

### The guard broke, and the way it broke is the point

Written as an antrun step on the aggregator and validated with `mvn -Ptycho -pl repository-rcp validate`, it
passed clean and failed correctly on an injected skew. Run for real with `-amd`, it failed immediately — on
`com.vellum.workbench.target`, complaining that `repository-core/src/main` was missing.

Maven inherits `<build><plugins>` into every child, and in a child `${project.basedir}/../repository-core`
resolves inside `repository-rcp/`. `<inherited>false</inherited>` fixes it; the check needs to run once, first.

What matters is *which* assertion caught it. The guard has two per module: the jar must be newer than the
sources, and **the source tree must exist** — because `<uptodate>` over a set that matches nothing returns true,
and a check comparing against nothing passes vacuously. That second assertion exists purely to stop the guard
lying, and the first thing it caught was the guard itself. A cheaper version without it would have reported
BUILD SUCCESS from five checks that each compared a jar against an empty file set.

**The rule:** validate a build-level guard through the invocation people actually run, not the narrowest one that
exercises the logic. Aggregator-only `validate` could not observe plugin inheritance, which is a property of the
full reactor and nothing else. And give every derived check an anti-vacuity assertion — the guards in this
repository have now been saved by one twice, here and in `OpenApiCoverageTest`.

## The verification tiers, re-measured — and what actually caught things this time

The baseline above was taken at the end of the starter-template session. This is the same measurement after the
branch/merge, attachments, parity-guard, tags and concurrency work, so the two can be diffed. Every row was run
green at the end, on a clean tree.

| Tier | Command | Result | vs baseline |
| --- | --- | --- | --- |
| Maven reactor | `mvn -B test` | 2,498 tests · 0 failures · 0 errors · 30 skipped, over 561 test classes | +16 tests, +3 classes |
| Web packages | `npm test` in each | 541 across 9: client 365 · testkit 44 · react 14 · svelte 16 · vue 16 · create-app 24 · example-spa 24 · -svelte 19 · -vue 19 | +76 — client +64, testkit +12 |
| Starter template | `npm run verify` | 12/12 | unchanged |
| Merge parity | five `parity/run-parity*.mjs` | all five green | unchanged |
| Real browser | WA · WB · WC | 19/19 · **25/25** · 4/4 | WB +9, the branch scenario |
| Other live browser | live loop · tags · adapters · adapters:online · 5 SPA exercises | 19 · **7** · 10 · 6 · 2/4/5/5/4 | `tags` is new |
| Soaks | WA `--soak` · WB · WC | 59/59 · **28/28** · 4/4 | WB +9 |
| Tycho / RCP | `xvfb-run mvn -Ptycho … clean verify` | 76 tests · 0 failures over 39 classes; both products materialize | unchanged |

### What found something, and it was not the tiers

The baseline entry concluded that **the tier that finds something is the one whose subject you just touched**.
That held again, but the sharper result this time is that most of the session's real defects were found by things
that are not test tiers at all:

| Found by | What it found |
| --- | --- |
| Writing a new scenario (WB branch) | Three defects at once: the worker keyed slot/log/lock by project id, `RepositoryEndpoint` had no `history`, and the capability guard demanded `history` for every branching verb |
| A cold build, run once, read once | The j2cl `IllegalAccessError` — the stack trace was in stdout at every one of four sightings |
| **One** failure in a 2,498-test reactor run | The `awaitSettled` race. Re-running would have hidden it; the identical expected/actual printout was the whole diagnosis |
| The freshness guards themselves | Twice each. Stale dist + bundle before a browser run; stale `repository-core` in `~/.m2` before a Tycho build — both from a routine `package`-not-`install` gap |
| A parity sweep of client vs server routes | Five unwired browser routes, of which `tags` was half-wired: readable, not writable |

Only the last row is a check that ran on a schedule. The others came from *using* the system, *reading* output,
or *building something new next to* the defect. The tiers' job in this session was regression: they held, which is
what holding is for, and none of them found a new defect on its own.

### The guards found more than the suites did

Three staleness guards now exist, and two of them caught real skew within hours of being written — both times a
`package` where an `install` was needed, which is not an exotic mistake. A tier that runs against a stale artifact
does not fail; it passes and describes the wrong code. On this evidence the highest-yield thing to add to a
verification setup is not another test tier but a check that the tiers are testing what you think they are.

### One correction to the record

An earlier summary in this session reported the WA fast path as `59/59`. It is **19/19**; 59/59 is the `--soak`
figure, carried across from the wrong run. The runs were green either way.

Then the table above was written with two more: the web total as 517 rather than 541, and Tycho as 74 tests
rather than 76 — the latter from summing a `tail -4` that mixed surefire's per-*class* lines with its per-*module*
totals. Both were caught by re-deriving each cell from the logs instead of from the notes, which took one command.
Three arithmetic errors in one session's tallies, in a section whose whole claim is that a tally is only good for
being diffed against a later one. **A number nobody re-derives is not a measurement.** The tiers were green
throughout; it is the reporting that needed the check.

## The conformance TCK, extended to the seam that actually drifted

The Java kit has had a conformance TCK since ADR 0004: one abstract contract, bound twice — in-memory in
`repository-clientkit-testkit`, over HTTP in `repository-integration-tests` against a live server. The browser
had the same machinery (`WORKSPACE_CONTRACT`, plain checks plus a vitest adapter, deliberately runner-agnostic)
but pointed one layer too high. It pinned the **workspace facade**; the layer that drifted was the **sync
endpoint** beneath it, where `RepositoryEndpoint` lacked a `history` every fake implemented.

`ENDPOINT_CONTRACT` now covers that seam, bound twice the same way:

| Binding | Runner | Where |
| --- | --- | --- |
| `MemoryVellumServer` | vitest | `vellum-testkit-web/test/conformance.test.ts` |
| `RepositoryEndpoint` over `fetch` | plain Node + Chromium | `e2e/run-endpoint-contract.mjs`, against a live server |

One list, two runners. That split is why the checks are plain async functions rather than `it()` cases — the
existing `contract-checks.ts` already made that choice, for exactly this reason, and it paid off here without
modification.

Ten checks: a blunt capability check first (which verbs exist at all, since the motivating defect was a missing
method rather than a wrong answer), then share/headOf agreement, checkout at head, commit advancing the head,
a stale commit being refused, `getChanges` spanning a commit, `checkoutVersion` reaching a superseded version,
`branches` reporting heads, `createBranch` forking without moving its source, and `history` being a rooted
first-parent chain. Deleting `RepositoryEndpoint.history` again fails two of them — by name in the capability
check, and behaviourally in the history check.

### The contract's first run found a disagreement, and it was the contract that was wrong

25 of 26 fake-binding checks passed immediately; `getChanges` returned an empty span. The cause was mine: the
checks passed a bare operation array where a change package is `{ operations, logMessage }`, so
`MemoryVellumServer` read `changePackage.operations` as `undefined` and committed **nothing**. The commit
*succeeded*. Only the span check two steps later noticed.

Worth recording for the shape rather than the slip: a commit verb that accepts the wrong argument shape by
committing an empty change package is a silent no-op with a receipt, on both implementations. Nothing in this
contract asserts that a commit's operations survive the round trip except `getChanges`, which is now the only
thing standing between a caller and a version graph full of empty commits. The authority for the shape is
`WorkspaceHost.commit`, which parses `session.changePackageJson(...)` into `ChangePackageBody` — checked there
rather than copied from the fake, because the fake being self-consistent is not evidence.


## Building the contract out: the fake was the one implementing less

The endpoint TCK's first ten checks covered the verbs `SyncEndpoint` declares. But `SyncEndpoint` is the slice
`WorkspaceHost` drives, not the seam the browser client presents to a server, and three verbs sat outside it with
exactly one implementation each: the NDJSON `commitStream`, `acquireLock`, and `releaseLock`. `RepositoryEndpoint`
ships all three. `MemoryVellumServer` had none of them.

That is the same shape as the `history` defect, mirrored. The recorded lesson from attachments and from the branch
work was that **a double implementing more of an interface than the real thing hides the seam**. This is the other
direction, and it is not benign either: a double implementing *less* leaves whole verbs with only one implementation,
and a verb with one implementation has nothing to disagree with. Widening the fake to meet the client — rather than
narrowing the contract to what the fake already had — is what makes those checks mean anything.

So the fake gained `commitStream` (delegating to `commit`, which *is* the claim: the encoding is all that differs),
per-project `sync` leases with the server's own owner semantics, and a lock-blocked commit. The guards inside its
commit now run in `RepositoryService.commit`'s order — token, then lock, then base — because that order is the
behaviour, not an implementation detail; see below.

The contract went from 10 checks to 24, in five groups: the graph, exactly-once, the streaming encoding, branches
and merges, and the `sync` lock.

### Contention needs someone else, so the subject grew a second client

A lock is exclusive **to an owner**, and the server takes the owner from the authenticated session. One session can
therefore never observe a refusal: it re-acquires its own lease and everything looks fine. `EndpointSubject` now
carries a `contender` — a second client of the same server under a different identity — and it is **required**, not
optional, because a binding that could skip it would report green for the half of the seam that only exists under
contention. The live binding logs in a second user and grants it `WRITER` on every project the contract shares; the
fake hands out `server.asClient("someone-else")`.

The `admit` hook that does the granting *is* optional, and the distinction is worth keeping straight: `admit` is
binding-local setup (the in-memory server has no access control to arrange), where `contender` is a capability the
checks are written in terms of. Optional setup is fine. An optional capability is where drift lives.

### The ordering of a commit's three guards is the behaviour

The check worth the most here is "an idempotency key still replays after the head has moved past its base". A retry
after a lost acknowledgement necessarily arrives with a base the server has already moved past — *its own commit*
moved it — so an implementation that checks the base before the token rejects precisely the commit that already
succeeded, tells the client "stale", and invites it to reconcile and re-apply work the server is holding. For a
non-idempotent operation nothing downstream can undo that.

Injecting the reversal into the fake fails three checks by name and nothing else. That is the whole argument for
writing the ordering down as a check rather than as a comment.

### Twenty-four green on the first live run, which is when a contract is worth least

The live binding passed all 24 immediately. Taken alone that is not evidence, so every new behaviour was broken and
watched:

| Injected fault | Failed, by name |
| --- | --- |
| commit ignores another client's lock (fake) | the lock-blocked commit check, alone |
| base checked before the idempotency token (fake) | all three exactly-once checks, alone |
| the lock refuses its own holder too (fake) | the renewal check, alone — exclusivity still passed |
| `commitStream` drops its operations (fake) | the streamed-commit check, alone |
| `getChanges` returns the whole project (fake) | the fork-point span check, alone — the plain span check still passed |
| a merge drags the merged-from branch along (fake) | the merge-lands check, alone |
| buffered commit drops `X-Idempotency-Key` (**live**) | all three exactly-once checks |
| the endpoint stops offering `commitStream` (**live**) | the capability check *by name*, plus all three streaming checks |

The last one paid for a decision made earlier in the same sitting. With the verb missing, the streamed stale-base
check threw a `TypeError` from the absent method — and `assertThrows` alone would have swallowed that as the refusal
it was looking for. Asserting the error's **kind** is what turned a false pass into a named failure. A check that
only asserts *something* threw will eventually accept the wrong thing.

### A limit recorded rather than papered over

The merge checks prove a merge commit lands on its target and does not move the branch it merged from. They do not
prove the second parent was recorded, and cannot: `RepositoryEndpoint.history` deliberately lifts only `id` and
`previous` — the whole of `VersionLink`, and all a fork-point computation reads — so `mergedFrom` is not observable
through this seam at all. An implementation that accepted the parameter and dropped it would pass. Widening
`history` to expose a field only this check wants would make every caller carry it; the Java side pins it instead.
Written down in the check itself, so the next reader knows the gap is chosen rather than missed.

### The tier's own anti-vacuity

The runner builds `vellum-testkit-web` before it starts. The contract is the one artifact this tier consumes that
the harness does not build, so a stale `dist` would run an old list of checks and report a green describing nothing
in the working tree — the third instance this session of the same failure mode, at the one place the freshness
guards do not reach. And the page reports how many checks the contract *holds* alongside how many ran, so a
shortened list is a failure rather than a shorter green run: a tier that only says "n/n pass" cannot tell you that n
went down.

### The self-test the build-out was missing

The contract above was built by injecting eight faults by hand, reading which check failed, and reverting. That
established the checks bite. It also left **nothing in the tree that would say so again** — the injections were
transient, and the only bindings remaining were the two real ones, both green. A green contract with no self-test
cannot distinguish "every implementation is correct" from "every assertion has been weakened", and the second is
what an edit made in good faith silently produces.

`WORKSPACE_CONTRACT` had had that self-test since it was written (`drift.test.ts`, four near-miss engine faults,
each asserting which check fails and what it says). `ENDPOINT_CONTRACT` now has the same thing one layer down, in
`endpoint-drift.test.ts`: eight servers, each correct about everything except one guard, and each usually a guard
that is *present but reachable around* rather than absent. A missing verb; a refusal that is right except for its
type; the base checked before the idempotency token; a streamed commit that mints a version for operations it
dropped; a span keyed on the project rather than on its two arguments; a merge exempt from the base check; a lock
that refuses the client already holding it; and a commit that retries around the lock it just correctly refused.

Every fault is a subclass of `MemoryVellumServer` written through its public surface. That constraint was worth
keeping: the first two designs needed `private locks` widened to `protected`, which is a production-side change made
solely to let a test reach inside. The version that survived expresses the lock evasion as a *retry* — catch the
refusal, notice the base was current, and go around via `commitAs`, which appends with no guard. That is both
achievable from outside and a more realistic bug than reaching into the lease map would have been.

### Two faults failed the contract without any assertion running

Predicting the failure messages got two of eight wrong, and the way they were wrong is the useful part. The
base-before-token server and the lock that refuses its holder both make the check fail by **propagating a rejection**
rather than by tripping an assertion, so the message is the server's, not the contract's. The retry never returns
for the check to inspect it.

That is the finding rather than a nuisance. A base-first server does not answer the retry wrongly — it *refuses*
it, and a client that trusts the refusal reconciles and re-applies a commit the server is already holding. The
assertions were rewritten to pin the error's `name` and the fixture's own message, which says what actually
happened instead of what was expected to.

The self-test carries its own anti-vacuity, since a drift test is exactly the kind of thing that can rot into
tautology: iterating an empty or quietly shortened contract would pass, so the both-directions loop asserts a floor
on the contract's length; and a *renamed* check is already caught, because the fault helper throws when it cannot
find the name it was given rather than silently testing nothing.

## The error taxonomy: five checks, and two statuses I guessed wrong

The contract asserted two error kinds — `ConflictError` and `LockUnavailableError`. The client declares nine, mapped
from HTTP status by `VellumTransport.toError`. An error class nobody exercises is one nobody has checked *either*
implementation raises, which is the same standing this contract was written to remove from `history`.

Before writing a check, a throwaway probe asked a live server what it actually returns for sixteen wrong inputs. Two
predictions were wrong, and both would have shipped as confidently-worded checks:

| Case | Predicted | Actual |
| --- | --- | --- |
| unknown project | 404 `NotFoundError` | **403 `ForbiddenError`** — the route is ACL-guarded, and answering 404 would tell an unauthorized caller that a project exists |
| unknown branch, unknown version, unreachable span | 404 `NotFoundError` | **400**, which `toError` has no case for, so it falls through to a plain `VellumError` |

The second is worth stating plainly: on the sync routes, `NotFoundError` is **unreachable**. Application code
writing `catch (e) { if (e instanceof NotFoundError) … }` for "no such branch" never matches. That is a live
finding, not a test detail, and it is now pinned as behaviour rather than left as an assumption in whichever
direction the next reader guesses.

The probe also caught a fault in itself. Four of its "invalid change package" cases came back `400 expected JSON
object, got null` — which looks like server-side validation and was actually the probe sending a hand-written
operation array with no `logMessage`. Nothing about 422 could be concluded from it, so 422 is *not* claimed anywhere;
it is listed as out of scope with the rest. **A probe that is wrong about its own input reads exactly like a finding.**

### What the five checks pin

A taken project id and a taken branch name are **409**; an unresolvable branch, version or span is **400**. Both are
refusals, and a contract asserting only that something threw would not distinguish them — but they mean opposite
things to a caller. 409 is "the world moved, reconcile and retry", which is what `commitWithRebase` acts on; 400 is
"this request can never succeed", and retrying it is a loop. So `assertRefusal` pins kind *and* status.

The one that would matter most in production is the span. `getChanges` legitimately answers `[]` for a span of no
commits, so an implementation that also answered `[]` for a `from` that is not an ancestor of `to` would be
indistinguishable from "nothing changed" — and a merge reading it concludes the two branches agree and commits the
agreement. The check asserts both halves for that reason: the empty case is empty, *and* the unreachable case
throws. Neither alone rules it out.

### The fake was throwing bare Errors, and that is a divergence of the kind this contract exists to find

Aligning `MemoryVellumServer` to the mapped classes was not tidying. Until now the double threw `new Error(...)`
where the real transport raises a typed `VellumError`, so any application branching on error type behaved
differently against the testkit than in production — the fake-versus-real gap that produced the original defect,
in the one place a test author is least likely to look, because both "throw" and both messages read the same.

One difference is kept deliberately: an unknown project stays a bare `Error` in the fake. The live 403 is an
*authorization* outcome, and a double with no access control asserting one would be cargo-culting a status it cannot
model. The case is excluded from the contract and the reason recorded in both files, rather than papered over with a
disjunction that would accept either answer.

## The gateway contract: the double was the thing that was wrong

`ClientRouteParityTest` established that the browser package has **two** HTTP surfaces — `RepositoryEndpoint` for the
offline-sync loop, `gateways.ts` for project administration — and that neither is authoritative over the other. The
endpoint half now has a contract bound twice. The administration half had `gateways.test.ts`: the real
`RepositoryGateway` / `AclGateway` / `HistoryGateway` driven against `mockFetch`, which answers with canned replies.

A canned reply agrees with whoever wrote it. That is the whole failure mode, and the shared in-memory double showed
it plainly. `vellumServerFetch` answered `branches` with a hardcoded `["trunk"]` for every project, `contentType` and
`metamodel` with `null` whatever `share` had recorded, ignored the branch a head lookup named, and had no route at
all for ACL, tags or delete. Each one is a way for an app's own tests to pass against a server that never existed.

### The axis is different, and saying so is half the design

`ENDPOINT_CONTRACT` binds **two implementations** of one seam. There is only one browser implementation of the
gateways, so `GATEWAY_CONTRACT` binds **one client to two servers**: the in-memory double, and a live server. What
the pair pins is therefore the *double*, against the thing it doubles. Written down in the contract's own header,
because a reader who assumed the other arrangement would draw the wrong conclusion from a green run.

Making that work meant teaching `MemoryVellumServer` what the gateways read — share metadata, role grants with the
last-admin invariant, tags, delete-with-confirmation, and history rows — and replacing the canned routes with reads
of that state. The double is now something an app author can test against and be right.

### Two checks that could not fail, found by trying to break them

The first draft asserted `branches` returns `["trunk"]` and `headOf` returns the head. Both pass perfectly against a
gateway that answers from a literal and one that ignores the branch it was given — which is to say, against the two
faults that were actually there. A project with one branch cannot distinguish "reads the project" from "says trunk".

So the subject gained a `branch()` hook, and both checks now fork a second branch and park it: `branches` must list
both, and `headOf` must report the fork's version while the default branch has moved on. The drift self-test injects
those exact historical faults and both are caught. **A check written against a fixture with one of everything cannot
tell reading from guessing.**

### The doc comment was wrong, in the direction that matters

`HistoryGateway.history` described its result as "newest-first as the server orders them". The server returns
**oldest**-first — verified against a running one, and consistent with `RepositoryEndpoint.history`, which the
endpoint contract already pins that way. Nothing acted on the wrong comment (the example SPA renders the whole list
and takes "latest" from the version-event stream), but a caller reading `[0]` as the current version would have
rendered the project's first commit as its present state. Comment fixed; the order is now a check.

### Two more checks that were wrong, this time about the client rather than the server

The first live run failed twice, and both were mine:

- **Grants compared as JSON text.** The live server returns its grants sorted, the double returns them in insertion
  order, and they are the same map. `assertEqual` stringifies, so it pinned an ordering neither side promises.
  Replaced with a key-order-insensitive comparison.
- **A check that revoked the caller's own ADMIN grant**, then tried to read the ACL to confirm it — which is 403,
  because reading grants requires ADMIN. The invariant worth testing is "an admin who is not the last may be
  removed", and that is reachable by revoking the *second* admin instead. The original phrasing asked the caller to
  give up the access its own assertion needed.

Both are the same species as the probe that misreported 422 earlier in this session: **a check can fail because it
asked the wrong question, and that reads exactly like a finding until you look.**

### The faults in this drift test were not invented

`gateway-drift.test.ts` runs eight faults, and six are things the double actually did before this work: branches from
a literal, a head lookup ignoring its branch, metadata always null, history reversed, tags absent from their row, a
delete that accepts any confirmation. The seventh — an ACL that reports a revoke it did not perform — is injected as
a *route* rather than as server state, because the server's own mutators enforce the invariant and reaching around
them from outside would take more contrivance than the fault is worth; from the client's side a server with no guard
and one that lies about the outcome are indistinguishable anyway.

## Closing the parameter surface, and the check that had to prove it crossed the wire

Two behaviours remained unexercised after the verb surface was complete, and both are *arguments* rather than verbs:
`commit`'s auto-routing above `DEFAULT_STREAM_THRESHOLD`, and `createBranch` with no fork point.

Two others were considered and left out for a structural reason worth stating: `createBranch` refusing an unusable
name locally, and `branches()` falling back to a bare name list from a server predating `heads`. This contract binds
two *different classes*, so anything `RepositoryEndpoint` does before or after the wire is not shared with the
in-memory server and cannot be a shared check. Both are unit-tested in `vellum-client-web`; the exclusion is now
recorded next to the error-taxonomy exclusions rather than left as a silent gap.

### The check that cannot see what it is testing

`commit` picks the NDJSON path at 1,024 operations, and the receipt is identical either way — so the contract cannot
assert *which* encoding a call used, and should not try. What it asserts instead is what a caller actually depends
on: a package of any size commits, and every operation arrives. The check sends a real 1,040-operation chain
(sequential retitles, so each operation's `oldValue` is what its predecessor wrote and the package is valid against
its base) and counts the span back.

That leaves an obvious hole in the reasoning: the check would pass just as well if auto-routing never fired and the
whole thing went buffered. So the claim was tested rather than asserted — truncating the client's NDJSON body by one
line makes it fail with `expected 1040, got 1039`. The large commit does take the streaming path, and this is the
only check in the suite that reaches a size where that path is chosen. **A comment claiming coverage is a hypothesis
until the experiment that would falsify it has been run** — the same rule the ledger already applies to diagnoses,
applied here to a claim about a test's own reach.

### The tiers, re-measured

Every row run green on a clean tree at the end of this session.

| Tier | Command | Result |
| --- | --- | --- |
| Maven reactor | `mvn -B test` | 2,498 tests · 0 failures · 30 skipped, over 561 classes in 18 modules |
| Web packages | `npm test` in each | 613 across 9: client 365 · testkit **116** · react 14 · svelte 16 · vue 16 · create-app 24 · example-spa 24 · -svelte 19 · -vue 19 |
| Typechecks | `tsc --noEmit` ×5 | clean |
| Starter template | `npm run verify` | 12/12 |
| Merge parity | five `parity/run-parity*.mjs` | 19/19 fixtures each |
| Real browser | WA · WB · WC | 19/19 · 25/25 · 4/4 |
| Client-over-HTTP | endpoint · gateway · tags | **31/31** · **18/18** · 7/7 |
| Other live browser | live loop · adapters · adapters:online · 5 SPA exercises | 19 · 10 · 6 · 2/4/5/5/4 |
| Soaks | WA · WB · WC | 59/59 · 28/28 · 4/4 |
| Tycho / RCP | `xvfb-run mvn -Ptycho -pl repository-rcp -amd clean verify` | 76 tests · 0 failures over 39 classes; both products materialize |

The testkit is the only figure that moved this session, and all of the growth
is contract machinery (44 at the last measurement, 116 now): the endpoint contract's error taxonomy and parameter surface, the gateway contract, and two
drift self-tests. Nothing else changed, which is the shape a change confined to the testkit and the e2e tier should
have.

**One process note, twice earned.** Both tally extractions in this session were wrong on the first attempt, in
opposite directions: the reactor's summaries are printed at `[WARNING]` level when a module has skips, so an
`[INFO]`-anchored pattern silently dropped two modules and all 30 skips; and Tycho's surefire prints its lines with
*no* level prefix at all, so the same anchor matched nothing and reported 0 tests under a BUILD SUCCESS. Both were
caught by deriving each total two independent ways — per-module summaries and per-class lines — and requiring them
to agree. A single derivation of a number is a guess with a plausible format.

## The route nobody could reach: a whole client feature with no server to talk to

Looking for the next conformance-contract gap turned up a defect instead, and a bigger one than the contract would
have been. **The shipped standalone server did not serve `/blobs` at all.**

`RepositoryHttpServer` routes the attachment endpoints only behind `withBlobStore(...)` — `blobs == null ⇒ disabled`.
`repository-cli`'s `LocalServer`, the desktop-embedded server, called it on both its paths. `ServerLauncher` — the
entry point of the dist that the SPA, the packaged desktop (`VELLUM_UI_DIR`) and every browser harness launch — had
**zero** blob mentions: no wiring, no config key, no way to turn it on. A probe against a live `vellum-server`
answered `no route: POST /blobs`.

So `@vellum/client` shipped a complete attachment feature — `transportBlobs`, `AttachmentService`,
`BlobUnavailableError`, the memory and IndexedDB blob caches, `file-nodes.ts`, all unit-tested — against routes its
own deployment target did not answer. The desktop worked; the web deployment could not have.

### A third blind spot for the route-parity test

`ClientRouteParityTest` was green throughout, and correctly so. The route **is** in the server's dispatch table and
the browser client **does** name it; both of the properties that test checks held. What it cannot see is a route the
server dispatches *only when an optional component is wired*, when the shipped launcher wires none. That is now
recorded in the test's own javadoc beside the two blind spots it already documents — the point of that list being
that a check's limits are worth writing down where the next person will look for them.

### The fix, and why it is off by default

`vellum.blob.dir` (env `VELLUM_BLOB_DIR`), in the launcher's existing "a directory turns the feature on" shape —
the same as `vellum.ui.dir`. Absent, nothing changes: the endpoints stay unrouted, which was verified rather than
assumed by probing a launcher built from the change. Present, the endpoints are served by a `FilesystemBlobStore`
rooted there.

Filesystem rather than the in-memory store `LocalServer` uses, because the two servers differ in a way that matters:
the desktop's local server backs a throwaway workspace, while a standalone server's versions outlive a restart, and
blobs that did not would turn every restart into a project full of `File` nodes whose bytes are gone. Off by default
for the same reason — a server should not accept file bytes it has nowhere durable to put.

Probed after the change: unset ⇒ still `no route`; set ⇒ upload, byte-exact round trip, deduplication to one ref,
all 256 byte values intact, 404 for an absent hash, and the empty blob hashing to `e3b0c442…` — the canonical SHA-256
of empty input, which is an independent confirmation that the server's content addressing is the same function the
browser's `sha256Hex` computes.

### The package-not-install gap, a third time

Compiling the integration tests against the change failed with `cannot find symbol` on the new accessor: the module
resolves `repository-server` from `~/.m2`, and `mvn package` had built the jar without installing it. That is the
same routine gap the two staleness guards each caught earlier in this session, arriving a third time by a different
door — this time as a compile error rather than a silently green run, which is the benign version.

## The blob contract, and what a second implementation buys a hash

With `vellum.blob.dir` wired, the blob transport could finally be bound twice: `MemoryBlobStore` under vitest and
the production `transportBlobs` over `fetch` against a live server. Nine checks — the same five the desktop kit's
`BlobTransportContract` asserts, so both clients are held to one story about the same server, plus three the browser
needs on its own.

The one worth naming is **"the hash the server files content under is the one the client computed"**. It reads like
a tautology until you notice which two things are being compared: the fake computes the address with the browser's
Web Crypto SHA-256, and the live server computes it independently in Java. Binding the check twice turns a
restatement into a real agreement between two digests. And the invariant is load-bearing — `AttachmentService`
records a `File` node's `blobHash` locally *before* uploading, which is what makes an attachment referenceable with
no network; if the server filed the same bytes under a different name the reference would dangle, silently, far from
its cause.

The other two are browser-specific for concrete reasons rather than thoroughness. Attachments are arbitrary bytes,
and a text-mode body or a UTF-8 decode corrupts them invisibly on ASCII fixtures — NUL having caught this repository
before — so one check sends all 256 values and compares byte for byte. And one sends 256 KiB, because a transport
correct at eleven bytes and truncating at a quarter megabyte is exactly what a chunking bug is.

**Every fault in the drift self-test returns a plausible hash and a successful-looking upload.** Salted addressing,
one hash for everything, an absent blob thrown rather than returned as null, high bytes flattened, a large blob
truncated: not one of them fails at the call. That is the shape attachment bugs have, and it is why every check
reads the bytes back rather than trusting a receipt — an attachment that uploads "successfully" and cannot be opened
later is invisible from the committing client, whose project looks right and whose file still opens from the local
cache. Only someone else's checkout finds the reference dangling.

### A note on what the empty-blob check is doing

It asserts the empty blob's address twice: once against the client's own `sha256Hex`, and once against the literal
`e3b0c442…`. The second looks redundant and is not. The first only proves the two sides agree with *each other*; a
pair that had both drifted to the same wrong digest would pass it. The literal is the published SHA-256 of no bytes,
so it anchors the agreement to something outside the system.

## The streaming checkout: a gap the debt list had already named

`ClientRouteParityTest.KNOWN_GAPS` had carried two entries since the sweep that created it: `checkout-stream` and
`checkoutVersion-stream`, recorded as *"the browser streams commits but not checkouts, so a project large enough to
need streaming can be written but not read back."* That is not a hypothetical. `commit` auto-routes to the NDJSON
path at `DEFAULT_STREAM_THRESHOLD` operations, so the browser could create a project it had no way to open.

The list is what made this findable a month after the fact. A gap nobody wrote down is indistinguishable from an
oversight, and the test asserts in both directions — every recorded gap must *still* be a gap — so closing it was
forced to include deleting the entries. A debt list that can only be appended to stops being true.

### Streaming buys one property, and the shape of the code has to preserve it

The obvious implementation is a method returning an array of lines. It is also pointless: the whole reason to read
NDJSON incrementally is that the body is never held as one string and never parsed as one document, and buffering
the lines into an array before returning throws that away while looking like it kept it. So the transport exposes an
async generator, and `checkoutStream` consumes it — the same shape the desktop client's `receiveCheckoutStream` has
with a `BufferedReader`, which keeps the two clients' memory behaviour the same rather than merely similar.

What the claim is *not*: the project still gets materialized. A workspace has to open from a whole project. The
honest statement is that peak memory is one line plus the accumulating result, instead of the text plus the parse
tree plus the result.

### The fixture is large for three separate reasons, and each is a different failure

The contract check asserting "a streamed checkout is the buffered checkout" runs against 64 elements padded to a
quarter megabyte. Each dimension answers a fault the others don't:

- **Many** elements, because a one-element project cannot distinguish a reader that reassembles the body from one
  that keeps only the first line.
- **Distinguishable** elements, because a reader that repeats a line passes on the count. (The drift self-test has
  both faults, and they fail on different assertions — a length mismatch and `element 1 differs`.)
- **Padded**, because the bug a hand-rolled NDJSON reader actually has is at a chunk boundary, and a body that
  arrives in one chunk never reaches it.

The comparison is exact rather than approximate, and that is available rather than lucky: the server builds the
buffered project by encoding each of `project.elementIds()` in turn, and the stream writes those same encodings one
per line. So `{elements: [...]}` reassembled from the stream is the buffered response, not a paraphrase of it.

### A chunk boundary a contract cannot reach, and a unit test can

The contract runs against a real server and takes whatever chunking the socket gives it. That is the right thing for
a contract and the wrong tool for pinning boundary handling, because the split point is not the test's to choose. So
the client's unit suite got a `streamingFetch` that serves a body in exactly the chunks named — including a split
placed between the two bytes of `é`.

That test was checked by breaking it: dropping `{stream: true}` from the `TextDecoder` call fails that one test and
nothing else. Without the flag each half of the sequence decodes to U+FFFD, which corrupts precisely the non-ASCII
content nobody puts in a fixture. A guard that has never been observed failing is a guard nobody has read.

### The first live run failed, and the check was right

`a streamed checkout of a past version reaches that version` failed against the real server with *"did not begin
with a {version, branch} header line"*. The instinct was that the route was broken. Probing it directly showed the
body was perfectly well-formed:

```
{"version":"v0","branch":null}
{"id":"e-0", …}
```

`branch` is **null**. A version can sit on more than one branch, so addressing a version names no branch — and the
*buffered* `checkoutVersion` returns `"branch":null` too. My header guard demanded a string, so it rejected every
valid by-version stream; the streaming reader was stricter than the route it was reading.

The finding underneath is older than the streaming work. `CheckoutResult.branch` has been typed `string` since the
by-version route existed, and has been `null` there the whole time. It went unnoticed because **nothing reads the
field** — a `WorkspaceHost` tracks the branch it checked out on and never takes it from the response — which is a
useful reminder that an unread field's type is unverified by construction, however long it has compiled. Now
`string | null`, with the reason recorded where the type is.

Worth noting what actually surfaced it: not a test written to check the type, but a *new* consumer being stricter
than the old one. A type nobody depends on is a claim nobody has tested, and the way those get found is when
something finally depends on them.

### The rule this session adds

**A guard that rejects a valid input fails identically to a finding.** The first live failure read exactly like a
broken route, and the only thing that separated the two was probing the route directly instead of reasoning about
it. This is the same shape as the earlier entry about a check failing because it asked the wrong question — the
difference is that here the wrong question was asked by production code, not by a test, so believing the first
reading would have meant "fixing" a server that was correct.

### A green build that ran nothing, caught by the same arithmetic as always

Verifying this change, the Tycho tier was invoked as `mvn -f repository-rcp/pom.xml verify`. It printed
**BUILD SUCCESS** in 0.129 seconds. Every module in that build sits behind a `tycho` profile, so the run built the
parent pom and nothing else — no bundles, no products, no UI tests, and not the `require-fresh-vellum-jars` guard.

Nothing in the output said so. The only thing that caught it was the standing habit of deriving the tally two ways
before reporting it: 0 test classes and 0 tests, against a tier whose baseline is 76 across 39. A second attempt
with the profile got as far as the UI tests and failed at process exit code 13 — SWT with no display, because the
documented invocation is `xvfb-run mvn -Ptycho -pl repository-rcp -amd clean verify` and I had dropped the front of
it.

Both were operator error rather than repository defects, and neither is interesting on its own. What is worth
recording is the shape: **a build verdict is not a measurement, and "BUILD SUCCESS" is the easiest false green there
is** — it is what an empty run, a skipped module, and a fully passing suite all print. The tally is the measurement,
and it has to be read against a known baseline or it cannot tell you that it went to zero.

## The metamodel routes, and what an independently-written encoder buys

The last two entries on the browser client's debt list were `metamodels` and `metamodelContent` — ADR 0008's two
schema surfaces. `RepositoryGateway.metamodelOf` had returned a project's metamodel *identifier* since that ADR
landed, so an SPA could name the schema it was editing against and had no way to fetch it, and a metamodel picker
had nothing to populate from.

Closing them empties `KNOWN_GAPS` for both clients. That is worth stating precisely, because an empty list is
ambiguous on its face: it now means *every route the server dispatches is reached by both shipped clients or
recorded in `NOT_APPLICABLE` with a reason*. The four entries the original sweep found were each closed by building
the verb, binding it in a conformance contract, and deleting the entry — which the test forces, since it asserts
every recorded gap is still a gap.

### The probe went first, because of what happened last time

Before writing any client code, the routes were exercised against the shipped server dist. That is a direct
consequence of the `/blobs` finding earlier in this ledger: a route can be dispatched, documented and named by every
client and still be dead in production, because the server only wires it behind an optional component the launcher
never supplies. The probe confirmed these are not that shape — they reach `RepositoryService` unconditionally — and
in the same run captured the exact wire shapes and statuses the checks would be written against, including that an
unknown project answers **403** rather than 404 (the ACL check runs first, consistent with the sync routes) and that
uploading someone else's project schema is 403 for ADMINISTER.

It also turned up the fact that made the strongest check possible: the catalog hash is a **plain SHA-256** of the
content. Verified by computing it locally rather than assumed from the field name.

### Two implementations, or the round trip proves nothing

The contract asserts that arbitrary bytes survive a round trip through the in-memory double. That check is worth
exactly as much as the independence of the two encoders — if the double called `btoa` like the client does, it would
pass for *any* pair of mutually inverse functions, including a pair that agreed on a wrong answer, and would say
nothing at all about the chunking, which is the part that can actually be wrong. So the double implements base64
from the alphabet, in about fifteen lines. This is the same move as the literal `e3b0c442…` in the blob contract's
empty-blob check: anchor the agreement to something outside the pair.

The hash check earns its keep the same way. A double returning `hash-0000…` — right shape, wrong function — passes a
check that merely compares `publish`'s hash to the entry's, because both come from the same double. Comparing
against the browser's own `sha256Hex` makes it an agreement between Web Crypto and the server's Java digest. That
fault is in the drift self-test, and it is the one that would otherwise have been easiest to write vacuously.

### A comment that was wrong about the code it described

The chunking test was first written with the explanation that `toBase64`'s chunk size had to be a multiple of three,
since base64 encodes three bytes to four characters. The test passed. It should not have: 0x8000 is 32768, which is
not a multiple of three.

The claim was wrong about the implementation, not about base64. `toBase64` chunks only the `String.fromCharCode`
calls — that is what the chunking is *for*, since spreading a large array overflows the stack — and hands the whole
assembled string to a single `btoa`, so the grouping never sees a chunk boundary. Rewriting the comment to say that,
and then breaking the code the way the wrong comment implied was safe (one `btoa` per chunk), fails two tests. The
comment now describes the property that is actually being pinned.

**A passing test with a wrong explanation is a worse artifact than a failing one.** The next person to touch the
chunk size would have gone looking for a multiple of three and found the constraint imaginary — or, worse, "fixed"
the encoder to match the comment.

### Two more instances of a claim nobody had re-derived

`HistoryGateway.history` was documented as newest-first in `docs/vellum-web-sdk-reference.md` and in the client
README's usage example. The server returns oldest-first. This is the *same* wrong claim already recorded in this
ledger and already fixed in the source doc comment — the copies in the docs were never swept for, because fixing the
one that was found felt like fixing the problem. A caller reading `[0]` as "latest" gets the root commit.

## The realtime contract: a fake shaped to the client it was testing

The last surface without a conformance binding was realtime — the version-event SSE stream and the presence
WebSocket. It is also the surface where a fake can hide the most, and it did.

The client's own `FakeEventSource` modelled `onopen`, `onmessage`, `onerror`. Those are exactly the three members
`VersionEventStream` uses, and every realtime unit test was green against it for as long as it had existed. It had
no `addEventListener` at all — so no test could express a **named** SSE event, so nothing could notice that the
server's `event: revoked` and `event: expired` frames were reaching nobody.

They were. In the SSE specification a named frame is delivered to listeners registered for that name and *never* to
`onmessage`, and only `onmessage` was wired. The server spends a separate frame on each of those two states
precisely so a client can tell them apart — revocation is definitive, expiry means re-authenticate — and the browser
saw neither. What it saw was the server hanging up, which it read as a transient drop, so it reconnected into a
refusal and burned its whole backoff schedule against a server that had already said stop, while the app was told
nothing about why its data had gone cold.

**A double built to match the client cannot report that the client does too little.** That is the sharpest form of
the rule this ledger already carries about doubles nobody compares to the real thing: this one *was* compared, to
the client — which is the wrong direction. The new `MemoryRealtimeServer` implements the parts of the platform the
client does not currently use, and that is why it found this.

### The live binding refused three of my assumptions in a row

Each is recorded where it happened; together they are the argument for binding a contract twice.

1. **The peer snapshot is self-inclusive.** The double excluded a caller from their own peer list, on the reasoning
   that a hub showing you yourself is obviously wrong. The live server includes you, and self-exclusion is the
   *app's* job — the example SPA filters the local user before rendering "also here", and the RCP passes its own
   `me()` down for it. My double was wrong and so was the check. It now pins what is actually load-bearing: every
   entry names its user, because an app can only filter itself out of a list that says who is in it.
2. **Which notice arrives is a race inside the server.** The revocation check demanded `revoked` and got `expired`,
   for a revocation that had definitely happened: the server picks by *how it noticed* — an active hook sets a flag,
   a throttled re-authorization finds the grant gone — and either can win. Pinning one pinned a mechanism. The check
   now accepts either, because what an app depends on is being told at all, which is the thing that was broken.
3. **A connection cannot open on a microtask.** The double announced `open` before the consumer had attached its
   handlers, because `Realtime.openVersionEvents` awaits a ticket mint first. Every check failed. A real
   `EventSource` is never that eager — and the fake's *shorter* latency is what exposed it, where a live binding
   would have made the same race intermittent.

### Two harness findings, and a check that measured its own runner

The tier's presence checks all failed with the socket stuck in "connecting", no error. The shared harness proxies
HTTP and silently drops WebSocket upgrades — `http.createServer` fires `upgrade` rather than `request` — so from the
browser it is indistinguishable from a server with presence switched off. Teaching the proxy to relay upgrades got
the handshake through from a Node client and still not from Chromium. Serving the page from the server itself
(`VELLUM_UI_DIR`) removes the proxy from the path, which is how the two-user presence exercise has always worked and
why it never hit this.

Separately, the first run of the contract reported every check as "timed out in 5000ms" with none of the checks'
own messages. The deadline inside `waitFor` was 5000ms and vitest's per-test timeout is 5000ms; the runner won, and
killed each test before its assertion could say what had never arrived. **A check whose deadline meets its runner's
reports the runner's opinion, not its own.** The deadline is now well under it.

### The rule

**A double is only evidence about a client if it was built from the protocol, not from the client.** Every fake in
this repository is now suspect in the same specific way: not "does it behave correctly" but "does it implement
anything the client does not already call". The ones that do not cannot fail the client for omission — only for
commission — and omission is the defect that has cost this project the most.

## Acting on that rule, and finding the check that had never run

The rule above — a double is only evidence if it was built from the protocol — is testable rather than merely
advisory, because TypeScript's DOM library *is* the protocol, written outside this repository. Declaring a fake
`implements EventSource` makes that library the judge of whether the double is a complete stand-in, including for
members nobody here thought of. So each hand-rolled fake was rewritten to extend the real `EventTarget` and declare
what it stands for, and every `as unknown as EventSource` cast was deleted, a cast being precisely the instruction
to skip that judgement.

Then the guards were falsified, and they did not fire.

**No test file in any browser package had ever been typechecked.** Every `tsconfig.json` in the monorepo read
`"include": ["src"]`, and vitest runs test files through esbuild, which strips types without checking them. So the
`implements` clauses just added were inert, and so was every type error that had ever been written in a browser
test. The five "typechecks clean" reported while this tier was being built were accurate about what those commands
ran — `src/` — and were described as the packages' typechecks, which was more than they were.

Pointing a config at `test/` for the first time found real errors in every package it was aimed at: 14 in
`vellum-client-web`, 12 in `vellum-react-web`, 4 in `vellum-vue-web`, 3 in `vellum-testkit-web`, 2 in
`vellum-desktop`, 1 in `vellum-svelte-web`. Two are worth naming, because they are findings and not tidying:

- **`ref<WorkspaceFacade | null>(null)` does not typecheck as an argument to `useWorkspace`.** The facade keeps its
  transport and registry context in `private readonly` fields; Vue's `UnwrapRef` walks the class into a structural
  type with the private members gone, which is then not a `WorkspaceFacade`. The reactive-facade path is documented
  and was covered by a passing test — a test that could not have reported this, because it was never compiled. The
  answer is `shallowRef`, which is also what it should have been regardless: nobody wants a worker handle
  deep-proxied.
- **Two desktop tests said `{ ...CONFIG, port: undefined }` and meant "no port configured".** Under
  `exactOptionalPropertyTypes` those are different types, and at runtime they are different objects: one has the
  key. The tests passed because the code under test happened to check the value rather than the key.

### The excluded directory had a written rationale, and it was wrong

`vellum-client-web` was the one package that had confronted this. Its `tsconfig.check.json` existed *because*
vitest does not typecheck — it was added when a real type error was found sitting in a cookbook recipe quoted into
the docs as compiled source — and it deliberately scoped itself to `src` and `cookbook`, with a note explaining
why: the test fakes are partial on purpose, and completing them "would be churn for no reader's benefit".

The premise was true and the conclusion did not follow. The fakes were not merely partial; they were *declared* to
implement platform interfaces and then cast past that declaration. Completing them cost about six method bodies.
Not completing them cost the `revoked`/`expired` defect in the paragraphs above. A deliberate exclusion with a
recorded reason is better than an accidental one, and it is still the same blind spot — the note is the artifact
that made it findable, so it has been rewritten in place rather than deleted.

### The rule

**"It compiles" is a claim about a file list.** Before repeating a green typecheck, name what was in the include —
and then break something inside it on purpose and watch the check go red. Every one of the six package typechecks
here was falsified that way before this entry was written; the same discipline this repository already applies to
contracts applies to the compiler, which is just another check that can be pointed at nothing.

## The same blind spot on the Java side, guarding the parity corpus

The rule from the previous entry — *"it compiles" is a claim about a file list* — generalizes past the compiler.
Any check selected by a pattern can be pointed at nothing, and the reactor's own tally made the Java side testable:
Surefire had reported 561 test classes, so the question was simply whether 561 is all of them.

It was not. Walking every `src/test/java` tree for classes declaring `@Test` and diffing against the classes
Surefire actually ran turned up three it had never executed. One, `EmfMappingContract`, is abstract and runs
through two named subclasses — the contract-bound-twice pattern this repository uses on purpose. The other two
were real:

- `repository-core`'s **`MergeParityFixtures`**
- `repository-integration-tests`' **`HarvestParityFixtures`**

Neither name matches Surefire's includes (`Test*`, `*Test`, `*Tests`, `*TestCase`), so both were compiled every
build and executed on none of them. Nothing warned, because from Surefire's side nothing had happened.

### What was in them

Each carried `fixturesMatchCommittedGoldens` — the check that the committed merge-parity goldens still match what
the Java `Merger` produces. That is the hinge of the whole parity argument. Five separate JavaScript runners prove
the transpiled engine reproduces those goldens exactly, 19 fixtures apiece, and every one of those runs is
evidence about Java *only* while the goldens still describe Java. The goldens are a frozen copy of one
implementation; the freshness check is the only thing tying the copy to the original.

So the failure mode was quiet and total: had the Java merge behaviour drifted, the goldens would have gone stale,
all five JS gates would have kept passing green against the stale snapshot, and the parity claim would have been
vacuous in precisely the direction it exists to defend. This is the "one implementation agreeing with itself"
rule with a delay in the middle — the JS side was not agreeing with Java, it was agreeing with a photograph of
Java that nobody was re-taking.

Run by hand, both classes passed. The corpus was current. **That was luck, not enforcement**, and the difference
is the entire finding: a guard that happens to be satisfied is indistinguishable, from the outside, from a guard
that is absent.

The `vellum-client-web` README had even documented the guard — "the Java generator keeps the corpus honest:
`mvn -pl repository-core test -Dtest=MergeParityFixtures`". True as written, and it describes a command nothing
ran. A documented manual step is not a check; it is a note about a check somebody could perform.

### Fixing the two, and then the class of them

Both are renamed so Surefire sees them, which makes the golden-freshness check part of every build. That was
falsified rather than assumed: corrupting one golden byte turns an ordinary `mvn -pl repository-core test` red
with "golden fixture … is stale".

But renaming two classes fixes two classes. The failure is silent by construction, so the next one would be found
the same way this one was — by accident, or never. `EveryTestClassIsRunTest` now walks every `src/test/java` tree
and fails the build on any non-abstract class that declares tests Surefire cannot see, naming the file. It was
falsified with a deliberate `DeliberateOrphanSpec`, which it caught and named.

### The rule

**A check that can be pointed at nothing needs a second check that it is pointed at something.** Test selection
by filename, `include` globs, profile activation, tag filters — each is a place where a check can be present in
the tree, absent from the run, and reported as neither. Wherever a runner selects work by pattern, the count of
what it selected is a number worth deriving independently and comparing.

### The guard's own blind spots, found by falsifying it

The first version of `EveryTestClassIsRunTest` passed. Falsifying it — the discipline the previous entry ends with
— showed it was wrong in three ways, each an instance of the very thing it was written to catch.

**It only knew one runner.** It walked `src/test/java` trees and applied plain Surefire's includes. But the Tycho
bundles under `repository-rcp` use the OSGi layout, with sources directly under `src/`, so the guard never looked
at them at all — 39 test classes outside its reach. Worse, those three bundles each configure
`tycho-surefire-plugin` with `<include>**/*Test.java</include>`, which is *narrower* than Surefire's defaults: a
class named `FooTests` runs everywhere else in this repository and would be silently skipped there. The guard now
walks those bundles too and **reads each one's include list out of its own `pom.xml`**, because a guard carrying
its own copy of the build's configuration is this same failure one level up.

**It pruned the directory it lives in.** The walk skipped the usual build-output directory names — `target`,
`node_modules`, and, copied in without thinking, `build` and `dist`. This class lives in
`com/humanfactor/emf/repository/build/`. It pruned its own package. A prune list is an exclude list, and an
exclude list is exactly the hazard here; it is now only what this repository actually generates.

**Its detector was anchored to one formatting style.** `^\s*@Test` matches how every test here happens to be
written and misses `class X { @Test void y() {} }`. A check that can only see conventionally-formatted code is a
check with a silent gap, which is the wrong shape for this one in particular. It now matches the annotation
anywhere it can legally appear, with comments stripped first so prose about `@Test` is never read as `@Test`.

Two of those three would have left the guard permanently green and useless, and the run that found them looked
identical to the run that did not: pass, pass. The only difference was pointing it at something known to be
broken.

**The rule, sharpened: a guard is not in service until it has failed on purpose.** Green is not evidence of
anything until you have seen the same check go red for a known cause. This applies with most force to guards
*about* coverage, because their failure mode is to report nothing and look correct doing it.

## Verifying a tree, then changing it, then reporting the verification

The entries above are about checks that look like they passed without testing anything. This one is the same
mistake from the other side: a check that *did* test something, failed, and was reported as a pass.

The sequence. A full reactor run went green and was reported with both tally derivations agreeing. Then a design
note was edited to link a new document. Then that edit was committed and pushed — on the strength of the reactor
run that had finished **before the edit existed**. `RenderedTwinsTest` had been failing from the moment the file
changed: it locks the SHA-256 of each design note against its hand-authored HTML twin, and the lock matched
exactly at the previous commit. The breakage was entirely self-inflicted, and it went to the remote branch under
a claim of "verified".

Worse, the failure was visible and went unread. The run that exposed it was examined by grepping the per-class
`Tests run:` lines for the four classes of interest, all of which were green, and reported as clean. The build
verdict two lines further down said `BUILD FAILURE`. This ledger already carries **"a build verdict is not a
measurement"** — the discipline of deriving the tally rather than trusting `BUILD SUCCESS`. The inverse error is
just as available and was made here: trusting a *slice of the tally* and never reading the verdict. Both halves
exist because either alone can be green while the other is red.

### The rule

**A verification result is about a tree state, not about a session.** Every edit after the run — including a
one-line docs edit, including an edit made in the course of writing up the run — invalidates it, and the honest
options are to re-run or to say plainly what was and was not covered. "I ran the suite and then made a small
change" is not a verified tree; it is an unverified tree next to a stale result.

And when reading a run: **read the verdict and the tally, and require them to agree.** A green class list under a
red build means the failure is somewhere you did not look, which is precisely where it is most likely to be.

### Clearing it honestly

`RenderedTwinsTest`'s own documentation anticipates the tempting fix: re-locking the row makes the build green and
"defeats the guard, because a hash in that file is a claim that a human compared the two." So the row was cleared
by actually comparing. The twin renders 31 cards against the source's 38 bullets — a curated subset whose dek
scopes it to notes that "take one decision, record the options considered, and say what was built". It carries no
card for this ledger, which sits in the same section the new bullet joined, and the new document is the same kind
of artifact. The faithful rendering of the change is therefore no new card, and the row was re-locked on that
stated basis. A guard that tells you how it can be cheated is worth reading before you clear it.

## The gate was the only thing between a rotted check and a waiting one

The verification map records what each gated tier does and how to run it. Writing it required actually opening
the gates, because "skipped" is printed identically by a check that is waiting for an expensive prerequisite and
by one that stopped working months ago. Two gates were holding working checks. The third, `-Dvellum.bench=true`,
was holding three failures — one of them a production defect.

**A real data race, found by a benchmark.** `HessianRpcClient` builds one Hessian proxy and shares it. Hessian
4.0.66's `HessianProxyFactory.getConnectionFactory()` is an unsynchronized lazy initialisation over a non-volatile
field that publishes the connection factory *before* wiring it — visible plainly in the bytecode, `_connFactory`
stored at offset 12 and `setHessianProxyFactory` invoked at offset 20. Two threads making their first calls
concurrently can race that window; the second reads a factory whose back-reference is still null and dies. This is
reachable by any concurrent user of the RPC client, not only by a benchmark. It surfaced once under full-reactor
load and does not reproduce in isolation, which is worth stating plainly: **the fix rests on a mechanism confirmed
in the bytecode, not on a green re-run**, because re-running cannot demonstrate the absence of an intermittent
race.

**A benchmark whose numbers rotted while its assertions stayed quiet.** `NotificationFanoutBenchmarkTest` was
written against a synchronous `publish`. Commit `4754b3b` moved dispatch off the committing thread — correctly,
for a documented capacity reason — on 2026-08-27; the benchmark last changed on 2026-08-09, for an unrelated
reason. Its assertion became a race and failed, which is the visible half. The invisible half is worse: its
timing loop began measuring a bounded-queue offer while still labelling the column "fan-out", so the
per-subscriber cost would have read flat at 1 subscriber and at 10,000 — silently contradicting the scaling
conclusion the benchmark exists to support. An assertion guards a correctness claim. **Nothing was guarding what
the measurement measured.**

**A check comparing quantities that were never comparable.** `TransientHeapConcurrencyBenchmarkTest` asserted
"peak heap is at least the retained heap" while computing peak as a sum of `MemoryPoolMXBean` deltas and retained
as `Runtime.totalMemory() - freeMemory()`. Different bases, so the invariant could fail on two individually
correct numbers — it printed a 1.8 KB peak beside 1.5 MB retained.

### The other thirteen benchmarks are fine, and the reason is worth copying

Having found one benchmark measuring the wrong thing, the obvious question is how many others do. Surveying the
remaining thirteen by what they *assert*: twelve assert only exact invariants — round-trip counts, commit
statuses, element equality, discard counts — and leave every timing to the printed numbers. The two that do
assert on a timing compare structurally different work with an order-of-magnitude margin (offline editing, which
makes zero round-trips, against a commit at a simulated high RTT; group-commit's one round-trip against
sync-each's N), never a threshold that a slow machine could cross.

`HighLatencyTransportBenchmarkTest` states the principle outright: *"the round-trip counts are exact protocol
invariants and are asserted; the RTT multiplier is in the numbers."* That is why it needs no warm-up — it never
asserts a quantity that would require one. A first, cruder survey flagged it precisely *because* it had no
warm-up, which was the wrong signal read the wrong way round.

So the discipline here is already right, and that is what makes the fan-out case instructive rather than typical.
Its assertions were not the problem; its **printed numbers** were, and no assertion anywhere was ever going to
notice, because nothing checks printed numbers by construction. **Assert what is exact, print what is not** — and
then remember that the printed half has no guardian and goes stale silently when its subject is redesigned.

### And a wrong turn worth recording

The heap failure was first "fixed" on a theory: that `getPeakUsage()` is only refreshed at collection points, so a
window without a GC under-reports. Plausible, unconfirmed, and wrong — the patch changed nothing and the test kept
failing. Only then were *both sides* of the comparison read, which showed the mismatched bases immediately.
Patching on an unverified mechanism is the same error as trusting a green run: acting on a story rather than a
measurement. The story was even a good one. It was still a story.

### The rules

**A gated tier needs a schedule, not just an invocation.** A gate converts "expensive" into "unobserved", and
breakage accumulates there at exactly the rate the rest of the tree changes. Even a manual, quarterly opening
keeps "skipped" a statement about cost rather than a place things go to die.

**Assertions guard claims; nothing guards measurements.** When a benchmark's subject changes shape, its numbers
can quietly start describing something else while every assertion in it still passes. Whenever a measured path is
redesigned, the benchmarks over it are stale until re-read — not until they fail, because they may never fail.

## An audit that found nothing, and why it is not being mechanised

The last member of this family is the purest case: a test that *runs* and asserts nothing. It executes, reports
pass, and verifies nothing — permanently green, and unlike an unrun test it even shows up in the tally.

Swept every `@Test` in the repository for methods with no assertion. The first pass flagged 45; teaching it to
follow same-file helper calls dropped that to 22; reading those found **no vacuous tests at all**. Every one was
an artifact of the detector, in three distinct ways:

- `ModuleBoundaryTest` asserts through ArchUnit's `rule.check(PRODUCTION)`, which throws on violation. An
  assertion that is not spelled `assert`.
- The torture tests call `BarrierRunner.run(...)`, which asserts in a different file. Cross-file resolution.
- `EveryTestClassIsRunTest::y` was matched inside a **javadoc code sample** in this repository's own orphan
  guard — a guard that strips comments before matching for exactly this reason. The ad-hoc script did not, and
  was caught by the hazard its subject already handles.

**The negative result is worth recording, and so is the decision not to build on it.** A sound version needs
cross-file call resolution plus a model of every assertion idiom a codebase uses — throwing helpers, framework
`check()` calls, exception-expecting wrappers. That is real work, and unlike the orphan guard (whose detector is a
filename pattern, and cheap to get right) its payoff here is a category that turned up empty.

The sharper point is about the audit itself. It produced a confident-looking list of 22 findings that were almost
entirely noise. Reporting that list unread would have manufactured the *appearance* of rigour — a page of
plausible defects, none real — which is the same failure this ledger keeps recording, wearing the opposite
costume. **An audit is a measurement too, and an unvalidated detector is worth exactly what an unvalidated test
is.** The way to tell them apart is unchanged: read the individual results before believing the aggregate.

## Freshness guards: the other kind, and the one that caught me

Every entry above is about a check pointed at nothing. There is a second family in this repository whose failure
mode is the opposite, and it went unnamed until one of them refused to let me report a false green.

Re-running the four live contract bindings after some Java renames, three refused to start:

    STALE: the transpiled engine bundle is older than its sources
           newer: vellum-engine-mergecore/src/main/java/.../MergeCoreBundle.java
           rebuild: mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore clean package -DskipTests
    (set VELLUM_SKIP_FRESHNESS=1 to run anyway — results will not reflect your working tree)

The cause was a javadoc reference updated during a class rename — a comment, nothing more, and the transpiled
output would have been behaviourally identical. The guard is timestamp-based and cannot know that. **It was still
right to refuse**, because neither could I without checking, and the alternative was three green contract results
from a bundle that did not correspond to the tree they were being reported about.

That is the distinguishing property of this family. A check pointed at nothing produces a *vacuous* result, which
at least has the decency to prove nothing. A correct check pointed at a **stale subject** produces a confident,
precise, entirely wrong one — 33/33 against an artifact from an hour ago, indistinguishable in the log from
33/33 against the tree in front of you.

Five derived artifacts in this repository carry such a guard:

| Artifact | Guard | Fails when |
|---|---|---|
| RCP bundles vs the Vellum jars | `require-fresh-vellum-jars` (`repository-rcp/pom.xml`) | Tycho would resolve a stale jar from the local repo |
| The transpiled engine bundle | `vellum-engine-mergecore/parity/freshness.mjs` | Java sources are newer than the J2CL output |
| Server dist + client bundles | `vellum-client-web/e2e/harness.mjs` | A module's `src/main` is newer than the dist that ships it |
| Rendered HTML doc twins | `RenderedTwinsTest` + `rendered.lock` | A note moved ahead of its hand-authored rendering |
| The merge-parity goldens | `MergeParityFixturesTest` / `HarvestParityFixturesTest` | The Java `Merger` no longer reproduces the committed bytes |

The last of those spent an unknown period never executing at all, which is recorded above — a freshness guard
that is itself unrun is the worst of both families.

### What makes these ones good, and worth copying

- **They fail loudly.** Exit 1, not a warning. (Worth checking rather than assuming: reading `$?` after a pipe
  gives you the exit code of `tail`, and mine said 0 until I looked properly.)
- **They name the newer file**, so the diagnosis is over before it starts.
- **They name the rebuild command.**
- **They name their own bypass, with its cost attached** — `VELLUM_SKIP_FRESHNESS=1 … results will not reflect
  your working tree`. `RenderedTwinsTest` does the same thing when it says re-locking defeats it. A guard that
  documents how it can be cheated is far harder to defeat by accident, and the honesty costs nothing.

### The rule

**Ask what the artifact under test was built from, not just what the test reported.** Any result about a compiled
bundle, a packaged dist, a generated golden or a hand-written rendering is a claim about the inputs those were
produced from, which may not be the tree you are standing in. Where a derived artifact has no freshness guard, a
green result over it is only as current as the last time someone happened to rebuild.

## The oracle that compared the rendering, not the model

The browser torture tiers (WB, WC) had a coverage gap that was invisible because nothing in them was wrong: every
scenario they ran pushed **`attribute` operations only**. The engine defines six operation families —
`attribute`, `singleRef`, `multiRef`, `multiAttr`, `featureMap`, `createDelete` — and the merge-parity corpus
proves the transpiled engine encodes all six byte-for-byte against the Java goldens. But the *browser substrate*
is a different subject from the engine: the OPFS pending log, the IndexedDB snapshot slot, the worker boundary,
the live server round-trip. Five families in six had never made that trip. The tiers reported convergence, and
they were reporting it about one sixth of what the system does.

Widening them found nothing broken in the engine — every family converged correctly on the first run. What it
found was wrong with **the checks**.

### The failure that looked like a divergence

WC's cross-process replica check went red immediately on the widened scenario:

```
FAIL  all 2 cross-process replicas are value-equal
```

Two independent Chromium processes, disagreeing about a converged model, is exactly the finding that tier exists
to produce. It was not one. The oracle was `JSON.stringify` over each replica's elements, and what actually
differed was **object key insertion order**:

```
doc.references:
  replica0 = {"ref0":[…],"links0":[…],"ref1":[…],"links1":[…]}
  replicaI = {"ref1":[…],"links1":[…],"ref0":[…],"links0":[…]}
```

Each browser applied its own offline edits first and rebased the other's on top, so each inserted its own feature
keys first. Same features, same values, same model — different serialisation. The oracle was asking about the
rendering and reporting the answer as if it were about the value.

Worth noting how the diagnosis nearly went wrong: the first fragment visible in the truncated failure output was a
`tags` array holding `[u1-tag, u0-tag]`, and the obvious story — a multi-valued attribute settling in different
orders per replica — is plausible, is the kind of thing that really happens, and was **false**. `multiAttributes`
was not among the differing facets at all. The story survived only until the failure was made to print both sides,
which is the entire distance between a guess and a measurement.

### Why the obvious fix would have been the worse bug

The one-line repair is to canonicalise recursively — sort keys *and* array elements — and it produces a green
run. It also silently deletes a guarantee. Multi-valued attributes and references are **indexed** features: their
converged order is a merge property, and these replica checks are among the very few things in the repository
positioned to notice two replicas settling on different orders. Sorting the arrays would have discarded that
check while appearing to strengthen the oracle.

The measured fact settles it: both replicas held `tags` as `[u1-tag, u0-tag]` — the *same* non-obvious order, the
opposite of the order they were added in. Order was converging, and a blanket canonicalisation would have thrown
away the only evidence of it. So the fix sorts object keys and leaves arrays exactly as they are, and says why in
the code, because the next person to see this oracle fail will reach for the same one-liner.

The narrow fix was then falsified directly, as four pure-function cases: key order is *not* a divergence; array
order *still is*; differing values still are; a differing element set still is. Two of those four exist only to
prove the repair did not overreach.

### The soak: repetition needs a non-idempotent subject

WB's gated soak (N users × R rounds) was the last attribute-only scenario, and it is the only path that rebases
the *same* user's package repeatedly. An attribute-only soak cannot test that, and not for want of scale:
last-write-wins on a scalar is **idempotent under repetition**, so a rebase that dropped, replayed or reordered a
round produces a result indistinguishable from a correct one. The scenario had R rounds and an oracle that could
not count.

Widening it to mixed-family edits makes the additive families accumulate: after R rounds each user must hold
exactly R tags, R created elements, R links and R feature-map entries, in round order. Now a dropped rebase
undercounts and a replayed one overcounts. Each round's `multiRef` also points at the element that round's own
`createDelete` just made — a reference to something that does not exist until the package is applied, which is
the case a rebase is most likely to get wrong. All of it converged: 4 users × 3 rounds, 43/43.

Falsification here had two levels, and the second is the one that mattered. Dropping each family in turn reddens
exactly its own check — but absence is the easy case. The real target is a **miscount**, so the last falsification
made every round re-add round 1's tag value: the package still spans six families, the anti-vacuity check stays
green, replica equality stays green, and only the count-and-order oracle goes red. That is the fault these checks
were added for, and it is the one a family-presence check could never have seen.

### Also fixed, quietly

Two positional reads — `elements[0].attributes` — were correct only because the base had one element. Widening
the bases put reference anchors ahead of the subject, and both would have gone on "passing" against the wrong
element. They are keyed by id now. And the two tiers had grown **two copies of the same oracle**, already
drifted (WB compared two attributes, WC compared whole elements, neither canonicalised anything); they now share
one `e2e/model-oracle.mjs`, so a weakness found in one tier cannot survive in the other.

Both tiers also now *report* their divergences — element and facet, both sides — instead of only asserting
inequality. The distinction the old message hid is precisely the one that took a re-run to recover.

### The rules

**An oracle that compares serialisations compares more than the value.** Equality over a rendered form fails on
differences the model does not have, and it fails in the most expensive way available: as a confident report of
the exact defect the tier was built to find.

**When an oracle is too strict, the repair must be exactly as narrow as the thing that was wrong with it.**
Loosening it one notch further is free, invisible, and discards whatever guarantee shared the mechanism — here,
list-order convergence would have gone out with key order, in the same one-line change, with a green run to
confirm it.

**A scenario that repeats an idempotent operation is not testing repetition.** Rounds, retries and rebases only
constitute coverage over an operation whose repetition is observable; over a last-write-wins scalar, R rounds
prove exactly what one round proves.

## The same gap one tier over, and the oracle that was measuring the generator

Closing the browser tiers' family gap raised an obvious question the previous entry did not ask: **was the gap
specific to WB and WC, or had it merely been found there first?** Enumerating every JS runner by the op families
it constructs answers it in one table, and the answer was the second one.

Tier WA — the Node torture harness — emitted **four families of six**. Its randomized generator produced
`attribute`, `singleRef`, `multiRef` and `createDelete`; `multiAttr` appeared only inside one hand-written
exactly-once scenario, and `featureMap` was never generated anywhere.

That matters more in WA than it did in WB, because WA is where the deep oracles live. Serial replay,
reverse-cancellation, INV-1, the algebra axiom `(o⁻¹)⁻¹ = o`, and detector self-agreement are all statements about
`allOps` — *the operations the run actually produced*. Each is therefore exactly as broad as the generator feeding
it. The harness's summary line claimed the accepted history was "serial-replay- / reverse-cancellation- / INV-1- /
algebra- / detector-sound" with no qualifier. Every one of those claims was true. Every one of them was about two
thirds of the operation set, and the involution axiom in particular had never once been evaluated on a feature-map
operation.

### An oracle whose subject nothing was checking

The fix is not just to widen the generator — a generator can narrow again, silently, and every oracle above it
would go on passing while quietly proving less. So the widening comes with a check on the **subject** rather than
the verdict: assert which families the committed history actually contained.

That check went red on its **first run, with nothing planted**. Two of the nineteen fixed seeds do not reach every
family — `convergence seed=5` commits no `featureMap`, `adversarial seed=4` commits no `multiRef` — because which
families a seeded interleaving emits is a property of that interleaving, not a bug.

The tempting response was to raise the generator's probabilities until all nineteen seeds happened to pass. That
is fitting the workload to the seed list: it would produce a green per-scenario assertion that verifies nothing
and breaks the day someone adds a seed. So coverage is asserted **across the suite** — deterministic given fixed
seeds, therefore a real assertion rather than a softened one — while each scenario line still names the families
it missed (`; no featureMap`), so a workload narrowing to a subset cannot pass itself off as a full-coverage run.
The suite prints the distribution it actually achieved: `attribute=19 createDelete=7 featureMap=18 multiAttr=19
multiRef=18 singleRef=19`, with `createDelete=7` because only the seven victim-bearing specs delete anything.

Falsified by removing each new intent kind and confirming the guard goes red and the process exits 1. Removing the
feature-map intent reproduces `featureMap=0` — which is exactly the state this harness was in beforehand, so the
guard demonstrably catches the very gap that motivated it.

### One thing deliberately not done

The generator's feature-map entries hold **datatype** values, not references. `deleteVictim` scrubs inbound edges
by walking `references` only, so a reference-valued feature-map entry pointing at a victim would outlive the
delete and trip the referential-integrity oracle. That may well be a real defect in the delete scrub — but folding
it into a coverage widening would mean a red run attributable to either cause, and the first thing to go would be
the ability to say which. It is recorded here as its own question rather than smuggled in as part of this one.

### The rule

**An oracle is only as broad as the workload it ran over, and nothing in a green run says how broad that was.**
Where a check's subject is generated rather than fixed, the generator is part of the check — so assert what it
produced, not just that the assertions over it held. A suite whose generator silently narrows reports exactly the
same green as one whose generator is complete.

**When a coverage check fails on real data, first ask whether the workload or the expectation is wrong.** Tuning
the workload until a probabilistic check passes on a fixed input list converts a measurement into a coincidence,
and the resulting green is indistinguishable from the one you wanted.

## The delete that dangled, and the two blind spots that hid each other

The previous entry deferred a question rather than folding it into a coverage change: WA's delete scrub walks
`references` only, so what happens to an element referenced from a **feature map**? Asking it properly turned up a
production defect, and the first thing the investigation did was overturn the guess that motivated it.

### The claim that was wrong, and wrong in the safe direction

The deferral said a ref-valued feature-map entry pointing at a deleted victim "would trip the referential-integrity
oracle". It would not. `referentialIntegrity` — in the harness *and* in production's
`ReferentialIntegrityConstraint` — walks `allReferences()` and nothing else. The dangling edge does not fail
loudly; it passes silently. The deferral had described a noisy failure when the real behaviour was a quiet one,
which is the more dangerous of the two and the reason the question was worth asking at all.

### Four paths, one checked

An element can be referenced through four structures in this model:

| Path | Checked before? |
|---|---|
| `allReferences()` | yes |
| `allFeatureMaps()` — a `FeatureMapEntry` whose value is a reference | **no** |
| `allMaps()` values — a `MapValue` that is a reference | **no** |
| `allMaps()` **keys** — a map keyed by `ModelElementId` (EMF `EObject` keys) | **no** |

Measured, not read: a probe that wires exactly one edge of each kind, deletes the target, and runs the constraint
reported `1, 0, 0, 0`. The constraint's own javadoc promised "every reference target must exist in the project —
no dangling links (spec §8.5)". It delivered a quarter of that.

The map-**key** case is the one most easily missed, because a key does not read as a reference until you recall
that this model permits element-valued keys at all — a capability added deliberately, and then not propagated to
the code whose job is to find every edge.

### The same blind spot on the writing side

`ApiChangeRecorder.delete` scrubs inbound edges via `inboundReferences`, whose comment read "**Every** reference
edge in the model that points at `target`". It walked `allReferences()` too. So:

```
element present after delete : false
featureMap still points at it: true
map value still points at it : true
integrity violations reported: 0
recorded ops                 : [Delete(doomed)]
```

That is a **single-user, non-concurrent, entirely well-behaved delete**. No merge, no rebase, no contention. It
produces a dangling reference, records a bare `Delete` with no scrub, reports zero violations, and — since
`RepositoryService` runs no integrity check on commit, and the server's `IntegrityVerifier` is about the version
*graph*, not model references — ships to the server and on to every replica.

**Neither gap could reveal the other.** A scrub that misses an edge is caught by a checker that looks for it; a
checker that misses an edge is caught by a scrub that leaves one. Here both walked the same one-quarter of the
model, so the writer never created evidence the reader was blind to anyway. Two defects, mutually masking, each
individually easy to spot.

### What was changed

Both halves, together, because fixing only the detector would make `ConflictSurface` start reporting violations
that our own recorder creates. `ReferentialIntegrityConstraint` now checks all four paths and names which kind
dangled; `delete` now scrubs feature-map entries and keyed-map entries (by key and by value) inside the same
reversible composite. Feature-map entries are removed **highest index first**, since a `FeatureMapOperation`
records the index it removed at and taking a lower index first invalidates every index after it.

Falsified by reverting each production file to its pre-fix state and confirming the new tests go red on exactly
the paths that were broken: 3 of 5 constraint tests, 4 of 6 scrub tests, with the plain-reference cases and the
"unreferenced delete stays a single op" case still passing.

### A guard that earned its keep, and a trap next to it

`ApiChangeRecorder` is inside the J2CL transpile set (`repository/client/*.java`), so changing it made the shipped
browser bundle stale — the browser tiers would have gone on testing the *old* recorder while reporting a real
result. The freshness guard caught it precisely, naming the newer file and the rebuild command.

Worth recording how nearly it was missed: running `node parity/freshness.mjs` directly exits 0 and prints
nothing, because the file is a module with no top-level call. Exit 0 there means **the guard never ran**, not
"the bundle is fresh" — the same shape as every other finding in this ledger, one level down. (And the first
attempt read `$?` after piping to `head`, which reports `head`'s status. That mistake is already recorded here;
making it again is evidence the note was worth writing and that reading it is not the same as internalising it.)

### The rules

**Two checks that share a blind spot are one check.** Independence is the property that makes a writer and a
validator worth having as a pair; when both were derived from the same mental model of the data, they fail
together and their agreement is not evidence.

**When a capability is added to a data model, the code whose contract is "all of X" does not learn about it.**
Element-valued map keys, feature-map entries — each was added deliberately, and each left behind a scrub and a
constraint still enumerating the older, smaller world while claiming to cover everything. Grep for the contracts
that say *every*, not for the feature you just added.

**Running a guard's file is not running the guard.** A module with no top-level invocation exits 0 having done
nothing, which is indistinguishable from a pass.

## Applying the rule immediately, and finding the third instance

The previous entry ended with a rule: *when a capability is added to a data model, the code whose contract is
"all of X" does not learn about it — grep for the contracts that say **every**.* Applying it to this repository
took one command and found a third instance of the same omission, in the worst place of the three.

`Merger.scrubDanglingReferences` is Phase 2b of the merge: after a rebase, it removes edges naming an element the
incoming span deleted, so the merged workspace is consistent **and** so `mergedPending` carries the same scrub and
the re-commit is server-valid. Its javadoc: *"Removes every reference value that names an element no longer
present."* It walked `allReferences()`.

Measured, delete-vs-edge for each kind:

```
multiRef (known good)  merged=true  author present=false  dangling after merge=0
featureMap ref         merged=true  author present=false  dangling after merge=1
map value ref          merged=true  author present=false  dangling after merge=1
map key                merged=true  author present=false  dangling after merge=1
```

`merged=true` is the part worth pausing on. This is not a merge that fails, or conflicts, or aborts. It is a
**successful** merge that returns a referentially inconsistent workspace and a pending list that will not repair
it — the client then commits that package, and the real server does not validate, so the inconsistency is
durable and replicated.

So the omission existed at three layers that were each other's only backstop: the client's delete scrub, the
merge's reconciliation scrub, and the constraint that reports dangling edges. Any two being right would have
exposed the third.

### Closing the loop the deferral had opened

The earlier entry deferred a specific thing: WA's generator used **datatype** feature-map entries rather than
reference-valued ones, because the harness's delete scrub would have left a ref-valued entry dangling and made a
red run ambiguous between "the family widening is wrong" and "the scrub is wrong". That deferral was correct,
and it is now discharged in the right order — fix production first, then let the harness exercise it.

Three harness changes make WA model the fixed system rather than the broken one: its `referentialIntegrity` now
checks feature maps and keyed maps (values **and** keys), its well-behaved delete scrubs feature-map entries
highest-index-first, and its generator points feature-map entries at deletable victims in the adversarial specs.

The harness's own oracle mattering here is not incidental. WA's simulated server validates every change package
with that function — it is deliberately *stricter* than production, which validates nothing — so it was the one
component positioned to catch this defect years before anyone read the code. It did not, because it had been
written from the same mental model as the Java constraint and inherited the identical blind spot. A stricter
simulation is only stricter along the axes someone thought of.

### The tier now catches it

The load-bearing check is not that WA passes. It is that WA **fails on the unfixed engine**. Reverting `Merger`
to its pre-fix state, rebuilding the transpiled bundle and re-running:

```
FAIL  adversarial seed=1  (threw: server rejected an invalid change package
                           (e3.content feature-map entry references absent victim-0))
FAIL  adversarial seed=2  … seed=3 … seed=4 — all four adversarial seeds
```

A defect found by reading is now caught independently by a seeded torture tier, on a path that had, that
morning, no generator coverage, no oracle, no client scrub, no merge scrub and no constraint. That is the
difference between fixing a bug and closing the hole it came through.

### Two guards fired for real today

Both are recorded in this ledger as freshness guards, and both earned it on live staleness rather than a drill:
changing `ApiChangeRecorder` (inside the J2CL transpile set) made the browser bundle stale, and changing
`Merger` made the **server dist** stale. The e2e harness refused to run and named the rebuild, instead of
testing yesterday's server and reporting a real-looking `34/34`.

Worth recording the near-miss beside them: `node parity/freshness.mjs` run directly exits 0 and prints nothing,
because the file is a module with no top-level call. That "pass" is the guard not running — the same failure
mode this ledger documents one level up, reached while checking a freshness guard.

### The rule

**A rule derived from a finding should be spent immediately, while the finding is still concrete.** This one was
applied within minutes of being written and found an instance more serious than the one that produced it. The
cost of the sweep was a single grep; the reason it had never been run is that nobody had yet phrased the property
as something greppable.

## Spending the rule: two more callers, one defect, one clean negative

The rule from the previous entry — *grep for the contracts that say "every", not for the feature just added* —
is worth spending immediately while the finding is still concrete. One grep over `allReferences()` callers in
`src/main` returned twenty-odd sites. Most are legitimately reference-specific: the wire codec encodes each
structure in its own block, the JSON-LD mappers handle them separately, `SiblingUniquenessConstraint` looks at one
named containment feature. Three were worth opening.

### The clean negative: blob GC does not traverse edges at all

Blob garbage collection was the first thing checked, because a reachability computation that under-counts deletes
live data — much worse than anything found so far. `FileNodes.reachableBlobHashes` turns out to enumerate **every
element in every retained version** and read a `blobHash` attribute off the file nodes. It never follows a
reference. A file node held only by a feature map is still in `elementIds()`, so it is still scanned.

Reachability by *element presence* rather than by *edge traversal* is immune to this entire class of bug by
construction, which is worth recording as a design property rather than a lucky escape: the traversal that cannot
miss an edge is the one that does not walk edges.

### The defect: a sync report that under-states what changed

`StructuredEmfRepository.diff` decides which resources the EMF sync loop reports as rewritten. It compared type,
single-valued attributes and references — so an element whose only change was a **multi-valued attribute**, a
feature map or a keyed map compared equal to its old self.

The consequence needs stating precisely, because the obvious reading is worse than the truth. The integrated
project is re-materialized **unconditionally**, so the file on disk was always correct; there is no data loss
here. What was wrong is the *report*: such a resource landed in `reused()` instead of `rewritten()`. That report
is not decoration — it is what a consumer refreshes from, and it is written into the **merge audit log**, a
record whose entire purpose is to be trusted later by someone who cannot re-derive it. An audit trail that
under-states which files a merge touched is a quiet failure of exactly the kind this ledger exists to catch.

A multi-valued `EAttribute` is entirely ordinary in EMF, so this is not an exotic shape. Only the `update` path
consults this diff; the incremental-checkout path derives its changed set from the operations themselves and was
never affected. The diff is used in `update` precisely because a merge also transforms local pending operations,
which the server-side delta alone would not show — the right call, made against an incomplete comparison.

### A test that required a visibility trade, named rather than hidden

The fixture metamodel this class is exercised through (`catalog.ecore`) has no multi-valued `EAttribute`, and it
is shared by several tests whose expectations include file contents; widening it to force the case would have
perturbed unrelated assertions for the convenience of one new test. So `diff` was relaxed from `private` to
package-private with a comment saying why, and tested directly on two `Project`s.

That is a real trade — production visibility widened for testability — and it is recorded here rather than left
for a reader to discover. The alternative (an untested one-line fix, or a shared fixture bent to fit) was worse in
both directions. Falsified: reverting the three added comparisons fails exactly three of the six tests, leaving
the attribute, reference and identical-content cases green.

Incidentally, `repository-emf` had **no test directory at all** before this. That is not a defect on its own —
its behaviour is covered from `repository-integration-tests` — but it is the kind of fact worth noticing, since a
module with no unit tests is a module where every check must be paid for at integration cost, which is exactly
the pressure that produces "test it through the fixture, or not at all".

### The rule

**A report is a claim, and it decays like any other.** Code that computes "what changed" for a human or a log to
read later is held to the same completeness standard as code that computes what to write — and it is far less
likely to be noticed when wrong, because nothing downstream fails. The write path has a user who complains; the
report path has a reader who believes it.

## Turning four findings into one guard

Four places in this repository walked `allReferences()` while promising to find every edge:
`ReferentialIntegrityConstraint`, `ApiChangeRecorder.delete`, `Merger.scrubDanglingReferences` and
`StructuredEmfRepository.diff`. Each was fixed and each fix was falsified. That is the end of the *findings*, and
it should not be the end of the work, because everything above was found by a person looking — and this ledger's
own method says a guard beats vigilance every time.

The four are not four independent mistakes. They are one mistake made four times, by the same mechanism: every
one was written when references were the only way to hold an edge, and none was revisited when the model grew
feature maps and then element-valued map keys. The originating event is therefore not "someone forgot to check a
feature map" but **"a new edge-bearing structure was added to `ModelElement` and nothing forced the question".**

`EveryEdgeBearingFeatureIsKnownTest` guards that event. It reflects over `ModelElement`'s zero-argument accessors,
finds those returning a collection that mentions a reference-carrying type (`ModelElementId`, `MapValue`,
`FeatureMapEntry`), and asserts the set is exactly the three known ones. Adding a fourth turns the build red with
a message naming the grep that finds the code which must learn about it.

### What it deliberately does not do

It does not verify that any particular walker handles the new structure. That would mean encoding, in one place,
a list of every completeness-claiming site in the repository — precisely the "guard carrying its own copy of the
build's configuration" hazard that `EveryTestClassIsRunTest`'s javadoc already warns about, and which would rot
in the usual direction. The behavioural checks live beside each walker, in its own module, where they can be
falsified against that walker. This guard's job is narrower and more durable: make the addition impossible to
make *silently*, and point at the query.

It also will not notice a brand-new reference-carrying *type* that no accessor exposes. That is a real gap,
stated in the class rather than papered over, and it is a narrower hazard than the one that actually happened
four times.

### It failed on its first run, on something real

The first run flagged `id()`. That accessor returns a `ModelElementId` — but the element's *own identity*, not an
outgoing edge; scrubbing or dangling-checking it would be nonsense. The rule was narrowed to collection-typed
views, and the reason is recorded in the code where the next reader will meet it.

This is the third time in this session that a check earned its keep on its first execution rather than later: the
WA family-coverage oracle went red on two seeds, this canary went red on `id()`, and two freshness guards caught
real staleness. A guard that has never been run is a guess about a guess.

### The rule

**When the same defect appears three or four times, stop fixing instances and find the event that produces them.**
Four fixes leave a repository where the fifth instance is equally likely; one guard on the originating event
leaves a repository where it cannot be introduced quietly. The instances are the symptom, and the sweep that
finds them is the diagnosis — but neither is the treatment.

## The count I invalidated five times in one session

`verification-map.md` opened with "2,504 tests / 564 classes across 18 modules". By the end of this session's work
the true figures were 2,527 / 569 / 19 — the number had been wrong since the first commit of the day, and the
document asserting it is the one a reader consults precisely because they do not already know the answer.

This is the ledger's oldest finding, arriving from a new direction. Three audits in a row concluded that *the
largest single defect in each note was documentation debt left by the previous change to the code it describes*.
Here the previous change was mine, five times over, and the debt accrued in the reference table written to stop
exactly this.

### Why the fix is not "update the number"

Updating it restores accuracy until the next person adds a test, which is a matter of days. A total test count is
a **free-running quantity**: it changes for reasons nobody needs to notice, so a written copy decays continuously
and silently, and the only signal of decay is somebody happening to re-derive it.

So the table no longer quotes one. It gives the scope in words, an order of magnitude for orientation explicitly
marked as such, and the derivation — including the `[INFO]`/`[WARNING]` trap that made my own first derivation
disagree with itself by a thousand tests.

Two numbers were deliberately *kept*, and the distinction is the point:

- **The skip count (30).** Not free-running: it is exactly the three gates' sizes, 14 + 11 + 5. A change means a
  gate moved, which is worth noticing, so a written figure there is a tripwire rather than a decaying copy.
- **The module count**, but reconciled rather than asserted: modules declared in `pom.xml` minus those with no
  `src/test/java` must equal the `Results:` block count. That reconciliation also corrected something I had been
  saying loosely all session — the reactor declares 27 modules, and 19 run surefire. "19 modules" is true of the
  tally and false of the reactor, and the map now says which.

### The rule

**Distinguish a free-running quantity from a tripwire before writing either down.** A number that changes whenever
anyone does ordinary work is a decaying copy: state how to derive it. A number that changes only when something
structural moves is worth pinning, because the pin is what tells you it moved. The same figure written for the
wrong reason is documentation debt with a countdown on it.

## The tier that reported 11/11 against an artifact its siblings refused

Today's production changes touched `ApiChangeRecorder` and `Merger` — both transpiled into the browser bundle,
both reachable from a live server. The browser torture tiers and the parity gates had been run; the four
**conformance contract bindings** had not. Running them was routine verification, and it produced a finding.

Three of the four refused to start:

```
STALE: the transpiled engine bundle is older than its sources
       newer: repository-core/src/main/java/com/humanfactor/emf/repository/model/ModelElement.java
```

The fourth, `run-realtime-contract`, ran to completion and reported **11/11 checks pass** — against the same
bundle, in the same working tree, in the same minute.

### Why one of four was unguarded

The freshness and prerequisite check lives in `harness.mjs`'s `requirePrereqs()`, and every live tier gets it for
free by calling `runHarness()`. The realtime binding deliberately does **not** use `runHarness`: the presence
channel is a WebSocket and the harness's reverse proxy silently drops upgrades, so this tier has the server serve
its own page. That decision is sound and its reasoning is documented in the file.

What travelled with it, unnoticed, was the loss of everything else `runHarness` does first. Opting out of a
composite helper opted out of a guarantee that had nothing to do with the reason for opting out. The guard was
exported the whole time; the tier simply never called it.

### What made it visible

Nothing about the code changed to reveal this. It surfaced because four sibling tiers were run **in the same
minute against the same tree**, and one disagreed with the other three. A tier that is only ever run alone cannot
produce that signal — its green looks exactly like everyone else's green. The differential was free here only
because the four are conventionally run together.

The staleness itself was benign in origin and worth noting for its own sake: falsifying the previous commit's
canary meant editing `ModelElement.java` and restoring it. The content was identical afterwards; the **mtime** was
not. A freshness guard comparing timestamps cannot tell a restored file from a changed one, and should not try —
it correctly refused, and rebuilding is cheap. Falsifying one guard can trip another, which is a property of both
working.

The fix is one line: call `requirePrereqs()` explicitly. It falsified itself with no planting required — the tier
that had just reported 11/11 refused to run on the identical artifact.

Afterwards, with the bundle rebuilt: 33 + 27 + 9 + 11 = 80 contract checks, and the nine remaining live runners
(`run-live-loop` 19, `run-spa-*` 20 across five, `run-adapters-*` 16, `run-tags` 7) all green.

### The rules

**When a tier opts out of shared scaffolding, enumerate what else that scaffolding was doing.** The reason for
opting out is usually specific and sound; the things silently dropped alongside it are neither.

**Running sibling checks together is itself an oracle.** Four tiers over one tree should agree about that tree.
The one that disagrees is either finding something or missing something, and both are worth knowing — a signal
unavailable to any of them run alone.

## Completing the surface, and a derivation that reported zero

With the contract bindings run, one tier remained unexercised against today's production changes: the **RCP
workbench tests**. It is the tier that matters most for exactly that reason — it depends on `repository-core` and
`repository-client`, both of which had changed, and **no CI job runs it**, so a regression there reaches the
default branch with every automated check green.

### The jar-freshness guard, doing precisely its job

The first attempt failed at `validate`:

> `repository-core is newer in the working tree than the jar installed in the local repository, or was never
> installed. The RCP bundles resolve it from there, not from the reactor, so this build would test the installed
> copy and pass. Run: mvn -B install -DskipTests`

That message is the standard this repository should hold guards to: it says what is stale, *why it matters*
(Tycho resolves from the local repository, not the reactor), what the consequence would have been — **"and
pass"** — and the exact command. Without it the RCP tier would have tested yesterday's `Merger` and reported 76
green, which is a worse outcome than any failure. Fourth freshness guard to fire correctly today.

### Then the derivation said zero

After installing, the tier ran: `BUILD SUCCESS`. Deriving the tally two ways, as this document requires, gave
**0 tests from 0 module lines and 0 class lines** — and a green build that ran no tests is the canonical false
green the two-way derivation exists to catch.

It had run 76. The recipe was wrong. Plain Surefire prefixes its output with Maven's `[INFO]`/`[WARNING]`;
**tycho-surefire forks an OSGi runner whose output carries no prefix at all**, so a pattern anchored to
`^\[INFO\]` matches nothing in an RCP log. Re-derived without the anchor: 76 tests over 39 classes, both
derivations agreeing, 0 failures, across 3 test bundles — matching the figure this map has always stated.

This is the same mistake as the `[INFO]`-versus-`[WARNING]` one earlier in the day, one level further out. That
one was a second log *level*; this is a second *runner*. Both times the pattern encoded an assumption about
output format that was true of the tier it was written against and silently false elsewhere, and both times the
symptom was an undercount that looked like a fact. The recipe in the verification map now carries the unanchored
alternative with a note that it is load-bearing, because it reads like sloppiness and is not.

### The measurement I nearly took from the wrong instrument

Worth recording separately: the background-task notification for both RCP runs reported *"exit code 0"*, and the
first of those runs had `BUILD FAILURE` in its log. The command ended with `; echo "EXIT=$?"`, so the shell's
exit status — the `echo`'s — was always 0. The habit of appending an echo to surface the code is what destroyed
it. The verdict was read from the log, as the rules here require, so nothing was reported wrongly; but the
instrument was lying and only the redundancy caught it. Dropping the trailing `echo` restores the real code.

### The surface, complete

| Tier | Result |
| --- | --- |
| RCP workbench | 76 / 39 classes / 3 bundles, 0 failures |
| Contract bindings | 80 (33 + 27 + 9 + 11) |
| Live browser E2E | run-live-loop 19 · five run-spa-* 20 · adapters 16 · tags 7 |
| Browser torture | WA 19 + 59 soak · WB 34 + 43 soak · WC 5 |
| Merge parity | 5 runners, 19/19 fixtures each |
| Web unit tier | 726 across 10 packages |
| Typechecks | 6/6 clean |
| Starter templates | 12/12 |
| Maven reactor | 2,527 / 0 failures / 30 skipped, 19 modules · 569 classes |

### The rule

**A derivation is an instrument, and an instrument reads zero when it is pointed at the wrong thing.** A count
that comes back empty is not evidence of absence until the extraction has been shown to work on output of that
shape. The two-way derivation caught this only because zero was implausible; a pattern that undercounted by ten
would have passed both ways and been recorded.

## The gates, on a schedule rather than an invocation

Today's changes touched `Merger`, so the tier most directly downstream of them was one that had been skipped in
every run of the day: the **torture gate**, whose 11 tests are convergence soaks over exactly that path. The bench
gate had also gone unopened. Both were run.

Both are healthy — torture 0 skips across `TierATortureTest` 10/10, `HttpTortureTest` 4/4, `JdbcTortureTest` 5/5,
`TortureContentionTest` 5/5, `TortureShrinkerTest` 4/4; bench 2,527 run / 0 failures, including the three
benchmarks this gate was once found to be hiding. The merge-scrub change survives the soaks.

### The skip count paid for itself the same day

Two commits ago the verification map stopped quoting a test total and deliberately *kept* the skip count, on the
argument that it is not free-running: it is exactly the three gates' sizes, 14 + 11 + 5 = 30, so it is a tripwire
rather than a decaying copy. That reasoning was theoretical when written. It became a measurement within hours:

| Run | Skipped | Reconciles as |
| --- | --- | --- |
| ungated reactor | 30 | 14 + 11 + 5 |
| `-Dvellum.torture=true` | 19 | 30 − 11 |
| `-Dvellum.bench=true` | 16 | 30 − 14 |

Each gate's documented size is therefore confirmed by arithmetic across three independent runs, not taken on
trust from the table that states it. A gate that had quietly grown or shrunk would show up as a mismatch here
without anyone counting its tests. That is the difference between a number worth writing down and one that is
merely true today.

### What was not run, said plainly

The **Postgres gate could not be opened** in this environment: the `psql` client is present, but there is no
server binary and nothing listening on 5432. Its 5 tests are therefore **unverified here, not passing**. None of
today's changes touch the JDBC store, so the exposure is small — but "small" is a judgement about risk and
"unverified" is a fact about coverage, and this ledger's whole method depends on not letting the first quietly
stand in for the second.

### The rule

**A quantity worth pinning is one that reconciles.** The test total was dropped because nothing checks it; the
skip count was kept because three separate runs must agree about it, and the agreement is itself a check on the
document. Before writing a number down, ask what would disagree with it — if the answer is "nothing", it is
documentation debt with a countdown, and if the answer is "these three runs", it is a guard.

## Closing the gate I had recorded as unverified

The previous entry recorded the Postgres gate as **unverified rather than passing**, because the environment had
the `psql` client and no server. That was the honest thing to write, and it was also an invitation: "cannot be
run here" is a statement about a moment, not a law.

Installing PostgreSQL 16 and pointing the gate at it took a few minutes and closed the gap for real: **5/5**. The
third gate is now checked rather than reasoned about, and the exposure argument ("none of today's changes touch
the JDBC store") is no longer doing any load-bearing work.

One wrinkle worth keeping, because it is the kind of thing that eats an hour: `initdb` refused a data directory
under the session scratchpad — the `postgres` user could not traverse the intermediate directories — and the
error names permissions on the leaf, not the path. A postgres-owned directory works immediately.

### Testing the documented trap instead of trusting it

With a server available, something else became checkable for the first time. This map has long warned that
supplying `POSTGRES_URL` **without** `-Ppostgres-it` enables the test class and then fails all five with
`No suitable driver found` — the driver comes from the profile, not from a default dependency — and that the
failure "reads like a defect in the JDBC store and is not one".

Run deliberately, that is exactly what happens: `BUILD FAILURE`, `Tests run: 5, Failures: 0, Errors: 5`, every
error `No suitable driver found for jdbc:postgresql://…`. Accurate to the letter.

That is a pleasant result and a slightly uncomfortable one. The warning has been in this repository for some
time, describing a specific observable failure, and until now nobody had re-run it. It happened to be right. The
same paragraph could have drifted — the profile could have gained a default driver, the message could have
changed — and the document would have kept confidently describing a symptom that no longer occurred, misleading
precisely the reader it was written to rescue.

### The rule

**A documented failure mode is a test that nobody runs.** Prose describing what goes wrong — an error string, an
exit code, a misleading symptom — makes exactly the same kind of claim as an assertion, decays exactly the same
way, and has none of the machinery that would notice. When the apparatus to check one is briefly at hand, check
it; the cost is minutes and the alternative is a warning that outlives the behaviour it warns about.

## Reviewing the day's diff as one change, and finding a vacuous test of my own

Every production change today was falsified as it was written. None had been read as a single diff — four files,
231 added lines, across eleven commits. Reading them together is a different act from reviewing each in turn, and
it found something none of the individual reviews could.

The client delete scrub and the merge-time scrub share a hazard exactly: both remove feature-map entries by index,
and a `FeatureMapOperation` records the index it removed at, so both must remove **highest index first** or the
operations they emit carry indices that no longer address what they were recorded against. The client scrub had a
multi-entry ordering test. The merge scrub did not — one test each for a single dangling entry, which cannot
distinguish ascending from descending at all.

So I added the missing test. It passed. Then I flipped the merge scrub's loop to ascending to falsify it, and
**it still passed.**

### The fixture could not exhibit the fault

The reason was written in my own test comment: the dangling entries were arranged *non-adjacent*, separated by
surviving datatype entries. Ascending removal only loses an entry when two dangling ones are adjacent — remove at
`i`, the next shifts down into `i`, and `i++` steps over it. With a survivor in between, the shift lands harmlessly
and both orders produce identical results.

The ledger already contains this rule, from an earlier session: *a falsification whose fixture cannot exhibit the
fault is not a falsification; it looks exactly like diligence and proves exactly as much as a green run.* I wrote
a test for an ordering property, chose the one arrangement under which ordering does not matter, and would have
recorded it as coverage.

Worse, the client-side test — written hours earlier, and the one whose existence prompted this — had the identical
arrangement. Both were rearranged to place two dangling entries **adjacent**, and both now falsify: flipping
either scrub to ascending reddens exactly one test in its own suite.

### What the review was worth

Nothing here was a production defect; both scrubs were correct. What the whole-diff read found was that **the
evidence for one of them did not exist, and the evidence for the other did not test what it claimed.** Two
symmetric pieces of code invite exactly this: the second is written from the first, the test is written from the
first's test, and a weakness in the original propagates as confidently as the design does.

### The rules

**Read a day's work as one diff, not as the sum of its commits.** Symmetry between two changes is visible only
side by side, and symmetry is where a gap in one and a weakness in the other hide from per-change review.

**When a test guards an ordering property, the fixture must be one where order changes the answer.** Ask what
arrangement makes the wrong implementation produce the right result, then make sure that is not the arrangement
being tested — an ordering test over independent elements is a green with no content.

## The third copy, and the oracle that caught it

The previous entry's rule — *symmetric code propagates weaknesses; the second implementation is written from the
first and its test from the first's test* — has an obvious next question, and it is uncomfortable that it took
writing the rule down to ask it. **There were three copies of the descending-removal logic, not two.** Besides the
client delete scrub and the merge-time scrub, the WA harness's own well-behaved delete scrubs feature-map entries
in JavaScript, with the same loop, the same comment, and no falsification.

Flipping it to ascending: the torture tier goes red. One seed in the plain run, three in the soak:

```
FAIL  adversarial seed=3  (reverse-cancellation: reversing the accepted history did not restore genesis)
```

### Not the oracle I expected

The prediction would have been the server's referential-integrity validation — a mis-indexed scrub leaves a
dangling entry, and this harness's server rejects packages that dangle. That is not what fired. **Reverse
cancellation** did: removing at the wrong index yields an accepted history that no longer inverts back to genesis.

The distinction matters because it is evidence about the oracle layers rather than about the bug. A wrong index
does not always leave a dangling edge — remove the wrong entry from a feature map and you may scrub a *surviving*
entry while leaving the dangling one, which is a data-loss defect with no referential symptom at all. The
integrity check cannot see that. The algebraic one can, because it compares the whole state to genesis rather than
checking a property of the end state. Deep oracles earn their cost on exactly the faults that have no local
symptom.

### The widening is what made this visible

Worth stating as a causal chain rather than a coincidence. Before today's generator widening, this harness emitted
**zero** feature-map operations — verified against the parent commit, not remembered. So the JS scrub never ran,
reverse-cancellation never saw a feature-map operation, and an ascending loop here would have been invisible to
every tier in the repository. The coverage work from this morning is what turned the afternoon's falsification
into a measurement instead of an opinion.

### And a reminder of how easy a false result is

The first attempt at this falsification reported `exit=1` for both runs and I nearly recorded it as a pass. It
was the freshness guard: the *earlier* falsification of the Java client scrub had edited and restored
`ApiChangeRecorder.java`, leaving identical content with a newer mtime, so WA refused to start. Exit 1 without
reading the reason would have been a confirmation of exactly the thing I was hoping to see — the most dangerous
shape a result can have. Rebuilding the bundle first produced the real answer.

### The rule

**Count the copies before believing the coverage.** When a piece of logic exists in more than one place, the
question is not whether each is correct but whether each is *demonstrated* — and the count is a fact to establish
by searching, not a number to recall. Two of these three had tests; only after asking "how many are there?" did
the third appear.

## Auditing this ledger against its own rules

Two of the rules collected above are tests this document can be made to sit for, and it has been edited more
heavily today than on any previous day. So: applied to itself.

**"The claim a corpus makes about itself is a testable artefact."** The header asserts that all 50 design notes
in `docs/design/` are audited, deriving 50 as 53 files minus three named non-notes. Checked: 53 `.md` files
present, the three named ones still the only non-notes, and today's work modified two existing documents and
added none. The claim holds.

**"Where a document is meant to be exhaustive, enumerate and subtract."** The rules index is meant to be the
lookup surface — its own preamble says the chronological body is "the right shape for recording what was found
and the wrong shape for looking something up". Enumerated: **54 rules across five groupings, 35 of them in one**.
Every rule added today had landed in *On doubles and tests*, regardless of subject, because each was appended
next to whichever existing rule I happened to anchor the edit on. Rules about deriving counts, about guards
firing, about documents rotting — all filed under tests, because of how they were inserted rather than what they
say.

That is not a small blemish in a section whose only purpose is retrieval. A reader looking for "how do I know
this count is trustworthy?" would find it under a heading about test doubles.

Re-filed by subject, with the count checked on both sides of the change: 54 in, 54 out, all distinct. *On
staleness* becomes *On staleness and drift* and grows from 2 to 5; *On doubles and tests* becomes *On oracles and
tests* and drops from 35 to 19; measurements 5 → 9, guards 8 → 13, audits 4 → 8.

### The rule

**An index degrades by insertion, not by error.** Every append here was individually reasonable — placed beside a
related rule, in a section that plausibly fit — and the aggregate was a lookup surface where two thirds of the
content sat under one heading. Nothing was ever wrong; the structure simply stopped being about the subject and
started being about the edit history. Re-derive the organisation of a growing index periodically, because the
thing that erodes it is exactly the act of keeping it up to date.

## "repository-emf has no tests at all"

A claim about a module, put to me as a flat statement. Two readings, and they disagree: the module's *test
directory* was empty until today, and the module's *classes* were thoroughly exercised the whole time. Measured
before answering — 5 classes, 675 lines; every class and every public entry point of `StructuredEmfRepository`
reached by name from `repository-integration-tests`, which drives them through real share/checkout/sync flows.
So the literal reading is right about the directory and wrong about the coverage.

That is the comfortable answer, and it is the one worth distrusting, so I looked for what the arrangement could
hide. Coverage from a distance is coverage of the paths the distant suite happens to walk. Two entry points,
`update` and `resolve`, were reached by exactly one file each — and `update` is where today's `diff` defect had
lived.

### An assertion that a set is empty is not coverage of what fills it

`StructuredSync.removed()` reports the files a pulled change vacated: rename a model, its resource moves, and the
old path must be reported or the client leaves a stale file on disk. Searching for what asserts it:
`removed()` was asserted **non-empty** only on the `incrementalCheckout` path, and on the `update` path asserted
**empty** three times and non-empty never.

Three `assertTrue(sync.removed().isEmpty())` calls read, at a glance, like coverage of `removed()`. They are the
opposite: they are the assertions that a *broken* `removed()` passes. I replaced the sync path's
`delta.removed()` with `Set.of()` and ran the file: ten tests, one failure — the new one. The three existing
assertions were entirely content with a `removed()` that could never return anything.

Added `theSyncLoopReportsTheStaleFileWhenAPulledRenameMovesAModel`: pull a rename through
`repo.update(...)` and assert the vacated URI comes back, mirroring the `incrementalCheckout` test that already
made this assertion on the other path.

### A dependency block outliving the tests that justified it

With the module's test tree in view, its POM read oddly: test-scoped H2, `jakarta.servlet`, four Jetty artifacts
and Hessian, under a comment explaining that "the cross-cutting example/harvest suites drive the real
Jetty/Hessian servers and an H2 datasource at runtime". Those suites left for `repository-integration-tests` when
it was carved out. The comment is a precise description of a fact that stopped being true, and it was the comment
that made the dependencies look deliberate. Nothing in `repository-emf/src/` mentions any of them; seven
declarations removed. The module description carried the same fossil — "they live here until
repository-integration-tests is carved out" — of a module that exists.

### The fixture that made three branches unreachable

`TesseraPartitioningStrategy` scans a metamodel and collapses per-`EReference` fragmentation decisions into the
per-*feature-name* sets the metamodel-agnostic core consumes. Three guards do that collapsing: skip non-`EClass`
classifiers, skip non-containment references, and `containment.removeAll(fragmenting)` — "a name that ever
fragments wins".

The existing test drives this with `Book.chapters` and `Chapter.sections`. Every reference name distinct, every
reference containment, every classifier a class. So all three guards are no-ops in all three of its tests, in a
fixture that is otherwise a good one: it is clear precisely *because* nothing in it collides.

The last guard is the load-bearing one. A name in both sets is traversed as containment, so a fragment target
gets pulled into its parent's partition as well and the partitions overlap — the strategy's disjointness
guarantee, gone. Added `TesseraMetamodelScanTest` in the module: `Book.parts` and `Chapter.parts` sharing a name
with a policy that fragments only one of them, a cross-reference, and an `EEnum` in the package. Each guard
removed in turn: the collapse rule fails on partition size, the containment guard fails on both the offered-
reference list and the partition roots, the classifier guard throws `ClassCastException` in all three.

Nine tests now run in `repository-emf` — but the number is not the point. The point is that "which module holds
the test" and "which behaviours are asserted" are independent questions, and the statement I was given conflated
them in the direction that happened to be productive.

### The rules

**An `isEmpty()` assertion is evidence about a path, not about the value.** A test asserting a collection is empty
passes unchanged against an implementation that can never fill it. Where a set is the report of something having
happened, coverage requires a case where it is non-empty; count those, not the assertions mentioning it.

**A fixture built for clarity selects which branches exist.** Distinct names, uniform kinds and well-formed inputs
make a test readable and make whole guards unreachable — the guards handling collision, mixture and malformation,
which is most of the code that is not the happy path. For each guard, ask what the fixture would need to contain
for the guard to matter, and check whether it contains it.

**A comment can keep a dependency alive after its reason has moved out.** The stale test-scoped block here was not
sloppiness; it was a precise justification that nobody re-read against the tree once the suites it described had
been carved into another module. When code moves between modules, the declarations that served it do not follow —
and their comments make them look intentional to the next reader.

## Spending the empty-assertion rule across the whole test surface

The rule from the previous entry — *an `isEmpty()` assertion is evidence about a path, not about the value* —
is greppable, and the entry that produced it was one instance. So: applied to all 600 Java test files, looking
for accessors that are asserted **empty** somewhere and **never** asserted non-empty anywhere.

### The instrument was wrong on its first reading

The first pass worked line by line: find the empty-form assertions, then scan assertion lines for the same
accessor in any other shape. It reported five accessors, the most alarming being `allowedOrigins()` — the CORS
allowlist, apparently never asserted to contain anything.

It is asserted, two lines above the empty case. The assertion spans two lines:

```java
assertEquals(List.of("https://app.example", "https://studio.example"),
        config.tuning().allowedOrigins());
```

The accessor sits on a continuation line, which carries no `assert…(`, so the filter that looked for assertion
lines never considered it. A line-oriented reading of a language whose statements are not lines will always have
this hole, and it fails in the direction that manufactures findings. Re-derived over `;`-terminated statements
instead: four candidates, and `allowedOrigins()` correctly disappears.

### One real finding out of four

Three of the four survivors are artefacts of the same narrowness — the present case is exercised by
`orElseThrow()` rather than by an assertion, so no `assert` statement names it, which is coverage my pattern
cannot see. `WorkspaceAdmin.conflictPolicy()` is the thinnest kind of false positive: a one-line
`Optional.ofNullable(field)` getter whose identically-shaped twin `connectivity()` *is* asserted present two lines
above it in the same test. No test was written for it; manufacturing one to clear a report is how a sweep starts
lying.

The fourth was real, and was the rule's own shape almost exactly:

```java
@Test
void misfireListenerFiresAndClears() {
    ConflictPolicyManager m = manager(new InMemoryKeyValueStore(), new InMemoryKeyValueStore());
    int[] fired = {0};
    AutoCloseable handle = m.addMisfireListener(() -> fired[0]++);
    m.clearJoinMisfires(); // notifies observers
    assertTrue(fired[0] >= 1);
    assertTrue(m.joinMisfires().isEmpty());
}
```

Nothing ever records a misfire. The clear runs against an empty log, so the final assertion holds for a
`clearJoinMisfires()` that does nothing at all — confirmed by deleting the `joinMisfires.clear()` call, which
leaves this test green. The subscription handle is assigned and never closed, so unsubscribe is untested too.

What made it worth fixing is what sits on either side. `PolicyMergeTest` proves a mis-declared join reaches a
misfire sink; `JoinMisfireLogTest` proves the log aggregates by feature. Both ends tested, and the wire between
them — the listener `ConflictPolicyManager` installs when it builds a `PolicyMerge` — driven by nothing. The RCP's
`JoinDiagnosticsAutoReveal` raises the diagnostics view on the **empty→non-empty transition** of exactly that log,
which is the one transition no test produced.

Replaced with two tests that drive a real misfire through `resolve(...)`: one asserting it lands in
`joinMisfires()` and notifies observers, one asserting the clear forgets a misfire that was actually there and
that a closed listener stops hearing about it. Three links falsified independently — drop the `record` call, drop
the listener from the `PolicyMerge` construction, drop the observer notification — each failing a different
assertion. The `RecordingGateway` fake needed for this was private to `PolicyMergeTest`; extracted to a shared
`RecordingSyncGateway` beside the existing `MergeOps` helper rather than copied, since two copies of a fake drift
from the interface independently.

### What was not turned into a guard

One finding in forty-one, with three false positives in four survivors, is not a guard. Wired into the build it
would fail on `orElseThrow` coverage it cannot see and on trivial getters, and the standard response to a noisy
guard is to widen its exclusion list until it reports nothing. The sweep is a periodic audit, and this entry is
the record of running it.

### The rules

**A line-oriented reading of a statement-oriented language fails toward false findings.** Assertions, calls and
declarations wrap; a filter keyed on the line containing `assert(` silently discards every continuation line.
Where a sweep's unit of meaning is a statement, join the lines before matching — and treat a first run's most
alarming hit as the likeliest place the instrument is wrong.

**Coverage the pattern cannot see is still coverage.** `orElseThrow()` asserts presence as firmly as
`assertTrue(...isPresent())` and names no assertion; a sweep keyed on assertion syntax reads it as a gap. Check
what the code around a reported gap actually does before believing the report — and never write a test purely to
clear a false positive, which converts a noisy sweep into a lying one.

**Two tested ends do not test the wire.** A component that reports and a component that records can each be
thoroughly covered while the line connecting them is exercised by nothing. Look for it wherever a class builds a
collaborator and passes its own listener in: that argument is the untested part, and its symptom is a diagnostic
surface that stays empty in production.

## Measuring the fixture-shaped gap instead of grepping for it

The third rule from the `repository-emf` entry — *a fixture built for clarity selects which branches exist* — is
the one that resists grep. But it does not resist measurement: a guard whose other side no fixture produces is
exactly a branch that never flips, and that is what branch coverage reports.

JaCoCo is not in the build and was fetched and run ad hoc. Two things about the invocation had to be got right,
and the first one produced a confident zero:

**`prepare-agent` listed after `install` prepares the agent after the tests have run.** Maven executes lifecycle
phases and standalone goals in the order given, so `mvn clean install jacoco:prepare-agent` instruments nothing
and writes no exec file. The result was an absent file and seven "MISSING" reports — which, read carelessly, says
"coverage cannot be measured here". It says nothing of the sort; it says the instrument was pointed backwards.
Same rule as the derivation that read zero on a green RCP build, arriving through a different door.

**A per-module exec file understates by design.** Most of `repository-core`'s logic is exercised from
`repository-integration-tests`, so measuring a module against its own tests reports a module far less covered than
it is — the same mistake as reading `repository-emf`'s empty test directory as absent coverage, one entry earlier.
One shared exec file with `append=true` across the whole reactor, then per-module reports against it.

### What the measurement was asked for

Not the percentage. The question was: which lines **execute on every run and have never once taken one of their
branches**? That is the signature of a guard that runs constantly and has never been true — 1,398 of them across
the reactor, most of which are error paths worth leaving alone.

Ranked within the merge/model/operation/partition packages, `MergeRerecord` stood out: twelve such lines in the
Phase-2 operation normalizer, which is the code that makes a committed merge package cleanly invertible. Three of
them were the rule's exact shape:

- A composite **all** of whose sub-operations normalize away is itself dropped. The comment says so
  ("instead of leaving them to re-commit as a redundant empty version"); nothing produced one.
- A unique multi-**reference** add carrying the same target twice is deduped *within the operation*. Every existing
  test deduped against **existing state** — `!ref.contains(v)` — so the second half of the condition,
  `!absent.contains(v)`, had never been false.
- The same, for a unique multi-**attribute**.

None of these is exotic. They are what a merge synthesizes or a client records when something upstream is
slightly wrong, which is precisely when a normalizer earns its keep — and no fixture written to demonstrate
set-union produces a value list with a duplicate in it, because that would make the fixture harder to read.

Five tests added, driving `MergeRerecord.normalizeAndApply` directly rather than through a merge: the three cases
above, a bag counterpart proving the dedupe is a property of uniqueness rather than of the normalizer, and the
boundary case where a composite keeps its one live sub-operation instead of being dropped whole. Each of the three
guards was removed in turn and fails a different assertion. Re-measured with the same instrument afterwards:
`MergeRerecord` goes 94→97 of 106 branches and lines 70, 131 and 167 leave the partially-branched list.

### What was not done with it

JaCoCo was not added to the build. A coverage percentage in CI becomes a target, and the number that matters here
was never the percentage — it was a list of nine remaining lines that a person has to read and judge. The
invocation is written into the verification map so the audit is repeatable; the ratchet is not.

Nor were the other 1,395 lines chased. Most are error paths, and closing branches for the sake of the number is
the failure mode this whole exercise is supposed to avoid.

### The rules

**Point the instrument, then check it is pointed.** An empty result from a measuring tool has two readings —
"nothing there" and "not looking" — and the second is far more common on a first run. Both times this has happened
here (a derivation reading zero tests, a coverage run writing no exec file) the tool was configured wrongly and
the output was indistinguishable from a real answer.

**Coverage is worth reading and not worth ratcheting.** The valuable artefact is the list of guards that execute
and never flip, which a person judges one at a time; the percentage is a summary of that list which invites
closing branches to move a number. Run it as an audit, record the invocation, and do not wire it to a threshold.

**Scope a measurement by where a defect would be expensive.** 1,398 unflipped branches is not a work queue. Rank
them by the package whose invariants the project actually depends on — here, the merge algebra's invertibility —
and read that one; error paths in a renderer are not the same finding as an unexercised guard in a normalizer.

## Turning the instrument on today's own work, and writing a vacuous test in the process

The coverage audit had been pointed at the merge algebra generally. Pointed instead at the four production files
this session changed, it found their new code exercised — and, in `Merger`, three lines beside it that had never
executed at all: the body of `closeRejectionUnderRequires`.

That is spec §8.4: *a rejected operation drags with it any local operation that requires it*. The `while (changed)`
loop around it runs on every merge; the `rejected.add(op)` inside it had never once fired in 2,538 tests. The
`requires` relation is well covered at the strategy level, and rejection is covered by every merge test — the
closure between them was not.

### The first test I wrote for it proved nothing

Local `add(tag)` then `remove(tag)`; incoming `remove(tag)`. Add-vs-remove is HARD so the add is rejected;
remove-vs-remove is NONE so the local remove sits in no decision and can only leave through the closure. The
merged package came out empty, the test was green, and it was worthless: deleting the `closeRejectionUnderRequires`
call left it green too.

Phase 2's normalizer was producing the same answer by a different route. Once the incoming remove has applied, the
tag is gone, so the local remove is a no-op remove of an absent value — which `MergeRerecord` drops, and which
`MergeRerecordTest` already covers under "a double remove drops the redundant local remove". Two mechanisms, one
outcome, and an assertion that could not tell them apart.

Only the falsification caught this. The test looked exactly like the four beside it.

### Why the closure had never fired

Asking *why* rather than patching turned up something better than a test. `requires` has two rules, and both are
obstructed:

- **The create rule cannot reach the closure at all.** "Any operation referring to an element requires that
  element's create" — but a create conflicts with *nothing* in the severity tables. Not a concurrent create of the
  same id, not a delete of it, not an edit of it: measured, all `NONE`. An operation that never conflicts is never
  in a decision and so is never the rejected side, so no rejected operation is ever a create.
- **The add rule is normally masked**, in exactly the way the vacuous test demonstrated: rejecting the add leaves
  the removed value absent, and the normalizer drops the dependent remove anyway.

So the closure is not dead — but the only path to observing it is narrow, and nothing had gone down it.

### The fixture where the mask does not apply

If the removed value was already in the base, it survives the incoming change and the dependent remove stays
well-formed, so the normalizer keeps it and only the closure decides. Base holds `u`; local adds `{t, u}` then
removes `u`; incoming removes `t`. The add overlaps the incoming remove and is rejected; the local remove overlaps
the add and is dragged out with it, so `u` survives. Without the closure the remove survives alone and strips `u`.
Green with the closure, red without — the third line of that method now executes, and `Merger` goes 97→98 of 102
branches with no never-executed lines left.

Worth recording alongside it: the relation is a structural over-approximation. `u` was in the base, so the local
remove of `u` did not really depend on the rejected add — they merely share a value. The closure rejects it
anyway. That is conservative rather than wrong, and it is now pinned either way, which is the point: whatever one
thinks of the rule, it should not change by accident.

### The rules

**A test that agrees with a second mechanism is not testing the first.** Where two independent pieces of code
drive the system to the same state, an assertion on that state cannot say which one did it — and the one you meant
to test can be deleted with the test still green. The only reliable detector is removing the subject and watching
the test fail; nothing about how the test reads will tell you.

**When a guard has never fired, ask why before making it fire.** The reason is a fact about the system, and it is
usually worth more than the test. Here it was that creates conflict with nothing — which no test asserts, which
makes half of a spec rule unreachable, and which no amount of adding coverage would have surfaced.

## Pinning the premise a finding rests on

The previous entry's conclusion — that half of spec §8.4's `requires` relation is unreachable — rests entirely on
one measured fact: **a create conflicts with nothing**. That fact appeared in the ledger, in a test's Javadoc, and
in a commit message. It appeared in no assertion.

So the reasoning had the shape this ledger keeps warning about. If someone later decides that two concurrent
creates of the same id should contend — a change that looks local and reasonable — then a create can be rejected,
the create half of `requires` becomes reachable, and three documents plus a test comment quietly become wrong,
with nothing failing. The finding would rot faster than the code it describes.

`ACreateConflictsWithNothingTest` asserts it: every concrete operation kind, graded against a create of the same
element in both directions, plus the concurrent create of the same id. Falsified by making create-vs-create HARD
in the strategy, which turns it red.

### "Nothing" is a claim about a set, so the set is enumerated

An assertion over the eleven operation kinds that exist today decays the moment a twelfth is added: the new kind
is simply not in the list, the test still passes, and "conflicts with nothing" silently narrows to "conflicts with
none of the ones we thought of in 2026". The enumerate-and-subtract discipline applies to an operation package as
much as to a document corpus — so the test lists the concrete operation classes from the source tree and requires
that set to equal the set it graded.

Falsified both ways, because a set comparison can fail for two different reasons and only one of them is the
interesting one: dropping a kind from the grading fails it (the assertion is real), and adding a new concrete
operation class to the package fails it too (the canary is armed). The second is the one that matters — it is the
future change this exists to catch, and it is the direction that a plain enumeration would have missed.

### The rule

**Assert the premise, not just the conclusion.** A finding that rests on a measured fact inherits that fact's
decay. The conclusion usually gets a test because it is what changed; the premise gets a sentence, because at the
time of writing it was simply true. Ask what would have to stop being true for the finding to become wrong, and
put *that* under an assertion — it is the half that nothing else is watching.

## What "green" was covering, and what it was not

Several commits in a row closed with a line reporting the reactor: tests run, failures, errors, skips, modules,
classes, derived two ways and agreeing. Each of those was true. None of them was the claim a reader would take
from it, because the reactor is one tier of a surface with several, and a bare "green" reads as all of them.

So the other tiers were run against this tree rather than assumed:

- **Browser suites** — 726 tests over 69 files across ten packages, no skips, no `.todo`, no `.only`.
- **Typechecks** — nine packages, all clean.
- **Merge-parity gates** — five runs against the transpiled J2CL engine: 19/19 direct, 19/19 through the worker
  runtime (every merge under the write lock), 19/19 through the session sync loop (38/38 mutations locked), 19/19
  through the async store loop, and 18/18 conflict/resolve.

The parity gates are the ones that matter here, and the reason is a distinction easy to lose: the vitest suite has
a file named `parity.test.ts`, it passes, and it does **not** prove the transpiled engine agrees with Java. It
checks the corpus is well-formed and drives the harness against a *fake* engine. The agreement between the real
J2CL bundle and the Java goldens is proven only by the five gates under `vellum-engine-mergecore/parity/`, which
no reactor build runs.

### The freshness guard fired, for something I did

The first attempt at those five gates refused:

```
Error: STALE: the transpiled engine bundle is older than its sources
       newer: repository-core/.../conflict/FineGrainedConflictStrategy.java
       rebuild: mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore clean package -DskipTests
```

Nothing was actually stale: `git status` was clean and that file's contents matched HEAD exactly. Its *mtime* had
moved, because falsifying the create-conflicts-with-nothing assertion meant editing it and putting it back with
`git checkout` — which restores the bytes and stamps the timestamp to now. The guard cannot see contents; it sees
a source newer than the bundle, and from its side the bundle really is out of date. It was right to refuse. The
repair was the rebuild it named, not the bypass it also named.

This has now happened more than once in this project, and it is a standing cost of a discipline this repository
applies constantly — every guard here is supposed to be broken on purpose before it is trusted. So the cost is
worth removing rather than re-paying: `cp -p` the file, break it, and `mv` the backup back, which restores the
mtime along with the bytes. Verified both halves rather than assumed them — `git checkout` moves the timestamp to
now, `cp -p`/`mv` leaves it untouched — and the recipe is now in the verification map beside the rule that creates
the need for it.

### The rules

**A green result names a tier, not a system.** Reporting one suite's tally is honest about that suite and
misleading about everything the reader thinks it includes. Either run the tiers the claim implies, or say which
one the number is about — the sentence costs nothing and the ambiguity always resolves in the flattering
direction.

**A test file named after a gate is not the gate.** `parity.test.ts` passing says the corpus is well-formed and
the harness works; it drives a fake. The expensive half — the real transpiled engine against the Java goldens —
lives elsewhere and runs on no schedule the build knows about. Before believing a check covers something, find
what it is actually pointed at.

**A falsification should leave nothing behind, including timestamps.** Restoring contents is not restoring the
file: the mtime is state that other guards read, and a tool that puts the bytes back while moving the clock
forward creates work that shows up much later, somewhere else, looking like a real defect.

## Closing the last TCK seam, and being corrected twice while doing it

Enumerating the conformance TCK against the kit's seams: four remote gateways had the full triple — contract,
in-memory conformance, HTTP conformance — and `SyncGateway`, which carries more protocol than any of them, had
none of it. Three private stub fakes stood in for it. None could be promoted: their `commit` did not drain and
their `update` changed nothing, which is enough to satisfy any assertion about what a view-model *displays* and no
assertion at all about the seam.

So: a contract derived from the seam's own javadoc, a real in-memory implementation, both bindings, a drift
self-test that injects four defects the contract must reject, and a canary requiring every remote seam to have a
contract at all. Both bindings now pass the same twenty cases.

### The production binding contradicted the javadoc the fake was built from

The first run of the HTTP binding failed one case. Measured before touching anything:

```
preview incoming    = 1
conflicts decisions = 0        ← nothing contends
update status       = CONFLICT ← yet the update refuses
```

`SyncGateway.conflicts()` promised: *"An inbox with no hard decisions means an ordinary update() would apply."*
The server disagrees, and the server is right. A workspace with pending local work cannot fast-forward: the
pending operations would have to be re-recorded against the new base, which is the merge path, not the update
path. Only a *clean* workspace fast-forwards. The sentence was written from the clean-workspace case and
overstated.

The fake had been built from that sentence, so the fake and the contract agreed with each other and both were
wrong. Nothing in the fake's own suite could have found it — it was the second implementation that did. That is
the entire argument for a TCK, arriving on the first day this one existed for this seam.

### And the recipe from three commits ago was wrong

Falsifying the canary used the mtime-preserving restore this ledger added earlier the same day: `cp -p` a backup,
break the file, `mv` it back. The canary failed as designed. It then went on failing after the restore.

Source `19:30:03`, class `19:30:22`. Preserving the mtime puts it *backwards*, so the `.class` compiled from the
broken source is newer than the restored `.java`, incremental compilation skips the file, and the next run tests
the break that was just removed. The recipe solved a freshness-guard annoyance by introducing a silent
stale-class failure, which is strictly worse.

It was verified, too — in a six-line `git init` sandbox that measured exactly the property being claimed and
nothing about the workflow the recipe exists for. The map now carries the required `clean`, and the honest
framing: `git checkout` moves the mtime forward and may trip a freshness guard; `cp -p`/`mv` moves it backward
and requires a module `clean`. Neither is free.

### The rules

**A double built from the documentation inherits the documentation's errors.** "Built from the protocol, not from
the client" is necessary and not sufficient — prose is not a protocol, and a fake written from a javadoc sentence
agrees with that sentence rather than with the system. Only a second implementation can tell you which one the
system follows.

**Verify a recipe in the workflow it is for, not in the smallest experiment that confirms it.** The sandbox that
proved `cp -p` preserves mtime was correct and useless: the claim worth testing was never "does mtime survive"
but "does the next build do the right thing afterwards". A confirmation narrower than the use is how a wrong
recipe gets written down with evidence attached.

## The exemption was a hypothesis, and it was wrong

The seam canary shipped with one exemption. `PresenceTransport` had no conformance contract, and the reason
recorded beside it was that presence is ephemeral and best-effort — "no durable state to conform over", and a
contract would need a delivery model the seam deliberately does not promise.

Asked to write the contract anyway, the first thing to do was read the seam instead of the exemption. Its javadoc
makes four precise promises, none of them about delivery:

- a snapshot is a **full, authoritative peer list**, not a delta;
- `announce` is **idempotent per node** — re-announcing keeps the original `since` (a heartbeat), a different node
  restamps it (a move);
- `withdraw` removes the local presence and **leaves the channel usable**;
- `close` withdraws and is **idempotent**, and the announcing identity comes from the transport's session, never
  from the caller.

Every one of those is state, not delivery. The exemption had conflated "makes no delivery guarantee" with
"guarantees nothing" — which is close enough to sound right, and wrong. `PresenceTransportContract` now pins all
four against the in-memory hub *and* the real `WebSocketPresenceTransport` over a Jetty endpoint, eight cases each,
with every observation made through a peer's subscription under a bounded wait so neither binding is privileged.
The exemption list is now empty.

The two defects worth naming are the ones the drift self-test injects first, because both leave presence looking
like it works. A transport that publishes **deltas** rather than snapshots breaks every caller doing the
recommended `registry.replace(project, snapshot)` — silently erasing every peer absent from the latest frame. A
transport that **restamps on a heartbeat** turns "ana has been here twenty minutes" into "ana just arrived", every
few seconds, forever. Neither throws; neither shows up as an empty view; both are invisible until someone reads
the timestamps.

### The rule

**An exemption is a hypothesis about a seam, not a fact about it.** The reason written beside a skipped check is
argued once, by someone who has just decided not to do the work, and then it is never revisited — it reads as
settled precisely because it is written down. This one survived exactly as long as it took to read the interface
it excused. Where a guard carries exclusions, treat each as a claim with an owner and an expiry, and re-derive it
from the subject rather than re-reading the justification.

## Sweeping for the other exemptions, and finding the pattern already solved

Having just been wrong about one exemption, the rule was worth spending: which other guards in this repository
carry exclusion lists, and is each entry still true? Grepped for the shapes — `EXEMPT`, `EXCLUDE`, `IGNORE`,
`SKIP`, `KNOWN_`, allowlists — across every test tree. Seven files, four of them real.

Two turned out not to be exclusions at all: `EveryTestClassIsRunTest`'s `SKIP_SUBTREE` is file-walk control, and
`AdrIndexTest`'s `KNOWN_STATUSES` is a vocabulary, not a waiver.

`ModuleBoundaryTest`'s `EXCLUDE_CLIENTKIT` is real and is sound, for a reason worth naming: the excluded scope is
not unchecked, it is checked *elsewhere in the same file*. The client-kit is kept out of the SDK-cut scan because
its `clientkit.server` sub-package would false-positive a `..server..` matcher, and its own boundary is asserted by
`theClientKitDependsOnTheClientTierNotTheServerTier`. An exclusion paired with the rule that covers what it
excludes is not a hole; it is a decomposition.

### The pattern this repository had already worked out

`ClientRouteParityTest` is the one to copy. It splits its list in two — `NOT_APPLICABLE` (a decision) and
`KNOWN_GAPS` (a debt) — asserts both directions, and fails when a recorded gap has been **closed**, with the
reason stated in the failure text: *a debt list that lists paid debts stops being read.*

That is the check the seam canary shipped without. It verified that every exemption names a seam that still
exists, and not that every exemption is still needed — so a seam could gain a contract and keep its waiver, which
is precisely the state that makes the next reader trust a stale note. Added
`noExemptionSurvivesTheContractItSaidWasImpossible`, falsified by exempting `SyncGateway` (which now has a
contract) and watching it go red.

The list is empty today, so the new case asserts nothing yet. That is the moment to add it: a guard written while
the list is empty costs nothing and is written by someone with no entry to defend.

### The rule

**Check an exclusion list in both directions.** "Is every waiver still about a real thing?" and "is every waiver
still needed?" are different questions, and only the second one catches the failure that matters — the entry that
has quietly become false while continuing to excuse the thing it names. A list only checked in the first direction
decays into documentation of a state that no longer holds.

## A question whose premise did not hold, and the tier it was worth running instead

Asked what remained to extend the conformance TCK to "the WC endpoint". The honest answer turned out to be
*nothing*, and establishing that took less work than the extension would have.

Tier WC is a **tier**, not an endpoint. It runs N users in separate Chromium processes against one live server, and
the browser code it drives — `wb.browser.ts`, which WC reuses — builds `new RepositoryEndpoint(t)`. So does the
worker (`mergecore-worker.ts`), so does `client.ts`, and so does the contract's own live binding
(`endpoint-contract.browser.ts`, twice, for two sessions). Every construction site in the tree names the same
class. There is no WC-specific endpoint to hold to a contract, and `run-wc.mjs` constructs no endpoint at all.

That class already has the full treatment: the fake binding under vitest against the testkit's memory server, the
live binding against a real server, one shared `ENDPOINT_CONTRACT` list, and `endpoint-drift.test.ts` — which
includes a floor asserting the list has not been shortened below thirty checks, so the contract cannot be quietly
emptied to make something pass.

### What was actually worth doing

The real gap near the question was not coverage but *evidence*: the live half of all four contract bindings is
gated on a running server, and this session had verified only the ungated surface. So they were run.

| binding | subject | result |
| --- | --- | --- |
| endpoint | production `RepositoryEndpoint`, two sessions, real server | **33/33** |
| gateway | live server routes vs the `vellumServerFetch` double | **27/27** |
| blob | live `transportBlobs` vs `MemoryBlobStore` | **9/9** |
| realtime | real SSE bytes and WebSocket frames vs `MemoryRealtimeServer` | **11/11** |

Eighty, which is the number the verification map pins for this tier — so it reconciles, and the endpoint Tier WC
drives is now measured on this tree rather than assumed.

### The rule

**A request to extend something presupposes the thing exists in the shape implied — check that first.** "Extend the
TCK to X" is a question about X's identity before it is a question about coverage, and here X was a test tier being
mistaken for an implementation. Building the extension would have produced a second contract over the same class,
passing for the same reasons, and looking exactly like progress. The cheapest step is almost always to find where
the subject is constructed and see what it actually is.

## Attachments in Tier WC, and an oracle that only pinned consistency

Asked where WB/WC scenario coverage should widen, and steered toward features with real cross-cutting state.
Measured first: `branch` appears 30 times in the WB runner and twice in WC (both `branch: "trunk"` config);
`blob`, `attach` and `presence` appear **zero times in either tier**. Two whole features with genuine
cross-cutting state, exercised by neither browser torture tier.

Attachments are the clearer of the two, and the reason is worth stating: blob bytes live in a content-addressed
store *beside* the model, not inside it, so every existing WC assertion — convergence, value-equality across
processes, all six operation families — passes exactly the same whether attachments work or not. The tier could
not have noticed them being broken.

Four clauses added to WC, each observed across separate Chromium processes: identical bytes uploaded from two
processes land on one address; the attachment round-trips byte-identically; different content lands on a different
address; and an address nobody filed reads as `null` rather than throwing or inventing bytes. The bytes are
derived from a seed in each browser independently rather than passed between them, so the address they agree on is
a property of the addressing function and not of a value one process handed the other.

### One of the four was vacuous, and the falsification found it

The round-trip clause first read: every process's download equals process 0's download. Corrupting a byte on
every read left it **green**, because all processes then corrupted identically and still agreed with each other.
It asserted consistency between replicas and called it fidelity to the uploaded bytes.

Fixed by deriving the expected bytes a second time, in the Node runner, from the same seed — an independent
derivation rather than a comparison against the subject. The corruption then fails it. Three of the four clauses
falsified on the first attempt; this is the one that did not, and nothing in how it read gave that away.

### And the falsification harness lied twice before it worked

The first falsification sweep printed four blank results. Every run had exited immediately: the script `cd`-ed
into `e2e/` and then invoked `node vellum-client-web/e2e/run-wc.mjs`, a repo-relative path that does not exist
from there — and the `grep` filtering for PASS/FAIL swallowed the error. Four "no failures found" results that
were four crashed processes.

That is the third time this session a filtered command has reported an absence that was really a misfire, so the
grep now falls back to printing the exit code and the last line whenever no assertion lines match.

### The rules

**A cross-replica agreement check is not a fidelity check.** "All replicas hold the same value" and "the value is
the one that was written" are different claims, and a defect applied uniformly satisfies the first while breaking
the second. Compare against something derived independently of the subject — recomputed, not read back.

**State the fallback when a filter finds nothing.** A pipeline that prints only matching lines cannot distinguish
"the run passed" from "the run never happened", and the second is far more common while a harness is new. Print
the exit code and a tail on no-match, always.

## Presence in WC, blocked on the harness proxy — and the identity the tier did not have

Tier WC calls itself "the true multi-user soak". Adding presence to it required distinct identities, which is when
the tier's central claim turned out to be weaker than its prose: **every actor logged in as `e2e`**. "N users" meant
N sessions of one account. Convergence between them was real; the multi-user part was not.

That is fixed and verified: one seeded account per browser process, the owner granting the rest WRITER, and the
existing convergence and attachment checks all still pass — so two genuinely different users now contend, which is
what the tier claimed all along.

### The presence scenario does not pass, and is not committed as if it did

Primitives are in place (`presenceOpen`/`presenceAnnounce`/`presencePeers`/`presenceClose`, plus an ACL `grant`),
they typecheck, and the scenario is written. It fails, and the diagnostics say why:

```
PRESDEBUG views=[[],[]]
PRESDIAG 0 ["status:connecting","status:reconnecting", … ×11]
```

The socket never opens. Narrowing, without guessing:

- **Not the server config.** `run-realtime-contract.mjs` passes 11/11 over real WebSocket frames with exactly the
  env WC now sets — `VELLUM_PRESENCE_ENABLED`, `VELLUM_EVENTS_ENABLED`, two seeded users.
- **Not a missing proxy feature.** `startProxy` does forward upgrades, and the block that does it carries a comment
  explaining it was added precisely because a tier's presence checks failed without it.
- **But no passing tier drives presence through the proxy.** The realtime contract has the server serve its own
  page (`VELLUM_UI_DIR`) and so has no proxy in the path. WC is the first tier that would, and it does not work.

So the upgrade-forwarding code exists, is documented as fixing this exact failure, and is exercised by nothing.
That is the shape this ledger keeps finding: a guard or a capability that was added for a reason, and then never
had a passing test walk through it.

The scenario was removed rather than left failing or quietly weakened to something that passes. What is committed
is the part that is true: distinct identities, and the primitives staged for the follow-up. A stale doc comment
claiming the proxy "cannot carry" a WebSocket was corrected — it can, in code; what is unproven is whether it
works.

### The rule

**A capability with no passing caller is a claim, not a feature.** Upgrade forwarding was written, commented, and
justified by a real failure — and every tier that needed it routed around it instead, so nothing ever proved it
works. Code added to fix a problem, in a path the fix's own motivating case then avoided, is exactly as unverified
as code nobody wrote. Ask what currently exercises a capability before relying on it; "it is implemented" and "it
is known to work" are different claims.

## The presence blocker was not where anyone looked, including me

The previous entry located the WC presence failure at the harness proxy and filed a rule about it. The location
was wrong. The rule survives — for a different reason than the one given.

### What it actually was

Three measurements, ten minutes, no reading of proxy internals:

| path | result |
| --- | --- |
| Node client → proxy → server | **OPEN** |
| Chromium → **server directly**, no proxy at all | 403 on the handshake |
| Chromium → proxy → server | 403 on the handshake |

The middle row settles it. A Chromium socket with nothing between it and the server is refused exactly like one
through the proxy, so whatever differs, it is not the proxy. What differs is the *client*: a browser always sends
`Origin` on a WebSocket upgrade, and `PresenceWebSocketServlet` refuses an upgrade whose `Origin` is neither
same-origin nor in `VELLUM_ALLOWED_ORIGINS` — anti-CSWSH, deliberate, documented, and correct. A Node client sends
no `Origin` and sails through. The harness proxy serves the page on its own origin and forwards the API upstream,
so from the server's point of view every browser in every proxied tier is cross-origin; no tier had ever set the
allowlist, because nothing but a WebSocket upgrade cares.

The fix is one line of environment, and it is the *production* mechanism rather than a test-only accommodation:
`runHarness` claims the proxy's port before starting the server (the allowlist is read once, at startup) and passes
that origin as `VELLUM_ALLOWED_ORIGINS`. The proxy deliberately does **not** rewrite `Origin` to fake same-origin,
which would also have opened the socket — and would have left the harness permanently unable to observe that check.
Tier WC is now the first passing caller of the cross-origin allowlist as well as of upgrade forwarding.

### The misdiagnosis is the interesting part

Everything in the previous entry was *true*: upgrade forwarding really had no passing caller, the realtime contract
really does route around the proxy, the symptom really was a connect/reconnect loop. From those true facts I
concluded the proxy was "the one thing between them and a working scenario". It was not between them at all.

The specific error: I had the asymmetry — works from Node, fails from Chromium — and read it as a fact about the
thing in the middle. It is a fact about the two clients. When one client succeeds and another fails against the
same server, the difference is in what the clients send; the component they share is the least likely suspect,
not the most. And the decisive experiment was cheaper than the reasoning: aim the failing client straight at the
server. If it still fails, everything downstream of that client is exonerated in one measurement.

### What Tier WC now covers

Five presence clauses, each falsified by breaking one thing and confirming that clause and no other went red:

| falsification | clause that caught it |
| --- | --- |
| allowlist entry replaced with a bogus origin | every process sees all N peers |
| one process never announces | every process sees all N peers |
| every process announces the *same* node | each peer is attributed to its own announcer, at its own node |
| `withdraw` never sent | a withdrawing process disappears from the others' views |
| the leaver never rejoins before the kill | the rejoin (anti-vacuity) clause |
| the browser process is never killed | a killed process disappears from the others' views |

The last is the one only this tier can stage: a Chromium process is closed outright, so its presence socket dies
with no withdraw frame, and the peer is dropped only if the server reacts to the socket closing rather than to a
message. The rejoin clause exists because without it the kill check would pass against a peer that was already
gone — the withdraw two steps earlier had removed it.

### The rules

**When two clients disagree about the same server, suspect the clients before what sits between them.** An
asymmetry is evidence about the endpoints that differ, not about the shared path. Aim the failing client directly
at the target and delete the middle from the question.

**A test harness must not paper over a check it wants to pass.** Rewriting `Origin` would have got the socket
open in one line, and made every future run blind to the origin check. Satisfying a guard legitimately is a test;
disabling it in the harness is a hole shaped exactly like the guard.

## Every convergence check in the project ran on trunk

Tier WC now also contends on a branch. The gap was easy to miss because nothing was missing: WA's oracles, WB's
soak, WC's cross-process convergence and the whole live E2E all exercise checkout → diverge → contend → drain
properly. All of them do it on `trunk`. A rebase path that assumed the default branch had nowhere to fail.

WC is the right tier for the missing half, and it is worth being precise about why it is **not** a port of WB's
the `branch-isolation` check. That check is about a project's OPFS pending log, IndexedDB snapshot slot and Web Lock all being named
from the branch as well as the project; it needs two branches inside *one* browser, because that is where the
names collide. In WC every process has its own storage, so there is nothing to collide and a port would test
strictly less. What WC adds is the other half: branch isolation on the *server*, under genuinely concurrent
clients — N processes open a second workspace on `feature`, diverge across all eleven families, contend, drain, and
must converge on the branch while trunk's head and every process's still-open trunk workspace stay untouched.

### Two falsifications that did not work, and what each taught

Seven clauses, seven injected defects. Five went red immediately. The other two are the useful ones.

**A defect caught by somebody else's guard.** To break "none of the branch traffic moved trunk's head" I opened
the second workspace on `trunk` instead of `feature` — same project, same process. The run aborted before any
clause could speak:

```
WorkspaceBusyError: workspace "vellum-pending-wc-proj" is already open in another tab or worker
  (its durable log is single-writer)
```

That is WB's check-D property firing unprompted, in a different tier, against a defect nobody aimed at it. Pleasant,
and it does not falsify the clause I was aiming at — a defect intercepted upstream leaves the downstream check
exactly as unproven as before.

**A defect that changed no behaviour.** The second attempt moved the branch *commit* to the trunk workspace but
left the *edit* on the branch workspace. Trunk's head did not move, so the clause passed — correctly. With an
empty pending log `commitWithRebase` is a no-op; the patch changed the source and not the system. Moving the edit
as well moved trunk's head and turned the clause red.

### The rule

**A falsification has to change behaviour, not source.** A patch that edits the right line can still leave the
run doing exactly what it did before — a commit with nothing to commit, a listener nothing notifies, a branch
nobody writes to. Before believing "not caught", confirm the injected defect actually altered what the system
did; and before believing "caught", confirm the failure is the clause speaking rather than an unrelated guard
tripping first. Both mistakes read identically in a summary line.

## "Needs a display" was never tested

The RCP workbench tests — 76 tests across 39 classes, the largest single block in the tree — sat in the
verification map as the tier nobody here had run, because SWTBot drives a real workbench and needs a display. That
is a true fact about the tests and it was silently doing duty as a false one about this environment. `xvfb-run`
has been on the PATH the whole time. The tier came up green on the first attempt, in under three minutes.

Tallied both ways, as the map requires: three test modules reporting 6 + 67 + 3 = 76, and per-class `-- in` lines
summing to 76 across 39 distinct classes. Zero skipped anywhere — worth checking specifically, because a suite
full of `assumeTrue` guards standing themselves down is the way this kind of green goes hollow.

Then the part that makes it a measurement rather than a hopeful anecdote. One menu label in
`com.vellum.workbench.ui/plugin.xml` was renamed `Update…` → `Refresh…`, and the tier went red — two independent
tests in two classes, failing on a real SWT widget lookup (`WidgetNotFound … mnemonic 'Update?'`) after a real
30-second product launch. It is not a suite that passes because nothing reaches the workbench.

### The near-miss

The first falsification attempt asserted the patched string appeared **twice** in `plugin.xml`. It appears once.
The patch aborted, and the build that ran afterwards was an unmodified tree reporting `BUILD SUCCESS` — which is
character-for-character what a suite that missed the defect would have printed. The `assert` in the patch script
is the only reason that was caught, and it was there because a rule about exactly this had been written into this
ledger an hour earlier. The rule got a chance to earn its keep faster than expected.

### The rule

**An environmental blocker is a claim about the environment, and decays like any other.** "Needs a display",
"needs a server", "needs credentials" describe a *requirement*; whether it is unmet here is a separate fact,
usually recorded once and never rechecked, and often cheap to test — one command. Before carrying a tier as
unrunnable, try running it. The cost of being wrong is asymmetric: an unnecessary attempt costs minutes, while a
mistaken blocker retires a whole tier from verification indefinitely and looks like diligence while doing it.

## Running the soaks, and two ways I fooled myself doing it

The three browser torture soaks had a result recorded for none of them. Running them was meant to be routine. It
produced one substantive finding about the tiers and two about my own instrumentation, and the second kind is
worth more.

### The finding: the cost premise was never measured

Every one of these tiers is gated on a person choosing to run it, and the reason on record is cost — "minutes to
tens of minutes". Measured, twice each, on a warm tree with the prerequisites already built:

| tier | scenarios / checks | wall |
| --- | --- | --- |
| WA base | 19 scenarios | 6 s |
| WA soak | 59 scenarios | 36 s |
| WB soak | 43 checks | 8 s |
| WC soak | 22 checks, 3 Chromium processes | 6 s |

All green: WA 59/59 with 62 PASS / 0 FAIL, WB 43/43, WC 22/22. Each reconciles arithmetically rather than by
trusting a summary line — WA's 19 base specs plus 40 soak specs, WB's 43 minus its 34-check fast path leaving
exactly the 9 `SOAK:` clauses, WC running three distinct identities with the *third* as the presence leaver.

The whole soak set costs under a minute. That does not decide whether to un-gate them — but it retires the stated
reason for gating them, which had been carried, unexamined, in the one document whose job is to record what has
actually been run.

### The first way I fooled myself: a stale log read as a fresh one

I chained the browser tiers behind WA with `until ! pgrep -f "wa-harness.mjs --soak"; do sleep 5; done`. The
waiting shell's own command line **contains that string**, so `pgrep` matched the waiter itself and the loop could
never exit. WB and WC never started. The log paths I then read still held the previous session's files, ten hours
old, and I reported their contents as this session's results.

What caught it was not diligence about freshness. It was that WC's stale log said `5/5` while I knew WC now
reports `22/22` — an unrelated inconsistency. Had that number happened to match, as WB's `43/43` did, nothing
would have surfaced. The fix is structural rather than attentional: runs now write into a directory named for
their start time, and each log carries its own start and end timestamps, so a stale file cannot masquerade as a
fresh one no matter how plausible its contents.

### The second: I discarded the evidence that would have shown the measurement failed

Separately, I tried to derive WA's base scenario count with
`node torture/wa-harness.mjs 2>/dev/null | grep -c …` and got `0`. The command ran from the wrong directory; the
module-not-found went to `/dev/null`, and `grep -c` over empty input answered `0` — a plausible-looking number
produced by a run that never happened. I set it aside as unexplained rather than reporting it, which was right,
but the honest count (19) needed a second run with stderr kept.

Both mistakes have one shape. A measurement can fail to happen at all, and the difference between "it ran and the
answer is zero" and "it never ran" lives entirely in the channel I suppressed — stderr in one case, the file's
timestamp in the other.

### The rule

**Never suppress the channel that distinguishes "measured zero" from "did not measure".** `2>/dev/null` on a
command whose output you are about to count, an mtime you never look at, an exit code you do not check: each
turns a failed measurement into a confident wrong number rather than an error. And when a harness waits on a
pattern, make sure the pattern cannot match the waiter — a self-matching `pgrep` waits forever while looking
exactly like patience.

## Ungating WB and WC, and a guard that could not see its own defect

With the cost measured, Tiers WB and WC now run on every pull request (`.github/workflows/browser-e2e.yml`, named
`browser-torture.yml` when first added, before the conformance bindings joined it).
The decision was easy once the premise was checked — 8 s and 6 s against an estimate of "minutes to tens of
minutes" — but putting a tier under CI is not the same as running it by hand, and the difference produced the
work worth recording.

### What changes when nobody is watching the output

Run by hand, `43/43 checks pass` is read by a person who knows roughly what the number should be. Run in CI, the
number is read by nobody; only the exit code matters. Both runners printed `${checks.length}/${checks.length}`
and exited 0 — so a truncated list, or a `--soak` that silently failed to take effect, would report a *shorter*
green and pass. The sibling contract runners have had an anti-vacuity floor for exactly this reason; these two
did not, and it had never mattered because a human was always looking.

The prerequisites work in the opposite direction and needed no change: both tiers self-skip with exit code 2 when
an artifact is missing, and in CI a non-zero exit is a failure. That is the right behaviour here — the workflow
builds those artifacts two steps earlier, so a skip means the build did not produce them, which is precisely the
state a green must not describe.

### The guard I wrote first was worthless

```js
const MINIMUM = SOAK ? 43 : 34;   // the first attempt
```

Falsified by forcing `SOAK` false: the run dropped the nine soak clauses **and** lowered the floor to 34, and
passed. The guard read the same flag the defect corrupts, so the defect moved the goalposts with it. The fix is to
key the floor on the *request* rather than on the parsed state:

```js
const MINIMUM = process.argv.includes("--soak") ? 43 : 34;
```

which fails with `only 34 checks ran, expected at least 43`. Tier WC's soak guard had the identical flaw —
`if (SOAK && users < 3)` is skipped entirely by a false `SOAK` — and the identical fix. Note that the two defects
this now catches are indistinguishable at the point of measurement: `SOAK` computed wrongly, and the soak block
failing to add its clauses, both yield 34 checks with `--soak` on the command line. One guard, both defects.

### The four contract bindings followed, and needed nothing

Ungating the conformance bindings a step later was a one-line-per-tier change, and the contrast with WB and WC is
the point. Those four already had the apparatus: a `MINIMUM` floor *and* an equality between the number of checks
the contract declares and the number that ran, so a testkit dist carrying a shorter list fails rather than
reporting a smaller green. They were written that way because a stale testkit had once produced exactly that.

So the tiers that had been run only by hand were the ones missing the guard that unattended running requires, and
the tiers that already had it were the ones whose failure mode had bitten someone. Nothing about being a
"contract" made the difference — being burned did. Measured while ungating: endpoint 15 s, gateway 6 s, blob 5 s,
realtime 5 s, and all four still green through the workflow's exact `npm run` invocations.

### The rule

**A guard must not read the state it is guarding.** Compare what was *asked for* against what was *done*, taking
the two from independent places — argv against the assembled check list, the requested actor count against the
actors that reported. A guard derived from the same variable as the behaviour under test is a tautology that
looks like a check, and it fails exactly when it is needed: the defect that corrupts the variable corrupts the
guard in the same motion.

## The parity gates had no floor under the corpus

The merge-parity gates now run per-PR (`.github/workflows/merge-parity.yml`) — 21 s to build the engine bundle,
about 2 s for all five runners. They are the only thing standing between "the Java engine is correct", which the
reactor gates, and "the engine users actually run in a browser is correct": a transpile-level divergence is
invisible to every Java test and every vitest suite.

Ungating them needed one change, and it was the same shape as Tier WB's, one level further down.

### The subject of the gate was unguarded

Four of the five runners are driven by `loadFixtures()`, which read a directory and returned whatever `.json` it
found. Each then reports `${fixtures.length}/${fixtures.length}` and exits 0. So an emptied corpus — a moved
path, a changed filter, a bad merge — does not fail these gates. It makes all four print a tick over nothing.
For a gate whose entire subject *is* the corpus, that is the worst available outcome, and it is exactly what an
unattended run cannot notice.

A count floor alone would have been the weaker fix, and the corpus shows why. Its history includes two separate
pieces of work whose whole purpose was breadth — one broadening it across delete/convergence/multi-attribute, the
other existing solely to close the `featureMap` gap. A corpus that silently lost every `featureMap` fixture while
gaining two `attribute` ones passes any count. So `loadFixtures()` now asserts both: at least 19 fixtures, **and**
that the corpus still spans all six operation families, derived by walking each fixture's change packages for
`op` values. It lives at the one choke point all four runners share rather than four times over.

Both clauses were falsified. Cutting the corpus to five: `merge-parity corpus has 5 fixtures, expected at least
19`. Deleting every `featureMap` fixture and padding back to nineteen with copies of an attribute one — so the
count guard is satisfied and only the family guard can speak: `no longer spans every operation family — missing:
featureMap`.

### The rule

**Guard the corpus, not just the run over it.** A data-driven gate has two failure modes and they look nothing
alike: the run disagrees with the data, which every such gate checks, and the data stops being worth agreeing
with, which is usually checked by nobody. Ask what the fixtures are *for* — the property they were assembled to
cover — and assert that property of the corpus itself. A count is the weakest form of it and is satisfied by
padding.

## Tier WA, and the guard its own family assertion already was

Tier WA now runs per-PR in `transpiled-engine` — the `--soak` run (59 seeded scenarios, ~30 s) and the replay +
shrink self-test (1 s). It joined the merge-parity gates rather than getting a workflow of its own because the
prerequisites are identical: a JDK to build the engine bundle, and Node. No server, no browser, no npm install.

Its case for gating is the one the verification map had been recording *against* it. The map said WA's deep
oracles "overlap what the Maven reactor already gates", and they do — but not in substrate. The reactor proves
serial replay, reverse-cancellation, INV-1, the algebra axiom and detector self-agreement of the **Java** engine.
WA proves them of the **transpiled** one, over the browser client's own store and sync-loop code. Neither
subsumes the other, and the overlap was being read as redundancy.

### One gap, and one guard that was already there

The `--soak` hazard was Tier WB's exactly: 19 base specs run without the flag, so a `--soak` that failed to take
effect would report `19/19 scenarios converged ✓` and exit 0. Same fix, keyed on argv rather than on the parsed
`soak` variable, for the reason WB's first attempt failed.

The more interesting half is what did **not** need fixing. Everywhere else this session an empty corpus or an
empty check list was a silent green; here it is not, because WA already asserts *every op family reached the
oracles* across the suite, and an empty spec list commits no families at all. Falsifying it — stubbing
`specs.push` to a no-op — the family assertion fires on its own:

```
FAIL  every op family reached the oracles  (never committed: attribute, createDelete, featureMap, …)
```

That assertion was not written as an anti-vacuity guard. It was written because the generator had quietly been
emitting four families of six while the oracles claimed no such qualifier. It happens to be immune to the empty
case as a side effect of asserting something true about the *content* of the run rather than its size.

### The rule

**A guard on what the run contained outranks a guard on how much it ran.** Content-shaped assertions — every
family reached the oracles, every seam has a contract, the corpus spans all six — subsume the count they imply,
and stay meaningful when someone pads the count. Where both are cheap, keep both; where you can only have one,
take the one that names what had to be true.

### The shrinker, too

`--selftest-shrink` is now gated as well, at 1 s. It plants a known finding-#1 fault, confirms the full plan
fails, shrinks it, and requires the minimal plan to still fail and two shrinks to agree. It is worth the second:
the shrinker is reached only when something has already gone wrong, which is the worst moment to discover the
tool is broken. A debugging aid with no passing self-test is a claim, not a tool.

## The last two tiers, and a skip that meant the opposite of what it said

The SPA-through-the-UI exercises and the starter-template verification are now gated, which empties the
"runs only when a person remembers" table down to the RCP tier. Both needed real work first, and the SPA one was
the most dangerous thing found in this whole sweep.

### A skip that reported success

All five SPA runners defined `const SKIP = 0`, against `harness.mjs`'s `SKIP = 2`. Six skip sites each: no JDK,
no server dist, no engine bundle, no SPA `node_modules` — and two more that were not prerequisite checks at all:

```js
if (build.status !== 0) {
  console.log(build.stdout ?? "", build.stderr ?? "");
  skip("SPA build failed (see output above)");         // exit 0
}
if (!existsSync(join(SPA_DIST, "engine")) || readdirSync(...).length === 0) {
  skip("SPA build produced no dist/engine/ bundles");  // exit 0
}
```

**A build failure exited zero.** That is wrong under CI and it was wrong by hand too: a failed build is a defect,
not an absent prerequisite, and the difference is exactly the one a skip exists to draw. These two now fail.

The prerequisite skips became exit 2, matching the convention the sibling tiers already used — a human reads the
`SKIP:` line and never looks at the code, while CI reads only the code. Under the new workflow a skip is
necessarily a failure anyway: the steps above it build everything these tiers need, so a skip means the build did
not produce what it claims to.

### The guard they had routed around

Replacing the three hand-rolled existence checks with `requirePrereqs()` — the shared guard the other live tiers
call — also brought the **freshness** check these five never had. Falsified by touching a server source: they now
fail with `STALE: the server dist is older than its sources` where previously they would have run happily against
a stale dist and reported a confident green about a tree that was not the one in front of you.

This is the third time in this ledger that a tier opting out of shared scaffolding silently lost something
unrelated to its reason for opting out. The realtime contract lost `requirePrereqs` by not calling `runHarness`;
these five lost it by rolling their own checks. Neither had a reason to want that.

### The starter verification

Cleaner: it already exited 1 on missing prerequisites. It needed only the anti-vacuity floor — 12 checks, three
frameworks × four — because it reports `${checks.length}/${checks.length}` like everything else here. Falsified
by deleting the `vue` entry from `FRAMEWORKS`: `only 8 checks ran, expected at least 12 (2 frameworks × 4)`.

That falsification took two attempts. The first patched `verify.mjs`, where `FRAMEWORKS` is *imported*, not
defined — so it changed nothing and the run reported `12/12 ✓`. The assert in the patch script caught it. Same
trap as the RCP menu-label attempt, and the same reason it was caught.

### The rule

**A skip code is an interface, and `0` is the wrong one.** "Skip" and "pass" are different claims that a zero
exit cannot distinguish, and every consumer that is not a human reading prose gets the wrong one. Reserve zero
for *this ran and was fine*; give a skip its own code. And keep the category honest: a build that fails, a
dependency that errors, a fixture that will not load — none of those is a skip, however conveniently the skip
path is already there.

## The last tier, and the gate that could never have run

Gating the RCP workbench tests empties the verification map's "runs only when a person remembers" table. The
tests themselves were the easy part — `xvfb-run` had already been proven days earlier. The finding was next to
them.

### The authoritative check had never run

`rcp-resolve` describes its Tycho step as "the ONLY complete check". Before it, a step installs the Vellum SDK
jars into the local repository, because the RCP bundles resolve them from there rather than from the reactor. It
installed `-pl repository-clientkit-emf,repository-clientkit-samples -am`.

`repository-rcp`'s own `require-fresh-vellum-jars` guard names **five** modules — core, client, **server**,
clientkit, clientkit-emf — and fails `validate` if any is missing or stale. `repository-server` is not in that
`-am` closure. Confirmed by asking Maven for the reactor list, and then by removing `repository-server` from a
local repository and running the workflow's exact command:

```
repository-server is newer in the working tree than the jar installed in the local repository, or was never
installed. The RCP bundles resolve it from there, not from the reactor, so this build would test the installed
copy and pass.
```

On any runner without a previously-installed jar, that fails at `validate` — before the resolve the workflow
calls authoritative ever begins. The guard is well-written and its message is exactly right; nothing was wrong
with the check. What was wrong is that the job feeding it had a shorter module list than the guard required, and
those two lists had no relationship to each other except that someone kept them in step once.

I found it only because a *previous* falsification in this session had touched a server source, so the guard
fired locally on a mismatch that CI would have hit on a cold cache from the beginning.

### What it means that nobody noticed

This is the second time this session that a gate turned out not to run. The first was benign in comparison — a
tier nobody had tried. This one is a workflow that exists, is documented as authoritative, is wired to pull
requests, and could not have got past `validate`. Either it has been failing on every PR and the red was read as
noise, or it has been passing on a warm cache carrying a jar no step installs, which is worse: a green whose
correctness depends on a cache.

The fix is to install what the guard names, and to say in the workflow *why* the list is what it is, so the next
edit has a chance of keeping them in step.

### The rule

**Two lists that must agree will not, unless one is derived from the other or something checks.** A guard naming
five modules and a build step naming two is a bug with a latency measured in months: nothing connects them, and
the failure surfaces only in the environment nobody develops in. When you cannot derive one from the other, at
minimum make each name the other, so the next person editing either can see what they are about to break.

## Which tests should be evaluated this way next

The sweep looked for one shape — an assertion over a discovered set. **All five tiers have now been probed** and
are recorded below as results rather than as a backlog. Seventeen guards, runners and assertions have been proven
to pass in a state that could not support their claim; all seventeen are fixed and every fix has been falsified.
Tier 5 also measured the selection rule itself: of the four criteria that could be decided mechanically, one
carries the signal and three are qualifiers on it. The fifth could not be decided as written and has been
reworded so the next scan can measure it rather than proxy it.

### Tier 1 — proven, and fixed

| Guard | Probe | Before |
| --- | --- | --- |
| `EverySeamHasAContractTest` | discovery suffix narrowed to match no file | passed 3/3 |
| `EveryTestClassIsRunTest` | `src` added to the prune list | passed 1/1 |

### Tier 2 — probed. Eleven candidates, four defects, and a prediction that was wrong

All eleven have now been probed: the corpus was emptied at its discovery site, the guard was run, and a pass was
recorded as vacuity. Where a candidate turned out to have no discovered corpus at all, it was falsified against
its production subject instead. Each defect found was fixed, and each fix was then falsified in turn.

| Guard | Probe | Result |
| --- | --- | --- |
| `CitationStyleTest` | `docs/design` walk narrowed to a suffix no file has | **vacuous** — passed 2/2 on zero notes |
| `ContainerBuildTest` | `.dockerignore` parse made to recognise no line | **vacuous** — passed 5/5 on zero rules |
| `DocLinksTest` | `docs/` walk narrowed to a suffix no file has | **vacuous in part** — passed 5/5 with 103 of ~115 documents gone |
| `ReflectiveEditorAdapterFactoryTest` | `ResourceItemProviderAdapterFactory` deleted from the production constructor | **cannot fail** — passed 2/2 with the defect it documents reinstated |
| `RenderedTwinsTest` | (a) `rendered/` listing emptied, (b) `rendered.lock` rows emptied | sound — 2 and 3 failures respectively |
| `AdrIndexTest` | `docs/adr` walk narrowed to match no file | sound — the index/disk set equality fires |
| `ClientRouteParityTest` | `vellum-client-web/src` walk narrowed to match no file | sound — floor names `0 route(s) … expected at least 20` |
| `SpecCitationTest` | repo-wide `.java` walk narrowed to match no file | sound — `found 0` |
| `SpecNamesTest` | repo-wide `.java` walk narrowed to match no file | sound — `found 0` |
| `SourceIsTextTest` | `/src/` added to the prune list | sound — `found 411 files` against a floor of 500 |
| `MetamodelStoreTest` | `EcoreUtil.resolveAll` removed from `MetamodelStore.register` | sound — names the uncopied sibling |

**The nomination in the previous version of this section was wrong, and the way it was wrong is the finding.**
`RenderedTwinsTest` was named as most likely vacuous and the one to do first, on the grounds that it had no size
assertion. It has no size assertion and it is sound anyway, because its two sides are independently derived — a
directory listing and a lock file — so emptying either makes them disagree. It also carries a hardcoded anchor
(`aSourceThatMovedIsReportedAgainstItsPage` asserts `vellum-sdk.html` is *in* the lock), which fails on an empty
corpus without anything having been designed to. The same structure acquits `AdrIndexTest`.

So *"has a count assertion"* is a poor predictor in both directions. Three of the four defects were in guards that
looked adequately floored:

- **A floor over an aggregate does not guard the parts.** `DocLinksTest` builds its document list from two
  independent walks — `docs/` and the module READMEs — and floors only the second. The floor made the first
  *look* guarded, since the total could never reach zero; but the module READMEs are a dozen files, `docs/` is a
  hundred, and every defect the test was written for (60 broken links, 5 rotted anchors) lived in the hundred.
  Emptying the `docs/` half left it passing 5/5. Each independently-walked half needs its own floor.
- **A guard that retypes the fix cannot notice the fix being removed.** `ReflectiveEditorAdapterFactoryTest` is
  not a discovery guard at all — the sweep put it on this list by shape, and that was a misclassification. It
  reproduces the "Failed to create the part's controls" crash and pins the fix, but it *constructs its own*
  `ComposedAdapterFactory` in the test body, so it demonstrates EMF's behaviour rather than
  `VellumEmfEditingSession`'s wiring. Deleting the `ResourceItemProviderAdapterFactory` line from that
  constructor — the exact shipped defect — left it green. This is the vacuity lesson in a different costume:
  **two sides derived from one place**. The fix is a new case in `VellumEmfEditingSessionSmokeTest`, which
  already builds the production session headlessly and now adapts the resource through *its* factory; it fails
  on the injected defect naming the missing factory.
- `CitationStyleTest` and `ContainerBuildTest` were the two straightforward ones, and both now carry a count
  floor *and* a content assertion — the exempt notes must be found by the walk; `.dockerignore` must still
  exclude `.git` and `**/target`. Both halves were falsified separately, the content half with the count held
  above its floor, so the padding case is measured rather than assumed.

`MetamodelStoreTest`, the other misclassified entry, has no discovered corpus either — it builds fixtures under
`@TempDir`. It was falsified against `MetamodelStore` instead and is sound.

Running cost of the whole exercise: about twenty minutes of machine time.

### Tier 3 — probed. Nine for nine, and one of them was not running at all

Nine live runners printed `${checks.length}/${checks.length} checks pass` and exited 0 with no minimum. The probe
truncates each runner's check list to a single entry where the list is built, then runs it. **All nine printed
`1/1 checks pass ✓` and exited 0** — and each still printed its full success paragraph, which is a fixed string
claiming everything the exercise covers. That is worse than the torture-tier case the floors were first written
for: there, a shorter green was a smaller number; here it is a smaller number under an unchanged claim.

Baseline counts, and the cost of the whole tier:

| Runner | Checks | Time | In CI before this? |
| --- | --- | --- | --- |
| `run-live-loop` | 19 | 4.3 s | **no** |
| `run-tags` | 7 | 20.8 s | **no** |
| `run-adapters-live` | 10 | 4.5 s | **no** |
| `run-adapters-online` | 6 | 3.7 s | **no** |
| `run-spa-live` | 2 | 7.7 s | yes |
| `run-spa-server-ui` | 4 | 4.1 s | yes |
| `run-spa-two-client` | 5 | 4.9 s | yes |
| `run-spa-conflict` | 5 | 34.4 s | yes |
| `run-spa-presence` | 4 | 3.6 s | yes |

All nine now carry a `MINIMUM` keyed to the count above, and every floor was falsified with the same truncation.

**The finding that was not in the hypothesis: four of the nine ran in no workflow at all.** `npm test`,
`test:tags`, `test:adapters` and `test:adapters:online` had no step in any of the seven workflows. They were not
gated on cost or on a flag — nothing invoked them. They surfaced only because the probe needed to know what
reads their output, and the answer was nobody. This is the third gate-that-cannot-run in this ledger, after the
tag-gated image build and `rcp-resolve`'s truncated install list, and it is the cheapest of the three to have
found earlier: it is visible in a grep.

It also has a consequence beyond the count. The two adapter exercises are the **only** real-browser coverage the
Svelte and Vue bindings have — React's equivalent is the SPA set — so two of the three shipped framework
bindings were proven in Node against fakes only, while the third had five browser exercises. Both are now gated,
with an install step for their two dependency trees added alongside, because those runners exit 2 without them
and 2 is a CI failure by design.

**A correction this forces.** `verification-map.md` said "what runs only when a person remembers: **nothing**".
That was written during the ungating sweep and it was false when written — these four were already missing. The
sweep was organised by *tier*, and these four have no tier name, so nothing in it would ever have reached them.
Corrected there, with the general form of the mistake recorded: **an inventory is a claim about a set, and this
one is maintained by hand.** Nothing derives it from `package.json`'s scripts and the workflows' steps.

**Two honest limits of the fix.** `run-spa-live` has only two checks, so its floor of 2 is nearly worthless as a
number — though the count understates it, because that exercise's Playwright `waitFor` calls are load-bearing
assertions that throw rather than being counted. And a floor is the weak form throughout: it is satisfied by
padding, and unlike the merge-parity corpus these lists have no content property to assert instead.

### Tier 4 — probed. The gates open, the contents can fail, and one of them had never run anywhere

Two questions, asked separately. **Does the gate open?** — enable it and check the tests execute rather than
skip, reconciling against the recorded skip tally. **Can the contents fail?** — inject a production defect each
gate claims to catch and confirm it goes red for that reason.

| Gate | Enabled by | Skips when closed | Runs when open | Time |
| --- | --- | --- | --- | --- |
| bench | `-Dvellum.bench=true` | 13 + 1 = **14** | 14/14, 0 skipped | 2 m 25 s |
| torture | `-Dvellum.torture=true` | **11** of 24 | 24/24, 0 skipped | 5 m 34 s |
| Postgres | `POSTGRES_URL` + `-Ppostgres-it` | **5** | 5/5, 0 skipped | **4.9 s** |

All three tallies reconcile with the 30 skips the reactor reports (14 + 11 + 5). Every gate opens; nothing is
stuck shut. `HttpTortureTest` at 4 m 22 s is the first thing in this entire audit that is genuinely expensive.

**Falsifications — all three gates catch what they claim.**

- **Postgres.** The ACL upsert is deliberately vendor-neutral (delete-then-insert, with a comment saying so).
  Replacing it with H2's `MERGE INTO acl KEY(project_id, username) VALUES (?,?,?)` — the shortcut a developer
  working against H2 naturally reaches for — leaves `JdbcAclStoreTest` and `JdbcAclStorePersistenceTest` passing
  **6/6**, and fails the Postgres gate with `PSQLException: syntax error`. That is the tier's whole justification,
  demonstrated rather than argued: nothing else in the repository can see that class of defect.
  <br>A first attempt at this used `SELECT DISTINCT … FOR UPDATE`, on the assumption H2 tolerates it. H2 rejects
  it too, and the H2 suite went red — so the experiment proved nothing about dialect divergence and had to be
  replaced. **A falsification aimed at a difference has to be checked against both sides.**
- **Torture.** Removing the Phase-2 normalization from `Merger` (`MergeRerecord.normalizeAndApply` → a bare
  apply) fails `TortureContentionTest` 4/5, naming `failed to converge for seed=1`.
- **Bench.** Patching `BoundedSnapshotCache.put` to admit nothing fails `SnapshotCacheBenchmarkTest` on
  `resolving one head repeatedly should be almost all hits`, with the printed hit ratio at 0.00.

**Two findings.**

**The Postgres gate has never run in CI.** It has been run by hand — the verification map records a 5/5 against
PostgreSQL 16.13 — but no workflow sets `POSTGRES_URL`, so nothing has ever exercised it on a commit. The tier is
documented as the only check on dialect-sensitive SQL (the audit log's identity sequence, the job store's and
quota's `SELECT … FOR UPDATE`, the ACL and session upserts), and it costs 4.9 seconds against a service
container. Unlike the three gates-that-could-not-run recorded above, this one was never broken; it was simply
never switched on, and its opt-in was self-justifying, because a gate nobody opens is also a gate nobody notices
is shut. Now gated in `supply-chain.yml` with a `postgres:16` service.

> **And the job that switched it on could not run either.** Its own `mvn` line passed
> `-DfailIfNoSpecifiedTests=false`. Surefire 3 reads `-Dsurefire.failIfNoSpecifiedTests`; the unprefixed name relaxes
> nothing, so with `-am` the reactor failed on `repository-core` — the first module with no matching test — **before
> reaching the test the job exists to run**. The gate had been documented, then given a CI job, and still never ran.
>
> Two things about how this surfaced are worth more than the one-word fix. It was found by *running the workflow's
> command verbatim* rather than reading it, and the first thing that came back was Surefire naming the property it
> actually wanted — the tool had been reporting the defect all along, to nobody. And the fix's own falsification had
> never been executed: the job's comment asserted that swapping the vendor-neutral ACL upsert for H2's
> `MERGE INTO acl KEY(…)` passes on H2 and fails here. It does — H2 6/6 green, Postgres
> `PSQLException: syntax error at or near "("` — but until now that was a claim about a test that had never run.
>
> **A wrong flag is silent in exactly the way a missing call site is**: nothing reports it, and the job's presence
> reads as coverage. That is the same defect class as the residency registry and `/blobs`, one layer further out —
> not in the code, but in the command meant to invoke it. `SurefirePropertyNamesTest` now guards the property name;
> `docs/design/tools/falsify.sh` carried the same wrong flag and is corrected too, where it was inert only because
> it builds a single module.

**One benchmark assertion was measuring warm-up, not the thing it names.** With the cache admitting nothing,
`assertTrue(cachedMs < rawMs, "the cache must make a repeat resolve faster than raw JDBC")` still **passed** —
the run printed "1.3× faster" — because a wall-clock comparison of two sequential runs measures JIT and JDBC
warm-up as much as caching. Only the hit-ratio assertion caught the dead cache. The clock is kept, since a cache
that becomes slower is worth catching, but it is now asserted *after* the ratios, with the reason recorded in
the source: the claim it appears to make is carried by the ratios, not by it.

The general form is worth stating, because benchmarks are full of this shape: **a timing comparison is an
assertion about a mechanism only if the mechanism is the sole difference between the two timings.** It rarely
is.

### Tier 5 — the honest remainder

The reactor is roughly 2,600 tests. Fewer than thirty have been falsified, essentially all of them touched in
recent audits. **The method has been applied to guards, contracts and tiers — not to the unit suite**, and it
would be misleading to imply otherwise.

Falsifying 2,600 tests one at a time is not the answer; the cost is real and most of them are ordinary
assertions over values, where the vacuity risk is low. A selection rule beats a sweep. Prioritise a test when:

1. It is **the only** check on a behaviour — meaning the behaviour is not *also* held by something above it.
   In this repository that means naming which: a conformance contract bound to two implementations, the
   merge-parity corpus comparing the Java engine to the transpiled one byte for byte, a Tier WA oracle
   (convergence, reverse-cancel, INV-1, the algebra axiom), or a second gateway implementation the same case list
   runs against. If a behaviour is covered by any of those, a unit test of it is a convenience, not a load-bearing
   check. *Decide this by naming the covering artefact or admitting there is none* — "no oracle above it" is not
   checkable as written, and the first attempt to measure this criterion foundered on exactly that (below).
2. It asserts a **negative** — nothing is missing, no violations, the collection is empty.
3. Its subject is **discovered** rather than enumerated in the test.
4. It guards a **process** rather than a value — that the build runs something, that two documents agree, that an
   artifact is fresh.
5. It was written to close a specific incident, and the incident is old enough that nobody would notice it
   returning.

Every defect this ledger records was found under one of those five.

#### Probed: the rule applied mechanically, and what it says about itself

The sentence that used to close this section — *"nothing in the bulk of the unit suite has scored two or more of
them"* — was an impression, never a measurement. Scoring all **613** Java test sources against the five criteria
(2, 3 and 4 decided by pattern; 1 and 5 approximated generously) refutes it: **3 score four, 19 score three, 123
score two.** The claim was wrong, and it was wrong in the direction that matters — it discouraged the sweep it
was summarising.

But the scores are less interesting than the **fire rate of each criterion**, which is what tells you whether a
selection rule selects:

| Criterion | Files matched | Share | Decided by |
| --- | --- | --- | --- |
| 1 — sole check on a behaviour | 388 → **184** | 63% → **33%** | *first a proxy, and the wrong one; then measured — see below* |
| 2 — asserts a negative | 139 | 23% | pattern |
| 3 — subject is **discovered** | **9** | **1%** | pattern |
| 4 — guards a process | 58 | 9% | pattern |
| 5 — closes a specific incident | 46 | 8% | keyword, over-selects |

**Criterion 1's row does not measure criterion 1.** As originally worded — "no second implementation, no
contract, no oracle above it" — it named three things without saying how to decide any of them, so the scan
substituted a proxy: *only one test file names the subject type*. That is a different question, and a nearly
vacuous one, since almost every unit test is the only file naming its subject by construction. 63% is the fire
rate of the proxy, and it says nothing about the criterion.

The tempting conclusion — "a criterion that fires on 63% is not a criterion" — does not follow either, and the
first version of this section drew it anyway. An over-firing proxy bounds the true rate from *above*: the real
figure is lower, which would make criterion 1 **more** discriminating, not less. Its true fire rate is unmeasured.
What can be said is narrower and still useful: **criterion 1 contributed nothing to this particular ranking**,
because the proxy standing in for it was constant across the corpus. Dropping that column collapses the
distribution from 145 tests scoring ≥2 to 34, and every candidate the scan actually surfaced was surfaced by
criteria 2–5.

The criterion is now reworded above to be decidable — name the covering artefact, or admit there is none. **A
criterion you cannot decide will be silently replaced by one you can, and the substitution does not announce
itself in the results.**

#### Criterion 1, measured

The reworded criterion was then scanned for real. "Held above" is decided by naming the artefact: **A** a
conformance contract names the subject or an interface it implements; **B** the subject is inside
`MergeCoreBundle`'s transpiled surface, which is exactly the set the parity corpus holds to byte-equality against
the JS engine; **C** a Tier WA or torture oracle names it; **D** a second production implementation of the same
(non-platform) interface exists. Criterion 1 fires only when none of A–D hold.

**Result: 184 of the 308 tests with a resolvable production subject — 60% — or 33% of all 555 test classes.**
The proxy said 63% of 613. It over-fired by roughly a factor of two, which is the direction the correction above
predicted and the reason the "selects nothing" conclusion was unsafe. Of the 124 held above: 80 by a second
implementation, 39 by a contract, 36 by an oracle, 17 by the parity corpus.

**Three defects in the instrument, found and fixed before the number was believed.** Each was caught by reading
the scan's own output rather than its summary line:

- `AutoCloseable` and `Serializable` were counted as seams, disqualifying 13 tests on the grounds that something
  else also implements `AutoCloseable`. That is the wrong-proxy mistake one level down. Platform and marker
  supertypes are now excluded. (`CommitQuota`'s 17 implementors, which looked equally suspicious, checked out:
  there really are 17 InMemory/Jdbc quota pairs.)
- Subject resolution stripped only a trailing `Test`, so `SynchronizationControllerPreviewTest` and
  `RepositoryHttpClientBaseUriTest` resolved to nothing and 371 files landed in a bogus "not applicable" bucket.
  Longest-prefix matching fixed most of it and introduced its own error — `ShowMoreRevealOverHttpTest` →
  `ShowMore` — so a resolution now has to be **corroborated by the test naming the type it resolved to**.
- 58 helper files under `src/test` with no `@Test` (`TortureHarness`, `ConvergenceOracle`, `Cookbook`) were
  padding the denominator with files that assert nothing.

**Residual error, stated.** Fifteen resolutions hand-checked: 13 correct, 2 wrong
(`RubricServerConformanceGateTest` → `Rubric`), both over-general. An over-general subject is *less* likely to
appear in a contract, so the error biases criterion 1 toward over-firing: **60% is an upper bound.**

**What the measurement changes.** Criterion 1 does discriminate — a 60/40 split is not the constant the proxy
produced, so "selects nothing" was wrong. But it remains the least selective of the five, and criterion 3 at 1%
is still the sharp one; the structural conclusion above survives its correction. Re-ranked with criterion 1
measured, ten tests reach score 3 and none reaches 4 — flatter and more believable than the proxy's 3-at-four,
19-at-three.

**The most useful output is a negative: criterion 1 ∩ criterion 3 is empty.** No test in this reactor is both the
sole check on a production behaviour *and* has a discovered subject. The two risk shapes do not overlap here,
and the reason is structural: the discovery-shaped guards are the docs and build guards, which have no production
subject at all, while every discovery-shaped test that *does* have one is held by a contract, the parity corpus
or an oracle. That is worth knowing before anyone spends effort looking for their intersection again.

#### All ten candidates probed — and no defects

The ten tests criterion 1 newly ranks at score 3 were each falsified against their production subject: break the
behaviour the test is the sole check on, and see whether it notices. **All ten did.**

| Test | Injected defect | Caught by |
| --- | --- | --- |
| `ConfigTest` | `Config.find` returns the *lowest*-precedence source | `expected 9000 but was 8443` |
| `EditSessionPushTest` | `REMOTE_ADVANCED` no longer emitted | 2 failures; the peer-hint case names it |
| `EmfModelMapperConflictPolicyTest` | `FeatureConflictPolicy.isOrdered` always true | 3 failures incl. the annotation override |
| `GuardedReplicaTest` | write lock removed from `replay` | `applier never parked; it is TERMINATED` |
| `IncrementalCheckoutTest` | nothing reported as *reused* | 4 failures naming the reused set |
| `MergeAuditExportTest` | `verify()` returns true unconditionally | forged trail no longer rejected on import |
| `ProjectionTourTest` | `VersionKeyedMemo` never registers a hit | `every other read was a hit` |
| `ReadOnlyFollowerTourTest` | every pull reports already-up-to-date | `did not reach v1 within PT20S` |
| `RubricTransientReadOnlyEnumTest` | `RubricLift.isTransient` returns false | transient attribute reached the graph |
| `WorkspaceViewTest` | `open` no longer once-only | `PROJECT_OPENED fired once: expected 1 but was 2` |

Ten probes, no defects. That is a result, not a non-result: criterion 1 selects tests that are load-bearing by
construction — the sole check on a behaviour — and every one of them turned out able to fail. Combined with the
empty criterion-1 ∩ criterion-3 intersection, the picture for this reactor is that **sole-check risk and vacuity
risk are disjoint, and only the second has ever produced a defect here.**

**Two of the twelve falsification attempts were invalid, and both were caught rather than believed.** Recording
them because each is a distinct trap:

- **A silent build failure turned a false green into a "finding".** The first `FeatureConflictPolicy` patch
  anchored on a four-space closing brace against a sixteen-space anonymous-class body, so it deleted
  `uniqueKey` and `build()`'s return. Compilation failed; `mvn -q … install` reported nothing; the test then ran
  against the **previously installed jar** and passed 6/6, which the harness printed as *"NOT CAUGHT — the sole
  check did not notice the defect"*. It was the harness that did not notice. This is the ledger's own
  measured-zero-versus-did-not-measure rule, violated inside the tool built to apply it; the harness now fails
  loudly on a non-zero install status.
- **An injection into dead code.** The first follower-tour patch broke `ModelFollower.reconcileNow()`, which had
  **no callers anywhere in the repository** — source changed, behaviour did not, and the green meant nothing. The
  real path is `pull()`, and breaking that fails the tour in 21 s.

  <a id="reconcilenow"></a>**That byproduct is now fixed, and the reasoning is worth keeping.** The choice was
  delete or cover-with-a-test, and the evidence decided it. `reconcileNow()` was a one-line `return pull();`
  wrapper that was public, uncalled, untested, and — the deciding point — **absent from the design note that
  catalogues this class's parts**. [`read-only-model-followers.md`](read-only-model-followers.md) names
  `ModelFollower.pull()` and the swallowing timer explicitly and never mentions an on-demand public reconcile; nor
  does the tour, whose recovery step is deliberately *"all three recovered with no intervention"*, which an
  on-demand pull would contradict. For sample code, whose public surface exists to be read and copied, the taught
  surface is what the note and the tour show. This was not on it. Covering it with a test would have preserved the
  liability and added a test nothing exercises in anger.

  Two checks before deleting, both cheap and both worth doing by default. **Does the finding generalise?** Every
  other public method on `ModelFollower` — `attach`, `read`, `register`, `replica`, `version`, `stats`,
  `addVersionListener`, `close` — has real callers, so this was one isolated leftover rather than a pattern.
  **Does anything reference it?** Exactly one hit in the whole tree: this ledger's own paragraph, written the
  commit before. A dead method's only citation being the note that recorded it as dead is as clean a case as the
  question gets.

  What the deletion must not lose is the *knowledge* the method's javadoc carried — that this pull propagates
  transport failures while the timer's variant swallows them. That sentence moved onto `pull()` itself, where
  both callers can see it.

**Both invalid runs failed in the same direction — a green that looked like a finding.** A falsification that
comes back "not caught" is the one result you must not accept on sight: it is what a real defect looks like, and
also what a broken experiment looks like.

**Earlier, and separately: `GuardedReplicaTest`**, the top candidate criterion 1 surfaced (sole check + process + incident).
Removing the write lock from `GuardedReplica.replay` — the discipline that makes a reader see the replica and its
projections advance together — fails it on `applier never parked; it is TERMINATED`. Sound. The first attempt at
this injection was invalid and is worth recording: removing `applierLock.lock()` while leaving the matching
`unlock()` produced four red tests with `IllegalMonitorStateException`, a crash rather than the defect, and a red
run that proved nothing. One further note: `GuardedReplicaTest` matched the criterion-2 "asserts a negative"
pattern, but its own javadoc explains every assertion in it is deliberately *positive* because negative timing
assertions are the flaky kind — so that hit is a criterion-2 false positive.

**Criterion 3 is where the signal lives**, among the four that were genuinely measured. Nine files in 613 — one
percent — and every vacuity defect this ledger records came from that set. It is also nearly exhausted: widening
the pattern to every discovery idiom finds 23 files, and 8 of those were already probed in tiers 1–2. So among
criteria 2–5, criterion 3 is the one doing the selecting and the other three are qualifiers on it. Criterion 1 has
since been measured properly (below) at 33%: it discriminates, but coarsely, and it does not displace criterion 3.

#### The probes

Five genuinely new candidates plus two confirmations. One defect.

| Test | Probe | Result |
| --- | --- | --- |
| `ExtendedLibraryEditorGenerationTest#generatedTypesMatchTheRcpEditorBundle` | `javaTypeNamesIn`'s `.java` suffix narrowed | **vacuous** — passed with both sides empty |
| `OpenApiCoverageTest` | dispatch-table parse made to match nothing | sound — floor names `only 14 route(s) … expected at least 25` |
| `FilesystemBlobStoreTest` | blob-file discovery (64-char names) made to match nothing | sound — two `assertEquals(1, …)` fire |
| `FilesystemBlobStreamingTest` | same | sound — asserts a positive count |
| `WorkbenchAttachmentsOverHttpTest` | — | sound — `assertEquals(1, listed.size())` |
| `RubricSchemaConformanceTest` | — | sound **by construction** — it carries its own reject-side self-test, asserting each constraint *rejects* bad input as well as accepting good |
| `EncryptedFileCredentialStoreTest` | — | criterion-3 false positive; it discovers nothing |

The one defect is the familiar shape in a new place: `generatedTypesMatchTheRcpEditorBundle` compares the RCP
bundle's presentation package against the generated one, and **both sides are read by the same
`javaTypeNamesIn` predicate**. Narrowing that predicate empties both, and `{} == {}` passes. Only its sibling
caught it — that one compares the generated set against four type names written down in the test. The fix pins
the bundle side to those same written-down names, which makes the comparison independently derived; the same
probe now fails it.

**A structural observation worth more than the defect.** Every sound result above is sound for one of two
reasons, and neither is a floor: the assertion is *positive* (`assertEquals(1, …)` cannot pass on nothing), or
the two sides are *independently derived*. Count floors have been the fix of choice throughout this audit
because the guards being fixed had neither property. Where a test can assert a positive or compare two
separately-sourced sets, it needs no anti-vacuity machinery at all — and most of this reactor's unit suite is
already in that state, which is the real reason the bulk of it is low-risk.

**Limits of this scan, stated rather than implied.** It is regex-based, over Java test sources only: the browser
vitest packages and the `.mjs` runners were not scored this way (the runners were probed directly as tier 3).
Criterion 1 is approximated and criterion 5 is keyword-matched, so both over-select. And a scan for *one shape*
cannot find a defect of a different shape — tier 4's warm-up-not-caching benchmark assertion scores zero here
and was found by falsification, not by scanning.

<a id="residency"></a>

## The falsification that became a detector: public methods nothing calls

`ModelFollower.reconcileNow()` was found by accident. An injection into it changed nothing because nothing ran
it — which is not a coincidence but a **detector**, so it was asked of the whole tree:
[`tools/dead-public-api.py`](tools/dead-public-api.py) counts every name used as a call, a method reference or a
string literal in one pass over the repository, then reports public methods in non-test Java whose name occurs
nowhere but their own declaration.

**The instrument was wrong on its first run, in the now-familiar way.** It reported 108 candidates with **86 of
them in `repository-rcp`** — a distribution shaped like a bug, not like a codebase. It was: the RCP tree is
Tycho, so its tests live in sibling *bundles* named `com.vellum.workbench.*.tests/src/…`, not in a `/src/test/`
directory, and the scan's test predicate did not know that. Eighty-odd `@Test` methods were being reported as
dead production API. With the classifier taught the layout, 27. **Third time in this audit that a scan's
classifier was wrong in a way visible only in its detailed output and invisible in its summary line** — after
criterion 1's proxy and the falsification harness's swallowed build failure. The summary line is where a broken
instrument looks most convincing.

**It was wrong a second way, and this one inverted it on its own best finding.** The scan counted `.md` files in the
same corpus as code, so a method named `foo()` in any document scored as *called*. Consider what that does to the
entry below. `governance.md` carried

```java
residency.requireServable(tenantOf(projectId));
```

directly above the sentence claiming the check was "called before serving a tenant" — so the very sample that
documented the unwired control is what kept `requireServable` off the candidate list. **The tool could not report the
finding this section is about.** It surfaced the neighbouring `regionOf` instead, and only reading the class from
there found it; had `ResidencyRegistry` been a one-method class, the sweep would have returned nothing and the entry
below would not exist.

The confirmation came from writing this ledger. The triage table above names `maxSessions()` and `suggestedName()`
with parentheses; the next run reported 21 instead of 27, and those two were among the six that vanished — neither had
gained a caller. **Documenting a finding un-found it.** A detector whose output is suppressed by describing its output
is not measuring the tree, it is measuring what has been written about the tree.

Fixed by separating the corpora: calls and method references come from code only; string literals, which stand in for
reflective dispatch, come from code and config (`plugin.xml`, `.properties`) but not prose; and docs are scored
*separately* and reported. **A doc mention is evidence of the defect, not against it**, so a candidate the prose names
is now flagged `[documented]` — the "documented but unreachable" class, printed as a count on the summary line. The
flag is coarse (backticked single words and parenthesised names), which is why it flags rather than filters.

**The first corrected run then reported 9 documented candidates, and triaging them found 7 of the 9 flagged only by
this file.** Naming `maxSessions()` and `suggestedName()` in the triage table above no longer suppressed them — that
was the fix — but it now marked them, along with `isVellumUri`, `archivedFor`, `regionOf`, `withValidator` and
`isTrusted`, as things "the documentation names". The ledger is a record *about* the scan, not documentation of the
system; naming a candidate while triaging it says nothing about whether the product claims the method runs. So the
same contamination came back one layer up, harmless this time (a flag, not a filter) but with a headline number that
described this file rather than the product. The ledger is now excluded from doc scoring, and the run reports **25
candidates, 2 documented**.

Those two are the ones the old corpus could never show: `CampaignRunner.withLeaseMillis`, hidden by a `campaigns.md`
builder sample, and `RepositoryHttpServer.withExecutor`, hidden by an `IMPLEMENTATION.md` mention. Both are benign for
the same reason `withValidator` is — **a fluent setter whose control is already on by default**. `leaseMillis`
defaults to 30 s and is read at the claim and checkpoint calls, and `campaigns.md` shows an embedder setting it to
that same 30 s while its prose ("the lease ensures exactly one executes") describes the mechanism, not the setter.
`withExecutor` is the alternative to the `withWorkerThreads(n)` that production actually calls, and
`IMPLEMENTATION.md` presents them as a pair and states the pool is verified. Neither doc claims a call that is not
happening.

So **the documented-but-unreachable class is currently empty in this tree** — `requireServable` was its one member,
and it is wired. That is a claim the tool can now actually make; before the corpus fix it could not have, because the
one member was invisible to it.

##### A third instance, found by writing the guard for the second

The exclusion is now enforced by [`DeadApiScanLedgerExclusionTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/docs/DeadApiScanLedgerExclusionTest.java),
which runs the tool and asserts the *property* — every candidate flagged `[documented]` is named by some Markdown
that is not the ledger — rather than checking the exclusion line is present, since a guard that retypes the fix
cannot tell a working fix from a broken one. Its second test is the anti-vacuity half: the ledger must still name at
least three current candidates, or the first assertion would hold no matter what the tool did.

**Writing that guard reproduced the bug a third time.** Its javadoc names `maxSessions()` and `suggestedName()` to
explain the history, and the next run stopped reporting them — because the scan regex-scanned *raw source*, so a
`{@code foo()}` or `{@link #foo()}` in any comment counted as a call site. Javadoc naming methods is everywhere, so
**the sweep had been under-reporting across the entire tree**, invisibly, with the docs-corpus bug masking it.
Comments are now blanked before counting; strings are kept, since they carry reflective names.

That fix then had to be falsified rather than trusted, and twice it needed correcting — an A/B of the candidate sets
before and after is what caught both:

- A first attempt let `'…'` match char literals unbounded, so a lone apostrophe in an English comment ("the client's
  own") opened a match running to the next apostrophe, able to swallow real declarations. Both quote forms are now
  bounded to one line.
- With comments blanked, the crude interface-member skip — *scan from `interface` to the first `}`* — stopped being
  terminated early by a stray `}` inside a javadoc, and began swallowing `JsRepositoryEndpoint.sequenceAsInt`, a
  method on a class **nested inside** an interface. It had been correct only by accident. Replaced with a precise
  test: skip a declaration that ends in `;` rather than `{`, which is what "the declaration IS the API" actually
  means.

The A/B is the method worth keeping. **"The number went down" is not evidence a scan improved**; only the set
difference says which methods moved and why. Here it showed two restored and one wrongly lost, and the wrongly-lost
one was the entire finding. Corrected, the sweep reports **25 candidates, 2 documented**, and loses nothing the
previous version reported.

The general form is worth more than any of the fixes: **an instrument that consumes its own reports has no fixed
point.** Three earlier classifier bugs in this audit produced wrong numbers; this family produced numbers that got
quieter each time the findings were written up, which is the failure mode that looks like progress. It recurred at
three layers — prose counted as calls, the ledger counted as documentation, comments counted as calls — and each
repair was found only by checking what the repair did, never by reading it.

**Triage of the 27.** Most are legitimate, and saying so precisely is the point. The categories below are the result
of asking one question of each candidate — *does anything claim a behaviour that depends on this running?* — and
answering it from the tree rather than from the method's shape. Each row was checked; the "why it is fine" column is
the evidence, not a reassurance:

| Category | Count | Why it is fine | Examples |
| --- | --- | --- | --- |
| Framework or interop dispatch | 3 | the annotation is the call site | `PresenceEndpoint.onMessage` (`@OnWebSocketMessage`), `JsRepositoryEndpoint.sequenceAsInt` (`@JsOverlay`), `EXTLibraryEditor.getAdapterFactory` (`@generated`) |
| Fluent configuration offered to embedders | 3 | the control it configures is on by default — `RepositoryService.validator` is initialised to `new CommitValidator()` and runs at the commit path's §14.1 line, so nobody calling `withValidator` leaves nothing disabled | `LocalServer.withPort`, `RepositoryService.withTagStore` / `withValidator` |
| Redundant accessors — the same fact is reachable another way | ~17 | the live path uses the other route: tests assert through `InMemoryArchiveSink.contains`, not `archivedFor`; `EditSessionHost` enforces its cap off the field, not `maxSessions()`; EMF dispatches on `VellumModelUri.SCHEME`, not `isVellumUri`; the collision suggestion travels in the exception's own message, not `suggestedName()`; `CommitVerifier.verify` returns the `CommitTrust` that `isTrusted` wraps | `Snapshot.stateOwned`, `RecordingTracer.spans`, `TenantLifecycle.underLegalHold`, the `VellumEngineProto` demos |
| **A destructive verb with neither caller nor test** | **1** | — | `VellumEmfEditingSession.revertToBase` |
| **A stated invariant that had stopped holding** | **2** | — | `VellumPreferences.isRealtimeEnabled` / `getAdmission` |
| **A claim about behaviour with no call site** | **1** | — | `HistoryBrowserView.isElementScoped` |
| **A control the documentation said was running** | **1** | — | `ResidencyRegistry` (surfaced via `regionOf`) |

Four findings in twenty-seven, and they are four different defects, not four instances of one. The three new ones are
below; the residency one follows.

#### The orphaned accessor as the visible corner of a broken rule

`VellumPreferences` is the workbench's preference layer, and its class javadoc stated a rule: *"The typed `getX()`
accessors are the single way the rest of the workbench reads a setting — no code reads the store by raw key."* Six
raw-key reads were live, across three files.

What makes this worth recording is **how partial the scan's view of it was**. It surfaced two candidates —
`isRealtimeEnabled` and `getAdmission` — because those two settings had exactly one reader each, and that reader went
around the accessor, leaving it with *zero* callers. The other four raw-key reads, all in `ConnectDialog`, were
invisible: `getHost()` and its siblings still had callers elsewhere, so nothing looked dead. **A dead-code sweep sees a
bypassed accessor only where the bypass is total.** Following the invariant the two orphans belonged to is what found
the rest — which is the general move, and cheap: *a dead public method is often the visible corner of a rule that has
stopped holding, so read the rule, not just the method.*

The fix routes all six reads (and the five raw-key writes, which needed two new typed setters) through the accessors,
and replaces the sentence with `VellumPreferencesRawKeyAccessTest`. That guard lives in `repository-integration-tests`,
not in the RCP bundle, for a reason worth stating: `repository-rcp` is Tycho and builds only under the `tycho` profile
against a pinned target platform, so a guard placed there would not run in the ordinary reactor — **the same failure
mode as having no guard.** It reads the bundle's sources as text, the way the doc guards beside it read Markdown.
Falsified by restoring one raw-key read: *`[WorkbenchBootstrap.java: .getBoolean(VellumPreferences.REALTIME_ENABLED)]`*.

#### A javadoc that described wiring nobody had done

`HistoryBrowserView.isElementScoped()` carried *"drives the clear action's visibility"*. It drives nothing: the
`clearElementScope` handler has no `enabledWhen` and no `visibleWhen` in `plugin.xml` — unlike `commit`, two entries
below it, which has one — and its menu contribution has none either. *Show All Versions* is offered whether or not a
scope is set, and choosing it when none is set runs the no-op its handler already documents.

Harmless, and still exactly the residency shape at smaller scale: a predicate that exists, is correct, and is wired to
nothing, described in the present tense. Hiding an action and greying it out being different choices, the claim was
corrected first and the choice left to a person; **the choice was `enabledWhen`**, and it is now wired: a
`HistoryScopeTester` on `activePart`, a `com.vellum.workbench.historyElementScoped` definition, and an `enabledWhen` on
the handler. `HistoryScopeEnablementLiveTest` drives the real workbench under `xvfb` and walks *unscoped → scoped →
unscoped*, because only the round trip separates a gate that tracks the view from one that latched on first evaluation.

##### The wiring's own dead call, caught by falsifying it

The first cut also had the view call `IEvaluationService.requestEvaluation` on every scope change, with a javadoc
explaining that the gate would otherwise be correct once and stale ever after. **Deleting that call left the live test
green.** The reason is that `clearElementScope` is contributed to exactly one place —
`popup:com.vellum.workbench.ui.historyBrowser` — and Eclipse rebuilds a context menu's contributions every time it pops
up, so the expression is re-evaluated on each show without anyone asking.

So the call was inert, and its javadoc asserted it was not: **the exact defect this entry exists to fix, introduced by
the fix for it.** It was removed rather than shipped, and both classes now record *why* there is no re-evaluation and
what would make one necessary (a toolbar or main-menu contribution, whose enablement is cached). Two lessons, and the
second is the one worth keeping:

- A green falsification is a result, not a formality. Had "not caught" been read as noise here — the reading this
  ledger has warned about since tier 1 — an inert call with a confident javadoc would have shipped inside the commit
  whose subject is inert code with confident javadocs.
- **Falsification checks new code, not just old.** Every other entry above falsifies a defect that predates the fix.
  This one falsified the fix, and the fix is what failed.

The wiring that remains is falsified twice: removing the `enabledWhen` fails step 1, and making the tester return a
constant `true` fails it too — so the test needs both the expression and the predicate's logic, not merely their
presence. Full RCP suite: 77 green, including `ViewContextMenusTest`, which asserts the item is *present* and says in
as many words that it does not require enablement — the two are complements, as `DeleteActionEnablementLiveTest` and
`ContextMenuScopingLiveTest` already were.

#### A destructive verb nothing had ever run

`VellumEmfEditingSession.revertToBase()` throws away every pending local edit. It had **no caller and no test** —
its siblings `undo` and `redo` are both exercised in the same smoke test. It is offered SDK surface, which is a reason
it needs a test, not a reason it can go without one: **no production caller means nothing else will notice if it stops
working.** Now covered, and falsified by swapping `space.revert()` for `space.canonizePending()` — a plausible slip
rather than a deletion, and the assertion catches it: *expected `[]` but was `[Attr(book, title: null→second)]`.*

**The finding.** `ResidencyRegistry` is referenced by exactly one file in the entire tree —
`GovernanceControlsTest` — and by no production code at all. Meanwhile `docs/governance.md` read
*"`requireServable` (called before serving a tenant) is the belt-and-braces check that regulated data never
leaves its jurisdiction"*. That parenthetical was false. This is the shape this ledger already records for
`/blobs`: a capability that exists, is tested, and is unreachable in the shipped server.

Two things keep the finding honest, and both matter:

- **The primary mechanism is sound and needs no code.** The same paragraph says residency holds by deploying
  region-local fleets over region-local stores. That is a deployment property, it is true, and it is doing the
  real work. What is missing is only the second line of defence.
- **Its two siblings on the same page *are* wired, and name their call sites** — `RetentionExecutor.withLegalHolds`
  skips held projects, `TenantLifecycle` refuses to delete a held tenant, `WormAuditLog` never purges a held
  record. The residency row named none, and now it is clear why. **A checklist row that cannot name a call site
  is describing a component, not a behaviour.**

### The decision, and the wiring

The first fix here was to the prose, not the code, and deliberately so: wiring `requireServable` onto a request
path means deciding where the tenant boundary sits on a request and making the server throw where it did not
before — a design decision with security consequences, not a bug fix, and not one to take unasked. The claim was
what could be corrected without a decision, and a claim that a check runs when it does not is precisely the
defect class this audit exists to find.

**The decision was then taken, and the check is wired.** `requireServable` now runs in
`SecuredRepositoryService.guard` — the one private method all 25 project-scoped verbs funnel through — so the
residency row names a call site exactly as its two siblings do, and PROD-16's box says "the server runs it".
Three choices are worth recording, because each was the decision and not the mechanics:

- **One gate, not a list of verbs.** Bolting the check onto individual methods would make coverage a maintenance
  property — correct until someone adds the twenty-sixth verb. Placed in `guard`, it is correct by construction,
  and `everyKindOfProjectScopedCallIsGuarded` samples read, history, branch, administration and lock paths to
  hold that shape.
- **After authorization, not before.** A caller who cannot read the project learns only that, never which region
  the tenant is pinned to, so the guard cannot be used to probe the residency map from outside.
- **Off until configured.** `withResidency` is unset by default and an unpinned tenant is servable anywhere, so
  every existing deployment behaves exactly as it did. Enabling it takes three `vellum.governance.*` properties;
  a refused request is HTTP **451**, deliberately not 403, because nothing is wrong with the caller's credentials
  and a client retrying against the right fleet has to tell the two apart.

**The test is the one that would have failed on the day the wiring was absent.**
`SecuredResidencyEnforcementTest` is written against `SecuredRepositoryService`, not against `ResidencyRegistry`,
because the defect was never in the registry — the existing unit test was green throughout the months the check
did not run. Falsified by deleting `requireResidency(projectId)` from `guard`, which reproduces exactly the state
the tree was in: two tests fail with *"Expected ResidencyViolationException to be thrown, but nothing was
thrown."*

The general form is the reason this entry is long. **A unit test on a component cannot detect that the component
is unreachable** — it constructs the subject itself, so it is green in both worlds. Only a test that enters
through the production path can tell "the control exists" from "the server runs it", and that distinction is
invisible in a test report.

### The falsifier now carries a positive control

The three failures above that produced a false green — the swallowed `mvn install`, the `cp -p` mtime restore, and
the patch whose occurrence count modified nothing — share one property: **the harness never compiled the file it
had patched, and said "not caught" anyway.** [`tools/falsify.sh`](tools/falsify.sh) no longer reports a negative on
its own evidence. When an injection is not caught it patches the same file with a deliberate syntax error, re-runs
the same build and test path, and requires that run to fail; if it does not, the verdict is **INCONCLUSIVE** rather
than "NOT CAUGHT".

The canary is semantics-free — it asserts nothing about the subject, only that an edit reaches the run — and costs
nothing on the caught path, where it does not run at all. Checked on four cases so that it discriminates rather
than merely refuses: a defect the test catches (caught, no canary); one it does not cover (not caught, verified);
the same defect with its production file in a module the run never rebuilds (**INCONCLUSIVE**); and that same case
with the install module supplied (not caught, verified). The third previously printed *"NOT CAUGHT — the sole check
did not notice the defect"*, which was a false finding about a test.

It also named a failure mode that had none: **a harness invocation whose production module is never rebuilt by the
run**, where no falsification is possible at all. `ROOT` is now derived from the script's location for the same
reason the Python tools were corrected — a harness pinned to one checkout path is a harness one machine can run.

### The manifest: the replayable half, as data

That rule is now partly enforceable rather than only stated. [`falsification-manifest.tsv`](falsification-manifest.tsv)
records one row per proven falsification — subject test, module, file, `anchor`, `replacement`, and **`expect`,
the failure signature the run must produce** — and [`tools/replay-falsifications.py`](tools/replay-falsifications.py)
replays them. A red that does not name the recorded signature is reported as `WRONG-REASON`, a third outcome
rather than a pass, because the Tier-WC probe that tripped the single-writer lock proved a test red for a reason
nobody asked about. Six rows, all six reproduced.

**Durability was the open objection, and the answer is that decay is cheap to detect rather than avoidable.**
`FalsificationManifestTest` checks on every build that each anchor still occurs exactly once in its file — no
compile, no run, milliseconds. Integrity is continuous; reproduction is periodic. Probing the guard showed the
substring semantics are a feature: renaming the anchored call takes the count to zero and fails the build, while
appending a comment or adding indentation does not, and should not, because the row still injects the same defect.
Two of the first three probes were invalid for that reason — they changed something that did not invalidate the
row, and the guard was right both times.

**The driver had to be rewritten from bash, for a reason that belongs in this ledger.** Tab is IFS whitespace, so
`read -r` collapses a run of tabs and *an empty field is impossible*: the single row whose `replacement` is empty
— a deletion — had every later column shifted left, `expect` became the date, and the run reported `NO-RUN` for a
row that reproduces perfectly by hand. A silent misparse producing a wrong verdict about a test, inside the tool
written to catch silent misparses producing wrong verdicts about tests. `str.split("\t")` does not collapse.

### The rule

**Coverage of the method is itself a measurement, and it should be stated rather than implied.** "We falsify our
tests" is a claim about a practice; "thirty of 2,600 tests have been falsified, selected by these five criteria"
is a fact about a tree. A repository that adopts falsification and does not track where it has been applied ends
up with the same problem the practice exists to solve — a confident green over an unknown subset.

## The reachability tier, and seven controls that were never installed

The residency finding was never one bug. `ResidencyRegistry.requireServable` was documented as "called before
serving a tenant", had a sample call sitting in the prose above the sentence, and was called by nothing — and its
unit test passed throughout, because **a unit test brings its own subject**. It constructs the control and
exercises it, so it is green whether or not the shipped system ever reaches the control. The passing test and the
unreachable component are the same observation. That shape is invisible to every test of the control, however
thorough, which is what made it worth a tier of its own rather than a fix.

[`ProductionControlReachabilityTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/docs/ProductionControlReachabilityTest.java)
asks the question of the whole [production-readiness checklist](production-readiness-checklist.md): for every row
ticked done, do the classes its `Refs` line cites get named, as code, by any other production file?

**Twelve of fifty-two, 23%.** The rate was measured before the rule was trusted, which is now the standing
precondition — the invocation inventory's first measurement said 55% and was two instrument bugs, not a finding.
23% is small enough to be a defect rate and large enough to be worth a build step.

Seven are the residency defect repeating, each against a row marked ✅ **DONE**:

- **`SchemaMigrator` (PROD-02)** — described as "the single source of truth … replacing the per-store
  `CREATE TABLE IF NOT EXISTS`". Fourteen `Jdbc*` stores still issue their own DDL, `migrate()` has no caller, and
  nothing but the migrator ever writes the `schema_migrations` ledger. It replaced nothing.
- **`SecurityEventShipper` (PROD-08)** — its own javadoc says *"Wire it where those events originate"*. That is an
  instruction, and it was read as a description. No denied key-open or auth failure reaches a SIEM.
- **`RetentionExecutor` (PROD-09/16)** — nothing constructs or schedules it, so nothing is ever pruned.
- **`CampaignRunner` (PROD-11)** — a campaign can be created, listed and cancelled through the admin API. Nothing
  runs one.
- **`Retry` and `CircuitBreaker` (PROD-12)** — claimed on "DB and keyring/HSM calls". No such call is wrapped;
  `CircuitOpenException` is thrown by nothing.
- **`WormAuditLog` (PROD-16)** — the launcher wires `JdbcAuditLog` or `InMemoryAuditLog`. The tamper-evidence and
  the retention floor hold inside its own unit test and nowhere else.
- **`AdminCli` (PROD-18)** — shipped as "CLI over the admin API", with no `main` and no caller.

The other five — `RecordingTracer`, `InMemoryArchiveSink`, `FaultInjectingPersistenceProvider`,
`EscrowRecoveryAgent` — are isolated on purpose, and one of them, the escrow custodian, would be a security defect
if the server could reach it. All seven rows now carry the finding in the checklist itself, next to the claim.

### Three exclusions, none of them reasoned in advance

Each was forced by a wrong answer:

- **Comments are not references.** Every one of the five classes found beyond the first measurement was named in
  production files *only* from a sibling's javadoc. This is the dead-API sweep's inversion one level up: prose
  describing a wire is evidence *for* the defect.
- **String literals are not references.** `Retry` passed until literals were blanked, on the strength of the HTTP
  header `"Retry-After"`. Caught by diffing the result sets across the change, not by reading the code — the same
  way the unbounded-quote bug was caught.
- **Imports are not references.** An import satisfies a `{@link}` as readily as a call.

### The list is pinned, and that is a different thing from filtered

All twelve are enumerated in the test with the claim each does or does not contradict, and the assertion is set
equality, so it fails in **both** directions: a newly isolated control fails the day it is written, and paying off
an entry fails until the entry is deleted. Without the second direction the list becomes what the audit ledger's
own triage table became for the dead-API sweep — the place a finding goes to stop being found. `BY_DESIGN` and
`UNWIRED` are kept as separate kinds for the same reason: one is an answer, the other is a debt, and one list
holding both is how the second turns into the first.

### Falsified, including once by accident

Dropping `WormAuditLog` from the pinned list names it and its PROD row; wiring it into `ServerLauncher` reports
that it is now reached and demands the entry's removal. Both are manifest rows, and the replay is eight for eight.

The third probe is a **positive control**, not a red: adding a javadoc `{@link WormAuditLog}` to a production file
must leave the guard green. A guard that only ever gets pushed toward failure is never shown to be *specific*, and
comment-blanking is precisely the kind of load-bearing detail that could silently stop working.

The fourth was unplanned. The ratchet capping the debt failed on its first run, because the high-water mark had
been written as 7 against a list of 8 — the check catching an error in its own author's counting, minutes after
being written, which is the cheapest form of the evidence this whole note is about.

### The rule

**Reachability is a claim about the composition root, and no test of a component can make it.** A checklist row
citing a class is citing evidence that the class exists. Whether the shipped system runs it is a separate question,
it is decidable, and until something asks it the answer is unknown rather than yes.

## Wiring the seven, and what installation found that testing had not

All seven rows the reachability tier flagged were wired into `ServerLauncher`. The wiring itself is unremarkable
— a migration call at boot, a decorator around the datasource, a shipper on the authentication path, a chain
composed over the audit log, two campaign types, a scheduled sweep, a console thread. What the pass produced that
is worth a ledger entry is **four defects that only became visible at the moment something called the code**.

### The circuit breaker would have serialized the database

`CircuitBreaker.call` was `synchronized` and held the monitor **across the guarded action**. Every one of its
unit tests passed, because they are single-threaded. Installing it on connection acquisition — the use its own
javadoc names first — would have let exactly one thread reach the database at a time, in a server whose whole
concurrency story is the commit critical section.

This is the sharpest version of the tier's thesis. The class was tested. It was correct against its tests. It was
unusable for its purpose, and no test of the class could say so, because the defect is not in what it computes;
it is in what it holds while computing. `call` now synchronizes the admission decision and the outcome
separately, and runs the action outside the monitor.

### The retention wire pruned nothing and reported success

`RetentionExecutor.execute(projectId, branchName, policy)` resolves the branch through
`store.branch(projectId, branchName)`, which answers null for a null name — and then `historyOf` returns an empty
list, no candidate is selected, and the method audits a perfectly ordinary `retention-execute`. The first version
of the wire passed null.

The reachability guard was satisfied: the executor was reached. A test asserting `retention-execute` appears in
the audit trail was satisfied too — it *did* appear. **Both checks were watching the wrong thing**, and the
distinction is precise: they confirmed the control ran, not that it did anything. The fix was a test that seeds
six versions with `keep=1` and asserts `pruned=` is not `pruned=0`, and a falsification that puts the null back.

### The datasource wrap missed the first store built

`ResilientDataSource` was applied at the top of the private assembly, under a comment saying "every `Jdbc*` store
draws from the guarded one". `JdbcAclStore` is constructed one frame above that, so it drew from the raw pool.
The comment was two lines from the code it was wrong about.

Found by an integration test that injects a transient failure at boot and expects the node to come up anyway. No
structural check would have found it — the wrap was present, in the right file, with the right argument. The
question "is the wrap applied before every store" is not answerable by looking at the wrap.

### The WORM test verified a chain that was not there

`verifyIntegrity()` returns true for an empty chain, correctly: nothing has been tampered with because nothing is
there. The first test asserted the verdict and, as a supposed anti-vacuity guard, that the *audit trail* was
non-empty — but the audit trail is the durable log, not the chain. Deleting the sealing wire left the test green.

This is §2.2 in its own terms: **a negative result requires a positive control in the same run**, and the control
has to measure the same thing the result does. Fixed by exposing the chain's own length through the admin API and
asserting it before the verdict — which also gives an operator the question they actually need to ask.

### The rule

**A control that has never been installed has not been tested, only exercised.** Every one of these four survived
a unit suite that passed. The defects live in the seams — what the object holds while it runs, what it is handed,
when it is constructed relative to its collaborators, and whether the thing being verified exists. Those are
properties of the composition, and the composition is a thing you have to build before you can test it.

The corollary, which is why the manifest gained eight rows: **wiring a control is a change that needs falsifying
like any other**. Each wire was deleted from the launcher and the corresponding test watched to go red for the
right reason. Two of the eight only fail for the right reason because of the fixes above.

## Crypto-shred, and a control whose own foundation was missing

PROD-10's headline is the most quotable claim in the checklist: Vellum's history is append-only, so a tenant is
erased by destroying its keys rather than by rewriting the log. Wiring it produced the sharpest instance yet of
the pattern this ledger keeps recording — **the row was ticked while every part the claim rests on was absent.**

- Nothing in the shipped server constructed a `TenantKeyring`. The encryption seam existed and was unused.
- Nothing sealed a byte with a tenant key. `EncryptingVersionCodec` had no production caller, so the `versions`
  table held plaintext — and destroying the key to plaintext erases nothing.
- `TenantLifecycle` had no caller, so `delete` was unreachable.
- `requireWritable` had no caller either, so "suspend blocks writes" blocked nothing.

The reachability tier could not see any of it. `TenantLifecycle` **passes** that check, because
`AdminControlApi` declares a field of that type — non-isolation is not reachability, exactly as the tier's own
javadoc says, and here is the case that proves the limit is not theoretical.

### Every keyring in the tree was unshreddable and undurable at once

The blocker was not wiring. It was that no keyring in the repository could support the claim, and the reason is
worth stating precisely, because it is a design tension rather than an oversight. Crypto-shred needs two
properties that pull against each other:

- the key must **survive a restart**, or encryption at rest destroys the store by accident rather than by
  decision;
- the key must become **unrecoverable on demand**, or delete is a status change.

`InMemoryTenantKeyring`, `HsmTenantKeyring` over `SoftHsmDevice` — all of them hold keys in a
`ConcurrentHashMap`, which fails both at once: a reboot erases every tenant, and a shred lasts until the next
one. That is why encryption at rest had never been switched on: doing so over a durable store would have been a
data-loss feature. **The control could not be wired because the thing underneath it did not work**, and nothing
said so, because nothing had tried.

The obvious fix is the wrong one. Deriving each tenant key from a master secret fixes durability and quietly
destroys the shred: the "destroyed" key stays reconstructible by whoever holds the master, which is precisely
the person a regulator asking about erasure has in mind. `DerivedTenantKeyring` splits the derivation —
`HKDF(master, per-tenant salt, tenant)` — and puts the salt in a durable table. The key is reproducible while
the salt exists and gone for good when it does not, and the master alone is not enough.

### The falsification found the test proving the wrong half

Six probes, and the one that mattered came back **green**: removing the salt from the derivation left the
end-to-end shred test passing. The reason is instructive. A shredded tenant is unreadable for *two independent*
reasons — the salt store refuses to hand out a salt (an access control), and the key genuinely cannot be
computed (the erasure). Dropping the salt from the derivation leaves the first intact, so the integration test
never noticed that the second was gone.

**"Unreadable because the store said no" and "unreadable because the key cannot be computed" are not the same
claim, and only one of them is what PROD-10 sells.** The first is a check an attacker holding the database and
the master secret walks around. `DerivedTenantKeyringTest.adifferentSaltYieldsAKeyThatCannotOpenTheOthersCiphertext`
is the test that distinguishes them, and it exists only because the probe embarrassed the one that did not.

A second probe came back `WRONG-REASON` and was my error, not the code's: the injected SQL bound its parameters
in the wrong order, so it failed on a type error rather than on the missing tombstone. A probe that fails for
its own reasons proves as little as one that passes.

The HKDF is checked against RFC 5869's first test vector rather than only against itself. A hand-rolled KDF that
agrees with its own output on two runs has been tested for determinism, not for correctness.

### The rule

**A control can be unreachable because nothing calls it, or because nothing underneath it works; the second is
invisible to every check that looks for call sites.** The reachability tier finds the first. Only trying to
install the control finds the second — and the installation is where you discover that the seam it plugs into
was never load-bearing.

## Seven parity gaps on one transport, and the one that was actually a test gap

The Hessian binary-RPC port was asked, seven times in sequence, to have what the JSON transport has: the drain
gate and the rate limit, the commit quotas, session expiry and recovery, correlation and trace propagation, TLS
certificate rotation, the fleet seams, and a checked route contract. Each was scoped to me as a *testing* gap —
close the coverage the other transport has and this one lacks.

**One of the seven was a testing gap. Five were defects in shipped code, and one was a defect in the only
document that describes the port.** That ratio is the entry; the individual findings are below it.

### The drain gate lived in a route table, and the rate limiter had no second caller

Both controls were in `RepositoryHttpServer`, which made both of them properties of two of the node's three
ports. The drain gate matched a route pattern — `POST /projects/{id}/share|commit` — so it was exactly as
complete as that table, and a port that appends versions without passing through it was never covered. A node
pulled from rotation went on accepting commits over Hessian, which is the one thing draining exists to stop. The
rate limiter had no second call site at all.

The two were fixed in different places, and the difference is the durable part. Drain gating needs nothing from
the request, so it moved *below* the transports onto `SecuredRepositoryService`, where a transport cannot fail to
have it — including one not written yet. Rate limiting needs the caller's address and exists to refuse before the
work is done, so it stays at the edge and travels to the binding through the SPI as an `EmbeddedServerPolicy`:
still transport-applied, no longer transport-optional.

A third defect surfaced while testing the second, and it is the more interesting one. The limiter refused
correctly and the client reported `'<' is an unknown code` — the Hessian decoder's complaint about the first byte
of Jetty's HTML error page. `JavaNetHessianConnectionFactory` was handing every non-200 body straight to the
decoder, so throttled, refused, and wrong-path all reached the caller as one corrupt payload. **A limit a client
cannot identify is not a closed gap.** Hessian's own `HessianConnection` contract is that `sendRequest` signals
the failure; ours did not.

And one of the three was not a gap, contrary to how it was scoped. `PayloadTooLargeException` guards blob upload
only and blobs are not on this port; `maxStreamedOperations` guards the JSON `/commit-stream` route, whose
analogue here is the plain JSON commit, which is uncapped too. Nothing was closed and nothing was changed. Saying
so was cheaper than building the parity that did not exist to build.

### The quotas: the one that was only a test gap

Eight suites cover the commit ceilings on the JSON transport and none covered them here. They are enforced in
`SecuredRepositoryService`, which this port fronts, so the inference was that they already applied — the same
inference that had just been false for the drain gate. This time it held: nine cases passed first time.

The value is not the green. It is that each case asserts the **specific** exception rather than "a quota refused
it", with a tight budget of the kind under test paired against a generous one of another kind — so naming the
wrong exception would mean the wrong quota is being consulted. That also settles a second question for free:
`assertThrows` demands the exact type or a subtype, so a fault degraded to the parent `QuotaExceededException`
would fail these. The specific types provably survive the binary wire as themselves, which is what lets a client
tell whether waiting will help.

One falsification was dropped rather than recorded. Narrowing the Hessian type allowlist to prove the exception
survives the wire breaks argument marshalling too, so the test dies with `argument type mismatch` before any
quota is consulted — red for a reason unrelated to its claim, which is exactly what the `WRONG-REASON` verdict
exists to catch.

### Session expiry: refusal was a test gap, recovery was a missing feature

That an expired session is *refused* follows from the port fronting the guarded service, and is now observed on
each of the four routes rather than inferred — a route is a separate mount, so "the port refuses" is a claim
about every mount, and this port has learned that lesson twice.

That an expired session can be *recovered from* was not in the tests because it was not in the client. Sessions
expire after thirty minutes, so a long-lived Hessian client worked until the TTL and then failed every call
forever, while a JSON client on the same node re-logged in and retried by itself. **Nobody chose that
asymmetry**: `RepositoryHttpClient` grew `withAutoReauthentication` and this client did not exist yet. That is
worth naming as a category — a capability gap that is nobody's decision, produced by the order two clients were
written in, and invisible to anyone reading either one on its own.

`withSessionRefresh` takes a session *source* rather than credentials, because this binding deliberately cannot
log in: `login` carries the throttle, the lockout and the password-hashing cost, and lives on the JSON port. The
caller supplies what it already has, and the retry becomes the client's business while authentication stays where
it is guarded.

### The context propagation nothing was malfunctioning without

The client sent neither the correlation header nor the traceparent, and the servlets bound neither context, so a
call over this port arrived unnamed and started a trace of its own.

Nothing malfunctioned, which is the whole difficulty. The work was done correctly and only became *unfindable*
afterwards, so the entire cost is paid by whoever is later reconstructing an incident across the fleet — at which
point the Hessian half of the story is missing and nothing that failed points at why. **A control that only
matters during an incident is exactly the kind whose absence goes unnoticed until the incident.**

One design detail earned its comment: `stampContext` is a method rather than a captured header map, because
unlike the session these change per call. A client that captured them once would stamp every later request with
the first request's trace, which is worse than sending nothing, because it looks like evidence.

### TLS rotation was not a Hessian gap; it was reachable by nothing, on every port

PROD-12's zero-downtime rotation shipped as `ReloadableSslContext`. `JettyHttpServer` and `RepositoryHttpServer`
both accept one. `TlsRotationTest` exercises it. **Nothing in any production source tree ever constructed one.**
`ServerLauncher` handed every port a fixed `SSLContext` and no code path called `reload`, so on a launched node
renewing a certificate meant a restart, and the zero-downtime claim described code no deployment ran.

It is the §2.3 shape the readiness audit was built for, and the reachability guard could not see it — because the
class *is* referenced by production code. **"Does anything reach this?" and "does the composition root build
one?" are different questions, and only the first had ever been asked.** The test was green because it
constructed its own subject, which is the same observation as the control being absent.

The fix rotates every configured port together, because a certificate is renewed on the node rather than on a
port, and re-reads each keystore from disk, since an operator renews by replacing the file and a rotation that
reinstalled what the node booted with would report success and change nothing.

My own first version got the second half wrong in the way my own comment on that method warns about: the command
was wired unconditionally, so a plaintext node ran an empty rotation and answered "reloaded". An operator told a
certificate was replaced when nothing changed finds out when the old one expires, by which point the reassuring
answer is months old.

### Exactly-once was lost to a default method, on the client's own stack

The fleet seams are one `JdbcSessionStore`, one `JdbcLockStore`, one `JdbcCommitTokenStore`, wired once in the
launcher below every transport. Two of the three did reach this port. The third did not, and not because of
anything in the fleet: `RepositoryEndpoint.commit(…, CommitToken)` is a `default`, `HessianRpcClient` inherited
it rather than overriding it, and **a concrete class resolves an inherited default locally**. The call fell
through to the six-argument commit before any socket was involved. The commit landed, `commit_tokens` stayed
empty, and spec §14.3 was silently at-least-once for every caller on the port.

Three things kept it hidden, and each is reusable. It is invisible to the compiler — the method exists, it is
public, it returns the right type. It is invisible to the suite, because no test on this transport had ever
passed a `CommitToken`: nothing about writing that call looks like reaching for something that is not there. And
the comment standing at the omission argued it was safe, on a premise that was itself false — it said a skeleton
serves only an interface's *declared* methods, when `getMethods()` on an interface returns its defaults too. The
server had always been able to serve the call.

**I built the wrong fix first, on that comment's premise.** A `SyncEndpoint` sub-interface re-declaring the
overload as abstract, an adapter, a servlet special case, and a change to every mount — then falsified the server
half of it and found the server had never needed any of it. All of it came back out; the defect was four lines
away from where the comment said it was. The lesson is not "read the comment sceptically" but the sharper one:
**a comment explaining why something is absent is a claim like any other, and this one had never been true.**

Adding the override then broke the other direction, because Hessian dispatches same-named methods by bare name
unless argument-count mangling is on: two `commit`s collided and plain commits stopped decoding. The
plain-commit control caught it in the same run, which is the only reason the fix for one method's absence did not
ship as another method's regression.

The structural half is `HessianRpcClientSurfaceTest`: any method of `RepositoryEndpoint` the stub inherits rather
than overrides now fails the build. The behavioural half needed two nodes; the structural half needed none, and
would have caught it the day the default was added.

### The route table had no reader that could check it

`OpenApiCoverageTest` holds both JSON ports to their OpenAPI documents in both directions, and it found both
incomplete when it was written. Nothing held this port to anything: its whole external description is a
hand-written Markdown table.

The unit of coverage is different here, and that is the finding rather than an implementation note. On the JSON
ports a path *is* an operation, so comparing path sets compares the whole surface. Over RPC a path is only a
**mount** — one skeleton dispatches one interface — so `/rpc/projects` is thirteen operations behind one segment.
A path-level check would have called this port fully documented no matter how many of its calls went unnamed.

At method granularity it had already drifted: three rows summarised their calls in prose where the rest named
them, so seven of the port's twenty-eight calls were named nowhere a reader could search. The cells are now
method names only — which is what makes them checkable at all — and the prose moved below the table.

Eight checks, and the eighth is the one worth copying: everything else reads `JettyHessianServer`'s mounts, and a
node reaches that class only through the `EmbeddedServerProvider` SPI. A provider switched to some other host
would leave all seven passing about a route table nothing serves. **A guard that reads a subject reached by
inference should assert the inference.** That is §2.12 in advance rather than in retrospect, and it cost one
string comparison.

### A retired falsification, and why it is not deleted

Turning on overload mangling made an existing row go `GREEN`: `hessian-sync-not-a-bare-proxy` claimed that
handing out the bare Hessian proxy for the sync route was a defect, because a dynamic proxy dispatches the
default commit remotely to a method the skeleton does not serve. Half of that was never true, and the fix made
the other half untrue.

The manifest's own rule says to re-establish a row rather than delete it, because a row that stops reproducing is
usually a moved anchor rather than an obsolete claim. This one really was obsolete. It is commented out in place,
with what it claimed, why it stopped being true, and which row replaced it — **a claim a fix has retired is
history, and deleting the line loses the fact that anyone ever believed it.**

### The rule

**"Is this transport tested as well as that one?" is a question that finds defects, not gaps.** Six of these
seven passes ended in a code or documentation change, and none of the six was found by asking whether a control
was correct. They were found by asking where a control *reaches* — and reach is a property of the composition, so
no test of a control can observe it and no reading of a control can either.

The corollary is the false inference all seven passes were an argument with: *it lives below the transport, so
every transport has it.* That was false for the drain gate, which lived in one port's route table; false for TLS
rotation, which lived nowhere at all; false for exactly-once, which was lost above the transport on the client's
own stack; and true for the quotas. One in four. The reason it fails so often is that "below the transport"
describes where code **lives**, not where it is **called from**, and only the second is a property of the running
node.

The manifest went from 61 rows to 90 over this stretch of work; twenty-five of the thirty new rows belong to
these seven passes (the other five came from widening the RPC surface and running the kit's conformance
contracts against it), and one older row was retired. Every one was observed by hand before it was written down,
including four I first recorded from a predicted failure message and had to correct against the run — because a
row whose reason is guessed is worth less than no row at all.

## Three more, found by asking what was left, and what writing things down turned up

The seven passes above were each handed to me. These three came from the opposite direction: asked what gaps
remained on this transport, I enumerated them, and they were then closed one at a time. That is a different kind
of work and it produced a different kind of finding. Nothing here was a shipped defect. **All three were closed
by writing down something that had only ever been inferable, and in each case the act of writing it down turned
something up.**

### The torture tier had two substrates and the transport had three

`TierATortureTest` runs the multi-actor convergence plan in process, `HttpTortureTest` runs the same plan over a
real loopback JSON server, `JdbcTortureTest` over the database. Nothing ran it over Hessian, and Tier C's result
does not transfer: the two transports share a service and a scenario but not a marshaller. Everything previously
established about the binary codec had been established one call at a time, against fixtures a person wrote.

Adding the substrate was one factory method — which is what the `Backend` seam was for — and the codec held,
including full `OpKind` coverage over the wire.

**The part worth keeping is how the tier's value was established, because "this obviously adds coverage" is the
claim every new test makes.** Before writing a word of justification I injected the defect the tier claims to
catch — a codec that preserves content and loses order, every collection written reversed — and ran it against
all twelve Hessian suites. Ten stayed green, including all four gateway-conformance subclasses, the fleet suite
and the quota suite. One other caught it, `HessianWideSurfaceTest`, as `expected: <[v0, v2]> but was:
<[v2, v0]>`. The new tier caught it as *"c0 did not converge to the server head after draining"*.

Those are different claims. The first says a returned list came back in the wrong order; the second says the
clients and the server no longer agree about the model. A codec can keep the order of every value it returns and
still mangle the order of operations it applies, and then only the second fires. **A round-trip assertion
compares one value to itself; the oracle compares everyone's model to the server's.**

The same experiment also produced the honest limit, which is in the javadoc: a blunter injection — every
collection truncated by one element — was caught by four suites. The tier is not the only thing standing between
the binary codec and a defect. It is the only thing that judges the resulting model.

**The method generalises past this instance: before adding a tier, inject the defect it claims to catch and run
it against the suites you already have.** It costs one injection and it converts "this adds coverage" from an
assertion into a measurement — including, as here, a measurement of where the claim stops.

#### And the tier had the hole it was built to find

A substrate runner is a seam, and a seam can be pointed somewhere else. Swap `Backend.forHessian` for
`Backend.forService` and every case passes — an in-process run converges perfectly — while the transport under
test is out of the picture entirely. My first anti-vacuity manifest row would have gone **GREEN**, which is how
I noticed. The runner now counts the requests the port actually served, by decorating the `EndpointResolver`
both servlets consult once per request, and the always-on case asserts it. §2.2's positive control, in the one
place I had just finished writing three paragraphs about §2.3.

### The absences were prose, and the prose was wrong

`deployment.md` argued at length that `login` must stay on the JSON port — it carries the throttle, the lockout
and the password-hashing cost, and a second unthrottled way to guess passwords is not a feature. A good
argument, and not a check. Nothing would have caught a commit mounting `login` on the binary port, and nothing
would have caught a *new* JSON route quietly failing to appear in that paragraph, which is the likelier
direction.

Comparing the JSON dispatch table to the Hessian surface: twenty of thirty-one routes map to a call, eleven are
absent, and **the paragraph named five of the eleven**. `commit-stream`, `stream-tickets`, `healthz`, `readyz`
and `logout` were unmentioned.

Ten of the eleven are decisions and now say so. The eleventh is not, and this is the finding: **`logout` is an
absence nobody decided**. A `VellumHessianClient` can present a session and cannot end one, so a caller keeps a
JSON client alive purely to tear down — the same asymmetry the session-refresh work found in the other
direction, an artefact of the order two clients were written in.

The temptation was precise and worth recording. I could have written *"the session is minted on the JSON port
and ended there"* into the not-applicable list; it reads like a decision, and the build would be exactly as
green. **A declared-exclusion list cannot tell a decision from a rationalisation** — the check verifies that
every absence has *an* entry, never that the entry is true. That limit is the reason the list is split in two:
`KNOWN_GAPS` exists so that admitting a debt is a cheaper move than inventing a justification for it.

### Nine classes nothing runs, and nobody had ever said which

The last one was not a testing question at all. Three Hessian dialects live in one module and a node boots one.
Which one, and what the other two are, was written down nowhere.

Reachability was measured rather than argued: the module is optional and entered only through its two SPIs, so
the closure runs from the providers named in `META-INF/services`, plus `VellumHessianClient` — **a client facade
is a composition root, just one that somebody else's `main` builds**, and without that root the whole client
half looks like dead code. Fourteen of twenty-three classes are reachable. The other nine are three
self-contained islands: the neutral-map dialect, the hybrid dialect, and two alternative hosts.

Two facts fell out that are worth more than the guard:

- **The hybrid dialect is a capability the shipped port lacks**, not a different spelling of one it has. It
  routes bulk transfers to length-framed streaming so a large change package moves one bounded frame at a time;
  `VellumHessianServlet` marshals one buffered object graph per call. A large commit over the deployed port is
  buffered whole on both sides.
- **`HessianTypeAllowlist` does not guard a running node.** It is the deserialization guard of the two
  undeployed dialects. The deployed port declares its own allowlist inline in `HessianDomainSerializerFactory`
  and never touches that class — so a reader tracing "how does a live port refuse a gadget class" is sent to the
  wrong file by several javadocs.

The guard itself is the composition-root half that `ProductionControlReachabilityTest` names as missing from its
own non-isolation check, scoped to one module. That test decides *is this class named by any other production
file*, and says so along with the limit. The limit is not theoretical: `ReloadableSslContext` passed it for its
whole life while no production source anywhere constructed one.

Nothing was deleted. Whether an unadopted island is evidence worth keeping or code worth removing is a decision
for the people who own it; what changed is that the question is answerable from the tree instead of by reading
nine files and inferring.

### The rule

**An unstated fact and an untrue one are indistinguishable from outside.** Each of these three closed by writing
down something a reader could previously only infer — which routes a transport deliberately omits, which classes
a deployment runs, which codec a scenario crosses — and each time the writing-down produced a finding: an
absence nobody had decided, a capability nobody had noticed was missing, a security-relevant class that guards
nothing. None of them was found by testing harder. They were found by being made to say something precise
enough to be wrong.

The corollary is about cost. Every one of these checks is a few dozen lines that parse a dispatch table or walk
a source tree, and each one caught something on its first run — the route table missing seven of twenty-eight
calls, the exclusion paragraph missing six of eleven absences, nine classes no deployment reaches. **A guard
that has to be right about something specific finds things at a rate that testing the same code harder does
not**, because it fails on the gap between what a document claims and what the tree does, and that gap opens
silently and never closes on its own.

Across these three the manifest went from 90 rows to 101. Two of the eleven new injections were wrong when first
written and were corrected against the run rather than reasoned about: one added a second class to an existing
file, which a filename-keyed scan cannot see, and one made a floor die with `Is a directory` instead of
reporting the empty root set that was the finding. A third correction was to prose I had already shipped — the
route table had stopped naming **seven** of the port's twenty-eight calls, not six, because I counted the rows
that named none of theirs and missed the one that named neither of its two.

## Re-examining finished work, and finding I had written the warning and then done the thing

Two more passes, from different starting points, with one theme joining them: **both found defects in work
already declared complete** — once in a note that had measured its subject carefully and stopped one layer
short, and once in a pass of my own that had closed the two controls it was asked about and not asked whether
they were a category.

### The fidelity note measured the grammar and not the instances

Asked where EMF's expressiveness exceeds Vellum's, the honest first move was to find that most of the answer was
already written. [rubric-emf-fidelity.md](rubric-emf-fidelity.md) had measured it against two production
`.ecore` files — 525 structural features, 522 converted with no loss — which is a far better answer than a fresh
analysis would have produced. Its guards still exist and still run; I checked rather than trusted.

What it does not cover is the **instance** layer, and that is where the sharper limit was. A Vellum element
carries its type as a bare `EClass` name. `EmfTypes.resolve` rebuilt from that name by taking the **first match**
across the preferred package, the packages reachable from it, and the registry. With two metamodels each
declaring `Book` — not exotic, since the resolver exists *precisely* so a model can reference a type from another
metamodel, and the very metamodels the note measures inherit from a third external package — an element written
as `ledger::Book` came back as `catalog::Book`, carrying that class's feature set, with nothing raised anywhere.

**Everything else on that note's list loses a fact. This one invents one.** A checkout that returns the wrong
model is worse than one that fails, because it looks like it worked and the loss is found later by someone who
was not there.

The fix was chosen by measurement rather than taste. Namespacing `type()` is the complete answer and it is a
wire-format, operation-stream, merge and byte-parity change against **81 production call sites** that compare a
type to a bare string — the same shape of cost the note itself cites for `unsettable`, and for the same reason:
the fix lives below the grammar. So the resolver now **refuses** an ambiguous name, keyed on `nsURI` so one
metamodel loaded twice is one candidate. The whole EMF suite passed unchanged on the first run with the refusal
in, which is the evidence that nothing was relying on first-match. The representational half stays open and is
recorded beside `unsettable`.

A test of mine was weaker than its own javadoc, and the falsification caught it: the case claiming "one metamodel
reached twice is not an ambiguity" registered a single *instance* twice, which dedupes under an identity key as
readily as under `nsURI`. Swapping the key for an identity hash left it green. It now builds two `EPackage`
objects sharing one namespace, which is how the situation actually arises.

### The category I had closed two controls of

Asked what Hessian gaps remained, I compared the ports knob by knob rather than reasoning from what I remembered
closing. Three documented, runtime-tunable keys were configured on two of the node's three ports:
`vellum.request.timeout`, `vellum.drain.timeout` and `vellum.admission.max-concurrent`. The port ran on Jetty's
own defaults for the first two and had no concurrency ceiling at all.

The uncomfortable part is the provenance. An earlier pass in this same sequence closed the drain *gate* and the
rate limit on this port and reported it done. It closed the two controls it was handed. **It never asked whether
those two were instances of a category**, and the category — an edge control the launcher configures per port —
had three more members sitting in the same file.

The category was not even hidden. The launcher's own comment, four lines from where the drain is set on the JSON
server, warns that setting it *"only on the JDK server would be a configured-looking knob on a path no default
deployment takes."* The identical hazard, reasoned about carefully along the **provider** axis, by someone who
then did not apply it along the **port** axis. A hazard you can articulate is not thereby a hazard you have
swept.

All five controls now travel together as one `EmbeddedServerPolicy`, so a binding receives all of them or none
rather than whichever the person wiring it remembered. That is the actual repair: not three more wires, but
making the next one impossible to forget individually.

Worth recording about the tests, because it was a real choice. The two load controls are checked against the
server rather than a launched node, because both need a request *still in flight* while something else happens
and a launched node will not hand you a blocking endpoint. Latches make that exact. Racing two real calls and
hoping they overlap would have been a flake wearing a test's clothes — and the full replay confirmed the
latches carry it, since a timing-driven red would have come back `WRONG-REASON` rather than naming its defect.

### And the thing I had just finished warning about

One pass before this, [the previous entry](#three-more-found-by-asking-what-was-left-and-what-writing-things-down-turned-up)
recorded that a declared-exclusion list cannot tell a decision from a rationalisation, and that this is why the
list is split into decisions and debts. I then filed `commit-stream` under **decisions**, with the reason
*"Hessian marshals one buffered object graph per call, so the thing this route exists to avoid is unavoidable
here."*

That is false, and the counterexample is in the same module: `HybridRepositoryServer` and `HessianFrames`
implement exactly that route's bounded framed streaming. They are unadopted — which makes `commit-stream` a
**debt**, and my entry a rationalisation of the situation dressed as a decision about it. It reads like a
decision. The build was as green with it as without it. That is precisely the failure the split exists to make
cheap to avoid, committed by the person who had written that sentence down a day earlier.

It is now in `KNOWN_GAPS`, and the same claim in `deployment.md` is corrected.

**Resolved, later:** the debt was paid rather than only recorded. `/commit-stream` and `/changes-stream` are
mounted on the Hessian port, by `HessianStreamServlet`, over the same `RepositoryStreamProtocol` that
`HybridRepositoryServer` drives — so the counterexample stopped being a counterexample and became the
implementation. Both routes are in `deployment.md`'s route table, held there by `HessianRouteCoverageTest`, and
the entry for them is gone from the JSON-only list because there is nothing left to declare.

Worth adding to the lesson rather than replacing it. The rationalisation was not corrected by re-examining it;
it was corrected by the correction *itself* being written somewhere a reader would trip over — and then the debt
was paid within a day of that. **Filing a thing as a debt rather than a decision is what makes it get fixed**,
which is a stronger claim than the one this entry originally made for the split, and it is now evidenced rather
than argued.

### The rule

**Documenting a failure mode does not confer immunity to it**, and the interval between writing the warning and
committing the thing can be one pass. The mitigation is not more care at the moment of writing — I was careful,
and the sentence still went in. It is that the two lists exist at all: admitting a debt has to be *cheaper* than
inventing a justification, or the justification wins on any day when the author is tired and the build is green.

The second rule is about finished work. **"Closed" is a claim about the thing you were pointed at, not about the
class it belongs to**, and the difference is invisible from inside the pass that closes it — every one of these
passes ended green, with its own falsifications reproducing. What found the leftovers was re-asking the question
later, against the tree, without consulting my own memory of what I had done. Both of these passes began by
measuring something I already believed I knew.

The manifest went from 101 rows to 107, and one older row was re-anchored after this work changed the line it
pointed at — caught by `FalsificationManifestTest` on the build that broke it, which is the cheap guard doing
the job the expensive replay cannot afford to do on every commit.

## A blank region in the manifest, and what was hiding in it

Three passes on the same port, each begun by re-asking the question against the tree rather than from what I
remembered closing. The first two were ordinary; the third found something about the *method* rather than the
code.

### One node, one request rate

`RequestCounters` lived in the server tier and was owned by `RepositoryHttpServer`, so
`vellum_http_requests_total` counted the two JSON ports and nothing else. Every call over the Hessian port was
missing from the node's request rate, and every Hessian `429` was missing from `vellum_http_rate_limited_total`
— **while spending the same shared limiter's budget**. The refusals were real and unobservable at the same
time, which is the recurring shape here: nothing malfunctions, and an operator reading the node's request rate
is reading a fraction of it with nothing to say which fraction.

The counter moved down to `protocol`, beside the rate limiter and the load shedder, for the reason those are
there: **a node has one request rate, not one per port.** One instance, built by the launcher, handed to both
transports.

One asymmetry was left open rather than closed, and written down as such. `vellum_http_errors_total` counts
requests answered with an error *status*; a Hessian call that fails server-side comes back as a fault inside a
`200`, so it is not one. The argument for leaving it is that such a refusal shows up in the audit trail and in
the domain metrics, which sit below the transport and have always covered it — and that argument is
**prose in a javadoc that nothing asserts**. It is recorded here because a justification for a gap is exactly
the artefact the previous entry was about.

### A gap named larger than it was

The next pass claimed the Hessian port would fail with a `NoClassDefFoundError` when a deployment selected the
JDK HTTP provider and shipped no Jetty. It would not. `deployment.md` already stated that the port runs on
embedded Jetty regardless of `vellum.http.provider`, and the reachability list's reason for `HessianRpcServer`
was accurate as written. **The gap was real and the failure mode I attributed to it was invented.**

What survived was worth keeping: the provider now probes for Jetty and refuses with a message naming
`vellum.hessian.port`, `vellum.http.provider` and the missing host, instead of surfacing a classloader error
several frames from the decision that caused it. But the entry belongs here at its true size. Overstating a
finding is a way of being wrong that feels like diligence, and it is harder to catch than understating one,
because nobody argues with a warning.

### The region of the manifest with nothing in it

Asked again what remained, I stopped comparing features and instead asked which production files the
falsification manifest has never touched. Of the deployed Hessian classes, exactly four had no row, and they
were the four behind `/checkout`: the stream servlet, the stream client, the shared protocol constants, and
`RateLimitKey`.

That route was **not untested**. Its `401`, its metering and its ACL enforcement all had cases, and they
passed. What was missing was any evidence that one of them could fail. The nearest row injected into
`ServerLauncher` — proving the launcher hands the servlet a guarded resolver, which is not the same claim as
the servlet's own guard doing anything.

The interesting part is what happened on the way to writing the rows. **Three of the branches I set out to
falsify had no test to falsify.**

- The servlet catches `AccessDeniedException` ahead of its `RuntimeException` catch-all, and only the RPC
  route's denial was ever tested. Delete that branch and a reader without a grant is told the project does not
  exist — sent hunting for something sitting right there.
- Each servlet gates its own admission ceiling, so "the port sheds" was two claims and only one had a case.
  This is the route where it matters most: a checkout holds its slot for as long as it streams a whole project.
- The stream route's request counter, missing for the same reason and with the same consequence as the RPC
  one it had been modelled on a pass earlier.

Ten injections were then recorded, each observed red by hand before being written down. One is worth naming:
`RateLimitKey`'s javadoc claims it is keyed identically to `RepositoryHttpServer.rateLimitKey`, so a caller
spreading traffic across both ports spends one budget rather than two. That claim was **true and unproven** —
the two key formats agree today, and nothing would have noticed if either drifted.

`SnapshotStreamProtocol` still has no row, now by decision stated in its own javadoc: both sides read the same
constant, so an injection there renames the parameter on the wire for client and server together and cannot
fail anything. That is the previous entry's decisions-versus-debts rule applied to a different list — an
absence otherwise reads the same whether it was decided or overlooked.

### The rule

The manifest is not only a record of which tests have been watched fail. **It is a map of which code has been
read closely enough to attack**, and a blank region on that map is where untested branches accumulate — not
because anyone skipped them, but because a route with several passing tests looks finished from the outside.
Nothing about the checkout route looked neglected. It had cases, they were green, and three of its branches
had nothing pointing at them.

So the cheapest sweep available is not "what is untested" — that question was already answered wrongly here —
but **"which production files has the manifest never touched"**, which is a `cut` and a `sort` over a TSV. It
found four files, and inside them three uncovered branches on a live authorization and load-shedding path.

The manifest stands at 122 rows, all reproducing.

## The locked sync in the browser, and the seam that was throwing the types away

The Java tier's locked path had just been finished — a lease renewed by heartbeat, a `LOCKED` refusal inside
one's own lock proved to be a lost lease and named as such, one refusal shape for both the thrown and the
returned form. The browser tier had none of it: `WorkspaceFacade.sync` ran update-then-commit as two separate
worker calls, so another client could land a commit between them and nothing would notice.

Building `WorkspaceHost.syncLocked` was the ordinary half. It brackets both steps in the server's `sync` lock,
renews the lease on a timer for as long as the section runs, releases in a `finally`, and turns a `locked`
409 raised *inside its own lock* into a `LeaseExpiredError` — the same proof as the Java side, that inside the
lock this client is the owner and the server's `heldByOther` check is false for the owner.

Four injections, each watched red: disable the heartbeat, and the lost-lease test goes green because the lease
is never lost — which is why the test asserts `renewals > 0` as its own anti-vacuity control. Drop the
`reason === "locked"` guard and the refusal arrives as a generic conflict. Delete the `finally` release and
three tests fall, one of them the aborted-update case that is the whole reason the release is in a `finally`.
Move the acquire to after the update, and the call-order assertion catches it — the assertion exists because
"holds the lock across both steps" is not observable from the outcome, only from the order.

### What the cookbook recipe found

Then the recipe. The Java tier has one that classifies a refused commit and takes the step that reason
actually needs, and the browser deserved its sibling. Written, wired to a scripted server that can refuse an
acquire and can let this client's own lease lapse, run — and two of its three branches failed.

Not the recipe. **The worker RPC seam.**

An error crossing from the worker arrived on the main thread as `new Error(message)` with `name` copied onto
it. Every `instanceof` check against it was false, and every field the class added — a conflict's `reason`, a
lock's remaining lease, a lost lease's elapsed milliseconds — was gone. `postMessage` structured-clones its
payload and a clone of an `Error` carries no prototype, so the seam had done the only thing it could with
`{name, message}`; what was missing was that anything more had ever been asked of it.

This is worth stating at its true size, because the tests did not miss it by accident. Every locked-sync test
drives `WorkspaceHost` **directly**, in-process, where the error object never crosses anything and
`instanceof` works. `WorkspaceFacade` — the only surface an application actually holds — is on the far side of
the boundary. The tests were green, the types were right, and the two facts were about different objects.

The blast radius was wider than the new code. `WorkspaceBusyError`'s own javadoc claimed it "survives the
worker boundary by `name`" — true, and an admission written as a reassurance: the single-writer recipe catches
it with `instanceof`, and the workspace is opened *in* the worker, so that recipe's guard could never have
matched in production. It had never been driven across the seam either.

The fix carries the class by name and rebuilds it on arrival, with the fields the subclass adds, from a table
with one entry per class. The table is data rather than an `instanceof` ladder for one reason: a test can then
assert that every exported `VellumError` subclass has an entry. An unregistered class still crosses — as a
plain `Error` with the right name, which is exactly the old behaviour — so the failure mode of forgetting is
invisible at the throw site and shows up as an `instanceof` that quietly never matches, in someone's app,
months later. That is the shape that needs a guard, not the crossing itself.

Two things stayed deliberately unchanged. A non-Vellum failure — a `TypeError` from a bug — revives as a plain
`Error`, because reviving it into the nearest `VellumError` would make `instanceof VellumError` a lie and turn
a crash into what reads as a server refusal. And an unknown name falls back rather than throwing, so a main
thread running an older bundle than its worker gets a less useful error instead of a broken one.

### The rule

A typed error is only as good as the narrowest seam it crosses, and a test that never crosses that seam cannot
tell you which. The locked-sync tests were not weak — they were **in-process**, and in-process is where a
prototype survives. The lesson is not "test the facade too" as a matter of coverage; it is that a boundary
which serializes is a place where types stop being types, and every guarantee stated in terms of a class has
to be re-asked on the far side of it.

## The eighth instance, and the guard that could not see the tier it was in

The optimistic push in the browser client — `WorkspaceHost.commitWithRebase` — retried a refused commit
sixty-four times **with no delay between attempts**. It is the same defect that was found and closed seven
times in the Java tree, in the tier where an adopter's application actually runs, and `RebaseLoopsWaitTest`
could not see it because that guard walks `.java` files.

The fix is the Java `SyncRetry`'s sibling, and it carries both of that type's findings rather than only the
obvious one. Jittered exponential backoff between attempts, because a retry loop with no delay is a spin and
every contender re-asks the instant the winner lands. And a budget counted in **wall-clock time** rather than
attempts, because how long an attempt takes is a property of the datastore, not of the client: the cap of 64
was ample against an in-memory server and would have been silently lossy against a durable one. Giving up now
throws `SyncNotConvergedError` carrying attempts beside elapsed, which is what separates losing repeatedly to
busy peers from a server that has stopped keeping up.

One thing the fix could do that the Java original could not when it was written. `ConflictError.reason`
landed earlier in this same stretch of work, so the loop can now tell a stale base from a held lock. A commit
refused because another client holds the sync lock is **not stale** — the head has not moved, updating returns
`UP_TO_DATE`, and it cannot release someone else's lock. Only the wait helps, so that branch waits and
re-commits without the round trip. `already-exists` and `last-admin` are not contention at all and now
propagate instead of consuming a budget against an answer that will not change.

### The fourth exemption

Then the guard, widened to scan `.ts` alongside `.java`. It failed immediately, on a file nobody was looking
at: the Tier-WB browser torture harness had **hand-rolled its own copy** of the loop — sixty-four immediate
retries — in a harness whose entire purpose is running several actors against one project. Reading it turned
up two defects the SDK verb does not have: it retried on *every* exception rather than only a conflict, so a
network fault or a validation error spun it too, and a hard conflict was retried to exhaustion instead of
being reported. It is now four lines delegating to the facade.

That is the ninth instance of this one defect, and the fourth time this guard's **scope** has been the thing
that hid one. The pattern does not vary: test sources were excluded by a rationale that was true of one file
and false of another; then a file extension was assumed and never written down at all. The second is worse
than the first. A stated exemption can be argued with, and an unwritten one reads to the next person as
coverage.

So the scan is by language rather than by one language, and it now carries a **population floor** — it asserts
it found sources of each scanned kind before asserting anything about them. That check is not decoration: a
guard whose filter stops matching finds nothing, and finding nothing is indistinguishable from finding
nothing wrong. Falsified both ways, each watched red: delete the browser loop's pause and the guard names
`workspace-host.ts` by line; narrow the filter back to `.java` and the floor fails saying it proved nothing
about `.ts`.

### The rule

A guard's scope is part of its claim, and the scope is the part that decays silently. The assertion was
honest every time — every rebase loop it scanned did declare its retry policy — while the sentence a reader
took from a green build ("every rebase loop in the tree") got quieter each time the tree grew a tier the walk
did not reach. Which is why the floor matters more than the widening: the widening fixes today's blind spot,
and the floor is what makes the next one loud.

## Sweeping the rest of the tree, and finding the needle was a scope too

The widened guard had just caught a ninth instance of the no-wait retry loop. The obvious next question was
whether the widening had gone far enough, so the sweep was run deliberately rather than waiting for the next
task to open the right file — which is how three of the previous instances were found.

Two sweeps, both by the guard's own rule rather than by eye. The first applied it to every file type the guard
does **not** read — `.mjs`, `.js`, `.svelte`, `.vue`, `.md`, `.py`, `.sh` — and the second dropped the verb
names entirely, asking instead for the *behaviour*: a loop that reacts to a refusal, talks to the server, and
never waits.

### What the sweeps found, at their true size

The file-type sweep found three loops, and **none of them was a defect**. Two are in the Tier-WA torture
harness and one in the merge-core parity harness, and all three are legitimate — for two different reasons
that are worth separating. The parity loop is not a retry loop at all: one golden fixture per iteration
against a fake endpoint that always accepts. The WA loops genuinely cannot race, because that harness runs one
actor's step at a time on one thread against an in-memory server. They also have a second, independent reason
that the Java cases did not: the harness's contract is that a failure reproduces from its seed — *"a seeded
PRNG; no `Math.random` / `Date`"* — and `SyncRetry` jitters with `Math.random` and bounds itself with a wall
clock. Adopting it there would make a failing seed stop reproducing.

The behavioural sweep produced sixteen candidates. Fifteen were false positives of a kind worth naming,
because they are what a looser needle buys: crash-point walkers, where the caught exception is an injected
fault and the next iteration is a different experiment; invariant tests, where a refusal *is* the recorded
outcome and retrying would destroy the measurement; and a contract-check list, where the catch records which
check failed. An early version of the sweep also flagged a dozen loops on `Array.push`, which is the same
lesson in miniature: a needle chosen for what it matches is not the same as a needle chosen for what it means.

### The tenth instance, and the fifth exemption

One candidate was real, and the guard could not see it for a reason that had nothing to do with file
extensions. `FleetThroughputBenchmarkTest` retries a refused commit in a `while (true)` with no wait — and
reconciles by calling `headOf` rather than `update`. The guard's needles were `.commit(` **and** `.update(`.

So the needle was a scope, chosen the same way the file extension had been: from the loops that had been read.
That is the fifth time this one guard's scope has been the thing that hid an instance, and the first time the
scope was not a directory or a file type but a *vocabulary*.

Both spellings now count. The widening costs six markers on loops that are not retry loops, and that cost was
accepted rather than engineered around. The tempting alternative — read the `catch` body for a `return`, and
suppress the loop if it terminates — is a guard whose own correctness would need a guard, and the false
positives it would remove are ones a reader can dismiss in a second.

The benchmark itself keeps its spin, with a note saying why. It is measuring the per-project serialization
ceiling and the retry tax that climbs with fleet size; a backoff there would measure the backoff schedule
instead. It is also the load generator that produced the finding `SyncRetry` exists for. That is a third
legitimate answer alongside "cannot race" and "not a retry loop", and it is exactly the reasoning that was
once written into the guard as a **rule over a directory** and hid two instances. It is fine as a note on a
loop; it was never fine as a rule over a directory.

### The rule

A guard has three scopes, not one: which files it reads, what it looks for in them, and what it accepts as an
answer. All three decay, and only the first is obvious. This one had its directory scope corrected twice, its
file-type scope once, and its vocabulary scope not at all until someone went looking — and the vocabulary was
the one no population floor could have caught, because the walk was finding the file the whole time and
reading past the loop inside it.

Which is the argument for sweeping on the *behaviour* at least once, even knowing it returns mostly noise.
Fifteen false positives cost an afternoon of reading. The one true positive had been sitting in a benchmark
for as long as the benchmark had existed, in a tree with a dedicated guard for exactly that defect.

## Running the tier that had stopped running

The previous entry ended by admitting the two JavaScript harnesses had been syntax-checked and not executed,
because the J2CL bundle they load could not be built offline. Building it turned out to be the finding.

The transpile had not succeeded since **2026-09-02, 184 commits back**. Three workflows build that bundle as
their first step — `transpiled-engine`, `browser-e2e`, `starter-template` — so all three had been failing at
it, and everything behind them had stopped: five parity harnesses, the Tier-WA torture soak and its shrinker
self-test, the WB/WC browser exercises, the starter template's verify. That is the tier which decides whether
the transpiled engine still agrees with the Java one, and it had been dark the whole time while
`mvn verify` stayed green.

### Two causes, one hazard

The profile copies a hand-picked closure of `repository-core` and `repository-client` into `target/browser-src`
and hands it to J2CL. One of the picks is a **wildcard**, `api/*.java`, so a type added to that package joins
the browser build without anyone choosing it.

`ProjectManagementEndpoint` was added there and imports `repository.security.Role`, which is deliberately not
copied. That was the first failure, and it was not mine.

The second was. `SynchronizationController` grew a lease heartbeat on a shared `ScheduledExecutorService`
earlier in this same stretch of work — a daemon thread, which J2CL cannot emulate. It reached the browser
closure through the identical wildcard. Nothing browser-safe references it, the entrypoint reaches
`ProjectSpace` and never the controller, and the browser's own sync loop is `WorkspaceHost` in TypeScript. It
is host-shaped in exactly the way `RealtimeSynchronizer` is — already excluded for that reason — so it now
sits beside it. The POM's prose still described the controller as part of the browser-safe closure; that was
corrected rather than preserved.

Worth stating plainly: **a defect I introduced sat undetected because a tier was already dark for someone
else's reason.** The two are independent, and the second was invisible only because the first had already
stopped the build. That is what a dark tier costs — not one missed defect but every defect after it.

### The guard, and where it goes

The build *does* catch both. That is how they were found. But only under `-Pweb-engine-mergecore`: a profile
`mvn verify` does not run, needing the J2CL toolchain, a network fetch, and twenty minutes. A check nobody
runs locally reports days late through a red workflow, in a repository where a green `mvn verify` is what a
contributor believes.

So `BrowserSourceClosureTest` asks the same two questions in milliseconds with no toolchain: every Vellum
import in a copied source resolves inside the copied set, and no copied source reaches a JDK type J2CL cannot
emulate without carrying `@GwtIncompatible`. It cannot prove the transpile succeeds — J2CL has its own reasons
to refuse — and it does not try. It proves the two things that actually broke it, in the commit that would
break them.

`java.io` is deliberately absent from the host-only needle. `Serializable` is emulated and the streams are
not, so a blanket entry reports a dozen perfectly fine records — and a guard whose first finding is noise
teaches its reader to skim the real one. Both checks carry floors: the POM parse, the resolved population per
source root, and — for the host-only rule — that at least three copied files were found reaching a host type
*with* the marker, since a needle that has drifted otherwise returns a clean bill over nothing.

### What the tier said once it ran

All five parity gates agree with the Java goldens (19/19, 19/19 behind the worker RPC boundary under the write
lock, 19/19 through the stateful session loop, 19/19 over the async store loop including reload, 18/18 on
conflict/resolve). Tier WA converges 19/19 and 59/59 on the soak. The shrinker self-test minimises a planted
fault from 71 steps to 1, deterministically. Nothing had rotted behind the outage — which is the good news,
and is also exactly why nobody noticed.

### Two ways to hang a build, and one of them is mine

The first rebuild deadlocked: every worker thread parked, thirteen seconds of CPU across fourteen minutes. The
earlier failed run's shutdown hook had half-deleted a JRE entry in the j2cl disk cache, and a task then waited
forever on a cache entry that would never become ready. The POM already documents that an interrupted build
leaves a permanent zero-byte `failure` marker and sweeps those before each run; this is a *different*
corruption, and it is worse in one specific way — it hangs instead of failing, so there is no error to search
for. Recorded, not fixed.

The second deadlock was mine and simpler: I started `mvn clean verify` at the repository root while the
transpile was running, and `clean` deletes `vellum-engine-mergecore/target`, which is where the j2cl disk
cache lives. It wiped the cache out from under the running build. Once nothing was competing, the bundle
transpiled in **11.5 seconds**.

### The rule

An opt-in profile is a tier with no floor under it. Every other verification claim in this tree is defended by
something that fails when the claim stops being checked — a population floor, an anchor that must resolve, a
row that must reproduce. The browser closure had none: its only check lived behind a flag, so the failure mode
was not a red build but a *quiet* one, and quiet lasted 184 commits. The fix is not a better profile. It is
that the cheap half of what the expensive build proves should run where everybody runs it.

## Sweeping the other opt-in profiles, and finding mostly discipline

Having found one opt-in profile dark for 184 commits, the obvious question was how many others were. Eight
profile declarations exist across the tree, resolving to eight distinct profiles, and every one is manual —
none activates by default. Four are named by a workflow (`web-engine-mergecore`, `tycho`, `postgres-it`,
`ci`); four are named by none (`web-engine`, `web-engine-proto`, `swt`, `emf-regen`).

Each was run rather than reasoned about. The answer is much better than the last entry would suggest, and the
one real finding is not a profile at all.

- **`web-engine-proto`** builds clean. It is a finished probe and behaves like one.
- **`emf-regen`** works. Regenerating is idempotent except for one unused import the generator now adds and
  four EMF plugin-scaffolding files it writes into `src/main/java` that are neither checked in nor ignored, so
  running it leaves the tree dirty. A papercut, recorded rather than fixed.
- **`swt`** cannot build anywhere but its author's machine — it resolves p2 artifacts from
  `file://S:/repos/emf-maven-repo/repository`, a Windows drive path in the root POM. That is **documented**:
  the module's README tells you to mirror them before your first `-Pswt` build. A prerequisite, not a silence.
- **`web-engine`** fails, and its README says it will: the transpile "stops only on the normal JRE-emulation
  cost (29 errors / 11 files)". The *shape* has drifted — it now dies resolving `repository-*` packages before
  it reaches those errors — but the module is a superseded prototype whose successor is the one that ships.
- **`tycho`** failed here in the best possible way. It refuses to run at all against stale installed jars,
  with a message naming the fix: *"the RCP bundles resolve it from there, not from the reactor, so this build
  would test the installed copy and pass."* That is the exact discipline this whole area is about, already
  built, years of instinct ahead of the profile that went dark.
- **`ci`** and **`postgres-it`** run.

### The finding was one level down

`postgres-it` runs — and every one of its five tests **skips**, because the class disables itself when
`POSTGRES_URL` is unset. That is correct locally; the suite needs a real PostgreSQL. In CI a service container
provides one and the step sets the variable.

Nothing asserts that it still does. Delete that `env:` block, or rename the variable on one side only, and
JUnit skips the class, Surefire reports five skipped rather than five failed, Maven exits 0, and the job is
green having tested nothing. **A check that does not run looks exactly like a check that found nothing wrong**
— the same sentence as the transpile outage, one level down.

This job has already survived one version of it: it once provisioned a real PostgreSQL, set the variable, and
ran no tests because it passed a property Surefire ignores, which is why `SurefirePropertyNamesTest` exists.
`InvocationInventoryTest` asks whether a gate is *reachable*. Neither asks whether an invoked suite *executed*.

`EnvGatedSuitesAreWiredTest` asks it: every self-disabling test class a workflow runs must have its enabling
condition set in the step that runs it. Both JUnit gates count, because they skip identically. Benchmarks are
untouched — they gate by design and no workflow invokes them, and demanding CI wire something CI is not
supposed to run would be the wrong rule.

### Two things the guard taught while being built

Its first version put the population floor *before* the finding, so unwiring the only wired suite dropped the
count to zero and the floor fired first — blaming the scan for exactly the defect the test exists to report. A
guard that reports the wrong cause is worse than a guard that reports late. The order is now finding first,
floor second.

Then the full reactor went red on `InvocationInventoryTest`, which counts gated tests by matching the
annotations' `named = "…"` text — and my new file's *javadoc* quoted that text three times while gating on
nothing. The verification map's counts stopped reconciling because a file documenting the annotations read as
a file using them. `RebaseLoopsWaitTest` solves this by excluding itself; here the cheaper half was enough,
keeping the needle out of the prose. Worth noting that the tree caught it: a scanner-matches-its-own-vocabulary
bug in a brand-new guard was found by an old one, in the same build.

### The rule

Darkness has grades, and only the worst grade is a bug. A profile that fails loudly is fine. A profile that
cannot run outside one machine is fine *if the README says so*. A prototype that does not build is fine if its
status says it does not. What is never fine is the state the transpile was in and the Postgres suite could
reach: **runs, reports success, and verifies nothing.** The sweep's value was not the count of broken profiles
— it was learning that seven of eight were defended, and finding the eighth silence somewhere the word
"profile" never appeared.

## Correcting a number nobody could have noticed was wrong

The profile sweep reported that `vellum-engine-web`'s documented failure had drifted. Going to fix it started by
finding that half of what I had reported was my own invocation.

I ran `mvn -Pweb-engine -pl vellum-engine-web package`. The README documents
`mvn -Pweb-engine -pl vellum-engine-web -am package` — **with `-am`** — and without it the sibling modules resolve
from the local repository instead of the reactor, so the first errors I reported ("package
`com.humanfactor.emf.repository.client` does not exist") were an artefact of the command, not the module. Running
it as documented gave a different failure. Worth recording as a method note: **a sweep that runs each thing its
own documented way finds what is wrong with the thing; a sweep that runs everything the same way finds what is
wrong with the sweep.**

### The marker that hid the real failure

Run it correctly and it failed with `Build failed, check log for failures` and **no diagnostics at all** — no
error lines, nothing under `-X`. That is the permanent `failure` marker: the j2cl plugin keys each cache entry by
a hash of its inputs, writes a zero-byte `success` or `failure` beside the results, and on `failure` refuses
forever without recomputing. My earlier wrong-command run had poisoned the cache, and every run after it was
answering from that poison.

`vellum-engine-mergecore` has an antrun step that sweeps those markers before each transpile, written after the
same trap was sprung there, with a comment saying an interrupted build "leaves a repository that cannot build
again until someone deletes a file they have no way to know about." `vellum-engine-web` never got it. So the
containment existed, in the module next door, and the module without it was undiagnosable by construction. It is
ported now, and the effect was observed rather than assumed: a cache carrying three `failure` markers went from
zero diagnostics to the real error census in one run.

### What the module actually does

From a cold cache: **8 errors in 2 files, and none of them are ours.** The transpile dies inside
`com.google.elemental2:elemental2-core:1.2.1` — `AsyncGenerator` and `AsyncIterator` cannot see
`elemental2.promise` — and stops there, so no Vellum source is ever evaluated. Bumping elemental2 to 1.3.2 makes
it worse (13 errors, 3 files, same cause) and was reverted rather than left as unexplained churn; there is no KIE
fork of elemental2 on Central to match the KIE plugin against.

The README said the transpile "stops only on the normal JRE-emulation cost (29 errors / 11 files — mostly classes
that should be excluded, plus ~5 one-line emulation gaps)". That was true when written. It is now wrong in the
way that matters most: it describes the failure as **ours and nearly finished**, when it is **a third party's and
never reached**. A reader deciding whether to pick this work up would have been told the remaining job was five
one-line emulation gaps.

### Why the fix is the record, not the build

The module is superseded. `vellum-engine-mergecore` transpiles a hand-picked source closure instead of depending
on the reactor's jars, it builds in 11.5 seconds, and the parity and torture harnesses drive it on every push.
Making the older prototype transpile means fixing a third-party artifact's compatibility with a plugin fork — an
unbounded job, on a module in no workflow, whose successor already ships. So the README now says what is true:
superseded, does not build, stops here, and the earlier finding it records — that the KIE plugin cleared the
`-source 8` language wall — is still the reason its successor works.

### The rule

A recorded failure is a claim like any other, and it decays like any other — except that nothing checks it,
because a number in a README about a profile nobody runs is exactly as green as a number that is right. The
transpile outage was a check that ran and verified nothing; this is a *finding* that was written down and then
quietly stopped being the finding. Both are the same failure of the same kind: **the artefact stayed, and the
thing it described moved.**

## A repository that pointed nowhere, and the second thing it was hiding

The profile sweep recorded that `swt` "cannot build anywhere but its author's machine", on the strength of a
root-POM entry resolving p2 artifacts from `file://S:/repos/emf-maven-repo/repository`. Checking that path
properly showed the claim was wrong, and the entry was worse than machine-specific.

**The claim was wrong.** The module's README documents a one-time setup — `mirror/install-emf-ui.sh`, which
downloads the two p2-only EMF UI bundles from the Eclipse site and installs them into the local repository with
curated POMs. Running it takes seconds, and `mvn -Pswt compile` then succeeds here. I had reported a
prerequisite as an impossibility, for the same reason as the `-am` error one entry earlier: I ran the profile
without doing what its README says to do first.

**The entry was three faults at once.** Dead: `-Pswt compile` was verified to succeed with the whole
`<repositories>` block removed, because the artifacts come from the script, not the mirror. Machine-specific: an
absolute path to one Windows drive, in the POM every build in the tree reads, when Maven provides
`~/.m2/settings.xml` for exactly this and it costs nobody else anything. And **malformed**: `file://S:/…` parses
as authority `S:` with path `/repos/…` — it names a *host* called `S:` and drops the drive letter entirely. The
correct spelling is `file:///S:/…`. It resolved nowhere on any operating system, including its author's.

It was not inert while it sat there. Maven consults declared repositories on every cache miss, so a contributor
who had not yet run the setup script was told the artifact was missing *"in emf-p2-mirror
(file://S:/repos/emf-maven-repo/repository)"* — pointed at a drive they do not have, instead of at the one
script in the module that needs it. **A dead entry that misdirects the exact person who trips over it is worse
than no entry at all**, and that is what makes this a defect rather than untidiness.

Removed, with the reasoning left in the POM where the block used to be. The rest of the tree turned out to be
clean on this: `.mvn/maven.config` reaches the vendored plugin repository through
`${maven.multiModuleProjectDirectory}`, and the root POM already documents why a `file://` `<pluginRepository>`
was rejected in favour of a repo-relative tail. The discipline was there; one entry predated it. That is also
why no guard was added — a one-off in a tree whose other build config is portable does not have a population to
defend, and a guard with no population is a row that costs seconds forever to prove nothing.

### What running one more phase found

`-Pswt compile` passes. `-Pswt test` did not: thirteen errors, in a module whose README promises the opposite —
*"without one it `Assume`s out (skips) so `-Pswt test` stays green on a headless box."*

The skip guard caught `SWTError`, which is what a missing **display** throws. A missing SWT **native library**
is not that: it surfaces as `UnsatisfiedLinkError` inside `Display`'s static initializer, so
`ExceptionInInitializerError` on the first touch and `NoClassDefFoundError` on every one after — both
`LinkageError`s, neither an `SWTError`. On any container without the GTK natives, which is most of them, the
class errored instead of skipping.

Both branches are now caught and, deliberately, kept apart: they need different fixes — install a display, or
install the platform's SWT fragment — and an abort message that conflated them would send a reader to the wrong
one. `-Pswt test` is green headless now: five real tests run, thirteen skip saying why.

### The rule

Two entries ago the lesson was that a sweep should run each thing its own documented way. This is the sharper
version: **it should run each thing all the way through.** `compile` passed and `test` did not, and stopping at
the first green phase would have confirmed the module was fine while leaving a false promise in its README and
an uncatchable error class in its tests. The mirror path was the question asked; it was the second thing found
that was worth more.

## The scaffolding, and a containment that was already written twice

The profile sweep noted `emf-regen` "works; leaves one unused import and four ungitignored EMF scaffolding files
behind" and filed it as a papercut. It was not one, and the reason is the shape this area keeps producing:
**the fix already existed, in two of the three modules.**

The EMF generator does not only emit Java. Beside it, it flattens `plugin.xml`, `plugin.properties`,
`build.properties`, `META-INF/` and `icons/` into the output directory — OSGi packaging descriptors a
plain-Maven, JDK-only jar has no use for. `vellum-sdk-emf-sample-edit` and `repository-rcp/emf-codegen` each
prune exactly that, with a `strip-stray-descriptors-from-src` clean execution bound to the same phase and
declared after the generator so it runs second, and the *edit* module's POM even explains why.
`vellum-sdk-emf-sample-model` never got it. So a regeneration there left four untracked paths in `src/main/java`
and a dirty tree, and the next person either commits four files nobody wants or deletes them again without
knowing why they appeared.

Added, copied from the sibling, and all three now regenerate clean — including the third, which is not a reactor
module at all and runs standalone (`mvn -f repository-rcp/emf-codegen/pom.xml -Pemf-regen generate-sources`).
Running that one mattered: it is the module that proved the rule works rather than merely being declared.

### The unused import was not noise

The other half of the papercut was one line: regenerating added `import
org.eclipse.emf.ecore.util.EObjectResolvingEList;` to `LibraryImpl.java`, which nothing in the file uses. Easy to
dismiss, and dismissing it was the mistake.

**A generated file that differs from its generator is a file nobody can read honestly.** With the difference
standing, nobody can tell a regeneration from a hand-edit, and every future regen silently reintroduces it —
which is exactly how it survived. The question is not whether the import is tidy but whether regeneration is
*idempotent*, and it was not.

So the generator's output was accepted rather than trimmed. Checked first that nothing in the tree forbids an
unused import — no checkstyle, no PMD, no `-Werror`, and the module compiles — then run three times to confirm
the generator emits it deterministically and the tree now matches. From here a regen produces **no diff at all**,
which is what makes a future diff mean something.

### Why this one earned a guard when the last one did not

The `swt` mirror path, one entry earlier, was left unguarded on purpose: a one-off in a tree whose other build
config is portable has no population to defend. This is the opposite case. Three modules carry an `emf-regen`
profile, two had the strip step, one did not — a third of the population missing a rule that is written out in
full, twice, a directory away. And the failure is silent in the way that matters most: it surfaces as a dirty
tree after a manual, opt-in command, which is precisely what someone reverts without reading.

`EmfRegenStripsItsScaffoldingTest` requires every `emf-regen` profile to declare the strip execution and to name
each piece of scaffolding in it. Falsified three ways, each watched red: the step removed again, a single
`<include>` dropped, and the profile scan broken so the population floor fires.

### The rule

A comment explaining a fix protects the file it is in. **Only a check protects the files it is not in.** Both
sibling POMs documented this correctly and at length, and the documentation did nothing for the third module,
because prose has no reach. The recurring question in this ledger is which artefact carries a rule across a
boundary — and the answer keeps being the same one.

## Asking whether one drift hid others, and finding the proof of it was vacuous

The previous entry closed by claiming the generated sample sources were idempotent: "ran the generator three
times to confirm the output is deterministic and the tree now matches it." The right next question was whether
the one-line drift had been standing in front of anything else. Asking it showed the proof was worth less than
the claim.

The codegen plugin is **incremental**, and says so quietly: *"EMF model code is up to date (genmodel older than
generated sources); skipping."* Once the first regen wrote the sources they were newer than the genmodel, so runs
two and three **did not run at all**. Three regenerations producing the same diff was not evidence of a
deterministic generator; it was evidence of a generator that had stopped generating. The skip is also
per-module, not per-file — deleting one generated file and regenerating does not bring it back, which is how the
behaviour surfaced.

### The real comparison, and what it says

The only way to compare a tree against its generator is to delete the generated sources and generate from empty.
Doing that produced all 50 files, of which **47 are byte-identical to what is committed**. So the answer to the
question is no: the `LibraryImpl` import was not hiding other drift, and the sample sources really are the
generator's output.

The three that differ are the `@generated NOT` customizations — `LibraryImpl`'s books-as-a-subset-of-stock,
`WriterImpl`'s derived `name`, `WriterItemProvider`'s label — 112 lines of hand-written behaviour that survive an
ordinary regen only because JMerge merges fresh output *into* the existing file. A from-empty run has nothing to
merge into, so they vanish. That is expected. What matters is whether anything notices, and each was stripped in
isolation to find out:

| stripped | fails |
|---|---|
| `WriterImpl.getName()` | `ExtendedLibraryModelSmokeTest.factoryCreatesTypedInstancesAndMaintainsTheOpposite` |
| `LibraryImpl` books ⊆ stock | `ExtendedLibraryEditSmokeTest.adapterFactoryExposesContainedChildren` |
| `WriterItemProvider.getText()` | `ExtendedLibraryEditSmokeTest.writerLabelKeepsTheGeneratedNotHandEdit` |

All three are held, one by a test named for the purpose. The hand-written surface that no regen-and-diff can ever
see is the part of this module best defended, which is the right way round.

### What was actually wrong

Nothing in the tree. What was wrong was **a piece of evidence in this ledger**, written one entry earlier, that
did not support its conclusion. The conclusion happens to be true — the from-empty run establishes it properly —
but it was true by luck rather than by the check, and a reader would have taken "ran it three times" as meaning
something it did not.

So the finding is recorded where the mistake gets made: in the POM's `emf-regen` profile, saying that the plugin
skips silently, that a clean regen diff is usually evidence nothing ran, that a real comparison needs a
from-empty run, and that the three customizations will disappear in one and are held by three named tests.

### The rule

**A verification is not the thing it verifies, and a repeated verification is not a stronger one** — running a
check three times multiplies its evidence only if it ran three times. This tree already knows the general form:
population floors exist precisely because a scan finding nothing looks like a scan finding nothing wrong. This
was the same error in the smallest possible space, made by the person who had just spent four entries writing
floors for other people's checks, and caught only because someone asked what the first finding might have been
standing in front of.

## Looking for the same skip elsewhere, and finding it in the build that runs every time

The previous entry found that the EMF codegen plugin skips silently, which made "regenerate and diff" no
evidence at all. The question that followed — where else does a generated artifact's currency rest on a check
that can quietly not run — turned up three things, and the important one was not in the generators.

### The generators are fine, and one earlier claim needed the same correction

Five trees hold generated sources: the two sample modules and the three RCP `org.eclipse.emf.examples.library*`
bundles. Two entries ago I reported the RCP harness "leaves the tree clean" — the same *shape* of claim that had
just turned out vacuous, so it had to be re-checked. It holds: that harness does **not** skip, ran twice without
one, and a from-empty regeneration of all 54 files reproduced the tree.

Five of those 54 differ, four of them exactly their `@generated NOT` members — one marker removed per marker the
file carries, which is what a from-empty run should do. The fifth had no marker at all:
`EXTLibraryModelWizard` differed by **two lines of formatting**, a brace the generator puts on its own line.
Nothing depended on it, and that is the point — it was the only difference in five trees that nothing explained,
and it made "does the tree match its generator" a question with a footnote. Converged to the generator's output,
so the answer is now yes, without one.

### The real find

`ConfigTest#theCommittedReferenceMatchesTheGeneratedTable` is the drift pin for `docs/config-reference.md`. It
re-derives the table in-process from `VellumConfigKeys.SCHEMA.toMarkdown()` and asserts the doc contains it, so
the derivation cannot go stale. But it located the doc as a fixed `"../docs/config-reference.md"` from one
module, and **skipped when that path missed** — with a stated rationale about unusual build layouts.

Move the doc and the test reports `Skipped: 1`, `BUILD SUCCESS`. Verified rather than reasoned about. Unlike the
codegen plugin, this runs in `mvn verify` on every build, which makes it the most load-bearing instance of the
pattern found so far: the check that keeps a generated document honest could stop running because the document
moved.

The skip was compensating for the fragile part, not for a real invocation mode. So the locator now walks up to
the repository root, and a doc it cannot find is a **failure** naming where it looked. Falsified both ways: the
doc removed fails rather than skips, and a mangled table row is still caught.

### Two skips that were left alone, and why

`ContainerBuildTest` skips when no module has been packaged, and says so in the message: *"Reported as a skip
rather than a pass: nothing was verified here."* `DeadApiScanLedgerExclusionTest` skips when the Python scan is
not in the checkout or does not finish, with a comment above it noting that a tool failing to launch must not
read as "no candidates". Both are **decisions, recorded** — they cover real invocation modes (`mvn test` without
`package`; a checkout without the tool), and the reasoning is written where the reader meets it.

That distinction is the whole of it. A skip is not a defect; a skip standing in for a fragility is. Converting
every assumption to an assertion would have made the build fail for people running `mvn test`, which is not what
any of this is for.

### The rule

The previous rule was that a repeated verification is not a stronger one. This is its companion: **a
verification's weakest link is usually not the comparison, it is the lookup in front of it.** All three checks
here compare correctly and provably; what varied was whether they could find the thing to compare, and whether
not finding it was treated as an answer.

## The soak caught a flake, in the test that exists because of a flake

A daily mail: *flake-hunt: All jobs have failed.* The job had not broken — it had **worked**, on two consecutive
nights, and reported the finding the only way a workflow can.

It did not find what it was built for. The Hessian framing failure that motivated it has still never recurred.
What failed was `ClosedConnectionRetryTest.aRequestWhoseConnectionDiesBeforeAnyResponseIsSentAgain` — run 5 of 12
on one night, run 2 of 12 on the next — a test whose whole subject is surviving a connection that dies.

### One missing header

The surefire report from the artifact gave the whole answer, which is the argument for uploading it. The client
had retried, and *the retry had also got EOF*:

    TransportException: ... (retried once after the connection closed with no response)
      Caused by: IOException: HTTP/1.1 header parser received no bytes

The fake server in that test closes the connection after every answer — deliberately, to model the staleness the
real defect came from — while advertising HTTP/1.1's default of keep-alive. So the client pooled a socket the
server had already finished with. Whether it noticed the FIN before reusing it is scheduling: unloaded it always
did, and the second request reached the server, was dropped, and the retry became request three. Under load it
sometimes did not, and the stale socket's EOF consumed the client's single retry **before the deliberately
dropped request had been sent at all**. Two no-response events, one retry, and a red build.

The class javadoc had said, in as many words, that the race was not reproducible on demand but its observable
was, and that the fixture "states the behaviour rather than gambling on the timing". That was true of the
assertion and false of the fixture around it. The server now says `Connection: close`, which is only the truth
about what it is about to do.

### Measured, because forty repetitions had already said the wrong thing

Running the test alone forty times found nothing — the same answer the original author got, and the reason this
took a soak to surface. So the scenario was driven in a loop against the real client with the header as a toggle:

| | unloaded | under CPU contention |
|---|---|---|
| without `Connection: close` | 300/300 pass | **8 of 1200 fail** |
| with it | 300/300 pass | 0 of 1200 |

The unloaded column is the finding as much as the loaded one. A test that passes three hundred times in a row in
isolation and fails one run in three of a full reactor is not lightly flaky; it is *load-conditional*, and no
amount of repeating it the easy way will say so.

### What was deliberately not changed

A client whose one retry is spent on a stale pooled connection has none left for a genuine transient. That reads
like a defect and is not one here: in production the stale connection **is** the transient, and one retry clears
it. It took a fixture manufacturing two consecutive faults to make it fail. Widening the retry budget on the
strength of a fixture artefact would trade a real guarantee — the sibling test pinning that a dead server is
reported rather than retried forever — for an imagined one. Recorded in the class instead.

### The rule

**A red nightly is a product, not a fault.** This job reproduced nothing for weeks, which is exactly what it
looks like the day before it hands you a defect nobody was hunting. The instinct it tests is the one that says a
recurring failure mail is noise to be silenced; the correct reading was that a machine had been patiently doing
the one thing no developer's laptop could, and had found something on the second night it ran.

---

## Writing down the benchmark harness, and finding the picture of it had drifted

Documenting the performance suite meant counting it, and the count did not match the drawing. The suite's index
diagram, `docs/diagrams/benchmark-index.svg`, depicts fifteen benchmarks fed from the shared fixture. There are
twenty JUnit benchmark classes. The five it omits are `PayloadSizeBenchmarkTest`,
`FrameCompressionGranularityBenchmarkTest`, `PostgresLatencyBenchmarkTest`, and — the two that matter most —
`FleetConnectionPoolBenchmarkTest` and `HundredClientContentionBenchmarkTest`, which are the **largest classes in
the suite** and the source of most of the sizing guide's rules.

### Why nothing caught it

`SizingGuideTest.everyBenchmarkAndGateTheGuideCitesStillExists` already fails the build when a benchmark the
sizing guide *cites* stops existing. That is a check in the right family aimed at the wrong artefact: it verifies
that every name in a prose page resolves to a class, and says nothing about a class that exists and is absent
from a picture. The two failures are opposites — a dangling citation and a missing member — and only one of them
has a guard.

### The counts nobody could reconcile on sight

Three different true numbers describe this suite, and they were being used interchangeably:

| Number | What it counts |
|---|---|
| 24 | benchmark classes in the tree, including four `main` programs in the sample |
| 20 | JUnit benchmark classes |
| 18 | classes behind `-Dvellum.bench=true` (16 at class level, 2 at method level) |
| 27 | *test methods* behind that gate — the figure `verification-map.md` quotes |

The map's 27 is correct and was verified rather than trusted: 31 `@Test` methods across the benchmark classes,
less the ungated commit-ceiling benchmark, less the ungated lease-exclusion check that lives inside a benchmark
class, less the two behind the PostgreSQL gate. The one place a reader would go wrong is assuming the column
counts classes; it counts tests, and the note now says which is which at every point it gives a number.

### Two things left as they are

The diagram was **not** silently redrawn. A picture that has drifted is evidence about how this repository fails,
and correcting it in the same commit that discovered it would have left no trace of the shape. It is recorded in
the new note instead, in the section about what the harness does not do.

And no guard was added for it. A check that every benchmark class appears in an SVG would be a checkable claim,
but the honest cost is that it pins a hand-drawn diagram's contents to a naming convention, and this tree already
has one guard failing for the wrong reason when prose and pattern collide. The finding is written down where
someone redrawing the diagram will read it.

### The rule

**A guard aimed at one artefact says nothing about its mirror image.** The citation guard and the membership
guard look like the same check from a distance: both are about a name and a class agreeing. One catches a
reference to something that is gone; the other would catch something present that nothing references. This
repository has the first and not the second, and the gap is exactly wide enough for a diagram to fall through.


---

## Writing down the torture harness, and finding its own package had stopped describing it

Documenting the harness for the people who read its failures meant reading the package it lives in, and the
package still describes a prototype. `it/torture/package-info.java` opens by calling itself "a Tier-A skeleton",
and lists under **Deliberately stubbed** five things it says are follow-on work:

| Said to be follow-on work | Actually |
|---|---|
| the EMF driver | Tier B, built, with its own convergence tests |
| crash/restart via `enableDurability` | one of four fault axes, alongside power cut |
| the richer operation-type generator | built, with an adversarial cross-element mode |
| real-thread contention | `BarrierRunner`, the only runner that can produce a lost-update interleaving |
| the serial-replay reference oracle | one of the eight `ConvergenceOracle` layers |

The design note beside it is correct and has been kept correct through every realization. The javadoc four
directories away from it has not moved since the spine landed.

### Why this one is worse than it looks

A stale design note is read by someone who came looking for a design note, and this repository has a ledger
precisely because that drift is expected. A stale `package-info` is read by someone who just opened the package
to work in it, and it is the first thing they see. Nothing guards it: no test cites it, no link checker resolves
it, and its claims are about *absence* — "this is not built yet" — which is the one kind of claim that cannot
fail a build. A missing feature that is documented as missing looks exactly like a feature that is documented as
missing and is present.

It is also the second instance of the same shape in three notes. The benchmark suite's index diagram omits five
classes; this package's javadoc omits five realizations. In both cases a *citation* guard exists — the sizing
guide's benchmark references are checked — and in both cases the thing that drifted was a claim about
membership, which no citation guard can see.

### Left standing, and why

Not corrected in this commit. Rewriting the paragraph would take about two minutes and would leave no trace of
the shape, and the shape is what the new note is for: it now has a section naming the stale claim, so the next
person to open that package has one document telling them the other is out of date. A correction that erases its
own evidence is worth less than the evidence.

No guard was added either. A check that a `package-info` does not claim something absent that is present would
have to parse English, and the honest version of it — "every file listed as stubbed must not resolve to a type"
— pins prose to a pattern, which this tree has already had fire for the wrong reason once.

### The rule

**A claim of absence cannot fail.** Every other kind of documented claim has something on the other side of it
that can disagree — a type that must exist, a number that must match, a citation that must resolve. "This is not
built yet" has nothing to check it against, so it stays true-looking forever, and it stays true-looking
*specifically* in the moment it becomes false.


---

## Two shipped, CI-gated tiers that two documents still call deferred

Writing up the browser torture tiers meant reading them, and two documents describe an apparatus that has been
overtaken.

`vellum-client-web/torture/README.md` closes with a section headed *"Deliberately deferred (the design note's
build order): the real-browser tiers **WB** (OPFS / IndexedDB / worker) and **WC** (multi-browser)."* Both are
built — `e2e/run-wb.mjs` (540 lines), `e2e/wb.browser.ts`, `e2e/run-wc.mjs` (373 lines) — and both run in
`browser-e2e` on every pull request, at roughly 8 s and 6 s.

The design note's **Prototype status** section is stale in the same direction and on three separate counts:

| It says | Actually |
|---|---|
| "~300 lines of self-contained Node ESM" | 981 |
| "8 default scenarios" | 19 |
| "a `--soak` (30 seeds × 5 actors × 8 rounds)" | 40 soak specs, 59 total, at 5 × 8 × 5 |
| implicitly, that WA is the tier that exists | WA, WB and WC all exist and all run in CI |

The numbers are the ordinary kind of drift this ledger was opened for. The last row is not: it is the third
instance in three consecutive notes of the same shape.

### The shape, now that there are three of it

| Where | The claim that outlived its subject |
|---|---|
| `docs/diagrams/benchmark-index.svg` | A picture of the suite omitting five classes, two of them the largest |
| `it/torture/package-info.java` | Five built realizations listed as *deliberately stubbed follow-on work* |
| the SPA torture README and design note | Two shipped, CI-gated tiers described as deferred |

All three are claims about **absence**, and absence is the one thing this tree cannot check. Every other
documented claim has something on the other side that can disagree: a type that must resolve, a number that must
match, a citation that must exist. "Not built yet" has nothing to contradict it, and it reads exactly the same on
the day it stops being true.

There is a second common factor worth naming, because it suggests where to look for the fourth instance. In each
case the stale text is the *status* paragraph — the part written last, when the thing was newest, and never
revisited because the substantive sections around it were the ones under review. A note's argument gets audited;
its "current state as of writing" does not, and it is the sentence a reader trusts most.

### Left standing

None of the three corrected in place. The evidence is worth more than the tidy text, and correcting them one at
a time would have produced three commits each erasing a data point in a pattern that only became visible at
three. The new note names the drift in its own closing section, so a reader reaching either stale document from
the index has already been told.

What this does argue for is not a guard. It is a habit: **a status section should carry the date it was last
checked, or not exist.** An undated status claim is indistinguishable from a current one, which is precisely the
property that made these three survive.

### The rule

**The paragraph a reader trusts most is the one nothing audits.** Design notes here are read against the code
because the ledger schedules it; their status sections are read against nothing, and they are where a document
makes its most concrete and most perishable claims.


---

## An inbox of one, standing in for a per-element choice

Writing up the conflict inbox meant checking which tiers can actually answer one, and the coverage matrix and the
code disagree.

[tour-scene-browser-matrix.md](tour-scene-browser-matrix.md) marks scene 14 — *interactive conflict inbox: walk
decisions, choose per element* — as available in the browser, with the conflict parity harness as its evidence.
The browser has no per-decision entry point. `WorkspaceFacade.resolve` takes a **policy string** and applies it to
the whole inbox; so does the host beneath it, and so does the transpiled `WorkspaceSession.resolve(String policy)`
at the bottom. Nothing in any browser package resolves one decision differently from its neighbour.

### Why the evidence looked like evidence

The cited harness does everything right except vary the one thing that matters. It drives a genuine hard
conflict, asserts `decisionCount === 1`, reads the inbox, checks the decision carries both sides, resolves under
`PreferIncoming`, and confirms the inbox clears. Eighteen checks, all sound.

> With **one** decision, a blanket policy and a per-decision choice produce the same answer. The test passes for
> every possible implementation — including one with no per-element capability at all.

The Java scene it is claimed to mirror uses **two independent collisions and resolves them differently**, which is
the only arrangement that distinguishes the two designs. That is not an accident of how the Java scene was
written; it is what the scene is *for*, and its own javadoc says so — "a split a single policy cannot express".

### The shape

This is the same family as the two op-family findings in the browser torture tiers, and it is worth stating as
one rule rather than three anecdotes:

| The claim | The sample that supported it |
|---|---|
| Five soundness properties of the accepted history | Four operation families of six |
| Cross-process convergence | One operation family of six |
| A **per-element** conflict choice | An inbox of **one** element |

In each case the assertion was true of what it ran over, and what it ran over was too narrow to separate the
implementation under test from a weaker one. The first two were found and fixed by asserting the population; this
one is in a document rather than a test, so nothing will find it that way.

### Left standing

The row was not flipped. The matrix's status column is documented as a judgement rather than something guarded,
and the interesting part is not that one cell is wrong but that a one-element sample read as support for a claim
about per-element behaviour. The new note carries that reasoning where someone re-examining the row will meet it.

Nor was a guard added. What would have caught this is not a link check or a name check — both would pass — but a
population floor on the *evidence*: "the exercise cited for a per-element claim must exercise more than one
element." That is a real check and a narrow one, and it belongs to whoever next revisits the matrix rather than
to this note.

### The rule

**A sample of one satisfies every hypothesis about many.** Whenever a claim is about behaviour *across* a set —
per element, per family, per tier, per node — the evidence must contain at least two members that could have been
treated differently, or it cannot distinguish the capability from its absence. The assertion will pass either
way, which is what makes this invisible rather than merely weak.


---

## A migration that cannot fail, and three seams no one owns

Writing up model evolution meant reading the migration path end to end rather than from its specification, and
the code is correct while the story around it has three holes. None is a defect in `MigrationService`, which does
exactly what its javadoc says. All three are things the *missing* operator surface would have had to close, and
they are worth recording before someone builds it and discovers them one at a time in production.

### The recorded metamodel is not updated

`setMetamodel` and `setMetamodelContent` are written in two places: `share`/`uploadMetamodel`, and restore. The
migration path resolves a branch head, migrates it through the strategy, and re-baselines. It never touches
either.

For an ungoverned project that is harmless. For a **schema-governed** one — a project whose commits are validated
against its stored `.ecore`, reconstructed per metamodel id and cached — the conformance gate goes on enforcing
the pre-migration schema against post-migration state. The gate is real and it is wired; it is simply pointed at
the wrong schema from the moment the migration completes.

### Maintenance mode is an assertion, not a quiesce

`isInMaintenance` has exactly one reader in the tree, and it is `MigrationService`'s own guard. Commits,
checkouts, project delete and history purge do not consult it. The specification describes maintenance mode as
the project being "quiesced/locked"; entering it records that an operator believes the project is quiet.

The window is visible in the sequence. `MigrationService` resolves and migrates the head in one critical section
and appends in another. `reBaseline` re-reads the branch head inside its own lock, so a commit landing between
the two gets a **correct parent pointer** on the new version — and a snapshot migrated from the state before it.
The log says the migration was built on that commit. The state says it was not. Nothing reconciles the two.

### A client offline across the cut is not reconciled

Pending operations carry the pre-migration `featureName`. The neutral `Project` is metamodel-agnostic —
`setAttribute(String, Object)` — so replaying them does not throw; it reintroduces the removed feature under its
old name. `CommitValidator` bounds package size and checks referential integrity, and its own javadoc defers
metamodel-type validity to the binding's validator. Which is the first finding again: the validator that would
catch this is governed by the schema the migration did not update.

### Why none of this was caught

Every migration test passes, and each one is sound. They construct `MigrationService` directly, in a single
thread, against an in-memory provider, with an ungoverned project and no offline client. Within that frame there
is nothing to catch. The three findings all live in the space between the service and a caller that does not
exist — `MigrationService` is constructed **only in tests**; no admin verb, CLI command or endpoint reaches it.

### The rule

The note's own framing generalizes past migration, and it is the reason the shipped default deserves suspicion
rather than confidence:

> **A migration that only writes the new state has no claim to falsify.**

§13.5's unbuilt full-fidelity path has a commute property — materialize a version under the old metamodel and
upgrade it, replay the migrated operations onto the migrated base, require agreement — precisely because
operation migration *can* be detectably wrong. Snapshot upgrade plus re-baseline asserts nothing about the
history it supersedes, so a feature removal, a class split and a botched upgrade all produce the same
observation: a new head, and no complaint.

This is the same shape as the entries above it. A check that does not run looks like a check that found nothing;
a claim of absence cannot fail; and a transformation with no preserved invariant cannot be seen to have broken
one.

### Left standing

Nothing was changed. The migration code is not wrong, and inventing an operator surface to hang fixes on would be
a larger change than a documentation sweep should make. The three findings are carried in
[model-evolution.md](model-evolution.md) §7, where whoever builds that surface will meet them, and its §8 turns
each into an instruction rather than a caveat.

---

## Coverage has drifted, and the header said otherwise

Found while appending the entry above: this ledger's header claimed that **all 50 design notes in
`docs/design/` are audited**, and derived the 50 from "53 files minus three named non-notes". The directory now
holds **86** `.md` files. Thirty-one design notes are not mentioned anywhere in this document — not in the
Audited table, not in the RCP reconciliation table, not in any narrative section.

Twenty-two of the thirty-one were written in the sweep of design notes that produced the entries above; about
nine predate it. The list is reproducible in one line — every `*.md` in `docs/design/` whose filename does not
appear as a substring of this file.

### Why it went unnoticed for so long

The number was true when it was written, and it was derived honestly: the header shows its arithmetic
(53 − 3 = 50) precisely so the claim stays checkable. What it did not do is stay checked. Nothing recomputes it.
`DocLinksTest` guards that every note is **listed in an index**, and `RenderedTwinsTest` guards that the rendered
index matches its source — both pass, and neither has any opinion about whether a note has been *audited*.

So the failure is not that someone wrote a wrong number. It is that a derived claim was left standing next to an
unrelated guard, and the guard's green kept reading as cover for the claim beside it.

> **A number that showed its work is still only true on the day it was computed.** Publishing the derivation
> makes a claim checkable; it does not make it checked, and the two look identical in the document.

This is the corpus-level instance of the rule the whole ledger keeps finding at the test level — a check that
does not run looks exactly like a check that found nothing wrong. Here the check ran once, four widenings ago,
and its result was pasted forward.

### What was done

The header no longer claims current coverage. It states what was audited, states the directory's real size, and
points here. Nothing was removed from the table, because everything in it was genuinely audited.

### What is owed

Thirty-one notes read against the code, the way the fifty were. That is a sweep, not an edit, and it is recorded
here as outstanding rather than quietly performed — which is the first time this ledger has carried an open item
since the four it closed above.

A guard is also owed, and it is narrow enough to name: **recompute the header's arithmetic.** Every `*.md` in
`docs/design/` either appears in this file or is one of the named non-notes, and the count in the header equals
the difference. That is the check the header was written to make possible and that nothing has ever run.

---

## The sweep the header was hiding — what 31 unaudited notes actually contained

The entry above recorded that 31 design notes sat outside this ledger and left the sweep as owed. This is the
sweep. **All 31 are now in the table**, the header's arithmetic is recomputed by a test rather than restated by
hand, and the open item is closed.

### The headline is that the notes were right

One finding in 31 notes, and it is a number rather than a claim. That is a genuinely different result from every
previous widening, each of which found more than the sweep before it — and the reason is worth stating, because
it is not that these notes were written more carefully.

**They were written against the code, recently, and most of them by the same pass that was auditing it.** The
first fifty were audited long after they were written, against a tree that had moved underneath them. These were
not. The result says something about *age*, not about virtue, and the next sweep over the same 31 will not be
this quiet.

### The two mechanical checks that caught the first fifty found nothing here

The sweep opened with the two scans that produced most of the earlier findings, run across all 31 notes:

| Scan | Result |
|---|---|
| Backticked identifiers shaped like a Java type, against 2,507 declarations in the tree | **0 genuine misses.** Every unresolved name was a JDK, EMF, browser or upstream platform type, or an enum constant |
| Backticked path-shaped citations | **8 in total across 31 notes**, one of which was the unit `edits/s` |

Eight path citations across thirty-one documents is the finding. The earlier notes cited by **path and count** —
`transport/http/AdminHttpServer`, "eight sub-packages", "fourteen `File.java:NN`" — and that is exactly the
citation style that rots and exactly the style a scan can check. These notes cite by **concept and by link**.
That makes them far more durable and it also makes them **unfalsifiable by grep**: the audit had to be a read,
and a read is what nothing schedules.

> A corpus can become more durable and less checkable at the same time, and the second change is invisible
> because the first one is the reason for it.

### The one finding, and where it lives

`proving-a-test-earns-its-place.md` says "this reactor's **613** Java test sources", twice, in the present tense.
No definition of the corpus yields 613 now: 733 `.java` under `src/test`, 685 `*Test.java`, 652 declaring
`@Test`. Its conclusions survive intact — "fires on 1% of the corpus" is six classes at either size — so what
drifted is only the population's size, honestly measured once and then restated as a standing fact.

It is the same defect as the ledger header corrected in the same sweep, in **the note whose entire argument is
that a selection rule should be measured for its fire rate before it is trusted**. Neither was careless. Both
were computed, published with their working, and never recomputed.

### Two defects in the code the notes describe — both fixed

Neither is in a note. Both were found by checking a note's claim and looking at what it pointed to.

**A javadoc block that had detached.** `SynchronizationController` carried two consecutive `/** … */` blocks
before `withLeaseRenewalEvery`. Javac attaches only the last, so the 1,800-character block documenting
`withPreCommitValidator` — how the pre-commit conformance gate works, where its validator comes from, and a
paragraph on how that sentence had already been wrong twice — was an orphan rendered by nothing, and
`withPreCommitValidator` had no javadoc at all. The orphaned paragraph is the one that ends:

> *A javadoc that names a collaborator is a claim about the code, and it decays exactly like a test does:
> silently, and while everything still compiles.*

It had detached, silently, while everything still compiled. Reattached to its method.

**A pointer to a test file that does not exist.** `errors.ts` explained that its wire-type table is kept as data
"so `errors.test.ts` can assert every exported subclass has an entry". The assertion is real and strong — it
checks both directions and carries a population floor — and it lives in `runtime.test.ts`. There is no
`errors.test.ts`. Corrected.

### One near-miss, recorded because it is the more useful half

A recount of the bench-gated test methods gave **28** where `the-performance-harness.md` says **27**, and the
note is right. `HundredClientContentionBenchmarkTest` declares four `@Test` and gates three; the fourth is an
ungated correctness check, which the note describes in its very next paragraph. The note counts what the gate
*enables*. The grep counted what `@Test` *declares*.

That note had already had two counts corrected before it was committed, which is exactly why the third
disagreement looked like a third error.

> **A recount that disagrees with a careful number is a hypothesis, not a finding.** Check what each side is
> counting before believing the one that was easier to produce.

### What is now guarded

The header's claim is arithmetic, and
[`LedgerCoverageTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/docs/LedgerCoverageTest.java)
recomputes it: the directory's size, the audited count, and the outstanding count, in **both directions** — an
over-claim and an under-claim fail identically. A note added tomorrow fails the build until this file says where
it stands.

That is the guard the previous entry said was owed, and it closes the only open item this ledger carried.

### What it does not guard

**Whether a row in the table is true.** `LedgerCoverageTest` proves every note is *placed*; nothing proves a
placement was earned. That is not a gap a test can close, and pretending otherwise would be this ledger's own
recurring defect committed one level up.

What can be said honestly is the shape of the work: the ten notes predating the design-note sweep got full reads
against the code; the twenty-one written during it got their load-bearing and checkable claims re-verified, which
is a weaker standard and is recorded as such. `testing-the-apparatus.md` — 52 KB, the largest by a factor of two
— got a targeted pass over its structural claims rather than a line read, and its row says so.

> **A sweep that will not say which parts it did lightly is claiming a uniformity it does not have.**


---

## A guard's scope is a claim, and it is the claim least likely to be re-read

Found while answering a question about adding SQLite as a backend, which is not an audit and turned into one.

### The defect

`JdbcPersistenceProvider` wrote the server-wide metamodel catalog through `MERGE INTO … KEY (…)`. That is
**H2-only**: PostgreSQL's `MERGE` requires `USING … ON …` and has no `KEY` clause; SQLite has no `MERGE` at all.
Publishing a metamodel to the catalog, and resolving one by namespace, could not work on a PostgreSQL
deployment — for a repository that ships a PostgreSQL driver and a `postgres-it` Maven profile.

Two statements. Fixed as `UPDATE`-then-`INSERT`, which is the only upsert all three candidate engines accept —
there is no upsert *syntax* they share, and the note carries the three-by-three table that says so.

### Why the guard that exists for exactly this could not see it

`SchemaDialectPortabilityTest` was written after a live PostgreSQL run found **7 of 29 tables uncreatable** —
`BLOB` and `AUTO_INCREMENT`, valid on H2, rejected by PostgreSQL. It scans `VellumSchema.java` for unportable
**types**, because DDL is funnelled into that one file by `SchemaSourceOfTruthTest` and types were where the
breakage lived.

Its scope is exactly right for what it was built for. It was never going to see a statement in another file.

> The scope said *types in the schema file*. The sentence read off its green was *Vellum's SQL is portable*.
> Nothing in the guard can tell those apart, because **a passing scan of the wrong population looks exactly like
> a passing scan of the right one**.

### Three things that make it worth more than a two-line fix

**It fails later than the defect it resembles.** Unportable DDL fails at boot, on the first `CREATE TABLE`.
Unportable DML fails on the one request that runs the statement — so a PostgreSQL node would start clean, serve
commits, checkouts and history correctly, and break the first time somebody published to the catalog.

**It is the second time this exact path broke, for the same reason.** The method's own javadoc records the
first: these four methods had no JDBC implementation at all, so a durable node accepted a publish and answered
`""` instead of a hash, with no error at any layer, because *"every catalog test ran against
`InMemoryPersistenceProvider`, the one substrate where the feature worked."* Same path, same cause, one layer
along — the only substrate under test was the one where it happened to work.

**The measurement behind it.** 70 test files hard-code `jdbc:h2:`; 67 import `org.h2`; **one** test class runs
against PostgreSQL, and it is a latency benchmark. The 29-table create-against-Postgres exercise that found the
original defect was a one-off, not a standing test. The DDL guard's own summary said it first and it is still
the sentence: **a dependency and a build profile are not coverage.**

### What was added

`DmlDialectPortabilityTest` — the DML half, scanning production sources for engine-specific *statements* as the
sibling scans one file for types. A denylist for the reason the sibling gives (an allowlist gets edited to make
builds pass), each row naming the engine that rejects the spelling.

Falsified in both directions before being trusted. Reintroducing the exact `MERGE INTO` defect fails it with
file, line, the reason and the remedy; pointing the walk at a directory with no Java in it fails the population
floor with "the scan found only 0 sources, so it is proving almost nothing". Restored, both are green.

### The rule

The sibling scan is not deficient and this one is not complete. Both are text scans standing in for a live run
against each engine, which needs a server and therefore cannot gate the default build — **which is precisely
the condition that let this open**, and will let the next one open too.

> A guard earns a specific claim, and then gets read as a general one. The scope is what has to be re-read when
> the question changes — and the question changed here the moment "which engines do we support" got a third
> candidate.


---

## The durability claim was measured, and it was too strong

Asked to close the open measurement behind the SQLite question (option C of
[adding-a-backend-database.md](adding-a-backend-database.md) §6), rather than adopt an engine on a reputational
comparison. The measurement went against the incumbent.

### What was claimed

`deployment-sizing-and-tuning.md` §3 mandates `;WRITE_DELAY=0` on every file-backed H2 URL and called it
**"correctness, not tuning"**, on the strength of a `SIGKILL` probe: at the default, tens of thousands of
acknowledged commits lost; at `WRITE_DELAY=0`, none. §4 then recorded the caveat honestly and left it open —
H2 was verified against process crash only, PostgreSQL's `synchronous_commit` fsyncs WAL, and "some of
PostgreSQL's cost may be a guarantee rather than overhead."

### What is true

With the store held open — which is how a server runs — **H2 issues no `fsync` at all while committing**, at
any `WRITE_DELAY`. The setting moves how many bytes reach the operating system, not whether they reach the disk.

| Configuration | Commits | Forces |
|---|---|---|
| `WRITE_DELAY=0` | 21 | **0** |
| H2 default | 21 | **0** |
| `WRITE_DELAY=1` | 21 | **0** |
| `WRITE_DELAY=0`, `RETENTION_TIME=0` | 21 | 4 — chunk recycling, not per commit |

A power cut therefore loses every acknowledged commit back to H2's last internal flush. The rule stands —
`WRITE_DELAY=0` is strictly better than the default and is what the `SIGKILL` probe measured — but its stated
reason did not. Both notes are corrected, and §4's engine comparison now says plainly that part of PostgreSQL's
3–4x is a guarantee rather than overhead.

### Why the original probe could not have seen it

`SIGKILL` kills the process and leaves the kernel running, so the page cache survives and is flushed afterwards.
That probe proves the database *issued* its writes and cannot distinguish that from the database having also
*forced* them — on that failure the two are identical.

> **A fault injector can only distinguish what it destroys.** Choosing `SIGKILL` chose, silently, not to ask
> about anything the kernel would rescue. The probe was sound, well-reasoned and produced a true result about
> the failure it modelled; the claim written on top of it was about a different failure.

`H2PowerLossDurabilityTest` closes that by modelling the page cache itself — an H2 `FilePath` whose writes are
volatile until `force()`, so the bytes on disk *are* the stable image and a cut is simply dropping the rest.

### Three harness defects the discipline caught, in order

Worth recording because each was caught by a different guard and the last two would have produced a confident
wrong answer rather than a failure.

**The control arm found a modelling bug.** The page cache was per *channel*, so it evaporated on close. On a
real machine it belongs to the *file* and survives close — which is exactly why `close(2)` not fsyncing is a
hazard. Modelling it per channel made every close behave like a power cut. The positive case still passed;
the control arm did not.

**A recount found a measurement artifact.** The first working version ran 106 seconds and reported H2 *durable*.
The cost was H2 closing and reopening the whole store on every connection — and **the close path is where H2's
flushes happen**. The harness was measuring close-time durability and reporting it as commit-time durability.
Holding one connection open made the run 1.4 s and inverted the result.

**A synthetic probe understated a number.** An early probe drove plain `INSERT`s and saw zero forces for
`RETENTION_TIME=0`; the real Vellum write path produces four, because the workload decides whether the chunk
recycler runs. "No setting ever forces" would have been a tidier claim and a wrong one.

### The rule

> **A durability test is only as strong as the thing it destroys, and every harness defect here made the result
> look better than it was.** All three pushed the same way — toward "durable" — because a harness that fails to
> lose data cannot be distinguished from a system that does not lose data.

That is why the anti-vacuity cases are not decoration here: one requires the harness to observe a force when H2
genuinely flushes, and one requires cleanly-shut-down data to survive the cut. Without both, "zero forces" is
indistinguishable from a counter nothing reaches.

---

## The remedy was measured too, and the sweep is why it can be believed

Follow-on to [the durability measurement](#the-durability-claim-was-measured-and-it-was-too-strong). That entry
established H2 issues no fsync while committing; this one tests the fourth option it put on the table — keep H2
and bind a filesystem that forces underneath it, through the same `FilePath` SPI the measurement is built on.

### The result

It works, and the cost is modest.

| | |
|---|---|
| Cut positions swept — every write in the workload | 61, all fired |
| Positions with an acknowledged commit at stake | 35 |
| **Forced: positions losing acknowledged data** | **0** |
| **Unforced: positions losing acknowledged data** | **37** |
| Cost | ~3.2 fsyncs per acknowledged commit |

H2 recovers cleanly to the acknowledged point every time the bytes were on disk, which says MVStore's own
crash-consistency was sound all along and what it lacked was only the flush.

### Why the sweep, and not one cut

The first version armed the cut at a single write index, got 7 acknowledged and 7 survived, and looked like an
answer. It was the shape this ledger has recorded three times already:

> **A sample of one satisfies every hypothesis about many.** One cut position says the store survived *that*
> moment — the least interesting claim available about a durability mechanism, and the one most likely to be
> true by luck.

So the position is swept across every write, at single-write resolution, each on a fresh database: mid-chunk,
between chunk and header, during a shrink. 61 positions, 35 of them with something to lose.

### Why both arms run at every position

Because the forced column is meaningless alone. If the unforced arm survived equally well, the cut would not be
discriminating between the two configurations and a green sweep would be measuring its own gentleness. Running
both at each position turns that from an assumption into the assertion `unforcedLosses > 0` — and it comes back
37, which is what licenses reading 0 as a result rather than as an absence.

### Three anti-vacuity guards, and two of them fired

The guards on this sweep are not decoration; two caught real defects in it before it produced a number.

**"The cut must actually fire."** The first budget was 120 writes and the entire workload is 68, so nothing was
ever cut and the case was green. A durability test that never destroys anything passes trivially.

**"A commit must be at stake."** Cuts armed early land while H2 is still creating the store, before anything has
been acknowledged — a real power cut, carrying no durability claim. Those positions are counted separately and a
floor requires enough positions that do carry one, so a sweep dominated by them cannot pass as coverage.

**"The reopen must read the disk."** `DB_CLOSE_DELAY=-1` leaves the store cached in H2's engine, so without an
explicit eviction every case reads back the in-memory state the cut was supposed to destroy. This one did not
fire — it was carried over from the previous entry's second defect, which is the only reason it was written
before it was needed.

### The rule

> **A remedy needs the same falsification discipline as the defect it fixes, and it is harder to apply, because
> a remedy that works is the answer you were hoping for.** The defect measurement had three harness bugs, all
> pushing toward "durable". This one had two, both pushing toward "the remedy works".

What is deliberately *not* claimed is recorded beside the result: the model promotes bytes rather than issuing a
real fsync, so it tests ordering and not a device that lies; it cannot tear a page, so MVStore's checksums are
untested; the cost is counted rather than timed; and no production forcing filesystem has been built. The
approach is measured sound. It is not shipped.

---

## Shipping the remedy, and the stale artifact that reported success

The [previous entry](#the-remedy-was-measured-too-and-the-sweep-is-why-it-can-be-believed) measured that forcing
every write makes H2 power-loss durable and recorded that no production forcing filesystem existed. It does now:
`repository-h2`, behind `vellum.db.force-writes=true`.

### The layering decision, which was the whole design

Interposing on H2's `FilePath` SPI means compiling against H2 — and `repository-server` carries H2 at **runtime**
scope on purpose, with a pom comment saying the code touches only `java.sql`, because the same module serves
PostgreSQL. Making it compile-depend on H2 would have been the quiet end of that claim.

So the shape is the one the Hessian transport already uses: a `StorageDurability` SPI in the server, an
implementation in its own module, `META-INF/services` in between. Verified rather than assumed — H2 is
compile-visible in exactly one production module, and the launcher names no H2 type.

> **Privileging one engine at compile time is how a portability claim stops being true**, and it never announces
> itself: everything still builds, the second engine still works, and the only evidence is a dependency nobody
> re-reads.

### Absence is an error

A node configured for forced writes with no provider on the classpath **refuses to start**. The alternative was
to fall back to unforced, which would give the operator the exact configuration they had explicitly configured
against, and the first evidence would be a power cut.

> A durability setting that can be silently ignored is worse than one that does not exist, because it also
> removes the operator's reason to look.

### The defect this turn produced, and what hid it

The shipped class is driven through the same 61-position sweep as the design experiment, stacked over the
power-cut model. The first run reported:

```
positions where the cut fired    0
SHIPPED  positions losing data   0
forced writes performed          0
```

Zero losses — and zero of everything else. `mvn test` had compiled a constructor-visibility fix into
`target/classes` without reinstalling the jar, so the integration tests resolved the **previous** artifact, whose
private constructor made H2 fail to open every database. The forced arm did nothing at all 61 positions.

It passed the loss assertion because a swallowed exception returned `0` acknowledged, and `0 == 0` survived.
**The sweep reported that nothing broke because nothing ran.**

Two things were wrong and both are fixed: the stale artifact (reinstall), and the swallow. An open failure is
now only tolerated when the armed cut has actually fired; any other failure to open is raised, because it is a
defect and not a simulated power loss.

### The rule

The counters that caught it were there for a different reason — `positionsThatCut` and `forcedWrites` exist to
prove the harness is engaged, not to catch a build-ordering mistake.

> **An anti-vacuity counter earns its keep on the failure you did not anticipate.** The assertion that was
> supposed to carry this run — zero acknowledged commits lost — passed. What failed was the question "did
> anything happen?", which is worth asking of every run precisely because it is not specific to any hypothesis.

That is the third time in this line of work that a result pushed toward *durable* for a reason that had nothing
to do with durability, and the second time the thing that caught it was a count rather than an assertion about
data.


---

## Building the third answer, and a stale resource that faked a falsification

The [note on the durability seam](the-storage-durability-spi.md) recorded a defect in the code rather than in
itself: `vellum.db.force-writes=true` against a PostgreSQL URL refused to boot, on an engine that already fsyncs
WAL before acknowledging. It argued for a third answer rather than a wider `supports`, and the argument has now
been implemented.

### What changed, and why the interface got smaller

`supports(url)` + `enableFor(url)` became one `assure(url)` returning a sealed `NotMine` / `AlreadyDurable` /
`Forced`. Two changes in one, and only the first was the requested fix:

- **The third answer.** `AlreadyDurable` carries a *reason*, not a boolean, so an operator who turned the
  setting on learns why it was a no-op instead of being silently ignored.
- **The collapse to one method**, which was not tidying. Two methods could disagree — claim a URL and then
  refuse it, or the reverse — and nothing would catch the contradiction, because neither call knows what the
  other said. One call that returns the decision cannot be inconsistent with itself.

`AlreadyDurableEngines` ships in `repository-server` rather than a module of its own because it needs **no
driver**: asserting that PostgreSQL fsyncs WAL is a statement about an engine, not a dependency on one. The
placement is load-bearing — the defect was a node refusing to boot, and a fix that itself had to be added to the
classpath would have left the same trap one step along.

### The honest limit, written into the answer

`AlreadyDurable` is a claim about an engine's **default configuration**, not a measurement of the running
server. A PostgreSQL instance with `synchronous_commit = off` is not power-loss durable and looks identical from
a JDBC URL. So the reason string says so out loud, and the map is restricted to engines whose *default* is
durable — an engine that merely *can* be configured durably would assure a deployment nobody configured that
way, which is the silent no-op wearing its other hat.

> **A durability claim that does not say what it is assuming is indistinguishable from one that checked.**

### The falsification that lied, and why

Both directions were injected. Miscategorising PostgreSQL as `Forced` failed the new case immediately, by name.
Removing the `META-INF/services` entry — so no already-durable provider exists at all — **passed**.

That is not possible if the test means anything, and it did not. Maven does not remove a deleted resource from
`target/classes`, so the file was gone from the source tree and still on the classpath. A `clean install` made
the injection real and the case failed as it should.

Third time in this line of work that a build artefact outlived its source and made a check look stronger than it
was — a private constructor last turn, a stale jar the turn before, a stale resource now.

> **An injection you cannot see land is not a falsification.** The discipline is not "inject and observe the
> failure"; it is "observe the failure, and when it does not come, suspect the injection before the result."
> Every one of these three would have been reported as a verified check.

## The benchmark a note had been deferring to for its whole life, run

[detecting-model-drift.md](detecting-model-drift.md) declined option A — a state digest on *every* version rather
than only where a snapshot lands — and left the refusal conditional: *"unless a measurement shows the commit-path
cost is negligible against the per-project ceiling. That is a benchmark, not an argument."* Asked what option A
would take to build as an opt-in feature, then asked to run that benchmark.

### What the note argued, and which half of it was wrong

The case for A being affordable was one bullet: the server *already materialises base state* for
`CommitValidator`, so A's marginal cost is canonicalise-and-hash rather than a fresh materialisation. Both
clauses are true. `RepositoryService.commit` does resolve the base and validate against it before appending, and
A's increment genuinely is canonicalise-and-hash.

The conclusion drawn from them is false. Canonicalise-and-hash is **4.5× the entire commit critical section** on
the real dataset — 239 ms against 43.7 ms across 30,292 elements.

> **"Marginal" is a statement about where a cost sits in a call, not about how large it is.** The bullet
> established the first and let it stand in for the second, which is how a cost nobody had measured spent a whole
> design note being described as small.

| model | resolve | validate | apply | canonical | hash | **commit** | option A adds |
|---|---|---|---|---|---|---|---|
| synthetic (231 el) | 0.077 | 0.012 | 0.048 | 0.881 | 0.497 | **0.374** | +326% / +382% |
| synthetic (1,151 el) | 0.292 | 0.049 | 0.239 | 3.900 | 2.381 | **0.971** | +519% / +671% |
| synthetic (5,751 el) | 1.708 | 0.446 | 1.351 | 19.082 | 12.175 | **3.859** | +600% / +845% |
| real (30,292 el) | 11.442 | 4.369 | 9.795 | 170.404 | 68.553 | **43.710** | +447% / +569% |

### Three times the measurement was wrong before it was right

Every one of these produced a plausible table. That is the point of writing them down.

**The denominator was the wrong call.** The first run reported the digest at 86–94% of the commit path, measured
against `VersioningEngine.commit`. But `engine.commit` only appends — it never resolves and never validates; the
critical section is `RepositoryService.commit`, which does both. The tell was in the table and survived a read:
at 5,751 elements `commit` came out *smaller than `resolve` alone*, which is impossible for a call that
resolves. A benchmark's denominator is a claim about what the feature would join, and it is not checked by
anything.

**The hash was timed by subtraction.** `of()` recomputes the canonical form, so the hash looked like
`of(...) − canonicalForm(...)` — a difference of two large, separately noisy measurements. It moved the hash's
share from 15% to 29% between two runs of the same benchmark, on no change. Replaced with a direct call to
`Sha256.ofUtf8`.

**The first row was cold, and a fixed warm-up count could not fix it.** The smallest model reported its hash at
46 MB/s against the largest model's 125 — the same code, less data, apparently three times slower. Raising the
warm-up from 5 iterations to 25 barely moved it, because the count was never the problem: 25 iterations of the
small model is about 40 ms, which runs but does not give C2 time to compile *and* for the compiled code to be
what runs. Warming by **elapsed time** instead brought all four rows to 116–124 MB/s.

> **The smaller the workload, the more iterations it takes to warm — which is exactly what a fixed iteration
> count cannot express.**

That last one also retracted a finding. On the cold numbers the canonical form looked superlinear — 5× the
elements costing 11× the time, against an output growing linearly — and the code was read twice looking for the
quadratic term. There isn't one. Warm, it is 0.881 → 3.900 → 19.082 ms for two 5× steps. *An artifact of a cold
measurement is indistinguishable from a property of the code, and reads like a more interesting finding.*

### The guards, including the one that was tuned to pass

Four, each asserted rather than printed:

- **The measured head must not be a snapshot version.** If it were, `resolve` would be a snapshot read with no
  replay, understating what the commit path already pays and thereby *overstating* the digest's share — the error
  that would make option A look expensive when it is not.
- **The phases must reconstruct the production digest.** Timing the parts separately means the benchmark is no
  longer measuring `ProjectDigest.of`; it is measuring a reassembly of it. Checked once per model, untimed.
- **The JDK hash must equal the portable one**, or the 4× speedup reported for it is the cost of computing
  something else.
- **Hash throughput must not vary more than 2× across models.** Same code, different data volumes: a spread means
  the rows are not comparable and every ratio in them is an artifact.

That fourth guard was first written at 4×, where it passed — while the cold row it exists to catch was still
sitting in the output at 2.7×. A bound chosen after seeing the number is a bound chosen to accommodate it.

> **A guard set loose enough to pass the defect it was written for is not a weak guard. It is a guard that has
> been told the answer.**

Fixed properly (time-based warm-up), the spread fell to 1.07× and the bound was tightened to 2×, where it now has
real headroom rather than being fitted to the observation.

### What the split says that the argument could not

Reporting one digest number would have answered the yes/no and nothing else. Split into phases, it says *which*
part is expensive and whether it has to be:

- **Wire encode ~12%** — the model in a canonical representation. A digest cannot avoid this; it is what a digest
  is.
- **Serialising it to text ~60%** — materialising an 8.9 MB `String` that is hashed once and discarded. Nothing
  requires the canonical form to exist as a string; a streaming writer feeding the hash would remove most of it.
- **Hashing ~29%**, at a steady 124 MB/s — `Sha256`, which is portable because J2CL does not emulate
  `MessageDigest`. The browser needs that. The server does not, and the JDK computes the identical digest 4.0×
  faster.

So the answer is no, and not narrowly: the condition was *negligible* and the measurement is four to eight times
the thing it would be added to. But the refusal now names its own escape route instead of closing the question by
assertion — and one incidental correction came with it. `Version.stateDigest()` delegates to the snapshot and
FORMAT_3 writes a digest only when one exists, so option A needs a version-level field and FORMAT_4. Option B had
not quietly paid A's storage cost in advance, as was assumed when the options were written.

## The option the options section already had, and had not noticed

Asked whether a project running `project_snapshot_interval = 1` would perform like the option A scenario just
benchmarked. Half right, and the half that is wrong runs opposite to the intuition.

### The observation the note should have made itself

`SnapshotPolicy.intervalFor` is contractually `>= 1`, and `VersioningEngine.append` snapshots when
`seq % intervalFor(projectId) == 0`. At interval 1 that is always true, so every version snapshots — and option B
already puts a digest on every snapshot. **Interval 1 reaches option A's coverage through an existing per-project
dial**: no new field, no FORMAT_4, no migration.

[detecting-model-drift.md](detecting-model-drift.md) evaluated A as a schema change, ranked it against B, and
never noticed that B's own dial arrives at A's destination. Four options were enumerated; one of them contained a
second option nobody counted.

> **An options section is a claim that the options are distinct, and that claim is not checked by anything.**

### Reaching the same place, and costing more to get there

| model | commit @25 | commit @1 | digest | A = @25 + digest | interval 1 vs A |
|---|---|---|---|---|---|
| synthetic (231 el) | 0.262 | 1.863 | 1.276 | 1.537 | 1.21x |
| synthetic (1,151 el) | 0.608 | 8.001 | 6.307 | 6.915 | 1.16x |
| synthetic (5,751 el) | 3.319 | 44.829 | 37.183 | 40.502 | 1.11x |
| real (30,292 el) | 22.528 | 316.671 | 246.209 | 268.738 | **1.18x** |

Interval 1 is the **more** expensive of the two routes — 14x a normal commit against option A's 12x. It adds a
full snapshot to every commit on top of the digest, and `append` materialises that snapshot *independently*
(`resolve(base)`, then apply) rather than sharing the resolve the critical section performed moments earlier for
validation. Option A stores 71 bytes per version; interval 1 stores the whole model.

One term moves the other way, and it is a trap worth naming. At interval 1 the base is always a snapshot, so
`resolve` never replays — which makes the digest's *share* of a commit look better while the commit itself gets
slower.

> **The ratio improving and the system degrading can be the same event.** A percentage has a denominator, and
> anything that inflates the denominator flatters the numerator. This is why the table carries absolute
> milliseconds beside every ratio.

### The same false economy, found a third time — in production

`VersioningEngine.append` carried this comment on the line that computes the digest:

```java
// Option B: the state is already materialised here, so the digest costs only the hash.
```

That is the design note's refuted bullet, written a second time, on the production path. Measured, the hash is
under a third of the digest; the rest is building the canonical form *from* the materialised state — ~170 ms of a
~239 ms digest on the real dataset. Having the model in hand pays for one of three phases, not two.

Three occurrences now: the note's "cheaper than it looks" bullet, this comment, and the assumption behind the
question that prompted the measurement. None of them was careless — the reasoning is genuinely appealing, and
nothing in the tree contradicted it until something timed it.

### The guard that had to be narrowed, not loosened

The first benchmark asserts the measured head is **not** a snapshot version, so `resolve` pays a real replay.
Interval 1 makes that assertion false by construction, so the benchmark refused to measure the configuration
under discussion.

The guard was right about a real error and wrong about its scope: it exists to catch a head that landed on a
snapshot *by luck* at a spaced interval, where the sample misrepresents the configuration. At interval 1 a
snapshot head is the steady state, not an accident. Exempting interval 1 narrows the guard to the case it was
written for rather than weakening it — the distinction being that the exemption is stated as a property of the
configuration, not as a tolerance.

### Two arms that might have been one

A comparison between two configurations that turn out to be identical reports a difference of zero and reads like
a finding. Asserted, not assumed:

- At interval 1, **every** version carries a snapshot *and* a digest (121/121).
- At the spaced interval, strictly fewer do (5/121) — or the arms are the same configuration.
- In **both**, the digest count equals the snapshot count. That is option B's actual claim, and this is the first
  place it is checked rather than believed.

### An honest wobble in the absolute numbers

`commit @25` for the real dataset measures 22.5 ms in this test and 43.7 ms in the first — the same quantity, a
1.9x spread across two JVM runs, most plausibly heap state, since each model is built after the previous ones
have filled the heap. The conclusions are insensitive to it: the digest is 5–11x the commit under either figure.
Recorded rather than quietly reconciled, because a benchmark that reports a number it cannot reproduce to within
2x should say so where the number is read.

## The complaint the feature was built to answer, surviving inside the feature

Raised from experience with EMFStore: when a checksum error occurred there was no easy way to compare the client
and server models and find the difference. The natural assumption was that this tree had already solved it —
`ProjectDigest.differences` has been in the core all along, `DriftReport` carries it, and
`DriftDetectedException`'s message *is* the full element-level detail rather than a summary. All true, and it
covers the common case completely.

Checking instead of assuming found two places where it was not.

### A next step that could not be taken

`DriftReport.detail()` has a second branch — the digests disagree but the element comparison finds nothing, which
is the case where somebody is most stuck. It said:

```
no element-level difference was found … compare ProjectDigest.canonicalForm on both sides
```

There was no route to the **server's** side of that comparison. `stateDigest` and `checkoutVersion` were exposed;
`canonicalForm` was not.

> **A remedy named but not provided is the original complaint wearing better words.** "A checksum failed and
> nothing will tell me where" had been answered everywhere except the one branch that exists for when the answer
> is hard.

`RepositoryEndpoint.canonicalForm` now exists through the whole stack — service, secured, session-scoped, HTTP
route, typed client — gated on READ like a checkout rather than like the digest. The digest is a lossy function of
state and is gated so it cannot become an oracle; the canonical form is not lossy at all. Anything weaker would
have made a diagnostic endpoint the widest read path in the system: the one way to obtain a project you are not
allowed to check out.

It also separates two failures the digest alone conflates. If the server's canonical form matches what the client
computes from its own checkout, the divergence is in the client's state; if it does not, the transport altered
something. A client could always canonicalise its own checkout — what it could not do was learn what the server
canonicalised, which is the half that tells those apart.

### A diagnostic path that assumed a running client

Every route to the comparison went through a live client that could still reach the server. A support engineer
holding a customer's exported model and a server had no way to ask either question without writing code — which
is the EMFStore situation exactly, surviving in the one circumstance where somebody is actually investigating.

`AdminCli` gains `digest`, `canonical <project> <version> [outFile]` and `diff <project> <from> <to>`, through
`AdminControlApi` like every other operator capability, audited like every other admin read. Two details are
deliberate rather than incidental:

- **`canonical` writes to a file when asked.** The thing being printed is the whole model as text, megabytes for a
  real project, and the first use of it is to diff against a customer's side with ordinary tools. A command that
  floods a terminal is one nobody uses twice.
- **The audit record stores the length and the digest, never the form.** An audit log that inlines whole project
  states stops being a record and becomes a second copy of the data — including for tenants whose data is meant to
  be shreddable.

And an unwired node refuses **by name**. The alternative is an empty diff, which reads as "the versions agree" —
the false negative this whole area is arranged against, delivered to the one person who is investigating a
disagreement.

### The guard for the fix, which is a different thing from the fix

The message now names a concrete route and a concrete verb. That is a claim about the product embedded in a
string, and it is the kind that rots in silence: rename either and the message keeps printing, still confident,
pointing at nothing.

> **A failure report that names a next step is making a claim nothing checks.**

`StateInspectionRoutesTest` parses the HTTP path and the CLI verb **out of the message itself** and exercises
them, rather than writing them down a second time in the test where both copies could go stale together. The route
is driven by hand rather than through the typed client method, because the typed method could be renamed in step
with the message while the wire path quietly stopped existing — what an operator pastes into `curl` is the path.

### Two injections, and one that did not land for the fourth recorded time

Both fixes were falsified.

**The canonical form must hash to the digest.** First injection truncated it to ten characters — and the test
failed on the *content* assertion, not the hash one, so it proved nothing about the assertion it was aimed at. A
second injection appended a single space: content intact, bytes different. That failed by name, on the intended
line.

> **An injection that fails for the wrong reason is a passed falsification that verified nothing.** The first one
> looked like a successful falsification in every way that shows up in the output.

**Renaming the HTTP route must fail the staleness guard.** It did not — 4/4 still passed. Not because the guard is
weak: `mvn -pl repository-integration-tests test` resolves `repository-server` from the installed jar, so the
edited source never reached the classpath. After `install`, the guard failed exactly as intended
(`answered 400 — the report is naming a next step that does not exist`).

This is the **fourth** time in this ledger that a build artifact outlived its source and made an injection look
like it had landed — a private constructor, a stale jar, a stale resource, and now a module boundary. The
discipline holds: *observe the failure, and when it does not come, suspect the injection before the result.*

## Triggering a check on a digest existing, and three things found on the way there

Asked whether the server could send a version's digest along with an update response, so a client would learn
that a digest exists rather than polling for one. The premise was half right and the half that was wrong was the
expensive half.

### The polling was not the problem

`VersionSummary` — every row `history()` returns — already carries `hasSnapshot` and `stateDigest`, with a
`hasStateDigest()` helper. One call has always given a client the whole map of which versions can be verified
against. It was simply never on the path that needed it.

### `stateDigest` cannot say "no", and that is what it cost

```java
Version stored = engine.version(projectId, version);
if (stored != null && stored.stateDigest() != null) return stored.stateDigest();
return ProjectDigest.of(engine.resolve(projectId, version));   // ← always answers
```

It never returns null. On a version without a stored digest it resolves the whole model, canonicalises and hashes
it — the ~240 ms measured two entries ago. The client's automatic post-update check called it after **every**
update, and most heads are not snapshots.

> **The check nobody watches is the one that must not be the expensive one.** It had become a full server-side
> materialisation per update per client, and nothing anywhere said so — not a log line, not a metric, not a
> comment.

It also made the browser's documented `unverified` outcome unreachable: `endpoint.ts` says the route returns null
"where option B stored none — most versions legitimately have none", and no server path produces null. A
documented state that the system cannot enter is a description of a design that something later overrode.

Two changes, and the split is the point. `storedDigest` asks the cheap question (`?stored=true` on the existing
route — a query parameter, not a second route: the same question about the same thing at two prices), where null
means *nothing stored* as distinct from the interface default's exception meaning *cannot answer*. And
`UpdateSpan.headDigest` carries the head's stored digest with the span, free because the server has just looked
that version up.

### The mistake in the middle: making the cheap thing the default

First cut had the client simply use the pushed digest and skip when absent. Every existing `DriftDetectionTest`
case that mattered went green while doing nothing — at the default snapshot interval no digest is pushed, so the
automatic check silently stopped running. Two of them failed loudly, which is the only reason it was caught in
minutes rather than in a deployment.

That is exactly the failure this codebase is arranged against, and it had been argued against *in this same
change* one layer up: the route's default was deliberately left computing so no caller's verification would
weaken silently. The same discipline was then not applied to the client.

> **A guarantee is weakened silently whenever the weakening is the new default.** Where it goes — protocol,
> client, config — makes no difference; only whether somebody chose it.

So `withDriftDetection` keeps its old meaning (verify after every update, using the pushed digest when one
arrived and falling back to the pull when not), and `withOpportunisticDriftDetection` is the new, weaker,
explicitly-chosen mode. The test that matters most is not the one proving the new mode works — it is the one
proving the **old** mode still fires when no digest was pushed.

The up-to-date path is the single exception: it verifies only when free, in both modes, because turning an idle
poll into a server-side resolve would be a cost nobody asked for in exchange for a check nobody requested. It
also closes a real gap — `update()` returns early when the head has not moved, *before* the check, so an idle
client verified nothing, indefinitely.

### Uncommitted work was being reported as corruption

Found by probe while reasoning about the idle path, and the reasoning was wrong twice before the probe settled
it. One ordinary recorded edit, left pending, then `verifyNoDrift()`:

```
PROBE pendingOps=1 agreed=false reports=1
model drift in P at v0: server sha256:2ffd8b61…, local sha256:27f49eba… (1 differing element(s))
```

The digest compared is of the **working copy**, against the server's digest for the version that copy is
**based on**. With pending operations those are supposed to differ. The report names the element the user is
editing and calls their unsaved draft a divergence.

The first probe of this showed no report at all and looked like exoneration. It was not: the default
`AlwaysConflictDetection` makes `update()` return a conflict *before* the check runs. **The check was not
passing; it was not happening** — and a path that never executes looks identical to one that always agrees. A
deployment with real conflict detection, editing offline and then updating, walks straight into it.

The automatic checks now decline while edits are pending. The public `verifyNoDrift()` is deliberately left
alone and the defect is pinned by a test that says so in its own name, with instructions to delete itself when
the method is fixed — a test asserting a defect is a debt marker, not a specification.

### A latent defect shipped two commits ago, found by a module I had not run

`HessianRpcClientSurfaceTest` fails when the stub inherits an interface default instead of overriding it,
because an inherited default runs on the *client* and never reaches the server. It caught `storedDigest` — and
`canonicalForm`, which went out in the previous commit. That commit's verification ran core, client, server and
integration-tests; `repository-transport-hessian` was not among them, and it is the module that owns this rule.

> **A green build is evidence about what it executed, and the list of what it executed is rarely the list you
> were thinking about** — recorded again, because the last time this principle appeared the lesson taken was
> about stale artifacts, and this time nothing was stale. The module simply was not in the command.

## The check that depended on which overload you called

Asked to add the drift check to `update(HeadlessMergePolicy)`, which had none on any of its three outcomes.

> **Which overload a caller picks is a statement about how conflicts should be handled, not about whether its
> replica is verified** — and nothing in the tree made that difference visible. A client that routed through the
> merge overload was unchecked on the same code path the plain `update()` would have checked.

The clean branch (no local change to merge) is an ordinary update and is now checked like one. The up-to-date
branch checks only when free, matching the plain overload. The merged branch needed no special handling, and
working out *why* was the substance of the change rather than a detail.

### The trap: the check that fires on the happy path

After a rebase the working copy is head **plus** the merged re-expression of the local edits, so it is supposed
to differ from the server's head. A check that compared anyway would fire on every successful merge.

Nothing special was needed, because the pending-edits guard added in the previous entry already covers it: a
rebase leaves the merged operations pending, and the check declines while edits are pending. What that means is
that a guard introduced to prevent one false positive turned out to prevent a second one nobody had looked for —
so it was falsified in both directions rather than assumed.

Disabling it (`return false`) fails three tests at once, and all three are false positives on healthy states:

```
aSuccessfulMergeIsNotReportedAsDrift        — a successful merge reported as model drift
anUpdateWithUncommittedEditsDoesNotReportDrift — a user's unsaved draft named back as corruption
anIdlePollWithUncommittedEditsDoesNotReportDrift — the same, on a poll that says nothing changed
```

> **A detector that fires on the happy path is not a strict detector; it is one that gets switched off.** The
> failure mode of a guard against false positives is invisible in a green build — nothing fails when it is
> present — so the only way to know it is load-bearing is to remove it and watch what breaks.

And separately, removing the new check from the clean branch fails
`theMergeOverloadChecksTheCleanUpdateItPerforms` by name, so the addition is not decoration either.

## A guard that prevented nothing, and the test that credited it

Asked to add the drift check to `resolve(HeadlessMergePolicy)` as well, the last reconciliation path without one.

`resolve` has a hazard the update overloads do not. On **abort** the workspace is left untouched on its old base,
while the digest the span carried describes the server's *head*. The obvious placement — one call before the
return — compares those two and reports drift on a replica whose only condition is being behind, which is the
normal state of every client between updates.

So `verifyIfFree` was given the version the digest describes, and declines when the workspace is not at it. The
reasoning was sound, the hazard is real, and the conclusion was wrong:

> Disabling that line fails no test.

An abort implies pending edits — a merge with nothing pending has no decisions to abort on — so the workspace is
already declined for having uncommitted work, before the version is ever consulted. **The pending-edits guard
was doing the work the version guard was written to do**, and would have gone on doing it silently.

### Two failures of the same shape, from opposite directions

The test written alongside it, `anAbortedResolveIsNotReportedAsDrift`, passed. Its name and its comment both
credited the version guard. It was green, and it was evidence for something other than what it said.

> **A test that passes for a different reason than its name gives is still green, and still misleading.** It is
> the same defect as an injection that fails for the wrong reason — recorded two entries ago — approached from
> the other side. One makes a check look verified when it was not; the other makes a check look load-bearing when
> it is not. Neither is visible in a build.

The only thing that separates them from real evidence is deliberately removing the mechanism and watching what
survives. Both were found that way and neither by reading.

### What was kept, and how it is labelled

The version guard stays. It makes a pairing explicit at a seam whose callers must otherwise each get it right by
hand, and it costs one comparison. What changed is the claim attached to it: the comment now says it is not
currently load-bearing, names the guard that actually covers the abort case, and says the reasoning that produced
it was right about the hazard and wrong about the remedy.

> **A guard nothing can falsify is documentation, and should be labelled as documentation** rather than counted
> among the checks holding a system together. The count of real checks is a number people rely on.

`resolve` now declines on three of its four outcomes for reasons that are each correct — aborted (pending edits),
merged-and-rebased (pending edits), merged-trivially (nothing pending: compared) — and the one that compares is
falsified by `resolveChecksTheCleanOutcome`.

## Fixing the comparison, and a guard that changed status twice without changing

Asked to fix `verifyNoDrift` properly: compare the **base state** rather than the working copy.

The working copy is the base plus whatever the user has recorded and not yet committed, so digesting it against
the server's digest for the base version reported drift for every client with unsaved work. The previous entry's
fix declined the comparison whenever edits were pending — which removed the false alarms and removed the
detector with them, for the population that matters most.

> **Suppressing a check that lies is not the same as making it tell the truth.** A client holding a draft open is
> the normal condition of an editor, and it was the condition under which nothing was checked.

`baseState()` reconstructs the base by undoing the pending operations on a copy, using the `reverse()`
cancellation contract every operation already owes — the same walk `ProjectSpace.revert()` performs, on a copy,
so nothing is destroyed by asking. One model copy, paid only when something is pending; a clean workspace already
*is* its base state and is used directly, which is the case the automatic checks hit.

### The test that decides it

`corruptionIsStillCaughtWhileEditsArePending` — a replica corrupted behind the operation layer, held by a client
that also has an ordinary uncommitted edit. Both previous behaviours pass their own tests and fail this one in
opposite directions: comparing the working copy reports drift here *and* for a healthy client; declining reports
nothing here *and* for a healthy client.

> **A detector is characterised by the pair of answers it gives, never by either one alone.** Each of the two
> wrong versions looked correct on the half of the evidence it was tested against.

### The same line, three different statuses

The version-pairing guard in `verifyIfFree` — decline when the digest describes a version the workspace is not
at — has now been, in order:

1. **a defensive invariant**, written for a hazard correctly identified in `resolve` (an aborted merge leaves the
   workspace on its old base while the span's digest describes head);
2. **documentation**, after injection showed the pending-edits guard was covering that case first and disabling
   this line failed no test — and after a comment and a test name had both credited it anyway;
3. **a real check**, once the pending-edits guard was deleted for being the wrong fix, leaving this one holding
   the abort case alone. `anAbortedResolveIsNotReportedAsDrift` now fails without it.

The line never changed. Its neighbours did.

> **Whether a guard is load-bearing is a property of the code around it, not of the guard.** So the question is
> worth re-asking after any change that removes one of its neighbours — and a "not load-bearing" comment is as
> perishable as the count of checks it was written to correct.

## The reactor run, and the three things it is not evidence for

`mvn clean install` on the branch, after the drift-trigger and state-inspection work.

| | |
|---|---|
| Modules | **26**, all SUCCESS |
| Tests | **3,341** |
| Failures / Errors | **0 / 0** |
| Skipped | **56** |
| Wall time | 8m36s |

Against the baseline earlier in this branch (3,319 tests, 54 skipped): **+22 tests, +2 skipped**. Both are
accounted for — the 22 are the tests added across the commit-path benchmark, the state-inspection routes and the
drift-trigger work, and the 2 skipped are the `vellum.bench`-gated methods of
`CommitPathDigestBenchmarkTest`.

**The skip total reconciles exactly against the named gates**, which is worth checking rather than assuming:
18 (`vellum.torture`) + 31 (`vellum.bench`) + 2 (`vellum.pg.url`) + 5 (`POSTGRES_URL` + `-Ppostgres-it`) = **56**.
No test is skipped for a reason nobody wrote down. And 56 is now established three independent ways — the source
scan the doc guard performs, the per-module sweep, and this run — having been committed earlier in this branch as
arithmetic and flagged as underdetermined.

### What a green reactor here does not cover

Recorded because this session has twice mistaken the reach of a green build for the reach of the thing it was
thinking about — once when a stale artifact made an injection look landed, once when `canonicalForm` shipped a
latent defect because `repository-transport-hessian` was simply not in the command.

1. **The 56 skipped tests did not run.** The torture tiers, every benchmark — including the two this branch added
   and the measurement the option A decision now rests on — and both PostgreSQL suites. They were run separately
   and are recorded separately; this run says nothing about them.
2. **The browser tier is not in the reactor at all.** `vellum-engine-web` and `vellum-engine-mergecore` are
   modules of the root POM but sit inside the `web-engine` and `web-engine-mergecore` profiles, so a default
   `clean install` builds 26 modules and neither of those. Zero occurrences of `vitest` in the log. The
   transpiled engine, the merge-parity gates, the WA/WB/WC torture tiers and the 416 vitest tests are all outside
   this number.
3. **Therefore the browser half of this branch's own work is unverified by this run.** `endpoint.ts` and
   `workspace-host.ts` were changed for `headDigest` and `storedDigest`; their type-check and test run happened
   under a separate `npm run build` and `vitest`, which passed. That is the evidence for them — not this table.

> **"Full reactor" is a name, not a claim.** It builds what the default profile set contains, and on this tree
> that is the Java modules. A number this large invites being quoted as "everything passes"; what passed is 26
> modules and 3,341 tests, with 56 tests and an entire client tier outside the frame.

## Building the attractive wrong answer, on the terms that make it right

Asked to build option D — a hash chain over the operation history. The note had it as *not built* with an unusual
framing: **"the attractive wrong answer"**, worth building *in addition* and never as a substitute, because it
proves the two sides agree on *history* and says nothing about *state*.

So the shape of the work was set by that caveat rather than by the feature. The test that matters most is the one
that requires D to **fail** to notice something:
`HistoryChainTest.aStateDivergenceIsNotCaughtAndThatIsThePoint` corrupts a replica behind the operation layer and
asserts the chains still agree, with the state digest checked side by side to prove the fixture really did diverge.

> **A limit that is only documented is a limit that will be forgotten by whoever reads the feature list.** If that
> test ever fails, the fold has started depending on state and D has become a slower, worse state digest — and the
> failure names that, rather than leaving somebody to notice the mechanism quietly grew.

### Three designs the wire format ruled out, and one it ruled in

Each of these looked correct until the alternative was traced through the code:

**Per-package folding is unimplementable on the client.** The obvious chain is one value per commit.
`UpdateSpan.operations()` is a **flat** list — not grouped by version — so a client cannot see where one
package ends and the next begins.

> **A checksum only one side can compute is not a checksum.** Per-operation folding costs nothing extra, is
> strictly finer (it catches a reordering *within* a package), and makes the version boundaries stop mattering —
> which is exactly what puts the same value in reach of both sides.

**The log message cannot be folded in**, though including it looks like free strength: an update span does not
carry `LogMessage`, so the client could never reproduce the value.

**The chain belongs on the version, not the snapshot.** A state digest is nested under `hasSnapshot` because
computing one is expensive. A chain costs the change package the version already holds, so every version has
one — which is also the reason D can sit on the commit path where option A measured 4.5× the critical section.
*The cost model, not the taste, decides where a field lives.*

### One canonicaliser, extracted rather than copied

`HistoryChain` needs the same canonical encoding `ProjectDigest` had privately. Copying it would have put **two
definitions of "what are these bytes?"** in the package whose entire job is to detect two definitions drifting
apart — the defect reproduced inside its own detector. Extracted to `CanonicalForm`, with `ProjectDigest`
delegating; the golden canonical-form test is what proved the move changed nothing, and it passed first try.

### What the format change cost, and the pins that noticed

`FORMAT_4` writes the chain unconditionally. Five existing assertions failed, every one of them a legitimate pin
doing its job:

- `theFormatIsSelfDescribing` and two JDBC re-encode assertions pinned the write format at 3.
- `TunableSettingsWiringTest` pinned the format a re-encode-on-read rollout converges to.
- `theFormat3GoldenBlobIsStable` asserted the encoder still produces a byte-exact FORMAT_3 blob.

The last one needed a decision rather than a number change. Its two halves have different lifetimes: *FORMAT_3
still decodes* is a permanent guarantee about every blob already in a store, and *the encoder produces this* is a
statement about the current write format. They were split — the FORMAT_3 golden keeps the decode lock and gained
an assertion that it decodes to a **null** chain, and a new FORMAT_4 golden takes over the encode lock with a
real folded chain in it, so the lock covers the fold and not just the framing.

> **A golden test that mixes a compatibility guarantee with a current-behaviour pin has to be split when the
> behaviour moves, not renumbered.** Renumbering would have silently retired the backward-compatibility half.

### The replay tool does not carry untracked files

Re-anchoring a falsification after the change failed to compile in the replay sandbox: `CanonicalForm` and
`HistoryChain` were new, and the tool says plainly that it carries uncommitted *tracked* changes and not untracked
ones. `git add` was enough. Recorded because the symptom — a compile error naming a class that plainly exists —
reads like a broken tool rather than a new file, and this is the fifth time in this ledger that a verification
step was looking at a tree different from the one on disk.

## Narrowing a history divergence, and the resolution it cannot have

Asked to build the per-version chain record and the bisection it enables — turning a chain mismatch from "a bit
is wrong somewhere in your history" into "it entered during this update".

### The resolution is bounded by the wire, not by the search

A client folds forward only to the heads it lands on. An update spanning v10 → v15 records **v10 and v15 and
nothing between**, because `UpdateSpan.operations()` is a flat list with no version boundaries in it — the same
constraint that forced the fold to be per-operation in the first place. So the search localises to the *span* the
client applied in one update, never to a single commit.

> **Calling it a bisection invites the reader to assume per-commit precision.** So the limit is a test, not a
> caveat: `aMultiCommitSpanNarrowsToTheSpanAndNoFurther` drives three commits and one update, asserts the record
> can only contain `[v0, v3]`, and requires the answer to be that whole span. A future change claiming finer
> precision has to break it.

### What licenses a binary search at all

The chain is a fold, so **agreement at a version implies agreement at every recorded version before it** — a
divergence entering earlier would have changed the later value too. That monotonicity is what makes the predicate
searchable rather than merely testable, and it is worth naming because it is exactly what a hash collision would
break. It is the one way this search can mislead, and it is written down where the search is.

### A test that asserted an unreachable state

The unbounded case — "no recorded version agrees" — was first written by corrupting the transport from the very
first update. It failed, and correctly: the seed is fetched from the server, so v0 agrees *by construction* and
bounds the span from below.

> **A seeded client always has a lower bound.** The only way to lose it is for the bounded window to roll past
> the agreeing prefix, which is what a long-running client looks like after the record's limit of versions have
> gone by. That is a property of the design that only surfaced because a test asserted its negation and lost.

The test now builds that state directly rather than patching the assertion to match what happened.

### The cost claim is the only thing separating this from a linear scan

Replacing the midpoint with `low + 1` — a linear scan — leaves **six of the seven tests passing**, because a
linear scan finds the same answer. Only `theSearchIsLogarithmicNotLinear` fails, and it fails by name: *"the
search took 5 round trips over 9 versions, which is a linear scan wearing a binary search's name."*

> **A complexity claim is invisible to every test that only checks the answer.** The round-trip count is carried
> on the result for exactly this reason, and asserted against the calls the transport actually observed — a
> counter nothing compares is decoration.

### A guard that caught the test, not the code

`RebaseLoopsWaitTest` failed on the new fixture's `commit; update;` loop: that shape — a fixed number of
immediate retries — was measured leaving 98 of 100 contending clients landing nothing, and the tree requires any
such loop to use `SyncRetry` or declare why it cannot race. This one cannot: it commits server-side and updates a
single client on one thread, with no contending writer and so no rejected commit to retry. Declared rather than
exempted, which is what the guard asks for and the reason it accepts a note at all.
## The run that finally covered both halves, and the one thing it still cannot say

`mvn clean install` followed by the mergecore transpile, the parity gate and the browser tiers — the first time in
this branch that the Java and browser halves were verified against *the same commit* rather than against a tree
and its predecessor.

| | reactor | previous run |
|---|---|---|
| Modules | **26**, all SUCCESS | 26 |
| Tests | **3,356** | 3,341 |
| Failures / Errors | **0 / 0** | 0 / 0 |
| Skipped | **56** | 56 |
| Wall time | 8m28s | 8m36s |

**+15 tests, and +15 is the whole story.** `git diff` over the interval counts exactly fifteen added `@Test`
methods and none removed: `HistoryChainTest` (7), `HistoryBisectionTest` (7), and one in
`BinaryVersionCodecTest` — the extra method that exists because `theFormat3GoldenBlobIsStable` was split when it
turned out to be carrying a compatibility guarantee and an encode pin in the same test. Checking the delta against
the diff rather than reasoning about it is cheap, and it is the only way to notice a test that stopped running.

> **The skip total did not move: still 56, still 18 + 31 + 2 + 5.** That is the number worth looking at, and the
> reason is not that 56 is a good number. A new test that quietly acquires a gate — a `@Tag`, an
> `assumeTrue`, an inherited profile — shows up as a *rise* in skips while the reactor stays green and the test
> total still goes up. The bisection tests are not opting out; they ran, and the skip arithmetic still reconciles
> to gates somebody wrote down.

### The gates, at the same commit

Mergecore transpiled to **one** app-closure bundle (the script does `clean install`, so the two-bundle state that
bit earlier did not recur). **No runner refused with `STALE`** — which matters more than any single pass below,
because the freshness guard is exactly what caught the missing `CanonicalForm` include last round. It passed on
its own terms rather than being worked around.

| Surface | Result |
|---|---|
| `run-parity.mjs` | text 32/32 · state-digest 32/32 · cross-order 8/8 (4 agree, 4 must not) · torture-oracle 8/8 · merge 32/32 |
| `run-parity-conflicts.mjs` | conflict/resolve 18/18 |
| `run-parity-session.mjs` | write lock 64/64 · session parity 32/32 |
| `run-parity-store.mjs` | store-loop 32/32, reopened to the same working state |
| `run-parity-worker.mjs` | write lock 32/32 · merge parity 32/32 in the worker runtime |
| Tier WA | 19/19, soak 59/59 |
| Tier WB | 42/42, soak 55/55 |
| Tier WC | 22/22 (2 users, 2 browsers), soak 22/22 (3 users, 3 browsers) |

This discharges the "NOT YET VERIFIED" caveat the browser-closure fix was pushed under. It was pushed that way
deliberately — the label was on the commit rather than in a memory — and the discharge is recorded here because a
caveat nobody comes back to is indistinguishable from a claim.

### What the gates prove about this commit is narrower than it looks

The mergecore closure names nineteen files, and `HistoryChain` is deliberately not one of them; `HistoryDivergence`
and the bisection live in `repository-core` and `repository-client`, outside the closure entirely. **So no parity
runner and no tier arm executed `bisectHistory`.** They could not.

> **A green gate is evidence about the code it contains, and the browser closure is a curated list.** What these
> runs establish about this work is the one thing that *was* at risk: extracting `CanonicalForm` out of
> `ProjectDigest` left the transpiled digest byte-identical to the Java value across all 32 fixtures and both
> cross-order directions. That was the only way a refactor of the canonicaliser could break the browser, and it
> did not. Reading the same green as "the bisection works in the browser" would be reading a number from a
> different frame — a line this ledger has had to draw more than once, which is why it keeps drawing it rather
> than counting the occasions.
## A cost that was documented as absent, and the yardstick that nearly hid it

Asked whether canonicalisation is essential to Vellum and what it risks. Answering it required separating four
unrelated things that share the name, and the separation is most of the answer: **sequence canonization**
(`Canonization`, spec §5.3 — 14 production call sites across seven modules, the operation algebra the merge
engine is built on), **canonical commit bytes** (`CanonicalCommit`, §14.5 — no signing without it),
**canonical state form** (`CanonicalForm`/`ProjectDigest` — the drift feature, opt-in, removable), and
**canonical identifier strings** (`ContentType.format()`). Only the third is the complexity anyone notices, and
it is the only one that is optional.

> **An availability argument about one of them transfers to none of the others.** "Complexity is the enemy of
> availability" is true of *operational* complexity — new services, new state machines, new recovery paths. The
> drift canonicaliser adds none of those; what it adds is permanent constraint (a pinned compatibility surface,
> a curated browser closure, a parity stage), which costs reviewer attention rather than uptime.

### Except in one place, and the code said the opposite

`VersioningEngine.append` computed `ProjectDigest.of(state)` at every snapshot version **inside the project's
exclusive write lock**. `Snapshot`'s own javadoc said "nothing lands on the commit critical section", and
option B's section of the drift note said "nearly free" and "no commit-path cost". All three were wrong the same
way: *having the state in hand pays for one of the digest's three phases, and "no extra materialisation" is not
"no cost"*.

Two further facts make it worse than a tuning question. There is **no config key gating it**, so a deployment
that never enables drift detection pays it forever and reads the result never — the cost unconditional, the
benefit opt-in. And a snapshot version's digest is **recomputable at any time from the stored snapshot**, so
computing it eagerly under the lock buys latency, not information.

### Measured: the stall, not the throughput

The commit benchmark already priced the digest against the critical section. It could not have found this,
because the quantity is not how long a commit takes — it is **who is blocked and for how long**, and the
commits are not slower in aggregate. `CommitLockHoldBenchmarkTest` puts a reader beside the writer and probes
with `versionCount`, the cheapest read in the engine, so the probe's latency is very nearly the exclusion.

| Model | Digest | Stall, in-lock | Stall, prepared |
|---|---|---|---|
| 231 el | 1.70 ms | 2.14 ms | **0.14 ms** |
| 1,151 el | 11.12 ms | 10.34 ms | **0.18 ms** |
| 5,751 el | 59.03 ms | 58.78 ms | **0.17 ms** |
| **30,292 el** | **396.29 ms** | **396.64 ms** | **0.38 ms** |

> **Two readings, and the second is the one that settles it.** The in-lock stall *tracks the digest* — to within
> 0.1% on the real dataset — which is the mechanism identifying itself rather than a correlation. And the
> prepared stall stays **flat** while the model grows 130×. An optimisation would have scaled; only work that
> has left the lock is indifferent to the size of the model.

### The yardstick was wrong before the measurement was right

The first run failed its own guard: it reported a 233 ms digest for a model the reference benchmark prices at
49.5 ms, and then failed a *correct* 52 ms stall as a suspicious shortfall. The cause was that `digestCost`
digested `fx.copy()` — the fixture's EMF-mapper project — while `append` digests a state that has been through
a snapshot deep copy. Same model, different representation, four and a half times the encode cost.

> **A measurement compared against the wrong baseline fails in the direction of whichever one is wrong, and says
> nothing about which.** It was caught by re-running the *existing* benchmark as a reference reading rather than
> by reasoning about the new one — and the reference immediately showed the stall matching the true digest to
> within 5%. The apparatus was broken and the finding was fine; the failure looked like the reverse.

Two smaller measurement repairs, both the same shape: `parkNanos(100_000)` rounds up to the platform timer and
left 32 samples over a 30 ms run, too coarse to be sure the probe was looking when a snapshot commit happened;
and p99 printed **0.00 on both arms**, because with thousands of samples and four stall events the 99th
percentile misses the entire effect. The asserted statistic is now the median of the top-K samples where K is
the number of snapshot commits the run actually made, so one GC pause cannot set it. The plain maximum is
printed but never asserted: reader latency includes garbage collection, the prepared arm allocates a deep copy
per snapshot commit, and its worst sample on one run was a 20 ms GC pause. *A reader really did wait, so the
maximum is worth printing — it just cannot carry a claim about where the waiting came from.*

### The change, and the corruption it had to be prevented from causing

`prepareSnapshot` captures and digests before the lock; `append` uses the result only if it still describes the
commit being appended, and otherwise recaptures in-lock and counts the fallback. Sound because a snapshot's
state is a pure function of (base state, change package) and its digest a pure function of that state — mutual
exclusion buys them nothing.

What makes the identity check load-bearing was found by injecting "trust the stale value" and reading *which*
assertion broke. Not the digest: **`resolve` materialises from the nearest ancestor snapshot**, so a stale
snapshot does not mislabel a digest, it becomes *what the server serves as that version's state*, with an
intervening commit's edits silently dropped. `PreparedSnapshot`'s constructor is private for the neighbouring
reason — a caller able to mint one could pair any state with any digest, and a digest that lies makes a corrupt
version *certify itself* to every client that verifies against it.

### A fixture that made the stale value accidentally correct

The staleness test was first written with the interloper retitling too, so the prepared snapshot's state and the
real state were both `{title: "Dune 4"}`. The injection then failed **only on the fallback counter** — and that
is how the weakness announced itself: the state assertions could not tell the two apart, so they were verifying
nothing. The interloper now edits a different feature.

> **A guard only ever reached after a cheaper one has already fired is a guard nobody has tested.** The digest
> assertions were moved ahead of the counter for that reason, and the same injection now fails on the state.

The first draft of the test also staged the race at interval 3, where the losing commit lands on v4 — which does
not snapshot, so `append` never consults the prepared value. The code was right and the test was wrong, and the
lesson is worth keeping: **only a commit that lands on a snapshot version can be affected by this race**, one in
five of the losers at the default interval.

### One manifest row, and the paragraph that was its own counterexample

Four injections were proven; **one** earned a manifest row. The file's own rule is that a row earns its fifteen
seconds when a test could stop catching its defect silently, and the identity check is the one seam three
callers reach by different routes. The other three assert defects their own names state, over code nothing is
moving.

Updating the skip arithmetic then turned up a number that had drifted: the sentence reconciling the integration
module's skips read "48 is exactly 18 + 28 + 2" while the guarded table two paragraphs above said 50 and 30. The
bench gate had grown twice and only the guarded column followed. **The paragraph explaining that the column was
guarded and the prose beside it was not had itself become the unguarded prose.** Restated from the measured run
rather than re-derived from the old one.
## The gate run whose expected result was "unchanged"

Parity and the browser tiers at `241e9da`, the commit that moved the snapshot digest off the write lock.

Mergecore transpiled to **one** app-closure bundle; **no runner refused with `STALE`**. Parity green across all
five runners — text 32/32, state-digest 32/32, cross-order 8/8 (4 must agree, 4 must not), torture-oracle 8/8,
merge 32/32, conflicts 18/18, session write-lock 64/64 with 32/32 fixtures, store-loop 32/32, worker write-lock
32/32 with merge 32/32. Tiers green — WA 19/19 and 59/59 soak, WB 42/42 and 55/55 soak, WC 22/22 (2 users, 2
browsers) and 22/22 soak (3 users, 3 browsers).

**Every number is identical to the run at `8e24e5e`, and that was the point of running it.** The commit is
server-side apart from one file, and in that file only a javadoc changed.

### What the run is actually worth, stated rather than implied

A javadoc-only change cannot fail a transpile, so this is not evidence that anything risky was checked. Its
content is the narrower claim that nothing *else* drifted between the two commits — which is worth something,
and is worth not inflating. Recorded because a green gate invites being quoted as though the thing you were
worried about had been tested, and here it demonstrably was not, because there was nothing to test.

### The reason `Snapshot` reached the transpiler at all is worth knowing

The mergecore closure treats two packages differently:

| Package | How it is included |
|---|---|
| `com/humanfactor/emf/repository/drift/` | **File by file**, each `<include>` naming one class, with comments explaining why each is there |
| `com/humanfactor/emf/repository/version/` | `version/**/*.java` — a **wildcard** |

So `Snapshot` is in the browser build because a wildcard swept it in, not because anybody decided it should be.
That is not wrong — the whole `version` package is genuinely shared — but it means the two halves of this file
have different failure modes, and only one of them is the one this pom's own comments warn about.

> **A wildcard cannot tell you that a new file entered the browser build.** The `drift` entries are enumerated
> precisely because a wildcard there once broke the transpile for 184 commits; under `version/**` the opposite
> risk applies — a class added to that package is transpiled from the day it exists, silently, and the first
> thing that would notice is a parity run or a J2CL failure, not the closure list. A change to `Snapshot` that
> touched *code* rather than a comment would have crossed into the browser tier with no review step naming it.

Not proposing to change it here. The asymmetry is defensible and the enumerated half is the expensive one to
maintain; what was missing is that anybody had written down which half a given file is in, and therefore which
gate would catch a mistake in it.
## Wiring the rest of the engine, and a test that passed under its own negation

The prepared path reached only `RepositoryService`'s optimistic overload. The convenience
`commit`/`commitMerge` overloads, `share` and `reBaseline` still digested inside the write lock, so admin,
migration and every non-optimistic caller kept the stall the measurement had just priced.

`commit` and `commitMerge` now self-prepare; `share` and `reBaseline` digest before the lock, needing no resolve
at all because their state is the caller's argument. The explicit `null` overload stays as the in-lock path —
not a deprecated leftover, but the control arm `CommitLockHoldBenchmarkTest` compares against.

> **A convenience that resolved unconditionally would have been a different regression, not an improvement.**
> `append` resolves only where a snapshot lands, so self-preparing every commit would add a full materialisation
> to the four in five that store nothing — a large new cost on the common path to remove an old one from the
> rare path, invisible to every test because the stored result is identical. `prepareForHead` asks whether a
> snapshot is due before resolving anything, and `preparingACommitThatStoresNoSnapshotDoesNotResolve` fails with
> *"read 6 versions when prepared and 1 when not"* if that order is reversed.

### Two things the change broke on the way in

**The identity check was briefly checkable against a base nobody had looked at.** `prepareForHead` first read the
sequence in one lock acquisition and the head in another, pairing a sequence from one instant with a head from
another. The result would have been a stale value that *passes* its own verification. Both are now read in one
acquisition.

**Three control arms would have quietly become treatment arms.** The in-lock arms in `PreparedSnapshotTest` and
in the benchmark were written as the four-argument `commit` — the overload this commit rewired. Left alone they
would have compared the prepared path against itself and reported agreement. They now pass `null` explicitly,
with a comment saying why the argument is load-bearing.

### The test that passed under its own negation

`share`'s digest moved off the lock, which widens the gap between digesting the caller's project and storing it,
so a defensive copy was added and a test written for it: mutate the caller's project from a provider hook, assert
the stored digest still describes the stored state. It passed. It also passed with the copy removed, and with the
digest taken from the caller's object instead — **both injections it existed to catch**.

The hook fires at `createProject`, by which point `Snapshot.of` has already deep-copied, so the mutation lands
after the window it was aimed at. The window itself is between two adjacent statements with no seam in it and
cannot be observed from outside at all.

> Its own javadoc contained the sentence *"an injection that cannot fail is not a check on the code, it is a
> check on the fixture"* — and it was one. **A passing test that passes under its own negation is worse than no
> test: it is a claim of coverage that does not exist**, and it would have been counted in every total this
> ledger quotes. Deleted rather than weakened into something it does test.

The copy stays, because it closes a real window for a concurrently-mutating caller and costs one deep copy per
project, once. What changed is that the code now says it is a judgement rather than a verified claim, and says
why no test can reach it. A defensive measure recorded as untested is worth more than one with a test that
proves nothing attached to it.
## The nightly soak's flake, and the test that was right about the wrong thing

`flake-hunt` run 7 failed at `run 8 of 12` after seven clean reactor runs:

```
EventStreamBudgetTest.aStreamThatEndsReturnsItsPermitToTheBudget -- ERROR!
NodeDrainingException: node is draining; retry against another node
  at RepositoryHttpClient.revokeRole(...)
```

**The node was not draining and could not have been.** The test never calls `withHealth(...)`, so `health` is
null in both `RepositoryHttpServer` and `SecuredRepositoryService` and both drain gates are unreachable. At that
commit the client had no `unavailableKind` handling, so its `case 503` arm mapped *every* 503 to
`NodeDrainingException`; `7108704` added the distinction the next day. The failure was reported under the one
name it could not have had.

> **A misnamed failure is not a small problem when the name is the whole diagnosis.** The overnight mail said
> "draining", which points at node lifecycle and orchestration — a place nobody would find this. Fixing the
> naming did not fix the flake, and the flake outlived the commit that made it legible.

### What it actually was, measured

The test sizes the shedder to **one** permit deliberately: that is the sharpest statement of the property it
guards, because a stream wrongly holding its permit would then block everything. One permit also means the
test's own scaffolding competes for it. The permit is released in a `finally` after the stream request has
already handed its connection off, so there is a window where a stream is established and its permit is not yet
back — and a control call landing there is shed with a **correct** 503.

| Condition | Shed 503 on `revokeRole` |
|---|---|
| Idle | **0 / 120** |
| Six-way CPU contention | **4 / 200** (~2%) |

Same signature as the `ClosedConnectionRetryTest` flake this job found earlier: invisible unloaded, rare under
contention. *A test that treats a correct answer as a defect is wrong about the product*, so the fix is in the
test.

### The second defect, found while fixing the first

`aStreamThatEndsReturnsItsPermitToTheBudget` asserted only `assertEquals(503, ...)` on the third stream. A
load-shed 503 and a follower-capacity 503 are the same number — so in the very window that made the revoke
flaky, a shed could satisfy that line and report the budget as full when nothing had been counted.

> **A status code two mechanisms produce is not an assertion about either of them.** Both capacity assertions
> now name the kind through `X-Vellum-Unavailable`, which is exactly what that header was added for. Dropping it
> from the server fails both, by name.

### Why patience does not blunt the test

Control calls now retry within the existing `PATIENCE`, and only on `NodeOverloadedException` — a drain refusal,
an authorization failure or a conflict are answers another attempt will not change, and swallowing those into a
retry loop turns a decision into a timeout.

The worry with any patience is that it hides the defect it was added around. It cannot here, and that is
asserted rather than argued: restoring the original defect — serving the stream inline so it holds its permit
for the life of the connection — fails **3 of 4** tests, and the load-bearing one fails *through the new helper*
with *"the ordinary request beside a parked follower was shed for the whole of PT10S"*. A permit that never
comes back sheds every retry for the whole deadline. **Patience costs this test nothing except in the case
where failing was wrong.**

### Counting engagements, not passes

Verification ran 40 iterations under six-way contention: **0 failed, 1 shed absorbed**. The second number is the
one that matters. An earlier run of 22 gave 0 failures and proved nothing — at a 2% event rate, 22 samples
expect 0.4 failures, so it could not distinguish 2% from 0%. *A green soak is evidence only if you know the race
fired during it*, which is why the instrumentation counted absorbed sheds and the report quotes both numbers.
## Building the client's counters, and two guards that caught two different kinds of mistake

Metrics options A and B of [client-diagnostics-and-metrics.md](client-diagnostics-and-metrics.md): nineteen
counters with a snapshot, and the app-facing state projected from the same events. Both were proposed in that note
the same day; building them corrected it twice.

### "A thin projection of the counters" was wrong

The note describes option B as a projection of option A. It cannot be: **a state cannot be derived from monotonic
counters alone.** `exchangesFailed=3` does not say whether the client is offline now or failed three times an hour
ago and recovered. Counters are totals; a state is about the latest transition. Both are fed by the same event
stream and neither is computed from the other.

> The consequence is small and worth naming: `ClientHealth` holds a few booleans beside the counters, and **each
> one needs a rule for when it clears**. Those rules are the design — only a repair clears `DRIFTED`, only a
> landed commit clears `BLOCKED` — and they are on the methods rather than in a comment at the top.

### An initial `ONLINE` would have been a lie

The state starts at `UNKNOWN`, a seventh value in a set the note called "deliberately few". Starting at `ONLINE`
would claim a successful exchange that never happened — that note's own §5.7 distinction between *nobody was
looking* and *nothing went wrong*, shipped as the default.

### The rule enforced instead of quoted

That note's rule is that **a counter nothing compares is decoration**.
`EveryClientCounterHasAProductionWriterTest` reflects over the snapshot's record components and requires each to
have a writer in production code **outside** `client.health`.

> The exclusion is the whole test. `ClientHealth` calls every `ClientMetrics` method by construction, so a scan
> that counted those would be satisfied by the thing it is supposed to be checking — a guard passing on its own
> implementation. Its second half asserts the writer map covers every record component, so a counter added without
> a writer fails rather than being silently uncovered. Both halves were injected against: unwiring one counter
> names it, adding an unwritten one names that.

### Where it lives was decided by this morning's finding

`client.health` rather than `client`, because the mergecore closure includes `client/*.java` — the single-level
wildcard whose hazard was recorded in this ledger a few hours earlier, and which would have swept an
`AtomicLong`-bearing class into the J2CL transpile. A sub-package is outside it **by construction** rather than by
an `<exclude>` somebody must remember. *The entry that named that hazard was written before anything depended on
it; this is the first thing that did.*

### Two red reactors, two different kinds of cause

**The first was mine, and the restore is the lesson.** Falsifying the writer guard meant adding a counter with no
writer; backing that out used `git checkout --` on `ClientMetrics.java`, which is **new in this change and
therefore untracked** — so the checkout silently did nothing, and a `|| true` swallowed any complaint. The injected
nineteenth argument stayed in the source while the restore looked successful, and the compile error surfaced five
minutes later in a module nobody was thinking about.

> **Restore an injection from a copy you made, not from git, unless you know the file is tracked.** Every other
> falsification this session restored from a scratchpad copy, which works either way. The one that used git was
> the one on a file git had never seen.

**The second was the tree, and it could not have been avoided by care.** `FalsificationManifestTest` found that a
one-line insertion had landed *between* the two lines `commit-clears-only-what-it-sent` anchors on, so that row
could no longer be replayed as written.

> There was a tempting fix and it was the wrong one: moving the counter line above `confirmCommitted` would have
> kept the anchor contiguous and the manifest would never have noticed. That is arranging code to avoid a guard
> rather than paying what the guard asks. The row now anchors on all three lines, the counter line included, and
> was replayed red. **An anchor is invisible while you are editing the line it points at**, which is exactly why
> that news arrives late and from a module you were not working in.

### What is not wired, said rather than left

`EmfWorkspaceProject` in `repository-clientkit-emf` owns a second push loop with its own exhaustion site, and it
is **not** wired. The counter has writers in `repository-client`, so the guard passes — which is the guard being
honest about what it checks: it proves a writer exists, never that every site has one. EMF-handle exhaustions will
undercount until that loop reports too.

*That paragraph was true when it was written and is quoted as it stood. The next entry closes it, and records that
writing the gap down is not the same as having a guard that would have found it.*

## The gap that was written down, and the guard that would have found it anyway

The entry above ends by naming an unwired give-up site in `EmfWorkspaceProject`. Wiring it is three lines. The
interesting part is that **a gap recorded in prose is still a gap nothing checks** — the ledger paragraph would
have aged into a false statement the moment somebody fixed it or the moment somebody added a sixth loop, and
neither event has a test attached.

### Four loops, and why not four tests

This tree has four retry loops that can give up — the SDK's locked sync, the neutral handle's push, and the EMF
handle's push and sync — plus one in the sample. Each owns a loop for a real reason: the EMF handle must update
through the managed controller so the recorder is suspended around the incoming apply, which is not something the
neutral handle's loop can do for it.

A behavioural test per site would have had the same shape as the defect it was meant to catch. The duplicated-loop
bug already in this tree's history is the proof: `EmfWorkspaceProject.push` kept its own fixed-attempt retry long
after `WorkspaceProject.push` was fixed, and survived because **two copies of a loop are two chances to hold a
defect and one place people remember to fix.** Four tests cover the loops somebody thought of. A scan covers the
loops that exist, including the ones written after it.

`EveryGiveUpIsCountedTest` requires a report within six lines above every `SyncNotConvergedException` throw. It
proves wiring and not correctness — that each give-up has a report beside it, never that the report is the right
one — which is the same honesty the previous entry's guard has about writers.

### The first run failed, and the test was the thing that was wrong

It named `WorkspaceProject` and `WorkspaceSdk`, both of which report. The scan matched the literal
`recordRetriesExhausted()`, empty parens included; those two call the one-argument overload, because an SDK
holding several projects has to say *which* one gave up.

> **A scan that pins the argument list is asserting a calling convention, not the property it set out to check.**
> Worse than a missed defect: it fails on correct code, and a guard that cries wolf about correct code is a guard
> somebody eventually deletes. The fix matches the name and the open paren, and excludes the declaration so a
> method defined just above a throw cannot answer for it.

That failure is the reason the sample's loop got wired rather than excluded. An exclusion list is where a guard
starts accumulating the exceptions that hollow it out; the sample gives up the same way the product does, so it
reports the same way.

### Both halves were injected against

Removing the EMF push report names exactly that site. Separately, breaking the scan's own search string drops it
to **0 give-up sites found** — and without the population floor that is an empty `unreported` list, which is to
say a pass. *"No unreported site" is trivially true of no sites at all*, and that is precisely what a scan whose
pattern has stopped matching reports. The floor is the assertion; the emptiness check alone would be decoration.

The first injection is now manifest row `every-give-up-is-counted`, replayed red.

### And the row cost a minute, which is the point of having a budget

Adding it put the manifest one row over its replay ceiling, and the reactor went red on
`aFullReplayStaysWithinItsBudget` — a guard whose entire job is to make the 279th row argue for itself instead of
being added because adding one is easy.

The ceiling moved 70 → 71 minutes rather than a row being retired. The argument is on the budget entry, where the
guard requires it to be, and it is the same silent-failure criterion the previous raise used: a retry loop that
gives up without reporting under-counts the one number an operator alerts on, and **nobody was looking must stay
distinguishable from nothing went wrong.**

> One minute and not ten. Ten would have bought about eighteen rows of headroom, and the entry before this one
> ended by asking that the next raise be argued rather than pre-paid — headroom is exactly how a budget stops
> binding. One minute buys this row and two more, which means the next observability row arrives at this same
> argument instead of inside space somebody already bought for it.

The tempting move was the one the failure message names as illegitimate: drop the row you were about to add and
call the claim covered. It is tempting precisely because it looks like restraint.

## A floor printed where a size belonged, in the document whose job is counting

Running the parity gate and the browser tiers at `5fa6854` turned up nothing wrong with the tree and one thing
wrong with the map. Every tier matched its documented figure except the parity corpus: the runners reported 32
fixtures and [the verification map](verification-map.md) said 19, in two places.

### Not a stale number

Nineteen was never invented and was never wrong. It is `MINIMUM_FIXTURES` in `load-bundle.mjs` — the floor below
which `loadFixtures` refuses to run at all, because *a parity gate over a shrunken corpus reports a green that
means nothing*. **Both numbers were true; they answer different questions.** How small may this corpus get before
the gate is meaningless, versus how much does the gate actually cover.

> They were equal once, which is presumably how one came to be quoted for the other. Then the corpus grew and the
> floor did not, because **a floor that tracks its corpus is not a floor** — it is a restatement. *Equal today is
> the dangerous case, not the safe one:* that is the state in which the two are indistinguishable on the page and
> a copy between them costs nothing to make.

It survived at least four recorded gate runs — `8e24e5e`, `241e9da`, `e4ab6ff`, `5fa6854` — all of which printed
32 into a log while the map said 19. Nobody compared them, because comparing them was nobody's job.

### The fix was the spelling, not the digit

Correcting 19 to 32 buys one day. What the map now carries is a canonical phrase, `N merge-parity fixtures`, and
`ParityCorpusCountTest` requires every occurrence of it to equal the number of committed fixture files.

> A guard matching whatever phrasing happened to be in the prose would go quiet the first time somebody rewrote
> the sentence — the same silent decay wearing a different costume. One spelling makes a third mention guarded
> automatically and a *deleted* mention loud, which is why the test also asserts it found at least two.

The anti-vacuity check is the distinction itself rather than a number beside it: the corpus must be at least the
gate's floor, with that floor **read from `load-bundle.mjs`** rather than written into the test. Copying it would
have put a second floor in the tree, and two copies of a floor is one of them being wrong later — in a test whose
entire subject is a number copied out of its context.

### What it deliberately does not cover

The map's browser-tier counts. Those are outcomes of a live run rather than files on disk, and the map's own note
already records them drifting for this same reason. Their runners carry floors — so pinning the map's numbers to
those floors would assert that a floor equals a count, which is the error this test was written to catch.

Three injections: restoring 19 names the floor-versus-size confusion in the failure message; removing one mention
drops it to one site and fails on the population floor; pointing the scan at a moved corpus reports 0 fixtures and
fails against the gate's own minimum. The first is manifest row `parity-count-is-the-corpus`.

## The counts a file cannot hold, and the four tiers that turned out not to run

The parity count could be guarded by comparing a document against a directory, because the merge-parity corpus
*is* files on disk. The browser tiers are the case that method cannot reach: a tier's count is `checks.length` at
the end of a run, and nothing short of running it knows the number.

### Why the floors were the wrong thing to compare against

The obvious shortcut is to check the map against each runner's `MINIMUM`. It is wrong, and four tiers say so
immediately: blob's floor is 8 against 9 checks, endpoint's 30 against 33, gateway's 24 against 27, realtime's 10
against 11. The floors sit below the counts **on purpose** — each carries a comment saying adding a check must
never break the guard.

> So a guard built that way would assert something false about four tiers and nothing at all about the rest, and
> **a guard that is wrong about its subject is worse than an absent one**: it gets deleted, and it takes the idea
> with it. The same shape as the give-up scan's first run two entries ago, arrived at from the other direction.

### Where the check went, and what was left for the reactor

Into the runners. Each ends by comparing what it actually ran against the row the map publishes, through
`declared-count.mjs`, and fails the run on a mismatch — *after* printing its green line, because a tier that
converged and reported the wrong size is exactly the failure being bought.

The invocation is **derived from `process.argv`**, never passed: basename plus the flags that change what runs. A
runner naming its own row would be a third copy of a string free to drift from both the file and the table.

What a runtime check cannot say about itself is that anything invokes it, so `BrowserTierCountsTest` makes that
claim instead — every counted tier's runner calls the helper, every counted row names a runner that exists, and
the published 219 equals the sum of the tiers `browser-e2e` actually invokes, resolved through the workflow and
`package.json` rather than assumed.

> **Two parsers read that table now, in two languages, because the reactor cannot depend on Node and the tiers
> cannot depend on Maven.** That is ordinarily how one of them quietly stops matching. Neither is trusted alone:
> the runner files the Java side finds must be exactly the runners that call the helper, so a row this parser
> loses shows up as a set mismatch, and a row the Node parser loses fails that tier's next run. The division is
> not symmetric and the test says so — *this test guards files, the runtime check guards invocations* — so losing
> one of a runner's two rows is caught only when that variant runs.

The counts had been in three places: this row's prose, the cost table, and the floors. They are in one now, and
the prose row keeps only the total.

### The finding was not in the counts

Invoking all fifteen tiers to prove the wiring turned up something the six-tier gate script has been missing all
week: **the four TCK contract tiers cannot run at all.** They build `vellum-testkit-web`, which stopped
typechecking on 2026-09-11 — `digestJson`, `canonicalFormJson` and `stateDigest` entered the client's interfaces
and the in-memory doubles never got them. `browser-e2e` runs on PR and on push to default, so nothing has told
anyone.

Their 80 checks remain inside the published 219, recorded in the map as unrunnable rather than netted out of the
total, because the total's job is to say what these tiers cover when they work. The map opens by promising to be
blunt about the difference between a check that exists and a check that runs; this is that difference, found by
running them.

> Their four `assertDeclaredCount` calls are therefore wired and unexecuted. Rather than let that pass as eleven
> proofs and four assumptions, the helper has its own vitest file, and its explicit subject is resolving those
> four rows. It is a smaller claim than a run — it proves the helper would find and compare their rows, not that
> the tiers pass — and the smaller claim is the one that can honestly be made.

Four injections: understating WB's soak by one fails the soak run after it converges; deleting WC's base row makes
that tier unrecorded and it says so; unwiring a runner names both its rows in the reactor; overstating the total
by one fails against the fifteen tiers the workflow resolves to. The last two are manifest rows — the first two
patch Node runners, which the replay tool drives Maven subjects for, so they live here and in the vitest file.

**The manifest is now at 282 rows against a capacity of 282.** The minute bought two entries ago was argued as
buying "this row and two more"; these are the two. The next row raises the ceiling or retires something, which is
what that argument was for.

## Two members, two different right answers, and a double that should say no

The four TCK contract tiers were dark because `vellum-testkit-web` had stopped typechecking: `digestJson`,
`canonicalFormJson` and `stateDigest` entered `@vellum/client`'s interfaces and its in-memory doubles never got
them. Making it compile again is three methods. **What they return is the whole question**, and the two doubles
get opposite answers.

### The engine double refuses

A digest is not "a hash". Its entire claim is byte-identity with what the Java server computes for the same
model — that is what the transpiled SHA-256 and the formatter-independent wire form were built for. So a
stand-in has two options and both are bad: return a well-formed `sha256:` string that agrees with nothing, or
carry a third canonicaliser beside the Java one and its transpile.

> This class already refuses that trade for the merge algebra, in its own words: *duplicating it here would
> produce a second implementation to keep in step, which is exactly how a test double starts telling comfortable
> lies.* The digest is where it is least survivable, because **agreement is the entire product** — a merge double
> that is approximately right is still useful, and a digest that is approximately right is worthless.

So it throws, with a message naming the way forward. Safe because nothing reaches it by accident: `digestJson`
has exactly two callers, `baseDigest()` and `verifyAgainstServer()`, both asked for deliberately. The ordinary
sync loop never digests, so a testkit workspace behaves normally right up to the point where someone asks this
double for a number it cannot have.

### The server double answers `null`, and that is not the same compromise

`null` is what a real endpoint returns for a version option B stored no digest for, which is most versions. This
server stores none at all, so `null` is *true about it* rather than a stand-in — and it puts a client into
`unverified`, the state that says nothing checked this.

> The asymmetry rests on one property. `HttpSyncEndpoint.stateDigest` is documented against an endpoint inventing
> an answer, because then **"cannot compute a digest" arrives looking exactly like "checked, and fine"**. `null`
> cannot be mistaken for agreement; it is the one answer that says the comparison did not happen. A fabricated
> digest could be. That is why one double refuses and the other answers, and it is not a matter of taste.

Refusing here would have been the opposite error — modelling a *broken* server rather than a digest-less one.

### Watched fail, and not recorded in the manifest

Injecting a plausible digest into the engine double fails two of the five new tests by name; fabricating one in
the server double fails the other two. No manifest rows, and the reason is the criterion rather than the budget:
these are direct assertions that a method throws, over a subject nothing is moving. *A row earns its seconds when
its test could stop catching its defect silently* — somebody "helpfully" implementing `digestJson` makes these go
red immediately, which is the loud kind.

> Worth saying because the manifest is at capacity, and "we are out of room" is exactly the pressure that turns a
> criterion into a rationalisation. It would have been the wrong reason to skip a row that deserved one.

### Two workflows would have caught it, and the reason neither did is worth naming

`web-ci` typechecks and tests `vellum-testkit-web` directly; `browser-e2e` builds it before the contract tiers.
Either would have gone red on the day. **Both run on PR and on push to the default branch, and neither event has
happened since**, so the guards were present, correct, and unexecuted for two days — which is the same shape as
everything else in this pair of entries, one level up. A check that exists is not a check that runs, and that is
as true of a workflow trigger as of a counter nobody writes.

> Nothing here fixes that. It is a property of feature-branch work, and naming it is the honest half.

### What running them found is that they now run

All fifteen counted tiers execute, and each agrees with its published row: the four contracts at 33, 27, 9 and
11, which nothing had checked in two days. The vitest file written to stand in for the four unrunnable tiers has
had that test removed — its premise is gone — and keeps only the parser edges no tier run would catch.

## The first gate run that checked its own numbers

Parity and the browser tiers at `56df4bc`. Nineteen invocations, every one exit 0, and two things are new about
it.

Mergecore transpiled to **one** app-closure bundle; **no runner refused with `STALE`**. Parity green across all
five runners — text 32/32, state-digest 32/32, cross-order 8/8 (4 must agree, 4 must not), torture-oracle 8/8,
merge 32/32, conflicts 18/18, session write-lock 64/64 with 32/32 fixtures, store-loop 32/32, worker write-lock
32/32 with merge 32/32. Every parity number is identical to the runs at `8e24e5e`, `241e9da`, `e4ab6ff` and
`5fa6854`.

| tier | base | soak |
|---|---|---|
| WA | 19 scenarios | 59 scenarios |
| WB | 42 checks | 55 checks |
| WC | 22 checks, 2 processes | 22 checks, 3 processes |

Contracts: endpoint 33, gateway 27, blob 9, realtime 11. Live-server: engine loop 19, tags 7, adapters offline 10
and online 6. SPA: 2, 4, 5, 5, 4.

### The gate script had been running six of fifteen

Every gate run recorded in this ledger — four of them — covered WA, WB and WC and nothing else. That was never
stated as a limit; the entries say "the browser tiers" and meant six of them. It is why the contract tiers could
go dark on 2026-09-11 and stay dark through four green gate runs and four green reactors: **nothing that ran was
looking at them.**

> The script covered the tiers somebody thought of, which is the same shape as the defect two entries above this
> one, arrived at from the third direction in three days. A list of things to run has no floor, and it is the
> only artifact in this sequence still without one.

This run used all nineteen invocations, and that fixes this run rather than the next one. **The script is a
session scratch file, not something in the tree**, so there is nothing here to guard and nothing to inherit: the
durable list of what CI runs is `browser-e2e.yml`, and the local script has always been a hand-copied subset of
it — a second list, kept in step by memory, which is the failure named in three different places above.

> The fix that would hold is a runner that derives its tier list from the workflow the way
> `BrowserTierCountsTest` already does — same resolution through `package.json`, no second list. Not built here,
> and named so the next person does not have to rediscover why six became fifteen.

*It was built in the next commit; the entry below is what deriving the list turned up, which was more than tidiness.*

### Every number here was checked by the run, not read off the page

The other new thing, and the reason this entry is not just a table. Each count passed through
`assertDeclaredCount` against the row [the verification map](verification-map.md) publishes; a tier that
converged but reported the wrong size would have exited 1 *after* printing its green line. So the figures above
are not a transcription of what the runners said — the runners compared themselves to the document and agreed.

And the published total is now arithmetic over things that executed: 80 contracts + 42 live-server + 20 SPA =
142, plus WB and WC soak at 77, is the 219 the map states. Previously that sum could only be taken over the
table.

### What the run is worth, stated rather than implied

`56df4bc` changes three methods on two test doubles and some prose. It cannot fail a transpile and it cannot
reach the merge algebra, so the identical parity numbers are evidence that nothing *else* drifted rather than
evidence that anything risky was checked. The contract tiers are the part that matters here, and they matter
because they ran at all.

> Recorded with the limit attached because a green gate invites being quoted as though the worry had been
> tested. Here the worry was that four tiers were dark, and this run is the direct answer to that one.

## The list stops being remembered, and it was wrong in both directions

`ci-tiers.mjs` reads the workflow files; `run-ci-tiers.mjs` runs what they resolve to, in their order. Nothing
enumerates tiers any more — `npm --prefix vellum-client-web run tiers`.

### What deriving it found immediately

Twenty-two invocations, against the nineteen the scratch script had grown to. The difference is not that the
hand-copied list was short. **It was wrong in both directions at once**: it ran `wa-harness.mjs` with no flags,
which CI never runs, and it omitted `wa-harness.mjs --selftest-shrink`, which CI does — the self-test that proves
the shrinker deterministically minimises a planted fault, which is the thing standing between a torture failure
and a reproducer somebody can act on.

> A subset maintained by memory drifts toward what was interesting when it was written, and neither direction
> announces itself. The extra tier costs six seconds and reports a green nobody asked for; the missing one is the
> entire point of the exercise.

### A tier is a step that ends in a Node runner

Nothing declares which steps are tiers. It falls out of the resolution: a workflow step whose command does not
ultimately reach `node something.mjs` is an install or a build. `npm ci` and `npm run build` therefore need no
exclusion — **an exclusion list is the second list coming back**, wearing the clothes of a filter.

Two invocation forms exist and both had to be handled, which is itself a finding: `transpiled-engine` runs
`node <repo-relative path> --flags` directly, while `browser-e2e` goes through npm scripts that must be resolved
in the package's own `package.json`. A resolver that handled one form would have covered half the tiers and
reported a clean run over the half it could see.

### The floor, and the one outcome that must never look like a pass

Each workflow declares a minimum. A parse that stops matching returns an empty list, an empty list runs in no
time, and *a gate that ran nothing exits 0* — which is the failure this whole run of work keeps arriving at from
new directions. The floor is a bound, not a count: adding a tier needs no edit here, losing all of them fails.

### Two computations of one number, which is what makes two parsers survivable

The Java side resolves the same workflow to sum the map's published 219. The Node side now does it too, in
`ci-tiers.test.ts`, and both must reach 219. Neither is trusted because it is careful; each is checked by the
other going red. That is the same argument the two table parsers rest on, and it is the only argument that makes
duplicated parsing honest rather than merely tolerated.

### Watched fail

Understating WA's soak by one in the map makes that tier exit 1; the runner reports `FAIL`, exits 1, and names
the failure as `transpiled-engine / "Tier WA — torture harness (soak: 59 seeded scenarios)"` — the workflow's own
step title, because matching a local failure to its CI counterpart by hand is work someone does under pressure.
Pointing the resolver at a workflow that runs no tiers throws on the floor rather than reporting a clean nothing.

All twenty-two pass, in about two and a half minutes. *That run was on the working tree; the entry below repeats
it at the commit, which is the run worth quoting.*

## The gate results at `71bf5ee`, run by the thing that derives them

Twenty-two tiers, all PASS, **2 m 21 s** wall clock, clean tree at `71bf5ee` — the first gate results produced by
`run-ci-tiers.mjs` rather than by a script somebody maintained.

| tier | result | s |
|---|---|---|
| `run-parity.mjs` | 32/32 fixtures against the Java goldens | 1.4 |
| `run-parity-worker.mjs` | 32/32 behind the RPC boundary under the write lock | 0.5 |
| `run-parity-session.mjs` | 32/32 through the record → applyIncoming loop | 0.4 |
| `run-parity-store.mjs` | 32/32 open → record → update → reopen | 0.4 |
| `run-parity-conflicts.mjs` | 18/18 | 0.3 |
| `wa-harness.mjs --soak` | 59/59 scenarios converged | 35.7 |
| `wa-harness.mjs --selftest-shrink` | planted fault minimised deterministically | 1.7 |
| `run-wb.mjs --soak` | 55/55 | 11.1 |
| `run-wc.mjs --soak` | 22/22, 3 processes | 6.6 |
| `run-endpoint-contract.mjs` | 33/33 | 5.7 |
| `run-gateway-contract.mjs` | 27/27 | 5.1 |
| `run-blob-contract.mjs` | 9/9 | 4.8 |
| `run-realtime-contract.mjs` | 11/11 | 4.1 |
| `run-live-loop.mjs` | 19/19 | 3.8 |
| `run-tags.mjs` | 7/7 | 3.2 |
| `run-adapters-live.mjs` | 10/10 | 3.8 |
| `run-adapters-online.mjs` | 6/6 | 3.7 |
| `run-spa-live.mjs` | 2/2 | 3.6 |
| `run-spa-server-ui.mjs` | 4/4 | 3.5 |
| `run-spa-two-client.mjs` | 5/5 | 4.1 |
| `run-spa-conflict.mjs` | 5/5 | 34.3 |
| `run-spa-presence.mjs` | 4/4 | 3.4 |

### Why it was run again rather than quoted

The twenty-two-tier run in the entry above happened before the last few edits landed — the verdict-line fix, the
npm script, this file. None of them can change what a tier does, and that sentence is a judgement rather than an
observation. **The discipline here has been to run instead of judging**, and re-running cost two and a half
minutes, so the numbers above are from the commit rather than from something near it.

### Two tiers are half the run

`wa-harness.mjs --soak` at 35.7 s and `run-spa-conflict.mjs` at 34.3 s are 70 s of the 141. Everything else
averages under four seconds.

> Worth knowing before anyone proposes trimming the gate for speed: the twenty tiers a trim would reach are half
> the cost of the two it would not want to touch. The cost argument this map made about the torture tiers —
> *a whole torture tier costs less than a typical unit-test module* — survives the tiers tripling in number.

### What it confirms, and what it cannot

Every published count matched, checked by each runner against its own row. `71bf5ee` adds a runner, a resolver, a
vitest file and prose; it changes no tier and no engine, so identical results are evidence that deriving the list
did not disturb what the list runs. The claim it *does* settle is the one worth having: **these twenty-two are
what CI runs, because CI's own files chose them.**

## Adding the other four workflows, which found six red checks in about nine minutes

`ci-tiers.mjs` knew two workflows. It knows six now — `web-ci`, `starter-template`, `rcp-resolve` and
`supply-chain` — and resolves **48 checks** where it used to resolve 22.

I had argued against this in the same breath as offering it: *the tier runner is the wrong shape for it.* That was
half right and the half that was wrong mattered more. The shape did have to change — from "a step that runs a Node
runner" to "a step that verifies rather than builds" — and once it did, the four workflows brought six failures
with them.

### What had to change, and what did not

A check is now one of four kinds: a Node runner, a package script, `mvn … verify`/`test`, a Python tool. **Setup
still falls out rather than being excluded** — `npm ci` names no script, `npm run build` names one that is not a
verifying verb, `mvn … package` and `install` name goals that produce artifacts rather than verdicts.

> `-DskipTests` deliberately does not decide. `mvn -DskipTests -Ptycho … verify` is the RCP resolve guard, whose
> whole point is that *a resolve break and a test break are different reds*; `mvn -DskipTests … package` is the
> dist build. Reading the flag gets both backwards. **The goal is what says verdict or artifact.**

One genuine list survives — five verifying verbs — and it is named as a list rather than dressed up as a
derivation. A check added as `test:whatever` is picked up with no edit; only a new *kind* of verb needs one.

Two parsing changes were forced by the new files. `rcp-resolve` writes an `mvn` invocation as a folded `run: >`
with the goal on its own line, so block scalars had to be reassembled — a line-wise reader sees
`mvn -B -e -ntp -DskipTests` with no goal and decides it is not a check, *by saying nothing*, which is also how it
would treat a real check it had stopped understanding. And `&&` chains had to be split, because the interesting
half of one is rarely the first.

### Runnability is read off the invocation, not off a roster

Three checks need infrastructure this machine has not got. The obvious encoding — a flag per workflow — is wrong,
and `supply-chain` shows why in one file: it holds the full reactor, a check wanting a live PostgreSQL, and a
Python self-test that runs anywhere. A per-workflow flag skips two runnable checks to avoid one that is not.

> So the requirement is read off `-Ppostgres-it` and `-Ptycho`, **profile names that already say what they want**.
> A list of which checks need infrastructure goes stale exactly when someone adds the next one; a rule that reads
> the flag cannot. Skipped checks print a `SKIP` line naming what they wanted and are counted again in the
> summary, because the map's opening rule is that a skipped check and an absent check must not look alike.

### Six failures, from two causes, neither of them the runner's

**Four were one missing build.** `@vellum/svelte` and `@vellum/vue` are consumed through `dist` — their `types`
and `exports` both point there — and `web-ci` built neither. Their own typecheck and test pass from source, which
is exactly why nobody noticed: **a build only a *dependant* needs is one nothing in its own step would ever miss.**
The two example-SPA steps then fail to resolve the module, and `starter-template` fails the same way at
`scripts/verify.mjs` (8 of its 12 checks). Building the two packages locally turned all five green, which is the
evidence; the fix is one line in each of two steps in `web-ci` and two in `starter-template`.

**One was a real manifest defect.** `com.vellum.workbench.tests` imports `org.eclipse.core.commands` and declared
neither an `Import-Package` nor a `Require-Bundle` for it — it resolves only because `org.eclipse.ui` re-exports
it, which is precisely the case the lint's own message hedges about. Five sibling bundles declare it; this one was
the outlier, since 2026-08-30. Declared, and the lint goes green.

> `rcp-resolve` runs on PR and manual dispatch, `web-ci` and `starter-template` on PR and push to default. Not one
> of those events has happened, so all six checks had been failing into an empty room for two weeks. This is the
> fourth time in three days that the answer to "how was this missed" is *the workflow that would have caught it
> has not been triggered* — and the sixth, seventh and eighth checks found that way.

### What is asserted and what is not

The two workflow fixes are verified to the extent this machine allows: the builds were run and the five checks
went green. The manifest fix is verified against the lint only — **the Tycho resolve needs a P2 target platform
and is one of the three skipped checks**, so "the lint passes" is the whole claim and the resolve is untested
here. Adding a `Require-Bundle` on a bundle `org.eclipse.ui` already requires is close to risk-free, and that is a
judgement rather than a result, which is why it is written down as one.

> **That paragraph is wrong and is quoted as it stood.** The Tycho resolve was never untestable here; it was
> untested because I had decided it could not run. It takes 63 seconds. The entry two below is what happened when
> somebody asked why a machine that runs SWTBot would lack a P2 repository.

All 45 runnable checks pass, in about nine minutes, six of which is the reactor.

## The gate results at `92a15e8`, with a limit the run itself cannot see

Parity and the browser tiers, clean tree, both through the derived runner: `transpiled-engine` **7/7** in 39 s,
`browser-e2e` **15/15** in 94 s.

Parity 32/32 across the one-shot merge, worker, session and store runners, 18/18 conflict/resolve, WA 59/59
converged and its shrink self-test green. Tiers: WB soak 55, WC soak 22, endpoint 33, gateway 27, blob 9,
realtime 11, live-loop 19, tags 7, adapters 10 and 6, SPA 2/4/5/5/4 — every count checked by its runner against
the row the map publishes. The parity figures are identical to the runs at `8e24e5e`, `241e9da`, `e4ab6ff`,
`5fa6854` and `71bf5ee`.

**Nothing chose which checks ran.** Two `--workflow=` arguments, and the twenty-two under them came out of the
YAML. That is the first gate run where the invocation list was not something a person could have got wrong.

### The limit, which is the only part worth reading twice

`92a15e8` edited `web-ci.yml` and `starter-template.yml` — and **neither is one of the two workflows this run
covered.** A gate run over the tiers is not a gate run over the change, and here they barely overlap: the commit
touched two workflow files, an OSGi manifest, the resolver and prose, none of which the parity or browser tiers
can reach.

> So the identical parity numbers say nothing about this commit beyond *nothing drifted*. What actually covers the
> change is elsewhere: the 45-check run made before committing, which exercised `web-ci` and `starter-template`
> end to end and went green; `ci-tiers.test.ts`, which asserts `web-ci` resolves only verifying verbs, so the
> `npm run build` lines added by this very commit are correctly read as setup rather than silently becoming two
> new "checks"; and the lint, for the manifest.

That last one is the reason to write this down rather than file a green run and move on. **A run that cannot reach
the change is not evidence about the change**, however many checks it contains, and a table of twenty-two passes
is exactly the shape of thing that gets quoted as though it were.

The Tycho resolve is still unrun — it needs a P2 target platform and is one of the three skipped checks — so the
manifest fix in the previous entry remains verified against the lint alone.

> Also wrong, and for the same reason as the paragraph it repeats. Both are left standing because the next entry
> is about how a claim like this gets made twice without anyone checking it once.

## Two of three skips were mine, and nobody had to look hard to find them

*"You're able to run SWTBot, so there's a P2 repo for Tycho resolve. Should this test be skipped?"*

No. It takes 63 seconds. The SWTBot tier takes another 103 and passes 76 tests under `xvfb-run`. Both had been
marked *needs a P2 target platform* and skipped, and the entry two above says so twice — once as "verified against
the lint only", once as "the Tycho resolve is still unrun". Both paragraphs are quoted where they stood.

### The half that was right, and the half that was a guess wearing its clothes

The requirement was **detected** from the invocation: `-Ptycho` and `-Ppostgres-it` are profile names that say what
they want, and reading them beats a hand-kept roster. That reasoning is sound and it is why the mistake looked
finished.

What followed it was not detection at all. *A developer machine does not have a PostgreSQL service or a P2 target
platform* is a claim about this machine, and nothing measured it.

> **The flag says what a check wants; only a probe says whether this machine has it.** One of those is read off
> the tree and one has to be found out, and I shipped the second with the authority of the first — in a tool built
> to stop exactly that, a fortnight after the same failure in four contract tiers, in a file whose own comments
> argue against hand-maintained assumptions. **Deriving the right question does not license guessing the answer.**

### What earns a skip now

A probe. `-Ppostgres-it` opens a socket to `127.0.0.1:5432` before every gate and skips only if nothing is
listening, printing what it probed for and did not find. `-Ptycho` carries no requirement at all, because running
it settled the question. Forty-eight checks resolve, forty-seven run here, one is skipped and the skip is
*measured*.

The falsification is in the test rather than the manifest: a requirement whose probe answers yes is run, one whose
probe answers no is skipped and keeps its reason. Both directions, so it cannot pass by the probe always saying
the same thing — which is precisely how the assumed version passed.

### Running it found a second defect, this one in the runner

`xvfb-run -a mvn …` is stripped so the Maven goal underneath can be classified, and the first version never put it
back. The SWTBot tier that had just passed by hand went red inside the runner at error code 13, *after* its
headless bundles had gone green — the UI test application launching with no display.

> **A command you rewrote in order to understand it is not the command you were asked to run.** The wrapper is
> part of the invocation, not decoration around it, and the tool now carries it separately and restores it at
> exec. Worth the fright: a runner that silently drops part of a command is a runner whose green means something
> other than what the workflow means by it.

The strict typecheck caught a second, smaller one in the same run — two `any`s in the test I had just written,
found by `web-ci`'s own `@vellum/client typecheck` check running under the tool for the first time. Both failures
in that run were mine; neither was in the tree.

### The correction that actually matters

The manifest fix from the previous entry is no longer "verified against the lint alone". The Tycho resolve passes
with it, and `HistoryCommandServiceLiveTest` — the test whose imports started this — runs green among the 76.
**A judgement recorded honestly as a judgement is still not a result**, and this one only became a result because
somebody asked a one-line question about a machine that plainly had the thing I said it lacked.

## The gate results at `2bf8f48`: every check CI runs but one, and that one was probed for

**47 of 48 checks, all PASS, 11 m 46 s**, clean tree. The skip is the `-Ppostgres-it` check, and the line it
printed says what it is: *probed for a PostgreSQL service on 127.0.0.1:5432, not found.*

| workflow | checks | notable |
|---|---|---|
| `transpiled-engine` | 7 | parity 32/32 ×4, conflicts 18/18, WA 59/59 + shrink self-test |
| `browser-e2e` | 15 | WB 55, WC 22, contracts 33/27/9/11, live-loop 19, tags 7, adapters 10+6, SPA 2/4/5/5/4 |
| `web-ci` | 19 | typecheck + test across ten packages |
| `starter-template` | 1 | `create-vellum-app` 12/12 |
| `rcp-resolve` | 3 | split-package lint, Tycho resolve 35.8 s, **SWTBot 103.6 s** |
| `supply-chain` | 2 of 3 | reactor 372.8 s, replay self-test; Postgres skipped |

The three slowest are the reactor at 373 s, SWTBot at 104 s and WA's soak at 37 s — 514 of 706 seconds in three
checks.

### Why this one was re-run rather than quoted

The 47-check run in the previous entry was made on the working tree, and *this time the difference was not
cosmetic*: the commit also edited `verification-map.md`, which is the table **every browser tier reads at run
time** through `declared-count.mjs`. A mangled row would not have shown up in the earlier run, because the earlier
run read the earlier table.

> The Java half of that was covered by the doc guards, and `declared-count.test.ts` covers the Node parser — but
> both are tests *about* the table, and the fifteen tiers are the things that actually consult it. **The previous
> two entries both said a run predating the commit was probably equivalent; this is the first time that would
> have been a real gap rather than a scruple.** Twelve minutes settles it either way, which is the argument for
> not deciding.

### What is now true that was not two entries ago

The RCP tier is no longer a thing this machine is presumed unable to run. `rcp-resolve` goes green here end to
end, which means the manifest fix is verified by the resolve and by the 76 SWTBot tests rather than by the lint
alone — and it means **one skipped check remains in the whole of CI's surface**, not three, with the one that
remains skipped for a reason a socket connection establishes rather than a reason I asserted.

The unchanged part is worth repeating in the same breath: `rcp-resolve` still runs on PR and manual dispatch, and
`web-ci`, `starter-template`, `browser-e2e` and `supply-chain` on PR and push to default. Nothing on this branch
has triggered any of them. **Every check in this table passes here and none of them has run in CI** — which is
the condition this whole run of entries has been about, and it is not fixed by a local gate going green.

## The incident recorder, and two defects the tests found before the reactor did

Steps 3, 4 and 5 of [the diagnostics note](client-diagnostics-and-metrics.md) §6: a typed, deduplicated, bounded
incident recorder; a pluggable sink with age-and-size retention; and one export that carries incidents and
counters beside the Sync Trace. The note's own status line said *"Built: nothing in this note"* and is corrected.

### The shape the retries force

A classic first-failure capture writes a file per throw. That is wrong here and the reason is a property of this
system rather than a preference: **`SyncRetry`, the SSE reconnect loop and the load-shed 503 path all mean a
correct client throws and recovers routinely.** Capture at every throw and the record fills with successful
retries; capture only where an exception finally surfaces and the throw-site context is already gone.

> So both happen, and the split is the design: **record at the throw, persist at the escape.** Twenty retried
> disconnects are one in-memory row with a count of twenty and nothing on disk; the give-up that follows writes
> one line carrying that count — because *failed immediately* and *failed after seven retries* are different
> defects with different causes, and a capture that flattened them leaves a support engineer unable to tell which
> they are looking at.

### The rule that decides what a record may contain

`DriftReport.differences()` is element-level detail *including* `expected = …` and `actual = …` values. A recorder
that folded that list into a record would be copying the model into a diagnostic that outlives the operation — the
exact thing the operator audit record refuses when it stores a canonical form's digest and never the form, so that
an audit log does not become a second copy of data a tenant may need shredded. A file on a laptop has the same
obligation with less supervision.

So a drift incident carries both digests and the **count** of differences. The test plants a distinctive string in
the differences and asserts it never appears in the record; injecting the obvious "improvement" — putting the
differences in — fails it by name.

### Two defects, both found by a test rather than by review

**The recorder could be broken by the thing it was recording.** `recordThrown` read `thrown.getMessage()` in the
argument list of the guarded call — and an argument list is evaluated *before* the call it belongs to. A throwable
with a hostile `getMessage()` escaped the recorder and broke the caller at the exact moment the caller was already
failing, in a class whose javadoc promises the opposite.

> **The argument list is not inside the try, however much it looks like it.** The guarantee was written, asserted
> and wrong, and the assertion is what noticed.

**Retention read two clocks.** The sink names a file from its own clock and was ordering and ageing files by the
filesystem's mtime. Those agree in production and diverge everywhere else: a backup, a restore, a copy between
machines or an image rebuild all rewrite mtime without the incidents inside getting any newer, and retention would
then keep what it should drop. A test with an injected clock found it by disagreeing with the filesystem — which
is the same disagreement a backup tool would cause, in a form somebody notices. The filename is now the only
clock.

### Where the bound turns away

Deduplication collapses a storm to one row, so the bound is on *distinct* incidents. When it is reached the
recorder keeps what it has and counts what it refused, rather than evicting the oldest — evicting the oldest
discards the first failure, which is the one the whole idea is named after. The bundle prints
`NOTE: the bound was reached, so this is not a complete list of what went wrong`, because **a truncated list that
does not say it is truncated is read as the whole story.**

The same rule runs through the export: it prints `capture: OFF` when nothing was being recorded and
`persistence-error:` when the sink cannot write, because an empty `incidents.txt` otherwise means both *nothing
went wrong* and *nothing was kept*, and telling those apart is the first exchange of every support conversation.

### No manifest rows, and the cost that is not a benchmark

Both injections above fail their tests by name and immediately: they are direct assertions over a subject nothing
is moving, which is the loud kind of decay rather than the silent kind a manifest row is for. The manifest also
sits at capacity, so saying this out loud matters — *we are out of room* is exactly the pressure that turns a
criterion into a rationalisation, and it is not the reason here.

§5.8 of that note says price a standing cost rather than argue it. The honest answer is that there is nothing to
price: **every capture site is on a path that has already failed** — the `catch` in the HTTP exchange, the
drift-detected branch, the chain-mismatch branch, the bisection's result, the give-up hook. A benchmark comparing
two identical success paths would measure its own noise. That is a reviewed claim about five call sites and not a
guarded one; nothing fails if a sixth is added somewhere hot.

Reactor green: 3,489 tests, 0 failures, 57 skipped.

## The gate results at `5a04599`, and a guard that refused for the right reason on the wrong file

Parity and the browser tiers, clean tree, through the derived runner: `transpiled-engine` **7/7** in 72 s,
`browser-e2e` **15/15** in 124 s. Parity 32/32 across the one-shot merge, worker RPC, session loop and store loop;
18/18 conflict/resolve; engine-soak 59/59 converged with its shrink self-test green. Tiers: browser-storage 55,
multi-process 22, contracts 33/27/9/11, live-loop 19, tags 7, adapters 10 and 6, SPA 2/4/5/5/4 — the first run
under the new tier names, each count checked by its runner against the row the map publishes.

### The first attempt failed all twenty-two

`STALE: the transpiled engine bundle is older than its sources — newer: IncidentRecorder.java`, from every
engine-dependent check, in a tenth of a second each.

The refusal was correct and its reason was not. The transpile closure is `client/*.java`, a **single-level**
wildcard, so `client/health/` is not transpiled and `FileIncidentSink`'s `java.nio` never goes near J2CL. But
`freshness.mjs` scans the whole `repository-client/src/main/java` **source root** rather than the closure, so any
change anywhere under it marks the bundle stale.

> That is the right trade, and worth writing down because it looks like a bug. The alternative is reimplementing
> the pom's include/exclude rules in JavaScript — **a second copy of the closure, which is the duplication that
> has caused three separate incidents this week.** Over-refusing costs one 35-second rebuild and names the file
> that triggered it. Under-refusing means the browser tiers comparing against an engine that is not the one in the
> tree, which is the entire failure this guard exists for.

A conservative guard that is occasionally wrong in the safe direction is not the same thing as a guard that is
wrong. The distinction is which way it fails when it is uncertain, and this one fails toward doing the work again.

### An accidental confirmation in the same run

Of the fifteen browser tiers, exactly one passed while the other fourteen refused: `run-adapters-online.mjs`,
which is the one tier that never loads the transpiled bundle. Nobody designed that as a check and it is better
evidence than a designed one would have been — *the set of tiers the freshness guard gates turned out to be
exactly the set that depends on the thing it guards.*

### What this run cannot say about this commit

`5a04599` is the client-side incident recorder, its sink, and the fold into `DiagnosticBundle` — **all of it Java,
none of it reachable from these twenty-two checks.** The browser client is a separate TypeScript implementation
and does not have an `IncidentRecorder` to exercise. So the green here means the diagnostics work disturbed
nothing in the engine or the browser stack; it is not evidence about the diagnostics themselves, which the
reactor's 3,489 tests covered and this did not.

> Recorded because a table of twenty-two passes under a commit message about incident capture invites exactly the
> wrong inference, and the entries that keep having to say this are the ones about runs that could not reach the
> change.

### One number that moved, and was not chased

`engine-soak --soak` took 65.8 s against a usual ~37 s, and `run-spa-conflict` 36.4 s against ~34 s. The soak is
seeded, so the work is identical run to run; the reactor and the mergecore rebuild had just finished, which makes
machine load the obvious explanation and the timing not worth pursuing. Noted rather than investigated, and noted
rather than silently dropped — a number that moves and is never mentioned is how a real regression gets its first
free pass.

## One fact, read once: sharing the reachability rule instead of the state machine

The question that started this was narrower than what it turned into: *is `CHECKING` derivable from
`ClientHealth`?* The answer is no, and establishing why identified what the actual duplication was.

### What was duplicated, and what was not

The workbench had `ConnectivityMonitor` — ONLINE / OFFLINE / CHECKING, fed by `WorkbenchSession.traced`, which
catches around every server call, classifies the exception and reports a verdict. The transport underneath had
already decided the same thing structurally: `RepositoryHttpClient.exchange` knows whether a round trip completed
without reading a stack trace to find out. Two modules, two classifiers, one fact.

The tempting fix — derive connectivity from `ClientHealth` and delete the monitor — is wrong, and wrong in the
dangerous direction. `ClientState` has a declared precedence, `DRIFTED > OFFLINE > REAUTHENTICATING > BLOCKED >
DEGRADED > ONLINE`. A client that is both drifted and offline reports `DRIFTED`, because for the application
audience drift is the more urgent thing to show. Read that state as reachability and a disconnected client reads
as online. The precedence is correct for what it is for and unusable for this.

`CHECKING` is a second reason, and a more interesting one. It is the interval during which a probe *the monitor
started* is in flight. The health has nineteen counters and not one event for "something began" — every one of
them is something that finished. That is not a gap to be filled but a difference in kind: **one records what
happened, the other can go and ask.**

> So what got shared is the **rule**, not the state machine. `TransportFailures.isUnreachable` in `client.health`
> is now the single definition of *did the server answer?* — transport or IO failure anywhere in the cause chain
> means absence, and a 401, a 403, a quota refusal or a validation error means the server was there and said no.
> `ConnectivityMonitor` delegates to it; `ClientHealth.onReachabilityChange` reports its verdict change-only after
> the first exchange; `ConnectivityMonitor.follow(health)` joins them; `RepositoryConnector` wires it per
> connection. `traced` still reports, for paths this client does not carry — the same truth from a second
> reporter, which is idempotent, rather than a second copy of the rule, which was not.

Both refusals are guarded rather than commented. Deriving reachability from `ClientState` fails
`ConnectivityFollowsHealthTest.anOfflineAndDriftedClientIsStillReportedOffline` with `expected: <OFFLINE> but was:
<ONLINE>`. Breaking the shared definition fails the *pre-existing* `ConnectivityMonitorTest`, which is the useful
part: it proves the delegation is real and not a second implementation that happens to agree today.

### A name clash that was informative

The shared classifier was called `Reachability` until it collided with `ConnectivityMonitor.Reachability`, the
probe interface. Renaming it to `TransportFailures` was not a cosmetic fix around a compiler complaint. The two
names wanted the same word because they are adjacent and they are not the same idea: one classifies a failure that
already happened, the other goes and asks. That is the same distinction `CHECKING` is made of, surfacing a second
time in a second place — which is usually what a name clash is.

### The RCP wiring, and the test that had to avoid the older path

`connectivity.follow(health)` is one line in `RepositoryConnector`, and until this entry nothing would have failed
if it were deleted. That is the shape of gap worth naming: the RCP tier was green, and green over a wiring line
nothing covers reads as coverage it does not have.

`ConnectorWiresHealthToMonitorTest` closes it — an in-process server, a real connection, the server stopped, and
then a **direct gateway call**. The direct part is the whole design. `traced` catches and reports to the monitor
itself, so a test that went through it would pass with the health wiring deleted: it would be exercising the older
of the two paths and reporting on the newer. With `traced` out of the picture the health is the only route from a
failed round trip to the monitor.

Falsified rather than asserted: removing `connectivity.follow(health)` fails it on the monitor assertion, with the
health assertion one line above it *still green* — which is exactly where the line is drawn.

It is deliberately not a falsification-manifest row. A replay costs a two-minute Tycho build against a manifest
budgeted at 15.1 seconds a row, and the manifest is at 282 of a 282-row capacity. Adding it would mean raising the
ceiling for a single row eight times the cost of the average one, and the ceiling's whole value is that raising it
is uncomfortable. Guarded where guarding is cheap, and recorded here rather than counted where it would distort
the budget.

### The second test says what it does not prove

`aServerThatRefusesTheCallIsStillAServerThatAnswered` checks the classifier end to end over a real socket: a
rejected session token leaves `lastExchangeReachedTheServer()` true. Its monitor assertion is a negative and its
javadoc says so — the monitor is already ONLINE when the refusal arrives and the health reports changes only, so
there is no transition available to observe. Written down because the alternative is a green assertion in a file
whose name promises the wiring is covered, when only the test above it covers that.

## The gate results at `74bd97c`, and a number that is no longer explainable as load

Parity and the browser tiers, clean tree, through the derived runner: `transpiled-engine` **7/7** in 73 s,
`browser-e2e` **15/15** in 121 s. Parity 32/32 across the one-shot merge, worker RPC, session loop and store loop;
18/18 conflict/resolve; engine-soak 59/59 converged with its shrink self-test green. Tiers: browser-storage 55,
multi-process 22, contracts 33/27/9/11, live-loop 19, tags 7, adapters 10 and 6, SPA 2/4/5/5/4 — 219 checks, each
count checked by its runner against the row the map publishes.

### The freshness guard refused first, for the same reason, on a different file

`ClientHealth.java` lives under `repository-client/src/main/java`, which is the source root `freshness.mjs` scans;
`client/health/` is not in the transpile closure, which is a single-level `client/*.java` wildcard. So the bundle
could not have been stale in any way these twenty-two checks can see, and the guard stopped them anyway. Cost: one
18-second rebuild.

The previous entry argued this trade at length and the argument stands. What the *second* occurrence adds is that
the cost is now known rather than estimated — it is an 18-second rebuild, it recurs on any change under two large
source roots, and it is the price of not keeping a second copy of the pom's include/exclude rules in JavaScript.
Cheap enough that nothing needs doing; recorded so that if it ever stops being cheap, there is a baseline to
notice it against.

### The engine-soak timing was explained away last entry, and the explanation was wrong

The previous entry recorded `engine-soak --soak` at 65.8 s against a usual ~37 s, attributed it to machine load
because the reactor and the mergecore rebuild had just finished, and declined to pursue it. That was the wrong
call and this run is why.

| Reading | Conditions | Time |
|---|---|---|
| `71bf5ee`, ledger table | in-tier | 35.7 s |
| `5a04599`, previous entry | in-tier, after a reactor | 65.8 s |
| `74bd97c`, this run | in-tier, after a mergecore rebuild | 67.1 s |
| `74bd97c`, bare, idle machine | nothing else running | 67.6 s |
| `74bd97c`, bare, idle machine | nothing else running | 64.9 s |

**Four readings clustered at ~66 s against one at 35.7 s.** The soak is seeded, so the work is identical run to
run; two of the four were taken with nothing else on the machine. Machine load does not survive that, and
`run-spa-conflict` — the other number the previous entry flagged — sits at 36.2 s against ~34 s, which is the
shape noise actually has. One number moved by a factor of 1.85 and stayed there, and the other did not move.

Nothing in the commits between `71bf5ee` and here obviously explains it: the incident recorder is in
`client/health/`, outside the transpile closure, and `SynchronizationController` is explicitly excluded from it.
So the cause is not identified, and this entry does not claim one.

> The point worth keeping is the process failure rather than the timing. **A number that moves once has an
> explanation available; a number that moves and stays has a cause.** The previous entry reached for the
> explanation that was nearest to hand — a reactor had just run — and the two-minute check that would have tested
> it was to run the thing again on an idle machine. It was not run, and the observation went into the ledger with a
> conclusion attached that a single re-run falsifies.

Left open deliberately rather than chased here. Bisecting it is four mergecore rebuilds and four soaks, about six
minutes, and it is a decision about where the next six minutes go rather than something to spend on the way past.

### What this run cannot say about this commit

`74bd97c` is the shared reachability classifier, the health-to-monitor link and the RCP wiring — **all Java, none
of it reachable from these twenty-two checks.** The browser client is a separate TypeScript implementation with no
`ClientHealth` to exercise. The green here means the reachability work disturbed nothing in the engine or the
browser stack; the evidence about the work itself is the reactor's 3,416 tests and the RCP tier's 78.

## The soak bisect: no commit, and the whole machine is 1.8× slower

The previous entry said a number that moves and stays has a cause, and left finding it for later. It was bisected
instead, and the answer is that **no commit in this repository caused it**.

### The one experiment that settled it

`71bf5ee` — the commit whose ledger table records 35.7 s — checked out into a worktree, its bundle rebuilt with
the same documented command, its harness run twice:

```
71bf5ee  wa-harness.mjs --soak   66.9 s
71bf5ee  wa-harness.mjs --soak   65.4 s
```

The same commit, the same command, against 35.7 s in its own entry. Nothing between `71bf5ee` and here is
implicated, which the sources had already suggested and this proves: the transpile closure is
`core/{merge,conflict,operation,model,change,version,editsession,validate}` plus a short include list, and
`client/*.java` **minus** `SynchronizationController` and `RealtimeSynchronizer`. Everything committed since —
the incident recorder, the sink, `TransportFailures`, `ClientHealth` — is in `client/health/`, outside it. The
transpiled engine's input set is byte-identical across the range, and the harness diff is a rename plus comments.

A bare run was timed too, to rule out the obvious mis-measurement — that the 35.7 s row was a non-soak run wearing
a soak label. It was not: bare is 12.0 s.

### What the old table turns out to be: a twenty-two-point control

The `71bf5ee` entry recorded a time for every tier, which makes it a better instrument than it was written to be.

| tier | 71bf5ee | 74bd97c | ratio |
|---|---|---|---|
| engine-soak `--soak` | 35.7 | 67.1 | **1.88** |
| engine-soak `--selftest-shrink` | 1.7 | 3.0 | **1.76** |
| browser-storage | 11.1 | 14.6 | 1.32 |
| multi-process | 6.6 | 7.8 | 1.18 |
| endpoint / gateway / blob / realtime | 5.7 / 5.1 / 4.8 / 4.1 | 6.9 / 6.5 / 6.0 / 4.8 | 1.17–1.27 |
| live-loop | 3.8 | 4.9 | 1.29 |
| adapters-online | 3.7 | 5.1 | 1.38 |
| SPA live / server-ui / two-client / presence | 3.6 / 3.5 / 4.1 / 3.4 | 4.4 / 4.9 / 5.9 / 4.2 | 1.22–1.44 |
| `run-spa-conflict` | 34.3 | 36.2 | **1.06** |

Read down the ratio column and the shape is unmistakable. **The two pure-CPU tiers moved by ~1.8×; everything
dominated by fixed waits moved by nothing.** `run-spa-conflict` is 34 seconds of two Chromium clients waiting on
each other and it is the flattest number on the page. That is what a slower CPU looks like and it is not what a
code regression looks like — a regression in the engine would move the engine tiers and leave the browser tiers
where they were.

> And the tier that rules out the remaining suspect is one nobody chose for the job. The previous entry noticed by
> accident that **`run-adapters-online.mjs` is the one tier that never loads the transpiled bundle**. It is 1.38×
> slower. So "the bundle came out of J2CL less optimised this time" cannot be the explanation: work that never
> touches the bundle got slower too.

The container this session runs in is roughly 1.8× slower on CPU-bound work than it was several hours ago. Nothing
in Vellum changed.

### What this costs, and what to do with the old numbers

Every absolute second recorded in this ledger is a measurement of a machine as much as of the code, and the
machine is not controlled. The two prior entries that compared a timing against "a usual ~37 s" were comparing
across an uncontrolled variable without saying so.

> The fix is not to stop recording times — the times caught this. It is to **compare ratios inside one run rather
> than absolutes across runs**, which the table above does and which is why it reads so cleanly. A tier that
> doubles while its neighbours hold is a signal; a tier that doubles while everything doubles is a datacentre.

The previous entry's framing is corrected rather than deleted: *a number that moves and stays has a cause* is
still right. What was wrong was the unstated assumption that the cause is in the repository.

### The cost of not chasing it, now that it is known

Two worktree builds and four soak runs: **nine minutes**, against a suspicion that had been carried across two
entries and would have been carried into every future timing comparison. The previous entry priced the bisect at
six minutes and declined it. That was close on the estimate and wrong on the decision.

## The Client Health view, and an assertion that passed on a view that throws

The diagnostics note's three instruments — counters, state, incidents — reach a user. `ClientHealthView` in
`com.vellum.workbench.dev` renders them as a status line, a counter table and an incident table, in the Developer
perspective beside the Sync Trace and Server Status.

### Four decisions the building forced

**Three panes, because they are three questions.** The note's case for three instruments rather than one is that
*what now*, *how often* and *what went wrong the first time it did* are asked by three different people. A single
scrolling log would have contradicted that in the layout while the prose went on asserting it.

**Capture follows the view; persistence does not.** Opening attaches an `IncidentRecorder` and closing detaches —
the lifetime rule `SyncTraceView` uses, and cheaper here, since every capture site sits on a path that has already
failed. Writing to disk is the half carrying §5.2: it outlives the process and lands on a laptop nobody is
supervising, so it stays off until somebody chooses a directory, and the status line says which mode is running.

**Not connected is a state, not an empty table.** Nineteen zeroes are indistinguishable from a perfectly healthy
session.

**One bundle, two buttons.** Both this view and the Sync Trace export. Assembled separately they would produce two
zips differing in content, and the first exchange of a support conversation becomes working out which one arrived.
`DiagnosticExport` is the one assembler both call — and it was worth building for a second reason:
`DiagnosticBundle.addIncidents` and `addClientMetrics` had **only test callers**. Step 5 of the note existed in the
module and not in the product, which a green module build says nothing about.

### The assertion that passed on a view that throws

The perspective test asserted `bot.viewByTitle("Client Health")` was non-null, and adding the view to it looked
like coverage. It is not. A view *reference* exists as soon as the perspective lists the view — before the part
class is loaded, let alone `createPartControl` run.

Falsified rather than reasoned about: a `throw` planted at the top of `createPartControl` was run against both
assertions.

```
DeveloperPerspectiveTest.clientHealthViewBuildsItsControls:72 the view part was constructed, not replaced
    by the platform's error part: org.eclipse.ui.internal.ErrorViewPart@9d69fd4
```

The new assertion caught it and **`developerPerspectiveShowsTheDiagnosticsViews` passed in the same run** — on a
view that throws on every open. The platform substitutes `ErrorViewPart`, the reference stays exactly as
non-null as before, and a title lookup cannot tell the difference.

> A UI assertion that resolves a handle is testing the registry, not the thing registered. The distinction only
> shows up under injection, which is why the injection is the deliverable and not the green run.

A second injection in the same pass removed `addClientMetrics` from the assembler, and
`aConnectedExportCarriesTheCountersAndTheIncidents` failed on `client-metrics.txt` — so the fold that had only
test callers now has a production caller that is itself guarded.

### One defect fixed on the way

`ClientHealth` had `onStateChange` and no way to unregister. A view registers on open and would have had nothing
to call on close, so every open/close cycle leaves a listener calling into a disposed widget from whichever thread
caused the transition — a diagnostic breaking the client it reports on, which is the one thing every listener rule
in that class exists to prevent. `removeStateListener` and `removeReachabilityListener` were added; the
`DiagnosticsRecorder` next door already had the pair, which is where the shape came from.

### What was run

Reactor green: 3,416 tests, 0 failures, 57 skipped. Doc guards 126. RCP tier 3/3 with 82 SWTBot-runtime tests,
four of them new. The RCP jar-freshness guard in `repository-rcp/pom.xml` refused the first attempt — `ClientHealth`
had changed and the installed jar had not — which is the third of the three freshness guards to earn its place
this week.

## A Windows build failure that was a data-loss bug on Linux

A `mvn clean install` on Windows failed the Golden Paths tour:

```
UncheckedIOException: cannot rewrite pending log at ...\projects\preview-library
Caused by: AccessDeniedException: ...\pending.log.rewriting -> ...\pending.log
    at FilePendingLog.rewrite   <- WorkspaceSdk.checkout <- previewUpdateDryRun
```

### What it actually was

The tour shares a project as `pv-ada` and checks the same project out again as `pv-bob` — two users, on purpose.
`WorkspaceSdk.register` asked the store for a slot with `projectSlot(projectId)`, **keyed on the project id alone**,
so both replicas were handed one directory. Ada's durable space holds `pending.log` open; Bob's registration opens
a second log on the same file and immediately rewrites it. Windows refuses a rename over a file somebody holds
open, and that refusal is the entire reason anyone found out.

Probed on Linux rather than reasoned about, with the detector `OpenHandles` already in the tree:

```
HANDLES after ada = [.../projects/preview-library/pending.log]
HANDLES after bob = [.../projects/preview-library/pending.log,
                     .../projects/preview-library/pending.log (deleted)]
RECOVERED TITLE   = (element gone)
```

> Ada's handle is left on an **unlinked inode** and her recorded edit is gone from recovered state. No exception,
> no log line, nothing for the tour to notice. **The platform that crashed is the one that failed safe** — Windows
> turned a silent loss of a user's pending edits into a build failure with a stack trace.

This is the second time this exact asymmetry has produced a defect here, and the ledger entry for the first one
said so: *a test that leaves a handle open is a Windows failure written on Linux.* That entry fixed the tests and
built the detector. It did not occur to anybody — me included — that the same asymmetry was sitting in the
production slot allocator, where the second handle is not a leak but a second writer.

### What changed

- **A slot belongs to a replica, not to a project.** `projectSlot(projectId, localName)` allocates per local name,
  which is what distinguishes two checkouts of one project.
- **Allocation, not derivation.** If the derived directory is taken — a replica renamed away from a name still owns
  its slot — a numeric suffix is used rather than the slot reused. The key is persisted in the handle and never
  recomputed, which the first version of the new test got wrong and the store was right to answer literally.
- **`deleteProject(stateKey)`, not `(projectId)`.** A project id no longer locates a slot, so recomputing one from
  it would delete the wrong replica or nothing. Every caller already had the handle.
- **A local name is not a filename.** It is user-supplied and may contain `: \ ? *`, end in a dot or space, or be
  `CON` — all legal on Linux, all refused or silently altered by Windows. Sanitised at the seam, with the cases
  asserted rather than commented.
- **`ProjectSpace.enableDurability` closes the log it is replacing.** It overwrote the field, which leaks a handle
  on POSIX and arms an `AccessDeniedException` on Windows.

### The doubles were keying on the project id too

Three `WorkspaceStore` test doubles returned `"/state/" + projectId`. Left alone they would have re-created the
collision inside the tests that exist to catch it — a fixed seam and a double that still models the defect is how
a fixed bug comes back. They key on the local name now, and say why.

### Two tests that were asserting the store's private layout

`WorkspaceSdkLifecycleTest` spelled out `root/projects/projA`, and went red at this change rather than at any
change to the behaviour it names. It reads the slot from the handle now. A slot is opaque by construction; a test
that writes the path out has quietly made the layout part of the contract.

The spec-citation guard also fired, on `WorkspaceStore.java`: `spec §4.5` exists only in the offline-client spec.
The citation was already wrong — it had been split across two source lines, and the checker matches within a line.
**A guard that reads line by line cannot see a claim that wraps**, and a reflow is enough to change whether it is
checked at all. Noted, not fixed here: making the citation check span lines is its own change.

### Falsified

Reverting `projectSlot` to project-id keying fails both new assertions by name — the slot rule and, separately,
the recovered-state one that shows the harm. Two assertions on purpose: a scheme returning two different strings
for one directory would satisfy the first and still lose the edit.

Reactor green: 3,420 tests, 0 failures, 57 skipped. Doc guards 126. RCP tier 3/3. The Golden Paths tour, which is
where the report came from, passes.

### The gap this leaves

**There is no Windows in CI**, and both defects in this entry were POSIX-invisible. `OpenHandles` catches the
test-side shape on Linux and caught nothing here, because the second handle was opened by production code doing
what it was told. The honest position is that this class of bug is currently found by somebody running the build
on Windows, and that is a person rather than a check.

## The progress note, and a freeze that a progress bar would not have fixed

[client-progress-and-cancellation.md](client-progress-and-cancellation.md) — written in answer to "what are the
options for wiring up a standalone progress monitor for longer-running client actions?", audited as it was
written, and proposing nothing until its first finding is dealt with.

### The question was about a progress monitor and the answer was not

`SyncHandler.execute`, `CommitHandler.execute` and `UpdateHandler.execute` call `WorkbenchSession.tracedVersioned`
**directly, on the UI thread**. So a slow sync does not render a bad progress bar today; it freezes the workbench
and the window manager paints the not-responding ghost over it.

> An `IProgressMonitor` threaded into a call that still blocks the SWT event loop would repaint **nothing** — the
> monitor's own widget cannot be drawn by the thread that is busy. The first step is where the work runs; progress
> is what becomes reportable once there is somewhere to report from.

Worth recording as a shape rather than as a bug: *the requested feature was a reasonable response to the symptom
and would not have removed it.* Nothing about "add a progress monitor" is wrong, and it would have been built,
shipped, and left the freeze exactly where it was.

### Three negative findings, each of which decides something

**Two operations cannot report progress at all.** `BlobTransport` exchanges whole `byte[]`s in both directions, so
there is no instant at which an attachment transfer is partly done, and `exportHistory`/`importHistory` pass an
opaque `byte[]` through the gateway. Byte-level progress on either needs a streaming transport first. Written down
because "add progress to the long operations" reads as uniform and is not.

**Most of the wait is not work.** A contended `syncWhenFree` spends its time in `SyncRetry` backoff and in another
client's lock lease. A determinate bar over operations-applied would sit at zero through the entire interesting
part and then jump to full, which is a worse lie than a spinner.

**The best progress text in the system already exists and only prints on failure.** `SyncRetry.Budget` exposes
`attempts()` and `elapsed()`; `LockUnavailableException` carries `holder()` and `remainingLeaseMillis()`; and
`WorkspaceSdk.describe` already composes them into *"last refused by bob, whose lease had 28000 ms left"* — used
in exactly one place, the `SyncNotConvergedException` thrown when the budget is spent. Everything needed to say
*"waiting for bob, attempt 3, retrying in 4s"* is computed on every refusal and discarded.

> A diagnostic that exists and is only shown on failure is not a diagnostic, it is an epitaph.

### The two halves of cancellation are not symmetric

Before the request leaves the client, cancelling is free — the pending log is untouched and the next call carries
the work. After it is sent, cancelling is not available: that is precisely the ack-lost case the idempotent commit
token and the pending log's base-version stamp exist to survive. A client that "cancels" there has chosen to stop
listening, not to undo anything.

So *stop waiting* and *undo* must not share a button. A cancel that sometimes silently means neither is worse than
no cancel, because the user will believe it — the same rule the diagnostics note reached about capture, arrived at
from the opposite direction.

### A counting error corrected in the same turn

The first answer to the question said `traced` had five call sites. Five *files* match the grep; two of the
matches are prose — a javadoc `{@link}` in `RepositoryConnector` and a sentence in a test written earlier this
session about deliberately bypassing `traced`. There are **three** call sites. The note says three.

Small, and recorded because of what it is an instance of: a grep over a symbol counts mentions, and a mention in a
comment is not a call. That exact distinction is one the reachability guard in this repository already had to
learn — *a comment is not a reference, nor an import, nor a string literal that happens to match a class name* —
and it was rediscovered here by hand, one turn after being read.

### One stale claim fixed on the way past

`README.md`'s entry for [client-diagnostics-and-metrics.md](client-diagnostics-and-metrics.md) still read
*"analysis and proposal; nothing in it built"*. That note's own status line was corrected when steps 1–5 landed;
its index entry was not, and `DocLinksTest` proves a note is reachable from an index without reading what the
index says about it. Corrected to match.

## Moving the handlers off the display thread, and the half that cannot move

Step 1 of [the progress note](client-progress-and-cancellation.md) §6: Commit, Update and Sync no longer call
the transport from `execute(...)` on the SWT display thread. The note said this was "a change to the three
handlers and to nothing in the client tier". That was wrong in a way worth keeping.

### What moved, and what the contract refused to let move

`BackgroundWork` runs a supplier on a forked thread behind a modal, uncancellable progress dialog and rethrows
its `RuntimeException` unchanged. Through it:

- **Commit moved entirely.** A commit sends the pending batch and clears it; it does not mutate the project
  model, which is why `OutboxPusher` already commits on the drain thread and hops onto the writer loop only for
  the *update* inside its rebase round. Precedent, not a judgement call.
- **Update moved halfway.** `open()` and `preview()` are reads and moved. `SynchronizationController.update`
  fetches the span and applies it in **one call**, and the apply mutates the model — so the pair cannot move
  until it is two things.
- **Sync did not move at all**, and not merely because of that split. It is a locked update-then-commit holding
  a **fleet-wide lock** across the call. A worker thread races editing; hopping the apply back onto the display
  thread would hold that lock while queueing behind the SWT event queue, so every other writer in the fleet
  would wait on this workbench's repaints. Both options are worse than the freeze, so Sync keeps its freeze
  until there is an option that is not.

> The residuals are one shape: **the display thread is where this application serializes writes.** "Move the work
> off the UI thread" is available only for work that is not a write. That is the threading contract doing its
> job, and the design that gets past it separates the fetch from the apply — which is a client-tier change, not a
> handler one. The note's step 1 has been corrected to say so rather than being quietly widened.

### One defect the move exposed

`DiagnosticsRecorder`'s ring buffer was an unsynchronized `ArrayDeque`, and its class javadoc said *"SWT-free and
headless-testable"* — a claim about toolkits that reads like a claim about threads. It was correct while every
`traced` call came from a handler on the display thread, which was every call. Commit's no longer does, and a
background `append` now races the Sync Trace view's `entries()`.

Guarded around the buffer and **never** around the action: a recorder holding a lock across `action.get()` would
be a global mutex on every traced server call, so two concurrent commits would take twice as long *because
somebody opened the Sync Trace view*. There is an assertion for that, not just a comment.

### A detector sized by measurement rather than by taste

The concurrency test at 4 writers × 500 appends caught the unguarded buffer in **two runs out of three** — a
detector that reports "fine" about a live defect more often than a coin flip. At 6 × 4000 it caught it **five
times out of five**, and the guarded version passes five out of five as well.

> Both halves had to be measured. A race test is only worth having if it is *deterministic when the code is
> correct* and *reliable when it is not*, and those are two different experiments. Writing one and running it once
> green establishes neither.

### Falsified

Making `BackgroundWork` run inline fails `theWorkRunsOffTheDisplayThread`; making it wrap the cause fails
`aFailureComesBackUnchanged`. The second is the one that matters: `CommitHandler`'s catch block reads the
connectivity monitor and queues the user's commit for the offline drain, so a wrapped exception would have routed
every offline commit to an error dialog and dropped the work the offline-first design exists to keep. A refactor
that looks harmless and loses data is the reason that assertion is about object identity and not about a message.

Reactor green: 3,422 tests, 0 failures, 57 skipped. Doc guards 126. RCP tier 3/3 with 84 SWTBot-runtime tests.

## Reporting the wait, and two guards that were right to object

Step 2 of [the progress note](client-progress-and-cancellation.md) §6. `SyncRetry.reportingWaitsTo` takes a
listener; `SyncWait` carries the operation, project, reason, holder, lease, attempt, elapsed time and the delay
about to be taken; all three retry loops — `WorkspaceProject.push`, `WorkspaceSdk.syncWhenFree` and
`OutboxPusher`'s drain — feed it.

Every field was already being computed and thrown away. That is the whole feature: the client that waited thirty
seconds and then succeeded said nothing at all, and the one that waited thirty seconds and gave up explained
itself once, at the end, inside an exception.

### A reason, because there are two of them

The loops wait for two different things and already told them apart, because they must: a commit refused by a
**held lock** is not stale and updating it would be a wasted round trip, while one refused by a **moved head**
cannot be retried until it is rebased. Collapsing both into "retrying…" would discard a distinction the code had
already paid for, and the two call for different patience from the person waiting.

### Three decisions that are each one bug avoided

**Report before the sleep.** A report arriving when the wait is over describes something the reader can no longer
be waiting for — this note's own complaint in miniature. Asserted on ordering, not on presence.

**Report the jittered, capped delay.** The lease cap routinely shortens a ten-second backoff to milliseconds; a
report of the nominal figure would promise a wait four times longer than the one about to happen.

**One composer for the holder**, shared with the give-up message. Two sentences describing one refusal, in two
files, are two sentences that will disagree, and the one a user reads most is maintained least because it only
appears after something has already gone wrong.

### My own test asserted a clock reading

`theGiveUpMessageAgreesWithWhatTheWaitsSaid` required the live report and the give-up to contain the same string,
and it failed:

```
waits said 'holder, whose lease has 30s left'
give-up said '… (last refused by holder, whose lease has 29s left)'
```

Both are correct. One composer, called a third of a second apart, over a lease that is counting down. The claim
worth making is that the two agree on **phrasing**; requiring them to agree on the reading is testing the clock.

> A shared-composer assertion has to compare what the composer decides, not what its inputs happened to be. The
> failure was mine and the code was right, which is the cheaper way round and only because it failed immediately.

### Two guards objected, and both were right to

**`RebaseLoopsWaitTest`** scans for the literal `.pause()`, and the waiting call now carries its reason. Its
javadoc records the token being narrowed **twice** already, each time after a broader pattern let a non-waiting
loop through: `budget.` and `SyncRetry.` both matched a *declaration*, so a loop could satisfy them while calling
nothing. Widened to `.pause(` — which is not that class of hole, because there is no way to write it without
calling pause. Recorded rather than done quietly, since a guard whose token moves is exactly the kind of change
that should be visible.

**`FalsificationManifestTest`** caught the row `push-waits-between-attempts` anchored on the old `budget.pause()`
text. Re-established by **replaying it** — `replay-falsifications.py push-waits-between-attempts` → *red, naming
the injected defect* — rather than by editing the row to match, which is the move the manifest's own rules exist
to refuse.

### Four falsifications with nowhere to live

Injected by hand and each caught by the assertion whose message names it: reporting after the sleep, dropping the
reporter in `withBackoff`, reporting the nominal delay instead of the capped one, and unwiring `syncWhenFree` from
the report — the last failing the end-to-end test with *"a client that waited said nothing — the loop is not wired
to the report"*.

None of the four is in the manifest, because **the manifest is at 282 rows against a capacity of exactly 282**.
This is the first time the ceiling has actually blocked work rather than merely been near. The options are
unchanged — re-measure `SECONDS_PER_ROW`, make rows cheaper, or raise the ceiling with an argument — and the
choice is a decision rather than something to slip into this entry.

Reactor green: 3,433 tests, 0 failures, 57 skipped. Doc guards 126.

## The replay budget, measured — and a correction to the entry above it

The entry [Reporting the wait](#reporting-the-wait-and-two-guards-that-were-right-to-object) ends by saying the
manifest "sits at 282 rows against a capacity of exactly 282" and calls that the first time the ceiling has
blocked work. **That was true of the constant and not of the tree.** A measured full replay puts capacity at 346.

### What was measured

A full `--isolated` replay — its own worktree, its own Maven repository, the same conditions the original figure
was taken under: **282 rows in 3,464 s (57.7 minutes) = 12.28 s a row**, against a recorded 15.1 and a 71-minute
ceiling. Capacity is 346 rows, so the manifest has **64 rows of headroom**, not none.

And rows got cheaper by more than 19%, because the machine got slower in the same period. Re-running the
100-client contention benchmark against the table its own commit message recorded on 2026-09-09:

| elements | locked, then → now | optimistic, then → now |
|---|---|---|
| 200 | 0.41 → 1.31 s (3.2×) | 0.26 → 0.74 s (2.8×) |
| 1,000 | 0.88 → 1.91 s (2.2×) | 0.92 → 1.91 s (2.1×) |
| 5,000 | 2.48 → 9.57 s (3.9×) | 5.47 → 8.21 s (1.5×) |

A 1.5–3.9× slower machine still replayed each row in 12.28 s against 15.1. The like-for-like improvement is
several times the raw one, and the cause is almost certainly cache warmth rather than anything in the rows:
`--isolated` seeds its Maven repository by hard-linking the shared one, so a warmer `~/.m2` makes every row
cheaper without a line of the manifest changing.

> **A measured constant needs a co-measured reference or it cannot be compared to anything.** Nothing was recorded
> beside the 15.1, so establishing *how much* rows had changed required trawling commit messages for a benchmark
> with a printed wall clock — found by luck, four days off the date that was wanted. The constant now names the
> benchmark it was normalised against, and asks the next re-measurement to do the same.

### The row guarding the budget had been dead for five days

The replay's one failure, and it is the best argument for running a full one:

```
replay-budget-binds   GREEN   the injection no longer makes
                              FalsificationManifestTest#aFullReplayStaysWithinItsBudget fail
```

The row injects a 1-minute ceiling into the **first** `BUDGET` entry. The guard reads
`BUDGET.get(BUDGET.size() - 1)` — the **last**. So from the moment a second ceiling was appended on 2026-09-08,
the injection changed a value nothing read, and the row passed while proving nothing.

**No incremental replay could have found it.** The incremental rule skips a row whose subject has not changed, and
this row's subject had not: the list it indexes into had merely grown. It is the periodic full audit's entire
reason for existing, and what it caught was the row guarding the audit's own budget.

> A row anchored on one element of a growing list is a row that goes vacuous when the list grows, silently, with
> no diff touching it. Re-pointed at the entry in force, replayed, and now red for the right reason — and
> `BUDGET`'s javadoc says that appending an entry means updating this row, since that is the act that breaks it.

### What this corrects

The previous entry's "four falsifications with nowhere to live" stands as a description of what I did — they were
run by hand and are not in the manifest — but its reason was wrong. There was room. The four rows can be added,
and the decision it framed as urgent (re-measure, make rows cheaper, or raise the ceiling) is not needed: the
first of the three, done, gave back 64 rows.

Left for a decision rather than taken here: whether to add those four rows now. They are worth about 49 seconds of
a full replay between them.

### One process note

The interim figure I quoted while the replay ran — "36 rows in ~26 minutes, roughly 43 s/row" — was invented. The
row count was real and the elapsed time was assumed, never measured, and the division was reported as a
measurement. The true rate at that moment was near 8 s/row, so the projection was wrong by a factor of five and in
the direction that made the ceiling look binding.

> It is the exact failure this ledger has recorded twice this week in other people's numbers, committed while
> writing about how to avoid it. The guard against it is not more care; it is refusing to divide by a number
> nobody read off a clock.

## The four rows, and one of them was a claim before it was a row

The falsifications from the wait-reporting work are in the manifest, which is now **286 rows** — 58.5 minutes of
full replay at the measured 12.28 s a row, against a 71-minute ceiling with 60 rows still spare.

| row | what it breaks |
|---|---|
| `wait-reported-before-it-is-taken` | reports the wait *after* the sleep |
| `wait-reporter-survives-policy-copies` | `withBackoff` drops the listener on copy |
| `wait-reports-the-capped-delay` | reports the nominal backoff, not the capped one |
| `sync-wait-reaches-the-caller` | unwires `syncWhenFree` from the report |

All four replay red, naming their defect.

### Three were run; the fourth was described

The commit that built this and [its ledger entry](#reporting-the-wait-and-two-guards-that-were-right-to-object)
both say **four falsifications** were injected by hand. Three were: report-after-sleep, drop-the-reporter, and
unwire-`syncWhenFree`. *"Reporting the nominal delay instead of the capped one"* was written into the list because
it belonged in the list — it is the injection that assertion exists for — and it was never run.

It has been run now, as a row, and it reproduces. So the claim is true. **It was not true when it was made**, and
the distance between those two is the whole point of this file.

> Nothing about the writing distinguished the three that happened from the one that should have. A list of
> injections composed while describing the design reads exactly like a list of injections performed, and the
> reader has no way to tell — which is what a manifest is for, and why a falsification that lives only in a
> sentence is a falsification nobody has checked.

Second miscount in two entries, after the invented "43 s/row" in the one above. Both are the same slip: a number
or a list assembled from what the work *should* have contained rather than read off what it did.

### One more thing the row count feeds

Adding rows failed `theReadinessChecklistQuotesTheRealRowCount` — the production-readiness checklist quotes the
manifest's size in prose, and a guard recomputes it. Updated to 286. Worth noting as the pleasant case: a document
that quotes a number, with a test that checks the quote, failed the moment the number moved. That is what the two
paragraphs above were missing.

## The progress seam, and picking the producer that already had a denominator

Step 3 of [the progress note](client-progress-and-cancellation.md) §6. `ProgressSink` in `client.progress`: four
no-op defaults, a `NONE` null object, `UNKNOWN` for an honest indeterminate, and `guarded` applied wherever a sink
is *accepted* so a producer never wraps its own reporting and cannot forget to. The RCP binds it to an Eclipse
`IProgressMonitor` through `BackgroundWork.reporting`.

### Two places the note was wrong about its own design

**It does not live beside `UiExecutor`.** §3 B said `clientkit/host`, which reads well and does not compile: the
dependency runs clientkit → client, so a seam there could never be used by `WorkspaceSdk`, which is exactly where
step 4 needs it. In `repository-client`, in a package deep enough to stay out of the transpile closure.

**The producer is attachments, not sync.** The note's own §2 table says where a denominator exists, and reading it
back the answer is unambiguous: `uploadPending` is the one operation in this client that can know its total
*before* doing the work. `update` cannot — its total arrives with the span, which is step 4's entire problem.
Shipping the seam against a producer that would have had to invent a number would have made `UNKNOWN` decorative
on its first day.

> That is the lesson from `DiagnosticBundle.addIncidents`, which shipped with only test callers and so existed in
> the module but not the product. A seam's first producer is not a detail to fill in later; it is what decides
> whether the seam is a design or a sketch.

### The denominator costs one extra pass and is the whole point

Most referenced hashes are already on the server, or are checked-out blobs with no local bytes. So
`referencedHashes().size()` — the obvious total — produces a bar that races through the skips and then crawls,
having counted the wrong thing quickly. The pending set is settled first, and the number the user sees is the
number of uploads that will happen.

Two smaller calls, each one bug avoided: nothing pending opens **no task at all**, since an empty task is a
flicker carrying no information; and `done()` is in a `finally`, since a hash mismatch throws from inside the loop
and a task left open is a dialog that never closes over an operation that has already failed.

### Falsified, after an injection that proved nothing

Four injections, each caught by the assertion whose message names it: the guard stops swallowing (two tests error
with the sink's own exception, including the `StackOverflowError` case); the denominator becomes
`referencedHashes().size()` (`begin:3` against an expected `begin:1`); and `done()` leaves the `finally`
(`[begin:1]` with no `done` after a throw).

The first attempt at that run reported **BUILD SUCCESS with no tests executed**: Maven's incremental compiler
said *"Nothing to compile — all classes are up to date"* and surefire matched nothing, so the injected sources
were never built.

> A falsification run that does not recompile is a green tick over code nobody changed, and it looks exactly like
> a passing test. The tell was "Tests run" appearing nowhere in the output — and the habit worth keeping is that
> an injection which does not produce a *named failure* has not been observed, whatever the build says.

### One OSGi step the compiler caught

Tycho refused `ProgressSink` with *"Access restriction: the type is not API"*. That is not a missing export — the
bnd wrap exports the package — but the consuming bundle not importing it, which is Tycho building JDT access
rules from the consumer's `Import-Package`. The same one-line addition `client.health` needed. Worth writing down
because the message points at the producing jar and the fix is in the consumer's manifest.

Reactor green: 3,445 tests, 0 failures, 57 skipped. RCP tier 3/3.

## Splitting update, and a row in the note's own table that was wrong

Step 4 of [the progress note](client-progress-and-cancellation.md) §6, which asked for denominators on `update`
and `commit`. `update` has one now. **`commit`'s is withdrawn**, and the withdrawal is the more useful half.

### A known count is not a denominator

`commit` does know its pending operation count before it starts. But `doCommit` validates, canonizes, makes **one**
`server.commit` round trip and confirms — it never walks the count. A bar over it would sit at zero for the whole
network call and then jump to full, which is the "wrong in a way the reader cannot detect" that the note's own §2
warns about two paragraphs above the row asserting `commit`'s denominator is free.

> The question to ask of a total is not *do we know it* but **will anything happen between 0 and it**. Blob upload
> walks its set; an update's apply walks its span; a commit walks nothing. The table said "determinate
> immediately", which was true of the number and false of the work.

The table now says none, with the reason. Corrected rather than deleted, because a design note that quietly drops
a claim reads as if it never made one.

### The split buys two things, which is why it was worth doing here

`SynchronizationController.update()` is now `applyUpdate(fetchUpdate(), NONE)` — the same statements in the same
order with a seam between the round trip and the rewrite. It removes the residual [§6a](#moving-the-handlers-off-the-display-thread-and-the-half-that-cannot-move)
recorded (Update's wait leaves the display thread) *and* gives `update` a denominator that is real before the
first operation applies. The RCP fetches on a worker and hops the apply back with `syncExec` **inside the dialog
the fetch opened**, which is what gives the number somewhere to render.

It costs one new hazard: a workspace can move between the two calls, and operations diffed against the old base
would land on a state nothing compared them to, silently. So the base travels with the span in a `PendingUpdate`
and a mismatch is refused by name. That hazard did not exist while `update()` was one statement; it is the price
of the split and it is guarded.

### Two guards objected, and the second found a real defect

**`FalsificationManifestTest`** — the row `update-single-call-controller` anchored on `update()`'s old body. Its
claim (an update is *one* endpoint call, not `headOf` + `getChanges`) is still true and simply moved into
`fetchUpdate`. Re-anchored and **re-established by replay**, not by editing the row to match.

**`SeamContractCoverageTest`** — the two new `SyncGateway` members carried throwing defaults and no contract
covered them, so *"every binding is then conformant without implementing them"*. Covered in
`SyncGatewayContract` rather than exempted — and that immediately failed
`InMemorySyncGatewayConformanceTest` with `UnsupportedOperation: this gateway cannot separate the fetch from the
apply`.

> Which is the `RepositoryGateway` story repeating verbatim, one seam over: a default meant for a *reduced*
> implementation, inherited by a complete one, with a conformance run that passed because nothing exercised it.
> The testkit's in-memory gateway can perfectly well separate a fetch from an apply — it models a server as a list
> of spans — so it now does, including the same stale-span refusal. Had I recorded the two members in
> `NOT_EXERCISED` instead, that binding would still be claiming an incapacity it does not have.

### One design correction the guard forced

`PendingUpdate` began as a record nested inside `SynchronizationController`, which compiled and was wrong: a seam
declared by `SyncGateway` had a type belonging to one concrete implementation, so every other binding had to name
that implementation to satisfy it. The in-memory gateway owns no controller at all. Lifted to a top-level type in
the client tier, where a binding can produce one without pretending to be a controller.

Reactor green: 3,456 tests, 0 failures, 57 skipped. RCP tier 3/3.

## 2026-09-14 — Step 5: cancellation, and what "declared in code" had to become

`client-progress-and-cancellation.md` §6 step 5 asked for §4's (1)+(2) — *cancel at declared safe points only*
and *cancel means abandon the wait* — **with the safe points named in code rather than in a comment**. That last
clause did most of the design work.

### The naming is a closed enum, because a string would reopen the set

`Cancellation.stopIfRequested(SafePoint)` is the only way to consult the seam. A `String` label or a bare
boolean would let any call site announce itself a safe point, and the failure mode is concrete: the next person
who wants a responsive button writes a check halfway through `applyRaw` and the model tears. Adding a safe point
is now a diff to `SafePoint.java`, which is the file where someone will ask whether stopping there is free.

An enum on its own is decoration, so `SafePointsAreDeclaredTest` reads the production sources and asserts **both
directions**:

- nothing consults cancellation another way — a bare `.requested()` read outside the seam package fails;
- every declared constant is reached by something — a constant with no call site fails.

Neither implies the other, and the second is what stops this being a comment with an enum around it. It is the
manifest's own rule about guards, applied to a declaration: *a safe point nothing exercises has not been
observed.* The guard is entirely made of absences, so it carries a population floor for the reason `RepoPaths`
records — a filter that stops matching finds nothing, and finding nothing passes.

### Two points exist; two are argued against by name

Between attachment uploads (content-addressed and deduplicated: uploaded ones stay up, the rest stay pending)
and between retry attempts (the refused attempt landed nothing; the local work is still pending). **Not** safe:
mid-span apply, which would leave a workspace holding half a version — a state no server produced and nothing
can name — and the dispatched request, which is the ack-lost case the idempotent commit token exists to survive.
The contrast is the useful part; a set with no exclusions in it has not been chosen.

### Stopping throws, and the second reason was a defect avoided rather than a preference

It has to stop the *whole operation*: abandoning a blob upload and returning normally would let the following
commit reference bytes the server does not have, and the hash-match guard cannot see that, because the upload it
would have checked never ran.

The other reason was sitting in the code. `Budget.pause` already has a stop-early return — false, for an
interrupt — and **every caller answers it identically**: `break` into `recordRetriesExhausted` and
`SyncNotConvergedException`. Reusing it would have been one line, and would have told a user who pressed *Stop
waiting* that their sync did not converge while counting a retry exhaustion that never happened.

> **A stop reported as a failure is §4's warning arriving from the other side.** The rule was written about a
> button that does nothing; it applies just as much to one that does something and then misreports it. What
> makes this more than a tidy distinction is that the misreport lands in two places at once — the message the
> user reads and the instrument a support engineer reads — and the second one outlives the session.

The same argument reaches the frontend and is sharper there: `CommitHandler`'s catch-all **queues the commit for
the offline drain** when the connectivity monitor says offline. An abandonment caught there would have scheduled,
behind the user's back, the work they had just asked to stop. Both handlers now catch `OperationAbandoned` ahead
of their failure handling.

### What the workbench can honestly offer is less than the seam supports

Eclipse fixes cancellability when the dialog opens, so the scope of a cancellable dialog is the scope of the
abandonable work. Commit's one background round became two — abandonable upload, then uncancellable commit —
because one round would have shown a live button across both halves and honoured it for only the first. That is
§4 option (1)'s *elsewhere the control is disabled*, implemented by not opening the control. Cost: one extra
dialog on a commit with attachments.

**And one thing this run cannot say.** The retry safe point is built, unit-tested and proven end-to-end against
a really held lock — but **no RCP handler enters a retry loop at all**, so nothing in the workbench reaches it
today. It is reachable by any caller that hands down a `SyncRetry` (`retry.stoppableBy(...)`), which is the SDK
and the CLI. Recorded here rather than left for someone to discover from a green tier: the tests below prove the
mechanism and the wiring in the client tier, and prove nothing about a workbench button that does not exist yet.

### Falsified

Four new rows (286 → 290), all reproducing, plus `wait-reporter-survives-policy-copies` re-anchored and replayed
after `copyWithReporter` became `carrying` — the rename that had to carry a second field.

| Row | Injection | What went red |
|---|---|---|
| `safe-point-must-be-named` | pass the point through a local variable | the check names no `SafePoint` constant |
| `cancellation-bare-read` | `if (stopSignal.requested()) break;` | production code read the flag directly |
| `safe-point-unreached` | add a constant nothing stops at | a declared safe point no production code reaches |
| `stop-not-laundered-into-give-up` | return false instead of throwing | `SyncNotConvergedException` where the caller expected an abandonment |

Reactor green: 3,567 tests, 0 failures, 57 skipped. Doc guards 127. RCP tier 3/3.

**An infrastructure defect found in passing, and fixed.** Counting those tests turned up a surefire report for
`it.client.UpdateFetchApplySplitTest` — a class that does not exist, left behind by a `-Dtest=` run in the
previous commit when that test was written in the wrong module and then moved. It was carrying three errors, so
any count taken by reading the XML reports — which is how the numbers in these entries are taken — silently
inherited three failures from a class nothing runs. The reactor was green throughout; the *ledger* was the thing
at risk. Deleted, and worth knowing about: `target/surefire-reports` is append-only across incremental runs, so
a report is evidence about the run that wrote it and not about the tree.

## 2026-09-14 — Binding the retry safe point in the CLI, which needed a wait to exist first

Asked to bind §6e's second safe point in the CLI. The first thing that found is that **the CLI had no retry
loop to bind it to.**

`WorkspaceCli.sync` calls `sdk.sync`, which refuses the instant another client holds the lock. `syncWhenFree` —
the whole reason `SyncRetry` was promoted out of seven hand-rolled loops and into the SDK, with the benchmark
findings behind it — **had no frontend at all**, in either tier. So the previous entry's "reachable by the SDK
and the CLI" was true about the API and not about any code a user runs.

> A stop handed to a path that never waits is a button wired to nothing, and the guard built one commit ago
> would not have caught it: `SafePointsAreDeclaredTest` asks whether each declared safe point is *reached*, and
> `BETWEEN_RETRY_ATTEMPTS` is — by `SyncRetry`, inside a loop nobody enters. **A reached safe point in an
> unreached loop passes every check written so far.** That is a third shape for the reachability catalogue, and
> it is the one this design is most prone to, because the seam and the loop live in different files.

So the binding is `sync <name> <msg> --wait [--deadline <seconds>]`, and it carries both seams at once: the wait
is announced as it is taken (§6b's listener, also unbound in this tier until now) and the loop consults a stop
between attempts. Waiting is a flag rather than the default because this CLI's first caller is a script, where
thirty seconds of silence is worse than a non-zero exit it can retry.

### What a command line presses, and the route that bypassed the safe point

There is no cancel widget and no portable way to hear Ctrl-C — signal handling is not standard API, and a
shutdown hook fires when the JVM is already leaving. What a host can do portably is interrupt the command's
thread, so the interrupt flag is the press: `Cancellation.onInterrupt()`, and it is the CLI's default rather
than `NONE`, because a `--wait` nothing can stop is the hazard this design exists to avoid, shipped as a
feature.

Binding it immediately exposed a hole in §6e's own work. **An interrupt arrives at neither check around the
sleep — it arrives inside the sleep**, where `pause` restored the flag and returned false, into the `break` that
every caller answers with `recordRetriesExhausted` and `SyncNotConvergedException`. Exactly the misreport §6e
was written to prevent, reached by the one path that went round it.

The fix is one line and deliberately conditional: restore the flag, *then ask the stop signal*. With
`Cancellation.NONE` the behaviour is unchanged byte for byte, which matters because the same flag means
something else to the other callers.

> **An interrupt is not a user stop until a frontend says it is.** It means *shutting down* to `OutboxPusher`
> and *stop waiting* to a person at a terminal, and the difference is not in the flag but in whether anybody
> claimed it. Reading it unconditionally would have been the shorter change and would have made every SDK
> shutdown report a sync that did not converge — the same defect as before, in the opposite direction, which is
> the thing to watch for when a fix has an obvious "just do it everywhere" version.

`WorkspaceCli.execute` also catches `OperationAbandoned` ahead of its catch-all, the third instance of that
catch-ordering rule after `CommitHandler` and `SyncHandler`. It is now a pattern rather than a precaution, and
worth naming as one: **a frontend that reports outcomes by exception type has to rank the non-failures first,
because the catch-all is always wrong about them.**

### One smaller thing the flag broke and the tests caught

A commit message here is *the rest of the line*, so `sync a done --wait` committed with the message
`done --wait`. Fixed with a flag-aware `rest(line, from, flags…)` that also drops the value after
`--deadline`. Not interesting in itself; interesting as the reason the test asserts on what reached the
server's history rather than on what the CLI returned.

### Falsified

Four new rows (290 → 294), all reproducing, plus `stop-not-laundered-into-give-up` replayed again because the
interrupt fix edits the method it is anchored in.

| Row | Injection | What went red |
|---|---|---|
| `cli-wait-actually-waits` | route `--wait` to plain `sdk.sync` | the flag parses and refuses on the first refusal |
| `cli-announces-the-wait` | drop `reportingWaitsTo` | the CLI waited and said nothing |
| `cli-stop-is-not-an-error` | remove the `OperationAbandoned` arm | a stop printed as `error: …` |
| `interrupt-in-the-sleep-is-a-stop` | remove the check in the interrupt catch | no abandonment; the give-up path instead |

Reactor green: 3,573 tests, 0 failures, 57 skipped. Doc guards 127. RCP tier 3/3.

### The transpiled-engine and browser tiers, run after the fact

They were **not** run before the commit above, and the line here said so. Run since, at `804e46e`:
**transpiled-engine 7/7, browser-e2e 15/15** — all 22 green, so the entry's table now covers them.

Nothing in this change is inside the transpile closure — `client/workspace/` is not copied at all — so the
expectation was that the tiers had nothing to say about it, and they did not. The bundle was rebuilt first
rather than after watching the guard refuse, which is worth being exact about: **the refusal was predicted, not
observed.** The prediction is the documented over-refusal (the guard scans the whole `repository-client` source
root, deliberately, rather than the narrower closure the pom declares), and this change does edit that root.

The rebuild cost **16 s** against the ~18 s `CLAUDE.md` quotes. That is one reading against one reading on a
machine that is not a controlled variable, so it is recorded as agreeing with the order of magnitude and
nothing more — the whole point of the ratios-inside-one-run rule is that two absolutes taken days apart are not
a comparison.

## 2026-09-14 — The browser tier takes the cancellation design and refuses the type

Asked to bind the attachment safe point in the browser client. The interesting decision was made in the first
five minutes and everything else followed from it.

### `AbortSignal`, not a transliterated `Cancellation`

The browser already has a cancellation primitive that every fetch-based API in this client takes, and it
composes — `AbortSignal.any`, `AbortSignal.timeout`, `fetch` itself. Porting the Java seam next to it would hand
an app two ways to stop things, only one of which plugs into the platform.

> §5 says do not grow a second progress **vocabulary**. This is the same rule about **types**, and it points the
> other way from the instinct that a shared design should be a shared interface. The design is what crosses; the
> mechanism is the tier's own.

Everything §4 decided survives the crossing: the signal is consulted at a declared safe point and nowhere else,
stopping undoes nothing, and it throws — so `commitWithAttachments` cannot commit after a partial upload.

### What the platform does not supply, and what it would have cost to accept that

An `AbortError` says *stopped*. It does not say **what is now true**, which is the entire content of §4's rule
that a stop the user cannot trust is worse than none. So `OperationAbandonedError` carries the safe point and its
consequence — and sets `name = "AbortError"`, because browser code branches on the name (`DOMException` cannot
usefully be subclassed) and anything written against the platform keeps working. Idiomatic outside, the
safe-point vocabulary inside.

The caller's own `abort(reason)` is kept on the error rather than replacing the message. Their reason is *why
they stopped*; ours is *what that left behind*; discarding either loses a half nothing else can supply.

### One wording, and now checked rather than intended

`SafePointsAreDeclaredTest` reads the browser's `SAFE_POINTS` and requires every entry to name a Java
`SafePoint` **with the same `where` and `consequence`, character for character**. Two sentences maintained in two
languages drift silently and neither looks wrong on its own.

The asymmetry is deliberate: every browser point must exist in Java, not the reverse. The browser has no
`SyncRetry`, and demanding it declare a retry safe point it cannot reach would be asking for the exact
decoration the rest of this guard forbids — the vacuity recorded two entries ago, invited back in as a rule.

The guard's other new half — nothing outside the seam reads a signal's `aborted` — needed **one exclusion, and
it is written down**: `this.aborted` does not count, because `vellum-testkit-web`'s memory engine has a field of
that name holding an aborted *merge*. A blunt `.aborted` scan reported it, and a guard whose first finding is a
false positive teaches its reader to skim the next one. `RebaseLoopsWaitTest` paid for that lesson three times;
this is the cheap version.

### The safe point is checked twice, and the second one is not redundant

Once at the top of the upload loop, once between the last upload and the commit. Everything the point promises is
still true at the second and stops being true on the next line, which puts a request on the wire.

**The one-attachment case is why.** The loop finishes its only upload and exits normally, so a check living
only inside it sees nothing — and a caller who aborted while that blob was in flight gets their commit sent
anyway, believing it had not. Each check was falsified by hand with the other left in place, and each leaves a
different test red: removing the loop check reds three, removing the pre-dispatch check reds exactly one.

### Falsified, and one thing that cannot be

Two new manifest rows (294 → 296), both reproducing:

| Row | Injection | What went red |
|---|---|---|
| `browser-safe-point-vocabulary` | reword the browser's `where` string | the two tiers describe one safe point differently |
| `browser-consults-only-the-seam` | `if (options.signal?.aborted) break;` | production code read a signal's flag directly |

**The behaviour itself is not replayable and is recorded here instead.** `replay-falsifications.py` drives
`mvn -Dtest=…`; the tests that prove the stop actually stops are vitest, and the tool has no way to run them.
So both injections above were run by hand, with the results named in the section above, under the same rule
`CLAUDE.md` states for an injection needing a Tycho build: guard it in its own test and record it in the ledger
rather than adding a row that the replayer cannot honour. A row that cannot be replayed is worse than no row —
it would sit in a manifest advertised as *all reproducing*.

Browser suite: 439 tests, 33 files, green. Tiers: web-ci 19/19, browser-e2e 15/15. Reactor green: 3,575 tests,
0 failures, 57 skipped. Doc guards 129.

Transpiled-engine 7/7, run after the fact — and it is worth one paragraph, because of what it did **not** do.

**The freshness guard did not refuse, and this time that was observed rather than predicted.** The previous
entry recorded the opposite gap: a bundle rebuilt pre-emptively, so the refusal it assumed was never seen. Here
nothing was rebuilt and the tier ran, which says something the earlier run could not — the guard's over-refusal
tracks the `repository-core` / `repository-client` source roots specifically, not any change to the tree. This
commit edits `vellum-client-web` and one integration test and neither is in those roots.

That is a small result and it is the complement of the earlier one. The pair together is what the two entries
are worth: the guard refuses more than the pom's transpile closure, and less than the whole repository.

Engine-soak came in at 43.8 s against 43.5 s an hour earlier, and no claim is made from that. Two absolutes are
not a comparison, even an hour apart on the same container; what is being reported is that the tier's shape is
unchanged, not that the two numbers differ by 0.3 s.

## 2026-09-14 — An IDE Problems view reported a build defect, and it was right

Three errors in an Eclipse Problems view, on `vellum-engine-mergecore/target/browser-src/.../api/ProjectManagementEndpoint.java`:
`Role cannot be resolved`, twice, and an unresolvable import of `com.humanfactor.emf.repository.security`.

The tempting reading is *generated-code noise in the IDE*. It was a build defect, and the IDE was the only thing
looking at it.

### What was actually wrong

`maven-resources-plugin` copies the browser-safe closure into `target/browser-src`. **It copies; it never
deletes.** So when the closure was narrowed — `api/*.java` is a wildcard include, and
`api/ProjectManagementEndpoint.java` an explicit exclude, because it reaches `repository-security` — the file it
stopped copying stayed behind, and nothing removed it. J2CL still transpiles everything in that source root.

An orphan there is by definition **a file the closure has decided is not browser-safe**, so it fails on whatever
it was excluded for. Reproduced rather than reasoned about: planting the file back and running `package` without
`clean` fails in 4 s with *exactly the three errors above*, from the transpiler rather than from JDT.

> `clean package` — the command `CLAUDE.md` documents — passes, which is what kept this invisible. **The
> documented command was masking the defect, and the undocumented one (an ordinary incremental `package`) was
> the one that hit it.** A build whose correctness depends on always being told to clean is not reproducible;
> it is lucky.

### The fix, and what it cost

A `maven-clean-plugin` execution bound to `generate-sources`, declared above the copy so it runs first, emptying
`${browser.src}` before it is refilled. `excludeDefaultDirectories` is load-bearing: without it the execution
deletes the whole build directory including the J2CL cache, turning every incremental build cold.

Measured, four readings either side on the same container minutes apart: pre-fix incremental 5.06 s and 8.62 s,
post-fix 5.15 / 5.31 / 5.03 s, post-fix clean 11.9 s. **No detectable cost** — the plugin keys its cache on
content, so recopying identical bytes still hits. The ranges overlap and the claim is no more than that; two
absolutes are not a comparison, which is why there are four.

Falsified by hand, in both directions: orphan + old pom → build fails with the user's three errors; orphan + new
pom → orphan deleted, build green, `api/` back to its 10 files. Not a manifest row, for the same reason as the
browser tier's: the replayer drives `mvn -Dtest=…` and this injection is a J2CL build, which `CLAUDE.md` says to
guard in its own test and record here rather than add as a row the tool cannot honour.

### The other two problems were not defects, and the count said so

`Unknown packaging: eclipse-plugin` on two projects. Everything Tycho lives inside the `tycho` profile — the
`tycho-maven-plugin` build extension **and the `<modules>` list** — so a workspace without that profile active
does not know those modules exist or what their packaging means. IDE configuration, not a repo defect.

The diagnostic worth keeping is the arithmetic: there are **13** Tycho-packaged modules and the report named
**two**. A missing profile or connector would flag all 13, so the difference is which projects that workspace
imported as Maven projects — the poms are uniform. A count that does not match the population is a fact about
the observer.

Nothing in the tree said any of this, so `repository-rcp/README.md` now has an *Importing into the Eclipse IDE*
section naming both requirements, listing the 13 modules so the count can be checked, and explaining that errors
inside `target/browser-src` are worth reading rather than dismissing.

### A fourth error arrived mid-investigation, and it was the profile again — but fixable here

> `'build.plugins.plugin.version' for org.eclipse.tycho:tycho-surefire-plugin must be a valid version but is
> '${tycho.version}'`

`tycho.version` was defined **inside the `tycho` profile**, and the child bundles write
`<version>${tycho.version}</version>` on their Tycho plugins. With the profile inactive the property does not
resolve, so every tool that models these POMs without activating profiles reports the bundles as broken. True of
the model, false of the build, and it reaches an IDE with no hint that a profile is the cause.

Unlike the packaging errors this one **is** a repo defect, because the property did not need gating. What gates
this tree is the `<modules>` list and the `tycho-maven-plugin` build extension; a version constant gates nothing
and costs nothing when nothing reads it. Moved to the aggregator's top-level `<properties>`, which makes the
model valid with the profile off and changes no build — it is still only ever *used* by modules that exist only
inside the profile.

Then the obvious follow-up question, asked because one instance of a class is rarely one instance: **are there
other profile-gated properties that child poms reference?** Scanned; there are not. The only property references
in the thirteen bundle poms are `${tycho.version}`, `${project.basedir}` and `${project.version}`, and the last
two are built in. The class is closed, which is worth knowing rather than assuming.

Reactor green: 3,575 tests, 0 failures, 57 skipped. Doc guards 129. transpiled-engine 7/7 after the
`vellum-engine-mergecore` pom change; rcp-resolve 3/3 after the `repository-rcp` one, which is the check that
matters for the property move — the Tycho build still resolves it.

## 2026-09-14 — The SDK jars became bundles, and the instructions moved to the code that owns the packages

Asked for OSGi manifests on the SDK jars, so an Eclipse RCP application in another repository can consume Vellum
without re-deriving what Vellum publishes.

### What was wrong with the previous arrangement, which worked

The jars were plain — three-line manifests, no `Bundle-SymbolicName` — and `com.vellum.workbench.target.target`
made them resolvable with `missingManifest="generate"` plus a block of bnd instructions naming the exports. That
resolves, and it is what the Eclipse documentation suggests. It also puts the rule about which packages this
project publishes **in the file of whoever is consuming it**.

> One consumer, one copy, and the copy is invisible from here. Move a package and every consumer's target file
> is quietly wrong — the same shape as two tiers maintaining one sentence, which this repository was bitten by
> and now guards against. The instructions belong to the module that owns the packages.

So `bnd-maven-plugin` now generates each manifest, wired in the reactor parent's `pluginManagement` and opted
into by the six SDK modules. The target file was restructured into two locations: ours, with
**`missingManifest="error"`**, and the third-party jars that are still wrapped because they are not ours to
change. `error` rather than `generate` is the point — it is the difference between *these are bundles* and *we
can make bundles of these*, and the claim and its check are then the same line.

### Three things went wrong, and only one of them would have failed a build

**`Export-Package` absorbs; `-exportcontents` marks.** Moving the target file's instruction verbatim was wrong in
exactly one word. In a target file bnd processes one finished jar, so a wildcard export can only match what is
already in it; here bnd processes a module against its dependencies on the buildpath, and `Export-Package:
com.humanfactor.emf.repository.*` **pulled repository-core's packages into repository-clientkit**. bnd said so —
thirty `Split package` warnings — and nothing failed. The jars would have shipped fat, with real split packages,
and the build would have stayed green. Found by reading warnings, which is worth recording as the way it was
found.

**A block landed in `<pluginManagement>`.** A scripted edit inserted the plugin into `repository-server`'s
managed section rather than its real one, so bnd never ran there. The symptom was three modules away and looked
like a jar-plugin problem. `SdkJarsAreBundlesTest` now asks the question that would have answered it in one
line: is this declaration somewhere it will actually run?

**`target/classes` was polluted and `install` kept it.** After the `Export-Package` run, repository-clientkit's
`target/classes` held repository-core's packages, and the next non-clean build exported them again — so the fix
looked like it had not worked. This is *the same defect fixed in `vellum-engine-mergecore` eight hours ago*, in
a different output directory: **a generated tree nobody owns retains what its generator stopped producing.**
Twice in one day is a pattern, not a coincidence, and the general lesson is cheap to state — if a build step
fills a directory, it should empty it first.

### The server tier's imports are genuinely different, and now say so where it can be read

The shared instructions left `jakarta.servlet` mandatory on `repository-server`, and Tycho refused the whole UI
test bundle: *"Missing requirement: jakarta.servlet [6.0.0,7.0.0)"*. The old target file had made everything
outside `com.humanfactor.emf` optional there, for a reason worth keeping: the UI test boots an in-process
repository and touches only `RepositoryService`, `InMemoryPersistence` and the JDK-HttpServer transport, so
Jetty, servlet, H2, Postgres and LDAP are on the classpath and never loaded. That override is now in
`repository-server/pom.xml`, next to the jar it describes, with the reason attached.

### An infrastructure defect in the replay tool, found in passing and fixed

The isolated replay seeds its private Maven repository by hard-linking `~/.m2` **once**, and runs offline
thereafter. Introducing a third-party plugin the tree had never needed therefore broke every subsequent
isolated replay with *"Cannot access central … in offline mode"*, naming an artifact unrelated to the injection.

> A verdict of *not reproduced* that really means *the cache predates your change* is the worst kind this tool
> can give, because it looks like a finding.

It now tops up on every run. Two attempts were needed: `copytree(dirs_exist_ok=True)` alone fails on every
artifact it already has right, because the destination is a hard link to the source and `os.link` then raises
`FileExistsError` while the `copy2` fallback raises *"are the same file"*. The link function skips an existing
destination instead. Tool self-test green (0 cases wrong) before and after.

### Verified

`rcp-resolve` 3/3 — the workbench, its feature, both products and the SWTBot UI tiers resolve against the real
manifests, which is the check that the manifests are *right* rather than merely present. Exports were also
compared against jar contents directly: every bundle exports exactly the packages it contains, the one apparent
exception being `…clientkit.samples.models`, a resource-only package of `.ecore` files that bnd is correct to
export and a class-file scan is wrong to miss.

Two new rows (296 → 298), both reproducing:

| Row | Injection | What went red |
|---|---|---|
| `sdk-jar-ships-bnd-manifest` | drop the `default-jar` `manifestFile` wiring | bnd's manifest generated and then overwritten by maven-archiver — the silent one |
| `sdk-bundle-lists-agree` | rename one artifact in the target file | the two lists of SDK bundles disagree |

Reactor green: 3,577 tests, 0 failures, 57 skipped. Doc guards 131.

## 2026-09-14 — An SDK p2 repository, so the library can be installed without the application

`com.vellum.emf.ui` — the reusable `VellumUndoAction`, written so that "any EMF editor can adopt Vellum" —
was an `eclipse-plugin` published to no p2 repository, and therefore reachable from outside this repository by
nothing at all. Its own description says what it is for; the packaging said otherwise.

### Two modules, and the distinction between them is the design

`com.vellum.sdk.feature` is the **library**: the four client bundles, `com.vellum.emf.ui` and `slf4j.api`.
`com.vellum.sdk.repository` publishes it as a p2 site plus a zip.

The obvious shortcut was to point adopters at `com.vellum.workbench.feature`, which already carries the same SDK
bundles. It would work, and it would mean **a third party installing an application to obtain a library** —
inheriting the workbench's perspectives, views, sample editors and both its products, along with every decision
the workbench made about how a Vellum client should look. The two features now overlap on purpose and say so in
each other's comments.

Three things are deliberately absent, each named in the feature and enforced in the test rather than described
in prose: `repository-server` (an adopter's client never links the server — ADR 0001; the workbench runs one as
a *child process* from a plain-Maven dist), `repository-clientkit-samples` (Gutenberg evaluation content), and
the workbench bundles.

### `includeAllDependencies` is false, and that is the whole sizing decision

The two product repositories set it true, because a product must be self-contained. An SDK repository is added
to a target platform that **already has** the Eclipse platform, so mirroring `org.eclipse.*` and its closure
would turn a few hundred KB into a few hundred MB of a second, staler copy of what the adopter already resolves
from `download.eclipse.org`.

> The consequence is the adopter's and is written down rather than discovered: **this repository is not a target
> platform.** It is one location among theirs, beside the Eclipse release they already depend on.

### Verified by looking inside it, not by the build succeeding

A p2 repository that builds and contains nothing is a green build. So the produced `content.jar` was unpacked
and its installable units read: `com.vellum.sdk.feature.feature.group`, the four `com.humanfactor.emf.*`
bundles, `com.vellum.emf.ui`, `slf4j.api`, the category, and the feature jar — ten IUs, and `plugins/` holds
exactly six bundle jars. That is the check that it publishes what it claims; `rcp-resolve` 3/3 is the check that
it builds.

### The guard, and the direction it has to point

`SdkP2RepositoryTest` compares the feature's plugin list against the set of modules that build OSGi bundles, in
both directions — a bundle missing from the feature must be named as an exception with its reason, and a plugin
id in the feature must be something that exists.

> The failure it exists for is silent in the worst way: **add an SDK module and everything stays green.** The
> ordinary build passes, the Tycho tier passes, the p2 repository builds and publishes — and simply does not
> contain it. The adopter finds out.

The exclusions live in the test as a map from bundle id to reason, not as a comment on the feature, so adding a
third means answering the question rather than editing prose.

### Documentation that had gone stale under this change, corrected in passing

`com.vellum.workbench.feature` still described the SDK bundles as "the target platform's bnd-wrapped bundles" —
true this morning, false since the manifests moved into the modules. `repository-rcp/README.md` said 16 modules
in one place, seventeen in another and 17/17 in its verification table; the Tycho tree is 19 modules plus the
aggregator now. Its test row said 76 across 39 classes against a 2026-08-28 run; **the counts were re-read from
the surefire reports of the run just made rather than adjusted by arithmetic** — 93 across 48, 0 failures — and
the date moved with them. A verification table whose date and numbers come from different runs is worse than no
table.

One new row (298 → 299), reproducing. Reactor green: 3,579 tests, 0 failures, 57 skipped. Doc guards 133.
rcp-resolve 3/3, including the SWTBot tiers.

**Not done, and worth naming rather than leaving to be noticed:** the repository publishes no *source* bundles,
so an adopter gets no source attachment in the IDE. That needs source jars from the Maven modules and a source
feature — a separate piece of work, not a line of configuration.

## 2026-09-14 — Source bundles, and the flag that was already on and finding nothing

The SDK p2 repository published binary bundles only, so an adopter stepping into a Vellum class got a
decompiler. Named as not-done in the previous entry rather than left to be discovered; done now.

### Two halves, and the first one was already half-wired

`com.vellum.workbench.target.target`'s Maven locations have carried `includeSource="true"` all along, and Tycho
turns a `-sources.jar` sitting beside a jar into an `Eclipse-SourceBundle`. **No SDK module produced one.** So
the flag was honoured on every build, found nothing, and said nothing.

> That is the quiet shape of a missing feature: not an error, not a warning, not a disabled switch — a switch
> that is on, wired to a thing that is absent, reporting success. The same shape as a declared safe point no
> loop reaches, two commits ago.

`maven-source-plugin` on the six SDK modules fixes that half. The second half is Tycho's: an `eclipse-plugin`
has no such path, so `com.vellum.emf.ui` needed `tycho-source-plugin:plugin-source`, and the feature needed
`feature-source` to generate `com.vellum.sdk.feature.source` — listing the `.source` bundle of every plugin it
carries.

### Verified by reading the bundles, not by counting files

A source bundle that is empty is still a file, and a source feature that requires bundles which do not exist
still builds. So the published jars were opened:

| Source bundle | `.java` files | Header |
|---|---|---|
| `…repository-core.source` | 242 | `Eclipse-SourceBundle: com.humanfactor.emf.repository-core;version="0.1.0.SNAPSHOT"` |
| `…repository-clientkit.source` | 161 | correct |
| `…repository-client.source` | 93 | correct |
| `…repository-clientkit-emf.source` | 42 | correct |
| `com.vellum.emf.ui.source` | 1 | correct — a one-class bundle, and the count agreeing with that is the point |
| `slf4j.api.source` | 47 | correct, and third-party: it brings its own |

`plugins/` holds twelve jars now, six binary and six source, and `features/` holds both features.

### The source feature is its own category, which is a product decision

An adopter debugging wants sources; a build server provisioning a target platform does not want to double
every download. Two categories — *Vellum SDK* and *Vellum SDK (sources)* — make that an explicit choice rather
than a doubling nobody asked for.

### Guards

Two more, both in the shape this pair of modules keeps needing — **a wiring that is inert rather than broken
when half-done**:

| Row | Injection | What went red |
|---|---|---|
| `sdk-jar-publishes-sources` | swap `maven-source-plugin` for another plugin | a bundle with no source jar, so `includeSource` finds nothing |
| `sdk-tycho-bundle-publishes-sources` | same for `tycho-source-plugin` | the generated source feature requires a bundle that is never built |

The second one is worth the seconds for where its failure lands: a source feature listing a `.source` that does
not exist is a dangling requirement, and it fails **in the adopter's install dialog**, not here.

Two new rows (299 → 301), reproducing. Reactor green: 3,581 tests, 0 failures, 57 skipped. Doc guards 135.
rcp-resolve 3/3.

## 2026-09-14 — A release workflow, and the one thing about it that could be tested here

Asked for a release workflow. The honest constraint shaped the whole design: **a GitHub Actions workflow cannot
be run anywhere but GitHub**, so logic written in YAML is logic nobody executes until the one commit where
being wrong is least recoverable — a published version number cannot be withdrawn.

So the YAML is wiring, and everything a release *decides* is in `tools/release-gate.py`, which runs here, runs
on every pull request through `supply-chain`, and has a `--self-test`.

### What the gate asks, and why nothing was asking it

This project states its version in **six kinds of place, in four syntaxes**: `0.1.0-SNAPSHOT` in the Maven poms
*and in the target platform's hand-written copy of this project's own coordinates*; `0.1.0.qualifier` in OSGi
manifests, `feature.xml` and `.product`; `0.1.0` in the npm packages. Nothing reconciles them. The Tycho build
reads the manifests, the Maven build reads the poms, the target file reads its own copy, and each is correct in
isolation while disagreeing with the others.

> Drift there is harmless right up to the moment it is expensive: a p2 repository saying one number and Maven
> artifacts saying another, published together, resolved by an adopter against a jar they did not compile
> against.

Two exclusions, named in the script with reasons rather than filtered by a pattern: the three
`org.eclipse.emf.examples.library*` bundles keep their upstream `1.0.0` (renumbering somebody else's sample to
our version would be claiming authorship of it), and the npm packages are on their own cadence to their own
registry.

### A tag is a claim about a commit, not an instruction to mutate one

The gate refuses unless every surface **already says** what the tag says. The alternative — a workflow that runs
`versions:set` and commits — publishes something that never existed in the history anyone reviewed. This way a
release is reproducible from its tag: check it out, build it, get those artifacts. The release also pins
`project.build.outputTimestamp` to the tagged commit's own date, which is the bump the parent pom's comment has
always asked for, taken from the commit rather than from a person.

### The self-test earned its keep on its first run

The feature/product rule matched the first `version="…"` in the file — which is the **XML declaration's
`version="1.0"`**. So the gate's first output was four confident false positives, every feature and product in
the tree accused of claiming version 1.0. The self-test said `NOT DETECTED` for that rule in the same breath,
because a rule matching the XML declaration cannot notice a corrupted root element.

> A gate whose first output is four false positives is a gate its reader learns to skip. Both halves ran before
> the rule had ever been believed, which is the only reason that cost a minute instead of a release.

### Where it runs, and the decision not to list `release` as a tier

The gate runs in `supply-chain`, not only in `release`. **A release-only gate first speaks on the day its
findings are least actionable** — when the options are ship-it-wrong or abandon the release — and it would have
accumulated every drift since the last one.

`release.yml` is deliberately absent from `ci-tiers.mjs`'s `WORKFLOWS`, and the reason is written into that
file rather than left as an omission. It does run `mvn verify`, which the parser would resolve as a check, but
it is the *same* check supply-chain runs — a release re-runs the reactor on its own commit precisely so that
publishing does not trust another invocation's history. Listing it would add a duplicate to every local
`--all`. The file exists to end lists that quietly cover what somebody thought of, so an omission with a reason
is recorded as a different object from an omission.

CI is 50 checks now (was 48); `CLAUDE.md` says so, and says `release.yml` is a seventh file that is not a gate.

### What this run cannot say

**The workflow itself has never executed.** Its YAML parses, its gate step runs here, and the Maven and Tycho
commands in it are the ones this session has run repeatedly — but `actions/setup-java`'s `server-id` wiring,
the `GITHUB_TOKEN` deploy to GitHub Packages, and `gh release create` have been verified by reading, not by
running. The first real invocation should be the `workflow_dispatch` rehearsal, which builds everything and
publishes nothing, and that path exists for exactly this reason.

Reactor green: 3,581 tests, 0 failures, 57 skipped. Doc guards 135. supply-chain 4/4 (1 skipped after probing),
including both new gate steps.

## 2026-09-14 — 0.1.0, and the two surfaces a version bump reaches that nothing was watching

Bumping `0.1.0-SNAPSHOT` to `0.1.0`. The gate written the same day caught most of it, missed a class, and the
miss is the interesting part.

### What the gate did not know about, and would have broken

Five scripts and one test hard-code `vellum-engine-mergecore/target/vellum-engine-mergecore-0.1.0-SNAPSHOT/` —
the directory **Maven names after the version**. The parity harnesses, the freshness guard, the browser e2e
harness and the starter template's scaffold all point at it.

> A correct version bump, with every *stated* version in perfect agreement, would have broken twenty-two CI
> checks. The gate compared the numbers people write down and knew nothing about the paths a build derives from
> them.

A sixth rule now anchors on real artifact ids (`<artifactId>-<version>` in `.mjs`/`.js`/`.ts`/`.java`/`.json`),
so it matches a path Maven derives and not a version in prose. A seventh covers the target-platform `<artifact>`
reference in `repository-rcp/pom.xml`, which rule 1 could not see because it is not in a `<parent>` block. Both
have self-test cases; both detect their injections.

The deriving fix — computing that path from the pom instead of writing it six times — is better and is **not
done**: it changes four harnesses and a scaffold mid-release, which is not the moment. Recorded as owed.

### `versions:set` rewrote a constant nobody asked it to touch

`versions-maven-plugin:set` silently replaced `project.build.outputTimestamp` — the pinned reproducible-build
constant, `2026-08-27T00:00:00Z` — with the **wall-clock instant the plugin ran**, `2026-09-14T15:47:24Z`. Two
guards caught it at once: `ContainerBuildTest` (jar entries no longer matching) and `FalsificationManifestTest`
(a row anchored on the old line).

It is pinned to a chosen date now, `2026-09-14T00:00:00Z`, which is the bump the parent's comment has always
asked for on a release — a decision rather than the moment a tool happened to run. The row was re-anchored.

### A third stale-output instance, in the place the default `clean` cannot reach

`vellum-engine-proto/target/` still held a `-0.1.0-SNAPSHOT.jar` after `mvn clean install`, because that module
is **profile-gated**: the default reactor never visits it, so its `clean` never runs. `ContainerBuildTest`
failed on a jar carrying the old stamp — correctly; the jar is there and it is wrong.

> Third time today, in a third directory. `browser-src` because a copy step never deleted; `target/classes`
> because bnd wrote into it; and now a profile-gated module that `clean` does not reach. The general rule has
> earned being stated: **a directory a build writes is a directory that build must own, and "own" includes
> emptying.**

Not fixed here — binding `clean` for profile-gated modules into the default lifecycle changes what the ordinary
build does, which is a decision to raise rather than take during a release.

### A test that pinned a total, and grew wrong when the tree grew right

`ci-tiers.test.ts` asserted `supply-chain` had exactly two unconditional checks. Adding the release gate made it
four, and the test failed for a change it should have welcomed. It now names the checks it cares about — the
reactor, the replay self-test, the release gate — instead of counting them. **A total is a roster with one
number in it**, in the one file whose whole argument is against rosters.

### Verified at 0.1.0

Reactor 3,581 tests, 0 failures, 57 skipped. Doc guards 135. transpiled-engine 7/7, browser-e2e 15/15, web-ci
19/19, starter-template 1/1, rcp-resolve 3/3 — every tier that consumes a version-bearing path, re-run after the
rename. `tools/release-gate.py --tag v0.1.0` passes.

**The tag is created and not pushed.** Pushing it triggers `release.yml`, which publishes to GitHub Packages and
creates a GitHub Release — irreversible, from a workflow that has never executed, on a branch that is not
merged. Those three facts are for the owner to weigh, not for this session to decide.

## 2026-09-14 — The rehearsal, and what it caught on its first run

Ran `release.yml`'s `workflow_dispatch` rehearsal for `v0.1.0`. All three jobs green, both publishing steps
skipped, `SOURCE_TIMESTAMP` resolved to the tagged commit's own date (`2026-09-14T16:25:09Z`), and the Tycho
build ran on a GitHub runner in 2 m 54 s — which incidentally settles that `download.eclipse.org` and JDK 21
are there, a thing this repository had only ever asserted about its own container.

### And then the asset list, which is the whole reason a rehearsal exists

```
com.vellum.sdk.repository-0.1.0.zip                            2.0 MB
com.vellum.workbench.app.product-win32.win32.x86_64.zip       60.4 MB
com.vellum.workbench.minimal.product-win32.win32.x86_64.zip   60.4 MB
```

Three assets. **Tycho archives linux and macOS as `.tar.gz` and only win32 as `.zip`**, and the collect step
globbed `*.zip`. A real release would have published a Windows-only product set under a name that says nothing
about Windows.

> And the second half is worse than the first. Those two `cp` lines ended in `|| true`, so finding **no**
> products at all would also have passed. An `|| true` on a copy is an absence made unreportable — the same
> shape as a probe that assumes, a scan whose filter stops matching, and a flag honoured against a thing that
> is not there. Fourth instance today of *a check that cannot fail is not a check*, and the first one I wrote
> myself while writing about the others.

Fixed by collecting both extensions and **asserting what was collected**: every expected platform token must
name an asset, or the step fails with the list of what is missing. A platform token rather than a total, so a
fourth platform costs one line here and not a new arithmetic. Verified locally against the real build output —
seven assets, every platform present — before re-running the rehearsal.

### What the rehearsal has now established, and what it still has not

Established, by running: the gate on a clean checkout; the full reactor on a cold runner; `actions/setup-java`;
the timestamp pin; the Tycho build and its network and JDK requirements; the asset collection.

**Still unexercised, because a dry run skips them by design:** `mvn deploy` to GitHub Packages through the
`server-id` credentials wiring, and `gh release create`. Those two steps remain verified by reading. A rehearsal
cannot prove a publish without publishing; what it can do is make everything around the publish known, so that
the first real run has two unknowns rather than nine.

## 2026-09-14 — The tag cannot be pushed from here, and the reason is not the one the error gave

`v0.1.0` exists locally as an annotated tag on `8c4874a`, `tools/release-gate.py --tag v0.1.0` passes against
it, and the rehearsal is green on that exact commit. `git push origin v0.1.0` fails. Five attempts — the
initial one and four backoff retries at 2/4/8/16 s, per the session's documented retry policy — each produced:

```
send-pack: unexpected disconnect while reading sideband packet
fatal: the remote end hung up unexpectedly
```

Which is the error shape the proxy README attributes to a lost tunnel, and would have been reported as one.
It is not. Forcing `http.version=HTTP/1.1` — the HTTP/2 framing was swallowing the response — produced the
actual answer:

```
=> POST /sdybiec/EMFStore-NG/git-receive-pack HTTP/1.1
<= HTTP/1.1 403 Forbidden
<= Content-Type: application/x-git-receive-pack-result
```

`application/x-git-receive-pack-result` is GitHub's own git backend replying. The CONNECT tunnel completed
(`200 Connection Established`), the certificate chain verified, and the proxy's status endpoint reports
`recentRelayFailures: []`. So the refusal is GitHub's, about this request, and the transport is a bystander.

**A transport error and an authorization error are not distinguishable at this layer by default.** Git turns a
403-with-a-body into a mid-stream disconnect, because it has already begun streaming the pack when the status
arrives. Four of the five retries were spent on a diagnosis the first one had already made impossible to check.
The one-line move that separated them — force HTTP/1.1 and read the headers — is worth reaching for before the
backoff, not after it.

### What is actually refused

Writes to `refs/tags/*` from this session's credential. Three things fix the boundary:

- `git push --dry-run origin v0.1.0` **succeeds**: `* [new tag] v0.1.0`. The ref name and the negotiation are
  acceptable; only the update is refused.
- Twelve commits reached `claude/emf-repository-spec-g0h856` today over the same transport with the same
  credential. Branch writes are permitted.
- The GitHub tool surface available here has `create_branch`, and on tags only `get_tag` and `list_tags`. The
  API route is closed by the same scope that closes the git route, which is what a deliberate boundary looks
  like rather than an oversight.

The pack itself is one object a few hundred bytes long — `8c4874a` is already the remote's HEAD — so size,
buffering and `postBuffer` are all irrelevant here, and were checked only because the disconnect suggested them.

### What this entry cannot say

It cannot say the release pipeline works. `release.yml` fires on a tag push that has not happened; the two
steps the rehearsal skips by design (`mvn deploy` to GitHub Packages, `gh release create`) remain verified by
reading, and now so does the trigger that would reach them. The tag has to be pushed by a principal that can
write `refs/tags/*` — a person with push rights, from a checkout of this branch — and the first real run is
still the first run.

## 2026-09-14 — The tag pushed, and the first real run found the self-test lying about itself

`v0.1.0` is on origin at `8c4874a`. Two workflows fire on a tag (`release` and `supply-chain`; the other push-
triggered ones carry `branches:` filters that exclude tags). `release` is doing what the rehearsal said it
would. `supply-chain` failed two jobs, **neither caused by the tag** — both reproduce on any commit.

### The release gate's self-test reported six working rules as broken

```
  a module's parent version                NOT DETECTED
  an OSGi bundle version                   NOT DETECTED
  ... all six ...
6 rule(s) did not detect their own injection, so this gate is not checking them
```

The message is false in the most expensive direction. The six rules are fine — `release-gate.py` with no
arguments passed in the same job, genuinely. What broke is the **self-test**: its injections were literals
spelling the pre-release syntax (`0.1.0-SNAPSHOT`, `0.1.0.qualifier`), and `release: 0.1.0` rewrote every
surface to plain `0.1.0`. `str.replace` of a needle that occurs nowhere is a no-op that raises nothing, so each
"corrupted" file was the original file, the gate correctly found agreement, and the self-test read that
agreement as six dead rules.

So: *a check whose literal stopped matching* — the exact failure this self-test was written to catch in the
rules below it — occurring in the self-test itself, and reporting its diagnosis exactly backwards. A reader
following that output would have gone to rewrite six rules that work.

The version bump caused it, and the bump is the one event guaranteed to precede every release. The self-test
would have been dead at the moment it mattered, on every release, for as long as it existed.

### Fixed in two parts, because one of them is the part that generalises

1. The injections derive their number from `project_version()` and their spelling from `osgi_form()`, and
   anchor on the surrounding markup instead of on indentation — two of the old cases matched an exact tab run
   in a `.target` file, which a reformat would have broken the same way.
2. **An injection that finds no site is now reported as a missing site**, separately from a rule that failed to
   detect one. They need opposite fixes. The old code could not tell them apart because `str.replace` does not
   distinguish "changed nothing" from "was not asked to change anything", and neither did the report.

Falsified both directions: all six report `ok` against the real tree, and forcing `project_version()` to return
`0.1.0-SNAPSHOT` reproduces today's failure exactly — six `NO INJECTION SITE` lines under a message naming the
self-test as the stale thing.

### The other failure is not ours and is not fixed here

`sbom-scan-sign` dies in *Set up job*, two seconds in:

```
Unable to resolve action `aquasecurity/trivy-action@0.24.0`, unable to find version `0.24.0`
```

The pin has been in `supply-chain.yml` since `b880ce6` (2026-08-30) and stopped resolving upstream, not here.
Deliberately **not** repaired by guessing a replacement tag: re-pinning a vulnerability scanner to a version
nobody checked exists is the same move as the stale literal above, and this repository has now produced that
shape five times in one day. It needs one external fact — which versions of that action exist — and then a pin.

### What this entry cannot say

That the release published. At the time of writing `publish` is inside `mvn deploy` to GitHub Packages, and
`gh release create` has not run. Those are still the two steps verified only by reading.

## 2026-09-14 — The trivy pin never resolved, and the reason it survived is the larger finding

`sbom-scan-sign` dies in *Set up job*: `unable to find version 0.24.0` for `aquasecurity/trivy-action@0.24.0`.
Every release of that action is tagged with a `v` — `v0.24.0`, `v0.36.0`; a bare `0.24.0` has never existed
(`git ls-remote --tags`, not inferred). GitHub resolves action refs before running any step, so the job died
before checkout, before the build, before the SBOM. **Nothing downstream of that pin has ever executed** — not
the container build, not the smoke test, not cosign.

Pinned `v0.36.0` rather than the `v0.24.0` the missing `v` was reaching for. There is no behaviour to preserve
by choosing the old one, because the step has never run, and a two-year-old scanner is a worse default than a
current one. All five inputs the step passes exist at v0.36.0 and `scan-ref` still defaults to `.` — read out
of that tag's `action.yaml`, not assumed. `SupplyChainConfigTest` still passes.

### Why it survived from 2026-08-30 to the first release

```
on:
  push:
    branches: [main]
```

This repository has one branch. It is the default branch. It is not named `main`.

That is true of **all six gate workflows** — `browser-e2e`, `starter-template`, `supply-chain`,
`transpiled-engine`, `web-ci`, `windows-build`. Checked, not assumed:

```
supply-chain.yml   total_count: 1   run_number: 1     ← today, on the tag, and never before
```

`supply-chain` has run **once in its life**, and only because it also carries `tags: ["v*"]`, which is the one
trigger a tag push matches. The other five carry no `tags:`, so they have never run on this repository at all.
Their `pull_request` trigger is equally inert: there are no pull requests, because the default branch is where
the work lands.

So an unresolvable pin sat inside a workflow that never fires. The outer absence hid the inner one, and from
inside the YAML both look correct — which is why reading them found nothing for two weeks.

### What this does to a claim in CLAUDE.md

> CI is 50 checks across 6 gate workflows

True of the YAML, and the runner derives it correctly from the YAML. It is not a statement about GitHub, where
those six have collectively fired once. The local runner is what has actually been executing these checks;
`git push` has been contributing nothing. A roster derived from a declaration is a roster of what is declared —
*a check that cannot fail is not a check*, now at the level of the trigger rather than the assertion, where it
is invisible to every tool in the repository because they all read the same declaration.

### Not fixed here, deliberately

- **The `branches: [main]` filters.** Correcting six of them turns on roughly fifty checks that have never run
  in this environment, plus a GHCR image push and keyless cosign signing — outward-facing side effects. That is
  a decision to raise, not a fix to apply, and it wants its own run with somewhere to put the fallout.
- **`SupplyChainConfigTest`.** It asserts `wf.contains("trivy")`, which a pin that resolves to nothing satisfies
  perfectly. Teaching it to require a well-formed, resolvable `@v<semver>` ref would have caught this on the day
  it landed — but that changes what the check asserts, so it is raised rather than applied.

## 2026-09-14 — Turning the six gate workflows on, and the glob that would have repeated the bug

`branches: [main]` replaced with `branches: ['**']` in all six: `browser-e2e`, `starter-template`,
`supply-chain`, `transpiled-engine`, `web-ci`, `windows-build`.

### `'**'`, not `'*'`, and not the branch's name

A GitHub branch-filter glob does not match `/`. This repository's default branch is
`claude/emf-repository-spec-g0h856`, which has one. Checked rather than assumed:

```
  main         -> False
  *            -> False        ← the obvious fix, and it matches nothing
  **           -> True
```

So the natural repair — swap the literal for a wildcard — reproduces the original defect exactly, silently,
with a filter that reads as if it matches everything. That is the third time today a plausible-looking change
would have produced an absence nobody could see.

A literal branch list was the defect, so the fix is not a better literal. `'**'` cannot stop matching when a
branch is renamed, which is the whole property being bought.

### Why `'**'` rather than deleting the line

GitHub's rule: if a `push` trigger names `branches` but not `tags`, tag pushes do not match, and vice versa.
`supply-chain` carries `tags: ["v*"]`, so deleting its `branches:` would have left it firing on tags **only** —
the precise opposite of the fix, and indistinguishable from success in a diff. Deleting it in the other five
would have added a duplicate run on every release tag. Explicit in both directions instead.

Verified by parsing each workflow and matching the real branch name through GitHub's glob semantics, not by
reading the YAML: all six now fire on the default branch, `supply-chain` keeps its tag trigger, the other five
gain no tag runs, and `release.yml` is untouched and still tag-only.

### The blast radius, checked before flipping

`sbom-scan-sign` is the only job with outward-facing steps. All three — `Install cosign`, `Push image`,
`Sign image + attach SBOM attestation` — carry `if: startsWith(github.ref, 'refs/tags/')`. A branch push
therefore adds build+test, SBOM, the Trivy scan, `docker build` and the `/healthz` smoke test, and **no GHCR
push and no signing**. Read out of the workflow, not assumed from the section heading above them.

Unchanged locally: `run-ci-tiers.mjs --list` still derives 50 checks across 6 workflows, 1 skipped by probe.
`ci-tiers.test.ts` 12/12; `SupplyChainConfigTest`, `ContainerBuildTest`, `BrowserTierCountsTest`,
`EnvGatedSuitesAreWiredTest` all pass.

### What this entry cannot say

Whether they pass on GitHub. Fifty checks that have only ever run in this container are about to run on a cold
Actions runner for the first time, and the local runner's environment is not that one — CLAUDE.md's rule that a
skip is earned by a probe was written about *this* machine. Expect red, and expect some of it to be
environmental rather than a defect in the tree. The number to watch is not how many fail but how many fail for
reasons the local runner cannot see, because that difference is the actual value of turning these on.

### Still raised rather than applied

Nothing in the repository asserts that a workflow's trigger can match anything. `ContainerBuildTest` reads
`supply-chain.yml` and checks a *step body* for `refs/tags/`; no check reads an `on:` block. A guard that every
gate workflow's push filter matches this repository's default branch would have caught this on the day it
landed and would catch the `'*'` variant above — but it is a new assertion, so it is named here rather than
added.

## 2026-09-14 — A guard on the triggers, and what it refuses to assert

`GateWorkflowTriggersTest`, plus manifest row `gate-trigger-matches-a-branch` (302 rows; 61.8 min against the
71-minute ceiling, so no budget argument is owed).

### It asserts a property, not a name

The obvious guard is "the push filter names this repository's default branch". That is the defect with an extra
step: a filter built on a name goes dark the moment the name changes, which is exactly what happened. The
assertion is instead that a gate's filter matches **every** branch — a property no rename can remove.

The corpus it matches against contains `claude/emf-repository-spec-g0h856`, and the slash is the entire reason:

```
assertFalse(matches("*", slashed))   // the obvious repair, and it matches nothing
assertTrue (matches("**", slashed))
```

A guard written without a slashed name in its corpus would have passed `branches: ['*']` — the plausible fix
that reproduces the original bug behind a filter reading as if it matched everything.

### Three falsifications, one of them in the test itself

Watched red, all three: `[main]` (the original), `['*']` (the plausible repair), and **deleting the
`branches:` line**, which for `supply-chain` inverts to tags-only because GitHub matches only the ref kind a
push trigger names. The third is the one a reviewer would wave through as a simplification.

Only the first is a manifest row. The other two are assertions inside
`theMatcherRejectsTheFiltersThatWentDark`, which needs no injection because the matcher is called directly —
the same split as `release-gate.py --self-test`. A row buys a machine-replayable proof that the *wiring* is
live; a unit assertion is the cheaper instrument where the subject is a pure function.

### The parser is the weak point, and it is bounded rather than trusted

There is no YAML library on this module's classpath, so `on: → push: → branches:/tags:` is read by
indentation. That is precisely the kind of thing that stops matching and leaves a scan agreeing with
everything, so two properties bound it:

- **A roster, not a count.** Six gate workflows named explicitly; each must be found with a readable push
  trigger. If the parser breaks, six named files go missing and the test says so. A total would have absorbed
  the same breakage as a smaller number.
- **The glob is narrowed in the safe direction only.** `+`, character classes and `!` are unimplemented and
  treated literally, so this can report "does not match" for a filter that really does — a false failure,
  loud. It cannot report a match that is not there, which is the direction that would make the test vacuous.

`release.yml` is exempt from the branch rule and the exemption is *checked*: it must declare `tags:` and must
not declare `branches:`, so a release workflow that quietly gained a branch filter — and would then publish
from a branch — fails here.

### What this guard cannot say

That a workflow which fires does anything useful. It asserts reachability, nothing downstream of it. The trivy
pin was a second, independent absence hiding inside the first, and this test would not have found it — only
running the workflow did. Nothing here checks that an action reference resolves, and after today that is a
known gap rather than an unexamined one.

## 2026-09-14 — The JDK pins, and the first thing the security gate ever said

Two fixes from the first real run of the six gate workflows.

### JDK 21 on the three workflows that transpile

`transpiled-engine`, `starter-template` and `browser-e2e` each have exactly one job, and each job exists to run

```
mvn -B -ntp -Pweb-engine-mergecore -pl vellum-engine-mergecore package
```

`org.kie.j2cl.tools:j2cl-maven-plugin:0.23.8` refuses to run below Java 21. All three pinned `java-version: "17"`
and all three died on it, then failed seven more times downstream with `transpiled bundle not found` — one cause
wearing eight hats, with the real error first and least visible.

**Not a blanket bump, which is the part worth recording.** `supply-chain` and `windows-build` keep JDK 17
deliberately: they are where release-17 compatibility is actually exercised, and both pass on it — `windows-build`
built and tested the whole reactor on Windows in 10 m 55 s on its first run ever. Only the toolchain moves;
`maven.compiler.release` stays 17, so the bytecode is unchanged. That is the arrangement `repository-rcp` already
documents for Tycho, and `release.yml` already pinned `'21'` — **the counter-example was sitting in the tree the
whole time**, which is worth being embarrassed by rather than relieved about.

Invisible locally by construction: this container's default JDK is 21 and nothing ever sets `JAVA_HOME` to 17, so
`run-ci-tiers.mjs` cannot see the constraint at all. The category the exercise was for, found on the first run.

### Jetty 12.0.16 → 12.0.36

The supply-chain Trivy step ran for the first time in its life and failed, correctly, on five fixable HIGH CVEs:

```
CVE-2025-1948   jetty-http2-common  HTTP/2 header-list-size                 -> 12.0.17
CVE-2025-5115   jetty-http2-common  HTTP/2 design flaw                      -> 12.0.25
CVE-2026-1605   jetty-server        DoS, unreleased JDK Inflater            -> 12.0.32
CVE-2026-2332   jetty-http          request smuggling, chunked ext quoting  -> 12.0.33
CVE-2026-10050  jetty-security      AUTH BYPASS, Digest encoding collision  -> 12.0.36
```

**Three of the five are in artifacts this POM never names.** `jetty-http2-common`, `jetty-http` and
`jetty-security` arrive transitively from the five declared modules. They moved with them — confirmed by
`dependency:list`, which now reports 12.0.36 for all 25 resolved Jetty artifacts, rather than by reading the five
lines that were edited. A version bump verified at the five declared surfaces would have been verified in the
wrong place.

The version now lives in **one** `jetty.version` property. It was stated five times, so a bump was five edits that
could half-land — the same shape as the six version surfaces `release-gate.py` exists to keep in step, with
nothing watching this one. A sixth surface was in `docs/deployment.md`, which named `12.0.16` in prose and which
no check reads.

Full reactor green on the bump: 1203 tests, 0 failures, 51 skipped, 8 m 04 s.

### What these two entries cannot say

That the gates now pass. The JDK change is verified only by the argument above and by `release.yml` having
already done it; the three workflows have not yet run green. And the CVE clearance is verified by resolved
coordinates, not by a scan — `trivy` is not installed in this container, so the only instrument that can confirm
the finding is gone is the gate that raised it. Both claims are owed a run.

### And one classification settled

`UnavailableKindTest.aShedRequestIsOverloadedRatherThanDraining` failed once on the runner and passed on the next
run of identical code, and again locally here. Load-dependent race in the test's own fixture — it asserts it can
take the shedder's only permit without waiting for the server to release it. Real, worth fixing, not a blocker,
and **not** environmental: a slower machine exposed it, it did not cause it.

## 2026-09-14 — The shedder race, diagnosed by reading because it would not reproduce

`UnavailableKindTest.aShedRequestIsOverloadedRatherThanDraining` has now failed **two of four** runs on GitHub
runners — `supply-chain` on 162af2b and `windows-build` on bed5fd4 — and passed every run here. Not a rare
flake: a coin flip, on the hardware the gates actually run on, which is enough on its own to make the six
workflows we just switched on untrustworthy.

### The mechanism, which is not in doubt

`node()` ends with `client.login(...)`, a request through the shedder. `RepositoryHttpServer` holds the permit
across the whole exchange:

```java
try {
    respond(exchange, 200, result);   // the client is unblocked HERE
} finally {
    loadShedder.release();            // …and the permit comes back HERE
}
```

`login()` returns while the server thread is between those two lines. The test then called
`assertTrue(full.tryAcquire())` and raced it. On an idle machine the server wins every time, which is why this
was invisible until a contended runner saw it.

**The server is not what is wrong.** A permit that covers writing the response is a permit that covers the
work; releasing before the write would admit a second request while the first is still on the wire. So the
fixture waits — bounded at 10 s, failing loudly on timeout rather than proceeding against a shedder that still
has capacity, which would invert the precondition and quietly void every assertion after it.

### The falsification came back negative, and that is the entry

Ran the **pre-fix** line eight times against four saturated cores: **eight passes**. Ran the fixed line the same
way: eight passes. So the comparison establishes nothing, and "verified under load" would have been a false
claim built out of a real-looking measurement.

What backs the change is the code path above plus 2-of-4 red on GitHub against 0-of-many here. That is a
diagnosis by reading, and the only instrument that can confirm it is the CI that produced the red. It is
recorded in the test's own javadoc as such, including the falsifying condition: if this fails again after this
commit, the reading was wrong and the cause is elsewhere.

**No manifest row.** A row is an injection that must reliably break a named guard; a race that would not
reproduce in sixteen attempts cannot be one. Recording it here is the honest alternative to a row that would
pass for the wrong reason.

### Also settled, having been asserted wrongly first

The `windows-build` failure on bed5fd4 was NOT the new `GateWorkflowTriggersTest`. That test passed on Windows
— 1203 run, 1 failure, and the one failure was this shedder race. The reflex that a new test is the culprit
when the only diff is a new test was wrong, and checking took one query.

## 2026-09-14 — Three more absences the runners found, and one I could not explain

### The image tag could never have been valid

```
invalid tag "ghcr.io/sdybiec/EMFStore-NG:<sha>": repository name must be lowercase
```

`${{ github.repository }}` carries this repository's capitals; OCI does not allow them. True from the day the
step was written, and unsayable, because the step had never run.

The comment directly above it is about removing a `refs/tags/` gate **so that the image would build on every
commit** — the Dockerfile had rotted behind that gate. It was removed, and the build still never happened,
because the workflow's own branch filter matched no branch. Two absences stacked: an ungated step, inside a
workflow that never fired, carrying a tag that could not be constructed. `ContainerBuildTest` guards that step
by asserting its body contains no `refs/tags/` — the shape, which was right, and not whether it works.

Lowercased once into `$IMAGE` rather than at each of the four use sites, for the reason the Jetty property and
the release gate's six surfaces exist.

### `@vellum/react` was never built, and it took down five SPA tiers

```
[commonjs--resolver] Failed to resolve entry for package "@vellum/react".
```

Not a broken `package.json` — an **unbuilt package**. `vellum-example-spa` links it with `file:`, so `npm ci`
makes the link and nothing produces the `dist/` behind it. `browser-e2e` did not name `vellum-react-web` at all,
and installed svelte and vue without building them: three adapters, three different states, none of them the one
the SPA needs. The `@vellum/client` step two steps above says in its own comment that it must be *built, not just
installed* — the distinction was there and applied one step too narrowly.

**Reproduced rather than reasoned about**: moving `vellum-react-web/dist` aside locally produces that error
byte-for-byte, and restoring it builds `dist/engine/{bootstrap,app,jre}.bundle.js` again. Invisible on any
machine that has ever run `npm run build` in those directories — every developer machine, and no runner.
`starter-template` builds all three and its `vite build` passes: the counter-example was already in the tree,
for the second time today.

### And one that is still open, with the instrument sharpened instead

`starter-template` fails 3 of 12 — `the build emitted the three engine bundles`, for react, svelte and vue —
and **I cannot explain it**. Every prerequisite step is green on the runner, the bundle directory is built, the
scaffold's path logic yields an absolute path that exists there, and it passes here on **both Node 20 (what the
workflow pins) and Node 22 (this container)**, 12/12 each. The Node hypothesis was tested and is dead.

What the log said was `FAIL`, and nothing else. That check compared vite's stdout against three filenames and
reported a bare boolean, so there is no way to separate:

- the plugin emitted nothing → `dist/engine` absent or empty;
- the plugin emitted them and vite listed them somewhere else;
- vite printed no `dist/` lines on stdout at all (it writes to stderr, or changed format).

The first is a defect in the product; the other two are the check being wrong about its own instrument. So the
evidence now travels with the verdict: the failure prints the missing names, the real `dist/engine` listing, and
vite's own `dist/` lines. No diagnosis is recorded here because none is earned — the next run is what will say.

A guess written down as a finding is worse than an open question, and two guesses today (a Node-version cause,
and a new test being blamed for a Windows failure) were both wrong within minutes of being checked.

## 2026-09-14 — The undiagnosed one answered itself on the first run, and the answer was the instrument

The diagnostic added one commit earlier did its whole job immediately. `starter-template` failed again, and the
line it printed contradicted itself out loud:

```
missing from vite's output: bootstrap.bundle.js, jre.bundle.js, app.bundle.js
  | dist/engine on disk: app.bundle.js, bootstrap.bundle.js, jre.bundle.js
```

**The bundles were there the entire time.** Vite dims the directory and colours the filename:

```
ESC[2m dist/ ESC[22m ESC[32m engine/bootstrap.bundle.js ESC[39m   167.05 kB
```

so the substring `dist/engine/bootstrap.bundle.js` does not occur in the output — two escape sequences sit in
the middle of it. Colour is off when stdout is piped locally and **on** in GitHub Actions, so this check *could
not fail* on a developer machine and *could not pass* in CI, for a reason with nothing whatever to do with the
thing it was checking. Three of the twelve checks, dead in exactly one direction, since they were written.

Reproduced both ways in one command each: `FORCE_COLOR=1 node scripts/verify.mjs` fails the same three before
the fix, and passes 12/12 after it.

### The fix is a change of instrument, not of assertion

`dist/engine` on disk is what "the build emitted the bundles" *means*. Vite's log was only ever a proxy for it,
and a proxy a dependency's formatting can invalidate without touching the product. The claim is unchanged; what
it reads is now the filesystem. Vite's lines are kept as failure evidence, ANSI-stripped — an unreadable
diagnostic would have hidden its own cause a second time.

### What this vindicates, and what it cost

Three hypotheses were offered for this failure before any evidence existed: a Node-version difference (tested,
dead — 12/12 on both 20 and 22), a stale accumulated-state difference, and a plugin defect. **All three were
wrong**, and the real cause was not on the list. The thing that settled it was not a better guess but printing
what was actually seen next to what was expected, which took one commit and one run.

Worth stating plainly, because the temptation each time was to ship the guess: *when a check fails somewhere you
cannot reproduce, the next commit should make the check say more, not make the code do something different.*

### And the same class, one more time

This is a check that reads a **rendering** of a fact rather than the fact. So was the release gate's self-test
(a literal spelling of a version), the asset collection (`*.zip` when half the products are `.tar.gz`), the
trivy pin (a tag spelling), and the image tag (a case convention). Five in one day, each one an instrument that
agreed with the thing it measured right up until the rendering moved.

## 2026-09-14 — Six for six, on one commit

`5d79164`: `browser-e2e`, `starter-template`, `supply-chain`, `transpiled-engine`, `web-ci` and `windows-build`
all green **on the same commit**, rather than assembled across several. The first time this repository's CI
gates have passed, and — it needs saying in the same breath — only the eighth commit on which they have *run*.

### The shedder race, now decided

Six consecutive passes of the full Java suite since `469ce22`:

```
469ce22   windows-build  ✅     supply-chain Build + test  ✅
52c7ad7   windows-build  ✅     supply-chain Build + test  ✅
5d79164   windows-build  ✅     supply-chain Build + test  ✅
```

against two failures in four before it. At the pre-fix rate that is roughly a 1-in-64 coincidence, so the
reading-based diagnosis — `respond()` inside the `try`, `release()` in the `finally`, the client unblocked in
between — is now supported by evidence rather than only by argument. Recorded because the commit that made the
change said explicitly that it was **not** backed by a reproduction and named the condition that would falsify
it. That condition did not occur.

### What one `branches: [main]` was hiding

Every one of these was found by running the gates, and none was visible to any local instrument:

| | |
|---|---|
| `trivy-action@0.24.0` | a tag that never existed; the job died before checkout |
| `java-version: "17"` | the J2CL plugin requires 21 |
| Jetty 12.0.16 | five HIGH CVEs, including an auth bypass in `jetty-security` |
| `ghcr.io/…/EMFStore-NG` | not a valid OCI reference; the image could never build |
| `@vellum/react` | linked but never built; five SPA tiers dead |
| `UnavailableKindTest` | racing the server for the shedder's only permit |
| the engine-bundle check | matching ANSI-coloured text |

Seven, in a repository whose own runner had been reporting *50 checks across 6 workflows* the whole time — and
was right about the YAML every time. A roster derived from a declaration describes the declaration.

### What this still cannot say

That the gates are *right*, only that they run and pass. Six of the seven defects above were in the scaffolding
rather than in Vellum: an action pin, a JDK, a dependency version, a tag spelling, a build step, a test fixture,
a string match. The one thing the gates have not yet done is fail on a real defect in the product and be
believed for it, and nothing here establishes that they would.

Also unproven: `Push image` and `Sign image + attach SBOM attestation`, still skipped on every branch push by
their `refs/tags/` condition. They will first run on the next release tag, exactly like `mvn deploy` and
`gh release create` did — which this morning was a list of two unknowns and is now a list of two different ones.

## 2026-09-14 — Three head-only readers of a subtree delete, found by asking all of them at once

Prompted by an adopter's EMFStore experience — *"deletes were the source of model integrity issues"* — which
turned out to be right about this codebase too, in a place nothing was looking.

### The hazard

`CreateDeleteOperation` carries a **list** of elements and `apply` adds or removes all of them, but

```java
public ModelElementId modelElementId() { return elements.get(0).id(); }
```

answers with the head. That is the correct contract for a method returning one id, and a trap for every caller
that reads it as *the* element concerned. Someone hit it once already: `involvedFeatures()` carries a comment
saying the inherited default "would therefore account for a deep delete's first element and silently ignore the
rest". **That reasoning was applied at one site and carried to none of the others.**

### Reachable, not theoretical

`JsonLdEditor` builds subtree deletes (`collectOwnedSubtree` → `new CreateDeleteOperation(removed, true)`) and
subtree creates in `embed`; `WireCodec` and `BinaryVersionCodec` both decode element *lists*, so one also
arrives from any client that sends one. An investigation pass initially concluded that no production code
constructs the multi-element form — **that was wrong**, and checking it was one grep.

### Four of five readers were head-only

`SubtreeOpsThroughEveryReaderTest` asks every known reader at once and fails naming each that sees only the
head. First run:

```
4 of 5 readers of a subtree CreateDeleteOperation see only its head element:
  CommitValidator — a subtree DELETE must remove every element from `present`
  CommitValidator — a subtree CREATE must add every element to `present`
  FineGrainedConflictStrategy — delete-vs-edit on a non-head element
  ReservationIndex — the candidate pair must survive reservation-backed detect()
```

| Reader | What it did |
|---|---|
| `CommitValidator`, delete | dropped only the head from `present`, so a later operation on a deleted child was **accepted** |
| `CommitValidator`, create | registered only the head, so editing a freshly created child was **rejected** as use-before-create |
| `FineGrainedConflictStrategy` | subtree delete vs edit of a child graded **NONE** — the two sides merge into a state where the edit survives and its element does not |
| `ReservationIndex` | reserved existence for the head, so `detect()` never **nominated** the pair and the grading strategy was never asked |

`involvedFeatures` — the one fixed earlier — passed, and it is in the roster precisely so that a run where
everything fails can be told apart from a broken harness.

### A roster, because the defect is the closure and not any member of it

Separate tests would each have been right and none would say anything about the sixth consumer added later. The
roster names its members and fails listing them. What it still cannot catch is a reader that is never added to
the list; `theRosterIsNotEmpty` only stops the list being silently emptied.

### My own fourth entry was vacuous, and the replay is what said so

It first read `ConflictDetector.reservationBacked(policy).conflicts(delete, edit)` under the name
*Reservations.Existence*. But `reservationBacked` **grades with `FineGrainedConflictStrategy`** and uses
reservations only to select candidate pairs inside `detect()`. So that probe re-ran the previous entry under a
second name — it went red and green with the fine-grained fix and said nothing whatever about reservations.

Nothing in the test revealed this. What revealed it was the falsification row: injecting head-only reservations
left the test **GREEN**, and a guard that cannot be made to fail by breaking the thing it names is not guarding
it. Rewritten through `detect()`, the row reproduces — so the reservation fix is load-bearing after all, and for
a different reason than the one first written down.

**A duplicate probe labelled as coverage is worse than a gap**, because a gap is visible in the roster and a
duplicate reads as a check. Sixth instrument-not-subject error today.

### Two process notes worth keeping

- The first three rows were written with `install` as `-`, so the injection patched `repository-core` source
  while the test resolved core from `~/.m2`. All three reported GREEN — *the tool correctly refusing to claim a
  reproduction it had not seen*, rather than passing quietly. The manifest header documents that column; I did
  not read it before using it.
- 305 rows, 62.4 min against the 71-minute ceiling.

### What this does not say

That deletes are now sound. This closed one hazard — the head-only read — across the readers known today.
Untouched and still open: delete-of-container-vs-edit-of-child is not expressible (the core has no containment
metadata), delete-vs-delete has no detector-level test, no orphan/reachability oracle exists, and neither
torture generator ever deletes an element that contains another.

## 2026-09-14 — The subtree-delete fix broke the transpile, and I had not run the tier that says so

`d84ddd9` was pushed green on `mvn verify` (1205 tests) and turned three gate workflows red. The cause was one
line of mine:

```java
return ((CreateDeleteOperation) op).elements().stream().map(ModelElement::id).toList();
```

`FineGrainedConflictStrategy` is transpiled to JavaScript by J2CL, whose JRE emulation has **no Java 16
`Stream.toList()`**. The transpile fails with `cannot find symbol`; the reactor suite compiles against the real
JDK and never runs the transpiler, so `mvn verify` could not see it and did not.

**The convention was already there and I did not look.** Every other stream in the transpiled source root ends
in `collect(java.util.stream.Collectors.toList())` — `ConflictResult`, `CreateDeleteOperation`, `ViewCommand`.
Mine was the only `Stream.toList()` in the whole root. A house rule with no check behind it, obeyed everywhere
by people who knew it and invisible to someone who did not.

### The failure reported itself as something else

Every downstream step said

```
Error: STALE: the transpiled engine bundle is older than its sources
       newer: …/web/mergecore/WorkspaceSession.java
```

naming a file nobody had touched. That is the freshness guard being *right* — the bundle genuinely was older
than the tree, because the build that would have refreshed it had failed one step earlier. Seven steps each
reported the consequence; the cause appeared once, in a step whose own log tail nothing printed. Reading the job's
*step list* rather than its log tail is what found it, in one query.

### The process failure is the finding

CLAUDE.md says, in its own words, that five parity harnesses and the engine-soak tier run against a prebuilt
bundle, gives the rebuild command, and says a green tier against a stale bundle is "a result about code that is
not in the tree". I ran `mvn verify`, saw 1205 green, and pushed. **`mvn verify` is not the gate for a change to
`repository-core`**; it cannot be, because the transpiler is not in it.

After the fix: bundle builds in 13 s, `run-ci-tiers.mjs --workflow=transpiled-engine` passes 7/7 — including
18/18 conflict fixtures still agreeing between Java and the transpiled engine, which is what says the grading
change is consistent across both. Reactor 1205, unchanged.

### What would have caught it

Nothing in the repository, which is the honest answer. The transpile constraint is enforced only by the
transpile, and the transpile runs only in a tier that is not part of `verify`. Worth considering — and raised
rather than applied, because it changes what a check asserts — is a guard over the transpiled source root for
`Stream.toList()` and any other emulation gap already known to have bitten. That is a cheap, deterministic
per-push check for a constraint currently carried entirely by convention.

## 2026-09-14 — The transpile guard, added to the check that already said it did not do this

`BrowserSourceClosureTest` gains a third question. **It was nearly a new test class**, and the first thing worth
recording is that it should not have been: the pom comments mention `BrowserSourceClosureTest` twice, and
reading it showed it already parses the `copy-browser-closure` execution to derive the closure — the hard part,
already pom-driven, already floored. A second guard would have duplicated that derivation and given the
closure two definitions, which is the defect this repository's whole `drift` package exists to detect.

Its own javadoc had already named the gap:

> It cannot prove the transpile succeeds — J2CL has its own reasons to refuse, and **the JRE emulation is not
> modelled here**.

That sentence was accurate, honest, and exactly where `Stream.toList()` walked in.

### A different axis, not a wider net

The existing check reads **imports**. `Stream.toList()` is a method on an already-imported type, so nothing about
the import list is wrong and the transpile still refuses. The new check reads **calls**, over the same file set.

**The roster has one entry.** One gap, observed, with the date it bit and what to write instead. The temptation
was to add plausible companions — `String.formatted`, `Optional.stream`, the `copyOf` family — and every one of
them would have been a guess. `List.copyOf` in particular *looks* like a gap and is not: `ConflictResult` uses it
in the closure today and transpiles fine. A banned call that never bit is a rule someone meets as an unexplained
failure.

### Scope had to come from the pom, and this is why

The first instinct was to scan `repository-core` and `repository-client` whole, as the freshness guard does. That
would be **wrong here**: `EditViewHttpClient` uses `Stream.toList()` legitimately, because it is not in the
transpile closure. Over-refusal is cheap for a freshness check and is a false positive for this one. Reusing the
existing pom-reading derivation was therefore not just tidier — it was the only correct scope.

### The stripper, which is the part that would otherwise have been ironic

The commit that introduced the first roster entry also wrote a javadoc containing the literal text
`.toList()` — to explain why not to write it. A naive scan reports that as a violation: **the guard reading its
own documentation as the defect**, arriving as a failure nobody can act on. So the scan runs over source with
comments and literals blanked out. Stripping is safe in the one direction that matters: anything removed was not
code, so the scan can only lose sightings it should never have had.

An anchor keeps that from going vacuous — the closure must still contain at least three `Collectors.toList()`
sightings. A stripper that ate the source, or a walk over the wrong files, then fails loudly instead of
returning a clean verdict about nothing. Same device as the sibling check's `guarded >= 3`.

### Falsified

`browser-closure-jre-method-gap` — swap `ConflictResult`'s `collect(Collectors.toList())` for `.toList()` and the
guard goes red naming the file. 306 rows, 62.6 min against the 71-minute ceiling. Reactor 1206.

### What it still cannot say

That the transpile will succeed. It models one method-level gap and one import-level family; J2CL has other
reasons to refuse, and the only thing that knows them all is the transpile. The tier remains the authority — this
just moves the cheapest, most recently paid-for failure into the commit that would cause it.

## 2026-09-14 — Double-delete converges: the verdict was a gap in the rules, and pinning it found two more head-only readers

Asked for option B from the delete-edge-case list: *delete-vs-delete, asserted rather than implied*.

### Most of it was already proven, and the first job was finding the part that was not

The instinct was to write the whole scenario end to end. Reading first showed that would have been a second
definition of a contract already held in four places: `MergeIntegrityReconciliationTest` (the `Merger` drops a
local delete the incoming span applied, including one nested in a composite), `CanonizationTest` and
`PendingDeleteCommitRegressionTest` (a duplicate delete in the pending log is dropped), and
`merge/double-delete-converges.json` (the same scenario in the Java/JS parity corpus).

What none of them touches is **the detector's own verdict**. `Reservations.Existence` returns `NONE` when both
sides carry `DELETE`, and `FineGrainedConflictStrategy` never matches a delete against another delete — the
verdict is the *absence* of a rule. Nothing distinguishes "we decided double-delete converges" from "nobody
thought about it", which is exactly a rule that a refactor can turn into a different rule by accident.
`DeleteVsDeleteConvergesTest`'s javadoc points at the four existing proofs rather than repeating them.

### The discriminator is the assertion; `NONE` alone is nearly vacuous

`NONE` is also what two entirely unrelated operations get, so asserting it proves almost nothing. What carries
the meaning is the trio on the *same element*: delete-vs-delete is `NONE` while delete-vs-edit is `HARD`, and
deletes of *different* elements are `NONE` for the ordinary reason. That pair says the verdict is a decision
about the pairing rather than an accident of the element being untouched.

### Pinning it end to end found two more head-only readers

The `modelElementId()`-returns-the-head trap again, in two places the roster three commits ago did not name:

- **`Merger.stripRedundantDeletes`** tested `deletedByIncoming.contains(cd.modelElementId())`, so a local delete
  was dropped only when its *first* element had already gone. Identical deletes were fine; a **partial overlap**
  — local deletes the subtree, incoming deletes one member — kept the whole operation, and the re-commit named a
  child head had already lost. This was found by a failing assertion, not by reading: the first run of the new
  test was 4 tests, 1 red.
- **`Canonization.dropRedundantDeletes`** registered the same head id, so a sequence that deleted a subtree and
  then one of its members kept both deletes. Rather than record this as a suspicion, it became a fifth probe —
  which went red with `delete of unknown element: child`, the exact refusal that method's own javadoc says
  strands every other edit in the batch.

Both now narrow **per element**: the operation is rebuilt around the elements still live instead of being kept or
dropped whole. That is sound for the same reason dropping was — every element removed is one the other side has
already lost, so deleting it again there is a no-op.

### The roster's stated limitation, paid for in full

`SubtreeOpsThroughEveryReaderTest` says in its own javadoc that "a reader added without being listed is the one
thing this still cannot catch". That is no longer hypothetical: it shipped with five readers, stayed green
throughout, and two more head-only consumers were sitting in `repository-core` the whole time. What located them
was **following one contract end to end**, not enumerating call sites — the search a roster cannot perform on
itself. They are entries six and seven now, and the javadoc records how they arrived, because the count is
evidence about how the list grows and not evidence that it is complete.

The two new entries assert on the **merged operations and the canonized sequence themselves**, not on the
server's refusal. The round trip through `Merger` + `CommitValidator` is `DeleteVsDeleteConvergesTest`'s subject;
a roster probe restating it would go red and green with it and add nothing — the "duplicate labelled as coverage"
failure this same file already carries a comment about, from the reservation probe that turned out to re-run its
neighbour under a second name.

### Falsified — including one injection that did not reproduce the defect

Three rows, all red naming the injected defect:

| row | injection |
| --- | --- |
| `merge-strip-narrows-per-element` | `element.id()` → `cd.modelElementId()` in the strip |
| `canonize-drops-per-element` | the per-element loop → the per-operation `deleted.add(cd.modelElementId())` |
| `double-delete-is-not-a-conflict` | a delete also "refers to" the ids it deletes, so two deletes grade `HARD` |

The second row is worth the space. The **obvious one-line injection did not work**: writing
`deleted.add(cd.modelElementId())` *inside* the per-element loop leaves the narrowing in place — the head is
registered, the child is not added to `stillLive`, the operation is rebuilt without it, and the sequence is still
correct. It is a different bug that happens to be harmless on this input. The roster went red 1-of-7 instead of
2-of-7, and taking that at face value would have recorded the Canonization probe as unproven when it is not.
Reproducing the real defect needed the multi-line form, which registers the head *and* keeps the operation whole.
A falsification that fails to falsify is not automatically a weak test; here it was a weak injection.

309 rows, 63.2 min against the 71-minute ceiling.

### What this does not say

Nothing about **containment**. Every scenario here is a flat list of ids that a test calls a subtree; neither
torture generator ever deletes an element that contains another, and core has no containment metadata, so
"deleting a parent orphans its children" is still unasked — and answering it is a design decision about where
containment lives, not a test to add. It also says nothing about delete-vs-delete across *different* subtree
shapes than the two-element one used throughout, and nothing about the reservation engine's own verdict beyond
the one `detect()` pairing, since `reservationBacked` grades with the fine-grained strategy.

Reactor green, 7-of-7 transpiled-engine tier green against a rebuilt bundle — run this time *before* the push,
which is the whole point of the entry two above this one.

## 2026-09-15 — Containment had three definitions and no seam; option A gives it one and moves the derivation out

Asked for option A from the containment options: one `ContainmentPolicy` in core, the existing sites consult it,
the metamodel derives it.

### The premise was wrong in a useful direction

The options were written from "core has no containment metadata". Reading first showed the opposite: containment
was in the tree **four** times, and the most valuable piece already existed.

| Site | How containment was expressed |
| --- | --- |
| `ContainmentFragmentingStrategy` (server) | an injected `Set<String>` of feature names |
| `TesseraPartitioningStrategy` (emf) | derived from `EReference.isContainment()` — the authoritative answer |
| `SiblingUniquenessConstraint` (core) | the literal `"container"`, a child→**parent** back-pointer |
| `JsonLdEditor.collectOwnedSubtree` (clientkit-jsonld) | ownership carried in data, per element |

So A was not "write a derivation" but "stop the derivation being welded to partitioning". It was trapped inside
the Tessera adapter, where nothing else could reach it — which is precisely why stages B–D had nowhere to get a
containment policy from. `EcoreContainmentPolicy` is that scan, moved and otherwise unchanged.

### What was deliberately left alone, and why that is not tidiness deferred

**The JSON-LD editor is not convertible.** It records ownership per *element* (a reserved owner id plus the
feature it was embedded under), so two elements under the same feature name can legitimately differ. No
declaration keyed on feature names can express that. Folding it in would mean either weakening it to a
feature-name rule — changing what it collects — or widening the interface until it is a second model. It is the
open question, stated in the interface's own javadoc rather than papered over.

**`SiblingUniquenessConstraint` runs the other way.** Its `"container"` is child→parent, not parent→child. That
is a different fact, not a rendering of this one, and `ContainmentPolicy` deliberately has no accessor for it
because nothing in this change consults one. Inventing `containerReference()` now would be speculative API in a
repository that punishes it; when a consumer needs it, it arrives named, so the two directions cannot be
confused at a call site.

### One thing genuinely fixed in passing

The rule *"a name that ever fragments wins"* lived in the Tessera adapter as a `removeAll` before constructing
the strategy. A metamodel-derived policy makes that overlap universal — only a containment reference may
fragment at all — so every future caller would have had to remember the same subtraction, and a caller who
forgot would get a fragment target pulled into its parent's partition and partitions that overlap. The rule now
lives inside the strategy, where it cannot be omitted. `TesseraMetamodelScanTest`'s existing disjointness
assertion still holds it to exactly that, which is the useful part: the guarantee did not move, only the place
that enforces it.

### The guard test I did not write

The house move here would be a source scan: "containment is defined in one place". I tried two rules and both
died on contact with the tree. `.isContainment()` has **nine legitimate sightings** in `clientkit-emf` — the
EMF↔Project mapping layer, which asks a different question (how to encode an object) than the engine does (what
does it own). And the literal `"container"` is declared three times, but as *reserved structure vocabulary*
(`name`/`container`/`root`, alongside `Folder`/`Model`/`ProjectStructure`), not as this. Either rule would have
been a check reading a rendering of the fact rather than the fact, and would have gone red on correct code the
day it shipped. Behavioural probes instead — each consumer is asked whether its notion of containment is the
policy's — and this paragraph in place of the scan.

### Two findings reported rather than fixed

Both would change what a check asserts, so they are decisions to raise:

1. **The structure vocabulary is triplicated.** `Structure` (client, public constants), `ResourcePerModelMapper`
   (clientkit-emf, private), and `SiblingUniquenessConstraint` (core, private) each declare `name`/`container`
   and the three structure type names. Core cannot depend on client, so consolidating means moving the
   vocabulary *down* into core — a real change with real blast radius, and not what A is.
2. **`ContainmentFragmentingStrategy` reads `references(feature)` only.** An element can carry an edge as a
   reference, a keyed map value, or a feature-map entry — which is what `EveryEdgeBearingFeatureIsKnownTest`
   exists to say, having been written after four "every edge" walkers each missed the same two. Containment held
   in a map or feature map is invisible to this strategy. That predates the policy and is not changed by it, and
   the interface's javadoc now says plainly that declaring a policy does not make a walker complete.

### Falsified

| row | injection |
| --- | --- |
| `fragmenting-wins-over-containment` | drop the fragmenting test from the traversal guard |
| `ecore-containment-scan-reads-iscontainment` | scan every reference, not only containment ones |
| `containment-collapse-is-owning-direction` | collapse duplicate names last-wins instead of owning-wins |

312 rows, 63.9 min against the 71-minute ceiling. Reactor green; transpiled-engine tier 7/7 against a rebuilt
bundle, since `repository-core` gained a class.

### What this does not say

Nothing about behaviour. No delete cascades, no containment invariants, no new conflict class — `defaults()`
declares nothing and every existing caller gets exactly what it got before. A is the seam and the derivation
being reachable; B (the invariants as `IntegrityConstraint`s) is the first stage that changes what the system
can detect, and it is also the first that needs the torture generators to build containment at all, which they
still never do.

## 2026-09-15 — Containment invariants, and two things I had asserted in the options list that were wrong

Option B: the containment invariants as `IntegrityConstraint`s. Two shipped — `single-container` and
`containment-acyclic` — both parameterized by the `ContainmentPolicy` from A, both inert under `defaults()`.

### Why these are state checks and not strategy rules

Both violations are produced by merges in which **no operation is wrong and no operation pair is wrong**. Two
actors each move one element to a new parent: legal apart, two containers together. Two actors each reparent one
element: legal apart, a cycle together. Grading an operation pair is structurally unable to see either. That is
the same argument `KeyedUniquenessConstraint` already makes for the duplicate arriving across separate commits,
and following that precedent settled the design questions — a constraint in core taking a policy at
construction, exercised through `SoftConflictService`, not wired into `ConflictSurface`'s no-arg default.

### Two claims from the options list, corrected

**"Acyclicity and reachability are the same check."** They are not. Acyclic implies reachable-from-a-root, by
finiteness: walk backwards along incoming edges, no element can repeat without a cycle, so the walk halts at an
element with no container. The converse fails — root `R` contains `A`, `A` contains `B`, `B` contains `A` leaves
everything reachable from `R` and still cyclic, because the loop is *hung off* the root rather than isolated by
it. So acyclicity is strictly stronger, reachability is implied, and a separate reachability constraint would
report a subset under a second name. `aCycleHungOffARootIsStillACycle` is that fixture, and it exists because I
nearly shipped the wrong justification.

**"This is where the orphan oracle comes from."** It is not, and B does not deliver one. Deleting a parent and
leaving its children produces children with no incoming containment edge — which makes them **roots**, and a
root is legal. No invariant over a *single* state can tell "never contained" from "contained until a moment
ago". Catching it needs either a child-to-parent back-pointer in the data, in which case the stale pointer is a
dangling reference and `ReferentialIntegrityConstraint` already reports it, or a comparison of two states, which
`IntegrityConstraint.check` is not given. A metamodel forbidding a type from being a root would make it a state
question again — but that is a fact about *types*, and `ContainmentPolicy` carries facts about *features*.
`anElementLeftBehindByADeletedParentIsNotAViolation` pins the limit so it is a recorded decision rather than
something a later reader assumes is covered.

### The walk is shared because the mistake is shared

`ContainmentEdges` reads all four edge-bearing structures — reference, feature-map entry, map value, map
**key**. All four are reachable: `EmfMaps` already tests `isContainment()` on both the value and the key
reference of a map feature. This is the finding I raised at the end of A and then had to not repeat: the
partition strategy reads `references()` only, and `ReferentialIntegrityConstraint` carries the measurement that
three of its four paths once dangled silently. Writing the walk once and consuming it is the only version of
this that does not decay, and `aSecondContainerIsCountedThroughEveryEdgeKind` is the roster that holds it.

### A guard caught my own file

`SourceIsTextTest` failed the reactor on a **raw NUL byte** I wrote into `ContainmentAcyclicConstraint` — the
cycle-dedup key separator, which I meant as the escape and wrote as the character. That is precisely the trap
`SiblingUniquenessConstraint` carries a comment about, and the file would have been binary to grep and skipped
silently by every text tool. Worth recording as a data point about the guard rather than about me: it fired on
new code, in the reactor, for the stated reason, the first time the file existed.

### Falsified

| row | injection |
| --- | --- |
| `containment-walk-reads-every-edge-kind` | make the feature-map path invisible to the walk |
| `single-container-counts-occurrences` | dedupe containers by parent, so one parent listing a child twice counts once |
| `containment-cycle-is-detected` | confuse the DFS colours — test `DONE` where `ON_PATH` is meant |

315 rows, 64.5 min against the 71-minute ceiling.

**One claim is deliberately not falsified.** The acyclicity-vs-reachability distinction is carried by the
fixture and the proof above, not by an injection, because there is no reachability implementation in the tree to
break. An injection would have to first write the wrong algorithm, which makes the row a test of the injection
rather than of the guard.

### What this does not say

That anything runs them. Nothing installs these constraints, for the same reason `KeyedUniquenessConstraint` is
absent from `ConflictSurface`'s default checker: the policy has to come from somewhere, and under `defaults()`
both are inert — so wiring them into the no-arg path would add a control that is reached and checks nothing,
which is the section 2.3 shape from this repository's own readiness audit. The test says the constraints work
when a caller installs them, over a state reached by real commits through a real `VersioningEngine`. It does not
say a deployment installs them.

It also says nothing about the torture harness. I wrote in the options list that B "feeds the torture harness's
existing oracle for free"; it does not. The generators build reference topologies and never declare a
containment feature, so both constraints are inert there. Making them non-vacuous in the soak needs
containment-generating scenarios, which is its own piece of work and the honest prerequisite for C.

## 2026-09-15 — The flaky Jetty test was a pairing bug, and widening the window did not find it

`EditingDomainSyncOverJettyTest.clientAAddsANewPatronViaCommandWithUndoRedo_andBTracksOverJetty:201` failed one
supply-chain run and passed everywhere else, including the same commit's other five gates and the local reactor.

### The defect

The test waited on **two volatile fields** — a latch and a predicate — published as separate writes, while the
poller thread read them as separate reads:

```
poller   want = expectation        // reads the OLD condition
poller   want.test(b.resource)     // still true: the previous step's state
test     converged = newLatch      // publishes the NEXT latch
poller   converged.countDown()     // reads the FIELD -> counts down the NEXT latch
```

A poll that had read the previous predicate could release the *next* waiter. The next `awaitConvergence` then
returned **immediately, with client B still showing the previous step**, and every assertion after it read a
state the test had already moved past. In the failing run that surfaced three steps later: the final
`assertNotNull` saw no `p-new`, because B was still at the undo state that the redo wait had been credited for.

The sibling test in the same class survives the same bug because its predicates never flip back: this one
alternates present → absent → present, so a stale predicate is *true* at exactly the wrong moment.

### Widening the window did not reproduce it, and that was the useful result

The first move was to insert a 40 ms sleep between the predicate test and the countdown and run the test. It
**passed**. That is not evidence the diagnosis was wrong — it is evidence the race needs *two* independent
timings to align: the driving thread must still be slow to publish (so the poller reads the old predicate at
all), and the poller must be between its test and its countdown when the publish lands. Widening one window
without the other changes nothing. Had the sleep been taken as a failed reproduction, the next step would have
been a second hypothesis about a defect that was already correctly identified.

### So it was made decidable instead of reproducible

The bug is not about timing. It is about **which latch a callback may release**, which is a state-machine
question answerable in one thread. `ConvergenceSignal` makes the latch and the condition one published value;
a callback captures the pair in a single read, so it can only ever release the latch that was published with
the condition it evaluated. Two volatile fields cannot express that in any order — the pairing has to be the
unit that is published.

The lever for testing it without threads: **a condition is arbitrary code**. Letting the first condition publish
the *second* expectation while it is being evaluated puts the driving thread's write exactly where the race put
it, on every run, deterministically. `ConvergenceSignalTest` does that in five assertions and no concurrency.

### The manifest guard caught the first version of the row

The injection (re-read the field at countdown time) came back **WRONG-REASON**, not red. Releasing the wrong
latch also leaves the right one pending, so the general assertion — "its own waiter was released" — failed
first, and the run named a symptom instead of the defect. Reordering so the specific claim is asserted first
fixed it. Worth recording: the output check earned its keep on a row written by someone who knew what the
defect was, which is exactly the case where an exit-code-only check would have passed.

### Falsified

`convergence-signal-pairs-latch-and-condition` — count down `awaiting.latch()` instead of the captured
expectation's, and the deterministic test goes red naming the released waiter. 316 rows, 64.6 min against the
71-minute ceiling.

### What this does not say

That the test cannot flake for another reason. This closes one mechanism, the one the evidence pointed at, and
the deterministic test pins it. The 10-second convergence timeout and the Jetty fixture remain timing-dependent;
a failure with the message "client B did not converge to A's edit in time" would be a different finding and is
still possible on a loaded runner. Eight local runs of the pair passed, which says nothing about a race that
needed hundreds of CI runs to show once — the deterministic test is the evidence here, not the repetitions.

`RealtimeSynchronizer` itself was read and is sound: `close()` shuts the scheduler down and awaits termination,
so it does drain the in-flight poll and establish the happens-before edge its javadoc claims. The sibling
`RealtimeSyncOverJettyTest` captures its latch in a local and never had the defect.

## 2026-09-15 — Delete cascades down containment, computed on the client because the operation has to carry what it removed

Option C. `ApiChangeRecorder.delete` now removes the element **and everything it contains**, taking the closure
from the `ContainmentPolicy` of stage A. Inert under `defaults()`, so the roughly twenty existing call sites and
every test built on them see no change at all.

### The state this prevents is the one nothing could report

Deleting a parent used to remove exactly that element and leave its children in the project contained by
nothing. Stage B established why no invariant catches that: an element with no container **is a root**, and
roots are legal. A beheaded subtree and a legitimate top-level element are the same state. The difference exists
only at the moment of deletion, which is why this is a cascade in the recorder and not a constraint at the
server — and it is the concrete answer to the orphan question that opened this whole thread.

### Who computes the closure was the load-bearing decision

The client. `CreateDeleteOperation` carries its elements precisely so `reverse()` can re-create them, so the
whole closure travels in **one** operation. A server that expanded a single-element delete into a subtree would
produce an operation that cannot rebuild what it removed — the delete would stop being reversible, and undo is
not a special protocol here, it is just the inverse operation. That argument was made when the options were
written and it survived contact with the code.

### The scrub had to widen with the closure, and that is where the new hazard was

The inbound-edge scrub looked for edges naming *the* deleted element. With a cascade, an edge from outside can
name a **grandchild** — invisible to a scan keyed on the root, and now stranded, because the cascade removes
that grandchild. So all three inbound scans take the closure rather than one id, and one inbound list can name
several doomed members at once (a list holding both a parent and its child), which the scrub clears
individually. `anEdgeNamingSeveralDoomedElementsIsClearedEntirely` keeps a survivor in the same list so the
clearing is targeted rather than a truncation.

### Parity came free, and the reason is worth recording

`ApiChangeRecorder` is inside the browser transpile closure — the pom includes
`com/humanfactor/emf/repository/client/*.java`. So the JS engine gets the identical cascade from the identical
source, and the Java/JS parity corpus holds by construction rather than by a second implementation being kept in
step. The constraint that comes with it: this code must be J2CL-safe, which is why the closure walk is a plain
`ArrayDeque` loop and not a stream.

### Falsified

| row | injection |
| --- | --- |
| `delete-cascade-is-transitive` | enqueue children of the root only, so the walk stops one level down |
| `delete-carries-the-whole-subtree` | embed only the head element in the recorded operation |
| `delete-scrubs-edges-into-deep-members` | scan inbound edges for the root id instead of the closure |

319 rows, 65.3 min against the 71-minute ceiling. Reactor green; transpiled-engine tier 7/7 against a rebuilt
bundle, which this change required rather than merely allowed.

### What this does not say

**The soak does not exercise it.** I wrote when closing B that containment-generating torture scenarios were the
honest prerequisite for C, and they are still absent: neither generator declares a containment feature, so the
cascade never fires there and 59/59 converging says nothing about it. The direct tests prove the cascade's
shape; they do not prove convergence when two actors cascade overlapping subtrees concurrently, which is exactly
the class of question the soak exists for and the one EMFStore users hit. That is the next piece, and it is a
real one — the Java `EditGenerator` and the JS `engine-soak.mjs` are separate harnesses and both would need it.

**The EMF path is untouched.** `NotificationChangeRecorder` derives operations from EMF notifications, and EMF
already cascades containment itself, so an `EcoreUtil.delete` produces the removals as notifications. Whether
that path yields the same single multi-element operation this one does is not asserted anywhere, and I did not
check it. Stated as an open question rather than an assumed equivalence.

**`JsonLdEditor` still has its own closure**, data-driven per element, for the reason recorded under stage A:
no feature-name policy can express per-element ownership. There are now two cascades in the tree that agree in
spirit and are computed differently, which is a known cost, not an oversight.

## 2026-09-15 — Containment in the torture generator found two defects, and one of them is a decision, not a fix

Asked to add the containment scenarios to the torture generators — the piece named twice as the prerequisite
for C. The scenarios were built, they work, and they found two defects within a few seeds. Neither fix is in
the tree, and the reason differs for each.

### What was built and what it proved

`EditGenerator` gained two op kinds — `CONTAINED_CREATE` (a create parented into an existing element, recorded
as one composite) and `SUBTREE_DELETE` — plus one `ContainmentPolicy` constant that both the actors'
`ApiChangeRecorder`s and `ConvergenceOracle` read, so the workload and the check cannot disagree about what
containment is. The oracle gained `single-container` and `containment-acyclic` on every converged head.

With a Phase-2b fix in `Merger` (below), that workload passes **52/52 with `-Dvellum.torture=true`** — every
heavy soak, not only the fast tier. The work is real and verified. It is not in the tree because of the
decision in the next section.

### Defect 1 — an edit of a deleted element is unsayable, and is kept anyway

A policy that keeps a local edit of an element the incoming span deleted leaves that operation in the merged
package. `CommitValidator` then refuses the **whole batch** with `operation on unknown element (use before
create)`, so every unrelated edit committed alongside it is lost too.

`DeleteMergeHarvestTest` — harvested from EMFStore's `DeleteMergeTest` — documents the merge half as
deliberate: *"the policy decides only whether the local edit is kept as pending (and it is inert once the
element is gone)."* That is true of **applying** the operation and false of **committing** it. Two halves of
the system disagree, and each looks right in isolation.

The fix is a sibling of the Phase-2b rules already there (the dangling-reference scrub, the redundant-delete
drop): drop a kept local operation whose owner the merge deleted, keeping any create in the same composite so
a create-into-a-deleted-parent survives as a root. It was written, falsified, and it is what makes the 52/52
above true. **It also makes the harvested test fail**, because that test asserts the edit is kept — and
changing what an existing check asserts is a decision to raise rather than a fix to apply. So the fix is out
and `EditOfADeletedOwnerIsUnsayableTest` is in, asserting today's behaviour *and* the server's refusal in one
place so the contradiction is visible rather than split across two files that each read correctly.

### Defect 2 — a cascade delete embeds state whose own operation the merge dropped

With defect 1 fixed and shared elements used as containment parents, the heavy soaks fail differently:
reversing the accepted history no longer restores the base. The signature, from the history itself:
`Composite[Create(gen-c3-0)]` appears with **no matching add**, while a later `Delete(victim-0 +1 contained)`
embeds `victim-0` with `parts=[gen-c3-0]`. The dropped operation and the embedded state disagree, so the
delete's reverse re-creates an edge nothing removes.

Not fixed, and not narrowed to a minimal reproduction. What is recorded is the exact signature and the way to
reach it: allow shared `victim-*` elements as containment parents in `EditGenerator.containmentParent` and run
`TierATortureTest#adversarialSoak` with `-Dvellum.torture=true`.

### A wrong turn worth keeping: a fix that could not be justified

The first attempt at defect 2 was `MergeRerecord.wellFormedDelete` — re-capturing a delete's embedded elements
from the rebased state, on the reasoning that a delete's elements are its *old value* and the rebase is exactly
when an old value goes stale. That reasoning still looks right, and the change moved the JDBC and Hessian tiers
from red to green.

It was **reverted anyway**, for two results that arrived together: its falsification row came back GREEN (the
reverse of the compensating incoming operation masks the staleness in any two-party merge I could construct),
and disabling it left all 52 tiers green once the workload was narrowed. A production change that cannot be
falsified and is not needed by anything that ships should not ship, however good the argument for it. The
argument is recorded here instead, for whoever takes defect 2.

### Two rows that came back GREEN, and what each one taught

- `rebased-delete-recaptures-its-elements` — above. The test could not distinguish the fix from its absence.
- `torture-head-satisfies-containment-invariants` — injecting a one-level cascade did **not** fail the
  adversarial tier. That is not a weak injection; it is a structural limit worth stating: **the torture oracle
  cannot detect an incomplete cascade**, because the descendants left behind become roots, and a root is legal.
  The cascade's depth is covered by `DeleteCascadesThroughContainmentTest` and cannot be covered by convergence.

### What is in the tree

Two executable records of defects, both green, both written so that fixing the defect makes them fail:
`EditOfADeletedOwnerIsUnsayableTest` and `ConcurrentReparentIsNotGradedTest` (two actors reparenting one
element merge with **zero decisions** and land it in two containers — the move-vs-move class, also unfixed).
No production behaviour changed; 319 rows, unchanged.

The generator and oracle work is **not** in the tree, because it depends on defect 1's fix. It is recoverable
from this entry: two op kinds, one shared policy constant, two constraints on the converged head, and
containment parents restricted to an actor's own creations.

### What this does not say

Nothing about the JS side. `engine-soak.mjs` is a separate harness with its own generator, untouched, so the
browser engine's cascade — which it gets for free from the transpiled `ApiChangeRecorder` — is still exercised
by nothing under concurrency.

## 2026-09-15 — The Windows flake was half a seam, and the first fix for it flaked too

`SyncRetryTest.theDefaultBudgetIsSpentInTimeRatherThanAttempts` failed `windows-build` on a commit that changed
no client code at all. It spent a real 60 ms in 1 ms sleeps and asserted that more than three attempts fitted.
On Windows a 1 ms sleep costs a ~15.6 ms timer tick, so the window admitted **one** attempt and the gate went
red for a reason unrelated to the property being tested.

### The file already said what the fix was

The class javadoc: *"Every test here substitutes the sleeper, so the schedule is asserted rather than endured — a
test that really waits half a second per attempt teaches its author to shorten the delays under test until they
no longer resemble the ones that ship."* This was the **only** test in the file not doing that, and it was the
one that flaked.

### Why it was the only one: the seam was half a seam

`Sleeper` was injectable; the clock was not — `Budget` read `System.nanoTime()` directly. A substituted sleeper
returns at once while the real clock keeps running, so the two disagree and nothing deadline-bounded can be
asserted through the existing seam. The test had to keep the real sleeper to keep them consistent, and
inherited the host's timer granularity as a result. Adding a `Ticker` beside `Sleeper` is what makes the
existing seam usable for the thing it was closest to being useful for; a fake that implements both advances the
clock by exactly what the sleeper was asked to wait.

### The second test flaked too, and that is the part worth recording

The first pass asserted proportionality by **attempt count** — doubling the window should roughly double the
attempts. It failed 1 in 5 locally, and the reason is structural rather than fixable by widening a bound: the
backoff is jittered by a full doubling, so a 1 ms backoff sleeps 1–2 ms and a window of `W` admits anywhere from
`W/2` to `W` attempts. Those bands **touch for any two windows**, so no strict inequality between counts holds
on every run. A ratio assertion there is a coin toss — the same failure mode being removed, relocated one test
to the left.

Where the budget *stops* has no such spread: it is the first pause that crosses the deadline, so elapsed lands
in `[W, W+2)` whatever the jitter did. `aLongerDeadlineRunsProportionallyLonger` asserts that for two windows,
which carries the same claim — the deadline, not a count, is what ends it — and is decidable on every host.

Twelve consecutive local runs green after the change, against 1-in-5 red before it.

### Falsified

| row | injection |
| --- | --- |
| `sync-budget-is-bounded-by-time` | bound `mayAttempt` by a fixed attempt count instead of the clock |
| `sync-budget-honours-its-configured-deadline` | measure against the default deadline, ignoring the configured one |

And one row **moved with the code**: `wait-reporter-survives-policy-copies` anchors the `withBackoff` copy
constructor, which gained the ticker argument. `FalsificationManifestTest` failed the reactor on the stale
anchor before the row was updated — the guard doing exactly its job on a change that had nothing to do with
reporters. 321 rows.

### What this does not say

That `windows-build` has no other timing-sensitive tests. This closes one, found because it failed; nothing here
surveyed the rest. The two remaining wall-clock assertions in this file (`theWaitIsJitteredRatherThanFixed`,
`theDelayGrowsFromTheFloorAndStopsAtTheCeiling`) already substitute the sleeper and assert on recorded delays
rather than elapsed time, so neither can flake this way — but that is an observation about two files, not a
survey of the suite.

## 2026-09-15 — The decision was taken: a delete is authoritative over edits to the element, and the containment workload lands

The raised decision was settled in favour of the fix. `DeleteMergeHarvestTest` now asserts the opposite of what
it did, `Merger` drops a kept local edit of an element the merge deleted, and the containment torture scenarios
are in the tree.

### What the harvested test kept and what it gave up

The upstream `attVsDel` property splits in two, and only one half was load-bearing:

- **Kept, unchanged:** a remote delete wins the element's existence under either policy. Accept-local does not
  resurrect a remotely-deleted element. That is the harvest's actual finding and it still holds.
- **Given up:** that the local edit is "kept as pending (and it is inert once the element is gone)". Inert when
  *applied*, fatal when *committed* — `CommitValidator` refuses the package with `operation on unknown element`,
  and every unrelated edit in it is lost. That half was a description of an implementation detail, written
  before anything exercised the commit that follows.

Both halves are now stated in the harvested test's own javadoc, so the next reader sees which part of the
upstream behaviour Vellum reproduces and which part it deliberately does not.

### Two files, one contract, and the reason both exist

`DeleteMergeHarvestTest` asserts the merge's output; `EditOfADeletedOwnerIsDroppedTest` asserts the
consequence — the package is accepted by the real `CommitValidator` and the **bystander edit survives**. That
collateral is what made the defect worse than a dropped edit, and it exists only in the join. Before the fix
each file read as correct on its own: the merge's "it is inert" and the validator's refusal were both locally
defensible, and between them the system lost a whole commit. That is the same shape as the delete-vs-delete work
earlier in this branch, and it is why the consequence gets its own test rather than a sentence.

### The record became the guarantee, on purpose

`EditOfADeletedOwnerIsUnsayableTest` was written to fail the day the decision was taken — "That is its job" — and
it did, with both of its own obsolescence messages. It is now
`EditOfADeletedOwnerIsDroppedTest`, asserting the guarantee. `ConcurrentReparentIsNotGradedTest` stays a record:
move-vs-move is still ungraded, which is still why the generator emits no concurrent reparents.

### The containment workload

`EditGenerator` gained `CONTAINED_CREATE` and `SUBTREE_DELETE`, and one `ContainmentPolicy` constant that both
the actors' recorders and `ConvergenceOracle` read, so the workload and the check cannot disagree about what
containment is. The oracle gained `single-container` and `containment-acyclic` on every converged head.
**52/52 with `-Dvellum.torture=true`** — every heavy soak, not only the fast tier.

Containment parents are restricted to an actor's **own creations**. Shared `victim-*` parents are excluded, and
the reason is the unresolved second defect recorded two entries above: a cascade delete can embed an owner's
state containing an edge whose own operation the merge dropped, so reversing the accepted history stops
restoring the base. That is still open, still signature-only, and widening the generator is the first thing to
try once it is closed.

### Falsified

| row | injection |
| --- | --- |
| `merge-drops-edits-of-deleted-owners` | keep the edit of the deleted owner; the re-commit is refused |
| `torture-builds-real-containment-subtrees` | never parent a create, so `CONTAINED_CREATE` is never emitted |

323 rows, 66.1 min against the 71-minute ceiling. Reactor green; transpiled-engine tier 7/7 against a rebuilt
bundle.

### What this still does not say

The **JS soak is untouched**. `engine-soak.mjs` is a separate harness with its own generator, so the browser
engine's cascade — which it inherits for free from the transpiled `ApiChangeRecorder` — is still exercised by
nothing under concurrency. And the second defect above remains open, which bounds what the Java soak covers:
every containment subtree in it is built and destroyed by one actor, so cross-actor cascade collisions are not
yet in the workload.

## 2026-09-15 — Containment reaches the JS soak, and the parity claim that sent it there was wrong

The entry above closed by saying the JS soak was untouched and that the browser engine's cascade was "inherited
for free from the transpiled `ApiChangeRecorder`". Writing the JS workload established that the second half of that
sentence is false, so it is corrected first.

### The correction: no browser calls `ApiChangeRecorder`, and none ever has

`ec8a58b` recorded, as a benefit of putting the cascade in the recorder: *"Parity came free: `ApiChangeRecorder` is
inside the browser transpile closure, so the JS engine gets the identical cascade from the identical source rather
than from a second implementation kept in step."* The premise is true and the conclusion does not follow.

- The class **is** transpiled — `repository-client/client/*.java` is a pom include.
- The bundle's exported surface is `@JsType` on `MergeCoreBundle` and `WorkspaceSession`. Neither mentions
  `ApiChangeRecorder`, and `vellum-engine-mergecore/src` contains **zero** references to it.
- The browser client's editing API is `facade.edit(ops)` — it takes **wire operations the application already
  built**. There is no `delete(id)` on it.
- Its one delete helper, `removeFileOps` in `src/files/file-nodes.ts`, emits a bare single-element `createDelete`:
  no containment closure, and no inbound scrub either.

So the cascade is compiled into the bundle and unreachable from it. "In the closure" was read as "on the path", and
those are different claims — the same shape as the `SyncRetry` seam two entries up, where a substitutable `Sleeper`
was read as a substitutable clock. **Whether the browser should have a cascading delete at all is a product
decision and is not taken here**; what is taken here is that the sentence in `ec8a58b` overstated, and that the JS
harness is therefore a second implementation on purpose rather than by oversight.

### What landed

`engine-soak.mjs` gained a containment layer: `CONTAINMENT_FEATURE = "parts"`, a `containmentEdgesOf` walk over all
four edge-bearing structures, a `containmentClosure`, and `cascadeDeleteOps` — the existing victim-delete scrub
generalized from one victim to a whole `doomed` set, which both delete kinds now share. The generator gained
`containedCreate` (create and parent in one composite), `subtreeDelete`, and `refContained`. The oracle gained
`single-container` and `containment-acyclic` on every converged head. Ten new seeded scenarios in the base tier,
ten in `--soak`: **29/29 and 79/79**, and the whole `transpiled-engine` workflow 7/7.

### Three measurements, each of which changed the work

**1. The first workload built nothing deeper than a pair — and passed.** Creates at 18% of intents against deletes
at 10% left each actor holding about two elements. Every committed cascade was a parent and one child, eight of
them, none larger. That is the shape in which the widened scrub *cannot* be wrong: matching the whole `doomed` set,
and clearing several targets from one inbound list, are reachable only when a cascade has a **grandchild**. Green
suite, satisfied shape probe, and the code the closure was written for running as nothing. Separating the two
candidate causes showed the rates were load-bearing and the scale was not:

| rates | rounds | committed cascades |
| --- | --- | --- |
| 18% / 10% | 5 | 8×2 |
| 30% / 8% | 5 | 6×2, 2×3 |
| 30% / 8% | 6 | 9×2, 3×3, 1×4 |
| 30% / 8% | 7 | 8×2, 6×3, 1×5 |

Rounds 6 is where the depth stops being worth its runtime. Recorded because the instinct was to reach for the
scale, and the scale was the part that did not matter.

**2. Even with grandchildren, the closure scrub was still unfalsifiable.** Narrowing the three inbound scans back to
`new Set([rootId])` — undoing the exact widening — left **29/29 green**. The reason is that every other intent
targets a stable `e*` or a shared `victim-*`, so the only edge a created element ever had was the `parts` edge from
its own parent, which is inside the closure and skipped by design. **Nothing pointed into a subtree from outside.**
That is what `refContained` is for: an edge from a seed element into the forest, preferring a non-root so it names
a child or a grandchild.

**3. With `refContained`, the base tier was still green and `--soak` was not.**

```
FAIL soak-containment seed=3008
  (threw: server rejected an invalid change package (e0 references absent gen-1-8))
```

The same pattern the keyed-map scrub left in this file's comments — base green, soak red — and for the same reason:
the base workload reaches the interleaving twice and something else covers it both times. `--soak` is the gate step,
so the guard is live in CI. A measurement over a workload is a claim about that workload, twice over now.

### Falsified, and where the record has to live

| guard | injection | result |
| --- | --- | --- |
| cascade scrubs the whole closure | scrub only `rootId` | red under `--soak`, `e0 references absent gen-1-8` |
| the generator builds subtrees | never parent a create | red, `contained-create` and `containment-subtree-delete` both 0 |
| the cascade takes descendants | one-level closure | red, `containment-subtree-delete` 0 |
| `single-container` reports | `return null` | red, two parents and a doubled listing both unreported |
| `containment-acyclic` reports | `return null` | red, cycle and self-cycle both unreported |
| the walk reads feature-map entries | delete that branch | red |
| the walk reads map values | delete that branch | red |
| the walk reads map keys | delete that branch | red |
| occurrences, not distinct parents | count distinct parents | red, "one parent twice" unreported |

**None of these are manifest rows, and that is a pre-existing gap rather than a new one.** The replay engine runs
Maven subjects — `mvn(args)` — so a behavioural claim about a Node tier cannot be a row. The one row that does
inject into a `.mjs` (`browser-count-checked-at-runtime`) has a Java *structural* test as its subject, which can
assert that a runner calls something and not what the runner computes. So the whole `vellum-client-web` Node tier's
behaviour sits outside the manifest: the shape probes, the family assertion and the anti-vacuity floor were already
there. Teaching the replay engine a non-Maven subject is the fix and it is its own piece of work with its own
`--self-test` surface; doing it inside a workload change would bury it. Recorded rather than quietly skipped.

The last two rows in that table are the ones worth keeping. The four-structure walk was written specifically to
avoid the blind spot `referentialIntegrity` carried for its whole life, and three of its four branches were
unreachable from the torture workload — deleting the feature-map branch outright left 29/29 green. A walk that
promises four kinds, in a file whose longest comment is about a walk that promised four kinds and read three, was
one measurement away from repeating it. `containmentInvariantScenario` closes that with hand-built states the
torture workload cannot reach, which is also the only way the two invariants are falsifiable at all: the generator
emits **no concurrent reparent**, deliberately, for the reason `ConcurrentReparentIsNotGradedTest` records.

### Cost

36 s → 101 s for `--soak`, 6 s → 23 s for the base tier; the `transpiled-engine` job goes from about a minute to
about two and a half. The cost is what the scenarios are: every other layer edits a seed model that is already its
final size, while a containment scenario **creates**, so it ends three to four times larger and every per-op oracle
pays for it. The soak layer is ten scenarios where the others get twenty, for the same reason. The verification
map, the workflow comments and both `MINIMUM` floors move with the numbers.

### What this still does not say

- **Nothing here is about the browser's own delete**, because there is no such thing to be about — see the
  correction above. This exercises the merge engine against containment-shaped concurrent workloads, which is
  where both Java containment defects actually lived, and not the transpiled recorder, which no browser calls.
- **Cascade depth is not asserted.** `containment-subtree-delete` holds the floor at "some multi-element delete was
  committed", so a future narrowing back to parent-and-one-child would pass it — which is precisely the narrowing
  measurement (1) caught, and it was caught by hand.
- **Cross-actor cascade collisions are still absent**, here as in the Java soak. Containment parents are one
  actor's own creations, because the second containment defect — a cascade embedding an owner's state carrying an
  edge whose own operation the merge dropped — is still open, and reverse-cancellation is check (5) here. This
  harness would fail on a known defect rather than find a new one.
- **The browser tiers proper are untouched.** `run-browser-storage.mjs` and `run-multi-process.mjs` have their own
  generators and neither builds containment, so nothing in a real browser process has cascaded anything.

## 2026-09-15 — A Rubric delete takes what a feature map contains, and the two reasons it did not

Asking how the containment work surfaces in Rubric turned up a defect rather than a gap. `JsonLdEditor.remove`
already cascaded — it predates `ApiChangeRecorder.delete` — but it cascaded through **one** of the structures that
can hold an owned child, and Rubric's grammar deliberately uses a second.

### The shape

Rubric puts containment in feature maps for mixed content: `{"bold": {"ref": "Bold", "containment": true}}`. A
paragraph holding a bold run stores the run as its own element, referenced from a `FeatureMapEntry`. Deleting the
paragraph left the run in the project, owned by nothing.

**Nothing reported it, and nothing could have.** An element with no container is a *root*, and a root is legal —
the limit `ContainmentAcyclicConstraint` already records, arrived at here from the other direction. The symmetric
case was louder and equally broken: deleting the *child* left the owner's entry pointing at a removed element, which
`ReferentialIntegrityConstraint` does catch, and which no test had ever reached.

### Two independent causes, either sufficient

1. **The walk.** `collectOwnedSubtree` read `allReferences()` and nothing else.
2. **The lift.** `RubricProjectLift.graft` builds a contained child by mapping it as its own little document and
   grafting the result in, so the child arrived carrying that sub-document's back-pointer —
   `owner = @vellum:document-root`, `ownerFeature = @vellum:contains` — naming a synthetic root that is not in the
   project at all.

Fixing only the walk would have found the child and then refused to claim it, since ownership is checked against
those attributes. Fixing only the back-pointer would have left the walk blind to feature maps. That is why the test
asserts the ownership attributes directly as well as the outcome: two causes with one symptom will otherwise be
fixed once and declared done.

### A second defect in the same method, found on the way

`graft` returned the child's JSON `@id` while the mapping stores a blank `_:b0` **skolemized** to a different id. So
a feature-map child written as a blank node produced a dangling entry on the way *in*, before any edit. One cause
with the first: the id the caller reassembled was not the id the mapping used. The fix reads the grafted element
back out of the sub-document (`JsonLdModelMapping.soleRootOf`) instead of rebuilding its id, which settles both.

### What was deliberately not done

**Keyed maps are not walked.** They are the third structure a `ModelElement` can hold an id in, and a Rubric feature
is an `attr`, a `ref` or a `featureMap` — there is no map-valued feature in the grammar, and the neutral JSON-LD
mapping never writes one either. A branch for them could not run. Adding it would be a fourth reader of an edge kind
nothing here creates, which is the shape this codebase has twice found decaying unnoticed; the comment says where it
goes when Rubric grows one.

**Ownership stays data.** Nothing here derives a `ContainmentPolicy` from a Rubric document. `ContainmentPolicy` is
a feature-NAME predicate and JSON-LD records ownership per element, which its own javadoc already says cannot be
folded together. That question is untouched and still open.

### Falsified

| row | injection | outcome |
| --- | --- | --- |
| `rubric-featuremap-child-records-its-owner` | drop the `recordOwnership` call | red, 4 of 5 tests |
| `delete-walks-feature-map-containment` | iterate an empty map instead of `allFeatureMaps()` | red, naming the surviving child |

Two more were verified by hand and **not** added as rows, on the manifest's own criterion — a row earns its seconds
when the failure would be SILENT. Returning the JSON `@id` from `graft`, and dropping the feature-map branch of the
detach, both fail loudly through `ReferentialIntegrityConstraint` (`dangling feature-map entry: p1.content -> b1`),
so they are already caught by something that shouts. The two rows taken are the two whose failure is an orphan
nothing reports.

One injection was also **rejected for being red for the wrong reason**: narrowing `graft` to return
`ModelElementId.fromString(id)` threw a NullPointerException inside the new `recordOwnership` call before any
assertion ran. Re-aimed at the `return` alone, it fails on the dangling-entry assertion as intended. A red run is
not a falsification unless it is red for the stated reason.

325 rows. Reactor green, 1230 tests. The transpiled bundle is untouched — `repository-clientkit-jsonld` is outside
the transpile closure, so no rebuild was needed and none was done.

### What this does not say

That Rubric now has containment support in the sense the Java side does. It has a delete that no longer strands what
it owns. The two containment invariants are still wired into **no** production path — for Rubric or for Ecore; the
only production `IntegrityChecker` is `ConflictSurface`'s, carrying sibling-uniqueness and referential-integrity.
`RubricEditor` still exposes no delete of its own, so a deletion goes through the unguarded `editor()` escape hatch
and gets no schema checks (`required`/lower-bound on removal remains the follow-on its javadoc already names). And
the browser client still has no delete verb at all, so none of this reaches the Rubric SPA.

## 2026-09-15 — The containment invariants reach a soft-warning path, and the reason they were not there survives

`ConflictSurface.withContainment` installs `single-container` and `containment-acyclic` on the inbox, and
`ControllerSyncGateway.withContainment` is the kit's route to it. The wiring is **opt-in**, and that half is not a
compromise — it is the recorded objection, kept.

### What was already written down, and why it still holds

`ContainmentInvariantsTest` carried the reason nothing installed these:

> *the policy has to come from somewhere, and under `defaults()` both are inert, so wiring them into the no-arg path
> would add a control that is reached and checks nothing. That is the §2.3 shape from this repository's own
> readiness audit.*

That is an argument against the **no-arg path**, not against wiring. A `ContainmentPolicy` says which feature
**names** hold containment; with `defaults()` no feature does, so both constraints walk no edges and can report
nothing. Putting them on the default surface would add two controls reached on every inbox that check nothing —
the shape this repository has a whole catalogue about.

So the seam takes a **policy rather than a flag**: `new ConflictSurface()` is byte-for-byte what it was, and a
caller that has a metamodel gets live constraints. `theNoArgSurfaceDoesNotCheckContainment` is the assertion that
keeps it that way, and it is falsifiable — making the no-arg constructor pass `defaults()` turns it red.

### Why the gateway needed a method too

`ControllerSyncGateway.conflicts()` built `new ConflictSurface()` inline, so a consumer holding a `SyncGateway`
could not reach the new seam at all. That is word for word the situation `withPreCommitValidator` was added for —
its javadoc says *"the seam had both ends and no middle"* — and stopping at `ConflictSurface` would have rebuilt
the same gap one layer up. Both methods now take what a metamodel contributes: that one a `ModelValidator`, this
one a `ContainmentPolicy`.

### The shape under test is the one that cannot be graded

Move-vs-move. Two actors reparent one child into two different parents; the adds land on **different owner
elements**, so the pairwise detector never pairs them and the merge returns **zero decisions**. The inbox has no
hard Decision to show and the merged state has a child with two containers. That is the case for the soft path
rather than the blocking one, and it is the same finding `ConcurrentReparentIsNotGradedTest` records as a defect —
the defect is still there, and now something says so out loud when a caller asks for it.

### Falsified

| row | injection | outcome |
| --- | --- | --- |
| `conflict-surface-installs-containment` | `withContainment` installs nothing | red on both positive cases |
| `sync-gateway-reaches-the-containment-seam` | `conflicts()` builds its own surface again | red, naming the surviving double container |

Two more were run by hand and not taken as rows. Making the no-arg path install `defaults()` turns
`theNoArgSurfaceDoesNotCheckContainment` and `withContainmentDoesNotMutateTheSurfaceItCopies` red — worth verifying
and not worth ~25 s of every replay forever, because the failure it guards against is inert controls rather than a
missing check, and it fails loudly the moment anyone looks. The two rows taken are the two whose failure is
**silent**: a soft warning that stops being emitted is a warning nobody notices the absence of.

327 rows. Reactor green, and the transpiled-engine tier 7/7 against a **rebuilt** bundle — `ConflictSurface` lives
under `repository-client/.../client/workspace/`, which the transpile closure excludes but the freshness guard
covers, so this is the over-refusal CLAUDE.md describes, paid at its stated price of one rebuild.

### What this does not say

- **No deployment installs a policy yet.** The seam exists at both layers and nothing in `src/main` calls it with a
  real metamodel. The natural next hop is `MetamodelBinding`, which already contributes a
  `conflictPolicy(model)` — a `containmentPolicy()` beside it would let EMF answer with
  `EcoreContainmentPolicy` and Rubric with its own `containment: true` declarations, and would make the wiring
  automatic rather than available. That widens a contract every binding implements, so it is raised here rather
  than taken.
- **The server side is untouched.** `SoftConflictService` takes an `IntegrityChecker` and nothing in `src/main`
  builds one for it — not with these constraints, not with any. The note in `ContainmentInvariantsTest` has been
  narrowed to say exactly that rather than the blanket "nothing installs them", which stopped being true today.
- **Nothing here detects an orphan.** These two catch a child with two containers and a cycle. A child with none is
  a root, and a root is legal — the limit that has now been hit from three directions in this branch.

## 2026-09-15 — `MetamodelBinding.containmentPolicy`, and the module the Ecore scan was in the wrong side of

The binding seam now carries containment beside the conflict policy it already carried. EMF answers from
`EReference.isContainment()`, Rubric from its own `"containment": true` declarations, and generic JSON-LD answers
**empty** — which is a statement, not a gap.

### The EMF half could not be written where the class was

`EcoreContainmentPolicy` lived in `repository-emf`, whose javadoc said it was lifted out of
`TesseraPartitioningStrategy` so it could be "a value the whole JVM side can share". That was true of the intent
and false of the address: **`repository-emf` depends on `repository-clientkit-emf`**, so the consumer that most
needed it — `EmfMetamodelBinding` — was on the wrong side of a Maven cycle and could not import it.

The alternative was deriving containment a second time inside the binding, ten lines that would have had to stay
in step with a rule whose whole subtlety is the owning-direction collapse. That is the duplication this branch has
already paid for twice. So the class moved to `repository-clientkit-emf`, where both the binding and the
partitioning adapter reach it (the adapter is downstream, so its import is legal). The test moved with it, and two
manifest rows were re-addressed — `FalsificationManifestTest` failed the reactor on both counts, module *and* file
path, which is the guard doing exactly its job on a change that had nothing to do with falsification.

### Three families, three answers, and the middle one is the interesting one

- **EMF** — always present. An Ecore metamodel always has an answer, even when it declares no containment; that is
  a policy saying "nothing is contained", which is not the same statement as `empty()`.
- **Rubric** — present, from `RubricContainmentPolicy`, new. It reads **both** structures the grammar puts
  ownership in: a `ref` with `containment`, and a `featureMap` whose members include a containment `ref` or a
  **wildcard** (open content is containment). The feature-map branch is not an extra: the map feature's *name* is
  what a delete cascade keys on, and omitting it is precisely the defect fixed in `JsonLdEditor.remove` two
  entries above, which would have been reintroduced one layer up.
- **JSON-LD** — empty, overridden explicitly rather than inherited, with the reason in the method. Ownership is
  recorded per element, so no name-keyed declaration can express it; a guess would make a delete take elements it
  does not own, and `JsonLdEditor` already reads the back-pointers directly and needs no policy.

### The contract cannot check the thing most worth checking, so the families do

The TCK clause asserts a contributed policy answers for a name its metamodel never declared — consumers ask about
the features the *data* holds, not the ones the schema declared, and a policy that only tolerated declared names
would throw on the first undeclared feature the engine legitimately allows.

What it cannot assert is that a binding contributes a policy **at all**: `ContainmentPolicy` is a predicate, not an
enumerable set, and the clause returns early on `empty`. So **deleting either override would leave the whole TCK
green.** That is why `EmfMetamodelBindingTest` and `RubricMetamodelBindingTest` each assert presence and one true
feature name — the coverage the shared contract structurally cannot give, placed where it can be given.

### Falsified

| row | injection | outcome |
| --- | --- | --- |
| `rubric-containment-reads-feature-maps` | iterate an empty member list | red, naming the unowned mixed content |

Re-aimed once. The first form replaced `if (feature instanceof FeatureMap map)` with `if (false)`, which unbinds
the pattern variable and **does not compile** — the replay reported `NO-RUN`, not a falsification. A row that
cannot build proves nothing, and `NO-RUN` is the tool saying so rather than a red it could be mistaken for.

Two more injections were run by hand and not taken as rows: dropping the wildcard clause (red on its own
assertion), and the two re-addressed Ecore rows, which were replayed rather than added. 328 rows.

### What this does not say

- **Still nothing installs a policy automatically.** The seam is now complete end to end — a binding answers,
  `ConflictSurface.withContainment` and `ControllerSyncGateway.withContainment` accept — and no `src/main` joins
  the two. The join is one line at a call site that holds both a binding and a gateway, and there is no such call
  site yet; `WorkspaceActions.bindingFor` is the obvious place to put one.
- **`conflictPolicy` is in exactly the same position**, and has been since it was added: no production caller
  reads it either, only the TCK and the bindings themselves. So this is parity with its sibling rather than a new
  kind of debt — worth stating because "the binding contributes it" reads like "the system uses it" and does not
  mean that for either method.
- **The move is a source move, not a behaviour change.** `TesseraPartitioningStrategy` derives the same policy
  from the same scan; only the import changed.

## 2026-09-15 — The containment join, and the signature the join corrected

`WorkspaceActions.installContainment(client, projectId, gateway)` resolves the project's binding, takes its
containment policy, and installs it on the gateway's conflict surface. The capability stops being available and
starts being reachable.

### The seam had both ends and no middle, for the third time

`MetamodelBinding.containmentPolicy()` knew which features own their children. `ControllerSyncGateway.withContainment`
knew what to do with a policy. Nothing connected them. That is word for word the situation `withPreCommitValidator`
was written for, and the remedy is its sibling — both now take what a metamodel contributes, one a `ModelValidator`
and one a `ContainmentPolicy`, and both are reached through `WorkspaceActions`.

Best-effort at every step, like the rest of that class: no recorded metamodel id, no definition on the server, no
binding family on the classpath, or a family that cannot answer by feature name, and the gateway is returned
unchanged. An un-installed policy means containment goes **unchecked**, never asserted flat.

### Writing the join corrected the signature it was written against

`containmentPolicy` took an `M model` yesterday, for parity with `conflictPolicy(M)`. The join is the first caller
holding a `MetamodelBinding<?>` rather than a typed one, and it would have had to pass `null` — down a path **no
implementation uses and no test covered**: both conformance tests supply a real model, so `containmentPolicy(null)`
was untested everywhere.

The parity was wrong on inspection. Ordering is not always in the schema — the JSON-LD binding reads it from the
document's own `@list` usage — so `conflictPolicy` genuinely needs an instance. Containment always is: EMF reads
`isContainment()`, Rubric reads its declarations, and a family with no schema answers empty rather than inferring
from data. So the method is now **no-arg**, which removes the null entirely rather than documenting it. A signature
is easier to change the day after than the year after, and the caller that would have suffered it is the one that
found it.

### The shape the end-to-end test drives

Move-vs-move over a real HTTP server: publish a `rubric-json` metamodel declaring `chapters` as containment, share,
check out, reparent one chapter into book A locally while another commit puts it into book B. The adds land on
**different owner elements**, so the pairwise detector never pairs them and the merge grades **zero** decisions —
and the inbox reports `element ch1 is contained 2 times`.

The first cut of that test got `3`, not 2, and the reason is worth keeping: it checked out *head* after the other
commit had landed, so the workspace already held that add and the merge applied it a second time. The test was
measuring its own setup. Checking out before the incoming commit is what makes local and incoming actually
disjoint — a mistake that would have been invisible if the assertion had been "contains a warning" rather than a
count.

The negative control is the same project and the same conflict through a gateway nobody installed a policy on, and
it must report nothing. Without it an inbox that warned indiscriminately would satisfy the positive assertion on
its own.

### Falsified

| row | injection | outcome |
| --- | --- | --- |
| `containment-join-reaches-the-inbox` | the join resolves nothing | red, warnings empty |

329 rows. The row earns its seconds on the manifest's own criterion twice over: the failure is **silent** — a soft
warning that stops being emitted is one nobody notices the absence of — and it spans four layers a refactor could
cut anywhere, client → binding → gateway → surface, which is the "seam several callers reach by different routes"
the header says buys the most.

Reactor green. No bundle rebuild: nothing under `repository-core` or `repository-client/src` changed.

### What this does not say

- **Nothing in this tree calls `installContainment` in production.** The kit ships no consumer that builds a
  gateway and wants containment reporting; the workbench handlers build gateways and have not been given the call.
  That is the same status `shareLocal`'s binding overload documents for itself — a seam for a consumer outside
  this tree, kept honest by an end-to-end test that drives it exactly as such a consumer would. Said plainly
  because a method with no production caller is usually a wire someone forgot, and the only way to tell the two
  apart is whether anyone wrote down which it is.
- **The server side is still untouched.** `SoftConflictService` takes an `IntegrityChecker` and nothing in
  `src/main` builds one for it. This join is client-side only.
- **`conflictPolicy` still has no consumer at all** — not even a join like this one. It is now the odd one out
  rather than the precedent, which is a better state for it to be in but is not a fix.

## 2026-09-15 — The workbench calls the join, and the trap that made it a shared opener

Commit, Sync and Update now take their gateway from `OpenedProject.open`, which opens the space and installs the
project metamodel's containment policy in one background step. The containment chain has a production caller.

### The third line had a trap in it

All three handlers had the same two lines — open the space off the display thread, then build a gateway on it — so
the join looked like the same third line three times. It is not, because **`installContainment` goes to the
server**: it reads the recorded metamodel id and fetches the definition, two or three round trips.

Every one of those handlers already carries a comment about keeping exactly that off the display thread —
*"opening a project space materializes its whole model snapshot"*, *"preview() is a server round trip"* — and every
one of them built its gateway **on** the display thread, because building a gateway used to be free. Adding the
join where the gateway was built would have put a network fetch behind a frozen UI, in the one file that already
explains why not to. So the open and the resolve happen together inside the progress step the handler was already
showing: same single "Opening …" dialog, now covering the whole preparation rather than half of it.

### The wiring is a source assertion, and that is stated rather than hidden

The RCP bundle builds only under the `tycho` profile and its tests drive a real workbench under `xvfb-run`, so the
reactor cannot execute a handler. The SWTBot tier can — `ServerCommitScenarioTest` drives Commit end to end — but
it asserts that the commit **succeeds**, not what its gateway was configured with. Measured, not assumed:
**deleting the join from `OpenedProject` leaves all 93 of those tests green.**

So `WorkbenchGatewaysCarryTheMetamodelsContainmentTest` holds it by reading the sources, in the reactor, three
ways: the opener calls `installContainment`, each of the three handlers goes through the opener, and **no** file
under `handlers/` constructs a `ControllerSyncGateway` directly. The third is the one that catches a *new* action
rather than a changed one — a fourth sync handler written tomorrow, the old way, gets a gateway that silently
checks nothing. That is invisible in every other way, because a soft warning that is never emitted looks exactly
like a model with nothing wrong.

This is the same posture PROD-06's drain-wiring link is recorded under — *"held by a source assertion because no
effect test can reach it"* — and it is a weaker claim than an effect test, written as one. That the path *works* is
`RubricContainmentReachesTheInboxOverHttpTest`'s job, over HTTP, in a module that can run it.

### Falsified

| row | injection | outcome |
| --- | --- | --- |
| `workbench-gateways-carry-containment` | the opener installs nothing | red, naming the missing call |

A second injection — putting `new ControllerSyncGateway(...)` back in `CommitHandler` — fails two of the three
clauses and was verified by hand rather than taken as a row: it is the same defect through a second door, and one
row per defect is the budget rule. 330 rows.

### Fixed in passing: the verification map's RCP counts

The map published **76 tests / 39 classes** for this tier. It runs **93 tests / 48 classes** — 6 + 84 + 3 across
`samples.extlibrary.tests`, `workbench.tests` and `minimal.tests`. I added no RCP tests, so the drift predates this
change; the row was simply never updated as the tier grew. Corrected in both places it appears, with the SWTBot
subset (84) named where the prose says "SWTBot tests", since that is a different set from the tier total.

**The timing was deliberately left alone.** My run measured 2 m 20 s, the row says 2 m 49 s "from clean", and mine
was warm — the target platform was already installed. Replacing one with the other would assert a speed-up across
two different measurements on a machine that is not a controlled variable, which is the rule this repository keeps
for exactly this reason. The counts are facts about the tier; the timing is a fact about a run.

### What this does not say

- **The RCP tier is not one of the six gates.** `rcp-resolve` runs on pull requests and manual dispatch, not on
  push, which the map already records as the one remaining trigger gap. So this wiring is verified locally and by
  the reactor's source scan, and will not be re-verified on every push the way the rest of this branch is.
- **Nothing asserts the warning reaches a user.** The handlers build a gateway that checks containment; whether the
  Merge Wizard or the Update dialog *shows* a soft warning, and how, is untouched here. `UpdateHandler` passes the
  inbox to `MergeDescriptions.forInbox`, so the string goes somewhere — that it is legible to a person is not a
  claim this makes.
- **The other gateway builders are untouched.** `AutoUpdateManager` and `VellumCli` construct their own; the CLI
  only checks projects out, and `AutoUpdateManager` hands its gateway to `AutoUpdater` and never calls
  `conflicts()` — so neither has an inbox for a policy to affect. Neither was given the call, and neither is
  covered by the scan, which is scoped to `handlers/`.

## 2026-09-15 — The move is one operation, and the decision it buys had to be made to stick

`ReparentOperation` names a move between containers as a single operation. `ConcurrentReparentIsNotGradedTest` —
written to fail when this landed, and carrying the instruction to replace the record with the guarantee — is now
`ConcurrentReparentIsGradedTest`.

### The defect was never in the detector's rule

A reparent used to be two operations: remove the child from the old parent's list, add it to the new parent's.
`FineGrainedConflictStrategy` pairs two feature operations when they name the same element **and** the same
feature, and the two adds name two different owners. So two actors moving one child to two different parents
produced four operations with **no element both sides edit**. Set-union applied each add to its own owner and the
child ended up in both parents; `SingleContainerConstraint` could see the resulting state, and nothing could see
the conflict.

The temptation is to widen the detector. The fix is to give the move a key: `modelElementId()` answers with the
**child**, not with either parent, and two reparents of one child then pair on the rule that already existed. No
new pairing axis, no second index, no change to `ConflictDetector`.

That narrowing is a lie to exactly one reader and the truth to every other, so `involvedModelElements()` and
`involvedFeatures()` are both overridden to name all three elements and both written features. A blast radius or a
rejection closure that saw only the child would reason about a move as though one element were involved.

### The part that did not work the first time

With the detector branch in, the merge graded **one** decision and `PreferLocalPolicy` accepted the local side —
and the merged state had the child in the container the **rejected** side chose. Worse than the gap it replaced: a
human was asked, and their answer was dropped.

Every other kept operation overwrites the incoming side where they contend. A single-reference set writes its
target whatever the incoming set wrote; a multi-valued add adds. A reparent cannot, because *it names the container
it is leaving*. After the incoming span moved the child to a third parent, the kept local reparent still said "take
it out of `old`", the child was not there, and `apply` did nothing — which is the right tolerance for an operation
replayed against a state that moved on, and the wrong outcome for an accepted decision.

So `Merger` rebases a kept reparent onto where the incoming span actually left the child, and the rewritten
operation (`theirs → mine` rather than `old → mine`) is what the merged package records.

**The alternative was to scan the workspace for the child, and it would have been wrong.** A plain, non-containment
reference to the child is indistinguishable from the list that holds it, and `Merger` has no `ContainmentPolicy` to
tell them apart — the same four-edge-kinds trap this branch has now hit three times, arriving by a fourth door. The
incoming span is *exact*: an incoming `ReparentOperation` says precisely where it put the child, by construction.
This is the same shape as `deletedByIncoming`, which is already computed from what the incoming span did rather
than from what the state looks like afterwards.

Index correctness stayed in `MergeRerecord`, where the other index corrections live: the Merger supplies the fact
about the incoming span, `MergeRerecord` makes the recorded indices equal what the workspace holds so the package
is cleanly invertible.

### The legacy form still behaves the old way, and the test says so

The fix is in the operation, not in the merge, so a history already recorded as remove-plus-add is unchanged —
`theTwoOperationFormIsStillUngraded` keeps the old record's assertions verbatim, including `contained 2 times`. It
is there so the guarantee above is not read as a claim about commits already in a repository. Migrating those is a
separate question, and this does not answer it.

### The fourth instance of the word "all"

`ReparentOperation` is the twelfth family `WireCodec` encodes, and **no tier generates one**. Every sentence saying
*all eleven operation families the engine encodes* silently became a breadth claim over 11 of 12, in the same shape
as the word *six* the browser-tiers note already records twice.

Nothing went red, and nothing could have: a coverage assertion compares a run against a declared list, and both
numbers were still eleven. The rename to `GENERATED_FAMILIES` / `DRIVEN_FAMILIES` did work as designed — neither
*constant* became a lie, only the prose around them, which is the cheap half. So engine-soak's denominator is no
longer written down: `ENCODED_FAMILIES` is read off `WireCodec.decodeOp`'s switch, the closed set of tags the
engine can decode, and the summary line now prints `11 of 12` — a fraction the codec controls, which turns into
`11 of 13` on the next run with nobody having to remember.

> A coverage list can only tell you the workload narrowed. Whether the *engine* widened underneath it is a
> different question, and it needs a number from somewhere the workload does not control.

The scan throws rather than guesses, and cross-checks that every family the generator emits is one the codec
decodes — a scan that silently found nothing would report `0` and make the fraction meaningless the same quiet way.

### Falsified

| row | injection | outcome |
| --- | --- | --- |
| `two-reparents-of-one-child-are-graded` | the detector's reparent branch deleted | red, the merge grades nothing |
| `an-accepted-reparent-survives-the-incoming-move` | the Merger's rebase made unconditional | red, the accepted side loses |

Two rows and not five. 332 rows, 68 minutes against the 71-minute ceiling. The recorder verb, the operation's
apply/reverse and the wire round-trip are all held by tests whose assertions name the defect directly over a
subject nothing is moving, which is the case the manifest header says a row mostly buys reassurance for. The two
above are both seams: one is the pairing rule several operation kinds reach, the other is a rebase whose failure is
**silent** — a graded decision whose resolution quietly does not happen looks, from the outside, exactly like a
merge that went fine.

### What this does not say

- **No recorder in production emits one.** `ApiChangeRecorder.reparent` exists and is tested; the EMF
  `NotificationTranslator`, the JSON-LD editor and the browser client all still record a move as remove-plus-add.
  Until one of them changes, the graded path is reachable by API and by nothing a user does.
- **The torture generators do not emit reparents**, in Java or in JS. Widening them means teaching a generator to
  pick a second container and hold the containment forest's invariants across the move — a workload change, not a
  list entry. Named in the tiers note as owed rather than done.
- **Nothing migrates existing two-operation histories**, and the merge cannot: the shape has no shared key, so no
  detector work can give it one.
- **Reparent is not in `OpKind`**, so `HessianTortureTest`'s every-kind-crosses-the-wire case does not cover it.
  Its wire round trip is covered by `WireCodecTest`, `RepositoryHttpTransportTest` and `ReparentOperationTest`
  instead — three codecs, no torture.

## 2026-09-15 — An EMF drag becomes a reparent, and EMF already knew the answer

`NotificationTranslator` records a containment move as one `ReparentOperation`. The operation added earlier today
has its first production emitter, so the graded move-vs-move path is now reachable by a user dragging a node
rather than only by an API call.

### What it recorded before, which nothing was failing on

Four operations — and the middle two are the story:

```
MultiRef(old.parts, remove [child] @1)
Delete(child)
Create(child)
MultiRef(new.parts, add [child] @0)
```

It replays to the right state. But a move was indistinguishable in the history from **destroying an element and
making a new one with the same id**, and the two multi-reference ops sat on two different owners — the exact shape
the detector cannot pair. A two-element `addAll` cost eight operations. Measured, not recalled: this is the probe
output, not a reconstruction.

### The discriminator is EMF's own state, and that was measured before it was designed

The design question was how a translator that sees one notification at a time can know that a REMOVE is half of a
move. The answer needed no look-ahead at all: **by the time a containment REMOVE is delivered, EMF has already
attached the object to its new parent.** So `eContainer()` names the destination, and is `null` for a genuine
removal.

Probed across four shapes before a line was written, because a wrong guess here is a wrong history:

| shape | at REMOVE time, `child.eContainer()` |
| --- | --- |
| cross-parent move | the new parent, via the new feature |
| move to another containment feature on the *same* parent | the same parent, via the *other* feature |
| two-element `addAll` | REMOVE_MANY then ADD_MANY; both values already re-parented |
| `EcoreUtil.remove` | `null` |

The reparent is therefore emitted from the REMOVE, and is correct **whether or not the ADD ever arrives** — it was
read off the model's real state rather than inferred from a notification that had not happened yet.

### The one piece of state, and why it is one notification deep

An ADD is indistinguishable from a genuine create: `eContainer()` is the new owner either way. So the ADD that
follows has to be swallowed, and that needs a marker. It lives for exactly one notification — cleared unless the
next notification is a containment ADD — which the measured adjacency licenses. A marker that outlived its
notification could swallow a later, genuine re-add of the same child into the same feature.

### Falsified, and what the second injection revealed

| row | injection | outcome |
| --- | --- | --- |
| `emf-move-is-recorded-as-a-reparent` | `eContainer()` forced to null | red, four operations again |
| `emf-reparent-swallows-its-paired-add` | the marker never matches | red, **the child listed twice in the new parent** |

The second is why it got a row rather than a hand-check. Losing the swallow does not merely add a stray operation:
it replays to a **duplicate containment listing** — the corruption `SingleContainerConstraint` exists to report.
Two rows on one seam is more than the budget rule usually allows, and the argument for it is that the two halves
have different failure modes and the seam is reached by three recorders (`NotificationChangeRecorder`,
`CommandStackChangeRecorder`, `TransactionalChangeRecorder`) by different routes. 334 rows, 68.4 minutes against
the 71-minute ceiling.

### Nothing else in the suite had ever moved an EMF element between parents

The full reactor went green without one existing test being touched, which is a suspicious result rather than a
reassuring one. Measured: reverting the discriminator to the old behaviour fails **only the three new tests, out
of 243** in `repository-clientkit-emf` and `repository-integration-tests`.

So the old four-operation shape was never asserted anywhere — it was what the code happened to do, not what any
test said it should do. **A behaviour with no test is free to change and free to regress, and both look the same
from the outside.** That is now closed in one direction: eight tests, including the negative controls that carry
the weight.

### What this does not say

- **The negative controls are the claim.** A plain removal still deletes, a plain create still creates, a
  cross-reference move is still two link edits, and a reorder within one feature is still `MReferenceMoveOperation`
  — EMF reports it as MOVE, so it never reaches this path at all. Without these, "records a reparent" would be
  satisfied by a translator that called everything a reparent.
- **Moves to and from a resource root are untouched.** The probe showed `resource.getContents().add(child)` fires
  an ADD on the Resource with no REMOVE on the old container, and `eContainer()` still naming the old parent at
  that moment. `ReparentOperation` cannot describe a resource as a container, so that path keeps the create/delete
  shape it had. Recorded because it is a real hole, not because it was considered and dismissed.
- **The JSON-LD editor and the browser client still record remove-plus-add.** This closes the EMF door only.
- **Nothing generates reparents in either torture harness**, so the widened emitter does not widen the soak. The
  `11 of 12` fraction engine-soak prints is unchanged by this commit.
