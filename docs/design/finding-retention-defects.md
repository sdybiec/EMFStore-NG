# Finding retention defects

A reported out-of-memory failure in an embedded Vellum — a 44,400-file import, 2 GB heap — was diagnosed from a
heap dump, and MAT's dominator tree named the chain exactly:

```
RepositoryService -> commitTokens -> byProject -> ... -> Version -> snapshot -> state -> elements
```

One `InMemoryCommitTokenStore` retaining **495 MB**, **378 MB** of it a single `InMemoryProject`'s element map.

This note is not about that leak, which is fixed. It is about the fact that **this repository's test suite
exercised the leaking path on every commit of every run, and never failed** — and what would have to be
different for the next one to be caught here rather than in production.

## 1. The defect was a type choice, not an algorithm

```java
void record(String projectId, CommitToken token, Version version);   // the SPI, before
```

A `Version` carries its `Snapshot`; a `Snapshot` carries the whole project. So a store whose entire job is to
remember *"yes, that token already committed"* kept a complete copy of the library per commit, for the life of
the process. Nothing was wrong with the store's logic. The signature made over-retention the default, and every
correct implementation of it leaked.

That matters for where a defence belongs: a defect introduced by a parameter type is cheapest to prevent at the
boundary where the type is declared, not by measuring its consequences downstream.

## 2. Four reasons the suite could not see it

In order of how much each contributed, which is not the order one would guess.

### It was not a coverage gap

`SynchronizationController` sends a commit token on every sync, and the service recorded under
`if (token != null)`. So **every torture commit, in every run, recorded a full `Version`.** The torture tiers,
the soaks, the HTTP and JDBC substrates, the contention runner — all of them accumulated whole project states,
and all of them passed. The path was not under-exercised. It was exercised constantly and the consequence was
not asserted.

This is worth stating first because the instinct on reading "a leak escaped the suite" is to look for the
untested path, and there wasn't one.

### Correctness assertions are structurally blind to over-retention

The store's contract is *"this token committed, and here is the version it produced."* Retaining the whole
project satisfies that **perfectly**. `RateLimitAndIdempotentCommitSyncTest` and its siblings assert what the
store returns; the leaking version returned exactly the right thing, and passing was correct behaviour on their
part.

This is a different failure class from the ones [testing-the-apparatus.md](testing-the-apparatus.md)
catalogues. Those are checks that *could not fail* — a scan over nothing, a floor reading the flag the defect
corrupts, a control never installed. This is a check that could fail, did its job, and whose **subject does not
contain the property**. No amount of making those assertions stronger would have found it.

### Magnitude is what hid it

The cost is `project size × commits`. The torture fixtures are minimal elements with four attributes, so
retaining one project per commit costs kilobytes across a whole run. The failure needed a 44,400-file library.
**Nothing in the suite commits a large project repeatedly** — the large-model fixtures exist
(`GutenbergFixture`, `LargeModelOpenReproTest`) but not on a repeated-commit path.

So the defect was not merely unasserted: at the scale every test runs at, it was *not present as a problem*.
A test that measured retention honestly at torture scale would have reported a few hundred kilobytes and been
right.

### The one memory instrument was pointed at a different object

This is the sharpest of the four, because an instrument did exist.
`RetainedHeapByProviderBenchmarkTest` sweeps version count and measures post-GC retained heap per
`PersistenceProvider`, precisely to establish that the in-memory provider's heap grows with history and the
JDBC provider's stays flat. Good instrument, real scaling law, structural assertions rather than byte
thresholds.

And `commitTokens` is a field of `RepositoryService`, which that benchmark **never constructs**. It holds a
provider live and drives `VersioningEngine`. The leak sat outside its measurement boundary by construction —
not missed by a weak threshold, but not in the subject at all.

