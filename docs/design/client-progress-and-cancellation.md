# Client progress and cancellation

**Status:** §6 all five steps built (4 in part) · **Built:** the non-mutating work of all three handlers runs off
the display thread through `BackgroundWork`; every retry loop reports each wait before taking it, through
`SyncWait`; `ProgressSink` is the toolkit-free progress seam, bound in the RCP and produced by blob upload;
`update` is split into a fetch and an apply, so its round trip leaves the display thread and its apply reports a
real denominator; `Cancellation` stops an operation at two declared `SafePoint`s and nowhere else, bound to the
progress dialog in the RCP, to the interrupt flag in the CLI's `sync --wait`, and to an `AbortSignal` in the
browser · **Not built:** `commit`'s
denominator — which §2 was wrong about — and the mutating phases of Update and Sync, which §6
step 1 turns out not to cover; the workbench reaches no retry loop, so it offers the attachment safe point only · **Scope:** the client tier and its three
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
- **`UiExecutor`** (`clientkit/host` when this was written; `com.vellum.ui.host` since ADR 0020 step 6, with the
  old name kept as a deprecated sub-interface) is the toolkit-free thread-hop seam — `async(Runnable)` / `sync(Supplier)` —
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
| `checkout` | element count, read out of the blob | before the first element — see §6h |
| `share` | element count | after materialize, before the snapshot write |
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
   **Built.** The naming turned out to be a closed enum plus a guard that reads the sources from both ends;
   two safe points exist, two are argued against by name, and stopping throws — see §6e.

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

*That reason still holds, and the destination it rejected no longer exists: `UiExecutor` left `clientkit/host`
for `com.vellum.ui.host` (ADR 0020 step 6), a dependency-free module that `repository-client` could therefore
depend on without inverting anything. So the layering objection would no longer apply to a seam placed beside
it — which changes nothing here, because the layering was never the only objection. A sink that reports
progress is not a seam that marshals threads, and the two sharing a package is the §3 B idea this paragraph
talked out of.*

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

## 6e. Cancellation, and the two questions that decided its shape

Step 5, built as §4's (1)+(2): the control is **Stop waiting**, and it is live exactly where stopping is free.
`Cancellation` is the seam, beside `ProgressSink` and for the same reason — toolkit-free, null object, guarded
where it is accepted, in the tier both `repository-client` and `repository-clientkit` can reach.

### "Named in code rather than in a comment" turned out to be a type, not a docstring

The argument the §4 option is making is about the word *declared*. A `boolean` parameter or a `String` label
would let any call site announce itself a safe point, which is how a closed set becomes an open one without a
review: the next person who wants a responsive button writes a check halfway through an apply and the model
tears. So the only way to consult a `Cancellation` is `stopIfRequested(SafePoint)` over a closed enum, and
**adding a safe point is a diff to `SafePoint.java`** — the file where someone will ask whether stopping there
is actually free.

An enum alone is still decoration, so `SafePointsAreDeclaredTest` reads the production sources and asserts both
directions: nothing consults cancellation any other way (a bare `requested()` read outside the seam fails), and
**every declared point is reached by something** (a constant with no call site fails). Neither implies the other,
and the second is the one that stops this from being a comment with an enum around it — the same rule the
falsification manifest applies to guards: a declaration nothing exercises has not been observed.

### The two points that exist, and the two that deliberately do not

| Safe point | Why stopping there is free |
|---|---|
| Between attachment uploads | Blobs are content-addressed and deduplicated: uploaded ones stay up and cost nothing twice, the rest stay pending for the next commit |
| Between retry attempts | A refused commit or lock landed nothing; the local work is still pending. It is `syncWhenFree`'s deadline promise, taken sooner |

Not safe, and each for a reason the design needs stated: **mid-span apply**, because stopping between two
operations leaves a workspace holding half a version — a state no server produced and nothing can name; and
**the dispatched request**, because that is exactly the ack-lost case the idempotent commit token exists to
survive, where stopping undoes nothing and only chooses to stop listening.

### Stopping throws, and both reasons were found rather than assumed

**It has to stop the whole operation, not the loop it was in.** Abandoning a blob upload and returning normally
would let the commit that follows reference bytes the server does not have — and the hash-match guard cannot
see it, because the upload it would have checked never ran. The throw is what makes "stopping between two
uploads is free" true past the end of the method.

