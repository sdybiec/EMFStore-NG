# Client progress and cancellation

**Status:** §6 steps 1, 2, 3 and 4 built (4 in part) · **Built:** the non-mutating work of all three handlers runs off
the display thread through `BackgroundWork`; every retry loop reports each wait before taking it, through
`SyncWait`; `ProgressSink` is the toolkit-free progress seam, bound in the RCP and produced by blob upload;
`update` is split into a fetch and an apply, so its round trip leaves the display thread and its apply reports a
real denominator · **Not built:** step 5, and `commit`'s denominator — which §2 was wrong about, and the mutating phases of Update and Sync, which §6 step 1 turns out not to cover · **Scope:** the client tier and its three
frontends (Workbench, CLI, browser) · **Depends on:** nothing new on the server — every signal this note wants
already exists somewhere in the client.

Some Vellum client actions take a while. A checkout materializes a project and writes a snapshot; an update
fetches a span and merges it; a `syncWhenFree` waits out another client's lock. This note is about what the user
sees while that happens, and what they can do about it.

It began as a proposal, and the one thing it recommended doing first is not a progress API at all.
That step is now partly built, and building it moved the boundary the note had drawn — see §6a.

## 1. What exists, and what it actually covers

**There is no client-side progress plumbing.** `IProgressMonitor` appears in this repository only in the EMF
sample editor, in two local-generation handlers (`LoadSampleLibraryHandler`, `GenerateExtendedLibraryHandler`),
and in `MergeWizard`, which explicitly sets `setNeedsProgressMonitor(false)`. Nothing in `repository-client` or
`repository-clientkit` takes a monitor, reports a step, or accepts a cancellation request.

Three things exist that a design would build on:

- **`WorkbenchSession.traced`** brackets the long actions already — `traced(op, projectId, action, summary)` and
  `tracedVersioned(...)`, at **three call sites**: `CommitHandler`, `UpdateHandler` and `SyncHandler`. It exists
  for the Sync Trace, so it times the action and records its outcome, and does nothing while it runs.
- **`UiExecutor`** (`clientkit/host`) is the toolkit-free thread-hop seam — `async(Runnable)` / `sync(Supplier)` —
  which the RCP binds to SWT's `Display` and a headless embedder binds to `DirectUiExecutor`. It is the
  precedent for how this codebase writes a seam that three frontends bind differently.
- **A progress vocabulary, on the server side.** `api.admin.Job` carries `type`, `target`, `status`, `total`,
  `completed` and `cancelRequested`, with `AdminHttpClient.cancelJob` over `POST /admin/jobs/{id}/cancel`. It
  describes server work, not client work, but it is a shape already in the product.

### The fact that reframes the question

`SyncHandler.execute`, `CommitHandler.execute` and `UpdateHandler.execute` call `tracedVersioned` **directly, on
the UI thread.**

So today a long sync does not render a bad progress bar. It freezes the workbench, and the window manager draws
the not-responding ghost over it. An `IProgressMonitor` threaded into a call that still blocks the SWT event loop
would repaint exactly nothing: the monitor's own widget cannot be painted by the thread that is busy.

> **The first question is not which progress API. It is where the work runs.** Progress is what you can report
> once there is somewhere to report *from*; the freeze is the defect, and it is a separate one.

## 2. Where progress is actually knowable

A progress design is mostly decided by where a real denominator exists, because everywhere else the only honest
options are a label and a spinner.

| Action | Denominator | Known when |
|---|---|---|
| `commit` | ~~pending operation count~~ **none** | the count is known; the work is one round trip — see §6d |
| `update` | operations in the fetched span | after the fetch — indeterminate, then determinate |
| `checkout` / `share` | element count | after materialize, before the snapshot write |
| `syncWhenFree` | `SyncRetry` attempts and deadline | up front — and it is the interesting one |
| blob put / get | none | `BlobTransport` is `byte[]` in, `byte[]` out |
| `exportHistory` / `importHistory` | none | the gateway exchanges an opaque `byte[]` |

