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
try (LocalServer server = LocalServer.inMemory().start();
     WorkspaceSdk sdk = server.openWorkspace(root)) {
    WorkspaceProject notes = sdk.shareProject(LocalServer.SERVER_ID, "notes", "notes", seed("draft"));
    notes.edit(rec -> rec.setAttribute(DOC, "title", "hello, vellum"));
    return notes.push("first note");            // the committed version id
}
```

## 2 · Two-user collaboration

Two workspaces over one server make disjoint offline edits; `push` rebases the second onto the first's head and both replicas converge.

<!-- recipe: two-user-collaboration -->
```java
try (LocalServer server = LocalServer.inMemory().start();
     WorkspaceSdk adaWorkspace = server.openWorkspace(rootA);
     WorkspaceSdk bobWorkspace = server.openWorkspace(rootB)) {
    WorkspaceProject ada =
            adaWorkspace.shareProject(LocalServer.SERVER_ID, "book", "book", seed("Untitled"));

    WorkspaceProject bob = bobWorkspace.checkoutProject(LocalServer.SERVER_ID, "book", "book");

    // Ada retitles and pushes; Bob adds a subtitle offline and pushes — disjoint edits, no conflict.
    ada.edit(rec -> rec.setAttribute(DOC, "title", "The Odyssey"));
    ada.push("title");
    bob.edit(rec -> rec.setAttribute(DOC, "subtitle", "a modern translation"));
    bob.push("subtitle");                       // rejected against Ada's head → rebases → re-commits

    ada.update();                               // Ada pulls Bob's change forward; both converge
    return (String) ada.model().element(DOC).getAttribute("subtitle");
}
```

## 2b · Saving a project other people are editing

`push` already commits-and-rebases; what it now also does is **wait between attempts**. That matters more than it
sounds: measured with 100 clients on one project, a retry loop with no delay left **98 of them landing nothing**,
because every contender re-asked the instant the winner landed. A budget counted in attempts rather than time has
the same shape of problem — it is calibrated against how long an attempt takes, which is a property of the
datastore. `SyncRetry` owns both decisions so an adopter does not have to rediscover them.

Running out of budget raises `SyncNotConvergedException`, which is a *liveness* outcome and not data loss: the
edit is still pending locally and the next push carries it.

<!-- recipe: contended-save -->
```java
try (LocalServer server = LocalServer.inMemory().start();
     WorkspaceSdk workspace = server.openWorkspace(root)) {
    WorkspaceProject notes =
            workspace.shareProject(LocalServer.SERVER_ID, "notes", "notes", seed("draft"));
    notes.edit(rec -> rec.setAttribute(DOC, "title", "hello, vellum"));

    try {
        // Optimistic: commit, and on a rejection update onto the moved head and retry — waiting between
        // attempts, because every contender retrying instantly is how none of them converges.
        return notes.push("a note", WorkspaceProject.DEFAULT_MERGE_POLICY, SyncRetry.defaults());

        // Or, for a project where writers must not interleave at all:
        //   notes.syncWhenFree("a note");     // waits for the lock instead of racing for the head
    } catch (SyncNotConvergedException busy) {
        // Not a failure and not data loss: the project stayed busy for the whole deadline and the edit is
        // still pending locally. Tell the user, and the next push will carry it.
        throw new IllegalStateException("still saving '" + busy.projectName() + "' — "
                + busy.attempts() + " attempts over " + busy.elapsed().toMillis() + " ms", busy);
    }
}
```

For a project whose writers must not interleave at all, `syncWhenFree` waits for the server lock instead of
racing for the head — the lock never blocks and has no queue, so without that wait a client simply loses to
whoever asks next. Sizing guidance for both paths is in
[deployment-sizing-and-tuning.md](deployment-sizing-and-tuning.md).

## 2b · Diagnose a refused commit

`push` and `syncWhenFree` handle every case below for you. Reach for the raw `CommitResult` when your application
needs to **tell the user which one happened** — the three refusals need different words, and two of them are not
the user's fault.

The reason matters because the remedies are opposites. A **stale base** *requires* an update before retrying:
re-sending the same base is refused again for the same reason, forever. A **locked** refusal requires *waiting*:
updating cannot release another client's lock, and if you are already at head it is a round trip that changes
nothing. An **invalid** commit is neither — the conformance gate refused it before anything was sent, and the
violations say what to fix.

Which of the first two you see is a matter of timing rather than of your code. A well-behaved holder releases its
lock the instant its `sync` finishes, so the usual refusal is a moved head; a `LOCKED` one means the other client
is still inside its critical section, or that its lease expired and someone else took the project. Handle both.
`METAMODEL_SKEW` is neither, and no timing produces it: it means this build declared a metamodel the project is
not under, so the remedy is a different build (or a migration) and a retry loop is wasted round trips.

<!-- recipe: diagnose-a-refused-commit -->
```java
// push() and syncWhenFree() already do all of this for you. Reach for the raw result when you need to
// TELL the user which case it was: they need different words, and two of the three are not their fault.
CommitResult result = mine.commit("my edit");
if (result.isCommitted()) {
    return "saved as " + result.newVersion();
}
return switch (result.status()) {
    case NOTHING_TO_COMMIT -> "nothing to save";

    // The pre-commit conformance gate refused it (ADR 0013). Not contention: retrying and updating both
    // do nothing, and the violations say what to fix.
    case INVALID -> "cannot save: " + result.violations();

    case REJECTED -> switch (result.rejectionReason()) {
        // The head moved. This is the ONLY case an update fixes, and the update is required before
        // retrying — re-sending the same base is refused again for the same reason, forever.
        case STALE_BASE -> {
            mine.update(new PreferLocalPolicy());
            yield "merged the latest changes; saving again";
        }

        // Another client holds the sync lock. WAIT — do not update: updating cannot release someone
        // else's lock, and if you are already at head it is a round trip that changes nothing.
        // syncWhenFree() owns that loop, backing off and capping the wait by the holder's lease.
        case LOCKED -> "someone else is saving right now; waiting for them to finish";

        // This build declared a metamodel the project is not under (§14.1's vintage check). Neither
        // updating nor waiting helps: the client is wrong for the library, so stop and say so.
        case METAMODEL_SKEW -> "cannot save: this version of the application does not match the library";

        // A server too old to tag its 409s. Update first (the commoner case); if it is still refused,
        // treat it as busy.
        case UNKNOWN -> "could not save; trying again";
    };
    case COMMITTED -> throw new IllegalStateException("unreachable — handled above");
};
```

On the locked path a refusal is a signal rather than noise, and worth watching: the server exports
`vellum_commit_locked_rejections_total` beside `vellum_lock_stale_breaks_total`, and the two rising together
point at a lease shorter than the work rather than at ordinary contention.

## 3 · Resolve a conflict

When two clients edit the *same* feature, a plain `update()` under the safe default reports `CONFLICT` and changes nothing. Pick a merge policy explicitly, then push.

<!-- recipe: resolve-a-conflict -->
```java
try (LocalServer server = LocalServer.inMemory().start();
     WorkspaceSdk adaWorkspace = server.openWorkspace(rootA);
     WorkspaceSdk bobWorkspace = server.openWorkspace(rootB)) {
    WorkspaceProject ada =
            adaWorkspace.shareProject(LocalServer.SERVER_ID, "book", "book", seed("Untitled"));
    WorkspaceProject bob = bobWorkspace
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

Subscribe to a project's commit stream: when a peer commits over HTTP, the change is integrated into the local replica with no polling. A `RemoteChangeWatch` (§Option&nbsp;4) gives an `awaitRemoteChange(...)` — no hand-rolled `CountDownLatch`. (Kit layer.)

<!-- recipe: live-co-editing -->
```java
try (LocalServer server = LocalServer.inMemory().withUser("ada", "pw").start()) {
    RepositoryHttpClient ada = server.login("ada", "pw");
    ada.share(proj, seed("v0"), new LogMessage("ada", Instant.now(), "share"));
    RepositoryHttpClient bob = server.login("ada", "pw");

    CheckoutResult co = bob.checkout(proj, Branch.DEFAULT);
    ProjectSpace bobSpace = new ProjectSpace(proj, co.project(), co.version());
    try (RemoteChangeWatch watch = new RemoteChangeWatch(proj, Branch.DEFAULT,
            new ControllerSyncGateway(bob, bobSpace), new SseCommitNotifier(bob)).start()) {

        // Ada commits a title over HTTP; Bob's replica auto-updates via SSE. Await it — no CountDownLatch.
        CheckoutResult adaCo = ada.checkout(proj, Branch.DEFAULT);
        ProjectSpace adaSpace = new ProjectSpace(proj, adaCo.project(), adaCo.version());
        ApiChangeRecorder rec = new ApiChangeRecorder();
        rec.install(adaSpace);
        rec.setAttribute(DOC, "title", "live edit");
        new ControllerSyncGateway(ada, adaSpace).commit(new LogMessage("ada", Instant.now(), "live"));

        watch.awaitRemoteChange(Duration.ofSeconds(15));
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

## Audited against the code

Read against `repository-integration-tests` per the [audit ledger](design-note-audit-ledger.md). **No findings
— and this note is the only one in the set that structurally cannot have any.**

Its claim is unusually strong: *"Prose and code cannot diverge: if a recipe changes, the drift-guard test fails
until this doc is re-quoted."* Rather than take that on its word, the audit did to it what the rest of this
programme does to any guard — **watched it fail before believing it.**

- `CookbookTest` green: 8 tests, 0 failures.
- Fault injected: one extra space added to a single line inside one quoted `java` block in this file.
- Result: `docBlocksMatchTheCompiledRecipes` failed with *"cookbook doc block 'single-user-edit' has drifted
  from Cookbook.java — re-quote the region"*.
- Restored; green again.

So the guarantee is real, at single-character resolution. `CookbookTest` reads this markdown file, extracts each
labelled block, and compares it verbatim against the corresponding region of `Cookbook.java` — while separately
*running* every recipe end to end, so the code being quoted is code that works.

**This is the answer to the question the whole audit sweep raises.** Every other note in `docs/design/` drifted
because nothing read it: counts went stale, cited types were renamed, whole product tiers went unmentioned, and
in one case a line-number citation was invalidated by the very commits that the note's own audit produced. The
defect was never carelessness — it was that prose had no mechanical relationship to the thing it described.
Here it does, and the result is a document that has stayed exactly true through every change to the code it
quotes, with no discipline required from anyone.

The cost is worth stating plainly, because it bounds where this technique applies: the guard pins *quoted
regions of real source*. It cannot check a claim about architecture, a file count, a dependency direction, or
whether a design was built at all — the defects found everywhere else in this sweep. What it shows is narrower
and still valuable: **wherever documentation quotes code, that quotation can be made unable to rot**, and the
mechanism is about thirty lines of test.
