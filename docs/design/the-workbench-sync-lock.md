# The workbench's Sync holds a lock on the display thread

*The decision was taken and **option C is implemented**: the workbench's Sync no longer holds a lock and no
longer runs on the display thread. `SyncHandler#execute` has left
`display-thread-transport-calls.txt`, which is now four entries, none of them reachable by a fix.*

*This note is kept as written — the argument, the options, the measurement, and its own mid-course correction —
because what it was for was making the decision checkable, and a note rewritten after the fact to look like it
always knew is worth nothing. §9 records what was built.*

`SyncHandler#execute` is the last entry on `display-thread-transport-calls.txt` that a fix could remove. The
other four are stated contracts or a derived false positive; this one the inventory describes as needing *"a
design, not a fix"*, and that was where it stopped. This is the design, as far as it can be taken without
taking the decision.

---

## 1. What the freeze actually is

`SynchronizationController.sync` is an **update-then-commit inside the server's lock**:

```java
LockToken token = server.acquireLock(projectSpace.projectId(), clientId);
Runnable stopKeeping = keepLease(token);
try {
    UpdateResult update = update();                       // round trip, and it MUTATES the local model
    if (update.isConflict()) { return syncConflict(...); }
    return settle(doCommit(log, clientId), heldFrom, ...); // second round trip
} finally {
    stopKeeping.run();
    server.releaseLock(projectSpace.projectId(), token);
}
```

The workbench calls it from `SyncHandler#execute` on the display thread, so the workbench is unresponsive for
two server round trips. Two details matter and neither is obvious from the call site:

- **The lock is per-project, not server-wide.** `acquireLock(projectSpace.projectId(), …)`. The blast radius is
  the other writers of that one project. The inventory's phrase "fleet-wide" is right about *who waits* and
  overstates *how much of the fleet*.
- **The lock has a lease, renewed from a daemon thread.** `keepLease` schedules on
  `SynchronizationController.LEASE_KEEPER`, renewing every 10 s against a 30 s default lease. So a long hold
  does not silently lose the lock — the keeper is not on the display thread and keeps renewing while the UI is
  blocked.

## 2. Why the obvious fix is not available

Two moves suggest themselves and the inventory already rejects both: running the whole thing on a worker races
editing, because the update mutates the model; and hopping the apply back onto the display thread holds the
lock behind the SWT event queue.

**The second is not merely bad taste — the kit already refuses the same thing one layer down.** The
policy-taking overload throws on an interactive policy:

> `sync cannot use an InteractiveMergePolicy — it would hold the sync lock across user prompts; resolve
> interactively via update/resolve, then sync to commit`

Holding the lock across the event loop is holding it across whatever the event loop is doing, user prompts
included. So option two is ruled out by an invariant this project already enforces, not by a judgement call —
and the error message names the alternative in its own words: **update first, then commit.**

## 3. The project has already decided this, in the other direction, for the browser

[browser-locked-sync.md](browser-locked-sync.md) is the same trade-off, settled. The browser tier has both
paths, and:

> **`commitWithRebase` is the default and should stay the default.** Committing first is what makes recovery
> after an uncertain commit exactly-once: the durable token (spec §14.3) de-duplicates this client's own
> already-landed change *before* an update could re-merge and double-apply a non-idempotent operation. Reach
> for `syncLocked` when interleaving is not merely awkward but wrong.

So the sharp question is not *"invent a trade-off for the workbench"*. It is:

> **Why does the workbench default to the path the browser tier documents as the non-default, and should it?**

That reframing carries an argument the display thread has nothing to do with: the optimistic path is
**exactly-once under an uncertain commit** and the locked path is *"ordinary"* crash recovery. The workbench
currently takes the weaker recovery and pays a freeze for it.

## 4. What exists already, and what does not

| piece | Java client | browser tier |
|---|---|---|
| lock-free `commit(log)` | **yes** — `SynchronizationController#commit`, `doCommit(log, null)`, takes no lock | yes |
| `update()` / `fetchUpdate()` + `applyUpdate()` split | **yes**, and the workbench already uses it off-thread in `UpdateHandler` | yes |
| rebase onto a moved head | **yes** — `ProjectSpace#rebaseTo` | yes |
| durable idempotency token | **yes** — `ProjectSpace#commitToken`, `PendingLogHeader.commitToken` | yes |
| the **composed** commit-first-then-rebase operation | **yes** — `WorkspaceProject#push` | yes — `commitWithRebase` |