Two things fall out of that table.

**The two byte-scale operations cannot report progress without a seam change.** `BlobTransport.putBlob(byte[])`
and `getBlob(String)` pass whole arrays, so there is no point inside them at which anything is partly done. That
is a deliberate simplicity elsewhere and a hard floor here: byte-level progress on attachments requires a
streaming transport first, which is its own note.

**Most of the wait is not work.** It is waiting — `SyncRetry` backoff, a lock lease held by another client, a
load-shed 503. A determinate bar over "operations applied" would sit at zero for the whole interesting part of a
contended sync and then jump to full. The signal a user actually needs there is not a percentage.

### The best progress text in the system already exists, and only prints on failure

`SyncRetry.Budget` exposes `attempts()` and `elapsed()`. `LockUnavailableException` carries `holder()` and
`remainingLeaseMillis()`. `WorkspaceSdk.describe` already composes them into

```
last refused by bob, whose lease had 28000 ms left
```

and that string is used in exactly one place: the `SyncNotConvergedException` thrown when the budget is spent.
Everything needed to say *"waiting for bob — attempt 3, retrying in 4s"* is computed on every refusal and
discarded, and the user is told only after the operation has given up.

> A diagnostic that exists and is only shown on failure is not a diagnostic, it is an epitaph.

## 3. Options — the reporting seam

### A. Widen `traced`

Give the existing bracket a progress handle. It already wraps the right three call sites, and nothing else
changes.

*Against:* `traced` is `WorkbenchSession`, so it is RCP-only — the CLI and the browser get nothing. And it wraps
the action from outside with no view into it, so it can carry a label and a spinner and never a denominator. It
also couples progress to the diagnostics recorder, which is off unless the Developer perspective is open; a
progress seam that is only live when somebody is debugging is the wrong dependency.

### B. A toolkit-free `ProgressSink`, beside `UiExecutor`

A seam in `clientkit/host` passed into the long operations: begin a task, name a step, report *n of m*, finish.
Each frontend binds it — the RCP to an `IProgressMonitor`, the CLI to a line, the browser to an event.

*For:* it is the only option that serves all three frontends, and it is the shape this codebase already uses for
exactly this kind of problem. `UiExecutor`'s javadoc argues the case in full and the argument transfers without
modification.

*Against:* signatures change. `WorkspaceSdk` and `ControllerSyncGateway` grow either a parameter or an overload
per long operation, and overload sprawl is a real cost in a façade whose job is to be small.

### C. An observer on `ClientHealth`

Progress as another event stream beside the state and reachability listeners. No signature changes anywhere.

*For:* free at the call sites, and it composes with the instruments that already exist — the same object already
answers *what now* and *how often*.

*Against:* **no scoping.** Two concurrent syncs are indistinguishable in one event stream, there is no natural
place to hang a cancellation request, and a modal dialog needs a model of *its* operation, not of the client.
Good as a status-bar feed; wrong as a dialog's model.

### D. A client-side job registry, in the server's `Job` shape

Reuse `type` / `target` / `status` / `total` / `completed` / `cancelRequested`, with a registry of in-flight
client work.

*For:* one vocabulary across both halves of the product, and a list of what is running for free — which is what a
"Vellum is busy" view would want.

*Against:* heaviest, and it invents a lifecycle the client does not otherwise have. A client action is a method
call with a stack; a job is an entity with an id, a store and a reaper.

### The recommendation

**B for the seam, C alongside it.** They answer different questions and should not be merged for the same reason
the counters, the state and the incidents were not merged: a dialog asks *how is this operation going* and a
status bar asks *is the client busy*. One instrument serving both serves both badly.

D is the right answer if and when a "background operations" view exists. It should not be built for its own sake.

## 4. Options — cancellation

Cancellation is the harder half and the asymmetry is the whole design.

**Before the request leaves the client, cancelling is free.** The pending log is untouched, nothing has been sent,
and the next call carries the work — exactly what `syncWhenFree` already promises when its deadline expires.

