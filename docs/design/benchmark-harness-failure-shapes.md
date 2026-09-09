# How a benchmark lies: harness failure shapes

**Companion to** [testing-the-apparatus.md](testing-the-apparatus.md), which catalogues the ways a *test* can be
green and wrong. This is the same exercise for a *benchmark*: the ways a measurement can be reproducible,
internally consistent, and describe the harness rather than the system.

Every one of these was found while building the suite behind
[deployment-sizing-and-tuning.md](deployment-sizing-and-tuning.md), and every one produced a wrong conclusion
that was reported before it was caught. They are recorded as shapes rather than as bugs because the shapes
transfer and the bugs do not.

> **The single most useful heuristic to come out of this work:** when a benchmark produces a surprising result,
> the harness is a more likely explanation than the system. Of the wrong conclusions in this suite, **all** of
> them were the harness. None was a defect in Vellum.

---

## §1 The harness retries one arm harder than the other

**Shape.** Two things are compared, and the code that drives them differs in some way nobody thought of as a
variable.

**The case.** The locked path backed off after a refused lock; the optimistic path retried a stale base
immediately with no backoff. Both looked like "retry until it lands". But a writer that sleeps releases its
pooled connection and a writer that spins holds it — and pooled connections were the exact subject of the
measurement. The asymmetry sat directly on top of the dependent variable.

**What it cost.** Six sweeps reported inflated throughput for the optimistic path — up to **18x** where the true
figure was under 2x. Two findings were fabricated outright: that optimistic refusals grow threefold with fleet
width (they are flat; the growth was the harness re-asking faster), and that the sync-path choice is "worth
~1.5x" (on equal policy it is worth nothing measurable). One conclusion **reversed**: on a 5,000-element model the
locked path is twice as fast, having been reported as slower at every size.

**What survived.** Every structural result — the pool cliff, the parity boundary, one connection per writer, zero
commit rejections under the lock. Structure was robust; ratios were not.

**The check.** For any A-versus-B benchmark, diff the two drive loops line by line and ask of each difference:
*is this part of what I am measuring, or part of how I am measuring it?*

## §2 The workload is too small to measure

**Shape.** Wall-clock differences are reported from runs short enough that fixed startup costs dominate.

**The case.** The node sweep ran 72 edits per point and reported 102, 634, 422, 718 and 1,482 edits/s across
1–16 nodes — a fourteenfold rise that reads as a dramatic scaling story. It was JIT warm-up: the first point paid
for class loading that every later point got free, which looks exactly like throughput improving with fleet
width.

**The fix that made it measurable.** Raise the workload until wall time is work (72 → 480 edits), add an untimed
warm-up pass, run each point several times, and **report the median with its min–max range** so the next reader
can see for themselves whether a difference is real.

**The check.** If the spread across repeats overlaps the difference you are reporting, you have no difference.
Print the spread; do not just consult it.

## §3 A harness budget is read as a system limit

**Shape.** The harness gives up, and the giving-up is reported as the system failing.

**Three instances, all in one suite:**

- **An attempt cap.** Writers had 200 attempts and spun without backoff, so all 100 clients exhausted the budget
  in 220 ms and the run reported *98 of 100 clients starved*. With ordinary backoff, everything converged.
- **A retry cap on a slow substrate.** A flat 50-attempt cap at 5,000 elements produced *230 of 240 commits* — a
  silent ten-edit loss — because at that model size a commit costs tens of milliseconds under contention and
  fifty attempts of backoff is a couple of seconds against a run needing six.
- **A deadline shorter than honest waiting.** A 60 s per-edit deadline on server-mode H2 reported the locked path
  short *strictly below the pool size*, which reads as a system limit. At ~1.5 commits/s across 24 contending
  writers, one edit legitimately waits tens of seconds. At 180 s the shortfall vanished.

**The rule.** A budget exists to tell *slow* from *stuck*, so it must sit well above the slowest substrate's
honest waiting time or it measures itself. Prefer a wall-clock deadline to an attempt count — a real client
retries until it succeeds or its user stops caring, which is a duration — and count give-ups separately so they
can never read as success.

