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

## What runs today (all twenty-nine scenes, asserted)

Two librarians, **Ada** and **Bob**, curate one shared library over an embedded `LocalServer`. Scenes 1–5, 7, 11,
13–16, 20, 21, 24, 27, and 29 run in-process; scenes 6, 8, 9, 12, 17–19, 22, 25, and 26 run over the server's HTTP
(+ SSE for 6 and 19); scenes 10 and 28 run over a Jetty-hosted WebSocket; scene 23 spawns a real child process. Scenes
22–29 are the platform/admin & richness tier — all kit/service-level, none yet handle verbs:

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

8. **Attachments** — Ada attaches a content-addressed cover-image blob through the kit's `BlobService` (cached, uploaded
   on `uploadPending`, then a File node committed); Bob checks out the *reference* and `open`s it to download the exact
   bytes. Attachments are opaque bytes orthogonal to the model, so this runs on plain `ProjectSpace`s. (Kit — not yet a
   handle verb.)
9. **History & revert** — Ada retitles the book twice through her EMF handle (type-safe), lists the version graph through
   the kit's `HttpHistoryGateway`, tags the head `v1.0`, and checks out an earlier version to read the original title
   back. (History browse/tag is kit; the edits are handle verbs.)
10. **Presence** — the "also here" co-editing signal over a WebSocket. This scene stands up its own Jetty-hosted server
    via the new **`LocalServer.inMemory().…withPresence()`** — the one capability the default JDK host lacks. Ada
    (owner) grants Bob READ (presence is READ-gated by the real `RepositoryPresenceAuthorizer`), both open a
    `WebSocketPresenceTransport` channel and `announce` on the same `Library` element, and each awaits a snapshot
    listing both peers.
