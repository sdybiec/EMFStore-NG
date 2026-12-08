# Vellum RCP SDK — reference

The Eclipse-side client tier for Vellum ([ADR 0020](adr/0020-an-rcp-integration-kit.md)): the thread discipline
and the sync-interaction UI an RCP application needs to talk to a Vellum repository **without freezing and
without painting stale data**. It is the counterpart of the browser tier's
[Web SDK reference](vellum-web-sdk-reference.md), for hosts whose UI is SWT/JFace rather than a DOM.

It exists because every one of these classes was already written, already reusable, and locked inside the
Vellum Workbench — a bundle that also contributes forty-one handlers, a perspective, preference pages and a
reflective editor. A third party could not adopt the thread discipline without adopting our user interface
along with it, so in practice they would rewrite it. The display-thread transport-call inventory ran to a dozen
entries in this project alone; rewriting that is not a small thing to ask of somebody who has not read
[the-workbench-sync-lock.md](design/the-workbench-sync-lock.md).

**Four artifacts, and you will not want all of them.**

| artifact | what it is | needs | delivered as |
|---|---|---|---|
| [`com.vellum.ui.host`](../com.vellum.ui.host) | the toolkit-free seams: `UiExecutor`, `DirectUiExecutor`, `OneReadAtATime` | nothing — `java.util.function` and `java.util.Objects` | Maven jar **and** p2 bundle |
| [`com.vellum.rcp.ui`](../repository-rcp/com.vellum.rcp.ui) | the SWT/JFace bindings: `BackgroundWork`, `ViewRefresh`, `DisplayUiExecutor`, the merge/commit dialogs, the change tree | SWT, JFace, `org.eclipse.core.jobs`, `core.runtime` — all `provided` — plus `com.vellum.ui.host`, `repository-client` and `repository-clientkit` | Maven jar **and** p2 bundle |
| `com.vellum.rcp.platform` | Equinox bindings with no UI: `EquinoxSecureCredentialStore`, `VellumTrustStore` | Equinox secure storage, the OSGi bundle state location | p2 bundle only |
| [`repository-buildscan`](../repository-buildscan) | `DisplayThreadRule` and the bytecode scanner behind it — **test-scoped**, so your own build can assert your own thread discipline | nothing | Maven jar only (deliberately not a bundle) |

The RCP tier is a **client** of the headless SDK, not a replacement for it. Everything about projects, commits,
merges and sync lives in [ADR 0011](adr/0011-headless-vellum-sdk.md)'s `WorkspaceSdk` and
[ADR 0004](adr/0004-offline-client-kit.md)'s client kit; see [design/vellum-sdk.md](design/vellum-sdk.md). This
document is only about the two-way traffic between that SDK and a display thread.

## Mental model

An RCP host has exactly one thread that may touch a widget, and a Vellum call may take as long as a network
takes. Everything here is one of two moves:

- **Getting off the display thread** — a transport call must not run on it. `BackgroundWork` is the four shapes
  that round-trip does, and it owns the dialog, the progress and the cancellation so you own none of them.
- **Getting back onto it** — a model mutation must be serialized with editing, which in an RCP host means the
  display thread. `UiExecutor` is that seam, `DisplayUiExecutor` binds it to SWT's `Display`, and the SDK's
  realtime and sync managers hop their work through it without ever naming a toolkit.

A read that *paints* is both moves at once, which is why reads have their own two shapes (`ViewRefresh`) and
why choosing between them is the one decision in this document that is easy to get wrong. The
[state machine in ADR 0020 step 5](adr/0020-an-rcp-integration-kit.md) is the picture of the harder one.

**The single-writer contract is the invariant underneath all of it.** `ProjectSpace` has one writer; the host
decides which thread that is. Every seam here exists so that decision is made once, in one binding, rather than
at each of a hundred call sites.

## Layer 1 — `com.vellum.ui.host`: the seams, with no toolkit in them

The only artifact here this project declares **API-stable**. Its package is exported at version `1.0.0`,
and every other package this project exports is at `0.0.0`, which promises nothing, so a future break has to go to `2.0.0` and an adopter's bundle stops
resolving rather than failing at the call.

```java
public interface UiExecutor {
    void async(Runnable task);          // fire and forget onto the writer loop
    <T> T sync(Supplier<T> task);       // run on the loop and return; inline if already there
}
```

