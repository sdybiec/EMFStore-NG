# Golden paths for the Workspace SDK — reducing developer cognitive load

**Status:** design note — **all six options are built.** Options 1–3 landed the structural core (the handles, the EMF
seam, the server-in-a-box); Option 5 the drift-guarded cookbook; Option 4 the outcome ergonomics; and Option 6 the
layering/naming discipline. Options and considerations for lowering the number of moving parts a developer must
understand to use Vellum programmatically, and for offering a short **golden path** per common scenario. Grounded in the
just-built [`vellum-sdk-emf-sample`](../../vellum-sdk-emf-sample/): a ten-scene tour that, to show the whole platform,
had to hand-wire roughly fifteen collaborators — `RepositoryService`, `Project` / `EmfProject`, `ProjectSpace`,
`SynchronizationController`, `NotificationChangeRecorder` / `CommandStackChangeRecorder`, `ControllerSyncGateway`,
`AutoUpdater` + `SseCommitNotifier`, `BlobService` + `ProjectSpaceFileNodeStore` + `HttpBlobTransport`,
`HttpHistoryGateway`, `WebSocketPresenceTransport` + `PresenceChannel`, `RepositoryHttpServer` / `RepositoryHttpClient`,
`SecuredRepositoryService` + `SessionManager` + auth, plus `CheckoutResult` / `CommitResult` / `UpdateResult` and a
`CountDownLatch`. Each is well-designed in isolation; the cost is in the *assembly*.

**Related:** [vellum-sdk.md](vellum-sdk.md) (the `WorkspaceSdk` façade this note extends), [ADR 0011](../adr/) (the SDK
packaging), [tier-a-client.md](tier-a-client.md) (the recorder backends), [emf-extlibrary-sample-app.md](emf-extlibrary-sample-app.md)
(the sample whose hand-rolled helpers are the evidence, and the prototypes, for the abstractions proposed here),
[vellum-sdk-cookbook.md](vellum-sdk-cookbook.md) (the built Option 5 recipes).

---

## The problem, from the sample

The sample is the clearest possible statement of the gap. Its author needed a `Librarian` helper — a private class that
bundles a checkout into a write-through `EmfProject`, installs a recorder on a `ProjectSpace`, holds a
`SynchronizationController`, and wraps the commit-with-rebase loop *including the recorder-suspend-around-update dance* —
and an `EmbeddedServer` helper that assembles a secured `RepositoryHttpServer` with sessions, a blob store, and SSE. In
other words: **to use the platform, the sample had to first build the abstractions the platform doesn't ship.** Those two
helpers are the missing SDK surface, discovered empirically.

Five distinct sources of cognitive load, each addressable independently:

1. **The façade stops short.** [`WorkspaceSdk`](../../repository-client/src/main/java/com/humanfactor/emf/repository/client/workspace/WorkspaceSdk.java)
   covers open / login / share / checkout / commit / update / sync / resolve / conflicts, but its `edit()` returns a
   *neutral* `ApiChangeRecorder`, and it exposes **no** surface for the rich scenarios — EMF write-through editing, live
   events, blobs, presence, history. For those you drop through to `ProjectSpace` + `SynchronizationController` + the kit
   gateways, i.e. back to hand-wiring.
2. **A footgun on the critical path.** With a live write-through `EmfProject`, the notification recorder must be
   **suspended around `update()`** or applied incoming ops echo back as local edits. It is invisible in the type system,
   it is the first thing every EMF integrator hits, and the sample has to teach it explicitly.
3. **Server standup is boilerplate.** Standing up anything past the in-process `RepositoryService` means composing
   `SecuredRepositoryService` + `SessionManager` + `InMemoryAuthenticationStrategy` + `AclAuthorizationStrategy` +
   `RepositoryHttpServer` (+ `.withBlobStore` + `.withNotifications` + Jetty for presence). Necessary for production;
   pure ceremony for "let me try it."
4. **Feature wiring is multi-object.** Every capability is a small constellation: auto-update = `AutoUpdater` +
   `SseCommitNotifier` + `ControllerSyncGateway` + `ProjectSpace`; blobs = `BlobService` + `FileNodeStore` +
   `BlobTransport`; presence = server `PresenceHub` + authorizer + client `WebSocketPresenceTransport` + `PresenceChannel`
   + `PresenceRegistry`. The developer must know the constellation before writing a line.
