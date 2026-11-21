# Do, undo, redo

*For anyone building an EMF editor on Vellum, and for anyone wondering why Ctrl+Z sometimes says something
extra.*

Undo in an ordinary EMF editor is a stack operation: pop the top command, run its inverse, done. Undo in an
**offline-first** editor is not, because the edit the user is undoing has already been written to a durable
pending log — the artifact a commit will send — and sometimes it has already been sent.

That single difference is what this note is about. Everything here follows from it.

---

## 1. Which undo this is

Two different things in Vellum are called undoing, and only one of them is here:

| | What it does | Granularity |
|---|---|---|
| **Command undo** — this note | Steps back through the edit history, one user command at a time | One command |
| **Revert local changes** | Drops the pending log entirely and returns to the checked-out base | All or nothing |

They are not two settings of one verb. Reverting is the workbench's *Revert Local Changes* and the browser's
`revertLocal`; it is destructive by design and says so.

The browser tier has the second and **not the first** — there is no command stack in any browser package. That is
a real scope boundary rather than an oversight, and it is why a scene that needs do/undo composed with anything
else is not yet doable there.

## 2. Why the recorder demands a stack that talks

`CommandStackChangeRecorder` groups operations into one composite per user command, so that one user action is
one atomic unit for conflict detection and merge. It does that by buffering what a command records and flushing
at the boundary.

Listening to a plain `BasicCommandStack` is not enough, and the reason is worth stating precisely: **the three
things it gets wrong are not coarser groupings, they are wrong ones**, and none is detectable from the
after-state.

**A nested command puts the boundary inside the user's action.** `BasicCommandStack.execute` notifies listeners
at the end of *every* call, including nested ones, while the outer command is still running. One user command
that sets an attribute, runs a nested command, then sets another attribute produces two entries:

```
Composite[title := outer-before, subtitle := inner]   <- the outer's first edit, filed under the inner command
AttributeOperation title := outer-after               <- the outer's last edit, on its own
```

The first entry claims the inner command did something it did not, and an undo of that action pops only the tail
of it. No listener can tell this apart: at the nested notification the stack looks exactly as it does after two
ordinary sequential commands — same most-recent command, same list, same top. The missing signal is "we are still
inside an outer execute", and only the stack knows it.

**An edit made outside any command is swept into the next one.** A listener fires only after the fact, so
everything in the buffer when a command ends is attributed to it — including a direct `eSet` typed before it
began. The result is a composite asserting a command did something it never touched.

**A failed command and a flushed stack arrive identically**, so a command that failed without changing anything
silently costs the user the undo of the command before it.

> This is the same conclusion EMFStore reached: its command stack keeps a current-command field and notifies only
> for the outermost execute.

`VellumCommandStack` supplies what listening cannot — a **start** signal, suppression of nested boundaries, and a
distinct failure signal. Suppression applies to `execute` only; `undo` and `redo` are never nested by EMF.

## 3. Required, not offered — and the reversal that made it so

The recorder's constructor takes a `VellumCommandStack`, and the workbench **refuses to open a live model** in an
editor that has not adopted one, with an `UnsupportedCommandStackException` whose message says how to fix it.

That was a deliberate reversal. The recorder used to install on any command stack and quietly do less with a
plain one, on the reasoning that a third-party editor keeping some support beat none.

> What it kept was not a weaker guarantee but a **wrong change package**. That package is the durable artifact a
> commit sends, and a composite is the atomic unit merge reasons about. Nothing at runtime can tell an editor
> that happens to stay inside the flat case from one that is mis-grouping right now — so the degradation is not
> merely partial, it is unbounded and undetectable.

An undetectable, unbounded corruption of synced history is not a lesser tier of an offline-first platform; it is
the one thing such a platform must not do. Refusing is the only honest option, and the remedy belongs to the
person who hits it.

`NotificationChangeRecorder` remains available for a caller with no command stack at all, which gives a flat,
**honestly ungrouped** record — the distinction being that it does not claim groupings it cannot make.

## 4. An undo has three outcomes

Because the log is durable and may already have been committed, undoing a command can do three different things:

| Outcome | What happens | Is it a problem? |
|---|---|---|
| **POP** | The command's entry is on top of the pending log and is removed — a true undo. The inverse operations the undo fires are discarded, because they are how the model got back, not an edit | No |
| **COMPENSATE** | The entry is gone from the log, so it was committed. The undo records the inverses as a **new forward edit** | No — sound, and redo stays available. This is the ordinary edit-commit-undo cycle |
| **COMPENSATE_AND_DISCARD_HISTORY** | The entry is still in the log but no longer on top, so the stack has stopped describing the log. Compensates *and* throws away the remaining undo history, because the next pop could not land | This is the expensive one |

