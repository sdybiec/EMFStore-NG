# Lease renewal on the sync lock

*For developers integrating a Vellum client, and for the teams running the server.*

The `sync` lock is a **lease**, not a mutex. A holder that dies must not block a project forever, so the server
grants the lock for a bounded time — 30 seconds by default — and takes it back when that time is up whether or
not the holder is finished. Renewal is how a holder that is alive and still working says so.

---

## 1. Why a lease expires under a working client at all

From the server's side, **a slow holder and a dead one look identical**. Both are silent. The lease exists
because the second case must not strand a project, and its cost is that the first case gets punished for it: a
sync that runs longer than its lease loses the project to the next caller and is refused at commit, having done
its update, its merge and its change package for nothing.

Nothing is corrupted when that happens — the pending edits are intact and the next sync carries them — which is
exactly what makes it easy to miss. What is lost is *work*, and the user sees a save that failed for no reason
they can act on.

Before renewal, the only defences were to make the lease long enough for the worst honest sync (which lengthens
every recovery from a genuinely dead holder by the same amount) or to keep every critical section short enough
to fit (which is not something a library can promise on an application's behalf).

## 2. Why it has to be a heartbeat

The first design was a single extension between the update and the commit — renew once, at the point the section
is known to be long. **That cannot work**, and the reason is worth stating because it is the whole shape of the
feature:

> By the time a slow step has finished, the lease it consumed is already gone. The server refuses to renew a
> lapsed lease, so the one call that would have saved the sync is the one call guaranteed to be too late.

Renewal has to happen *while* there is still a lease to extend. So the client renews on a timer for as long as
the critical section lasts, and stops when it ends.

## 3. What the server will and will not renew

`LockManager.renew` is a **continuation of a tenure**, never a resurrection of one. Both stores —
`InMemoryLockStore` and `JdbcLockStore` — apply the same three conditions, and the JDBC one does it as a single
conditional `UPDATE` so it is atomic against a competing acquire:

| Condition | Why it is there |
|---|---|
| the token id matches | a *different* tenure of the same project is not this caller's to extend |
| the owner matches | the obvious one |
| the lease has **not** already lapsed | between expiry and this call, another client could have taken the project, committed and released — re-extending would hand the lock back with no sign anything had happened |

A renewal that fails returns nothing and changes nothing. The caller is not told to stop: there is no useful
action to take from inside a timer, the merge in flight cannot be safely abandoned, and the loss is reported
where it can be *proved* — at the commit.

**The token id is preserved across a renewal.** The token the caller acquired stays valid for release, so
nothing in a caller's `finally` block has to be rewritten to track a rotating identity.

## 4. What the clients do

Both tiers renew every **10 seconds** by default — comfortably inside the 30-second lease, and far above any
measured hold, so an ordinary sync finishes long before the first beat is due and pays only for scheduling and
cancelling one timer.

- **Java** — `SynchronizationController.sync` starts the heartbeat after acquiring and stops it in the same
  `finally` that releases. One shared daemon thread serves the whole process, so a heartbeat costs a queue entry
  rather than a thread. Tune with `withLeaseRenewalEvery`; `ZERO` disables it.
- **Browser** — `WorkspaceHost.syncLocked` does the same over the `renewlock` route, tunable through the host's
  `leaseRenewalMillis`.

### When the lease is lost anyway

Inside its own lock a client **is** the owner, and the server's held-by-another check compares against the
owner — so a `LOCKED` refusal *at that point* has exactly one possible cause. That is a proof, not an inference,
and it is why the failure is named rather than passed on as a generic conflict:

- Java raises `SyncLeaseExpiredException`, carrying how long the critical section actually ran.
- The browser raises its `LeaseExpiredError` equivalent, carrying the same number.

The distinction matters because the remedy differs. An ordinary lock refusal means *wait*. A lost lease means
**redo the whole sync** — the merge was computed against a project this client no longer owned, so resending it
would be resending a merge against the wrong base.

## 5. Operating it

| Setting | Default | Notes |
|---|---|---|
| `vellum.sync.lock-lease` | `30s` | Server-side. Shortening it speeds recovery from a dead holder and narrows the margin for a slow one. |
| Java renewal interval | `10s` | `SynchronizationController.withLeaseRenewalEvery` |
| Browser renewal interval | `10s` | the host's `leaseRenewalMillis` |

**Keep the renewal interval well under the lease.** They are a pair: an operator who shortens
`vellum.sync.lock-lease` below a client's renewal interval has made the heartbeat slower than the thing it keeps
alive, and every long sync will fail exactly as if renewal had never been added.

### What to watch

- `vellum_commit_locked_rejections_total` — commits refused because the project was locked.
- `vellum_lock_stale_breaks_total` — leases broken because they had expired.

**These two rising together is the signal.** On the locked path a refused commit is not routine noise, and with
renewal in place it is rarer still, so a nonzero and climbing count is worth investigating rather than
absorbing. It means sections are outrunning a lease that is now actively being kept alive — which is either a
lease shorter than the project's honest sync time, or a critical section doing something that does not belong
inside it. An interactive merge is the classic version of the second, which is why the policy-taking overload
refuses an interactive policy outright.

### Sizing it against what was measured

`HundredClientContentionBenchmarkTest` measures the lock *held* window separately from the queue in front of it,
because conflating the two overstates the risk badly. Held time stays well under a second even at 5,000 elements
with 100 clients contending — hundreds of times inside a 30-second lease.

So **renewal is insurance against a tail, not a routine cost**. What a user waits for on a contended project is
the queue, not the lock; see [deployment-sizing-and-tuning.md](deployment-sizing-and-tuning.md) for that side of
the picture.

## 6. What this deliberately does not do

- **It does not make the lock blocking.** Acquisition still refuses a contender immediately; renewal is only for
  a lock already held.
- **It does not bound a misbehaving client.** A client that keeps renewing keeps the project, exactly as one
  that keeps re-acquiring always could. The rate limiter is what bounds that, not the lease.
- **It does not decide anything for the caller.** A failed renewal is swallowed inside the timer, and the
  consequence surfaces at the commit where it can be stated as a fact.
