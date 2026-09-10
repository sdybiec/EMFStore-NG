# Locked sync in the browser

*For developers building on the browser SDK, and for the teams running the server behind it.*

`WorkspaceHost.syncLocked` runs **update-then-commit inside the server's `sync` lock**, so no other writer can
land anything between the two steps. It is the pessimistic counterpart to `commitWithRebase`, and it exists
because the browser tier had no way to say "these two steps are one".

---

## 1. What it closes

The facade's ordinary `sync` does the same two steps *unlocked*, and in the browser it is weaker than that
sounds: `update` and `commit` are **two separate worker RPC calls**. Another client can commit between them and
nothing notices; and because they are separate messages, the pair is not atomic even locally.

For most pushes that is fine and preferable — see the next section. It stops being fine when writers must not
interleave at all: an approval step, a generated section rewritten wholesale, anything where a peer's commit
landing mid-sequence produces a state neither client intended.

## 2. Choosing between the two paths

| | `commitWithRebase` | `syncLocked` |
|---|---|---|
| Order | commit first, reconcile only if the base was stale | update, then commit, both inside the lock |
| Blocks other writers | never | yes, for the length of the section |
| Crash recovery | **exactly-once** — the durable idempotency token de-duplicates an already-committed change | ordinary |
| Fails with | a hard conflict, or exhaustion after the retry budget | a hard conflict, or a lost lease |

**`commitWithRebase` is the default and should stay the default.** Committing first is what makes recovery after
an uncertain commit exactly-once: the durable token (spec §14.3) de-duplicates this client's own already-landed
change *before* an update could re-merge and double-apply a non-idempotent operation. Reach for `syncLocked`
when interleaving is not merely awkward but wrong, and accept that a contended project then serializes.

## 3. Three different locks, three different scopes

The browser tier holds three locks with similar names and completely different reach. Conflating them is the
most common source of confusion here.

| Lock | Scope | Enforced by | Surfaces as |
|---|---|---|---|
| Workspace single-writer | one workspace, one browser | an OPFS sync access handle | `WorkspaceBusyError` when a second tab opens it |
| Cross-tab write lock | one workspace, one browser | Web Locks, over `WORKSPACE_HOST_MUTATING_METHODS` | nothing — mutations queue |
| The `sync` lock | one project, **all clients everywhere** | the server | a locked conflict, or a lost lease |

Only the third one is what this note is about, and only the third one is visible to anyone outside the browser
that holds it. `syncLocked` is on the mutating list, so it takes the cross-tab lock as well — a second tab's
mutation waits rather than interleaving locally.

## 4. Using it

```ts
const out = await ws.syncLocked("locked save");
if (out.phase !== "commit") {
  // a hard conflict stopped it before the commit; nothing was committed and the lock is already released
}
```

The runnable version, with all three refusals handled, is the `locked-save` recipe in
[vellum-web-cookbook.md](../vellum-web-cookbook.md).

**The endpoint has to be able to take the lock.** `acquireLock` and `releaseLock` are required; without them
`syncLocked` refuses outright rather than quietly running unlocked. `renewLock` is optional — an endpoint
without it simply runs on the lease it was granted, which is what happened before renewal existed.

The lock is released in a `finally`, so an aborted update releases it too. A lock held past a failure blocks the
project for the whole remaining lease, for nothing.

## 5. The lease, and losing it

The lock is a lease and the section renews it on a timer — every 10 seconds by default, tunable through the
host's `leaseRenewalMillis`. The mechanism, and why it has to be a heartbeat rather than one extension at the
end, is in [lease-renewal.md](lease-renewal.md).

When the lease is lost anyway, the browser raises `LeaseExpiredError` carrying how long the section ran. The
distinction it draws is the actionable part:

> An ordinary lock refusal means **wait**. A lost lease means **redo the whole sync** — the merge was computed
> against a project this client no longer owned, so resending it would be resending a merge against the wrong
> base.

That is a proof rather than a guess: inside its own lock a client *is* the owner, so a locked refusal at that
point has exactly one possible cause.

## 6. Errors now survive the worker boundary

This matters to anyone writing a `catch` in a browser app, and it was broken until recently.

Every workspace verb runs in the Web Worker, and `postMessage` structured-clones its payload. A clone of an
error is not an instance of its class — the prototype does not travel — so an error thrown in the worker used to
arrive on the main thread as a bare `Error` carrying only a name and a message. **Every `instanceof` check
against it was false**, and every field the class added was gone.

Errors now cross as a wire form carrying the class by name plus the fields it adds, and are rebuilt on arrival.
So the branch an application actually wants to write works:

```ts
catch (error) {
  if (error instanceof LeaseExpiredError)   { /* redo the sync */ }
  if (error instanceof LockUnavailableError) { /* someone else is saving; wait */ }
  throw error;                               // not contention — an outage, or a bug
}
```

Two things stayed deliberately unchanged. A failure that is **not** a Vellum error — a `TypeError` from a bug —
revives as a plain `Error`, so `instanceof VellumError` keeps meaning what it says. And an unrecognised class
falls back rather than throwing, so a main thread running an older bundle than its worker gets a less useful
error instead of a broken one.

## 7. The optimistic path waits now too

`commitWithRebase` used to retry a refused commit 64 times with **no delay between attempts**. Every attempt
re-reads head and re-merges, so all the contenders re-asked the instant whichever peer won the race landed;
measured on the Java tier at 100 clients on one project, that shape left 98 of 100 landing nothing.

It now backs off with jitter, and its budget is a **wall-clock deadline** (30 s by default) rather than a count
of attempts — how long an attempt takes is a property of the datastore, so a count generous against one server
is silently lossy against another. Exhaustion raises `SyncNotConvergedError` carrying the attempts made and the
time spent; many attempts over a short span is contention, and few over a long one is a saturated server.

It also reads the conflict's reason. A commit refused because **another client holds the sync lock** is not
stale — the head has not moved, and updating cannot release someone else's lock — so that branch waits and
re-commits without the round trip. `already-exists` and `last-admin` are not contention at all and propagate.

## 8. Operating it

There is no browser-specific server setting: the lock, its lease and its metrics are the server's, and
[lease-renewal.md](lease-renewal.md) covers them. Two things are worth knowing on the operations side anyway.

- **The first two locks in §3 are invisible to you.** They are per-browser and enforced client-side, so a user
  blocked by another of their own tabs produces no server-side signal at all. A support report of "it says the
  workspace is busy" is not a server condition.
- **A contended project serializes when clients choose the locked path.** Refusals grow with writer count, and
  the queue in front of the lock is what a user waits for. If `vellum_commit_locked_rejections_total` climbs,
  the question is which applications are calling `syncLocked` and whether they need to.