It is also `@EnabledIfSystemProperty(named = "vellum.bench")`, so it does not run in CI, which
[the-performance-harness.md](the-performance-harness.md) already names as its own hazard: *"a gated tier needs
a schedule, not just an invocation"*, and the last time that gate was opened after a quiet period it found
three defects.

**The generalisable question is the one nobody asked:** *is this instrument's subject the whole long-lived
object graph?* That is the same shape as the audit finding recorded for `OP_FAMILIES` in
[the-browser-torture-tiers.md](the-browser-torture-tiers.md) — verifying that a completeness assertion is
genuinely asserted is a different question from verifying that its universe is the real one, and the first can
pass cleanly while the second fails.

### The same shape happened again while this note was being written

Worth recording as a live instance rather than a historical one, because it took under an hour to recur.

The commit that fixed the leak also rewrote `JdbcCommitTokenStore` and added schema **V10** — a nullable
`version_id` column, with a stated rolling-upgrade behaviour across it. The tier that exists for exactly that
risk is the PostgreSQL dialect check, and it is in the sweep's roster. The sweep reported **50 of 50 pass**,
including that tier.

It asserted nothing. `PostgresStoreIntegrationTest` is
`@EnabledIfEnvironmentVariable(named = "POSTGRES_URL")`, no PostgreSQL was listening on 5432 (probed, closed),
and so all five tests self-skipped and the check exited 0: **5 run, 5 skipped**. V10 has been exercised against
H2 and not against the database it was written for — in a repository where that tier exists *because* 7 of 29
tables were once uncreatable on PostgreSQL while every H2 test passed.

Nothing here is broken. `--all` deliberately runs the checks a probe says this machine cannot serve, the skip
count is printed, and the class is honest about its own gate. But the three facts together — a tier in the
roster, a PASS in the summary, and zero assertions executed — reproduce §2's structure precisely. There the
instrument's *subject* did not contain the leak; here the instrument's *environment* did not contain a
database. **Both report green, and the green is about neither.**

The lesson the two share: *a tier's verdict is a claim about what it ran, and the count of what it ran is a
different field from the verdict.*

### Then the database was started, and the subsection was wrong a second way

The container did have PostgreSQL — installed, with a `16/main` cluster that was simply **down**. Started, a role
and database created to match the credentials in `supply-chain.yml`, the tier runs: **5 run, 0 skipped**, against
the `5 run, 5 skipped` above. So the environment objection above is now settled, and the first paragraph of this
note's §6 debt — "a run with `POSTGRES_URL` set would settle it in seconds" — was **wrong about which run**.

`VellumSchema.ensure` issues DDL only for the tables it is *named*, and the five tests name the session, ACL,
audit, job and quota tables. None names `commit_tokens`. A green dialect tier therefore says nothing about V10
at any skip count: the thing that would have settled it was never in the tier to begin with. This is the same
error one level up — the subsection above checked that the instrument's *environment* was real, and did not
check that the instrument's *subject* was in range. That is §2's own first reason, applied to the test that
exists to catch §2's own first reason.

Settled instead by running the production migrator against a fresh PostgreSQL database directly: the full
V1→V10 ladder applies (`migrate()` → 10, `currentVersion()` → 10, `verify()` clean), `version_id` lands as a
nullable `character varying`, an old-node row (`version_data`, no id) and a new-node row (id, no blob) both
insert and read back, and `ensure("commit_tokens")` on the already-migrated database is a no-op rather than a
conflict — which is the "only one description of a table" claim the class makes about itself.

One unstated precondition surfaced. A newer node writing **only** `version_id` requires `version_data` to be
nullable; it is, but by omission — the V1 baseline declares `version_data BYTEA` with no `NOT NULL` — and not
by anything asserted. A future `NOT NULL` on that column would break new-node writes with nothing to catch it.
Named here rather than fixed, because adding that assertion changes what a check asserts.

## 3. What the fix asserts, and the one thing wrong with it