**After the request is sent, cancelling is not available.** This is precisely the ack-lost case that the
idempotent commit token and the pending log's base-version stamp exist to survive: the operation may have landed
on the server and the answer may have been lost. A client that "cancels" there is not undoing anything; it is
choosing to stop listening, and the next sync will discover what actually happened.

Three shapes:

1. **Cancel at declared safe points only.** The monitor can be cancelled while waiting between retry attempts, or
   before the request is dispatched, and says so. Elsewhere the control is disabled with a reason.
2. **Cancel means abandon the wait.** Always offered, never undoes anything, and the wording says so — *Stop
   waiting* rather than *Cancel*.
3. **Cancel means interrupt.** Requires an interruption contract through the transport and through `SyncRetry`'s
   sleeper, and leaves the client in a state the recovery path has to be able to name.

(1) and (2) are compatible and probably both right: the control is *Stop waiting*, and it is live exactly where
stopping is safe. (3) is a larger commitment and should not be made on the strength of a button label.

> **A cancel that sometimes silently means neither "stopped" nor "undone" is worse than no cancel at all**,
> because the user will believe it. This is the same rule the diagnostics note reached about capture: an
> instrument that misreports is worse than an absent one, since an absent one is not trusted.

## 5. The considerations that decide it

**A fake percentage is worse than a spinner.** Honest indeterminate until a real denominator exists, then switch.
`update` genuinely has two phases — fetch, then apply — and should look like two phases rather than one bar that
lies through the first.

**Listener rules are already settled and apply unchanged.** Transport and health callbacks fire on whichever
thread caused the event; a progress listener that throws must not fail the commit. `ClientHealth` isolates each
listener and swallows a throw after the others have run, for the stated reason that *a diagnostic that destroys
the thing it was reporting on is worse than none*. A progress sink is a diagnostic with a widget attached and the
rule is the same one.

**The transpile closure constrains where the seam can live.** `vellum-engine-mergecore` copies `client/*.java` as
a **single-level** wildcard, so `ProjectSpace` is transpiled and anything threaded through it must be J2CL-safe;
`client/workspace/` is not copied at all, and `SynchronizationController` is explicitly excluded. Keeping the seam
out of the transpiled set costs nothing and avoids discovering a J2CL limitation late.

**Off by default, and a null object.** `ProgressSink.NONE` so call sites are unconditional and nothing allocates
on a path nobody is watching — the pattern `IncidentRecorder.OFF` uses, for the same reason: the alternative is a
null check at every site, and the one somebody forgets throws from inside the diagnostics.

**Do not grow a second progress vocabulary.** The server's `Job` already names `total`, `completed` and
`cancelRequested`. If the client invents different words for the same three things, a diagnostic bundle carries
both and a support engineer has to learn which is which.

**Progress is a counter's neighbour, not its duplicate.** `ClientMetrics` already counts `commitsAttempted`,
`operationsReceived` and `retriesExhausted`. Those are totals over a client's life; progress is about one
operation in flight. Feeding one from the other in either direction would produce an instrument that is wrong for
both — the same finding `ClientHealth` records about deriving a state from monotonic counters.

## 6. Proposed order

1. **Move the three handlers off the UI thread.** ~~This removes the actual complaint.~~ **Partly built, and the
   sentence above was wrong.** It moves what can be moved without breaking the single-writer contract: Commit
   entirely (the SDK's own outbox drain commits off the writer loop, so there is precedent and no model
   mutation), Update's `open` and `preview`, and both blob uploads. Update's apply and Sync's locked
   update-then-commit **mutate the project model** and stay on the display thread, because that loop is where
   mutation is serialized with editing. So Update still blocks for the length of its apply, and Sync still
   blocks for all of it — see §6a.
2. **Report the wait.** ~~Surface `SyncRetry.Budget.attempts()` and the refusal's holder and remaining lease
   while the loop is running, instead of only in the give-up message.~~ **Built.** `SyncRetry.reportingWaitsTo`
   takes a listener; `SyncWait` carries the operation, project, reason, holder, lease, attempt, elapsed time and
   the delay about to be taken; all three retry loops feed it — see §6b.
