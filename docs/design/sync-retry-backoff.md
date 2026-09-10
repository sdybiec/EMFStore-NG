# How a Vellum client waits

*For developers writing against the client SDKs, and for the teams sizing the servers behind them.*

`SyncRetry` is the **waiting policy** for a refused sync: how long to pause, how long to keep trying, and what
to report when the budget runs out. It lives in the SDK rather than in every adopter's retry loop, and this note
is about why that turned out to matter more than it sounds.

---

## 1. Why waiting is a library concern

Both synchronization paths refuse work under contention, and **neither refusal is a failure**. Each is the
server saying *not now*: the optimistic path is refused on a stale base, the locked path on a lock someone else
holds. Handling that is a loop with three decisions in it — how long to wait, how long to keep trying, what to
report when you stop — every adopter has to make all three, and there is no way to make them by intuition.

We know that because the benchmark suite made all three badly, and the wrong answers did not look wrong. They
looked like *findings about the system*. Each of the three below was diagnosed first as a defect in a
measurement harness, and only then recognised as the defect any adopter writing the same loop would reproduce.

## 2. What was measured

### No wait at all is not a retry loop — it is a spin

With 100 clients on one project and writers retrying immediately, the run reported **98 of 100 clients
starved**. That reads as a system limit and is not one: the writers had 200 attempts each and burned the whole
budget in **220 ms**. Every client's retry was invalidated by whichever peer won the race, and every client
re-asked instantly. With ordinary backoff, everything converged.

There is a second cost that is easy to miss, and it is why this mattered in a *connection-pool* benchmark:

> A writer that sleeps releases its pooled connection. A writer that spins holds it.

That asymmetry sat directly on top of the dependent variable. One arm of the comparison backed off and the other
did not, which inflated the spinning arm's throughput by up to **18×**, fabricated two findings outright, and
**reversed** one conclusion about which sync path is faster on a large model.

### A budget counted in attempts is calibrated against the wrong thing

How long an attempt takes is a property of the **datastore**, not of the client. A flat 50-attempt cap was ample
against an in-memory store and silently lossy against a durable one: at 5,000 elements it produced **230 of 240
commits** — ten edits quietly gone — because at that size a contended commit costs tens of milliseconds, and
fifty attempts of backoff is a couple of seconds against a run that needed six.

A real client retries until it succeeds or its user stops caring. **That is a duration**, so the budget is a
wall-clock deadline.

The same trap has a mirror image: a deadline set *below* the slowest substrate's honest waiting time measures
itself. A 60-second per-edit deadline reported the locked path falling short below the connection-pool size —
which reads as a system limit — when at roughly 1.5 commits/s across 24 contending writers a single edit
legitimately waits tens of seconds. At 180 seconds the shortfall vanished.

### Without jitter, refused clients convoy

Clients refused at the same moment wake at the same moment and collide again. The delay is randomised across
`[backoff, 2 × backoff]` so they spread.

## 3. The shape of it

```java
SyncRetry.Budget budget = retry.begin();
while (budget.mayAttempt()) {
    budget.attempted();
    // …attempt, and on a refusal decide what has to be redone before the next one…
    if (!budget.pause()) {
        break;                       // interrupted — let the interrupt stand
    }
}
throw new SyncNotConvergedException(verb, project, budget.attempts(), budget.elapsed());
```

| | Default | |
|---|---|---|
| Deadline | `30s` | `withDeadline` — how long to keep trying |
| Backoff | `5ms` → `500ms` | `withBackoff` — doubles per wait, then jittered |
| Sleeper | real | `withSleeper` — so a test can assert the schedule rather than endure it |

`SyncRetry.defaults()` is the shape above. `SyncRetry.immediateAttempts(n)` is the no-wait shape, kept reachable
and **named** so that choosing it is deliberate rather than inherited — it is the shape measured at 98 clients
in 100 landing nothing.

The deadline is the one value here that is a product decision rather than a finding: it is what a user will
plausibly wait for a save. The backoff bounds come from the measurements — a first retry fast enough to win an
uncontended race, a ceiling low enough that a client which has waited its turn is not still idle when the
project frees up.

## 4. A remaining lease is a ceiling, not a delay

`pauseAtMost(cap)` exists for one case: the locked path learns, from a refusal, how much of the holder's lease
is left. That number bounds how long waiting could *possibly* be useful, because past the expiry the lock is
certainly free.

**It must not be slept out.** A lock is held for a measured p95 of about 1 ms against a 30-second lease, so the
lease is on the order of **30,000× the typical hold**. A client that slept to the expiry would miss the moment
it was waiting for by four orders of magnitude.

So the cap only ever *shortens* a wait; it is deliberately not a floor. And the backoff still grows on a capped
pause: the cap is a fact about the world, not about how hard this caller has been trying, and letting it reset
the schedule would make a contended client more aggressive exactly when it has learned it is blocked.

## 5. What it deliberately does not do

**It does not decide whether retrying is safe.** That is the caller's question and it depends on the verb. A
refused optimistic commit must re-read head and re-merge before its next attempt; a commit refused for a *held
lock* must not, because the head has not moved and updating cannot release someone else's lock. `SyncRetry`
owns the waiting and nothing else.

## 6. Giving up

`SyncNotConvergedException` (browser: `SyncNotConvergedError`) carries **the attempts made beside the time
spent**, and the pair is the diagnosis:

- many attempts over a short span — contention, and a longer deadline helps;
- few attempts over a long span — a saturated server, and it does not.

Nothing was committed and the local edits are intact, so the next push carries them.

## 7. Choosing a deadline

| Caller | Suggested | Why |
|---|---|---|
| An interactive save | the `30s` default | what a person will wait behind a button |
| A background agent | longer | nobody is watching; converging matters more than answering |
| A single-writer project | anything | there is nothing to contend with |

For operators the rule from the measurements is the one to carry: **a budget exists to tell *slow* from
*stuck*, so it must sit well above the slowest substrate's honest waiting time**, or it reports itself as a
system limit. If an application's give-up count rises after a datastore change, suspect the deadline before the
server.

## 8. The guard

Writing this loop by hand is the failure mode, so the tree does not rely on people remembering.
`RebaseLoopsWaitTest` requires that every commit-with-rebase loop either uses `SyncRetry` or carries a
`RETRY-POLICY:` note saying why it does not — because "does this loop wait?" cannot be answered statically when
some loops genuinely cannot race, but "was the question asked?" can.

It has needed widening three times, and each widening found another instance: the same defect has been written
**ten times** in this repository, across the Java client, the EMF handle, a sample, the test harnesses, the
browser client, and a benchmark that reconciled with `headOf` rather than `update` and so was invisible to the
guard's original vocabulary.