`CommitTokensHoldNoProjectStateTest` records a thousand tokens, walks every field reachable from the store, and
fails if it reaches a `Version`, `Snapshot`, `InMemoryProject`, `InMemoryModelElement`, `ModelElement` or
`ChangePackage`. Its own reasoning is the right reasoning:

> So the assertion is not about bytes, which would be a fixture's property rather than the store's. … That is
> the invariant; the 495 MB was the symptom.

Size-independent, deterministic, no GC noise, and it carries a guard on the guard — because a reachability test
that reaches nothing passes for the wrong reason.

**The weak point was `FORBIDDEN`: six hand-written class names.** That is the exact shape this repository has
found wanting three times over. The CI check list "was wrong in both directions when it was hand-maintained".
`SEAM_LIST` "could say a listed seam was fully covered and could not say anything whatsoever about a seam
nobody had listed". The `docs` tag is derived by a guard rather than picked by hand, on purpose. A set of six
class names has the same decay mode: the seventh state-carrying type is added, nobody edits the set, and the
test keeps passing.

**It has since been derived, and deriving it found two defects in the list itself** — which is the argument for
derivation better than any prediction of future decay could be:

- **`"…model.ModelElement"` could never match anything.** `ModelElement` is an *interface*, and the walk
  compared `getClass().getName()` against the set. That entry was dead weight carried as coverage, in a set
  whose whole purpose was to enumerate what must not be reachable.
- **`Project` was absent**, and covered only by the accident of `InMemoryProject` being enumerated beside it.
  A second implementation of `Project` would have been reachable with nothing to notice.

