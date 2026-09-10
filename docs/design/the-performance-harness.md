# The performance harness

*For anyone adding or changing a benchmark here, and for anyone who needs to reproduce one of its numbers on
their own hardware.*

Three notes already sit around this suite and none of them is about the suite itself.
[Deployment sizing and tuning](deployment-sizing-and-tuning.md) holds the **rules** it produced.
[How a benchmark lies](benchmark-harness-failure-shapes.md) holds the **ways it got them wrong** before it got
them right. [The verification map](verification-map.md) holds the **gate and the invocation**. This note is the
missing one: what a benchmark in this repository is made of, what conventions had to be adopted before its
output could be trusted, and what the harness still does not do.

---

## 1. What is here

Twenty-four benchmark classes. Twenty are JUnit tests; four are `main` programs in `vellum-sdk-emf-sample`,
which exist for a different reason and are covered in §7.

The twenty divide by area:

| Area | Classes |
|---|---|
| **Contention** | `HundredClientContentionBenchmarkTest`, `FleetConnectionPoolBenchmarkTest` |
| **Throughput** | `FleetThroughputBenchmarkTest`, `SyncScenarioBenchmarkTest`, `EndToEndScenarioBenchmarkTest`, `CommitCeilingBenchmarkTest` |
| **Transport** | `DeploymentBenchmarkTest`, `HighLatencyTransportBenchmarkTest`, `PayloadSizeBenchmarkTest`, `FrameCompressionGranularityBenchmarkTest` |
| **Memory** | `RetainedHeapByProviderBenchmarkTest`, `TransientHeapConcurrencyBenchmarkTest` |
| **Storage** | `SnapshotCacheBenchmarkTest`, `SnapshotPolicyCurveBenchmarkTest`, `HistorySoakRetentionBenchmarkTest`, `PostgresLatencyBenchmarkTest` |
| **Client** | `OfflineWorkflowBenchmarkTest`, `LongDivergenceMergeBenchmarkTest`, `NotificationFanoutBenchmarkTest`, `CodecCipherBenchmarkTest` |

Nineteen live in `repository-integration-tests`; `FleetThroughputBenchmarkTest` lives in `repository-server`,
which is the only reason the gate's size cannot be worked out by subtracting one module's skip count from
another's.

## 2. Three gates, not one — and one benchmark behind none of them

| Gate | Covers | Invocation |
|---|---|---|
| `-Dvellum.bench=true` | 18 classes, 27 test methods, ~6 m 30 s | `mvn test -Dvellum.bench=true` |
| `-Dvellum.pg.url=<jdbc url>` | `PostgresLatencyBenchmarkTest`, 2 methods | `mvn -Ppostgres-it test -Dtest=PostgresLatencyBenchmarkTest -Dvellum.pg.url=jdbc:postgresql://host:5432/db` |
| *(none)* | `CommitCeilingBenchmarkTest` | runs in every ordinary build |

The primary gate is class-level on sixteen classes and method-level on the two largest sweeps, because both of
those carry a correctness check that should not be gated: `HundredClientContentionBenchmarkTest` has an ungated
test asserting that a sync outliving its lease is refused rather than letting two writers in. A benchmark class
is a reasonable home for that check — it has the fixture — and gating the class would have hidden it.

There is also a **third opt-in that is not an `@EnabledIf` at all**: `-Dvellum.bench.large=true` adds the real
30,000-element dataset to seven of the benchmarks. Left unset, each prints a line saying the real dataset was
skipped and how to include it. That is the right shape — a partial run that announces which
half it did not do — and it is worth copying, because a benchmark that silently measures only the easy dataset
is [shape §7](benchmark-harness-failure-shapes.md), a substrate too fast to show the defect.

Around forty further `vellum.bench.*` properties tune individual sweeps (`modelBooks`, `snapshotInterval`,
`depths`, `threads`, `iters`, and so on). They are per-benchmark knobs, documented in each class's javadoc, not
a shared configuration surface.

**The gate never runs in CI.** No workflow sets `-Dvellum.bench=true`. What that means in practice is §6.

## 3. There is no benchmark framework here

No base class, no `@Tag`, no shared runner, no reporting helper, no percentile utility. A benchmark is a JUnit
test that builds its own fixture, sweeps its own axis, prints its own table and asserts its own invariants —
and four classes independently reimplement a private `median(…)`, with four different signatures.

What is genuinely shared is the expensive part, the model:

- **`GutenbergFixture.Dataset.SYNTHETIC_SMALL`** — generated at a chosen size on the simplified `library.ecore`.
  Fast, tunable, CI-friendly: this is the size knob every bottleneck curve turns.
- **`GutenbergFixture.Dataset.REAL_LARGE`** — the vendored ~30,000-element real Project Gutenberg instance on the
  full `library220.ecore`: a `BookCategory` enum, a feature-map group, an external Person metamodel, and
  real-world author→book skew.

