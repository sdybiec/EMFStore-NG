# Testing the apparatus

[Proving a test earns its place](proving-a-test-earns-its-place.md) asks one question: *what evidence do we have
that this test would notice the defect it claims to cover?* This note asks the question one layer out.

**The instruments that answer it are themselves untested code.** The falsification harness, the scans that decide
which tests deserve a probe, the guards that read the docs, the freshness gates, the CI commands that invoke all of
it — none of them has a test. Each is a program whose output is a verdict about correctness, and a wrong verdict
from an instrument looks exactly like a right one.

That is not a hypothetical. Across the audit recorded in the [ledger](design-note-audit-ledger.md), **the apparatus
produced more wrong answers than the tests it was auditing did.** Every one of them was silent: a green, a clean
summary line, or a number that had gone down.

## 1. The evidence

Grouped by failure class rather than by instance, because the classes recur and the instances do not:

| Class | What it looked like | Instances |
| --- | --- | --- |
| **The experiment did not run** | falsification reports "not caught" | harness swallowed a failed `mvn install` and tested the previously installed jar; `cp -p` restored an older mtime so an incremental build kept the injected class; a patch script's occurrence count was wrong and nothing was modified |
| **The experiment ran somewhere else** | falsification reports "not caught", or a red that proves nothing | injection landed downstream of the assertion it targeted, so nine probes came back green; injection landed in a method with no callers; a the multi-process tier injection tripped the production single-writer lock before reaching its clause |
| **The instrument counted the wrong corpus** | a confident number | Tycho `.tests/` bundles scored as production code (108 candidates, 86 in one module); 58 files that assert nothing counted in a denominator; `AutoCloseable` counted as a seam; the header `"Retry-After"` counted as a reference to `Retry` |
| **The control was never installed** | a green unit test over an absent behaviour | `requireServable` documented as called and called by nothing; seven more found the same way, across rows marked done — a schema migrator that migrates nothing, a SIEM shipper with no caller, a WORM audit log that is never the audit log |
| **The instrument consumed its own output** | the number quietly falls | prose counted as call sites; the ledger counted as documentation; javadoc counted as call sites; a guard flagged the comment written to explain it |
| **The criterion was undecidable** | a real number answering a different question | criterion 5 silently proxied, firing on 63% instead of 33% |
| **The invocation could not work** | a job that exists and never runs | a CI command passing a property Surefire ignores; four runners in no workflow; two tools with a hard-coded checkout path |
| **The guard read the state it guarded** | the defect moves the goalposts | an anti-vacuity floor computed as `SOAK ? 43 : 34` |

Two things stand out. The first is that **none of these is a logic error in an assertion** — the kind of defect
testing discipline is usually aimed at. They are errors in *what was measured*, *whether it ran*, and *whether it
could be reached*. The second is that all of them were found by running something and comparing, never by reading.

## 2. The principles

### 2.1 An instrument that has not been falsified is a claim, not a measurement

The [sibling note](proving-a-test-earns-its-place.md) states that a guard is not in service until it has failed on
purpose. That rule stops at the guard. Extend it: **the falsifier, the scan and the gate are each subject to their
own rule.**

Concretely, an instrument earns trust the same way a test does — break the thing it measures, watch the number
move the right way, restore. The [dead-API sweep](tools/dead-public-api.py) needed four such corrections before its
output was worth reading, and each was invisible in its summary line.

### 2.2 A negative result requires a positive control in the same run

**"Not caught" and "the experiment was broken" are the same output.** Three of the classes in §1 produce it.

The operational form: before any falsification run is allowed to report, it injects a defect *known* to be
detectable and confirms the red. If the canary is not caught, the run aborts rather than reporting — because at
that moment the apparatus has demonstrated it cannot produce a red at all, which is the only circumstance under
which its greens are worthless.

This repository already does this correctly in exactly one place: the engine-soak harness's ddmin shrinker
carries a fault-injection self-test. It is the right pattern, and §3.2 has since replicated it in the falsification
runner.

**The rule keeps earning itself.** The three falsifications written to check §3.4's guard were run with
`-Dtest=<methodName>`, which Surefire matches against class names: nothing ran, and
`-Dsurefire.failIfNoSpecifiedTests=false` — the flag §2.4 is about — turned that into a clean exit 0. Three
"falsifications" printed no failure and proved nothing. What caught it was refusing a silent result: the probe
should have printed a red and printed nothing at all, so the next step was to ask whether the run had happened,
which it had not. **The tell is not that a check failed; it is that a check said nothing.**

### 2.3 Reachability is a property no component test can observe

A unit test constructs its own subject. It is therefore green whether or not the shipped system ever reaches that
subject — **the passing test and the unreachable component are the same observation.**

Four instances here: `ResidencyRegistry` had a passing unit test through every month `requireServable` was called
by nothing; the `/blobs` capability was tested and unroutable; `VellumEmfEditingSession.revertToBase` had neither
caller nor test; `HistoryBrowserView.isElementScoped` documented itself as gating an action it did not gate.

The consequence is a distinct *kind* of test, not a stricter version of an existing one: one that enters through
the production composition root. [`SecuredResidencyEnforcementTest`](../../repository-server/src/test/java/com/humanfactor/emf/repository/server/SecuredResidencyEnforcementTest.java)
is deliberately written against `SecuredRepositoryService` rather than against the registry, because the defect was
never in the registry. Nothing currently *requires* the next control to have one.

### 2.4 The invocation is part of the test

A gate is unreachable if the command, profile, environment variable or workflow that runs it does not run it.

The sharpest case: the `postgres-dialect` job in `supply-chain.yml` (now the `postgres` job of [`ci.yml`](../../.github/workflows/ci.yml))
provisions a real PostgreSQL 16 service, sets `POSTGRES_URL`, and could not work — its `mvn` line passed a
property Surefire 3 ignores, so with `-am` the reactor failed on the first module with no matching test, before
reaching the test the job exists to run. The gate had been documented as the only check on dialect-sensitive SQL,
then given a CI job, and still never ran.