The recorder keeps a **ledger** — what each undoable command put in the log, newest last. It mirrors the command
stack rather than indexing the log, because undo here is restricted to the top of the stack: a command that is
not on top cannot be undone, so a structure that can only be pushed and popped is the exact shape of what is
undoable.

## 5. Divergence, and a hazard hiding in value equality

The third outcome is a *divergence*: something was recorded after the command's entry, so the stack and the log
no longer agree. Two modes answer it, `DISCARD_HISTORY` (the default) and `KEEP_COMPENSATING`, and the second
keeps undo available at the price of a noisier pending change set.

Keeping those older entries around requires marking them **never poppable again**, and the reason is subtle
enough to be worth the space.

A pop asks `dropLastRecorded`, which removes the top of the log only if it *equals* the operation handed in.
Equality is by value. While the stack still describes the log that is exactly as strong as identity — the entry's
operation *is* the object on top. Once the log has diverged, it stops being that strong:

> Compensating an undo appends the inverse of what it undid, and an inverse is a very likely value-match for an
> earlier entry. Undo a "set subtitle to s" and the log gains "subtitle: s → null" — which equals whatever
> earlier command set subtitle back to null.

The next undo would hand its own operation to `dropLastRecorded`, match that inverse, and **delete the
compensation for a different command while leaving its own operation in place** — corrupting the log in both
directions at once. The hazard is not a refused pop; it is an *accepted* one that removes the wrong thing, which
is precisely the failure `dropLastRecorded`'s guard exists to prevent and cannot detect here.

Hence a flag on each entry saying which side of the divergence it came from, rather than inferring it.

## 6. Saying which undo, before the click

EMF's own `UndoAction` is enabled from `CommandStack.canUndo()`, which knows the stack and nothing about the
pending log. So all three outcomes arrived under one label — "Undo Set Title" — and the user learned which had
happened from the effects. Losing an entire undo history is not a thing to discover afterwards.

> Three different things behind one label is the shape of quiet substitution this codebase declines everywhere
> else.

`VellumUndoAction` appends a short qualifier — *(as a new edit)*, or *(as a new edit — clears undo history)* —
with the explanation in the tooltip. It is answerable in advance only because the stack announces an undo's start
**before** `super.undo()` runs, carrying the command about to be undone; nothing about the log has moved at that
point, so the same facts the undo will act on are readable.

Two deliberate restraints:

- **It never disables the action and never changes what the undo does.** Compensating is correct, and a user
  entitled to undo a committed edit should be able to. The defect was silence, not behaviour, so the qualifier is
  additive.
- **Redo needs no equivalent.** A redo always re-executes the command and records what it fires fresh — there is
  no pop-or-compensate fork to disclose.

The prediction and the decision are two readings of the same facts rather than one implementation: `undoOutcome()`
computes without touching anything, and the undo still branches on what `dropLastRecorded` actually returns. What
binds them is a test that drives every outcome and checks the prediction against what the undo then did.

## 7. Adopting it

Two lines, in two places, depending on where your editing domain comes from:

- **Where you build the domain yourself** — one constructor argument. The workbench's reflective editor does
  exactly this.
- **In a generated EMF editor** — generate it with the Vellum editor templates, which the genmodel switches on
  ([`vellum-aware-generated-editor.md`](vellum-aware-generated-editor.md)). The Extended Library sample is
  generated that way, `createUndoAction()` below included. Without the templates, it is an `@generated NOT` on
  `initializeEditingDomain`, which JMerge preserves across regeneration.

For the label, override `createUndoAction()` on your `EditingDomainActionBarContributor` to return a
`VellumUndoAction`. That is EMF's own hook, and it reaches the global Edit ▸ Undo, its keybinding and any toolbar
item in one move, because the contributor retargets the undo action to whatever it returns. Both editors in this
repository do that and nothing else.

The action lives in `com.vellum.emf.ui`, which requires neither the Eclipse workbench nor its UI, and that
placement was a fix rather than an accident: it began in a bundle whose only exported package is friend-scoped to
the test bundle, so a third-party editor could not reach the class at all and the sample could only reach it
through a friendship nobody outside this repository can grant themselves. **A sample demonstrating something a
reader cannot copy is worse than no sample.**

The divergence mode is exposed as a workbench preference under **Vellum ▸ Editing**. A host that did not
construct the recorder — the workbench builds one inside the editor — reaches it from the editing domain's
command stack, so the choice is available to an application without a hook of its own.

That preference has its own test, for a joint nothing else covers: the UI bundle stores a string and knows
nothing about the recorder's enum; the recorder is headless and knows nothing about preferences; one class in
between joins them. **A preference that changes nothing is the classic silent failure of a settings page** — the
checkbox moves, the value persists, the page reports it back correctly, and the program carries on as before.
Nothing throws. So both ends are asserted: that the mode reaches the recorder the editor is actually using, and
that flipping it changes what the user is told the next undo will do.