5. **Primitives leak.** Typed results are informative but plural (`CheckoutResult` / `CommitResult` / `UpdateResult` /
   `SyncResult` / `MergeResult`); async scenes surface raw `CountDownLatch`. The 80%-case developer wants "commit and
   tell me if it conflicted," not a status enum plus a latch.

The through-line: **the SDK is a superb kit of orthogonal parts and a thin façade over the simplest slice; it lacks the
task-shaped layer in between.** Nothing here argues for removing a part — the kit is the platform's power, and the RCP
workbench and clientkit consumers rely on it. The argument is for *adding a task-shaped layer above it.*

## Option 1 — a rich "project handle" (the highest-leverage move) — **BUILT**

**Built** in `repository-client` as [`WorkspaceProject`](../../repository-client/src/main/java/com/humanfactor/emf/repository/client/workspace/WorkspaceProject.java)
(+ `WorkspaceSdk.project` / `checkoutProject` / `shareProject` factories, `PushConflictException`, and a two-client
`WorkspaceProjectTest`). The handle binds a local name once and delegates to the façade, so it and `WorkspaceSdk.use`
always agree. The headline verb is `push(message[, policy])`: the optimistic commit-with-rebase loop (commit → on
`REJECTED` update under the policy → retry) that the sample hand-rolled, promoted to one operation — the merge policy
stays explicit, defaulting only to the safe `AbortOnHardConflictPolicy`, with a declined hard conflict surfaced as
`PushConflictException` carrying the live inbox.

Today `checkout` / `use` / `share` return a bare `ProjectSpace`. Return instead a **`WorkspaceProject`** handle that
exposes the *verbs* and hides the collaborators — one object the developer discovers by autocomplete:

```java
WorkspaceProject p = sdk.checkout("server", "library");   // or sdk.use(...)
p.edit(model -> model.get(book).setTitle("…"));           // metamodel-aware editing, recorder managed
CommitOutcome c = p.commit("retitle");                    // one result, conflict is a state on it
p.onRemoteChange(ev -> …);                                // auto-update, no AutoUpdater/SseCommitNotifier
p.attach("/covers", "dune.png", bytes);                   // BlobService folded in
p.history().tag("v1.0");                                  // HistoryGateway folded in
p.presence().announce(book);                              // presence folded in
p.close();
```

The handle owns the `ProjectSpace`, the recorder, the controller, and lazily the gateways — the constellations of source
(4) collapse to method calls. This is precisely what the sample's `Librarian` is, promoted from a private helper to a
first-class type. It is the single change that removes the most surface area, because it turns "know fifteen classes and
how they compose" into "know one object and its verbs."

## Option 2 — an EMF-aware façade seam (kill the recorder footgun) — **BUILT**

**Built** in `repository-clientkit-emf` as [`EmfWorkspaceProject`](../../repository-clientkit-emf/src/main/java/com/humanfactor/emf/repository/clientkit/emf/workspace/EmfWorkspaceProject.java)
+ the reusable [`RecorderManagedController`](../../repository-clientkit-emf/src/main/java/com/humanfactor/emf/repository/clientkit/emf/workspace/RecorderManagedController.java)
+ the `EmfWorkspace.of(ServerConnection)` entry, with a two-client `EmfWorkspaceProjectTest`. `edit(Consumer<XMIResource>)`
hands the developer a live EMF graph edited with ordinary EMF (recorded automatically); every incoming-applying verb —
`update` / `resolve` / `sync` and the rebase step of `push` — brackets the notification recorder with `suspend`/`resume`,
so the applied span cannot echo back as a local edit. The test's load-bearing assertion is that after `update()` the
puller is **not** dirty. It takes a `ServerConnection` (HTTP or in-process) rather than the neutral SDK, so the EMF
binding builds its own write-through project space — layering the neutral/EMF split, not collapsing it.

### What the bracket costs, and what now watches it

Suspension is blanket. Everything the recorder would have recorded in the window is discarded — not only the span
being applied — so a mutation made by *anything else* during an apply is lost with it. That is the failure EMFStore
is known for: an `ItemProvider` maintaining a derived feature from `notifyChanged()` writes the model while the
recorder is deaf, and the edit is in the working copy and in no change package. Nothing throws; the divergence
appears on a different machine.

Three things now stand between that and silence, in increasing order of what they can say:

1. **A count.** `ChangeRecorder.droppedWhileSuspended()` — on the SPI, so every backend has it — and
   `RecorderManagedController.droppedDuringApplies()` / `onApplyWindow(…)` per window. This makes "nothing was
   recorded here" and "seventeen operations were thrown away here" stop being the same observation.