`sync` runs inline when the caller is already on the loop, so it is safe from either side of the boundary
without a deadlock question. `async` may be dropped by an implementation with no live loop — a GUI binding
does exactly that when its loop is gone — so it is for work whose completion nothing waits on.

`DirectUiExecutor` runs every task inline on the calling thread. That is the binding for a headless embedder,
a CLI, a daemon, and every test.

`OneReadAtATime<K, T>` is a bounded read for a view that something **drives**: one read in the air per key,
anything arriving behind it coalesced to the newest, a view that has gone rendering nothing, and a stale answer
coming off the screen the moment its key changes rather than when its replacement lands. Construct it with the
read, the empty answer, a worker, a `UiExecutor` and an `alive` predicate; drive it with
`wants(key, render)`. `ViewRefresh.drivenInto` is the three lines that bind it to an SWT `Control`.

> **The old names still work.** `UiExecutor` and `DirectUiExecutor` were
> `com.humanfactor.emf.repository.clientkit.host`'s through release 0.2.2 and remain there, deprecated: the
> interface as a sub-interface of this one, the class as a forwarder. An external class that `implements` the
> old name keeps compiling and stays assignable to the new type. The one break a sub-interface cannot repair is
> an external API whose *own parameter* is typed to the old name — that cannot be handed an instance which
> implements only the new one.

## Layer 2 — `com.vellum.rcp.ui`: the SWT/JFace bindings

### `BackgroundWork` — three shapes of a background round, in four signatures

```java
static <T> T run(Shell, String, Supplier<T>);
static       void run(Shell, String, Runnable);          // the same shape, for work with no answer
static <T> T reporting(Shell, String, Function<ProgressSink, T>);
static <T> T abandonable(Shell, String, BiFunction<ProgressSink, Cancellation, T>);
```

*(ADR 0020 says "`BackgroundWork`'s four shapes" and the module's own description lists three. Both are
counting something real — four signatures, three behaviours — and the two `run` overloads are one shape with
and without a return value.)*

They differ only in what the work can say and what the user can do about it:

| shape | the user sees | the work can | choose it when |
|---|---|---|---|
| `run` | a modal busy round | nothing | the call is short and bounded, and a progress bar would flicker |
| `reporting` | a progress-reporting round | name a step, report *n of m* | there is a real denominator before the work starts |
| `abandonable` | progress **and** a cancel | report, and observe cancellation | the work may outlast the user's patience and can stop safely |

`ProgressSink` and `Cancellation` are the headless SDK's, not SWT's — see
[client-progress-and-cancellation.md](design/client-progress-and-cancellation.md). That is deliberate: the
producer of progress is a client-tier operation that must not name a toolkit, so the RCP side binds the sink to
an Eclipse `IProgressMonitor` and the SDK never learns which one it got.

**A determinate total is the thing to check before reaching for `reporting`.** Attachment upload can settle the
set of blobs first and then count them; `update` cannot, because its total arrives with the span. Reporting
against a denominator you are inventing is worse than a busy round, because it reads as information.

### `ViewRefresh` — the two read shapes, and the decision between them

```java
static <T> void into(Control, String, Supplier<T>, Consumer<T>, Consumer<RuntimeException>);
static <T> void into(Control, Object key, String, Supplier<T>, Consumer<T>, Consumer<RuntimeException>);
static <T> void into(Control, Object key, String, Supplier<T>, Consumer<T>, Consumer<RuntimeException>, Elsewhere);
static <K, T> OneReadAtATime<K, T> drivenInto(Control, String, Function<K, T>, T empty);
```

`into` **supersedes**: every call starts a read, and an answer a newer read has overtaken is dropped rather
than painted.

`drivenInto` **bounds**: a read starts only when the key differs from the one showing, and a key arriving
mid-read is remembered rather than started.

**This is the choice, and it is about who calls you, not about what you read:**

| | `into` (superseding) | `drivenInto` (bounded) |
|---|---|---|
| right when | the view is **asked** — a selection changed, a part opened, an auto-update event landed | the view is **driven** — something on a clock or a stream asks repeatedly |
| cost of ten asks in a second | ten reads; nine answers discarded *after* costing what they cost | one read, then one more for the newest key; the rest coalesce |
| stale data while reading | the previous answer stays up until the new one lands | cleared at once, and the empty answer is rendered immediately |
| you supply | a supplier and two consumers | a keyed read, an empty answer, and the key on each ask |