**And the obvious alternative was already wrong in this codebase.** `Budget.pause` has a "stop early" return —
false, for an interrupt — and every caller answers it identically: `break` out of the loop, into
`recordRetriesExhausted` and `SyncNotConvergedException`. A deliberate stop routed down that path would tell the
user their sync *did not converge* and count a retry exhaustion that never happened, in the give-up message and
in the instrument at once. Reusing the existing return would have been one line and a misreport.

> **A stop that is reported as a failure is the failure §4 warns about, arriving from the other side.** The rule
> was written about a button that does nothing; it applies just as much to one that does something and then
> lies about what.

The same argument decides the frontend. `CommitHandler` catches `RuntimeException` and, when the connectivity
monitor says offline, **queues the commit for the reconnect drain** — so an abandonment caught there would
schedule, behind the user's back, the work they just asked to stop. Both handlers catch `OperationAbandoned`
ahead of their failure handling, and report it as information rather than an error.

### What the workbench can honestly offer, which is less than the seam supports

Eclipse decides cancellability when the dialog opens, so **the scope of a cancellable dialog is the scope of the
abandonable work**. Commit's single background round therefore had to become two: an abandonable upload round,
then an uncancellable commit round. One round would have shown one live button across both halves and honoured
it for only the first. That costs one extra dialog and buys a button that is live exactly while stopping is
free — the option (1) sentence *elsewhere the control is disabled*, implemented by not opening the control.

The retry safe point is **built and not reachable from the workbench**, and that is worth writing down rather
than leaving to be discovered: no RCP handler calls `push` or `syncWhenFree`, so the workbench never enters a
retry loop. It is reachable by anything that hands down a `SyncRetry` via `retry.stoppableBy(...)`, and it is
proven end-to-end against a really held lock in `StoppingAWaitAbandonsItTest`. The CLI binds it — §6f.

## 6f. Binding the retry safe point in the CLI, which needed a wait to exist first

The first thing binding it found is that **the CLI had no retry loop either.** `WorkspaceCli.sync` calls
`sdk.sync`, which refuses the moment another client holds the lock; `syncWhenFree` — the whole reason `SyncRetry`
was promoted into the SDK — had no frontend at all. A `Cancellation` handed to a path that never waits is a stop
button wired to nothing, and `SafePointsAreDeclaredTest` would not have caught it, because the safe point *is*
reached, by `SyncRetry`, from a loop no user enters.

So the binding is `sync <name> <msg> --wait [--deadline <seconds>]`, and it brings both seams with it: each wait
is announced as it is taken, and the loop consults a stop between attempts. A wait nobody can see and nobody can
stop is two defects, and they are cheaper to fix together than to discover separately.

**Waiting is a flag rather than the default**, because this CLI's first caller is a script, and for a script
thirty seconds of silence is worse than a non-zero exit it can retry. `--wait` is for the other caller, the
person at a terminal.

### What a command line presses

There is no cancel widget and no portable way to hear <kbd>Ctrl-C</kbd>: signal handling is not standard API,
and a shutdown hook fires when the JVM is already leaving — far too late to stop at a safe point. What a host
*can* do portably is run the command on a thread and interrupt it. So **the interrupt flag is the press**, bound
by `Cancellation.onInterrupt()`, and it is the CLI's default rather than `NONE` — a default of `NONE` would ship
a `--wait` that nothing can stop, which is the same hazard shape as a button that lies.

### And that exposed one route the two checks could not see

An interrupt does not arrive at either check around the sleep. It arrives **inside** the sleep, and
`Budget.pause` answered it the way it always had: restore the flag, return false — into the `break` that every
caller answers with `recordRetriesExhausted` and `SyncNotConvergedException`. The misreport §6e was written to
avoid, reached by the one path that bypassed the safe point.

The fix is one line and is deliberately conditional: after restoring the flag, *ask the stop signal*. With
`Cancellation.NONE` — every existing caller, including a shutdown interrupting an SDK worker — the behaviour is
unchanged, byte for byte. Only a caller that has bound a signal gets the abandonment, because only that caller
has said an interrupt means a user.

> **An interrupt is not a user stop until somebody says it is.** The same flag means *shutting down* to
> `OutboxPusher` and *stop waiting* to a person at a terminal, and the difference is not in the flag — it is in
> whether a frontend claimed it. Reading it unconditionally would have been the shorter change and would have
> made every SDK shutdown report a sync that did not converge.