2. **Attribution.** The controller announces the span it is about to apply (`SynchronizationController.onApplying`),
   the recorder hands over each discarded operation (`ChangeRecorder.onDropped`), and at the window's end any drop
   touching no element the span announced is reported through `RecorderManagedController.onUnattributed(…)`. That
   drop is a reaction, and it is exactly the edit the bracket loses.
3. **The verbs themselves**, which is what makes 1 and 2 reachable: `update` ×2, `resolve`, `sync` ×2 and now
   `revert` all run inside the bracket, and `EmfWorkspaceProject` names every one of them.

**The matching is by feature.** `AbstractOperation.involvedFeatures()` reports every place an operation writes as a
`FeatureTouch` — an element together with a feature name where it can name one — and a window is clean when the
announced span accounts for every place its drops wrote. This began at element granularity, which could not separate
a reaction from the span's own echo whenever both wrote the same object: a listener retitling in response to a
rename was invisible. Naming the feature closes that.

The narrowing is only safe because three shapes of legitimate edit write more than the feature they name, and each
says so:

- A **bidirectional reference** writes both ends, and is recorded as two operations that each hold the other's owner.
  So a reference operation names the *opposite* feature it writes. A wildcard there would make the two halves of one
  edit accuse each other on every reference update in the system.
- A **create or delete** writes an element wholesale and can name no feature of it, so it reports the whole element.
  `FeatureTouch.covers` is asymmetric for this reason: an expectation of "all of X" accounts for an observation of
  "X's title", and never the reverse.
- A **containment link** re-parents its far end through no feature of that element, so the far end is a wildcard —
  and the create the same edit records carries the wildcard anyway.

What stays coarse is coarse because the model is: a span that writes an element wholesale accounts for any later
write to it in the same window, because it genuinely did write all of it. That residue is honest; the alternative is
to invent a feature name, and a precise-looking answer that is wrong costs more than a wildcard that admits what it
does not know. The base-class default is the wildcard, so an operation type that has not overridden
`involvedFeatures()` stays exactly as permissive as before and can never be the cause of a false accusation.

Nothing throws, either: the reaction is discovered mid-apply and `applyRaw` has no rollback, so the window completes
and the report follows it. A hand-rolled `suspended(…)` window that announces no span is not reconciled at all — it
is counted by `unannouncedWindows()`, so "found nothing" and "never looked" stay distinct.

The façade is metamodel-agnostic by design; EMF must layer on, not merge in. Add an EMF-flavored entry that returns an
**EMF-backed `WorkspaceProject`** whose `edit(...)` hands the developer a live `Resource`/`EObject` graph and whose
`update()`/`resolve()` **auto-suspend the recorder** internally. Source (2) — the footgun — disappears entirely:

```java
EmfWorkspaceProject p = EmfWorkspace.of(sdk).checkout("server", "library", extlibPackage);
p.edit(res -> ((Book) res.getEObject("b0")).setTitle("…"));   // ordinary EMF
p.commit("edit");  p.update();                                 // recorder lifecycle handled for you
```

Same shape as Option 1, one binding down. The auto-managed recorder lifecycle is worth building even independent of the
façade: a small wrapper that installs the recorder and brackets every `update`/`resolve` with `suspend`/`resume` removes
the most dangerous manual step in the whole API.

## Option 3 — a server-in-a-box builder — **BUILT**

**Built** in `repository-cli` (the one module that joins the client SDK to a concrete server) as
[`LocalServer`](../../repository-cli/src/main/java/com/humanfactor/emf/repository/cli/LocalServer.java) with a
`LocalServerTest`. `LocalServer.inMemory().withUser("ada","pw").start()` composes the secured node (session auth + ACL +
blob store + version-event notifications) on an ephemeral loopback port; `openWorkspace(root)` returns a `WorkspaceSdk`
wired in-process to it, and `login([user,pw])` an authenticated `RepositoryHttpClient` over the wire. Non-durable by
construction — the production path stays `ServerLauncher`. Presence (WebSocket/Jetty) stays out of this lean module, as
it was a separate helper in the sample too.

Promote the sample's ad-hoc `EmbeddedServer` into the SDK as a **`LocalServer` / `TestServer` builder** with
batteries-included defaults, so trying Vellum (or writing a test) is one line:

```java
try (LocalServer server = LocalServer.inMemory()          // auth, blob store, SSE, presence pre-wired; port 0
        .withUser("ada", "pw").start()) {
    WorkspaceSdk sdk = server.connect("ada", "pw");        // a logged-in SDK against it
    …
}
```

Defaults do the composition (`SecuredRepositoryService` + `SessionManager` + `AclAuthorizationStrategy` + blob store +
notifications + optional Jetty-for-presence); a production deployment still assembles the pieces explicitly. This erases
source (3) for the "try it / test it" path without touching the production path.

## Option 4 — outcomes over primitives, with a throwing fast path — **BUILT**

**Built** in two parts. In `repository-client`, `CommitResult` / `UpdateResult` / `SyncResult` gain an `orThrow()` that
returns the useful `VersionId` on a happy outcome and throws a new `SyncOutcomeException` on the unhappy one (a
stale-base rejection, a hard conflict, or a pre-commit `INVALID` whose violations ride the exception) — so
`p.commit(msg).orThrow()` reads linearly while callers that branch keep the typed result (`SyncOutcomeOrThrowTest`). In
`repository-clientkit`, [`RemoteChangeWatch`](../../repository-clientkit/src/main/java/com/humanfactor/emf/repository/clientkit/realtime/RemoteChangeWatch.java)
wraps an `AutoUpdater` with `onRemoteChange(Consumer)` and a race-free `awaitRemoteChange(Duration)`, so live-editing
code and tests no longer hand-roll a `CountDownLatch` (the cookbook's live recipe is rewired to it). The safe defaults —
default branch, `AbortOnHardConflictPolicy` — were already baked into the handles.

Keep the typed results for callers that branch on status, but offer a **convenience overload that throws** on the
unhappy path so the common case reads linearly, and fold "conflict" into one place:

```java
p.commit("edit");                     // throws CommitConflictException on a real conflict
CommitOutcome c = p.commitOrReport("edit");   // typed result for callers that want to branch
```

And replace raw latches (source 5) with a callback/await surface on the handle — `onRemoteChange(Consumer)` and an
`awaitRemoteChange(Duration)` for tests — so no one hand-rolls a `CountDownLatch`. Sensible **defaults** (default branch,
`AbortOnHardConflictPolicy`, default heartbeat) let the developer specify less; the knobs stay available as overloads.

## Option 5 — golden-path recipes (cheapest, ship first) — **BUILT**

**Built** as [`docs/design/vellum-sdk-cookbook.md`](vellum-sdk-cookbook.md), quoting seven recipes verbatim from
[`Cookbook.java`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/cookbook/Cookbook.java)
in `repository-integration-tests`. `CookbookTest` both runs every recipe end to end (each stands up its own
`LocalServer`, so it runs with only a JDK) **and** enforces the "quote the compiled source" discipline mechanically: a
drift-guard test dedents each `// #region` and asserts the doc's quoted block matches it byte-for-byte, so prose and
code cannot diverge. Recipes 1–4 ride the golden-path handles (`WorkspaceProject` / `EmfWorkspaceProject`); 5–7 use the
kit gateways for the flows a handle does not yet fold in.

Independent of any code change, a small **cookbook** of copy-paste recipes — one screenful each, compiled and tested —
covers the top scenarios and is the fastest cognitive-load win:

| Recipe | The task |
|---|---|
| **Single-user edit** | open → checkout → edit → commit |
| **Two-user collaboration** | two workspaces, offline edits, commit, update, converge |
| **Resolve a conflict** | detect, then pick a merge policy |
| **Live co-editing** | subscribe to remote commits; auto-update |
| **Attach a file** | attach a blob, commit, open it elsewhere |
| **Browse & revert history** | list versions, tag, check out an earlier one |
| **Onboard an EMF model** | map → share → edit through the recorder |

The `it/example` gallery and the sample already *contain* these flows; a recipe extracts each into a named, minimal,
literate snippet the docs quote from compiled source (so prose and code cannot drift). This is the same "quote the
compiled source" discipline the sample's README uses.

## Option 6 — progressive disclosure by layering & naming — **BUILT**

**Built** as documentation and naming only — nothing moved. A `client.workspace` [`package-info`](../../repository-client/src/main/java/com/humanfactor/emf/repository/client/workspace/package-info.java)
frames that package as the documented **front door** (`WorkspaceSdk` / `WorkspaceProject` / outcomes, with pointers to
the EMF flavor, `LocalServer`, and the cookbook); the parent `client` [`package-info`](../../repository-client/src/main/java/com/humanfactor/emf/repository/client/package-info.java)
frames itself as the **SPI / power layer** beneath it; and `@apiNote` signposts on `ProjectSpace`,
`SynchronizationController`, and `ApiChangeRecorder` point a newcomer at the handle. The discipline has teeth: an
ArchUnit rule (`ModuleBoundaryTest#thePowerLayerDoesNotDependOnTheWorkspaceFacade`) fails the build if the power layer
ever reaches up into the façade — so the "which door" story cannot rot into one tangled surface.



Make the 80% API visibly small and the power-user layer visibly separate, so a newcomer's autocomplete shows a handful
of verbs, not the whole kit. Concretely: a `…client.workspace` façade package (façade + `WorkspaceProject` + outcomes)
as the documented entry, with `ProjectSpace` / `SynchronizationController` / gateways / transport framed as the SPI /
power layer (package-doc, `@since`/`@apiNote`, or a `spi` sub-package). Nothing moves that the RCP/kit consumers depend
on; the *documentation and naming* tell the newcomer which door to use.

## Considerations & pitfalls

- **Hide collaborators, never decisions.** The seams that carry real semantics — merge policy, offline-vs-online,
  conflict resolution — must stay explicit. A golden path that silently picks a merge policy hides the one choice that
  changes correctness. Convenience defaults are fine *only* when the default is safe (`AbortOnHardConflictPolicy` is) and
  the override is one argument away.
- **Layer the neutral/EMF split, don't collapse it.** The metamodel-agnostic core is load-bearing (JSON-LD, Rubric, and
  future bindings all ride it). The handle and façade must come in a neutral flavor and per-binding flavors, mirroring
  `vellum-sdk` / `vellum-sdk-emf` — not fuse EMF into the core.