The reason the second exists is an embedder's defect, and it is worth repeating because it is the trap: a
lyrics pane held the **previous** track's words while the next track's read was in the air. That is worse than
an empty pane, because it is wrong rather than absent and it reads as correct. If a view can be driven, assume
it will be.

`Elsewhere` is the fork seam — `ViewRefresh.onAJob()` is the Eclipse `Job` implementation, and a test passes
`(name, work) -> work.run()` to make the whole thing deterministic.

### `DisplayUiExecutor`

The SWT binding of `UiExecutor`: `async` is `Display.asyncExec`, `sync` is `syncExec`, and both become
no-ops/inline once the display is gone. Bind it once, where you build your services, and hand it to the SDK.

### The sync-interaction UI

| type | what it is |
|---|---|
| `MergeActions.readConflicts` / `.describe` | opens a `MergeSession` from the client kit — the first reads conflicts through a gateway inside a background round, the second describes an existing `ConflictInbox` |
| `dialogs.MergeWizard`, `dialogs.MergeWizardPage` | the interactive two-phase merge over that session |
| `dialogs.CommitDialog` | message, change preview, and the commit |
| `changetree.ChangeTree.create` | the operation tree widget, over `AbstractOperation`s and a `NameResolver` |

These are the pieces an adopter is most likely to **not** want: they carry a look, and a host with its own
design language will use `MergeSession` directly and build its own. That is a supported outcome — the session
is the client kit's and the dialogs are a convenience over it, not a layer you must pass through.

Two seams exist so you can take the change tree without taking our opinions:

- **`ChangeTreeSettings`** — name display (`NAME_DISPLAY_NAME` / `_ID` / `_BOTH`), type icons on or off, an
  auto-expand limit, and a remembered filter. `defaults()` is the no-host answer.
- **`ElementIcons` / `ElementTypeIcons.set`** — your icon for a type id. Unset, the tree draws none.

### `PlaintextPolicy` and `PlaintextConnectionGuard`

A three-valued host policy — `ALLOW`, `WARN`, `REFUSE` — over the question *"is this connection about to put a
password on the wire in clear?"*. `exposesPassword` and `isLoopback` are the predicates;
`permitInteractive` prompts through a `Shell`, `permitUnattended` does not. `from(String)` parses a
configured value and **defaults to `WARN`** for anything it does not recognise, which is a security-relevant
choice made deliberately: an unparseable policy must not silently become `ALLOW`.

## Layer 3 — `com.vellum.rcp.platform`: Equinox, with no UI

`EquinoxSecureCredentialStore` implements the SDK's `CredentialStore` over Equinox secure storage
([ADR 0003](adr/0003-local-credential-store.md)); `VellumTrustStore` manages a truststore in the bundle state
location. They are a separate bundle from the UI kit precisely so a headless OSGi host — a build agent, a
server-side Equinox app — can take them without SWT.

**p2 only.** Unlike the two above, this one is an `eclipse-plugin`, so it reaches you through the SDK p2
repository and not from Maven. If your build is plain Maven, these two classes are the ones you will have to
rebind yourself.

## Layer 0 — `repository-buildscan`: asserting your own discipline

Test-scoped, dependency-free, and **deliberately not an OSGi bundle** so it cannot leak into a product.
`DisplayThreadRule` takes a config — your source roots, your own type names, your display-side entry points,
your backgrounding helpers, your acknowledged detached callbacks, and the blocking primitive you care about —
and returns an inventory and a two-way verdict: what appeared that you have not acknowledged, and what you
acknowledged that has gone.

This is the part of the kit that is easiest to overlook and hardest to rebuild. The discipline above is only
worth anything if a new call site cannot quietly break it, and a human reviewer will not catch the twelfth one.
`CompiledOutput.requireFresh` is in the same jar because a scan over stale bytecode is a confident wrong
answer; call it first and pass your own rebuild command, because the remedy it prints is yours and not ours.

## Options and considerations

### Which layers apply to you

| your host | take | leave |
|---|---|---|
| **Eclipse RCP application** | all four | the dialogs, if you have your own design language |
| **Plain-Maven SWT/JFace app** (no OSGi) | `com.vellum.ui.host` + `com.vellum.rcp.ui` from Maven | `com.vellum.rcp.platform` — rebind the credential and trust stores yourself |
| **JavaFX / Swing desktop** | `com.vellum.ui.host` only | everything SWT; write your own ~20-line `UiExecutor` |
| **Headless embedder, CLI, daemon** | `com.vellum.ui.host`, bound to `DirectUiExecutor` | the rest |
| **Browser SPA** | none of this — see the [Web SDK reference](vellum-web-sdk-reference.md) | — |
| **Any of the above, for your own tests** | `repository-buildscan` | — |