**A wrong flag is silent in exactly the way a missing call site is**: nothing reports it, and the job's presence
reads as coverage. This is §2.3's defect class one layer further out — not in the code, but in the command meant
to invoke it. It was found by running the workflow's command verbatim rather than reading it, and the first thing
that came back was Surefire naming the property it actually wanted. **The tool had been reporting the defect all
along, to nobody.**

### 2.5 A detector must not consume its own reports

Separate what the system *is* — code, configuration, wiring — from what is *written about* the system — prose,
comments, this file. An instrument that mixes them has no fixed point: its output changes as its findings are
written up, in the direction that makes the findings disappear.

Four instances, one detector:

- `.md` files counted in the same corpus as source, so a `residency.requireServable(…)` sample in `governance.md`
  — the very line documenting the unwired control — kept it off the candidate list. The sweep surfaced a
  neighbouring method instead, and only reading the class from there found it.
- With docs demoted to a reported flag, the ledger dominated *that*: seven of the first nine "documented"
  candidates were flagged only by the ledger's own triage table.
- Comments counted as call sites, so `{@code foo()}` in any javadoc scored as a call — and javadoc naming methods
  is everywhere, meaning the sweep had been under-reporting across the whole tree.
- A guard written to catch a bad CI flag failed on the workflow comment explaining that flag.

**The corollary is as important as the rule: a repository has to stay able to document its own findings.** A
detector that punishes writing them down will get them un-written. Skip prose, do not skip the finding.

### 2.6 When an instrument changes, diff the set — never the count

The dead-API sweep went from 25 candidates to 21 and that looked like progress. The set difference showed two
restored, one *wrongly lost*, and the wrongly-lost one was the entire finding: a regex meant to blank comments was
eating real declarations, because an apostrophe in an English comment opened an unbounded char-literal match.

A second correction came out of the same A/B: with comments blanked, a crude "interface member" skip stopped being
terminated early by a stray `}` inside a javadoc and began swallowing a method on a class *nested inside* an
interface. It had been correct only by accident.

**A count is a scalar summary of a set, and only the set says what moved.**

### 2.7 Fixes are falsified, not only the defects they fix

Every other entry in the ledger falsifies behaviour that predates its fix. One falsified the fix — and the fix is
what failed. Wiring an `enabledWhen` onto the History Browser's clear action included an
`IEvaluationService.requestEvaluation` call with a javadoc explaining why the gate would otherwise go stale.
Deleting the call left the test green: the command is contributed only to a context menu, and Eclipse rebuilds
those on every show.

The call was inert and its javadoc said otherwise — **the exact defect that commit existed to fix, introduced by
the fix for it.** New code is not exempt because it is new; it is at higher risk because nobody has watched it fail
yet.

### 2.8 Skips and staleness are results, not absences

A skipped test reads as a passing one in a summary line. `Tests run: 749 … Skipped: 24` is a green build and 24
unanswered questions, and nothing distinguishes "gated on cost" from "gated on a capability this machine lacks"
from "quietly broken".

Staleness is the same failure in time rather than in count: a green about a tree that no longer exists. The
browser e2e harness is the model for handling it — asked to run against artifacts older than their sources, it
**refuses and names the newer file** rather than reporting a green. That refusal caught real drift during this
audit, when `ServerLauncher.java` had moved and the built server dist had not.

## 3. What formalizing this would look like

Roughly in value-per-cost order. §3.1–§3.4 are built, as each heading says; §3.5 and §3.6 are not, as described here.

### 3.1 A falsification manifest — **built**

The ledger is over five thousand lines of prose and was the system of record for what has been proven able to
fail. That does not scale, is not queryable, and — as §2.5 shows — feeds back into the instruments.

[`falsification-manifest.tsv`](falsification-manifest.tsv) is the replayable part as data: one row per proven
falsification, giving the subject test, its module, the file, the `anchor` to replace, the `replacement`, and
**`expect` — the failure signature the run must produce.** [`tools/replay-falsifications.py`](tools/replay-falsifications.py)
injects each and requires a red naming that signature; a red that does not name it is reported as
`WRONG-REASON`, a third outcome rather than a pass, because a test can fail for the wrong reason and look like it
worked. Six rows today, all six reproduced.

**The open question was durability, and the answer is not to make anchors immortal.** Nothing can: an injection
expressed against source goes stale when the source moves. What makes it workable is that the decay is *cheaply
decidable* — an anchor either still occurs exactly once in its file or it does not, in milliseconds, without
compiling or running anything. [`FalsificationManifestTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/docs/FalsificationManifestTest.java)
asks that on every build. So **integrity is continuous and cheap; reproduction is periodic and expensive**, and a
row rots loudly the day the code moves rather than silently until someone next runs a replay.

Anchors match as substrings, and probing showed what that does and does not detect. Renaming the anchored call
takes the count to zero and fails the build naming the row. Appending a comment to the line, or *increasing* its
indentation, does not — and should not: the row is still replayable and still injects the same defect. Two of the
first three falsification attempts here were invalid for exactly that reason, changing something that did not
invalidate the row; the guard was right both times and the probe was wrong.

**The driver is Python because the first one was bash and misread the file.** Tab is IFS whitespace, so
`read -r` collapses a run of tabs and an empty field is impossible — the one row with an empty `replacement` (a
deletion) had every later column shifted left, `expect` became the date, and the run reported `NO-RUN` for a row
that reproduces perfectly by hand. A silent misparse producing a wrong verdict about a test: §1's first row,
inside the tool built to catch §1's first row. `str.split("\t")` does not collapse, so the trap is gone rather
than guarded against.

### 3.2 A canary in the falsification runner — **built**

§2.2, mechanised in [`tools/falsify.sh`](tools/falsify.sh). When an injection is *not* caught, the harness
patches the same production file with a deliberate syntax error and re-runs the same build and test path. That run
must fail. If it does, an edit to that file demonstrably reaches that run and the not-caught verdict is about the
test. If it does not, the verdict is **INCONCLUSIVE** — never "NOT CAUGHT".

The canary is semantics-free on purpose: it asserts nothing about the subject, only that an edit reaches the run,
which is the single property all three "experiment did not run" rows in §1 violated. It runs only on the
not-caught path, which is where §2.2 requires it and where it is free — a red needs no positive control, and a
syntax error fails a build fast.

Four cases were run to check that it discriminates rather than merely refuses:

| Case | Verdict | Exit |
| --- | --- | --- |
| A defect `SecuredResidencyEnforcementTest` catches | caught; canary not run | 0 |
| A defect it does not cover, same module | NOT CAUGHT, canary verified | 5 |
| Same defect, production file in a module the run never rebuilds | **INCONCLUSIVE** | 6 |
| The same again with the install module supplied | NOT CAUGHT, canary verified | 5 |

The third row is the one worth having. Before the canary, that invocation printed *"NOT CAUGHT — the sole check
did not notice the defect"*: a false finding about a test, produced by a harness that had never compiled the file
it patched. Rows three and four are the same file and the same test, separated only by whether the run rebuilds
the production module — which is what makes the canary a discriminator rather than a blanket refusal.

It also named a failure mode that had none before: **invoking the harness with a production file in a module the
test run does not rebuild**, where nothing could ever be falsified. That is §2.4 inside the apparatus — an
invocation that cannot do what it is for.

### 3.3 A reachability tier — **built**

[`ProductionControlReachabilityTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/docs/ProductionControlReachabilityTest.java)
enforces the rule the residency finding produced — *a row that cannot name a production call site is describing a
component, not a behaviour*. For every `### PROD-nn` section of the
[production-readiness checklist](production-readiness-checklist.md), the classes its `Refs` line cites that resolve
to a `src/main` Java class must be named, **as code**, by at least one other production file.

