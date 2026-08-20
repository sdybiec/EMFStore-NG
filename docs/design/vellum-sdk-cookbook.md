# The Vellum cookbook — golden-path recipes

**Status:** built. One compiled, tested recipe per common programmatic scenario, realizing
[`vellum-sdk-golden-paths.md`](vellum-sdk-golden-paths.md) §Option&nbsp;5. Each recipe below is quoted **verbatim from
compiled source** — [`Cookbook.java`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/cookbook/Cookbook.java)
in `repository-integration-tests` — and [`CookbookTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/cookbook/CookbookTest.java)
both runs every recipe end to end and asserts these code blocks have not drifted from that source. Prose and code
cannot diverge: if a recipe changes, the drift-guard test fails until this doc is re-quoted.

Every recipe is self-contained — it stands up its own [`LocalServer`](../../repository-cli/src/main/java/com/humanfactor/emf/repository/cli/LocalServer.java)
(§Option&nbsp;3), so you can paste it into a `main` or a test and run it with only a JDK. Recipes 1–4 ride the
golden-path handles ([`WorkspaceProject`](../../repository-client/src/main/java/com/humanfactor/emf/repository/client/workspace/WorkspaceProject.java),
[`EmfWorkspaceProject`](../../repository-clientkit-emf/src/main/java/com/humanfactor/emf/repository/clientkit/emf/workspace/EmfWorkspaceProject.java));
recipes 5–7 use the kit gateways for the flows a handle does not yet fold in.

The recipes assume two tiny seed helpers (a neutral `Doc` with a `title`, and a `Book` for the EMF recipe); they sit
just outside each quoted region in the source.

| # | Recipe | Rides |
|---|---|---|
| 1 | Single-user edit | `LocalServer` + `WorkspaceProject` |
| 2 | Two-user collaboration | `WorkspaceProject.push` (commit-with-rebase) |
| 3 | Resolve a conflict | `WorkspaceProject.update` / `resolve` |
| 4 | Onboard an EMF model | `EmfWorkspace` + `EmfWorkspaceProject` |
| 5 | Live co-editing | `AutoUpdater` + `SseCommitNotifier` (kit) |
| 6 | Attach a file | `BlobService` (kit) |
| 7 | Browse & revert history | `HttpHistoryGateway` (kit) |

## 1 · Single-user edit

Open a workspace against a `LocalServer`, share a project, edit through the handle, and `push` — the whole loop in a handful of lines, no server ceremony.

<!-- recipe: single-user-edit -->
```java
try (LocalServer server = LocalServer.inMemory().start()) {
    WorkspaceSdk sdk = server.openWorkspace(root);
    WorkspaceProject notes = sdk.shareProject(LocalServer.SERVER_ID, "notes", "notes", seed("draft"));
    notes.edit(rec -> rec.setAttribute(DOC, "title", "hello, vellum"));
    return notes.push("first note");            // the committed version id
}
```

## 2 · Two-user collaboration

Two workspaces over one server make disjoint offline edits; `push` rebases the second onto the first's head and both replicas converge.

<!-- recipe: two-user-collaboration -->
```java
try (LocalServer server = LocalServer.inMemory().start()) {
    WorkspaceProject ada = server.openWorkspace(rootA)
            .shareProject(LocalServer.SERVER_ID, "book", "book", seed("Untitled"));

    WorkspaceProject bob = server.openWorkspace(rootB)
            .checkoutProject(LocalServer.SERVER_ID, "book", "book");

    // Ada retitles and pushes; Bob adds a subtitle offline and pushes — disjoint edits, no conflict.
    ada.edit(rec -> rec.setAttribute(DOC, "title", "The Odyssey"));
    ada.push("title");
    bob.edit(rec -> rec.setAttribute(DOC, "subtitle", "a modern translation"));
    bob.push("subtitle");                       // rejected against Ada's head → rebases → re-commits

    ada.update();                               // Ada pulls Bob's change forward; both converge
    return (String) ada.model().element(DOC).getAttribute("subtitle");
}
```

## 3 · Resolve a conflict

When two clients edit the *same* feature, a plain `update()` under the safe default reports `CONFLICT` and changes nothing. Pick a merge policy explicitly, then push.

<!-- recipe: resolve-a-conflict -->
```java
try (LocalServer server = LocalServer.inMemory().start()) {
    WorkspaceProject ada = server.openWorkspace(rootA)
            .shareProject(LocalServer.SERVER_ID, "book", "book", seed("Untitled"));
    WorkspaceProject bob = server.openWorkspace(rootB)
            .checkoutProject(LocalServer.SERVER_ID, "book", "book");

    // Both edit the SAME feature offline — a real collision.
    ada.edit(rec -> rec.setAttribute(DOC, "title", "Ada's title"));
    bob.edit(rec -> rec.setAttribute(DOC, "title", "Bob's title"));
    ada.push("ada");

    // Detect: a plain update under the safe default reports CONFLICT and touches nothing.
    UpdateResult attempt = bob.update();
    if (attempt.status() == UpdateResult.Status.CONFLICT) {
        bob.resolve(new PreferLocalPolicy());   // choose a policy: keep Bob's edit, rebased onto head
        bob.push("bob (resolved)");
    }
    return (String) bob.model().element(DOC).getAttribute("title");
}
```

## 4 · Onboard an EMF model

Drive the loop through the EMF binding: `EmfWorkspace.of(conn)` hands back a handle whose `edit(...)` is ordinary EMF, with the notification-recorder lifecycle managed for you.

<!-- recipe: onboard-emf-model -->
```java
try (LocalServer server = LocalServer.inMemory().start()) {
    ServerConnection conn = InProcessServerConnection.of(server.service());

    // Share a seed and edit it as ordinary EMF — the recorder lifecycle is handled for you.
    EmfWorkspaceProject lib = EmfWorkspace.of(conn).share("library", emfSeed(), metamodel, "seed");
    lib.edit(res -> {
        EObject book = res.getEObject("b0");
        book.eSet(book.eClass().getEStructuralFeature("title"), "Dune");
    });
    lib.push("retitle");

    // A peer checks out the head and reads the value back.
    EmfWorkspaceProject peer = EmfWorkspace.of(conn).checkout("library", metamodel);
    EObject book = peer.eObject("b0");
    return (String) book.eGet(book.eClass().getEStructuralFeature("title"));
}
```

## 5 · Live co-editing (auto-update over SSE)

Subscribe to a project's commit stream: when a peer commits over HTTP, an `AutoUpdater` integrates the change into the local replica with no polling. (Kit layer — a handle does not fold this in yet.)

<!-- recipe: live-co-editing -->
```java
try (LocalServer server = LocalServer.inMemory().withUser("ada", "pw").start()) {
    RepositoryHttpClient ada = server.login("ada", "pw");
    ada.share(proj, seed("v0"), new LogMessage("ada", Instant.now(), "share"));
    RepositoryHttpClient bob = server.login("ada", "pw");

    CheckoutResult co = bob.checkout(proj, Branch.DEFAULT);
    ProjectSpace bobSpace = new ProjectSpace(proj, co.project(), co.version());
    CountDownLatch applied = new CountDownLatch(1);
    try (AutoUpdater updater = new AutoUpdater(proj, Branch.DEFAULT,
            new ControllerSyncGateway(bob, bobSpace), new SseCommitNotifier(bob))) {
        updater.addListener(event -> applied.countDown());
        updater.start();

        // Ada commits a title over HTTP; Bob's replica auto-updates via SSE — no polling.
        CheckoutResult adaCo = ada.checkout(proj, Branch.DEFAULT);
        ProjectSpace adaSpace = new ProjectSpace(proj, adaCo.project(), adaCo.version());
        ApiChangeRecorder rec = new ApiChangeRecorder();
        rec.install(adaSpace);
        rec.setAttribute(DOC, "title", "live edit");
        new ControllerSyncGateway(ada, adaSpace).commit(new LogMessage("ada", Instant.now(), "live"));

        applied.await(15, TimeUnit.SECONDS);
        return (String) bobSpace.project().element(DOC).getAttribute("title");
    }
}
```

## 6 · Attach a file

Attach a content-addressed blob, upload it, and commit a File node; a peer checks out the reference and `open`s it to download the exact bytes. (Kit layer.)

<!-- recipe: attach-a-file -->
```java
try (LocalServer server = LocalServer.inMemory().withUser("ada", "pw").start()) {
    RepositoryHttpClient ada = server.login("ada", "pw");
    ada.share(proj, seed("v0"), new LogMessage("ada", Instant.now(), "share"));

    // Ada attaches a blob (content-hashed, cached locally, uploaded on commit) and commits a File node.
    CheckoutResult coA = ada.checkout(proj, Branch.DEFAULT);
    ProjectSpace adaSpace = new ProjectSpace(proj, coA.project(), coA.version());
    BlobService adaFiles = new BlobService(new ProjectSpaceFileNodeStore(adaSpace), new HttpBlobTransport(ada));
    byte[] cover = "…pretend cover-image bytes…".getBytes(StandardCharsets.UTF_8);
    adaFiles.attach("/", "cover.png", cover, "image/png");
    adaFiles.uploadPending();                   // push the cached blob to the server
    new ControllerSyncGateway(ada, adaSpace).commit(new LogMessage("ada", Instant.now(), "attach"));

    // Bob checks out the reference (not the bytes) and opens it to download the exact content.
    RepositoryHttpClient bob = server.login("ada", "pw");
    CheckoutResult coB = bob.checkout(proj, Branch.DEFAULT);
    ProjectSpace bobSpace = new ProjectSpace(proj, coB.project(), coB.version());
    BlobService bobFiles = new BlobService(new ProjectSpaceFileNodeStore(bobSpace), new HttpBlobTransport(bob));
    Attachment ref = bobFiles.list("/").get(0);
    return bobFiles.open(ref);
}
```

## 7 · Browse & revert history

List a project's version history through the HTTP gateway, tag the head, and check out an earlier version to read its state — read-only time travel. (Kit layer.)

<!-- recipe: browse-and-revert-history -->
```java
try (LocalServer server = LocalServer.inMemory().withUser("ada", "pw").start()) {
    RepositoryHttpClient ada = server.login("ada", "pw");
    ada.share(proj, seed("first edition"), new LogMessage("ada", Instant.now(), "share"));

    CheckoutResult co = ada.checkout(proj, Branch.DEFAULT);
    VersionId original = co.version();          // remember v0 to travel back to it
    ProjectSpace space = new ProjectSpace(proj, co.project(), co.version());
    ApiChangeRecorder rec = new ApiChangeRecorder();
    rec.install(space);
    ControllerSyncGateway gateway = new ControllerSyncGateway(ada, space);
    rec.setAttribute(DOC, "title", "second edition");
    gateway.commit(new LogMessage("ada", Instant.now(), "second edition"));

    // List the history and tag the head through the HTTP gateway.
    List<HistoryEntry> history = new HttpHistoryGateway(ada).history(proj, Branch.DEFAULT);
    ada.tag(proj, ada.headOf(proj, Branch.DEFAULT), "v1.0");

    // Travel back: check out the original version and read its title.
    CheckoutResult back = ada.checkoutVersion(proj, original);
    return (String) back.project().element(DOC).getAttribute("title");
}
```

---

*Generated discipline:* the `<!-- recipe: id -->` anchor before each block ties it to the `// #region id` marker in
`Cookbook.java`; `CookbookTest.docBlocksMatchTheCompiledRecipes` dedents each source region and asserts it equals the
quoted block, so this file is guaranteed to reflect code that compiles and passes.
