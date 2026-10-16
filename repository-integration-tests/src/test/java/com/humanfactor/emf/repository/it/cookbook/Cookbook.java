package com.humanfactor.emf.repository.it.cookbook;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.cli.LocalServer;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.client.workspace.SyncNotConvergedException;
import com.humanfactor.emf.repository.client.workspace.SyncRetry;
import com.humanfactor.emf.repository.client.workspace.WorkspaceProject;
import com.humanfactor.emf.repository.client.workspace.WorkspaceSdk;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspace;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspaceProject;
import com.humanfactor.emf.repository.clientkit.files.Attachment;
import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.humanfactor.emf.repository.clientkit.files.HttpBlobTransport;
import com.humanfactor.emf.repository.clientkit.files.ProjectSpaceFileNodeStore;
import com.humanfactor.emf.repository.clientkit.history.HistoryEntry;
import com.humanfactor.emf.repository.clientkit.history.HttpHistoryGateway;
import com.humanfactor.emf.repository.clientkit.realtime.RemoteChangeWatch;
import com.humanfactor.emf.repository.clientkit.realtime.SseCommitNotifier;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * The Vellum cookbook — one compiled, tested recipe per common programmatic scenario (golden-paths design note
 * §Option 5). Each recipe is a self-contained, copy-pasteable method bracketed by {@code // #region <id>} markers;
 * the doc <a href="../../../../../../../../../docs/design/vellum-sdk-cookbook.md">vellum-sdk-cookbook.md</a> quotes
 * those exact regions, and {@link CookbookTest} both runs every recipe and asserts the doc has not drifted from this
 * source — so prose and code cannot diverge. The recipes ride the golden-path types where they exist
 * ({@link LocalServer}, {@link WorkspaceProject}, {@link EmfWorkspaceProject}) and the kit gateways for the flows a
 * handle does not yet fold in (live events, blobs, history).
 *
 * <p>The shared fixtures below ({@code seed}, {@code emfSeed}, the element ids) sit outside the regions — a recipe
 * quotes only its own body, and these are the "assume a seeded project" scaffolding around it.
 */
final class Cookbook {

    private Cookbook() {
    }

    /** The single element every neutral recipe edits — a schemaless {@code Doc} with a {@code title}. */
    static final ModelElementId DOC = ModelElementId.fromString("doc-1");

    /** The single element the EMF recipe edits — a {@code Book} with id {@code b0}. */
    static final ModelElementId BOOK = ModelElementId.fromString("b0");

    // ---- 1. Single-user edit -------------------------------------------------------------------------------------

    static VersionId singleUserEdit(Path root) {
        // #region single-user-edit
        try (LocalServer server = LocalServer.inMemory().start();
             WorkspaceSdk sdk = server.openWorkspace(root)) {
            WorkspaceProject notes = sdk.shareProject(LocalServer.SERVER_ID, "notes", "notes", seed("draft"));
            notes.edit(rec -> rec.setAttribute(DOC, "title", "hello, vellum"));
            return notes.push("first note");            // the committed version id
        }
        // #endregion single-user-edit
    }

    // ---- 2. Two-user collaboration -------------------------------------------------------------------------------

    static String twoUserCollaboration(Path rootA, Path rootB) {
        // #region two-user-collaboration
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
        // #endregion two-user-collaboration
    }

    // ---- 2b. Saving a contended project --------------------------------------------------------------------------

    /**
     * What a save looks like when other people are editing the same project.
     *
     * <p>The recipe is short because the SDK now owns the loop. It is worth a recipe anyway, because the thing it
     * replaces is the loop every adopter used to write, and the two plausible hand-rolled versions are both
     * wrong in ways that only show up under load — a retry with no wait left 98 of 100 contending clients landing
     * nothing, and a budget counted in attempts rather than time silently lost commits on a slow datastore.
     */
    static VersionId saveAContendedProject(Path root) {
        // #region contended-save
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
        // #endregion contended-save
    }

    // ---- 2b. Diagnose a refused commit ---------------------------------------------------------------------------

    /**
     * Classifies a refused commit and takes the step that reason actually needs. Returns what to tell the user.
     *
     * <p>Driven by {@code CookbookTest} against both of the reasons <em>contention</em> produces, because which
     * one a caller sees is a property of timing rather than of the code: a well-behaved holder releases its lock
     * the moment its sync finishes, so the usual refusal is a moved head. A {@code LOCKED} one means the other
     * client is still inside its critical section — or that its lease expired and someone else took the project.
     * {@code METAMODEL_SKEW} is not contention at all and cannot be provoked by timing: it needs a client
     * declaring the wrong metamodel, which {@code MetamodelSkewAtTheCommitSeamTest} does directly.
     */
    static String diagnoseARefusedCommit(WorkspaceProject mine) {
        // #region diagnose-a-refused-commit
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
        // #endregion diagnose-a-refused-commit
    }

    // ---- 3. Resolve a conflict -----------------------------------------------------------------------------------

    static String resolveAConflict(Path rootA, Path rootB) {
        // #region resolve-a-conflict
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
        // #endregion resolve-a-conflict
    }

    // ---- 4. Onboard an EMF model ---------------------------------------------------------------------------------

    static String onboardEmfModel(EPackage metamodel) {
        // #region onboard-emf-model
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
        // #endregion onboard-emf-model
    }

    // ---- 5. Live co-editing (auto-update over SSE) ---------------------------------------------------------------

    static String liveCoEditing(String proj) throws InterruptedException {
        // #region live-co-editing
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
        // #endregion live-co-editing
    }

    // ---- 6. Attach a file ----------------------------------------------------------------------------------------

    static byte[] attachAFile(String proj) {
        // #region attach-a-file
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
        // #endregion attach-a-file
    }

    // ---- 7. Browse & revert history ------------------------------------------------------------------------------

    static String browseAndRevertHistory(String proj) {
        // #region browse-and-revert-history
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
        // #endregion browse-and-revert-history
    }

    // ---- shared fixtures (outside the quoted regions) ------------------------------------------------------------

    /** A one-element neutral seed: a schemaless {@code Doc} carrying {@code title}. */
    static InMemoryProject seed(String title) {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement doc = new InMemoryModelElement(DOC, "Doc");
        doc.setAttribute("title", title);
        p.addElement(doc);
        return p;
    }

    /** A one-element EMF seed: a {@code Book} with id {@code b0} and a {@code title}. */
    static Project emfSeed() {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement book = new InMemoryModelElement(BOOK, "Book");
        book.setAttribute("title", "Untitled");
        p.addElement(book);
        return p;
    }
}