The split is not arbitrary: `com.vellum.ui.host` exists *because* a consumer could not adopt the seams under
their old package name, and the one thing it guarantees is that taking three types costs you no dependency at
all.

### The stability you are actually being offered

| artifact | promise |
|---|---|
| `com.vellum.ui.host` | **API-stable.** Signatures are written down and a guard requires them to keep being published; the exported package is `1.0.0` and a break must go to `2.0.0` |
| `com.vellum.rcp.ui` | **no promise.** Pinned — every signature is recorded and a change shows as a reviewed diff — but it grew three tiers in a month and may grow again |
| `com.vellum.rcp.platform` | no promise, and not pinned either: it is an `eclipse-plugin`, so its output is outside the guard that reads compiled jars |
| `repository-buildscan` | no promise. Its consumers are opt-in and can pin a version |

Read "pinned" as *you will be able to see what changed*, and "stable" as *this is not going to change*. If you
need the second for anything in the middle two rows, say so — it is a decision the project has shown it will
take when asked, and it is cheaper to take before an adopter is on it than after.

### What the host still owns

The kit deliberately does not decide these, and a host that forgets one has a bug the kit cannot see:

- **Which thread is the writer.** You bind `UiExecutor` once. Bind it twice, to two loops, and the
  single-writer contract is gone with nothing to tell you.
- **Whether a view is asked or driven**, per view. See the `into` / `drivenInto` table.
- **The plaintext policy**, including what your configuration calls it.
- **Icons and name display** for the change tree, if you use it.
- **Your own acknowledged detached callbacks** for `DisplayThreadRule`. The list is a statement about your
  code; ours is no use to you.

### Things that will bite

- **`sync` from a worker while the display thread waits on that worker.** `UiExecutor.sync` is inline-safe, not
  lock-safe. The deadlock is yours to avoid, and the way to avoid it is to not hold anything across it.
- **Taking the SDK by `Require-Bundle`.** Consume it by package. [ADR 0010](adr/0010-adding-eclipse-features-without-split-packages.md)
  explains the split-package reasons and the lint that holds the line; an adopter that bundles-requires the SDK
  works until a package moves.
- **Compiling the kit against a different SWT fragment than you ship.** The kit declares SWT `provided` and
  names no fragment, which is what lets one jar serve every OS — the host supplies the fragment.
- **Assuming `async` ran.** It may be dropped if the loop is gone. Nothing that must happen belongs in `async`
  alone.
- **A read that mutates.** `OneReadAtATime`'s read runs off the loop, so it must not touch the project model —
  the single-writer contract is the other side of that promise. A get-or-create accessor is the usual way this
  happens by accident.

### If you adopt none of it

That is a real option and the price is written down: the display-thread transport-call inventory ran to a dozen
entries in this project, rule 4 of `OneReadAtATime` came from an embedder's shipped defect, and the
plaintext-policy default is the kind of decision that is wrong once and quietly. The kit is the argument in
those javadocs as much as the code, which is why every artifact here publishes its sources.

## See also

- [ADR 0020](adr/0020-an-rcp-integration-kit.md) — the decision, the four tiers, the state machine, and what
  the record declined to build
- [`repository-rcp/README.md`](../repository-rcp/README.md) — the RCP tree, the target platform, and what to do
  when an Eclipse workspace will not resolve the kit
- [`com.vellum.rcp.ui/README.md`](../repository-rcp/com.vellum.rcp.ui/README.md) — the bundle's own tour
- [the-workbench-sync-lock.md](design/the-workbench-sync-lock.md) — what the thread discipline cost to get right
- [client-progress-and-cancellation.md](design/client-progress-and-cancellation.md) — the progress and
  cancellation seams the background rounds bind
- [design/vellum-sdk.md](design/vellum-sdk.md) and [design/vellum-rcp-index.md](design/vellum-rcp-index.md) —
  the headless SDK this sits on, and the workbench design notes
- [Web SDK reference](vellum-web-sdk-reference.md) — the same job for a browser host