Three things do not count as naming, and each was forced by a false result rather than reasoned in advance:

- **Comments.** Every one of the five classes the check found beyond its first measurement was mentioned in
  production files *only* from a sibling's javadoc — `{@link CircuitBreaker}`, `{@link SchemaMigrator}`. Prose
  describing a wire is the evidence *for* the defect, the same inversion the dead-API sweep made with `.md` files.
- **String literals.** `Retry` passed until literals were blanked, on the strength of the HTTP header
  `"Retry-After"` — a coincidence of spelling, found by diffing the result sets across the change.
- **Imports.** An import satisfies a `{@link}` as readily as a call.

**The fire rate was measured before the rule was trusted, and this time it survived**: 12 of 52 checklist-cited
production classes are isolated, 23%. That is a finding rate. The comparison worth keeping is §3.4's first
measurement — 55%, which was two instrument bugs wearing the costume of a result.

#### What it found

Seven of the twelve are the residency defect repeating. A control was written, a unit test constructed it directly
and passed, a checklist row cited both and was ticked, and the shipped server never installs it:

| Control | Row | The claim the code does not support |
| --- | --- | --- |
| `SchemaMigrator` | PROD-02 | "the single source of truth … replacing the per-store `CREATE TABLE IF NOT EXISTS`" — fourteen `Jdbc*` stores still issue their own DDL, nothing calls `migrate()`, and the `schema_migrations` ledger is written by no one but the migrator itself |
| `SecurityEventShipper` | PROD-08 | "security events shipped to a SIEM". Its own javadoc says *"Wire it where those events originate"* — an instruction, not a description |
| `RetentionExecutor` | PROD-09/16 | an archive-then-delete executor with a retention floor; nothing constructs or schedules it, so no version is ever pruned |
| `CampaignRunner` | PROD-11 | campaign orchestration; the admin API reads and cancels jobs, nothing runs one |
| `Retry`, `CircuitBreaker` | PROD-12 | "retry/backoff + circuit-breakers on DB and keyring/HSM calls" — no such call is wrapped |
| `WormAuditLog` | PROD-16 | a tamper-evident audit trail; the launcher wires `JdbcAuditLog` or `InMemoryAuditLog` |
| `AdminCli` | PROD-18 | "CLI over the admin API" — no `main`, no caller |

The other five are isolated *on purpose* and stay that way: `RecordingTracer` and `InMemoryArchiveSink` are seam
reference implementations, `FaultInjectingPersistenceProvider` is the chaos instrument, and `EscrowRecoveryAgent`
is the custodian tool a server reaching it would defeat.

#### Why the list is pinned rather than filtered

Both kinds are enumerated in the test with the claim each does or does not contradict, and the assertion is **set
equality**. A new isolated class fails the day it is written. Paying a debt *also* fails, forcing the entry's
removal, so the list can only shrink — it cannot become the place findings go to be forgotten, which is exactly
what the audit ledger's triage table did to the dead-API sweep (§2.5). `BY_DESIGN` and `UNWIRED` are separate
kinds for the same reason: collapsing them into one "excluded" list is how a finding becomes an exemption. A
second test caps the `UNWIRED` count at its high-water mark, and a third requires every entry to carry a reason
long enough to be one, naming its PROD row.

Falsified three ways, two of them recorded in the [manifest](falsification-manifest.tsv). Dropping `WormAuditLog`
from the pinned list reports *"WormAuditLog (PROD-16) is cited as evidence for a done row and is named by no other
production file"*; actually wiring it into `ServerLauncher` reports *"WormAuditLog is now reached by the production
tree"*. The third is a **positive control on the comment rule** rather than a red: adding a javadoc
`{@link WormAuditLog}` to a production file leaves the guard green, which is what proves the blanking is
load-bearing and not decorative. A fourth falsification was unplanned — the ratchet failed on its first run
because the high-water mark had been written as 7 against a list of 8.

**What it decides is non-isolation, not reachability from `main`.** A class two other unreached classes talk to
passes. That limit is written into the test's own javadoc rather than left implied, because a check whose limits
are unwritten gets trusted past them.

#### The debt was paid, and the second half got built with it