**This table's last row said "no" when this note was first written, and that was wrong.**
`WorkspaceProject#push` is the composed operation and has been all along: it commits optimistically, returns on
`COMMITTED` / `NOTHING_TO_COMMIT`, throws on `INVALID`, and on `REJECTED` distinguishes *locked by another
client* (wait, re-commit — updating cannot release someone else's lock) from *stale base* (update under the
policy, wait, re-commit), throwing `PushConflictException` with the live inbox if the policy declines. It runs
under a `SyncRetry` budget with `SyncWait` backoff and ends in `SyncNotConvergedException`. The surrounding
machinery is there too — `SyncRefusal` folds the two refusal shapes into one value, and its own javadoc names
`push` and `syncWhenFree` as *"the golden-path verbs [that] already make those decisions"*.

So nothing needs lifting, and §5's option C was mis-stated. **The composition exists; it is bound to the wrong
stack.** `push` is written against `WorkspaceSdk` (the `workspace` SDK layer), while the workbench reaches the
server through `SyncGateway` → `SynchronizationController`. Two parallel stacks, one loop, reachable from one of
them.

## 5. The options

**A — status quo.** Keep the locked Sync and the freeze. Costs nothing, decides nothing, and leaves the last
removable inventory entry in place.

**B — compose the optimistic path in the workbench.** `commit(log)` under `BackgroundWork`; on a stale-base
rejection, update and retry. Removes the entry, because `commit` is lock-free and mutates nothing locally until
the server confirms, so the whole thing can live on a worker. **The cost is a second copy of a composition the
browser already owns**, and this project's recent history is a series of entries about exactly that.

**C — make the existing loop reachable from the workbench's stack**, and call it off the display thread. As
first written this option said "lift `commitWithRebase` into the Java client", which was wrong for the reason
§4 now records: the loop is already here as `WorkspaceProject#push`. What it is not is reachable — it is
written against `WorkspaceSdk`, and the workbench is on `SyncGateway`.

The shape that avoids a second copy: extract the loop so it depends on neither stack — a commit function, an
update function, a conflicts supplier, a retry budget — in `repository-client`, where both can see it
(`clientkit` depends on `client`, so a loop in `clientkit` could not serve `WorkspaceProject`). Then
`WorkspaceProject#push` delegates to it, and the workbench reaches it through `SyncGateway`, whose seam already
exposes `commit`, `update` and `conflicts` — **no new gateway method is needed.** One composition, two callers.

Removes the inventory entry as a side effect, because the loop's commit is lock-free.

## 6. The measurement, which was already in the tree

`HundredClientContentionBenchmarkTest` (gated: `-Dvellum.bench=true`) runs **both modes** — *locked sync* and
*optimistic update+commit* — at several project sizes, 100 clients × 5 edits on one project. One run,
2026-11-07:

| books | mode | attempts per landed edit | p95 to land an edit | stale-base rejections | lock contention |
|---|---|---|---|---|---|
| 200 | locked | 2.88 | 530 ms | 0% | 65.3% |
| 200 | optimistic | **2.00** | **211 ms** | 50.1% | — |
| 200 | locked | 2.17 | 172 ms | 0% | 53.9% |
| 200 | optimistic | **2.09** | **150 ms** | 52.2% | — |
| 1000 | locked | 2.97 | 589 ms | 0% | 66.4% |
| 1000 | optimistic | **2.59** | **544 ms** | 61.4% | — |
| 5000 | locked | 6.61 | 2719 ms | 0% | — |
| 5000 | optimistic | **4.90** | 2837 ms | 79.6% | — |

Both modes land all 500 commits, with perfect fairness in every row (min 5, max 5 edits per client). The
refusals do not disappear in the optimistic mode; they **move**, from lock refusals to stale-base rejections,
at a comparable rate.

**Read this as "optimistic is not worse", not as a speedup.** The pairs are within-run, which is the only
comparison this project trusts — but the two 200-book locked rows are the *same workload in the same JVM* and
differ by 2.88 vs 2.17 attempts and 530 vs 172 ms, so the run-to-run spread is larger than most of the
gaps. What survives that spread is the direction: optimistic needed fewer attempts per landed edit in **all
four** pairs.