`WorkspaceCli.execute` also catches `OperationAbandoned` ahead of its catch-all, for the reason `CommitHandler`
does: the line underneath prints `error: …`, and a stop printed as an error is the misreport arriving at the
frontend instead of the loop.

## 6g. The browser tier, which took the design and refused the type

§7 asked whether the browser wants the same seam. For cancellation the answer is **the design yes, the type no**,
and the reason is not a preference.

The browser already has a cancellation primitive that every fetch-based API in this client takes — `AbortSignal`
— and it composes: `AbortSignal.any`, `AbortSignal.timeout`, and `fetch` itself. A transliterated `Cancellation`
beside it would hand an app two ways to stop things, only one of which plugs into the platform. §5's rule about
not growing a second progress vocabulary is about words; this is the same rule about types.

So `uploadPending({ signal })` takes an `AbortSignal`, and everything §4 decided crosses intact: the signal is
consulted at a declared safe point and nowhere else, stopping undoes nothing, and it **throws**, so
`commitWithAttachments` cannot commit after a partial upload.

### What the platform does not supply

An `AbortError` says *stopped*. It does not say **what is now true**, and that sentence is §4's whole argument.
So `OperationAbandonedError` carries the safe point and its consequence — and sets `name = "AbortError"`, because
browser code branches on the name (`DOMException` cannot usefully be subclassed) and anything written against the
platform should keep working unchanged. Idiomatic on the outside, the safe-point vocabulary on the inside.

The caller's own `abort(reason)` is kept on the error rather than replacing the message: their reason says *why
they stopped*, ours says *what that left behind*, and each is the half the other cannot supply.

### One wording, checked across the tiers

`SafePointsAreDeclaredTest` now reads the browser's `SAFE_POINTS` and requires every entry to name a Java
`SafePoint` **with the same `where` and the same `consequence`, character for character**. Two independently
maintained sentences drift silently and neither looks wrong on its own; a support engineer reading a browser
message and a workbench message about one situation must not have to work out that they mean the same thing.

The asymmetry is deliberate: every browser point must exist in Java, not the reverse. The browser has no
`SyncRetry`, so demanding it declare a retry safe point it cannot reach would be asking for exactly the
decoration the rest of this guard forbids.

### The safe point is checked twice, and the second one is not redundant

Once at the top of the upload loop, and once in `commitWithAttachments` **between the last upload and the
commit**. Everything the safe point promises — uploads stay up, the rest stay pending, nothing was committed —
is still true at that second point and stops being true on the next line, which puts a request on the wire.

Without it, the one-attachment case breaks the promise: the loop finishes its only upload and exits normally, so
a check living only inside it sees nothing, and a caller who aborted while that blob was in flight gets their
commit sent anyway — believing it had not. Each check was falsified by hand against the other in place, because
each one alone leaves a different test red.

## 6h. A checkout, which needed the count to come from the other side of the wire

Step 4 reported an `update`, where the denominator arrives with the span. A checkout is the other shape: the
number exists before any of the work, and it exists **in the server tier** — which is why this step is the one
that needed a type in `repository-core`.

The ask came from a consumer. Sonoteca profiled a 35-second launch and found 25 of it in one checkout of a
40,000-track library — 250,935 elements, linear at 28–33 µs an element — with its splash sitting on a phase
label and no bar. Its spike attributed 53–72% of the samples to `BinaryVersionCodec$Counting.read`,
`JdbcPersistenceProvider` and `EmfWorkspace.checkout`, and 26–45% to EMF's own materialisation, with H2 at
1.4–2.0%.

**Two tasks, because that split is a handover.** One bar across both stalls where the first ends and then
restarts at a number nothing explains. So the checkout opens *Reading the project* and then *Building the
model*, each with `done()` from a `finally`, and §6c's rule about an empty task holds for both.

**The denominator for the second is carried, not recounted.** `Project` exposes `elementIds()` and no size, so
counting it again would mean walking a quarter of a million ids to produce a number the first phase was already
told. The decode states it, the checkout keeps it, and the materialisation begins with it.

**`WorkCounter` is in `repository-core`, and ADR 0001 is the reason.** The producer is the codec, in
`repository-server`, which must not depend on `repository-client` — so `ProgressSink` is not a type it can name.
`WorkCounter` is therefore a two-method numbers-only counter in core (`expecting`, `worked`, a `NONE`), and
`ProgressSink.counting(task, sink)` adapts it on the client side. The split is not only a dependency dodge: a
server tier has no business inventing a user-facing phrase, and this way it does not have one to invent.