All seven rows were wired into `ServerLauncher`, and
[`WiredProductionControlsTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/launch/WiredProductionControlsTest.java)
is §3.3's second half for those controls: sixteen tests that boot a node and look for each control's *effect*,
never constructing a control themselves. Every one was falsified by deleting its wire from the launcher — eight
manifest rows, sixteen of sixteen replaying.

The wiring pass is the strongest available evidence for the tier, because **installing a control is what finds
out whether it works**:

- **`CircuitBreaker.call` held the object's monitor across the guarded action.** Wiring it to connection
  acquisition would have let exactly one thread reach the database at a time. The class was correct for its
  unit test, which is single-threaded, and wrong for the only use it exists to have. Nothing short of a caller
  could have surfaced that.
- **The retention wire pruned nothing and said it had.** `RetentionExecutor.execute` takes one branch and
  resolves it through `store.branch(projectId, name)`, which answers null for a null name — so the first version
  of the wire audited a clean `retention-execute` having removed nothing. The reachability guard was satisfied;
  so was a test asserting the executor ran. Only an assertion on `pruned=` caught it.
- **The `ResilientDataSource` wrap missed the first store constructed.** `JdbcAclStore` is built one frame above
  the assembly the wrap lived in, so it drew from the raw pool while a comment two lines away said "every
  `Jdbc*` store draws from the guarded one". A boot-time transient-failure injection caught it; nothing
  structural would have, since the wrap was present and looked right.
- **The WORM test verified an empty chain.** `verifyIntegrity()` answers true when nothing has been sealed —
  correctly, and uselessly — so the test stayed green with the sealing wire deleted. It needed the chain's own
  length as a positive control (§2.2), which the API did not expose until this.

Two halves of two rows remain honestly unreachable, and the rows now say so: `SecurityEventShipper.onKeyUsage`
and the keyring side of PROD-12 have no source, because the launcher builds no keyring or cipher at all; and
PROD-09's cold storage is `ArchiveSink.DISCARD`, so a prune deletes without archiving. Naming those in the rows
is the point — the failure mode this tier exists for is a row that reads as done while a control it cites is not
installed.

**The tier's stated limit is not theoretical, and the same pass demonstrated it.** `TenantLifecycle` passed the
reachability check because `AdminControlApi` holds a field of that type, while the launcher never built one — so
PROD-10's tenant provision, suspend and crypto-shred were cited, tested, and unreachable. Non-isolation is not
reachability, and the general form of the second half is still unbuilt.

That row has since been wired too ([`CryptoShredTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/launch/CryptoShredTest.java)),
and doing so turned up a failure mode this note had not named:

### 2.9 A control can be unreachable because nothing underneath it works

PROD-10 could not be wired at all until a new keyring was built, because **every `TenantKeyring` in the
repository held its keys in a map**. That fails the two properties crypto-shred needs at once — a key must
survive a restart, or encryption at rest destroys the store by accident; and it must become unrecoverable on
demand, or delete is a status change. A map-backed keyring gives neither: a reboot erases every tenant, and a
shred lasts until the next one. Which is why encryption at rest had never been switched on, and why destroying a
key erased nothing: the store held plaintext.

None of that is visible to a reachability check, which asks who calls a class, not whether the class could do
its job if called. **Only attempting the installation finds it** — and what it finds is not a missing wire but a
seam that was never load-bearing. The instrument for this defect class is building the thing, and the cost of
not building it is that the row reads as done for as long as nobody tries.

The falsification of the fix makes the same point one level in. Six probes; the one that mattered came back
green, because a shredded tenant is unreadable for two independent reasons — the salt store refuses (an access
control) and the key cannot be computed (the erasure) — and the end-to-end test could not tell them apart.
Removing the salt from the derivation left it passing. **"Unreadable because the store said no" is not the claim
PROD-10 makes**, and separating the two needed a test at the level where they are separable.

### 2.10 …or because it is constructed in the wrong order

Building the keyring supplied the source PROD-08's key-usage signal had been missing, and the wire still emitted
nothing. `AuditingTenantKeyring` was constructed from the raw keyring and the security-event shipper, correctly,
two hundred lines *after* the encrypting codec that was supposed to use it — so the codec took the undecorated
keyring, the decorator sat on a branch no `seal` or `open` entered, and `onKeyUsage` never fired.

**Every check short of running the system agreed it was wired.** The class was referenced; the reference was in
production code, not a test or a comment; the composition root read correctly top to bottom. The reachability
guard was satisfied, and rightly so: it asks whether a control is *named* by the production tree, which this one
was. So this is a third failure mode beside the two above — not "nothing calls it", not "nothing underneath it
works", but **present, correct, and built too late to be used** — and it is the one that survives the most
scrutiny, because everything about it looks right except the line number.

Only a test that observes the control's *effect* finds it, which is the same instrument §3.3 already argues for
and a sharper argument for it. A test asserting the launcher constructs an `AuditingTenantKeyring` would have
passed throughout.

### 2.11 One component, two halves, different durability — and the dramatic half is the one that gets tested

`TenantLifecycle` shreds a tenant and suspends a tenant. The shred is durable: it destroys a salt row, and
`CryptoShredTest` proves across a restart that it stays destroyed. The suspension was a `ConcurrentHashMap`
field on the same object — lost on restart, invisible to every other node. Two halves of one lifecycle, one
guarantee each, and only one of them true.

**The correct half is what kept the gap out of sight.** Delete is the frightening operation, so it drew the
end-to-end test, the restart test, and the tombstone test; suspend is the mild one, so it drew a test that
suspends and asserts a refusal — in-process, on one node, immediately. That test is not weak. It is complete
about the claim it makes. It simply cannot make the *other* claim, because the two conditions under which the
field is wrong — a second node, and a restart — are conditions no test created. §2.3's reachability audit does
not help here either: the control is reachable, is called, and works. It is the *state* it works on that does
not last.

The generalisation is worth stating on its own, because it names where to look rather than what to fix: **when
one component makes two promises with different durability requirements, the test effort follows the alarming
promise and the quiet promise inherits its credibility.** So enumerate a component's guarantees separately and
ask of each one what topology would have to change for it to fail. Here the answer for suspend was "two nodes,
or one restart", and both were cheap; what was missing was the question.