## §4 The rows come from different configurations

**Shape.** A comparison table is assembled from runs that differed in more than the thing being compared.

**The case.** A decomposition of "what durability and a network hop each cost" drew its four rows from different
sweeps — 100 operations per commit for the in-memory figure, 20 for the durable ones, 5 for a PostgreSQL writer
sweep. The reported costs therefore included the parameter changes between them, and put the change of engine at
**~20x** where a like-for-like run puts it at **3–4x**.

**The fix.** Run every row of a comparison table in one place, at one configuration, changing only the variable
named in the column heading. If that is too expensive, say in the table which rows are not comparable.

## §5 One counter, two events

**Shape.** A column sums things that mean different things, and the sum is compared across arms where the mix
differs.

**The case.** A "refusals" column counted both `LockUnavailableException` (the lock was held) and
`CommitRejectedException` (the commit was refused). On the locked path it is *entirely* the first; on the
optimistic path *entirely* the second. Reporting "17,259 against 1,356" read as *the lock is twelve times more
contended* and in fact contrasted contention-to-acquire with lost optimistic races — two quantities with no
common unit.

**The dividend of splitting them.** The separated counter turned out to carry a result: `CommitRejectedException`
is **zero** on the locked path on every substrate, which is direct positive evidence that holding the lock
prevents head moving underneath. A summed column hid a finding as well as manufacturing a false one.

**The check.** Before comparing a count across two arms, ask what a single increment means in each. If the
answers differ, they are different columns.

## §6 The label contradicts the number

**Shape.** The computation is right and the words printed beside it are not.

**The case.** A summary printed a hard-coded `"slower"` after a computed ratio, so a locked path that finished in
**half** the time was about to be reported as *"0.5x slower"*. Nothing about the arithmetic was wrong.

**Why it is worth a section.** This survives every check aimed at numbers, because the number is correct.
It fails only when a human reads the sentence — and by then the sentence has usually been copied into a summary
somewhere. Compute the label from the value.

## §7 The substrate is too fast to show the defect

**Shape.** A result holds on the convenient substrate and is a property of that substrate rather than the design.

**The case.** On in-memory H2, connection demand under the sync lock was flat at 5–7 connections regardless of
writer count, and four commits concluded the lock *converts demand into a constant*. On PostgreSQL it is one per
writer, exactly like the optimistic path — because acquiring the lock is itself a transaction, so every
*contender* holds a connection while trying, and only an in-memory store makes that window too small to see.

**The mirror image, from the same suite.** Making the retry policy symmetric (§1) cut optimistic throughput
tenfold on in-process H2 and changed the PostgreSQL figures not at all — because there a commit costs hundreds of
milliseconds and 1–50 ms of backoff vanishes into it.

**The rule.** A harness artefact is only visible where its magnitude is comparable to the thing measured. So a
correction found on one substrate may not transfer, and a *result* found on one substrate may not either. Both
directions bit in this suite.

## §8 The assertion does not check the thing the table shows

**Shape.** A benchmark passes while its own output shows a failure.

**The case.** A run reported *230 of 240 commits landed* and passed, because the assertion checked only that no
thread hung and no borrow timed out — never that the commits actually landed. Ten went missing and the test
called it fine.

**The rule.** Assert the headline quantity, not the absence of the failures you happened to think of. Here that
means `landed == expected`, everywhere, always.

---

## Using this list

Before trusting a surprising benchmark result — including one from the suite behind
[deployment-sizing-and-tuning.md](deployment-sizing-and-tuning.md) — walk the eight shapes against it. The suite
had eight distinct defects of these kinds, and in every case the wrong conclusion was already written down and
reported before the shape was noticed.

The corrected measurements are in the javadoc of each benchmark, including the withdrawn claims, which are left
in place beside the tables that produced them rather than deleted. A withdrawn finding and the data that seemed
to support it are more useful together than either alone.