3. **Add `ProgressSink` (option B)** with the null object, and bind it in the RCP. **Built** — see §6c.
4. **Give `update` and `commit` their denominators.** **`update`: built.** **`commit`: withdrawn** — its
   denominator is free and is not progress; see §6d.
5. **Decide cancellation** as (1)+(2) above, with the safe points named in code rather than in a comment.

Steps 1 and 2 are worth doing whether or not 3 to 5 ever happen, which is the test of whether an order is real.

## 6a. What step 1 could not move, and why

Written after building it, because the order above assumed step 1 was a UI-layer change and it is not.

**Commit moved cleanly.** A commit sends the pending batch and clears it; it does not mutate the project model,
which is why `OutboxPusher` already commits on the drain thread and hops onto the writer loop only for the
*update* inside its rebase round. The handler now does its blob upload and its commit in one background round.

**Update moved halfway.** `open()` materializes the model snapshot and `preview()` is a server round trip; both
are reads and both moved. But `SynchronizationController.update` fetches the span and applies it in **one call**,
and the apply mutates the model — so the pair cannot move until it is two things. That is the fetch/apply split,
and it belongs in the client tier rather than in the handler.

**Sync did not move, and is not merely waiting for that split.** It is a locked update-then-commit: the server
holds a fleet-wide lock across the whole call. Running it on a worker thread races editing. Hopping its apply
back onto the display thread would hold that lock *while queueing behind the SWT event queue* — every other
writer in the fleet then waits on this workbench's repaints, which is worse than the freeze it replaces.

> Both residuals are the same shape: **the UI thread is where this application serializes writes**, so "move the
> work off the UI thread" is only available for work that is not a write. That is not a limitation of the
> handlers; it is the threading contract doing its job, and the design that gets past it is the one that
> separates the fetch from the apply.

**One defect found by making the move.** `DiagnosticsRecorder`'s ring buffer was an unsynchronized `ArrayDeque`.
Correct while every `traced` call came from the display thread — which was every call — and a race the moment
Commit's does not, against the Sync Trace view's refresh. Guarded now, with the lock around the buffer only and
never around the action, since a recorder that serialized the operations it observes would change the behaviour
it exists to report.

## 6b. What reporting the wait turned out to need

**A reason, because there are two of them.** The three loops wait for two different things and already tell them
apart, because they must: a commit refused by a *held lock* is not stale and updating it would be a wasted round
trip, while one refused by a *moved head* cannot be retried until it is rebased. Collapsing both into "retrying"
would throw away a distinction the code had already paid for — and the two call for different patience from the
person waiting. `SyncWait.Reason` is `LOCK_HELD` or `HEAD_MOVED`, and the two descriptions do not read alike.

**Reporting before the sleep, not after.** A report that arrives when the wait is over describes something the
reader can no longer be waiting for, which is this note's own complaint in miniature. The reported figure is the
*jittered and capped* delay, not the nominal backoff: the lease cap routinely shortens a ten-second backoff to
milliseconds, and a report that ignored it would promise a wait four times longer than the one about to happen.

**One composer for the holder.** `SyncWait.describeHolder` is used by the live report and by the give-up message
in `SyncNotConvergedException`. Two sentences describing one refusal, in two files, are two sentences that will
disagree — and the one a user reads most is maintained least, because it only appears after something has already
gone wrong.

**Carried across the policy's copies.** `SyncRetry` is immutable-with-copies, so a `withBackoff` that dropped the
listener would silence the reports depending on the *order* the caller configured in — a defect with no symptom at
the call site, where the code reads correctly and reports nothing.

## 6c. The seam, and choosing a producer that already had a denominator