There is a tell for this class, and it appeared: closing the gap *changed an existing assertion*.
`CryptoShredTest` asserted a shredded tenant came back `null` after a restart, which was true only because the
DELETED had been forgotten — the strong claim and a symptom of the weak one were entangled in a single green
test. Cases where fixing a defect makes an unrelated-looking test fail are worth reading as evidence about the
old test rather than as friction from the new code.

### 2.12 A control can be reached, exercised, and drilled against the wrong subject

The sharpest one, because every guard in §2.3, §2.9, §2.10 and §2.11 passes it.

PROD-05's ⚠️ P0 acceptance bullet is *"key/keyring backup + DR drilled end-to-end"*, cited to a test that does
exactly that: builds an encrypted store, loses the keyring, recovers it from escrow, restores, reads. The test
is correct. It runs on every build. The classes it names are production classes, reached by production code. And
**the server deploys a different keyring** — `DerivedTenantKeyring`, which has no escrow and recovers from a
master secret plus a per-tenant salt. The drill rehearsed a recovery the operator does not have.

Notice what this is not. Not "nothing calls it" (§2.3) — the test calls it. Not "nothing underneath works"
(§2.9). Not "built in the wrong order" (§2.10) — nothing is misordered. Not even §2.11's quiet promise, since
key DR is the *loud* half of PROD-05. **The reachability guard cannot see it by construction**: it asks whether
a cited class is reached by the production tree, and `InMemoryTenantKeyring` is — just not on the path a
deployment takes. A guard that asks "is this reached?" cannot answer "is this what runs?".

The generalisation: **a drill inherits its authority from its subject, and nothing in the test says what the
subject is.** So for any test standing in for an operational procedure, ask the separate question — *does the
composition root build this, or something else with the same interface?* Where the answer is "something else",
the test is measuring a system nobody deploys, however green it is.

What it cost here is the argument for asking. Rewriting the drill against the shipped keyring turned up three
defects in a row marked done, and the worst had nothing to do with keyrings: the operator's backup of an
encrypted node was writing **plaintext**, because the launcher handed `StoreBackup` a plain codec instead of the
store's — one wrong argument, in the artifact most likely to leave the machine, wrapped around the crypto-shred
that PROD-10 depends on. Two of the three concealed each other, which is the recurring shape: a plaintext
archive needs no keys to restore, so the missing key material could not surface.

### 2.13 A test can pass *because* the defect is there

§2.12's drill measured the wrong subject. This one measures the right subject, correctly, and its green is
produced by the hole.

`ServerLauncher` opened the optional Hessian RPC port with `embeddedTransport().start(repositoryService, …)`.
The JSON ports two hundred lines above get `secured` — the same service wrapped in `SecuredRepositoryService`,
which is where the session check, the project ACL, the tenant-lifecycle write gate, residency and the identity
quota live. One identifier's difference, no type error, and the line reads correctly either way. The port was
an unauthenticated write path into every project on the node: anyone who could open the socket could commit as
anyone, and stream any project's full history out of `/checkout`.