**It arrives ambiently, through `CurrentWork`.** Between the checkout and the counting loop sit
`RepositoryService`, `VersioningEngine`, `baseStateOf`, `LazySnapshotReads` and the provider — five layers with
no interest in progress, and a progress argument on each is five signatures widened to carry something four of
them only pass along. `CurrentWork` mirrors `TraceContext`: a thread-local, entered in a scope that restores
whatever it displaced, and `current()` answers `WorkCounter.NONE` rather than null.

**Only the in-process binding reports, and that is an answer rather than a gap.** `CurrentWork` is a
thread-local and the decode runs on the caller's thread *inside* `InProcessServerConnection.checkout`, so the
counter reaches it with nothing in between knowing. Over HTTP the decode happens on a server, and the response
is one body that is either complete or not; the overload's default therefore delegates and reports nothing.
`ServerConnection.checkout(String, WorkCounter)` says so in its own javadoc, so a reader of the HTTP binding
finds a decision there rather than an omission.

**Batched at `ELEMENTS_PER_REPORT = 1_000`,** because a quarter of a million calls to move something a display
redraws a few times a second is a cost the bar would be adding to the wait it describes. The remainder after the
last whole stride is reported too — a bar that stops at 250,000 of 250,935 never finishes.

### The wrong turn, which only the end-to-end test could find

Counting was first added in `decode` alone, and every module-level test passed: the codec counted, the adapter
named, the in-process binding carried. The end-to-end test then recorded **one** task instead of two, and the
first reading of that was wrong twice over.

The fixture was `InMemoryPersistenceProvider`, which hands a checkout back the very `Version` object it was
given. There is no blob, so there is no decode, so there was nothing to count — a measurement with no subject
rather than a finding, and exactly the shape the ledger warns about. Rebuilt on H2, the test still recorded one
task, and *that* was the real defect: `lazySnapshotReads` is a `JdbcPersistenceProvider` default, so a resolve
reaches the blob through `lazySnapshot` and never through `decode`. Two entry points to one loop, and the one
production uses was the uncounted one.

> **Progress belongs to the loop, not to the door.** A seam added at one entry point of a method with two is
> green at every tier that can see only one of them. What found it was a test with the whole chain on its
> classpath and a real store underneath — and what made the first failure legible was that the assertion named
> both tasks in order rather than asserting that *something* was reported.

`lazySnapshot` now picks the counter up the same ambient way, and `TheDecodeSaysHowFarItHasGotTest` asserts both
doors reach the same denominator.

### What this step cannot say

- **Nothing here has been seen on a bar.** The counting is asserted at three tiers and end to end against a
  recording sink; no RCP or browser binding was run against it in this work.
- **The consumer is in another repository** and its own wiring is not covered by any check here. Nothing has
  been published either, so a consumer cannot yet depend on this.
- **The numbers above are the consumer's measurements**, taken on its own project at its own scale. Nothing in
  this repository re-measured them, and the checkout's share of a launch is not a claim these tests make.

## 7. What this note does not settle

- **Whether attachments need byte-level progress.** They cannot have it while `BlobTransport` exchanges whole
  `byte[]`s, and changing that is a transport decision rather than a progress one.
- ~~**Whether the browser frontend wants the same seam.**~~ **Settled for cancellation, open for progress.** The
  browser takes the design and refuses the type: an `AbortSignal`, because the platform has one and it composes,
  with the safe point's vocabulary carried on the error — see §6g. Progress is still open, and the guess above
  still stands: whatever it binds will look nothing like an `IProgressMonitor`.
- **What a "background operations" view would be.** Option D is the right foundation for one and this note does
  not argue for building either.
- **Whether a checkout can report over HTTP.** It cannot while the response is one body, and making it report
  would mean a streamed or polled read — a transport decision, like byte-level attachment progress above, rather
  than a progress one. §6h records the default that stands in the meantime.
- **Whether `traced` and a progress sink should be the same bracket.** They wrap the same three calls and have
  different lifetimes — the recorder is installed only while the Sync Trace view is open. Merging them would make
  progress depend on a diagnostics view being open, which is why this note does not, but the duplication between
  two brackets around one call is real and unresolved.