The set now names five **types** — `Project`, `ModelElement`, `Version`, `Snapshot`, `ChangePackage` — matched
by `isInstance`, so every implementation is covered the day it is written and the two concrete names are gone
as redundant. Two guards keep it honest: one fails on any entry a broader entry already covers (the rule
`SerialVersionUidPinnedTest` applies to its own acknowledgements — an exemption no longer needed "is dead
weight and should be deleted"), and one hands the walk a **`java.lang.reflect.Proxy`**, whose runtime-generated
class name no list could ever contain, so the assertion is demonstrably about assignability rather than about
names. Both derived entries were falsified: removing `ModelElement` reddens the proxy guard, removing `Project`
reddens the original one — and the second of those is a failure the old string set could not have produced,
because it named `InMemoryProject` directly.

## 4. Options for catching the next one

| Option | Catches | Costs |
|---|---|---|
| **A. Reachability from long-lived roots**, forbidden set *derived* | an aggregate retained where an id belongs, at any size | reflection over fields; needs the derivation to be right |
| **B. SPI type discipline, statically** (ArchUnit) | the cause, at the boundary that introduces it | only types someone can name as "long-lived store" |
| **C. Growth-rate assertions** (N vs 2N, same run) | magnitude regardless of mechanism | GC discipline; small constants hide in noise |
| **D. Weak-reference release tests** | "is it actually released" | GC is not guaranteed; needs a bounded retry |
| **E. A large-fixture repeated-commit soak** | this defect, and the next magnitude defect of any cause | slow, memory-hungry, needs a budget decision |
| **F. Operator-visible store sizes** | the ones tests will still miss | not a test; changes what is shipped |
| **G. Bound the store** | nothing — it is a design change | trades exactly-once for memory |

**A — reachability, generalised.** The shipped test is the model; the work is replacing the list with a
derivation and applying it to every long-lived component rather than one. `RepositoryService`'s own fields are
the natural root set: `commitTokens`, `lastConformant`, the snapshot cache, the notification registry. Each is
a map that outlives a request, which is the structural precondition for this whole defect class.

**B — the static rule.** The repo already runs ArchUnit in `ModuleBoundaryTest`. A rule that long-lived store
SPIs mention only identifier types would have refused `record(…, Version)` at the moment it was written, on
every build, with no fixture and no noise. Cheapest durable defence, and it attacks the cause rather than the
symptom. Its limit is that "long-lived store" has to be nameable — which today it is, and which a derived rule
(interfaces under `commit/` and `persistence/`) can express.

**C — growth rate.** Apply this project's own timing rule to memory: **ratios inside one run, never absolutes
across runs.** Commit N times and 2N times against one service, assert retained heap does not scale with N for
components that should be O(1). Robust to the machine in a way a megabyte threshold is not — and a byte
threshold is what the shipped test explicitly declined to assert, for the same reason.

**E — the large-fixture soak.** The honest observation is that this is the only option that would have caught
this defect *without anyone having anticipated its mechanism*. Reachability needs the type named; a growth
assertion needs the component measured; a large repeated-commit soak just runs out of memory. It is also the
most expensive, and the manifest's budget discipline applies: an instrument that costs minutes of every audit
has to argue for itself.

**F — telemetry.** Worth recording bluntly: **both out-of-memory defects found this week came from production
reports, not from tests.** The streaming-digest OOM and this one. That is evidence about where detection
actually happens, and `MetricsTracer`/`ClientMetrics` already exist — a store-size gauge turns the next one
into a graph an operator watches rather than a heap dump someone requests after a failure.

## 5. What this note recommends

**B and C together.** The static SPI rule is nearly free and prevents the cause; the growth-rate sweep catches
magnitude whatever the mechanism. Neither is sufficient alone — B sees only aggregates someone named, C sees
only what clears the noise floor — and the pair covers cause and consequence.

**A is done**, and was the cheapest of the seven precisely because the test already existed and only its
forbidden set needed deriving — see §3. It is worth recording that the derivation was not merely tidier: it
found a dead entry and a missing one, so the list had already decayed before anyone predicted it would. **A is
also the only option in this table that is implemented**; B through G remain proposals.

Two cautions apply to all of it:

**Anything added must run.** A gated instrument nobody schedules reproduces the precise failure this note is
about — [verification-map.md](verification-map.md) exists to distinguish a check that runs from a check that
exists, and the memory instrument that missed this leak is in the second category.

**Every heap or reachability assertion needs a guard on its own guard.** The shipped test has one. A walk that
reaches nothing, or a heap delta measured without a GC, passes for the wrong reason and looks identical to
success.

## 6. What this note cannot say

**Only option A is implemented.** This is otherwise an options note: B through G are proposals, and the tree
contains the one reachability test that came with the fix, now with its forbidden set derived and both derived
entries falsified. **Nothing here measures memory**, which is the gap B and C exist to close and which no
amount of reachability assertion substitutes for.

**The store is still unbounded in token count** — a few dozen bytes each rather than a project each. The fix's
own note records that as a deliberate open decision, because bounding trades exactly-once for memory that is no
longer the problem. None of the options above closes it, and none of them should be read as doing so.

**And the four reasons in §2 are a reconstruction.** They are grounded in the code as it stood at `a85302e~1` —
the `if (token != null)` guard, the benchmark's imports, the fixture sizes — but no one recorded at the time
why the leak was not noticed, and a reconstruction of an absence is weaker evidence than a measurement of a
presence.

**V10 is now verified against PostgreSQL, and not by the tier that looked like it would.** Per §2's last
subsection: the ladder applies and both rolling-upgrade row shapes work, established by running the migrator
against a real database — while the dialect tier, now genuinely executing at 5 run / 0 skipped, still does not
reach `commit_tokens`. So the tier's PASS should not be read as covering V10 at *any* skip count, which is a
stronger statement than the one this paragraph used to make, and the opposite of the reason it used to give.

**What the V10 verification does not cover:** it was a one-off probe, not a check in a roster, so it says V10
applied cleanly on 2026-10-02 and nothing about V11. The nullability of `version_data` that new-node writes
depend on is unasserted. And the probe ran the ladder on an *empty* database — a migration applied to a
populated `commit_tokens` with existing V1-era rows is a different statement, and was not made.