The suite did exercise it. `ServerLauncherTest` boots a node, shares a project over the JSON port, and reads it
back over Hessian to prove both fronts serve one repository — and it never logs in on the Hessian client,
because it never had to. **That test passes if and only if the port is unguarded.** It is not an oversight in
the test; it is a faithful encoding of the behaviour as documented ("Hessian RPC carries no per-call
authentication"). Add the guard and the test goes red. Its green was the defect, reported as health.

So this is not a coverage gap that more assertions would close. The assertions were there and they were met.
What was missing is the assertion's other half: **for every call a test shows succeeding against a guarded
resource, there is a caller who must be refused, and a test that shows only the success has not distinguished
"the guard admits this caller" from "there is no guard."** A permission test needs its negative the way §2.2's
negative result needs its positive control, and for the same reason — one observation, two explanations.

The generalisation, and the reason it is worth a section of its own: **documented behaviour is not a reason to
skip the negative case; it is the strongest reason to write it.** The port's posture was written down, so the
missing check looked deliberate to every reader, and the test that encoded it looked like coverage. A comment
saying a surface is unguarded ages into a comment that nobody re-reads, while the test that agrees with it goes
on passing. Ask of any security-relevant surface, separately from what the docs say about it: *which caller
does this refuse, and where is the test that watches it be refused?*

### 2.14 A capability can be lost to the type system's approval

§2.13's green was produced by a missing guard. This one is produced by a method that exists, compiles, is public,
returns the right type — and runs in the wrong process.

`RepositoryEndpoint.commit(…, CommitToken)` is a `default`: a convenience so an endpoint with no
`CommitTokenStore` need not say that it simply commits. `HessianRpcClient` — the hand-written stub for the Hessian
RPC port — inherited it. A concrete class resolves an inherited default *locally*, so the call fell through to the
six-argument commit on the client's own stack and the idempotency token was discarded before any socket was
involved. The commit landed, `commit_tokens` stayed empty, and exactly-once (spec §14.3) was at-least-once for
every caller on that port. The cost appears only on the retry the guarantee exists for, and on a fleet that retry
usually lands on another node, where the reply is a stale-base rejection rather than the idempotent success the
client was entitled to.

Nothing in the codebase could see it. The compiler is content — the method is there. The suite is content — no
test on that transport had ever passed a `CommitToken`, because *nothing about writing that call looks like
reaching for something that is not there*. And the comment standing at the omission argued it was safe, on a
premise that was itself false: it said a skeleton serves only an interface's declared methods, when
`getMethods()` on an interface returns its defaults too. The server had always been able to serve the call. Only
the client had stopped making it.

The generalisation: **an interface default is a promise to the compiler, not to the wire.** Wherever an interface
is implemented on one side of a process boundary and stood in for on the other, every default is a place where
the two sides can silently disagree, with no error at either end and no missing symbol for a reader to notice.
The check that closes it is structural rather than behavioural — *does the stub declare every method of the
interface it stands in for?* — because the behavioural version requires guessing in advance which capability was
lost, which is exactly the thing nobody could see.

Two corollaries worth carrying past this instance. A comment that explains why something is absent is a claim
like any other, and this one had been true of nothing: **prefer a test that fails to a comment that reassures.**
And when a wire contract does grow an overload, the transport has to be told — Hessian collides same-named
methods unless argument-count mangling is on, so the fix for one method's absence briefly broke another method's
presence, which the plain-commit control caught in the same run.

### 2.15 A rule can be satisfied by the absence of the thing it is about

§2.3's shape is a control nothing reaches. This is its mirror in the *checking* layer: a rule that holds because
its subject was never loaded.

`ModuleBoundaryTest` states ten architectural invariants as ArchUnit rules of the form
`noClasses().that(X).should().dependOnClassesThat(Y)`, each checked against a `ClassFileImporter` scan. One of
them says nothing outside `..transport.hessian..` may depend on the binding's client or server packages. **If the
binding is absent from the scan, that rule passes** — nothing can depend on classes that were never imported.

Note what this is not. It is not ArchUnit's `allowEmptyShould` case, which guards an empty `that()` set: here
`that()` is every class *outside* the Hessian packages, and is never empty. It is the `should()` target that
disappears, and no configuration flag speaks to that. Nor is it hypothetical — the rule's own javadoc named the
assumption in prose, *"this rule sees the binding because the integration-test module is the one place all
modules share a classpath"*, and `repository-transport-hessian` is an optional, `provided`-scoped module whose
absence from one `pom.xml` would satisfy the rule permanently.

The repair is the floor this repository had already written three times for scans that read the *tree*
(`hessian-route-floor`, `hessian-parity-floor`, `hessian-root-floor`) and had never written for a scan that reads
*bytecode*: assert that every package identifier named by a rule matches at least one class in the importer that
rule runs against. Twelve tiers, three importers, one assertion.

The part worth carrying is the second test rather than the first. It is cheap to write "that rule would pass
vacuously" in a comment and be wrong, so the vacuity is now *demonstrated*: a case builds the same scan with the
binding held out, runs the real rule against it verbatim, and completes — reaching the end of the method is the
result. **A claim about how a guard fails is itself a claim, and the honest form of it is an experiment, not a
sentence.** Its own anti-vacuity control comes first, because an exclusion that excluded nothing would leave the
rule passing for the ordinary reason and demonstrate nothing at all.

The same shape recurs one level up, at the scale of a whole suite. `RepositoryGatewayContract` is the conformance
TCK for a clientkit seam, run against three bindings; it exercised four of the seam's eleven members, and the other
seven are `default` methods that throw. So an implementation inheriting them was *conformant* — the suite passed
because the members were missing from it. Two of the three bindings were inheriting, including the fake the kit
ships. The repair is the same floor at the same scale: `SeamContractCoverageTest` compares each seam to its own
contract, with a per-seam member count so a parser that stops recognising declarations fails instead of finding
nothing. Both of that parser's wrong cuts were caught by the count rather than by reading it.

### 2.16 A refactor *for* testability can leave the tests where they were

A capability is buried in a UI layer; it is promoted into a headless module precisely so it can be tested without
the UI; the promotion lands and the tests do not follow. The module now compiles a class whose whole justification
is that it is testable, and nothing tests it. This is §2.3 — nothing reaches it — but with a cause worth naming
separately, because the move that *enables* the test is easy to mistake for the test.

Two instances, both from the same promotion out of `repository-rcp`, and both invisible for the same second reason:
`repository-rcp` declares no modules outside the `tycho` profile, which needs a pinned Eclipse target platform and
is invoked deliberately. So the tests that did exist ran nowhere in the default build.

- `HistoryPortability` — its javadoc gives the promotion's reason in as many words: a caller owns only the
  file/dialog interaction, *"so the whole wiring is exercised without a native `FileDialog`"*. Its only coverage
  stayed in `com.vellum.workbench.tests`. What was tested was the part that was already easy — the bundle format
  had a unit test — while the composition around it, which holds the decisions, ran not at all.
- `WorkspaceActions.shareLocal` — the kit's share primitive. Every caller is RCP production code or an RCP
  `*LiveTest`. The integration tests around it say *"exactly what `shareLocal` does"* and then do it by hand, which
  is a §2.12 substitution made routine: the subject is imitated in a dozen places and driven in none. The metamodel
  precedence defect lived in the half that only `shareLocal` reaches.

The detection is cheap and worth doing once per promotion: **list the module's production classes that no test in a
profile-free module names.** It is a crude scan and it reported both of these immediately. The stronger version —
"which of this module's classes are only reachable from a suite behind a profile" — needs the profile boundary to be
data rather than something a reader has to notice in a `pom.xml`.

### 2.17 A seam can offer a durability that nobody implemented

A store is defined as an interface. The interface's javadoc says the default is in-memory and *"a deployment swaps
in a durable implementation"*. No durable implementation is ever written. The sentence is true of the interface and
false of the system, and it reads as a design decision rather than an omission — which is why it survives review.
The state is then lost on every restart and invisible to every other node in a fleet, silently, because losing it
looks exactly like never having had it.

This is not §2.11 (two halves of one component with different durability, where the durable half's correctness
hides the other). Here there are no halves: there is one store, one implementation, and a promise attached to the
interface above it. Nor is it §2.3 — the class *is* reached, constantly; it does its job perfectly until the
process ends.

Vellum has now found this four times, years of commits apart, each by accident:

| State | How it was lost | Found by |
|---|---|---|
| fleet locks, commit tokens | `locks` and `commit_tokens` in the schema since V1, nothing writing to them | a fleet-correctness review |
| tenant ACTIVE/SUSPENDED | a `ConcurrentHashMap` on the lifecycle — a suspension lapsed on restart (V6) | §2.11's audit of the shred's quiet half |
| metamodel catalog | four `default` methods returning empty on `PersistenceProvider`; a durable node accepted a publish and served nothing back (V7) | a conformance-TCK completeness check |
| tags | a `ConcurrentHashMap` on `RepositoryService`; `vellum tag v1.0` bound a label that died with the node (V8) | asking this question deliberately |

The last row is the point, and it has two halves.

Most of the instruments could have run forever without finding it. A conformance contract asks whether a seam's
members are exercised — a store with one implementation that happens to be a `HashMap` satisfies it. The schema
guards ask whether the migrator and the stores describe the same tables — which says nothing about a store with no
table because nobody wrote one. The reachability audit asks whether a cited control is reached — this one is. The
falsification manifest proves the tests that exist catch what they claim, not that a claim exists to catch.

**But one instrument had already found it, and its exemption list turned the finding into a settled fact.**
`CompositionSurfaceTest` pins, by equality, the set of `withX` builders the composition root never calls — precisely
so an unwired collaborator is a visible event. `RepositoryService#withTagStore` was on that list, classified
`BY_DESIGN`, with this reason:

> *tags are served from the default store; a durable one has no key yet and no table*

Every clause is true. "A durable one has no key yet and no table" is an exact description of the defect. Written
down as a justification, it reads as a decision that has been considered and settled, and nobody asks again — which
is worse than silence, because silence at least leaves the question open. The entry was deleted when the store was
wired, and deleting it is what the test demands: *"a MISSING entry means a declared gap was closed: delete its
declaration, or the debt outlives the defect."*

The general lesson is uncomfortable for the technique this whole note recommends. **Every derived check here ends
in a list of reasoned exemptions — `NOT_EXERCISED`, `UNCONTRACTED`, `EPHEMERAL`, this one — and each entry converts
a finding into an accepted fact for as long as it stands.** That is the price of the mechanism and it is worth
paying, because the alternative is no question at all. What makes it survivable is that an exemption must *argue*,
and an argument can be read and found wanting: the reason above does not claim the state is right to lose, only
that nothing yet stores it. An exemption whose reason describes an absence rather than a decision is debt wearing a
decision's clothes, and it should be labelled that way — as `EscrowVault`'s entry now is.

The detection is a different question, and it is one line: **if someone wrote an `InMemory<X>`, then `X` is state,
and "does it survive a restart?" is live.** That derivation is `DurableStoreCoverageTest`, which requires every such
seam to have a non-in-memory implementation or a written reason why losing the state is correct. Ephemeral is a real
answer — a best-effort event bus that says so in its own javadoc genuinely must not be durable — and the check is
that the answer was *given*. Run against the tree the day it was written it produced seven seams, five of them
correct-and-argued, one already fixed, and one recorded as debt (`EscrowVault`, whose javadoc carries the identical
sentence tags carried).

A footnote on writing the check, because it is the same lesson one level down: the first cut scanned Maven
`src/main/java` roots, reported that `KeyValueStore` had no durable store, and I wrote an excuse for it. Its durable
implementation is `EclipsePreferenceStore`, which lives in the RCP bundles — not a Maven module, not that layout,
not scanned. The test's own staleness guard rejected the excuse within a minute of the scan being widened. **A
completeness check is only complete over what it can see, and what it cannot see is invisible in exactly the shape
of a finding.**

### 2.18 A verdict is a function of at least seven things, and only one of them is the code

Seventeen shapes above, each found on its own and each written up as new. They are not seventeen things. Every
one of them, and the six instances this branch produced in a fortnight, is the same substitution:

> A run reports `PASS`. The reader takes that as a claim about **the code under test**. It is actually a claim
> about the code under test *given* the tree that was read, the environment that was available, the subject the
> instrument was aimed at, whether the instrument ran at all, and the moment the reading was taken — and given
> that the instrument did not move its own subject, and that its criterion asks the question intended. Every
> one of those but the first is invisible in the verdict, and the verdict has no field for any of them.

This section exists because each position was rediscovered from scratch. Naming them together is not a new
principle; it is the observation that §2.1–§2.17 are **positions in one chain**, and that a position with no
cheap unconditional check is a position where the next surprise comes from.

Some evidence that the positions are found rather than invented, **and a limit on it that is more useful than
the evidence**: §1's table sorts its instances by symptom, written long before anyone was looking for a chain.
Five of its eight classes land on positions above. *The experiment did not run* and *the invocation could not
work* are position 4. *The experiment ran somewhere else* and *the instrument counted the wrong corpus* are
position 3. *The control was never installed* is position 3 at its limit, where the subject is absent rather
than merely wrong.

**Three do not land anywhere, and they are the interesting ones.** *The instrument consumed its own output* and
*the guard read the state it guarded* describe an instrument **perturbing its own subject** — prose counted as
call sites, an anti-vacuity floor computed as `SOAK ? 43 : 34`. That is not the subject being wrong; it is the
subject moving because it is being measured, and no position above covers it. *The criterion was undecidable* —
criterion 5 silently proxied, firing on 63% where 33% was intended — is a fourth thing again: the instrument
ran, on the right subject, in the right environment, on the right tree, at the right moment, **and answered a
different question than the one asked of it.**

So the table is five positions with two more standing behind it: **position 6, the instrument's effect on its
subject**, and **position 7, the distance between the criterion and the question**. They are left out of the
table rather than added to it because neither has an instance on this branch and both have instances in §1 —
which means the honest statement is that the chain has at least seven positions and this fortnight populated
five. Recording the shortfall is the point; a taxonomy that grew to fit its examples would be the failure
§2.6 names, where an instrument changes and only the count gets compared.

| # | Position | Instance | What it substituted for what | Unconditional check? |
|---|---|---|---|---|
| 1 | **The tree** the run read | a fresh clone nine commits behind, with a stale `CLAUDE.md` | pre-0.2.2 code, reported as 0.2.2 — and a stale *instruction file* read as current project policy | **yes**, now: `git rev-parse HEAD origin/<branch>` before anything |
| 2 | **The environment** the instrument needed | the PostgreSQL dialect tier at `53987dd`: 5 run, **5 skipped**, check exit 0 | a green with zero assertions executed, inside a 50-of-50 summary | **yes**: a TCP probe, which CLAUDE.md already mandates over a flag read |
| 3 | **The subject** the instrument was aimed at | the retention leak; then V10 — `ensure` was never named `commit_tokens` | an instrument whose subject lacked the property; then a tier that could not reach the change at *any* skip count | **no** — §2.12's open question, and the one that caught me twice |
| 4 | **That the instrument ran** | the reachability walk: `ArrayDeque` refuses null, so it threw *out of itself* | reporting nothing at all, in place of reporting no finding | **partly**: a positive control, if its own ordering holds (§2.2) |
| 5 | **The moment** of the reading | 0.2.1's `ls-remote` trusted twenty minutes on; 0.2.2's tag checked for existence, not target | a fact about a reference, read as a fact about its target | **no** — and both halves are cheap to re-read |

Position 3 is the one to watch, and the evidence is that it is the only one that recurred *after* being written
up. `finding-retention-defects.md` was written about position 3; its own standing debt then named a run that
could not settle the question, because the tier's `ensure` call never mentions the table V10 alters. Having
just fixed position 2 for that tier — a real database, 5 run and 0 skipped — I read the fixed position as
settling the open one. **The positions are independent, and clearing one is no evidence about any other.**

What distinguishes the positions with a check from the positions without is not difficulty. It is whether
anyone wrote down a question that can be asked *without knowing what the answer should be*. "Does `HEAD` match
the remote" and "does a TCP connect to 5432 succeed" are both answerable in a second by someone with no idea
what the run is about. "Is this instrument aimed at the thing that changed" is not, which is why positions 3
and 5 are still carried by attention — and attention is what this whole note exists because of.

**The counting discipline is the one device that spans every position.** Corpus floors, skip counts, module-output
floors, the positive-witness clause, the engine-bundle freshness refusal, `1247 / 33` versus `1247 / 51`: each
is a count of *witnesses* placed beside a verdict, and each was invented locally for one position. They work
for the same reason — a count is a statement the verdict cannot absorb. `SerialVersionUidPinnedTest` refusing
a 12-module scan when the reactor has more is position 1's check and position 3's check at once, and it is the
only guard in the tree that covers two.

**What this section does not establish.** The positions are **demonstrably not exhaustive** — the paragraph
above found two more in this note's own §1 while the table was being written, which is a worse result for the
table than an untested prediction would have been and a better one for the reader. The five in the table are
those with an instance on this branch, inside about two weeks, found by two sessions already looking for this
shape; 6 and 7 have instances in §1 and none here. An eighth is likely and will arrive as a surprise.

Nor does naming them build anything. Positions 3 and 5 have no check after this section, exactly as they had
none before it, and recording a gap is not closing one. The section's whole output is a question to ask before
believing a green — *which position is this verdict silent about?* — and a question is carried by attention,
which is the thing every entry in the ledger records failing.

### 3.4 An invocation inventory — **built**

[`InvocationInventoryTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/docs/InvocationInventoryTest.java)
carries two rules, split because the population is:

- **Invocation.** Every npm check script and every `run-*.mjs` browser runner must be reachable from a workflow —
  transitively, since a workflow names the *script* and the script names the *file*. A script also counts as
  covered when the runner it invokes is covered, so `test:browser-storage` is not flagged for being the shorthand of the
  `test:browser-storage:soak` CI runs. Exemptions are declared in code with their reason: watch loops (which cannot be a CI
  step) and the scaffolded starter templates (exercised through `vellum-create-app`'s `verify`, never in place).
- **Declaration.** Every `@EnabledIf…` gate key must appear in the
  [verification map](verification-map.md)'s gated table **with a test count that reconciles** against a static
  count of the tests it gates. Today: `vellum.bench` 14, `vellum.torture` 11, `POSTGRES_URL` 5, all matching.

**The fire rate was measured before the rule was trusted, and the first number was worthless**: 41 of 75 entry
points (55%) unreferenced. That is a category error, not a finding, and it was two instrument bugs — runners
scored 15/15 unreferenced because the workflow → script → file edge was not being followed, and gated test classes
scored 18/19 because cost-gated tiers were being asked the wrong question. A third correction was to the *unit*:
the map's column counts tests, not classes, and comparing against classes made two of three gates look wrong. The
map was right both times.

Falsified three ways: deleting the two workflow lines that invoke the browser-storage/multi-process runners names all six affected entry
points; changing the map's bench count to 12 reports *"the map says 12 test(s), the sources gate 14"*; and stopping
the e2e scripts from naming their runners collapses the transitive edge to zero, which the third test exists to
catch — an anti-vacuity guard for the resolution the first test depends on.

[`SurefirePropertyNamesTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/docs/SurefirePropertyNamesTest.java)
guards the one property name that has already cost a gate. What remains unbuilt is the stronger rule: **CI commands
executed in smoke form, not linted.** Maven profiles are also still out of scope — the three no workflow names
(`swt`, `emf-regen`, `web-engine-proto`) each carry prose at the definition site saying they are deliberately
by-hand, which is a weaker guarantee than a test and was not worth a rule that would fire on all three.

### 3.5 Skip and freshness accounting

Every skip classified — cost-gated, capability-gated, or broken — with unclassified skips failing the build. The
e2e freshness gate generalised to every tier that consumes built artifacts.

### 3.6 Detector hygiene

A short checklist, and a lint where it is decidable:

1. Separate the code corpus from the prose corpus (§2.5), and report prose as a signal rather than subtracting it.
2. Derive paths from the script's own location, never a checkout path.
3. A/B the candidate set on every change to the instrument (§2.6).
4. Assert a parse floor, so a format change reads as a failure rather than as "nothing found".
5. Bound every regex that consumes across lines.

## 4. What this note does not claim

The principles above are drawn from one repository's audit, and the sample is biased toward the shapes the audit
went looking for. Three limits worth stating rather than implying:

- **The instruments are still unvalidated except where they were caught being wrong.** Nothing here has been
  probed the way §2.1 demands; the corrections listed were reactive.
- **§3 is a proposal, not a design.** The costs are guesses, and the falsification manifest in particular has an
  unexamined question at its centre: how an injection is expressed durably, given that a patch against a moving
  file goes stale faster than the finding it encodes.
- **This note is now part of the prose corpus it warns about.** It names methods, tests and flags, and it will
  therefore alter the output of any detector that reads documentation as evidence about code — which is precisely
  the failure §2.5 records, and the reason the dead-API sweep excludes the ledger by path.