The split does real work. A synthetic model is the only way to get a curve, and it is the wrong thing to quote a
cost from, because the constructs that dominate EMF's cost — feature maps, enums, cross-metamodel references —
are exactly what a generator omits unless told to include them. The fixture parses and maps once per instance;
callers `copy()` per iteration, and the editable `Book` ids are captured in a stable order so a seeded edit mix
reproduces across runs. Six benchmarks use it. Alongside it sit three injectors the server sweeps share —
`BoundedPool`, `LatentDataSource`, `DyingDataSource` — which is how a pool cliff, a WAN link and a dying
datastore get modelled without three private copies of each.

> Not having a framework has a cost, and it is precisely the one [§1 of the failure-shapes
> note](benchmark-harness-failure-shapes.md) is about: **two arms that each write their own drive loop can
> differ in a way neither author considered a variable.** The discipline that replaces the framework is §5.

## 4. Every benchmark asserts — and the clock is never the assertion

All twenty JUnit benchmarks carry real invariants: round-trip counts, monotonicity, *every commit lands*,
compression ratios that improve with payload size, a gzip member that inflates back into the frames that went
into it. A falsification confirmed the assertions bite. A benchmark here is a test that also prints a table, not
a script that prints a table.

But the timing line is deliberately not what holds:

> `SnapshotCacheBenchmarkTest` asserted that the cache must make a repeat resolve faster than raw JDBC. Patched
> so the cache admits nothing, the run printed *1.3× faster* — and that assertion **passed**. Two sequential runs
> differ by JIT and JDBC warm-up as much as by caching.

Its hit-ratio assertion is what caught the dead cache. Hence the rule the suite runs on: **where a benchmark has
a mechanism-specific counter, the counter is the assertion**, and a timing claim is asserted after it, if at all.
A wall clock measures the machine; a hit ratio, a refusal count or a peak-in-use gauge measures the mechanism you
are asking about.

The rule has a sharper form from [shape §8](benchmark-harness-failure-shapes.md), which is where it came from: a
sweep once printed *230 of 240 commits landed* and passed, because its assertion checked only that no thread hung
and no borrow timed out. **Assert the headline quantity — the number the table is about — not the absence of the
failures you happened to think of.**

## 5. The reporting contract

Three conventions, each adopted after the suite reported something false without it.

**Warm up untimed, then measure enough work.** The node sweep once ran 72 edits per point and reported 102, 634,
422, 718 and 1,482 edits/s across 1–16 nodes — a fourteenfold rise that reads as a scaling story and was JIT
warm-up, the first point paying for class loading every later point got free. It now runs 480 edits a point
behind an untimed warm-up pass.

**Report the median with its spread, in the output.** Every point runs three times; the table prints the median
*and* the min–max beside it, as its own column.

> If the spread across repeats overlaps the difference you are reporting, you have no difference. Print the
> spread — do not merely consult it.

That is why the columns look the way they do: `edits/s`, then `(min-max of 3)`, then the counters. The next
person to read the table can see whether a trend is real without having to run it twice to find out.

**Diff the two drive loops.** For any A-versus-B benchmark, read both loops line by line and ask of every
difference: *is this part of what I am measuring, or part of how I am measuring it?* The suite's most expensive
error was one arm backing off while the other spun, in a benchmark whose subject was pooled connections — a
writer that sleeps releases its connection and a writer that spins holds it. That inflated one arm's throughput
by up to 18×, fabricated two findings and reversed one conclusion. Neither loop looked wrong on its own.

## 6. The substrate ladder

The same sweep runs against progressively more honest storage. The rungs are separate tests rather than a
parameter, because each costs differently and answers a different question:

| Rung | Where | What it can and cannot tell you |
|---|---|---|
| In-memory provider | the default for most sweeps | Structure — cliffs, parity boundaries, per-writer demand. Not durability cost |
| Durable H2, in process | `aSingleNodeOnDurableInProcessH2` | What a real write barrier costs on one node |
| Durable H2, server mode, 4 nodes | `aFourNodeFleetOnDurableH2InServerMode` | Cross-node coordination through a shared store |
| Real PostgreSQL over TCP | `PostgresLatencyBenchmarkTest` | Everything the loopback hides — and it is a separate gate |

The top rung earns its separate gate twice over. Every other test in the tree builds its schema on H2, which is
how **7 of 29 tables came to be uncreatable on PostgreSQL** unnoticed. And it is the run that **withdrew** a
conclusion the suite had already published — that the sync lock bounds connection demand independently of the
writer count, which was true of in-memory H2 and false of a real database.

That withdrawal is the point of the ladder. A substrate too fast to show a defect reports the defect as absent,
in exactly the same shape as a correct result. It bit in both directions: the drive-loop fix in §5 cut optimistic
throughput tenfold on in-process H2 and changed PostgreSQL not at all.

## 7. What the harness does not do

**Nothing is written anywhere.** Every benchmark prints to `System.out` and stops. There is no machine-readable
artifact, no stored baseline, and therefore **no regression detection**: a change that halves throughput produces
a table nobody diffs. The counters catch a mechanism that has stopped working; nothing catches a mechanism that
has merely got slower. That is a deliberate limit for a suite nobody runs on every push, and it is the honest
answer to "does CI protect our performance?" — it does not.

**A gated tier needs a schedule, not just an invocation.** A skipped check and a passing one are indistinguishable
in a build log. When the gate was opened after a period of not being opened, it found three things:

- **A data race in `HessianRpcClient`** — a production defect, not a test problem. Hessian 4.0.66's
  `HessianProxyFactory.getConnectionFactory()` is an unsynchronized lazy init over a non-volatile field that
  publishes the connection factory *before* wiring it, so two threads making their first calls can race and the
  second throws. Reachable by any concurrent user of the RPC client.
- **`NotificationFanoutBenchmarkTest`, stale for three days.** A commit had moved `publish` off the committing
  thread; the benchmark had not moved with it. Its assertion became a race — but the quieter damage was that it
  began timing a bounded-queue offer while labelling the column "fan-out", so its per-subscriber cost would have
  read flat at every subscriber count, contradicting the very scaling claim it exists to support.
- **`TransientHeapConcurrencyBenchmarkTest` comparing incommensurable quantities** — summing `MemoryPoolMXBean`
  deltas on one side and reading `Runtime.totalMemory() - freeMemory()` on the other, so it could fail on two
  correct numbers.

> The lesson is not that three checks were broken. It is that **nothing would ever have said so.** A benchmark's
> numbers can rot without its assertions noticing.

One guard covers part of the gap statically.
[`SizingGuideTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/docs/SizingGuideTest.java)`.everyBenchmarkAndGateTheGuideCitesStillExists`
fails the build when a benchmark class or method the sizing guide cites stops existing, and when the guide names
a gate nothing in the tree gates on. It cannot tell you a benchmark has quietly begun measuring the wrong thing.

**And the index diagram has drifted.** [`docs/diagrams/benchmark-index.svg`](../diagrams/benchmark-index.svg)
depicts fifteen benchmarks fed from `GutenbergFixture`. It is missing five, including the two largest classes in
the suite — `FleetConnectionPoolBenchmarkTest` and `HundredClientContentionBenchmarkTest` — as well as
`PayloadSizeBenchmarkTest`, `FrameCompressionGranularityBenchmarkTest` and `PostgresLatencyBenchmarkTest`. The
guard above checks the sizing guide's citations, not this diagram's contents, so nothing caught it. Recorded here
rather than quietly fixed, because the interesting fact is the shape: **a picture of a suite is a claim about the
suite, and this repository has no way to check one.**

## 8. The benchmarks that exist to falsify a number

Four benchmarks in `vellum-sdk-emf-sample` are `main` classes, not tests, and each was written because a
published page had asserted a figure that was *derived* rather than measured:

- `BufferedProjectionCeilingBenchmark` — a throughput ceiling computed from a micro-measurement. **Arithmetic on
  a micro-measurement is a hypothesis, not a ceiling**; a real one has to be watched failing, so this builds the
  lockstep pair and drives it until it does.
- `RepresentationMemoryBenchmark` — the claim that EMF's representation is substantially heavier than the neutral
  one. **It found the opposite**, and the reversal turned into a fix: the neutral element was allocating five
  `LinkedHashMap`s per element whether or not any were used.
- `FeatureMapCostBenchmark` — *where* the feature-map cost lives, since which representation is slow decides
  where a cache belongs.
- `TypicalModelCostBenchmark` — the honest check on a page every one of whose numbers came from a feature map.
  Feature maps are the right stress case and the wrong average case, so this re-measures against an ordinary
  metamodel of containment lists, scalar attributes and cross-references.

They assert nothing, which is consistent: they answer a question once rather than guard an invariant forever.
Two of the four warn in their own javadoc against running them with `exec:java`, because that runs inside Maven's
process, whose heap is already occupied and whose baseline drifts — a forked JVM with an explicit `-Xmx` is the
form whose numbers are comparable. That warning is itself a harness finding: **the process you measure in is part
of the measurement.**

The trade is real, and it cuts the other way too. These four are also the measurements nothing will ever tell you
have rotted.

## 9. Adding one

1. **Decide the counter before the clock.** What mechanism-specific number would move if the thing you are
   measuring stopped working? That is the assertion. If there is not one, say so in the javadoc rather than
   asserting a duration.
2. **Assert the headline quantity** — the number the table is about — not the absence of the failures you thought
   of.
3. **Pick the dataset deliberately.** Synthetic for a curve, the real instance for a cost. If the real one is
   opt-in, print that it was skipped.
4. **Warm up untimed, repeat, print the median with the spread.**
5. **If it compares two things, diff the drive loops,** and record in the javadoc what you concluded about each
   difference.
6. **Put the numbers in the javadoc, not in a prose page.** Measurements live beside the code that produced them;
   documents cite them by name and `SizingGuideTest` keeps those citations resolving. Withdrawn claims stay in
   place beside the table that seemed to support them — a withdrawn finding and its data are more useful together
   than either alone.
7. **Add its runtime to the gate's budget** in [verification-map.md](verification-map.md), and know that you have
   added it to every future run of a tier somebody has to choose to run.

Before trusting a surprising result — from this suite or your own — walk the eight shapes in
[benchmark-harness-failure-shapes.md](benchmark-harness-failure-shapes.md). Of every wrong conclusion this suite
produced, all of them were the harness and none was a defect in Vellum.