11. **EMF breadth** — the rich-metamodel features the core loop only brushed, each now a one-line type-safe edit
    that round-trips through Vellum's neutral op model, re-read on a peer checkout: an `Employee` added through the
    typed `library.getEmployees()` view writes into the one **`Library.people` FeatureMap** (which demultiplexes back
    into the typed writer/employee views — asserted both directions); a `VideoCassette` added to stock casts the
    seeded `Writer` through **`VideoCassette.getCast()`**, a multi cross-ref with **no `eOpposite`**; and the
    **unsettable `BookCategory`** enum's tri-state is shown EMF-side (`setCategory` → `isSetCategory()` → `unsetCategory`
    → set again). Vellum records feature *values*, not the set/unset flag, so the tri-state is a local EMF truth (the
    note's "truthful edge") while the peer reads the final committed value.
12. **Permissions** — the per-project ACL against the *secured* HTTP port (the in-process seam the other in-JVM scenes
    use is unsecured). Ada owns the project as **ADMIN** on share; she grants Bob **READER** (he reads, but a type-safe
    `push` is refused with `AccessDeniedException`), raises him to **WRITER** (the same edit commits, and Ada reads it at
    head), then **revokes** him (a fresh checkout is denied). The **last-admin invariant** refuses Ada's own last-ADMIN
    revocation, so a project can never be orphaned. Grants go through `RepositoryHttpClient.grantRole/revokeRole/listGrants`
    — access control is a kit/transport concern, not a handle verb.
13. **Branch & merge** — the canonical VCS story the core loop never tells (it only ever uses `Branch.DEFAULT`). A
    `second-edition` branch forks from the seed; trunk retitles the seeded book while the branch adds a new authored
    `Book`; the branch is then **merged across into trunk** — the same operation algebra as an update aimed sideways
    (re-record the branch's changes since the fork over trunk head, survivors chosen by `PreferLocalPolicy`, committed as
    one merge commit). Trunk ends with both books; the feature branch is untouched — all asserted type-safe. Branching
    isn't a handle verb, so provisioning goes through the handle and the branch ops drop to the in-process
    `RepositoryService` (`createBranch` / `getChanges` / `Merger` / `commit`).
14. **Interactive conflict inbox** — the per-element upgrade of scene 5. Where scene 5 resolved one collision with a
    *blanket* `PreferLocalPolicy`, here Ada and Bob both retitle the same `Book` **and** both rename the same `Library`;
    a plain `update` reports `CONFLICT`, then resolution **walks the inbox** through an `InteractiveMergePolicy` — the
    SDK presents one `Decision` per conflicting element and the prompt inspects `decision.localOperations().get(0)
    .modelElementId()` to choose. Bob keeps *his* book title (`ACCEPT_LOCAL`) but yields the library name to *Ada*
    (`ACCEPT_INCOMING`); the mixed head is pushed and read back on a peer — a split a single policy can't express.
15. **Custom conflict policy** — the declarative policy seams the tour otherwise leaves at their defaults. A per-feature
    **detection** policy changes *what counts as a conflict*: two clients each add a `Book` titled "Dune" to
    `Library.stock`; the built-in default lets them coexist, but a `FeatureConflictPolicy` with a keyed-uniqueness rule
    on `stock.title` makes the duplicate a **hard conflict** (same ops, same merge policy, only the per-feature policy
    differs). The policy can be **derived from the metamodel** (`mapper.conflictPolicy(EXTLibraryPackage.eINSTANCE)`
    reads the ecore's `ordered` flags; `RubricConflictPolicy.of(rubric)` is the JSON equivalent), and the kit's
    `ConflictPolicyStore` holds a per-project **resolution** override (`KEEP_MINE` → accept-local, applied by
    `PolicyMerge`).
16. **Validation before commit** — a conformance gate (ADR 0013). A neutral `ModelValidator` rule — every `Book` must
    have a non-blank title — is installed via `SynchronizationController.withPreCommitValidator`; blanking the seeded
    book's title makes `commit` return `CommitResult.isInvalid()` with a `Violation` and **nothing reaches the server**,
    then the fixed title commits cleanly and a peer reads only the validated head. (`RubricValidator.of(rubric)` is the
    schema-driven validator over the same seam.)
17. **File conflict** — the blob-conflict complement to scene 8. Two clients `replace` the same attached cover with
    different bytes and both `uploadPending`; Bob's `update` collides on the file's `blobHash`. `FileConflicts.detect`
    recognises the two-sided blob collision and `FileConflictRenderer` renders the inbox row as a **choose-side file
    row** (name + both content hashes); Bob keeps his side (`ACCEPT_LOCAL`), and `open` returns his exact bytes.
18. **Version diff & diagnostics** — the read-side complement to scene 9. `HttpHistoryGateway.changesBetween(v0, head)`
    returns the operations spanning two versions; a `ChangePackageInspector` renders per-element semantic labels and
    leaf/composite counts; and a `DiagnosticsRecorder` wraps a `push` in a timed, W3C-trace-scoped span whose
    `TraceEntry` carries the op, status, and 32-hex trace id — the readouts behind a bug report.
19. **Admission control** — the realtime guard scene 6 lacks. Bob keeps an uncommitted local edit (dirty), and his
    `AutoUpdater` is gated by **`DeferWhileDirtyGuard`**: when Ada commits over HTTP, the live SSE update is **deferred**
    (`AutoUpdateEvent.isDeferred()`, nothing clobbered) instead of applied. When Bob discards his edit and the workspace
    goes clean, `retryDeferred()` applies the held change (the recorder is `suspend`ed around the applied span so it
    doesn't echo).
20. **Pessimistic sync** — the locked write path (`sync(message)`), the counterpart to the core loop's optimistic
    `push`/`update`. `sync` takes a **server lock** on the project, does an update-then-commit *inside* the lock, and
    releases it (spec §7.3: `acquireLock` → `update` → `commit` → `releaseLock`), so read-latest-then-write is one
    server-serialized step no other writer can interleave. Two beats: Bob, **at head**, `sync`s and commits atomically
    (`SYNCED`; a peer reads it) — the race optimistic `push` can only *retry* toward; then Ada, having diverged before
    Bob's commit, `sync`s **while stale** and is **refused** (`CONFLICT`, nothing committed — no silent lost update),
    recovering via `resolve` + `push` so both disjoint edits survive. Honest edge: `sync` is a locked
    update-then-commit, not an auto-merger — its update takes no policy, so any concurrent divergence surfaces as a
    conflict to resolve.
21. **Sync under a merge policy** — the SDK extension scene 20 motivated, now built through the seam. `sync(message,
    policy)` (added to `SynchronizationController` / `SyncGateway` / `EmfWorkspaceProject` / `WorkspaceProject`) threads
    a `HeadlessMergePolicy` through the locked update-then-commit, so the merge runs *inside* the lock: Bob moves the
    head, then Ada — stale with a disjoint edit — calls `ada.sync(msg, new PreferLocalPolicy())` and gets the new
    **`MERGED`** outcome (both edits committed atomically at one head, a peer reads both) where scene 20's default sync
    returned `CONFLICT`. That's an **atomic resolve-and-commit** optimistic `push` can only *retry* toward. The scene
    also asserts the guard: `sync` rejects an `InteractiveMergePolicy` (`IllegalArgumentException`) — no user prompts
    under a fleet-wide lock. Seam-level coverage lives in `LockedSyncPolicyTest` (stale→`MERGED`, at-head→`SYNCED`,
    interactive→rejected).
22. **Repository admin** — over the secured HTTP port, the kit's `HttpRepositoryGateway` lists a server's projects
    (`RemoteProject` id + head), reads a project's `RemoteProjectDetails` (head author/message, branch list, ACL
    grants), and deletes one — guarded twice: the confirmation must equal the project id, and the caller must hold
    ADMINISTER.
23. **Local-server adopt / reaper / orphan recovery** — the crash reconciliation the desktop app runs at startup,
    reproduced with the kit types (the production `LocalServerReaper` is an RCP bundle off this classpath). A real child
    process is recorded as an embedded server; `OrphanPolicy.decide` returns **REAP** for a live ephemeral orphan (it's
    killed, the run-record cleared), **STALE** for the now-dead pid (record cleared, nothing to kill), and **ADOPT** for
    a live *persistent* server — taken over in place via `LocalServerController.adopt` (no relaunch) and then released.
24. **Directory hierarchy** — the reserved directory-like structure over the neutral graph. Through the *neutral*
    `WorkspaceProject.dir()` → `DirectoryFacade` (the EMF handle has no `dir()`), a `Fiction/Classics/Foundation` tree is
    built — folders plus a `Model` node cross-referencing the seeded `Library` as its domain root — committed in one
    `push` (directory ops are ordinary versioned operations), and read back by path.
25. **Export / import bundles** — two offline exchange mechanisms. A **workspace bundle** (`WorkspaceSdk.export` →
    `importBundle`) seals servers + each project's snapshot and pending log into one SHA-256-sealed file that
    re-materializes with no server contact; a mismatched expected digest is rejected with `BundleIntegrityException`. A
    **history bundle** (`RepositoryService.exportHistory` / `importHistory`, the unsecured `LocalServer.service()` seam)
    moves one project's full version graph to a new id on the node; re-importing over an existing id is refused.
26. **Metamodel catalog** — `HttpRepositoryGateway.publishMetamodel` publishes the raw `extlibrary.ecore` to the
    server-wide, content-addressed catalog keyed by nsURI (returning the bytes' SHA-256 hash as the catalog id,
    idempotent); a second user `fetchCatalogMetamodel`s the exact bytes back. The per-project variant
    (`uploadMetamodel` ADMINISTER / `downloadMetamodel` READ) round-trips too.
27. **Multi-server & session persistence** — one `WorkspaceSdk` spans **two** servers via a dispatching
    `ConnectionProvider` keyed by `server.id()`; a project is shared on each, and reopening the workspace restores both
    server registrations and both project handles *offline*. Session persistence is the truthful edge: the SDK's
    `login(…, remember)` boolean is a **documented no-op** (the token is memory-only, never written — §13.2), so the
    real "remember me" is a `CredentialStore` that seals the *secret* at rest — shown with the AES-GCM
    `EncryptedFileCredentialStore`, whose reopened store restores Ada's passphrase and re-authenticates a fresh client
    without a prompt (the same seam the Eclipse workbench wires to "remember password").
28. **Presence richness** — the same Jetty WebSocket channel as scene 10, exercising the richness that rides inside its
    one opaque pointer. **Per-element:** Ada and Bob announce *different* elements, and a `PresenceRegistry` answers
    `peersAt(element)` per node. **Character cursors:** a caret offset is encoded into the pointer by
    `PresenceLocation.caret(el, 42).toPointer()` and read back through `cursorsAt(element)` → `PresenceCursor` — no new
    wire, just a richer pointer that survives the round trip (Bob reads Ada's caret at offset 42). **`SpeculativeShadow`:**
    the overlay of a peer's uncommitted ops — today a standalone in-memory lifecycle (`apply` → `SPECULATING`,
    `reconcileOnCommit` → `RECONCILED`, the overlay replaced by the authoritative op), driven by hand because it binds
    to a future bidirectional frontier the commit-only socket does not yet provide.
29. **Preview update (dry-run)** — `previewUpdate(policy)` answers "what would this incoming update change, and would
    it conflict?" *before* touching the workspace. It merges on a **copy** and returns a `MergePreview` (the
    `MergeResult.Status` it would reach, the `Decision`s it would face, the rebased pending it would produce), mutating
    nothing — a neutral-handle verb (`WorkspaceProject.previewUpdate`; the EMF handle has none, so this drives the
    in-process `WorkspaceSdk`). Two beats: a disjoint incoming edit previews `MERGED` then applies to match, and a
    same-element collision previews `ABORTED` (with a decision) then really conflicts — each asserted to leave the
    workspace untouched until the real `update`.

Every scene asserts inline (via `require(...)`), so `ExtendedLibraryGoldenPathsTourTest` guards the tour.

## The `LocalServer.withPresence()` addition

Scene 10 motivated a small SDK improvement: `LocalServer` gained a `withPresence()` builder option that hosts the node
on embedded Jetty with a WebSocket presence hub (READ-gated by the same sessions/ACL the REST port enforces), instead of
the default zero-dependency JDK host. It compiles in `repository-cli` without Jetty on that module's classpath (Jetty is
`provided` on `repository-server`); a caller that opts in — like this sample — supplies the Jetty runtime jars.

## The breadth this unlocks

Type-safe accessors make the rich EMF features one-line, obviously-correct edits — several were only *described* in the
first sample's prose: the `BookCategory` **unsettable** enum (`setCategory` / `isSetCategory` / `unsetCategory`), the
`Book.author` ↔ `Writer.books` **`eOpposite`**, containment (`Library.getStock()`), the `Library.people` **FeatureMap**
(`getPeople()` vs derived `getWriters()` / `getEmployees()`), and `VideoCassette.getCast()` (multi cross-ref, no
opposite). The core loop exercises the opposite and containment across scenes 1–5; **scene 11 exercises the rest** — the
FeatureMap, the no-opposite multi cross-ref, and the unsettable-enum tri-state — each re-read on a peer to prove it
survives the neutral op round-trip.