- **Encode the threading contract.** `ProjectSpace` is single-writer; the handle must take (and default) an injectable
  serializing executor, not assume one. Hiding the contract without honoring it just moves the footgun.
- **Additive, not subtractive.** Everything proposed sits *above* the existing types. The kit stays; the conformance
  TCK, the RCP workbench, and `VellumCli` keep using the low-level seams. This is a convenience layer, not a rewrite.
- **The façade must stay headless-testable.** `WorkspaceProject` and `LocalServer` should run over the in-process
  substrate so they are asserted the same way the SDK already is — the handle is only trustworthy if CI exercises it.
- **Discoverability beats a flat façade.** A fluent handle whose verbs surface in autocomplete teaches the API better
  than a `WorkspaceSdk` with thirty methods; prefer distributing the verbs onto the object they act on.

## Recommended shape

Sequence by leverage-per-effort. **All of it is now built** — the structural core first, then the polish tail.

1. **The `WorkspaceProject` handle (Option 1) + auto-managed recorder (Option 2).** ✅ **Built.** The structural win —
   the sample's `Librarian` is promoted into the SDK as `WorkspaceProject` (neutral) and `EmfWorkspaceProject` (EMF), the
   EMF flavor owns the recorder lifecycle through `RecorderManagedController` so the footgun cannot fire, and `push`
   folds the commit-with-rebase loop into one verb. (Folding events/blobs/history/presence in as further verbs on the
   handle is the remaining reach of Option 1.)
2. **The `LocalServer` builder (Option 3).** ✅ **Built.** The sample's `EmbeddedServer` is promoted into `repository-cli`
   as `LocalServer`; standup ceremony for trying and testing is one line.
3. **Recipes (Option 5).** ✅ **Built.** The seven golden paths are extracted into a drift-guarded, tested cookbook —
   each recipe a few lines, since the handles and `LocalServer` do the heavy lifting.
4. **Outcome ergonomics + defaults (Option 4)** and **layering/naming discipline (Option 6)** — ✅ **Built** as the
   steady polish: the `orThrow()` fast path and latch-free `RemoteChangeWatch`, and the front-door/power-layer
   package docs plus the ArchUnit rule that keeps the two layers honest.

The proof that these are the right abstractions is that the sample *already grew them by hand*. Building the sample was,
in effect, a usability test of the SDK; the `Librarian` and `EmbeddedServer` helpers are its findings. Promoting them —
plus a cookbook — turns "understand fifteen classes and how they compose" into "call the verbs on a project handle,"
without taking a single seam away from the power users who need them.