## 7. What the measurement cannot say

**It has no network in it.** A p50 of 0.05–0.34 ms to land an edit is an in-process benchmark. The workbench's
problem is a *freeze over a real round trip*, and this says nothing about that. It answers the contention half
of the decision — *does the server cope without the lock?* — and the freeze half is answered by structure
rather than by numbers: `commit` is lock-free, so it can leave the display thread.

**It does not model an uncertain commit**, which is the browser tier's actual reason for preferring the
optimistic path. Nothing here measures the exactly-once property; it is read from spec §14.3 and from the
browser note.

**And it is one run.** Three repeats would be the minimum before quoting any single figure as this project's,
per the Timing section of `CLAUDE.md`. The table above is a dated observation and the command is the authority:

```
mvn -B -ntp -pl repository-integration-tests test \
  -Dtest=HundredClientContentionBenchmarkTest -Dvellum.bench=true
```

## 8. Recommendation

**C**, and not because of the display thread. The freeze is the cheapest of the three arguments for it: the
workbench currently takes *"ordinary"* crash recovery where the browser takes exactly-once, maintains a
pessimistic default its sibling tier documents as the exception, and pays a two-round-trip freeze for the
privilege. The inventory entry would clear as a side effect.

What stops this being a fix: Sync's contract changes from atomic-under-lock to optimistic-with-retry, and a
user who loses the race is told to update and sync again — which is, notably, *the message the current Sync
already shows on a conflict.* That is the whole of it. The first version of this note also listed "the composed
operation does not exist in Java", which was simply false — see §4. The decision is smaller than this note
first made it look, and the correction is left visible because a design note that quietly grew easier is one
nobody can audit.


---

## 9. What was built

**Option C, as §5 restates it.** The loop moved out of `WorkspaceProject#push` into `RebasingPush`, which takes
its four steps as an interface and knows neither stack; `WorkspaceProject#push` delegates to it with behaviour
unchanged (252 `repository-client` tests green across the move). `CommitViewModel#push` is the kit-side caller,
and `SyncHandler` runs it under `BackgroundWork`.

**No new gateway method was needed**, as §5 predicted: `SyncGateway` already exposed `commit`, `update` and
`conflicts`.

**The one thing §5 did not anticipate**: the update inside the loop still mutates the model, so it cannot simply
go to the worker with the rest. `CommitViewModel#push` therefore takes the update as a **parameter** — the
workbench passes a lambda that fetches on the worker and marshals only the apply back with `syncExec`, which is
the division `UpdateHandler` already made, and a headless caller passes the gateway's own `update`. That is why
the signature has a `Supplier<UpdateResult>` in it rather than reading one off the gateway.

**A failure mode arrived with the retry.** `SyncNotConvergedException` could not happen before, because the
locked sync did not retry. The handler reports it as *"still busy"* and leaves the pending intact.

### 9a. And what it did NOT buy, found by the test that was written to confirm it

The section above was written from the implementation. A test against a real server was then written to close
the gap this note had already named — *nothing exercised the new Sync against a real server* — and it
**contradicted the claim.** `TheWorkbenchSyncAgainstARealServerTest` is that test and it now pins the truth.

**The rebase rounds are unreachable through a default gateway.** A round needs `update()` to answer anything
but `CONFLICT`, and `ControllerSyncGateway`'s controller detects conflicts with `AlwaysConflictDetection` — spec
§8.3's coarse Phase-3 default, whose rule is *any* incoming change against *any* local pending change. Inside
the loop both are non-empty by construction: the pending is what the push is trying to land, and a moved head
is why it was refused. So the first stale-base refusal becomes a `PushConflictException` rather than a second
attempt, and a moved head reports a conflict exactly as the locked `sync` did.

**What the workbench actually gained is the order, and the thread.** `sync` ran `update()` *before* its commit
every time, so a peer's commit made it conflict even when a plain commit would have landed; the new path tries
the commit first and only looks at the head if the server refuses. And the whole call is on a worker whichever
branch it takes, which is the inventory entry. Nothing regressed — the conflict outcome is the one that was
there before.

