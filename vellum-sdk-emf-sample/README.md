# Vellum SDK — EMF sample (Extended Library)

A runnable, headless walkthrough of the Vellum offline collaboration loop, driven through the **EMF binding** over the
classic **Extended Library** metamodel. It is the code companion to the design note
[`docs/design/emf-extlibrary-sample-app.md`](../docs/design/emf-extlibrary-sample-app.md).

Two librarians, **Ada** and **Bob**, curate one shared library. Each edits its own checked-out copy with ordinary EMF
(`EcoreUtil.create`, `eSet`, containment `EList` edits) on a live `XMIResource`; a `NotificationChangeRecorder`
translates those EMF notifications into Vellum's neutral operation algebra, which then `share` / `checkout` / `commit` /
`update` through the client SDK spine (`ProjectSpace` + `SynchronizationController`) against an **embedded in-process
server** — so the whole thing runs with just a JDK.

## Run it

```sh
# from the repo root — run the narrated tour
mvn -q -pl vellum-sdk-emf-sample -am compile exec:java

# or run the asserting test
mvn -q -pl vellum-sdk-emf-sample -am test
```

## What the spine demonstrates today

A deterministic, asserted core loop (`ExtendedLibraryTour`):

1. **Provision & share** a seeded Extended Library (a `Library` with `Writer`s and `Book`s under `stock`, each `Book`
   authored by a `Writer`).
2. **Two checkouts** into write-through `EmfProject`s.
3. **Offline divergence** — Ada and Bob both retitle the same `Book` (a real collision) and each make disjoint edits (a
   page count, a new `Book` with its `author`).
4. **Commit with rebase** and drain — Bob's commit is rejected against Ada's moved head, rebases under
   `PreferLocalPolicy`, and re-commits; both replicas then **converge** to the one server head (asserted).

This already exercises containment (`Library.stock`), a bidirectional reference with `eOpposite`
(`Book.author` ↔ `Writer.books`), scalar attributes, element creation, and operation-based merge — the load-bearing
EMF features, end to end through the sync engine.

**Scene 5 — conflict resolution — is wired.** Two clients edit the same `Book.title` offline;
`FineGrainedConflictDetection` (per element *and* feature) tells a genuine collision apart from coexisting edits. A
plain `update()` *reports* the collision and leaves the workspace untouched; the same collision is then resolved three
ways — keep-local (`PreferLocalPolicy`), take-incoming (`PreferIncomingPolicy`), and, across two independent collisions
in one update, an `InteractiveMergePolicy` that answers each decision on its own (keep one book, take the other).

**Scene 7 — do / undo — is also wired.** A librarian edits through an EMF.Edit `EditingDomain` + undoable
`BasicCommandStack`, recorded by a `CommandStackChangeRecorder`: a `SetCommand` retitles a `Book`, then `undo()` and
`redo()`. The recorder flushes on execute, undo, *and* redo, so each is captured as a further Vellum operation (pending
grows 1 → 2 → 3) and the model stays in lock-step with the operation log; the redone edit then commits and a peer sees
it at head. All of this is asserted by the tour, so the test guards do/undo too.

## What is scaffolded for later

The tour prints a `[scaffold]` line for each remaining scene, naming what to wire and the existing
`repository-integration-tests` example that already demonstrates it:

| Scene | Wire | Existing example |
|---|---|---|
| Live auto-update | `AutoUpdater` + `SseCommitNotifier` over `RepositoryHttpServer` | `it/example/AutoUpdateOverSseTest` |
| Attachments (blobs) | `WorkspaceSdk.dir` + `BlobService.attach` | `it/example/WorkbenchAttachmentsOverHttpTest` |
| History & revert | `HistoryGateway` + `WorkspaceSdk.checkoutVersion` | `com.vellum.workbench.tests` history live tests |
| Presence | `PresenceManager` | `repository-integration-tests/it/presence` |

The richer EMF features the metamodel carries but the spine does not yet edit — the `BookCategory` enum, the
`Library.people` **feature map**, and `unsettable`/derived features — are pinned for round-trip fidelity by
`ExtendedLibraryRoundTripTest` (in `repository-rcp/com.vellum.workbench.samples.extlibrary.tests`).

## The one seam to get right

The façade is metamodel-agnostic; EMF layers onto the `ProjectSpace` it hands back. When `update()` applies an incoming
span to a **live write-through `EmfProject`**, the notification recorder must be **suspended** (`recorder.suspend()` /
`resume()`), or those applied mutations echo back as new local edits. The tour's `Librarian.suspendedUpdate(...)` shows
the pattern — it is the first thing a real EMF integrator hits.
