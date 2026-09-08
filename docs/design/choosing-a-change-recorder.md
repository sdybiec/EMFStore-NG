# Choosing a change recorder — which one, and what each cannot do

- **Status:** **Guidance, not a design proposal.** Everything named here is built. This note exists because the
  guidance was spread across five class javadocs and one reference section, so the *choice* had no page —
  [tier-a-client.md](tier-a-client.md) §"Change tracking" describes the four `ChangeRecorder` backends well and
  does not say which one you want, and the JSON-LD recorders are not `ChangeRecorder`s at all so they appear
  there not at all.
- **Related:** [tier-a-client.md](tier-a-client.md) (the reference on the four backends — read it for *how* each
  one works), [jsonld-model-mapper-seam.md](jsonld-model-mapper-seam.md) (the JSON-LD pipeline),
  [rubric-metamodel-grammar.md](rubric-metamodel-grammar.md) (the Rubric schema the guarded editor enforces),
  [ADR 0009](../adr/0009-non-emf-mapper-targets-and-the-live-edit-crdt-boundary.md) (why JSON-LD records at the
  API and EMF does not).

## The one question that decides it

**Does your code make every edit, or does somebody else's code edit your model too?**

Everything below follows from that. An editor, EMF.Edit item providers, a drag-and-drop handler, a
generated wizard — that is somebody else's code, and it will not call your API. If any of it can touch the
model, you need a recorder that *observes*, because observation is the only mechanism that cannot be bypassed.
If your code owns every edit — a CLI, a migration runner, a bot, a batch transform — then recording at the API
is available, and it is thinner.

Two things follow that are worth stating plainly, because both are commonly assumed backwards.

**Recording does not require the command framework.** `NotificationChangeRecorder` imports `Notification`,
`EContentAdapter`, `XMIResource` and the SPI, and nothing else. No editing domain, no command stack. Composite
grouping without commands is `ChangeRecorder.beginComposite` / `endComposite`, called around your own logical
units.

**`VellumCommandStack` is required of command stacks, not of recording.** The rule is: *an editor that has a
command stack must have ours* — because a plain `BasicCommandStack` cannot say when a command begins, cannot
suppress a nested command's boundary, and reports a failed command exactly as it reports a flushed stack, and
none of those is detectable at runtime. A developer with no command stack is not in scope for it.

## The table

| You are building | Recorder | Why |
|---|---|---|
| An EMF editor (any kind) | `NotificationChangeRecorder`, plus `CommandStackChangeRecorder` if there is a command stack | Only observation catches an edit made by code you did not write |
| EMF, no commands, interactive | `NotificationChangeRecorder` alone | Complete coverage, no stack; bracket composites yourself |
| High-volume or programmatic EMF editing | `TransactionalChangeRecorder` | One transaction, one composite, one durable write; intra-transaction churn collapses |
| A CLI, bot, migration runner, headless test | `ApiChangeRecorder` | Deterministic, EMF-free, no adapters |
| JSON-LD documents | `JsonLdEditor` | Nothing notifies, so recording happens at the API by necessity |
| Rubric-governed JSON-LD | `RubricEditor` over `JsonLdEditor` | Adds fail-fast schema guards; the recording stays underneath |
| A `.jsonld` file edited outside your process | `JsonLdSnapshotDiffer` | Nothing was recorded; reconstruct by diffing, matched on `@id` |

## Observation and API recording, and why each tier chose differently

They are the two available strategies and neither dominates.

**Observation** — an `EContentAdapter` on the resource, every notification translated. Its property is
completeness: a mutation by code that has never heard of Vellum still produces the right operation. Its costs are
that the adapter attaches to every `EObject` in containment and maintains itself as the tree grows, and that it
mutates `eAdapters()`, which some pipelines treat as touching the model.

**API recording** — each edit method mutates and records in one step. Its property is that the method *knows what
it did*. Its cost is that an edit going around it is not merely unguarded, it is invisible.

The choice per tier is forced by whether notifications exist, not by preference:

- **EMF has notifications, so it observes.** The intent argument that favours API recording elsewhere does not
  apply here — `NotificationTranslator` already handles `Notification.MOVE` and emits `MAttributeMoveOperation`,
  so a move arrives as a move. There is nothing left for an API editor to win, and completeness to lose.
- **A `Project` notifies nobody, so JSON-LD records at the API.** `JsonLdEditor` is not the thinner choice there;
  it is the only one that captures intent at all, and `JsonLdSnapshotDiffer` is what remains when even that was
  bypassed — correct, coarser, matched by `@id` rather than by position.

**If you want an API editor over EMF anyway** — the honest use case is avoiding `EContentAdapter` on a very large
model — the route that exists is `EmfModelMapper` to a `Project`, then `ApiChangeRecorder`. That is tier 3 in the
table, and it is right for batch and wrong for anything interactive. Building an `EObject`-shaped API editor
instead would mean reimplementing single and many attributes, references, containment, maps and feature maps —
everything `NotificationTranslator` already covers — and inheriting the bypass weakness, with a more expensive
detector than JSON-LD's because the baseline is an `EcoreUtil.copy` of the resource rather than a small document.

## What each one cannot do

The limits are the part worth knowing before you choose, and each is documented on the class itself.

- **`NotificationChangeRecorder`** — records every edit and groups none of them. Without
  `beginComposite`/`endComposite`, a stray edit and a logical unit's edits are indistinguishable in the log.
- **`CommandStackChangeRecorder`** — requires a `VellumCommandStack` in its constructor, and the workbench refuses
  to open a live model in an editor that has not adopted one (`UnsupportedCommandStackException` names the
  remedy). It does *not* only catch command-routed edits: it wraps the notification recorder, so a non-command
  edit is still recorded — flushed as its own unlabelled entry when the next command starts, rather than absorbed
  into that command's composite. What such an edit *does* cost is the undo history: once something is recorded on
  top of a command's entry, that command can no longer be undone by removing it, and by default the remaining
  history is discarded rather than kept in a state where a pop cannot land. `undoAfterDivergence(KEEP_COMPENSATING)`
  keeps it instead and compensates from there on, at the price of a pending change set carrying each later undo's
  inverse. Neither is free; the default protects the change package, the option protects the user's history. The
  workbench surfaces the choice as **Vellum ▸ Editing**, read when a model is opened, so an application built on
  it does not have to reach the recorder to make it.
- **`TransactionalChangeRecorder`** — records the transaction's net change, so intra-transaction intermediate
  states are gone by design. That is the feature, and it is the wrong recorder if you need them.
- **`ApiChangeRecorder`** — an edit that does not go through it is not recorded, and nothing detects that.
- **`JsonLdEditor`** — an edit that goes around it is *detected* but not prevented: `changePackage` replays what
  it recorded against the project as it opened and refuses a session it cannot account for, and
  `reconciledChangePackage` folds in a reconstruction instead. Detection covers the feature kinds the JSON-LD
  mapper produces, which is total for a project that mapper built.
- **`RubricEditor`** — guards run before an edit, so they apply only to edits made through the facade. A direct
  mutation is still unguarded, and since the fix above it is no longer silent. Different problems: the pre-commit
  gate and the server trust boundary remain the backstops for validity.
- **`JsonLdSnapshotDiffer`** — coarser than any recorder by construction: a changed many-valued feature comes back
  as remove-all-then-add-all, a retyped node as delete-then-create, and a blank `_:label` matches across snapshots
  only while the label is stable.

## The rule underneath all of it

Every entry in the list above is a *bounded* limit — you can read it, and know when it applies. The failures this
codebase has actually spent its time on were the unbounded ones: a recorder that appeared to work and quietly
wrote a change package describing a model that no longer existed. That package is the durable artifact a commit
sends and a composite is the atomic unit merge reasons about, so a wrong one is wrong offline, wrong on the wire,
and wrong in the history.

Which is why the recorders now refuse rather than degrade — `CommandStackChangeRecorder` will not take a stack
that cannot bracket, `JsonLdEditor` will not package a session it cannot account for — and why a limit that
cannot be detected at runtime is not offered as a lesser tier at all.