**The loop is still right**, and becomes more than commit-first the moment a finer detection is the default. The
test's wait-count assertions are written so that *becoming reachable* fails them, with a message saying to come
back here — which is the only way a note like this survives a change it predates.

*§9 above is left as written. It was accurate about what was built and wrong about what that bought, and a
design note that edits its own optimism away is one nobody can audit.*

**And one thing was deliberately not done.** `PushConflictException` carries the live inbox, so Sync could open
the Merge Wizard directly instead of telling the user to Update first. It still tells them, because that
changes what Sync *does*, where everything else here changed only which thread it does it on. The inbox is on
the exception whenever somebody wants that.

*That deferral was then reversed on §9a's own evidence — see §10. It is left as written because the deferral was
correct given what §9 believed, and the thing that changed was not the code but what a measurement said about
how often this path is taken.*

## 10. The conflict path became the common path, so it became interactive

§9a deferred opening the Merge Wizard from `SyncHandler`'s conflict branch on a cost/benefit judgement, and the
same paragraph destroyed the premise that judgement rested on. The deferral assumed a conflict is the rare
outcome of a Sync. §9a establishes that through a default gateway **every moved head is a conflict** — so for
any project a second person is also working on, the conflict branch is the *ordinary* outcome, and every one of
them cost the user a dismissed warning plus a trip to Update → Merge Wizard → Sync to reach the step that was
always next.

**What changed.** The branch now opens the wizard over the inbox the exception carried, and on a resolved merge
lands the message the user already typed.

**Three things made it cheap**, and they are the reason this is a short section rather than a design: the live
`ConflictInbox` is already on the exception, so there is no new round trip; `MergeActions` already existed,
shared between `UpdateHandler` and the auto-update reaction; and the branch is the only call site.

### 10.1 The re-attempt is the loop finishing, not a new behaviour

Landing the commit after the merge is the part worth arguing, because it looks like scope that crept in. It is
not: `RebasingPush`'s stale-base branch *already* answers a moved head by updating and re-committing, and it
threw only because the gateway's policy **declined** to resolve. The wizard is that policy answering — later,
and by asking a person. Stopping at the resolution would leave the typed message uncommitted and send the user
back to Sync for the attempt the loop was in the middle of making, which relocates the papercut instead of
removing it.

**One wizard per invocation, though.** If the head moves again while the merge is open, the re-attempt is
refused too and that is reported rather than re-entered. `SyncRetry` bounds the *automatic* attempts precisely
because nothing bounds a human, and re-entering would hand a busy project a sequence of wizards whose only exit
is Cancel.

### 10.2 Two round trips became one, and re-reading would have been a bug

`MergeActions.readConflicts` forks its read because `SyncGateway.conflicts()` is a server round trip wearing an
accessor's name — the finding that put two call sites on the display-thread inventory. The Sync path needs none
of that: **the exception already paid for the trip.** So there is a second method, `MergeActions.describe`, with
no shell, no task name and no fork, and re-using `readConflicts` here would have been wrong rather than merely
wasteful — the head can move again between the refusal and the wizard, and the user would then be shown
conflicts their push was not refused for.

### 10.3 What the tests say, and what they cannot

`TheSyncConflictOpensTheMergeWizardTest` drives the real handler against a real in-process server with a real
peer commit: the wizard opens, dismissing it commits nothing and leaves the change pending, and finishing it
lands the typed message with no second Sync and no second prompt. The peer edits a **different element**, so
the only thing wrong in the fixture is that the head moved — the §9a condition exactly, rather than a
hand-built collision.

That test has to **turn realtime off**, and the reason is worth recording: auto-update defaults to
`applyImmediately`, so the peer's version would be pushed to the workbench and applied before Sync was ever
invoked, and that apply would itself conflict and open this same wizard through
`WorkbenchAutoUpdateReactions`. The test would then pass while proving nothing about `SyncHandler` — a wizard it
did not cause, asserted as its own.

**What it does not cover**: the decision rows. The fixture's conflict has no semantic collision, so the wizard
opens with nothing to choose and Finish already enabled. That is the right fixture for *this* claim — which
branch runs, and what it leaves behind — and it means this test says nothing about choosing sides under a
genuine collision.