`ProgressSink` lives in `client.progress`: four no-op defaults (`begin`, `step`, `worked`, `done`), a `NONE` null
object, `UNKNOWN` for an honest indeterminate, and `guarded` applied wherever a sink is *accepted* so a producer
never has to wrap its own reporting and cannot forget to. The RCP binds it to an Eclipse `IProgressMonitor`
through `BackgroundWork.reporting`.

**It lives in `repository-client`, not beside `UiExecutor` in `clientkit/host` as §3 B proposed.** The dependency
runs clientkit → client, so a seam in clientkit cannot be used by `WorkspaceSdk`, which is where step 4 needs it.
The package is deep enough not to be transpiled — the closure takes `client/*.java` at one level only.

**The producer was chosen for having a real denominator, not for being the biggest wait.** Attachments are the
one place in this client where a determinate total exists *before* the work: `uploadPending` can settle the set
of blobs needing upload and then count them. `update` cannot — its total arrives with the span, which is step 4's
whole problem. So the seam ships with a producer that exercises `begin/worked/done` honestly rather than with one
that would have to invent a number.

Settling that set costs an extra pass over a set of strings and is the difference between a true denominator and a
plausible one: most referenced hashes are already on the server or are checked-out blobs with no local bytes, so
`referencedHashes().size()` produces a bar that races through the skips and then crawls, having counted the wrong
thing quickly.

Two smaller decisions, each one bug avoided: nothing pending opens **no task at all**, because an empty task is a
flicker with no information in it; and `done()` is in a `finally`, because a hash mismatch throws from inside the
loop and a task left open is a progress dialog that never closes over an operation that has already failed.

## 6d. A denominator is not progress

Building step 4 found the §2 table wrong about `commit`, in a way worth keeping rather than quietly editing.

`commit` does know its pending operation count up front. But `doCommit` validates, canonizes, makes **one**
`server.commit` round trip and confirms — the count is never walked. A bar over it would sit at zero for the
whole network call and then jump to full, which is the "wrong in a way the reader cannot detect" that §2 warns
about two paragraphs above the row asserting it.

> **A known count is not a denominator.** Progress needs the work to happen in units the producer passes through,
> and the question to ask of any total is not *do we know it* but *will anything happen between 0 and it*. Of the
> three producers considered here, blob upload walks its set, an update's apply walks its span, and a commit walks
> nothing.

So `commit` gets an indeterminate task and no bar, and the table now says so.

### What the split cost and bought

`SynchronizationController.update()` is now `applyUpdate(fetchUpdate(), NONE)` — the same statements in the same
order, with the seam between the round trip and the rewrite. `fetchUpdate` mutates nothing; `applyUpdate` mutates
the model and reports one unit per operation.

**It buys two things at once**, which is why it was worth doing here rather than as a threading change later: the
wait leaves the display thread (the residual §6a recorded), and `update` gets a denominator that is real before
the first operation is applied. The RCP fetches on a worker and hops the apply back with `syncExec` **inside the
dialog the fetch opened** — which is what gives the denominator somewhere to render.

**It costs one new hazard, and the guard for it.** A workspace can move between the two calls, and operations
diffed against the old base would land on a state nothing compared them to — silently. So the base travels with
the span and a mismatch is refused by name. That hazard did not exist while `update()` was one statement, and it
is the honest price of the split.

## 7. What this note does not settle

- **Whether attachments need byte-level progress.** They cannot have it while `BlobTransport` exchanges whole
  `byte[]`s, and changing that is a transport decision rather than a progress one.
- **Whether the browser frontend wants the same seam.** It has a different concurrency model and an event loop
  that is not a thread, and the answer may be that it binds `ProgressSink` to something that looks nothing like
  an `IProgressMonitor`.
- **What a "background operations" view would be.** Option D is the right foundation for one and this note does
  not argue for building either.
- **Whether `traced` and a progress sink should be the same bracket.** They wrap the same three calls and have
  different lifetimes — the recorder is installed only while the Sync Trace view is open. Merging them would make
  progress depend on a diagnostics view being open, which is why this note does not, but the duplication between
  two brackets around one call is real and unresolved.
