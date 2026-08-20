# Vellum SDK — EMF Golden Paths sample (Extended Library)

The **type-safe, ergonomic** companion to [`vellum-sdk-emf-sample`](../vellum-sdk-emf-sample/). Same offline
collaboration loop over the classic **Extended Library** metamodel, but driven through the built **Golden Paths**
convenience layer and edited with the **generated model classes** — so an edit is `book.setTitle("…")` /
`book.setAuthor(writer)` / `book.setCategory(BookCategory.SCIENCE_FICTION_LITERAL)`, not reflective
`eSet(feature(bookClass, "title"), …)`. The pair is the pedagogy: the first sample shows the raw spine, this one the
recommended way. It is the code companion to the design note
[`docs/design/emf-goldenpaths-sample.md`](../docs/design/emf-goldenpaths-sample.md).

## Run it

```sh
# from the repo root
mvn -q -pl vellum-sdk-emf-goldenpaths-sample -am compile exec:java   # narrated tour
mvn -q -pl vellum-sdk-emf-goldenpaths-sample -am test                # the asserting test
```

Type-safe classes come from the plain-Maven [`vellum-sdk-emf-sample-model`](../vellum-sdk-emf-sample-model/) module
(the generated Extended Library model, vendored JDK-only from the Eclipse EPL example). Because `EmfModelMapper` creates
EObjects through the registered `EFactory`, the mapper hands back real `BookImpl` instances that cast to `Book` — **no
change to Vellum was needed** to edit type-safely.

## What runs today (scenes 1–7, asserted)

Two librarians, **Ada** and **Bob**, curate one shared library over an embedded `LocalServer`. Scenes 1–5 and 7 run
in-process; scene 6 runs over the server's HTTP + SSE:

1. **Provision & share** — Ada authors a seeded `Library` (a `Writer` and a `Book`) with `EXTLibraryFactory` and shares
   it through `EmfWorkspace.of(conn).share(…, EXTLibraryPackage.eINSTANCE, …)`.
2. **Checkout** — Bob opens a write-through `EmfProject` at head via `EmfWorkspace.of(conn).checkout(…)`.
3. **Offline divergence** — Ada retitles the book (`book.setTitle`); Bob creates a second `Book`, adds it to
   `library.getStock()`, and sets its author (`book.setAuthor(writer)`, maintaining the `Writer.books` `eOpposite`) —
   ordinary type-safe EMF, recorded automatically by the handle.
4. **Commit-with-rebase convergence** — `ada.push(…)`; `bob.push(…, new PreferLocalPolicy())` rebases onto Ada's moved
   head; `ada.update()` pulls Bob's new book (recorder auto-suspended, so it doesn't echo). Both replicas converge to
   one head with both books and Ada's retitle intact — asserted.
5. **Conflict resolution** — both edit the *same* title offline; `bob.update()` reports `CONFLICT` (nothing applied);
   `bob.resolve(new PreferLocalPolicy())` then `bob.push(…)` keeps Bob's edit, rebased.
6. **Live auto-update** — over HTTP + SSE: Ada retitles the book through her EMF handle and `push`es; Bob's replica
   auto-updates, awaited through `RemoteChangeWatch.awaitRemoteChange(…)` (no `CountDownLatch`). Bob is a
   *recorder-less* write-through watcher (a plain `EmfProject`-backed `ProjectSpace`), so the applied span mutates his
   live resource without echoing — the honest state today, since the handle folds live-update in for an *editor* but a
   *watcher* workspace is still assembled by hand (a candidate handle extension).

7. **Do / undo** — the design note's flagged **gap**: do/undo is an EMF.Edit command-stack model (a different edit
   surface — execute a `Command` vs `edit(Consumer)`), so it is wired at the kit layer, not through the handle. A
   `SetCommand` over the generated feature literal `EXTLibraryPackage.Literals.BOOK__TITLE` retitles the book;
   `stack.undo()` / `stack.redo()` revert and restore it; the `CommandStackChangeRecorder` flushes on execute, undo,
   *and* redo (pending grows 1 → 2 → 3); the redone edit commits and a peer reads it at head. Making do/undo a
   first-class handle verb (a command-stack `EmfWorkspace` flavor) is the candidate extension this scene motivates.

Every scene asserts inline (via `require(...)`), so `ExtendedLibraryGoldenPathsTourTest` guards the tour.

## Scaffolded next (scenes 8–10)

Each names the layer it lives at today (see the design note's operation→verb table). The rest are candidate extensions
of golden-paths Option&nbsp;1:

- **8 — Attachments:** `BlobService` / `HttpBlobTransport` (kit).
- **9 — History & revert:** `HttpHistoryGateway` (kit).
- **10 — Presence:** `JettyHttpServer.withPresence` — `LocalServer` is JDK-only (no WebSocket).

## The breadth this unlocks

Type-safe accessors make the rich EMF features one-line, obviously-correct edits — several were only *described* in the
first sample's prose: the `BookCategory` **unsettable** enum (`setCategory` / `isSetCategory` / `unsetCategory`), the
`Book.author` ↔ `Writer.books` **`eOpposite`**, containment (`Library.getStock()`), the `Library.people` **FeatureMap**
(`getPeople()` vs derived `getWriters()`), and `VideoCassette.getCast()` (multi cross-ref, no opposite). The core loop
exercises the enum, the opposite, and containment today; the remaining breadth features are the natural next scenes.