*That sentence first ended "which is `MergeWizard`'s own business and has its own tests", and the claim was
checked afterwards rather than before. It was true of the machinery and not of the page: `MergeSessionTest`
covers per-conflict choices, keep-all-local, keep-all-incoming and an unresolved row aborting, and
`MergeWizardAppliesOffTheDisplayThreadTest` builds a non-empty `Decision` and drives the choice through the
prompt — but no test drove the wizard page's own widgets, on this path or any other. Narrowed rather than
deleted, because the original wording would have left a reader believing a gap was covered.* **That gap is now
closed, by §10.5 — which is what a correction is supposed to lead to rather than the end of the matter.**

### 10.5 The collision cases, and what writing them found

Two further cases drive the page itself — the table and its four buttons — through a Sync whose peer edited the
**same element and the same attribute**. The row starts unresolved with Finish disabled, "Keep Mine" resolves it
and the landed version carries the local value; "Keep Theirs" discards the local edit instead.

**The `ConflictSurface` and the coarse boolean are different things**, and this is where that becomes legible.
`AlwaysConflictDetection` only answers yes/no — §9a's whole point — while the wizard's *rows* come from the
gateway's `ConflictSurface`, which pairs by element and feature and is independent of it. So the moved-head
fixture opens a wizard with **no rows** and the colliding one opens with exactly one. Both are refusals; only one
is something to resolve. A reader who had only §9a would reasonably expect the wizard to be decorative under the
Phase-3 default, and it is not.

**A composition that could have failed, and does not.** The inbox is computed when the push is refused;
`resolveWith` recomputes the incoming span, so the `Decision` the prompt is asked about is a *different object*
from the one the row was built from. `MergeSession.prompt` matches by `equals` and returns `null` — abort — on an
unknown decision. It works only because `Decision` is a record over operations with real value equality. Had
either been identity-based, the merge would abort with the wizard left open and nothing would say why, which is
why that case asserts the **landed value** rather than the dialog closing.

**And "Keep Theirs" reaches `RebasingPush`'s `NOTHING_TO_COMMIT` arm through a UI for the first time.** Accepting
the incoming side drops the pending operation, so the re-attempt has nothing to commit and the loop answers with
the base it was given rather than a new version.

**One wording question is open rather than settled**, and it belongs here because the honest place for an
unresolved UI question is the design note. On that path Sync reports *"Synced ⟨project⟩ at ⟨version⟩"* for a
version the user did not create, with nothing of theirs in it — the edit they just chose to discard. It is not
false; the project *is* synced. But it reads like their change landed, and a user who clicked "Keep Theirs"
without reading the row could walk away believing their work is on the server. The test deliberately asserts the
**workspace and the server** rather than the sentence, so improving the wording does not break it.

### 10.4 The badge, and one branch that is reasoned rather than observed

The first version of the conflict branch cleared the conflicted badge when the merge applied and stopped. The
clear is right — the conflict the wizard was opened for did resolve — but a refused re-attempt is a **new**
unresolved conflict, and the handler was reporting it in a dialog while leaving the project unbadged. A dialog
is dismissed; the badge is what the Model Explorer decorates and the Vellum menu reads. So the badge is set when
the conflict appears, cleared when the merge applies, and **set again** if the re-attempt is refused.

**A peer landing while the wizard is open does not reach that branch**, which is worth knowing because it is
the obvious way to try to provoke it and it was tried. `ControllerSyncGateway.resolveWith` is
`controller.update(new InteractiveMergePolicy(prompt))` — a *fresh* update against whatever the head is when
Finish is clicked, not a replay of the inbox the refusal carried. So that version is absorbed by the merge, the
re-commit lands on a head that already includes it, and the Sync succeeds. The third case in
`TheSyncConflictOpensTheMergeWizardTest` pins exactly that, having been written to assert the opposite.

**So the re-badge is reasoned, not observed.** Reaching it needs a peer to land *after* the apply and *before*
the re-commit, and nothing in this harness can get inside `land()`. The branch provably exists — `land` is
declared to throw `PushConflictException` and the first case proves it throws — which is what separates this
from the `StartLocalServerHandler` `finally` the ledger declined on falsifiability grounds, where no reachable
throw could be found at all. An untestable branch and a nonexistent one are different things.
