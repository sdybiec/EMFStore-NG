package com.humanfactor.emf.repository.sample.extlibrary.goldenpaths;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.cli.LocalServer;
import com.humanfactor.emf.repository.client.FineGrainedConflictDetection;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.clientkit.diag.ChangePackageInspector;
import com.humanfactor.emf.repository.clientkit.diag.DiagnosticsRecorder;
import com.humanfactor.emf.repository.clientkit.diag.TraceEntry;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.EmfProject;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspace;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspaceProject;
import com.humanfactor.emf.repository.clientkit.files.Attachment;
import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.humanfactor.emf.repository.clientkit.files.HttpBlobTransport;
import com.humanfactor.emf.repository.clientkit.files.ProjectSpaceFileNodeStore;
import com.humanfactor.emf.repository.clientkit.history.HistoryEntry;
import com.humanfactor.emf.repository.clientkit.history.HttpHistoryGateway;
import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.merge.ConflictPolicy;
import com.humanfactor.emf.repository.clientkit.merge.ConflictPolicyStore;
import com.humanfactor.emf.repository.clientkit.merge.FileConflict;
import com.humanfactor.emf.repository.clientkit.merge.FileConflictRenderer;
import com.humanfactor.emf.repository.clientkit.merge.FileConflicts;
import com.humanfactor.emf.repository.clientkit.merge.MergeSession;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdateEvent;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdater;
import com.humanfactor.emf.repository.clientkit.realtime.DeferWhileDirtyGuard;
import com.humanfactor.emf.repository.clientkit.realtime.EditActivity;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceChannel;
import com.humanfactor.emf.repository.clientkit.realtime.RemoteChangeWatch;
import com.humanfactor.emf.repository.clientkit.realtime.SseCommitNotifier;
import com.humanfactor.emf.repository.clientkit.realtime.WebSocketPresenceTransport;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceCursor;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceLocation;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceRegistry;
import com.humanfactor.emf.repository.clientkit.realtime.SpeculativeShadow;
import com.humanfactor.emf.repository.client.workspace.credential.CredentialStore;
import com.humanfactor.emf.repository.client.workspace.credential.EncryptedFileCredentialStore;
import com.humanfactor.emf.repository.client.workspace.credential.Secret;
import com.humanfactor.emf.repository.crypto.AesGcmPayloadCipher;
import com.humanfactor.emf.repository.crypto.PayloadCipher;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.conflict.ConflictDetector;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.validate.ModelValidator;
import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.clientkit.repo.HttpRepositoryGateway;
import com.humanfactor.emf.repository.clientkit.repo.RemoteProject;
import com.humanfactor.emf.repository.clientkit.repo.RemoteProjectDetails;
import com.humanfactor.emf.repository.clientkit.server.LocalServerController;
import com.humanfactor.emf.repository.clientkit.server.LocalServerRecord;
import com.humanfactor.emf.repository.clientkit.server.LocalServerRegistry;
import com.humanfactor.emf.repository.clientkit.server.OrphanPolicy;
import com.humanfactor.emf.repository.clientkit.server.ServerHandle;
import com.humanfactor.emf.repository.clientkit.server.ServerState;
import com.humanfactor.emf.repository.client.workspace.ConnectionProvider;
import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.client.workspace.MergePreview;
import com.humanfactor.emf.repository.client.workspace.WorkspaceProject;
import com.humanfactor.emf.repository.client.workspace.WorkspaceSdk;
import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.client.workspace.directory.DirectoryFacade;
import com.humanfactor.emf.repository.client.workspace.exchange.BundleIntegrityException;
import com.humanfactor.emf.repository.client.workspace.exchange.WorkspaceExport;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.eclipse.emf.examples.extlibrary.Book;
import org.eclipse.emf.examples.extlibrary.BookCategory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Employee;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.emf.examples.extlibrary.VideoCassette;
import org.eclipse.emf.examples.extlibrary.Writer;

/**
 * The <b>Golden Paths</b> Extended Library tour: the same offline collaboration loop as
 * {@code vellum-sdk-emf-sample}, but driven through the built convenience layer
 * ({@link EmfWorkspace} / {@link EmfWorkspaceProject}, {@link LocalServer}) and edited with the <b>type-safe
 * generated</b> Extended Library classes — {@code book.setTitle("…")}, {@code book.setAuthor(writer)},
 * {@code book.setCategory(BookCategory.SCIENCE_FICTION_LITERAL)} — instead of reflective {@code eSet}. See
 * {@code docs/design/emf-goldenpaths-sample.md}.
 *
 * <p>Two librarians, <b>Ada</b> and <b>Bob</b>, curate one shared library over an embedded {@link LocalServer}.
 * The deterministic scenes (1–5) run in-process and are asserted inline, so the tour doubles as a regression test
 * ({@code ExtendedLibraryGoldenPathsTourTest}). Scenes 6–10 add live events, do/undo, attachments, history, and
 * presence, each with a pointer to the layer it lives at today (see the design note's operation→verb table): live
 * events and outcomes are handle verbs; do/undo, attachments, history, and presence still drop to the kit / Jetty,
 * and are candidate handle extensions. Scene 11 exercises the rich-metamodel breadth — the {@code Library.people}
 * FeatureMap, a no-opposite {@link VideoCassette#getCast() VideoCassette.cast}, and the unsettable {@code BookCategory}
 * tri-state — each a one-line type-safe edit that round-trips through the neutral op model. Scenes 12–13 add the two
 * collaboration features the core loop omitted: the per-project <b>ACL</b> (READER/WRITER/ADMIN, revocation, the
 * last-admin invariant) against the secured HTTP port, and <b>branch &amp; merge</b> (fork a branch, diverge, merge
 * across into trunk) — both kit/service-level, not handle verbs, so both are further candidate extensions. Scene 14 is
 * the per-element upgrade of scene 5: instead of one blanket merge policy, it <b>walks the conflict inbox</b> and
 * chooses a side per conflicting element (an {@link InteractiveMergePolicy}). Scenes 15–19 add the remaining kit-level
 * collaboration seams: a declarative per-feature <b>conflict policy</b> ({@link FeatureConflictPolicy}), a pre-commit
 * <b>validation</b> gate ({@link ModelValidator} → {@link Violation}), a <b>file conflict</b> resolved choose-side
 * ({@link FileConflicts}), <b>version diffing &amp; diagnostics</b> ({@code changesBetween} / {@link ChangePackageInspector}
 * / {@link DiagnosticsRecorder}), and realtime <b>admission control</b> ({@link DeferWhileDirtyGuard}). Scene 20 shows
 * the <b>pessimistic-locking sync</b> — {@code sync(message)}, a server-locked update-then-commit (spec §7.3) — the
 * counterpart to the core loop's optimistic {@code push}/{@code update}. Scene 21 is the SDK extension scene 20
 * motivated: <b>{@code sync(message, policy)}</b> threads a merge policy through the locked update-then-commit, so a
 * stale writer's divergence is merged and committed atomically under the lock (the new {@code MERGED} outcome) instead
 * of conflicting — with interactive policies refused (no user prompts under a held lock). Scenes 22–26 add the
 * platform &amp; admin surfaces (repository admin, local-server adopt/reaper, directory hierarchy, export/import bundles,
 * metamodel catalog); scenes 27–28 add a multi-server workspace with the honest state of "remember me" (the SDK flag is
 * a no-op; a sealed {@link CredentialStore} is the real seam) and presence richness (per-element {@code peersAt},
 * character cursors, the {@link SpeculativeShadow} overlay). Scene 29 adds the speculative {@code previewUpdate}
 * (dry-run) — "what would this update change, and would it conflict?" answered on a copy without mutating the
 * workspace.
 */
public final class ExtendedLibraryGoldenPathsTour {

    private static final String PROJECT = "library";
    private final EmfModelMapper mapper = new EmfModelMapper();

    public static void main(String[] args) {
        try {
            new ExtendedLibraryGoldenPathsTour().run();
            say("\nAll asserted Golden-Paths scenes passed.");
        } catch (RuntimeException failure) {
            say("TOUR FAILED: " + failure.getMessage());
            throw failure;
        }
    }

    /** Runs the asserted core loop; returns normally iff every invariant held. */
    public void run() {
        try (LocalServer server = LocalServer.inMemory().withUser("ada", "pw").start()) {
            ServerConnection conn = InProcessServerConnection.of(server.service());
            provisionShareAndConverge(conn);
            resolveAConflict(conn);
            liveAutoUpdate(server);
            doUndo(conn);
            attachments(server);
            historyAndRevert(server);
            presence();
            emfBreadth(conn);
            permissions();
            emfBranchAndMerge(server);
            interactiveConflictInbox(conn);
            customConflictPolicy(conn);
            validationBeforeCommit(conn);
            fileConflict(server);
            versionDiffAndDiagnostics(server);
            admissionControl(server);
            pessimisticSync(conn);
            syncWithMergePolicy(conn);
            repositoryAdmin(server);
            localServerAdoptAndReap(server);
            directoryHierarchy(server);
            exportImportBundles(server);
            metamodelCatalog(server);
            multiServerAndPersistence();
            presenceRichness();
            previewUpdateDryRun(server);
        }
    }

    // ---- Scenes 1–4: provision & share, two checkouts, offline divergence, commit-with-rebase convergence --------

    private void provisionShareAndConverge(ServerConnection conn) {
        // 1 — Provision & share a seeded Extended Library, type-safe, through the EMF Golden Path handle.
        EmfWorkspaceProject ada = EmfWorkspace.of(conn, "ada", java.time.Clock.systemUTC())
                .share(PROJECT, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed the library");
        say("1. Provision & share — Ada shared '" + PROJECT + "' (a Library with one Writer and one Book)");

        // 2 — Bob checks out the head into his own write-through EMF workspace.
        EmfWorkspaceProject bob = EmfWorkspace.of(conn, "bob", java.time.Clock.systemUTC())
                .checkout(PROJECT, EXTLibraryPackage.eINSTANCE);
        require("Foundation".equals(book(bob, "b0").getTitle()), "Bob checked out the seeded book");
        say("2. Checkout — Bob opened a write-through EmfProject at head");

        // 3 — Offline divergence, edited as ordinary type-safe EMF (recorded automatically by the handle).
        ada.edit(res -> book(res, "b0").setTitle("Foundation and Empire"));          // scalar retitle
        bob.edit(res -> {                                                            // create + containment + eOpposite
            Library lib = (Library) res.getContents().get(0);
            Book second = EXTLibraryFactory.eINSTANCE.createBook();
            second.setTitle("Second Foundation");
            second.setCategory(BookCategory.SCIENCE_FICTION_LITERAL);
            lib.getStock().add(second);
            second.setAuthor((Writer) res.getEObject("w0"));                          // Book.author ↔ Writer.books
        });
        require(ada.dirty() && bob.dirty(), "both workspaces have pending edits");
        say("3. Offline divergence — Ada retitles b0; Bob adds a Book authored by w0 (disjoint)");

        // 4 — Commit with rebase and converge. Ada pushes first; Bob's push rebases under PreferLocal, then both
        //     replicas reach the one server head.
        ada.push("retitle Foundation");
        bob.push("add Second Foundation", new PreferLocalPolicy());
        ada.update(); // recorder auto-suspended around the apply — Bob's new book lands without echoing
        require(ada.baseVersion().equals(bob.baseVersion()), "both replicas converged to one head");
        require(libraryOf(ada).getBooks().size() == 2 && libraryOf(bob).getBooks().size() == 2,
                "both replicas carry both books");
        require("Foundation and Empire".equals(book(ada, "b0").getTitle()),
                "Ada's retitle survived the merge");
        say("4. Commit-with-rebase convergence — both replicas at one head, two books, Ada's retitle intact");

        ada.close();
        bob.close();
    }

    // ---- Scene 5: conflict detection & resolution -----------------------------------------------------------------

    private void resolveAConflict(ServerConnection conn) {
        String proj = "conflict-library";
        EmfWorkspaceProject ada = EmfWorkspace.of(conn, "ada", java.time.Clock.systemUTC())
                .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed");
        EmfWorkspaceProject bob = EmfWorkspace.of(conn, "bob", java.time.Clock.systemUTC())
                .checkout(proj, EXTLibraryPackage.eINSTANCE);

        // Both edit the SAME feature offline — a real collision.
        ada.edit(res -> book(res, "b0").setTitle("Ada's Foundation"));
        bob.edit(res -> book(res, "b0").setTitle("Bob's Foundation"));
        ada.push("ada retitles");

        // Detect: a plain update under the safe default reports CONFLICT and changes nothing.
        UpdateResult attempt = bob.update();
        require(attempt.status() == UpdateResult.Status.CONFLICT, "the collision is detected, not silently merged");

        // Resolve: pick a policy (keep Bob's edit, rebased onto head), then push cleanly.
        bob.resolve(new PreferLocalPolicy());
        bob.push("bob retitles (resolved)");
        require("Bob's Foundation".equals(book(bob, "b0").getTitle()), "PreferLocal kept Bob's title through resolve");
        say("5. Conflict resolution — collision detected, resolved keep-local, re-committed");

        ada.close();
        bob.close();
    }

    // ---- Scene 6: live auto-update over SSE ----------------------------------------------------------------------

    /**
     * Live events: Ada edits type-safely through her EMF Golden Path handle and pushes over HTTP; Bob's replica
     * auto-updates via SSE, awaited through {@link RemoteChangeWatch} (no {@code CountDownLatch}). Bob is a
     * <em>recorder-less</em> write-through watcher — a plain {@link EmfProject}-backed {@link ProjectSpace} with no
     * notification recorder, so the auto-updater's applied span mutates his live resource without echoing. That
     * kit-level wiring is the honest state today: {@code EmfWorkspaceProject} folds live-update in for an editor via
     * its managed recorder, but a watcher workspace is still assembled by hand (a candidate handle extension — see
     * the design note's operation→verb table).
     */
    private void liveAutoUpdate(LocalServer server) {
        String proj = "live-library";
        RepositoryHttpClient adaClient = server.login("ada", "pw");
        EmfWorkspaceProject ada = EmfWorkspace.of(ServerConnection.http(adaClient), "ada", java.time.Clock.systemUTC())
                .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed for live demo");

        RepositoryHttpClient bobClient = server.login("ada", "pw");
        CheckoutResult co = bobClient.checkout(proj, Branch.DEFAULT);
        ResourceSet rs = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource bobResource =
                mapper.toResource(co.project(), EXTLibraryPackage.eINSTANCE, rs, URI.createURI("live-bob.xmi"));
        ProjectSpace bobSpace = new ProjectSpace(proj, new EmfProject(bobResource, EXTLibraryPackage.eINSTANCE), co.version());

        try (RemoteChangeWatch watch = new RemoteChangeWatch(proj, Branch.DEFAULT,
                new ControllerSyncGateway(bobClient, bobSpace), new SseCommitNotifier(bobClient)).start()) {
            ada.edit(res -> book(res, "b0").setTitle("Foundation (live edit)"));
            ada.push("live retitle over HTTP");

            Optional<AutoUpdateEvent> event = watch.awaitRemoteChange(Duration.ofSeconds(15));
            require(event.isPresent() && event.get().wasApplied(), "Bob's replica auto-updated over SSE");
            require("Foundation (live edit)".equals(((Book) bobResource.getEObject("b0")).getTitle()),
                    "Bob's write-through replica carries Ada's live edit (type-safe read)");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted awaiting the live update", e);
        }
        say("6. Live auto-update — Ada committed b0.title over HTTP; Bob auto-updated over SSE, no polling");
        ada.close();
    }

    // ---- Scene 7: do / undo through an EMF.Edit command stack ----------------------------------------------------

    /**
     * Do / undo woven into the collaboration loop. This is the design note's flagged <b>gap</b>:
     * {@link EmfWorkspaceProject} records via a notification recorder, but do/undo is an EMF.Edit command-stack
     * editing model — a different edit surface (execute a {@link org.eclipse.emf.common.command.Command} vs
     * {@code edit(Consumer)}) — so it is wired at the kit layer here, not through the handle. An
     * {@link EditingDomain} over an undoable {@link BasicCommandStack} is recorded by a
     * {@link CommandStackChangeRecorder}, which flushes on <em>execute, undo, and redo</em> — each captured as a
     * further Vellum operation (pending grows 1 → 2 → 3), keeping the model in lock-step with the op log. The edits
     * stay type-safe: {@link SetCommand} over the generated feature literal {@code EXTLibraryPackage.Literals.BOOK__TITLE},
     * read back with {@code book.getTitle()}. Making do/undo a first-class handle verb (a command-stack
     * {@code EmfWorkspace} flavor) is the candidate extension this scene motivates.
     */
    private void doUndo(ServerConnection conn) {
        String proj = "undo-library";
        EmfWorkspace.of(conn, "ada", java.time.Clock.systemUTC())
                .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed").close();

        CheckoutResult co = conn.checkout(proj);
        ResourceSet rs = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = mapper.toResource(co.project(), EXTLibraryPackage.eINSTANCE, rs, URI.createURI("undo.xmi"));
        BasicCommandStack stack = new BasicCommandStack();
        EditingDomain domain = new AdapterFactoryEditingDomain(new ReflectiveItemProviderAdapterFactory(), stack, rs);
        ProjectSpace space = new ProjectSpace(proj, new EmfProject(resource, EXTLibraryPackage.eINSTANCE), co.version());
        CommandStackChangeRecorder recorder = new CommandStackChangeRecorder(resource, stack);
        recorder.install(space);
        SynchronizationController controller = new SynchronizationController(conn.endpoint(), space);

        Book book = (Book) resource.getEObject("b0");
        String original = book.getTitle();
        String edited = original + " (annotated)";

        stack.execute(SetCommand.create(domain, book, EXTLibraryPackage.Literals.BOOK__TITLE, edited)); // do
        require(edited.equals(book.getTitle()) && space.pendingOperations().size() == 1, "do: title set, one op recorded");
        stack.undo();                                                                                   // undo
        require(original.equals(book.getTitle()) && space.pendingOperations().size() == 2, "undo: reverted, reverse recorded");
        stack.redo();                                                                                   // redo
        require(edited.equals(book.getTitle()) && space.pendingOperations().size() == 3, "redo: restored, recorded again");

        controller.commit(new LogMessage("ada", Instant.now(), "retitle b0 via command stack (do/undo/redo)"));
        XMIResource peer = mapper.toResource(conn.checkout(proj).project(), EXTLibraryPackage.eINSTANCE,
                mapper.newResourceSet(EXTLibraryPackage.eINSTANCE), URI.createURI("undo-peer.xmi"));
        require(edited.equals(((Book) peer.getEObject("b0")).getTitle()), "a peer sees the redone title at head");
        say("7. Do / undo — SetCommand on b0.title, undo, redo (pending 1→2→3), committed; a peer reads it at head");
    }

    // ---- Scene 8: attachments (content-addressed blobs) ---------------------------------------------------------

    /**
     * File attachments over the kit's {@link BlobService} (not yet a handle verb). Ada attaches a cover-image blob —
     * content-hashed, cached locally, uploaded on {@code uploadPending}, then a File node committed — and Bob checks
     * out the <em>reference</em> (not the bytes) and {@code open}s it to download the exact content. Attachments are
     * opaque bytes orthogonal to the model, so this scene runs on plain {@link ProjectSpace}s, not the EMF handle.
     */
    private void attachments(LocalServer server) {
        String proj = "blob-library";
        RepositoryHttpClient adaClient = server.login("ada", "pw");
        EmfWorkspace.of(ServerConnection.http(adaClient), "ada", java.time.Clock.systemUTC())
                .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed for attachments").close();

        CheckoutResult coA = adaClient.checkout(proj, Branch.DEFAULT);
        ProjectSpace adaSpace = new ProjectSpace(proj, coA.project(), coA.version());
        BlobService adaFiles = new BlobService(new ProjectSpaceFileNodeStore(adaSpace), new HttpBlobTransport(adaClient));
        byte[] cover = "…pretend Dune cover-image bytes…".getBytes(StandardCharsets.UTF_8);
        adaFiles.attach("/", "dune-cover.png", cover, "image/png");
        adaFiles.uploadPending();                    // push the cached blob to the server
        new ControllerSyncGateway(adaClient, adaSpace).commit(new LogMessage("ada", Instant.now(), "attach the cover"));

        RepositoryHttpClient bobClient = server.login("ada", "pw");
        CheckoutResult coB = bobClient.checkout(proj, Branch.DEFAULT);
        ProjectSpace bobSpace = new ProjectSpace(proj, coB.project(), coB.version());
        BlobService bobFiles = new BlobService(new ProjectSpaceFileNodeStore(bobSpace), new HttpBlobTransport(bobClient));
        Attachment ref = bobFiles.list("/").get(0);
        require("dune-cover.png".equals(ref.name()), "the attachment checked out with the project as a reference");
        require(Arrays.equals(cover, bobFiles.open(ref)), "Open downloads the exact bytes Ada attached");
        say("8. Attachments — Ada attached dune-cover.png (" + cover.length + " B); Bob opened identical bytes");
    }

    // ---- Scene 9: history, tags, and revert ---------------------------------------------------------------------

    /**
     * History and read-only time travel over the kit's {@link HttpHistoryGateway} (not yet a handle verb), with the
     * edits driven type-safely through the EMF Golden Path handle. Ada retitles the book twice, listing the version
     * graph, tags the head, and checks out an <em>earlier</em> version to read the original title back — type-safe.
     */
    private void historyAndRevert(LocalServer server) {
        String proj = "history-library";
        RepositoryHttpClient adaClient = server.login("ada", "pw");
        EmfWorkspaceProject ada = EmfWorkspace.of(ServerConnection.http(adaClient), "ada", java.time.Clock.systemUTC())
                .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed for history");
        VersionId original = ada.baseVersion(); // remember v0 so we can travel back to it

        ada.edit(res -> book(res, "b0").setTitle("Foundation (2nd ed.)"));
        ada.push("second edition");
        ada.edit(res -> book(res, "b0").setTitle("Foundation (3rd ed.)"));
        ada.push("third edition");

        HttpHistoryGateway history = new HttpHistoryGateway(adaClient);
        List<HistoryEntry> versions = history.history(proj, Branch.DEFAULT);
        require(versions.size() >= 3, "the history carries the seed plus two commits");
        history.tag(proj, history.headOf(proj, Branch.DEFAULT), "v1.0");
        require(history.tags(proj).containsKey("v1.0"), "the tag maps its name to a version");

        // Travel back: check out the seed version and confirm the original title, type-safe.
        XMIResource back = mapper.toResource(adaClient.checkoutVersion(proj, original).project(),
                EXTLibraryPackage.eINSTANCE, mapper.newResourceSet(EXTLibraryPackage.eINSTANCE),
                URI.createURI("history-v0.xmi"));
        require("Foundation".equals(((Book) back.getEObject("b0")).getTitle()),
                "checkout of v0 shows the original title");
        say("9. History & revert — 2 edits, listed " + versions.size() + " versions, tagged v1.0, read v0's title");
        ada.close();
    }

    // ---- Scene 10: presence ("also here") over a WebSocket -------------------------------------------------------

    /**
     * Presence — the "also here" co-editing signal — over a WebSocket, on a Jetty-hosted {@link LocalServer}
     * ({@code withPresence()}). Two logged-in librarians open a {@link WebSocketPresenceTransport} channel on the same
     * project, announce their location on the same {@code Library} element, and each receives a snapshot listing both
     * peers. Presence is the one scene that needs a WebSocket, so it stands up its own presence-enabled server (the
     * default JDK host has none); a real socket handshake and push are genuinely asynchronous, so the snapshot is
     * awaited with a generous timeout.
     */
    private void presence() {
        try (LocalServer presenceServer =
                     LocalServer.inMemory().withUser("ada", "pw").withUser("bob", "pw").withPresence().start()) {
            String proj = "presence-library";
            RepositoryHttpClient adaClient = presenceServer.login("ada", "pw");
            EmfWorkspace.of(ServerConnection.http(adaClient), "ada", java.time.Clock.systemUTC())
                    .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed for presence").close();
            adaClient.grantRole(proj, "bob", Role.READER); // presence is READ-gated; Ada (owner) grants Bob READ
            RepositoryHttpClient bobClient = presenceServer.login("bob", "pw");

            AtomicReference<List<Presence>> adaSnapshot = new AtomicReference<>(List.of());
            AtomicReference<List<Presence>> bobSnapshot = new AtomicReference<>(List.of());
            try (PresenceChannel ada = new WebSocketPresenceTransport(adaClient).open(proj, adaSnapshot::set);
                 PresenceChannel bob = new WebSocketPresenceTransport(bobClient).open(proj, bobSnapshot::set)) {
                ModelElementId library = ModelElementId.fromString("lib");
                // Re-announce on each poll: a single announce can race a peer's still-completing socket
                // subscription, so keep announcing (idempotent) until both snapshots list both peers.
                require(awaitCondition(() -> {
                    ada.announce(library);
                    bob.announce(library);
                    return distinctUsers(adaSnapshot.get()) == 2 && distinctUsers(bobSnapshot.get()) == 2;
                }, 20_000), "Ada and Bob each saw both peers on the Library element");
            }
        }
        say("10. Presence — Ada and Bob announced on the same Library element and each saw the other (\"also here\")");
    }

    // ---- Scene 11: the rich-metamodel breadth (FeatureMap, no-opposite multi cross-ref, unsettable enum) ---------

    /**
     * The breadth scene — the rich Extended Library features the core loop only <em>brushed</em>, each now a
     * one-line type-safe edit that round-trips through Vellum's neutral op model. Three features, edited through the
     * EMF Golden Path handle and re-read on a peer checkout:
     *
     * <ul>
     *   <li><b>The {@code Library.people} FeatureMap.</b> {@code writers} / {@code employees} / {@code borrowers}
     *       are typed <em>views</em> derived from one underlying {@code people} group (an {@code EFeatureMapEntry}
     *       list). Adding an {@link Employee} through {@code getEmployees()} writes an entry into that one FeatureMap;
     *       the map demultiplexes back into the typed views — asserted both directions.</li>
     *   <li><b>{@link VideoCassette#getCast()} — a multi-valued cross-reference with <em>no</em> {@code eOpposite}.</b>
     *       A film added to {@code stock} casts the seeded {@link Writer} (a {@code Person}); the reference points
     *       with no back-pointer, and resolves to the same writer on the peer by id.</li>
     *   <li><b>The unsettable {@code BookCategory} enum's tri-state,</b> shown EMF-side:
     *       {@code setCategory} → {@code isSetCategory()} true, {@code unsetCategory()} → false, then set again.
     *       Vellum's neutral op model records feature <em>values</em>, not the set/unset flag, so the tri-state is a
     *       local EMF truth (the design note's "truthful edge"); the peer reads the final committed value.</li>
     * </ul>
     */
    private void emfBreadth(ServerConnection conn) {
        String proj = "breadth-library";
        EmfWorkspaceProject ada = EmfWorkspace.of(conn, "ada", java.time.Clock.systemUTC())
                .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed for breadth");

        ada.edit(res -> {
            Library lib = (Library) res.getContents().get(0);

            // (a) People FeatureMap — the seed's Writer already sits in the #people group; adding an Employee
            //     through the typed getEmployees() view writes another entry into that one underlying FeatureMap.
            int peopleBefore = lib.getPeople().size();
            Employee clerk = EXTLibraryFactory.eINSTANCE.createEmployee();
            clerk.setFirstName("Hari");
            clerk.setLastName("Seldon");
            lib.getEmployees().add(clerk);
            require(lib.getPeople().size() == peopleBefore + 1,
                    "the typed employees view wrote through to the one #people FeatureMap");
            require(lib.getWriters().size() == 1 && lib.getEmployees().size() == 1,
                    "the one FeatureMap demultiplexes back into typed writer/employee views");

            // (b) VideoCassette.cast — a multi-valued cross-reference with NO eOpposite. Add a film to stock and
            //     cast the seeded Writer (a Person); the reference points with no back-pointer to maintain.
            VideoCassette film = EXTLibraryFactory.eINSTANCE.createVideoCassette();
            film.setTitle("Foundation (film)");
            lib.getStock().add(film);
            film.getCast().add((Writer) res.getEObject("w0"));
            require(film.getCast().size() == 1, "the writer is cast with no opposite back-reference to keep in sync");

            // (c) Unsettable BookCategory enum tri-state, EMF-side: set / isSet / unset / set again. Vellum tracks
            //     feature VALUES, not the set/unset flag, so this tri-state is a local EMF truth; the peer will see
            //     the final committed value.
            Book book = (Book) res.getEObject("b0");
            book.setCategory(BookCategory.MYSTERY_LITERAL);
            require(book.isSetCategory() && book.getCategory() == BookCategory.MYSTERY_LITERAL,
                    "set: category is MYSTERY and isSetCategory() is true");
            book.unsetCategory();
            require(!book.isSetCategory(), "unset: category cleared to the no-value tri-state");
            book.setCategory(BookCategory.SCIENCE_FICTION_LITERAL);
            require(book.isSetCategory() && book.getCategory() == BookCategory.SCIENCE_FICTION_LITERAL,
                    "re-set: category is SCIENCE_FICTION");
        });
        ada.push("breadth: an employee via the people FeatureMap, a cast film, a re-categorized book");

        // A peer checkout confirms all three breadth features survived the neutral op round-trip.
        EmfWorkspaceProject peer = EmfWorkspace.of(conn, "bob", java.time.Clock.systemUTC())
                .checkout(proj, EXTLibraryPackage.eINSTANCE);
        Library peerLib = libraryOf(peer);
        require(peerLib.getEmployees().size() == 1 && "Seldon".equals(peerLib.getEmployees().get(0).getLastName()),
                "the Employee crossed the wire inside the #people FeatureMap");
        VideoCassette peerFilm = (VideoCassette) peerLib.getStock().stream()
                .filter(VideoCassette.class::isInstance).findFirst().orElseThrow();
        require(peerFilm.getCast().size() == 1
                        && "Isaac Asimov".equals(((Writer) peerFilm.getCast().get(0)).getName()),
                "the no-opposite cast reference resolved to the same Writer on the peer");
        require(book(peer, "b0").getCategory() == BookCategory.SCIENCE_FICTION_LITERAL,
                "the committed enum value (SCIENCE_FICTION) is what the peer reads");
        say("11. EMF breadth — Employee via the #people FeatureMap, a no-opposite VideoCassette.cast, "
                + "unsettable-enum tri-state; all three re-read on a peer");

        ada.close();
        peer.close();
    }

    // ---- Scene 12: access control (READER/WRITER/ADMIN, revocation, last-admin) -----------------------------------

    /**
     * Permissions — the per-project ACL (spec §10, M8), enforced by the <em>secured</em> HTTP port (the in-process
     * seam the other in-JVM scenes use is deliberately unsecured). Ada owns the project (ADMIN on share); the whole
     * role ladder is exercised against real enforcement:
     *
     * <ul>
     *   <li>Ada grants Bob <b>READER</b>; Bob checks out (READ ok) but a type-safe {@code push} is refused with
     *       {@link AccessDeniedException} — READER cannot WRITE.</li>
     *   <li>Ada raises Bob to <b>WRITER</b>; the same push now commits, and Ada reads Bob's edit at head.</li>
     *   <li>Ada <b>revokes</b> Bob; a fresh checkout is refused — no READ.</li>
     *   <li>The <b>last-admin invariant</b>: Ada cannot revoke her own last ADMIN grant (the server's
     *       {@code LastAdminException}, surfaced over the wire as a {@link CommitRejectedException}), so a project can
     *       never be orphaned.</li>
     * </ul>
     *
     * <p>Access control is a kit/transport concern, not a Golden-Path handle verb: the model edits stay type-safe
     * through the handle, while grants go through {@code RepositoryHttpClient.grantRole/revokeRole/listGrants}.
     */
    private void permissions() {
        try (LocalServer aclServer =
                     LocalServer.inMemory().withUser("ada", "pw").withUser("bob", "pw").start()) {
            String proj = "acl-library";
            RepositoryHttpClient adaClient = aclServer.login("ada", "pw");
            EmfWorkspace.of(ServerConnection.http(adaClient), "ada", java.time.Clock.systemUTC())
                    .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed for permissions").close();
            require(adaClient.listGrants(proj).get("ada") == Role.ADMIN, "the sharer owns the project as ADMIN");

            // READER: Bob can read, but a push is denied — READER does not satisfy WRITE.
            adaClient.grantRole(proj, "bob", Role.READER);
            RepositoryHttpClient bobClient = aclServer.login("bob", "pw");
            EmfWorkspaceProject bobReader = EmfWorkspace.of(ServerConnection.http(bobClient), "bob", java.time.Clock.systemUTC())
                    .checkout(proj, EXTLibraryPackage.eINSTANCE);
            require("Foundation".equals(book(bobReader, "b0").getTitle()), "READER Bob can check out and read");
            bobReader.edit(res -> book(res, "b0").setTitle("Bob's contribution"));
            require(deniedByAcl(() -> bobReader.push("reader tries to write")),
                    "a READER's push is refused with AccessDeniedException");

            // WRITER: the same pending edit now commits.
            adaClient.grantRole(proj, "bob", Role.WRITER);
            bobReader.push("writer commits the same edit");
            EmfWorkspaceProject adaView = EmfWorkspace.of(ServerConnection.http(adaClient), "ada", java.time.Clock.systemUTC())
                    .checkout(proj, EXTLibraryPackage.eINSTANCE);
            require("Bob's contribution".equals(book(adaView, "b0").getTitle()), "Ada reads Bob's WRITER commit at head");
            bobReader.close();
            adaView.close();

            // Revoke: Bob loses READ, so a fresh checkout is refused.
            adaClient.revokeRole(proj, "bob");
            require(deniedByAcl(() -> EmfWorkspace.of(ServerConnection.http(bobClient), "bob", java.time.Clock.systemUTC())
                    .checkout(proj, EXTLibraryPackage.eINSTANCE)), "a revoked user's checkout is refused — no READ");

            // Last-admin invariant: the one remaining ADMIN cannot strand the project. The server's
            // LastAdminException surfaces over the wire as a 409 (CommitRejectedException) whose message names it.
            boolean stranded;
            try {
                adaClient.revokeRole(proj, "ada");
                stranded = true;
            } catch (CommitRejectedException lastAdmin) {
                stranded = false;
                require(lastAdmin.getMessage().contains("ADMIN"), "the refusal names the last-admin invariant");
            }
            require(!stranded, "the last ADMIN cannot be revoked (project can't be orphaned)");
            require(adaClient.listGrants(proj).equals(Map.of("ada", Role.ADMIN)),
                    "the final ACL is Ada=ADMIN alone");
        }
        say("12. Permissions — READER read-only (push denied), raised to WRITER (commits), revoked (checkout denied), "
                + "last-ADMIN protected");
    }

    /** Runs {@code action}, returning true iff it was refused by the ACL ({@link AccessDeniedException}). */
    private static boolean deniedByAcl(Runnable action) {
        try {
            action.run();
            return false;
        } catch (AccessDeniedException denied) {
            return true;
        }
    }

    // ---- Scene 13: branch & merge --------------------------------------------------------------------------------

    /**
     * Branching and cross-branch merge (spec §6, §9) — the canonical VCS story the core loop never tells because it
     * only ever uses {@link Branch#DEFAULT}. Branching is <em>not</em> a Golden-Path handle verb today (a candidate
     * extension, per the design note's operation→verb table), so provisioning goes through the handle and the branch
     * operations drop to the in-process {@link RepositoryService}; the edits stay type-safe throughout.
     *
     * <p>A {@code second-edition} branch forks from the seed. Trunk retitles the seeded book; the branch adds a new
     * authored {@link Book}. Merging the branch <em>across</em> into trunk is the same operation algebra as an update
     * aimed sideways: re-record the branch's changes since the fork over trunk head (survivors chosen by
     * {@link PreferLocalPolicy}, the side being merged in) and commit them as one merge commit. Trunk ends with both
     * branches' work; the feature branch is untouched — all asserted through type-safe reads.
     */
    private void emfBranchAndMerge(LocalServer server) {
        RepositoryService service = server.service();
        ServerConnection conn = InProcessServerConnection.of(service);
        String proj = "branch-library";

        EmfWorkspace.of(conn, "ada", java.time.Clock.systemUTC())
                .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed for branching").close();

        VersionId forkPoint = service.headOf(proj, Branch.DEFAULT);
        service.createBranch(proj, forkPoint, "second-edition");
        require(branchNames(service, proj).equals(Set.of(Branch.DEFAULT, "second-edition")),
                "the project now carries a trunk and a second-edition branch");

        // Diverge type-safely on each branch.
        commitOnBranch(service, proj, Branch.DEFAULT, "trunk", res ->
                book(res, "b0").setTitle("Foundation (trunk ed.)"));                 // trunk retitles the seed book
        commitOnBranch(service, proj, "second-edition", "editor", res -> {           // branch adds an authored book
            Library lib = (Library) res.getContents().get(0);
            Book second = EXTLibraryFactory.eINSTANCE.createBook();
            second.setTitle("Second Foundation");
            second.setCategory(BookCategory.SCIENCE_FICTION_LITERAL);
            lib.getStock().add(second);
            second.setAuthor((Writer) res.getEObject("w0"));
        });

        // Merge the branch across into trunk: its changes since the fork are the side re-recorded over trunk head.
        VersionId trunkHead = service.headOf(proj, Branch.DEFAULT);
        VersionId branchHead = service.headOf(proj, "second-edition");
        List<AbstractOperation> branchChanges = service.getChanges(proj, forkPoint, branchHead);
        List<AbstractOperation> trunkChanges = service.getChanges(proj, forkPoint, trunkHead);
        Project mergeWorkspace = service.checkout(proj, "second-edition").project();  // branch-head state, throwaway
        MergeResult merged = new Merger().merge(mergeWorkspace, branchChanges, trunkChanges, new PreferLocalPolicy());
        LogMessage mergeLog = new LogMessage("ada", Instant.now(), "merge second-edition into trunk");
        service.commit(proj, Branch.DEFAULT, trunkHead, new ChangePackage(merged.mergedPending(), mergeLog), mergeLog);

        // Trunk now carries both branches' work; the feature branch is untouched — read type-safely.
        XMIResource trunk = branchResource(service, proj, Branch.DEFAULT);
        Library trunkLib = (Library) trunk.getContents().get(0);
        require(trunkLib.getBooks().size() == 2, "trunk gained the branch's new book");
        require("Foundation (trunk ed.)".equals(((Book) trunk.getEObject("b0")).getTitle()), "trunk kept its own retitle");
        require(trunkLib.getBooks().stream().anyMatch(b -> "Second Foundation".equals(b.getTitle())),
                "trunk carries the merged-in Second Foundation");
        XMIResource branch = branchResource(service, proj, "second-edition");
        require("Foundation".equals(((Book) branch.getEObject("b0")).getTitle()),
                "the second-edition branch was not altered by the merge");
        say("13. Branch & merge — forked second-edition, diverged type-safely, merged across into trunk "
                + "(both books on trunk, branch untouched)");
    }

    /** Checks out {@code branch}, applies a type-safe edit captured by a notification recorder, and commits it. */
    private void commitOnBranch(RepositoryService service, String proj, String branch, String clientId,
                                Consumer<XMIResource> editor) {
        CheckoutResult co = service.checkout(proj, branch);
        XMIResource res = mapper.toResource(co.project(), EXTLibraryPackage.eINSTANCE,
                mapper.newResourceSet(EXTLibraryPackage.eINSTANCE), URI.createURI(clientId + "-" + branch + ".xmi"));
        ProjectSpace space = new ProjectSpace(proj, new EmfProject(res, EXTLibraryPackage.eINSTANCE), co.version());
        NotificationChangeRecorder recorder = new NotificationChangeRecorder(res);
        recorder.install(space);                       // after population, before edits — captures the type-safe setters
        editor.accept(res);
        SynchronizationController controller =
                new SynchronizationController(service, space, branch, new FineGrainedConflictDetection(), clientId);
        controller.commit(new LogMessage(clientId, Instant.now(), "edit on " + branch));
    }

    private XMIResource branchResource(RepositoryService service, String proj, String branch) {
        return mapper.toResource(service.checkout(proj, branch).project(), EXTLibraryPackage.eINSTANCE,
                mapper.newResourceSet(EXTLibraryPackage.eINSTANCE), URI.createURI("read-" + branch + ".xmi"));
    }

    private static Set<String> branchNames(RepositoryService service, String proj) {
        return service.getBranches(proj).stream().map(Branch::name).collect(Collectors.toSet());
    }

    // ---- Scene 14: interactive conflict inbox (walk the decisions, choose per element) ---------------------------

    /**
     * The per-element upgrade of scene 5. There, a single collision was resolved with a <em>blanket</em>
     * {@link PreferLocalPolicy} — one rule for the whole merge. Here two independent collisions are resolved by
     * <b>walking the conflict inbox and choosing a side per element</b> — a split a single policy cannot express.
     *
     * <p>Ada and Bob both retitle the same {@code Book} <em>and</em> both rename the same {@link Library} offline.
     * A plain {@code update} reports {@code CONFLICT} (nothing applied). Resolution then runs through an
     * {@link InteractiveMergePolicy}: the SDK presents each {@link com.humanfactor.emf.repository.merge.Decision} —
     * one per conflicting element — and the prompt inspects the decision's element id (from
     * {@code decision.localOperations().get(0).modelElementId()}) to decide. Bob keeps <em>his</em> book title
     * ({@link MergeChoice#ACCEPT_LOCAL}) but yields the library name to <em>Ada</em>
     * ({@link MergeChoice#ACCEPT_INCOMING}); the mixed head is then pushed and read back on a peer. Interactive
     * resolution is a kit-level merge policy, not a handle verb, but it composes cleanly with the EMF handle's
     * {@code resolve(policy)} and type-safe reads.
     */
    private void interactiveConflictInbox(ServerConnection conn) {
        String proj = "inbox-library";
        EmfWorkspaceProject ada = EmfWorkspace.of(conn, "ada", java.time.Clock.systemUTC())
                .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed for the inbox");
        EmfWorkspaceProject bob = EmfWorkspace.of(conn, "bob", java.time.Clock.systemUTC())
                .checkout(proj, EXTLibraryPackage.eINSTANCE);

        // Two independent element-level collisions: the SAME book title AND the SAME library name, both sides.
        ada.edit(res -> {
            book(res, "b0").setTitle("Ada's Foundation");
            libraryOfResource(res).setName("Ada Memorial Library");
        });
        bob.edit(res -> {
            book(res, "b0").setTitle("Bob's Foundation");
            libraryOfResource(res).setName("Bob Community Library");
        });
        ada.push("ada retitles the book and renames the library");

        // Detect: a plain update reports CONFLICT and changes nothing.
        require(bob.update().status() == UpdateResult.Status.CONFLICT, "two collisions detected, nothing applied");

        // Walk the inbox and choose PER ELEMENT: keep Bob's book title, take Ada's library name.
        ModelElementId bookId = ModelElementId.fromString("b0");
        ModelElementId libId = ModelElementId.fromString("lib");
        Map<ModelElementId, MergeChoice> walked = new LinkedHashMap<>();
        InteractiveMergePolicy perElement = new InteractiveMergePolicy(decision -> {
            ModelElementId element = decision.localOperations().get(0).modelElementId();
            MergeChoice choice = element.equals(bookId) ? MergeChoice.ACCEPT_LOCAL : MergeChoice.ACCEPT_INCOMING;
            walked.put(element, choice);
            return choice;
        });
        bob.resolve(perElement);

        require(perElement.presented().size() == 2, "the inbox held two independent per-element decisions");
        require(walked.get(bookId) == MergeChoice.ACCEPT_LOCAL && walked.get(libId) == MergeChoice.ACCEPT_INCOMING,
                "the walk chose keep-local for the book and take-incoming for the library");
        require("Bob's Foundation".equals(book(bob, "b0").getTitle()), "Bob's title survived (kept local)");
        require("Ada Memorial Library".equals(libraryOf(bob).getName()), "Ada's library name won (took incoming)");

        bob.push("resolved per element");
        EmfWorkspaceProject peer = EmfWorkspace.of(conn, "carol", java.time.Clock.systemUTC())
                .checkout(proj, EXTLibraryPackage.eINSTANCE);
        require("Bob's Foundation".equals(book(peer, "b0").getTitle())
                        && "Ada Memorial Library".equals(libraryOf(peer).getName()),
                "a peer reads the mixed head — book title from Bob, library name from Ada");
        say("14. Interactive conflict inbox — two collisions walked; kept Bob's title, took Ada's library name "
                + "(per-element, not a blanket policy)");
        ada.close();
        bob.close();
        peer.close();
    }

    // ---- Scene 20: pessimistic-locking sync (locked update-then-commit) ------------------------------------------

    /**
     * The <b>pessimistic-locking</b> sync path — the one write verb the core loop's optimistic {@code push} / {@code
     * update} pair never shows. {@code push} is optimistic (commit-with-rebase, retried on a moved head); {@code sync}
     * is its pessimistic counterpart: it takes a <em>server lock</em> on the project, does an update-then-commit
     * <em>inside</em> the lock, and releases it — so the whole read-latest-then-write is one server-serialized step
     * that no other writer can interleave (spec §7.3, {@code acquireLock} → {@code update} → {@code commit} →
     * {@code releaseLock}). The EMF handle exposes it as {@code sync(message)}, recorder suspended around the applied
     * span exactly as {@code update} is.
     *
     * <p>Two beats, both asserted:
     * <ul>
     *   <li><b>An at-head sync is an atomic locked commit.</b> Bob, sitting on the current head, edits and calls
     *       {@code sync}: it locks the project, its in-lock update is a no-op (he is already at head), it commits, and
     *       it unlocks — one server-serialized step that no other writer can interleave. Returns {@code SYNCED}; a peer
     *       reads the edit at head. This is the guarantee optimistic {@code push} can only <em>retry</em> toward: with
     *       the lock held there is no window between reading head and committing.</li>
     *   <li><b>A stale writer is refused, never silently clobbered.</b> Ada diverged before Bob's commit, so her base
     *       is now behind head. Her {@code sync} takes the lock, its in-lock update sees the moved head against her
     *       pending edit and reports {@code CONFLICT} (committing nothing, releasing the lock) — the pessimistic
     *       guarantee against a lost update. She recovers the ordinary way ({@code resolve} + {@code push}), and
     *       because her edit was on a different element, <em>both</em> her change and Bob's survive at the final head.</li>
     * </ul>
     *
     * <p>Note the honest edge: {@code sync} is a locked update-then-commit, not an auto-merger. Its update uses the
     * default {@code AbortOnHardConflictPolicy} (it takes no policy argument), so any concurrent divergence against a
     * pending edit surfaces as {@code CONFLICT} to resolve — the lock serializes writers, it does not merge them.
     */
    private void pessimisticSync(ServerConnection conn) {
        String proj = "sync-library";
        EmfWorkspaceProject ada = EmfWorkspace.of(conn, "ada", java.time.Clock.systemUTC())
                .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed for sync");
        EmfWorkspaceProject bob = EmfWorkspace.of(conn, "bob", java.time.Clock.systemUTC())
                .checkout(proj, EXTLibraryPackage.eINSTANCE);

        // Beat 1 — Bob is at head: sync is an atomic locked update-then-commit.
        bob.edit(res -> book(res, "b0").setTitle("Foundation (sync ed.)"));
        SyncResult bobSync = bob.sync("bob syncs at head");
        require(bobSync.status() == SyncResult.Status.SYNCED, "an at-head sync commits atomically under the lock");
        require(bobSync.version() != null, "sync returns the committed head version");
        EmfWorkspaceProject peer = EmfWorkspace.of(conn, "carol", java.time.Clock.systemUTC())
                .checkout(proj, EXTLibraryPackage.eINSTANCE);
        require("Foundation (sync ed.)".equals(book(peer, "b0").getTitle()), "a peer reads Bob's synced edit at head");
        peer.close();

        // Beat 2 — Ada is now stale (she diverged before Bob's commit): her sync is refused, not clobbered.
        ada.edit(res -> writer(res, "w0").setName("Isaac Asimov (ed.)")); // a different element than Bob's b0
        require(ada.sync("ada syncs while stale").isConflict(),
                "sync refuses the stale writer — the lock serialized Bob ahead; no silent lost update");

        // Recover the ordinary way; because the edits were disjoint, both survive at the final head.
        ada.resolve(new PreferLocalPolicy());
        ada.push("ada resolves and pushes");
        require("Isaac Asimov (ed.)".equals(writer(ada, "w0").getName()), "Ada's rename survived the recovery");
        require("Foundation (sync ed.)".equals(book(ada, "b0").getTitle()), "Bob's synced retitle also survived — no lost update");
        say("20. Pessimistic sync — an at-head sync committed atomically under the lock; a stale writer was refused "
                + "(CONFLICT, no lost update), then resolved");

        ada.close();
        bob.close();
    }

    // ---- Scene 21: pessimistic sync UNDER A MERGE POLICY (atomic resolve-and-commit) ----------------------------

    /**
     * The policy-taking sync — the SDK extension scene 20 motivated. Scene 20 showed a stale {@code sync} <em>refused</em>
     * ({@code CONFLICT}), because the default {@code sync} takes no merge policy. {@code sync(message, policy)} threads a
     * {@link com.humanfactor.emf.repository.merge.HeadlessMergePolicy} through the locked update-then-commit: the merge
     * runs <em>inside</em> the server lock, so a non-aborting policy integrates the stale divergence and commits it in
     * one call — an <b>atomic resolve-and-commit</b> that optimistic {@code push} can only reach by retrying against a
     * moving head. It returns the new {@link SyncResult.Status#MERGED} outcome (distinct from a clean {@code SYNCED}).
     *
     * <p>Bob commits at head, leaving Ada stale with a <em>disjoint</em> pending edit. Where scene 20's Ada got
     * {@code CONFLICT}, here {@code ada.sync(msg, new PreferLocalPolicy())} returns {@code MERGED}: her rename and Bob's
     * retitle both land at one head, atomically, under the lock — a peer reads both. Finally the interactive-policy
     * guard is asserted: {@code sync} rejects an {@link InteractiveMergePolicy} (it would hold the fleet-wide lock across
     * user prompts) with an {@link IllegalArgumentException}.
     */
    private void syncWithMergePolicy(ServerConnection conn) {
        String proj = "sync-policy-library";
        EmfWorkspaceProject ada = EmfWorkspace.of(conn, "ada", java.time.Clock.systemUTC())
                .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed for policy sync");
        EmfWorkspaceProject bob = EmfWorkspace.of(conn, "bob", java.time.Clock.systemUTC())
                .checkout(proj, EXTLibraryPackage.eINSTANCE);

        // Bob commits at head, moving it; Ada is left stale with a disjoint pending edit.
        bob.edit(res -> book(res, "b0").setTitle("Foundation (policy ed.)"));
        bob.push("bob moves the head");
        ada.edit(res -> writer(res, "w0").setName("Isaac Asimov (merged)"));

        // The default sync would CONFLICT here (scene 20). With a policy, the merge runs under the lock and commits.
        SyncResult merged = ada.sync("ada syncs under a merge policy", new PreferLocalPolicy());
        require(merged.status() == SyncResult.Status.MERGED,
                "sync(policy) merged the stale divergence and committed atomically under the lock — MERGED, not CONFLICT");
        require(merged.isCommitted() && !merged.isConflict(), "a MERGED sync is a committed outcome");
        require("Isaac Asimov (merged)".equals(writer(ada, "w0").getName()), "Ada's rename committed");
        require("Foundation (policy ed.)".equals(book(ada, "b0").getTitle()),
                "Bob's retitle was integrated under the lock — both edits at one head");

        EmfWorkspaceProject peer = EmfWorkspace.of(conn, "carol", java.time.Clock.systemUTC())
                .checkout(proj, EXTLibraryPackage.eINSTANCE);
        require("Isaac Asimov (merged)".equals(writer(peer, "w0").getName())
                        && "Foundation (policy ed.)".equals(book(peer, "b0").getTitle()),
                "a peer reads both merged edits at head");
        peer.close();

        // The interactive-policy guard: sync refuses to hold the lock across user prompts.
        boolean rejected = false;
        try {
            ada.sync("ada tries an interactive policy",
                    new InteractiveMergePolicy(decision -> MergeChoice.ACCEPT_LOCAL));
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        require(rejected, "sync rejects an InteractiveMergePolicy — no user prompts under a held lock");
        say("21. Sync under a merge policy — a stale sync(PreferLocal) merged and committed atomically (MERGED); "
                + "interactive policies are refused under the lock");

        ada.close();
        bob.close();
    }

    private static Library libraryOfResource(XMIResource res) {
        return (Library) res.getContents().get(0);
    }

    // ---- Scene 15: declarative / custom conflict policy ---------------------------------------------------------

    /**
     * The declarative conflict-policy seams the tour otherwise leaves at their defaults. Scenes 5 and 14 resolve
     * with the built-in {@link PreferLocalPolicy}; that is a <em>resolution</em> policy (which side wins). This scene
     * shows the other two:
     *
     * <ul>
     *   <li><b>A per-feature <em>detection</em> policy changes what counts as a conflict.</b> Conflict detection is a
     *       neutral-operation concern, so this drives the {@link Merger} directly. Two clients each add a {@code Book}
     *       titled "Dune" to {@code Library.stock}. Under the built-in default the two additions coexist; under a
     *       {@link FeatureConflictPolicy} with a keyed-uniqueness rule on {@code stock.title} the duplicate is a
     *       <em>hard</em> conflict — same operations, same merge policy, only the per-feature policy differs.</li>
     *   <li><b>The per-feature policy can be derived from the metamodel</b> with no hand authoring:
     *       {@code mapper.conflictPolicy(EXTLibraryPackage.eINSTANCE)} reads the ecore's {@code ordered} flags
     *       ({@code Library.stock} unordered, {@code VideoCassette.cast} ordered). {@code RubricConflictPolicy.of(rubric)}
     *       is the JSON-schema-driven equivalent.</li>
     *   <li><b>The kit's project-scoped resolution-policy store.</b> {@link ConflictPolicyStore} holds a per-project
     *       {@link ConflictPolicy} override (ASK / KEEP_MINE / KEEP_THEIRS / LAST_WRITE_WINS); an automatic policy
     *       resolves without a prompt (the kit's {@code PolicyMerge} applies it over the offline sync gateway).</li>
     * </ul>
     */
    private void customConflictPolicy(ServerConnection conn) {
        String proj = "policy-library";
        EmfWorkspace.of(conn, "ada", java.time.Clock.systemUTC())
                .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed for policy").close();
        Project base = conn.checkout(proj).project();

        // Two concurrent additions of a same-titled Book to Library.stock (the neutral operations a type-safe
        // getStock().add(book) records).
        ModelElementId lib = ModelElementId.fromString("lib");
        List<AbstractOperation> incoming = List.of(addBookToStock(lib, "dune-a", "Dune"));
        List<AbstractOperation> local = List.of(addBookToStock(lib, "dune-b", "Dune"));

        // (a) Default per-feature policy: the two additions coexist — no conflict.
        Merger defaultMerger = new Merger(new ConflictDetector(new FineGrainedConflictStrategy()));
        require(!defaultMerger.merge(base, local, incoming, new AbortOnHardConflictPolicy()).isAborted(),
                "default policy: two same-title books coexist (no uniqueness rule)");

        // (a) Keyed-by-title policy: the duplicate title is now a hard conflict the merge aborts on.
        FeatureConflictPolicy keyed = FeatureConflictPolicy.builder().keyedBy("stock", "title").build();
        Merger keyedMerger = new Merger(new ConflictDetector(new FineGrainedConflictStrategy(keyed)));
        require(keyedMerger.merge(base, local, incoming, new AbortOnHardConflictPolicy()).isAborted(),
                "keyed-by-title policy: the duplicate title is a hard conflict");

        // (b) The per-feature policy derived straight from the Extended Library metamodel.
        FeatureConflictPolicy derived = mapper.conflictPolicy(EXTLibraryPackage.eINSTANCE);
        require(!derived.isOrdered("stock"), "the metamodel marks Library.stock unordered");
        require(derived.isOrdered("cast"), "the metamodel marks VideoCassette.cast ordered");

        // (c) The project-scoped resolution-policy store.
        ConflictPolicyStore store = new ConflictPolicyStore(ConflictPolicy.ASK);
        store.setPolicy(proj, ConflictPolicy.KEEP_MINE);
        require(store.hasOverride(proj) && store.policyFor(proj) == ConflictPolicy.KEEP_MINE,
                "the project carries a KEEP_MINE resolution override");
        require(ConflictPolicy.KEEP_MINE.automaticChoice().orElseThrow() == MergeChoice.ACCEPT_LOCAL,
                "KEEP_MINE resolves automatically to accept-local");
        say("15. Custom conflict policy — keyed-by-title detection flags a duplicate the default allows; a policy "
                + "derived from the metamodel; a KEEP_MINE resolution stored per project");
    }

    /** The neutral operations a type-safe {@code library.getStock().add(book)} of a titled Book records. */
    private static AbstractOperation addBookToStock(ModelElementId parent, String id, String title) {
        ModelElementId bookId = ModelElementId.fromString(id);
        ModelElement book = ModelElement.create(bookId, "Book");
        book.setAttribute("title", title);
        return new CompositeOperation(List.of(
                new CreateDeleteOperation(book, false),
                new MultiReferenceOperation(parent, "stock", true, 0, List.of(bookId))));
    }

    // ---- Scene 16: model validation before commit --------------------------------------------------------------

    /**
     * A conformance gate refusing an invalid commit before it reaches the server (ADR 0013). The neutral
     * {@link ModelValidator} runs over the {@code Project} a commit is about to send and returns {@link Violation}s;
     * {@link SynchronizationController#withPreCommitValidator} installs it so {@code commit} returns
     * {@link CommitResult#isInvalid()} (nothing sent) instead of committing. Here the rule is a domain invariant —
     * every {@code Book} must have a non-blank title — expressed over the neutral model; the kit's
     * {@code RubricValidator.of(rubric)} is the schema-driven validator that implements the same {@code ModelValidator}
     * seam. Validation is a kit/controller concern, not a handle verb, so the scene drops to the controller.
     */
    private void validationBeforeCommit(ServerConnection conn) {
        String proj = "validate-library";
        EmfWorkspace.of(conn, "ada", java.time.Clock.systemUTC())
                .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed for validation").close();

        CheckoutResult co = conn.checkout(proj);
        XMIResource resource = mapper.toResource(co.project(), EXTLibraryPackage.eINSTANCE,
                mapper.newResourceSet(EXTLibraryPackage.eINSTANCE), URI.createURI("validate.xmi"));
        ProjectSpace space = new ProjectSpace(proj, new EmfProject(resource, EXTLibraryPackage.eINSTANCE), co.version());
        new NotificationChangeRecorder(resource).install(space);

        ModelValidator everyBookHasATitle = project -> {
            List<Violation> violations = new ArrayList<>();
            for (ModelElementId id : project.elementIds()) {
                ModelElement element = project.element(id);
                if (element != null && "Book".equals(element.type())) {
                    Object title = element.getAttribute("title");
                    if (title == null || title.toString().isBlank()) {
                        violations.add(Violation.feature("blank-title", id.value(), "title",
                                "a Book must have a non-blank title"));
                    }
                }
            }
            return violations;
        };
        SynchronizationController controller =
                new SynchronizationController(conn.endpoint(), space).withPreCommitValidator(everyBookHasATitle);

        // Blank the seeded book's title (type-safe) — the model now violates the rule.
        ((Book) resource.getEObject("b0")).setTitle("");
        CommitResult rejected = controller.commit(new LogMessage("ada", Instant.now(), "blank the title"));
        require(rejected.isInvalid(), "the pre-commit gate refused the invalid commit");
        require(rejected.violations().size() == 1 && "blank-title".equals(rejected.violations().get(0).code()),
                "the refusal names the blank-title Violation");

        // Fix it and the same commit path goes through.
        ((Book) resource.getEObject("b0")).setTitle("Foundation (validated)");
        require(controller.commit(new LogMessage("ada", Instant.now(), "valid title")).isCommitted(),
                "with a valid title the commit is accepted");

        XMIResource peer = mapper.toResource(conn.checkout(proj).project(), EXTLibraryPackage.eINSTANCE,
                mapper.newResourceSet(EXTLibraryPackage.eINSTANCE), URI.createURI("validate-peer.xmi"));
        require("Foundation (validated)".equals(((Book) peer.getEObject("b0")).getTitle()),
                "a peer reads only the validated title at head");
        say("16. Validation before commit — a ModelValidator rule refused the blank-title commit with a Violation; "
                + "the fixed commit went through");
    }

    // ---- Scene 17: file / attachment conflict ------------------------------------------------------------------

    /**
     * A file conflict — two clients replace the same attachment — resolved choose-side. A File node's {@code blobHash}
     * is a plain attribute, so a same-file replace is an ordinary attribute conflict on the model-merge path; the kit's
     * {@link FileConflicts#detect} recognises it as a two-sided blob collision and {@link FileConflictRenderer} renders
     * the inbox row as a choose-side <em>file</em> row (name + both content hashes) rather than raw op text. This
     * extends scene 8 (attach/open) into a conflict, and reuses scene 14's choose-side flow — a kit concern, not a
     * handle verb.
     */
    private void fileConflict(LocalServer server) {
        String proj = "fileconflict-library";
        RepositoryHttpClient adaClient = server.login("ada", "pw");
        EmfWorkspace.of(ServerConnection.http(adaClient), "ada", java.time.Clock.systemUTC())
                .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed for file conflict").close();

        // Ada attaches a cover image and commits it.
        CheckoutResult coA = adaClient.checkout(proj, Branch.DEFAULT);
        ProjectSpace adaSpace = new ProjectSpace(proj, coA.project(), coA.version());
        BlobService adaFiles = new BlobService(new ProjectSpaceFileNodeStore(adaSpace), new HttpBlobTransport(adaClient));
        adaFiles.attach("/", "cover.png", "original-bytes".getBytes(StandardCharsets.UTF_8), "image/png");
        adaFiles.uploadPending();
        new ControllerSyncGateway(adaClient, adaSpace).commit(new LogMessage("ada", Instant.now(), "attach cover"));

        // Bob checks out the version that has the cover.
        RepositoryHttpClient bobClient = server.login("ada", "pw");
        CheckoutResult coB = bobClient.checkout(proj, Branch.DEFAULT);
        ProjectSpace bobSpace = new ProjectSpace(proj, coB.project(), coB.version());
        BlobService bobFiles = new BlobService(new ProjectSpaceFileNodeStore(bobSpace), new HttpBlobTransport(bobClient));

        // Both repoint the same file at different bytes; Ada commits first.
        byte[] adaBytes = "ada-version".getBytes(StandardCharsets.UTF_8);
        adaFiles.replace(adaFiles.list("/").get(0), adaBytes);
        adaFiles.uploadPending();
        new ControllerSyncGateway(adaClient, adaSpace).commit(new LogMessage("ada", Instant.now(), "ada's cover"));

        byte[] bobBytes = "bob-version".getBytes(StandardCharsets.UTF_8);
        bobFiles.replace(bobFiles.list("/").get(0), bobBytes);
        bobFiles.uploadPending(); // Bob's chosen bytes must be on the server before he resolves keep-mine

        // Bob's update collides on the same file's blobHash.
        ControllerSyncGateway bobGateway = new ControllerSyncGateway(bobClient, bobSpace);
        require(bobGateway.update().status() == UpdateResult.Status.CONFLICT, "the same-file replace is a conflict");

        // The inbox recognises the collision as a choose-side file row (name + differing content hashes).
        ConflictInbox inbox = bobGateway.conflicts();
        FileConflict conflict = FileConflicts.detect(inbox.decisions().get(0), bobSpace.project()).orElseThrow();
        require("cover.png".equals(conflict.name()) && conflict.differs(),
                "the conflict is recognised as a file replace with differing content hashes");

        // Bob keeps his side and resolves.
        MergeSession session = new MergeSession(inbox, new FileConflictRenderer(bobSpace.project()));
        session.resolve(0, MergeChoice.ACCEPT_LOCAL);
        require(bobGateway.resolveWith(session.prompt()).status() == UpdateResult.Status.MERGED,
                "choose-side resolved the file merge");
        require(Arrays.equals(bobBytes, bobFiles.open(bobFiles.list("/").get(0))),
                "keep-mine left Bob's chosen bytes at the file node");
        say("17. File conflict — two clients replaced the same cover; the inbox rendered a choose-side file row, "
                + "Bob kept his bytes (a blobHash attribute conflict resolved per file)");
    }

    // ---- Scene 18: version diffing & diagnostics ---------------------------------------------------------------

    /**
     * Diffing two versions and inspecting the change package — the read-side complement to scene 9's history list.
     * {@link HttpHistoryGateway#changesBetween} returns the operations that carried one version to another;
     * {@link ChangePackageInspector} turns them into per-element semantic labels and leaf/composite counts; and a
     * {@link DiagnosticsRecorder} wraps an SDK call in a timed, W3C-trace-scoped span for a bug report. All three are
     * kit/diagnostics concerns; the edits stay type-safe through the EMF handle.
     */
    private void versionDiffAndDiagnostics(LocalServer server) {
        String proj = "diff-library";
        RepositoryHttpClient adaClient = server.login("ada", "pw");
        EmfWorkspaceProject ada = EmfWorkspace.of(ServerConnection.http(adaClient), "ada", java.time.Clock.systemUTC())
                .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed for diff");
        VersionId original = ada.baseVersion();

        // A diagnostics recorder wraps one SDK call in a timed, traced span.
        DiagnosticsRecorder diagnostics = new DiagnosticsRecorder();
        ada.edit(res -> book(res, "b0").setTitle("Foundation (revised)"));
        diagnostics.around("push", proj, () -> ada.push("revise the title"), version -> "COMMITTED");
        ada.edit(res -> book(res, "b0").setPages(999));
        ada.push("bump the page count");

        // Diff v0 → head: the operations that span the two commits since the seed.
        HttpHistoryGateway history = new HttpHistoryGateway(adaClient);
        VersionId head = history.headOf(proj, Branch.DEFAULT);
        List<AbstractOperation> between = history.changesBetween(proj, original, head);
        require(!between.isEmpty(), "changesBetween spans the two commits since the seed");

        // Inspect the change package: one semantic label per top-level change, plus leaf/composite counts.
        ChangePackageInspector inspector = new ChangePackageInspector();
        List<String> labels = inspector.semantic(between);
        require(inspector.overallCount(between) >= 2 && labels.size() == inspector.compositeCount(between),
                "the inspector counts the leaf changes and labels each top-level change");

        // Read the diagnostics trace back.
        require(diagnostics.entries().size() == 1, "one diagnostics span was recorded");
        TraceEntry span = diagnostics.entries().get(0);
        require("push".equals(span.op()) && "COMMITTED".equals(span.status()) && !span.error()
                        && span.traceId().matches("[0-9a-f]{32}"),
                "the span carries the op, status, and a W3C trace id");
        say("18. Version diff & diagnostics — diffed v0→head (" + between.size() + " ops), inspected "
                + inspector.overallCount(between) + " leaf changes, recorded a traced push span");
        ada.close();
    }

    // ---- Scene 19: realtime admission control ------------------------------------------------------------------

    /**
     * Admission control over live auto-update. Scene 6 applies a remote change the instant it arrives; a real editor
     * must not let a live update clobber a half-finished local edit. An {@link com.humanfactor.emf.repository.clientkit.realtime.UpdateAdmission}
     * policy gates the {@link AutoUpdater}: {@link DeferWhileDirtyGuard} holds the update while the workspace is dirty
     * and {@link AutoUpdater#retryDeferred()} applies it once clean. Bob keeps a recorder-backed write-through
     * workspace (bracketed with {@code suspend()}/{@code resume()} around the applied span, so it doesn't echo).
     */
    private void admissionControl(LocalServer server) {
        String proj = "admission-library";
        RepositoryHttpClient adaClient = server.login("ada", "pw");
        EmfWorkspaceProject ada = EmfWorkspace.of(ServerConnection.http(adaClient), "ada", java.time.Clock.systemUTC())
                .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed for admission");

        RepositoryHttpClient bobClient = server.login("ada", "pw");
        CheckoutResult co = bobClient.checkout(proj, Branch.DEFAULT);
        ResourceSet rs = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource bobResource = mapper.toResource(co.project(), EXTLibraryPackage.eINSTANCE, rs,
                URI.createURI("admission-bob.xmi"));
        ProjectSpace bobSpace = new ProjectSpace(proj, new EmfProject(bobResource, EXTLibraryPackage.eINSTANCE), co.version());
        NotificationChangeRecorder recorder = new NotificationChangeRecorder(bobResource);
        recorder.install(bobSpace);
        ControllerSyncGateway bobGateway = new ControllerSyncGateway(bobClient, bobSpace);

        // Bob starts a local edit and leaves it uncommitted — the workspace is dirty.
        ((Library) bobResource.getContents().get(0)).setName("Bob's Working Copy");
        require(bobSpace.hasPendingOperations(), "Bob has an uncommitted local edit");

        AutoUpdater updater = new AutoUpdater(proj, Branch.DEFAULT, bobGateway, new SseCommitNotifier(bobClient))
                .withAdmission(new DeferWhileDirtyGuard(), EditActivity.NONE);
        try (RemoteChangeWatch watch = new RemoteChangeWatch(updater)) {
            AtomicReference<AutoUpdateEvent> lastEvent = new AtomicReference<>();
            watch.onRemoteChange(lastEvent::set);
            watch.start();

            // Ada commits a disjoint change over HTTP; Bob hears it over SSE but the gate holds it back.
            ada.edit(res -> book(res, "b0").setTitle("Foundation (pushed while Bob edits)"));
            ada.push("ada commits while Bob is mid-edit");

            require(awaitCondition(updater::hasDeferredUpdate, 15_000), "the live update was deferred while dirty");
            require(lastEvent.get() != null && lastEvent.get().isDeferred() && !lastEvent.get().wasApplied(),
                    "the deferred event applied nothing");
            require("Foundation".equals(((Book) bobResource.getEObject("b0")).getTitle()),
                    "Bob's replica still shows the old title — nothing was clobbered mid-edit");

            // Bob discards his uncommitted edit; the workspace goes clean and the held update is retried. The
            // recorder is suspended around both the revert and the applied span, so neither echoes back into pending.
            recorder.suspend();
            bobSpace.revert();
            updater.retryDeferred();
            recorder.resume();
            require(!bobSpace.hasPendingOperations(), "Bob's workspace is clean after discarding his edit");
            require(!updater.hasDeferredUpdate(), "the held update was retried once clean");
            require("Foundation (pushed while Bob edits)".equals(((Book) bobResource.getEObject("b0")).getTitle()),
                    "the deferred remote change applied after Bob committed");
        }
        say("19. Admission control — a DeferWhileDirty gate held a live update while Bob's edit was dirty, then "
                + "applied it once he cleared the edit (no clobbering mid-edit)");
        ada.close();
    }

    private static long distinctUsers(List<Presence> snapshot) {
        return snapshot.stream().map(Presence::username).distinct().count();
    }

    private static boolean awaitCondition(BooleanSupplier condition, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return condition.getAsBoolean();
    }

    // ---- Scene 22: repository administration (list / details / delete) ------------------------------------------

    /**
     * Repository administration over the secured HTTP port: enumerate a server's projects, read a project's
     * {@link RemoteProjectDetails}, and delete one. This is the kit's {@link HttpRepositoryGateway} (not a handle
     * verb) — it pairs each project id with its head, and details carry head author/message, branch list, and the ACL
     * grants. The {@code SessionId} argument exists for interface symmetry; the logged-in client carries the real
     * session. Delete is guarded twice: the confirmation string must equal the project id, and the caller must hold
     * ADMINISTER (be the owner).
     */
    private void repositoryAdmin(LocalServer server) {
        RepositoryHttpClient adaClient = server.login("ada", "pw");
        HttpRepositoryGateway admin = new HttpRepositoryGateway(adaClient);
        SessionId session = new SessionId(adaClient.sessionId()); // ignored by the gateway; the client holds the session

        // Ada owns two projects.
        EmfWorkspace.of(ServerConnection.http(adaClient), "ada", java.time.Clock.systemUTC())
                .share("admin-alpha", buildSeed(), EXTLibraryPackage.eINSTANCE, "seed alpha").close();
        EmfWorkspace.of(ServerConnection.http(adaClient), "ada", java.time.Clock.systemUTC())
                .share("admin-beta", buildSeed(), EXTLibraryPackage.eINSTANCE, "seed beta").close();

        // List: both projects are present, each paired with its head version.
        List<RemoteProject> projects = admin.listProjects(session);
        require(projects.stream().anyMatch(p -> p.projectId().equals("admin-alpha"))
                        && projects.stream().anyMatch(p -> p.projectId().equals("admin-beta")),
                "listProjects enumerates both of Ada's projects");
        require(projects.stream().allMatch(p -> p.head() != null), "each listed project carries its head version");

        // Details: head author/message, branch list, and ACL grants for one project.
        RemoteProjectDetails details = admin.details(session, "admin-alpha");
        require("seed alpha".equals(details.headMessage()), "details carry the head commit message");
        require(details.branchCount() >= 1 && details.roleOf("ada") == Role.ADMIN,
                "details carry the branch list and the owner's ADMIN grant");

        // Delete is guarded: a wrong confirmation is refused; the right one (the project id) succeeds.
        boolean wrongConfirmationRefused = false;
        try {
            admin.deleteProject(session, "admin-beta", "not-the-id");
        } catch (RuntimeException expected) {
            wrongConfirmationRefused = true;
        }
        require(wrongConfirmationRefused, "delete refuses a confirmation that is not the project id");
        admin.deleteProject(session, "admin-beta", "admin-beta"); // confirmation == project id
        require(admin.listProjects(session).stream().noneMatch(p -> p.projectId().equals("admin-beta")),
                "the deleted project is gone; admin-alpha remains");
        say("22. Repository admin — listed 2 projects, read details (author/branches/grants), deleted one (guarded)");
    }

    // ---- Scene 23: local-server adopt / reaper / orphan recovery ------------------------------------------------

    /**
     * Crash recovery of an orphaned embedded server — the reconciliation the desktop app runs at startup. The
     * decision is a pure kit function, {@link OrphanPolicy#decide}, over a persisted {@link LocalServerRecord}: a
     * live, identity-confirmed, <em>ephemeral</em> orphan is <b>REAP</b>ed (killed, record cleared); a dead pid is
     * <b>STALE</b> (record cleared, nothing to kill); a live, confirmed, <em>persistent</em> server is <b>ADOPT</b>ed
     * — taken over in place via {@link LocalServerController#adopt} without relaunching. The production
     * {@code LocalServerReaper} lives in the Eclipse RCP app (off this JDK-only classpath), but its whole decision and
     * adoption delegate to these kit types, so the scene reproduces it faithfully with a real child process and
     * {@link ProcessHandle}.
     */
    private void localServerAdoptAndReap(LocalServer parent) {
        Path recordPath;
        try {
            recordPath = java.nio.file.Files.createTempDirectory("vellum-orphan").resolve("vellum-local-server.pid");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot create the orphan record dir", e);
        }
        LocalServerRegistry registry = new LocalServerRegistry(recordPath);

        // A real orphaned child process, recorded as an EPHEMERAL local server.
        Process orphan = launchSleeper();
        try {
            long pid = orphan.pid();
            registry.write(new LocalServerRecord(pid, 7071, 7072,
                    java.net.URI.create("http://localhost:7071"), "tok-ephemeral", System.currentTimeMillis(), false));
            LocalServerRecord read = registry.read().orElseThrow();
            require(read.pid() == pid && !read.persistent(), "the run-record round-trips through the registry");

            boolean alive = ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
            require(alive, "the recorded orphan process is alive");
            require(OrphanPolicy.decide(read, alive, true) == OrphanPolicy.Action.REAP,
                    "a live, confirmed, ephemeral orphan is REAPed");

            // Enact the reap: kill the process and clear the record.
            orphan.destroy();
            require(orphan.waitFor(15, java.util.concurrent.TimeUnit.SECONDS), "the orphan exited when reaped");
            registry.delete();
            require(!orphan.isAlive() && registry.read().isEmpty(),
                    "the orphan was reaped and its run-record cleared");

            // The now-dead pid decides STALE (cleared without killing anything).
            require(OrphanPolicy.decide(read, ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false), false)
                    == OrphanPolicy.Action.STALE, "a dead pid is STALE");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted reaping the orphan", e);
        } finally {
            orphan.destroy();
        }

        // ADOPT: a live, confirmed, PERSISTENT server is taken over in place, not killed. Stand up a real one.
        try (LocalServer live = LocalServer.inMemory().withUser("ada", "pw").start()) {
            LocalServerRecord persistent = new LocalServerRecord(ProcessHandle.current().pid(), live.port(),
                    live.port(), live.uri(), "tok-persistent", System.currentTimeMillis(), true);
            require(OrphanPolicy.decide(persistent, true, true) == OrphanPolicy.Action.ADOPT,
                    "a live, confirmed, persistent server is ADOPTed, not reaped");

            ServerHandle handle = new ServerHandle() {
                @Override public java.net.URI baseUri() { return live.uri(); }
                @Override public boolean isAlive() { return true; }
                @Override public java.util.OptionalLong pid() {
                    return java.util.OptionalLong.of(ProcessHandle.current().pid());
                }
                @Override public void stop() { live.close(); }
            };
            LocalServerController controller = new LocalServerController(
                    config -> { throw new IllegalStateException("adopt takes over a live server; it never launches"); },
                    uri -> true);
            controller.adopt(handle, new ServerInfo("local", "localhost", live.port(), Protocol.IN_PROCESS, ""));
            require(controller.state() == ServerState.RUNNING && controller.serverInfo().isPresent(),
                    "the controller adopted the live server into RUNNING without relaunching");
            controller.stop();
            require(!controller.state().isActive(), "stop released the adopted server");
        }
        say("23. Local-server adopt/reaper — a live ephemeral orphan REAPed (record cleared), a dead pid STALE, "
                + "a persistent server ADOPTed in place then released");
    }

    // ---- Scene 24: directory / naming hierarchy within a project ------------------------------------------------

    /**
     * The reserved directory-like structure over the neutral graph (spec §6/§12). Folders, models, and files are
     * ordinary versioned operations in the same pending log as any domain edit, so a directory tree commits through
     * the same {@code push}. This is a <em>neutral</em>-handle facility: {@link WorkspaceProject#dir()} →
     * {@link DirectoryFacade}; the type-safe EMF handle has no {@code dir()}, so the sample drives it through the
     * in-process {@link WorkspaceSdk} the {@link LocalServer} opens. The tree cross-references the seeded Library
     * element as a {@code Model} node's domain root, so structure and domain live in one committed project.
     */
    private void directoryHierarchy(LocalServer server) {
        Path root;
        try {
            root = java.nio.file.Files.createTempDirectory("vellum-dir-ws");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot create the workspace root", e);
        }
        WorkspaceSdk sdk = server.openWorkspace(root);
        WorkspaceProject project = sdk.shareProject(LocalServer.SERVER_ID, "dir-library", "lib-a", buildSeed());

        DirectoryFacade dir = project.dir();
        dir.createFolder("", "Fiction");
        dir.createFolder("Fiction", "Classics");
        ModelElementId model = dir.createModel("Fiction/Classics", "Foundation",
                ModelElementId.fromString("lib")); // the seeded Library element is the model's domain root
        project.push("add a Fiction/Classics directory tree");

        // Read the tree back through a fresh facade over the committed project.
        DirectoryFacade back = project.dir();
        require(back.resolve("Fiction/Classics/Foundation").equals(model),
                "the model node resolves by its path after commit");
        require("Fiction/Classics/Foundation".equals(back.pathOf(model)), "path round-trips from the id");
        List<DirNode> underFiction = back.list("Fiction");
        require(underFiction.size() == 1 && "Classics".equals(underFiction.get(0).name()),
                "Fiction contains exactly the Classics folder");
        require(back.list("Fiction/Classics").stream().anyMatch(n -> n.name().equals("Foundation")),
                "the Foundation model node is under Fiction/Classics");
        say("24. Directory hierarchy — built Fiction/Classics/Foundation over the neutral graph, committed, read back");
    }

    // ---- Scene 25: history & workspace export / import bundles ---------------------------------------------------

    /**
     * Two offline exchange mechanisms. A <b>workspace bundle</b> ({@link WorkspaceSdk#export} →
     * {@link WorkspaceSdk#importBundle}) seals a whole workspace — server registrations + each project's snapshot and
     * pending log — into one digest-sealed file that re-materializes with no server contact; a mismatched digest is
     * rejected with a {@link BundleIntegrityException}. A <b>history bundle</b>
     * ({@code RepositoryService.exportHistory} / {@code importHistory}) moves one project's full version graph
     * server-to-server; it is the unsecured service seam ({@link LocalServer#service()}), so the sample calls it
     * directly. Both are kit/service-level, not handle verbs.
     */
    private void exportImportBundles(LocalServer server) {
        // (a) Workspace bundle: export → import into a fresh root with digest verification, offline.
        Path source, dest;
        try {
            source = java.nio.file.Files.createTempDirectory("vellum-ws-src");
            dest = java.nio.file.Files.createTempDirectory("vellum-ws-dst");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot create workspace roots", e);
        }
        WorkspaceSdk src = server.openWorkspace(source);
        src.shareProject(LocalServer.SERVER_ID, "bundle-library", "lib", buildSeed());
        Path bundle = source.resolve("workspace.bundle");
        WorkspaceExport export = src.export(bundle);
        require(export.digest().length() == 64, "the export is sealed with a SHA-256 digest");

        ConnectionProvider provider = (id, session) -> InProcessServerConnection.of(server.service());
        WorkspaceSdk restored = WorkspaceSdk.importBundle(bundle, dest,
                export.digest().getBytes(java.nio.charset.StandardCharsets.UTF_8), provider);
        require(restored.list().size() == 1, "the reopened workspace carries the one project, offline");

        // A wrong expected digest is rejected before anything is reconstituted.
        Path dest2;
        try {
            dest2 = java.nio.file.Files.createTempDirectory("vellum-ws-bad");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot create the bad-import root", e);
        }
        boolean digestRejected = false;
        try {
            WorkspaceSdk.importBundle(bundle, dest2, "0".repeat(64).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    provider);
        } catch (BundleIntegrityException expected) {
            digestRejected = true;
        }
        require(digestRejected, "a mismatched expected digest is rejected with BundleIntegrityException");

        // (b) History bundle: export one project's version graph and re-import it under a new id on the same node.
        byte[] history = server.service().exportHistory("bundle-library");
        server.service().importHistory("bundle-library-copy", history);
        require(server.service().checkout("bundle-library-copy").project().element(
                        ModelElementId.fromString("b0")) != null,
                "the imported history copy carries the seeded book at head");
        boolean reimportRejected = false;
        try {
            server.service().importHistory("bundle-library-copy", history); // id already exists
        } catch (RuntimeException expected) {
            reimportRejected = true;
        }
        require(reimportRejected, "re-importing over an existing project id is refused");
        say("25. Export/import — a digest-sealed workspace bundle reopened offline (bad digest rejected); "
                + "a project's history exported and re-imported under a new id");
    }

    // ---- Scene 26: metamodel catalog (publish / fetch) ----------------------------------------------------------

    /**
     * The server-side metamodel catalog: publish the Extended Library {@code .ecore} under its namespace URI and fetch
     * it back verbatim on another client. The catalog is a content-addressed, server-wide store keyed by nsURI —
     * {@code publishMetamodel} returns the bytes' SHA-256 hash (the catalog id) and is idempotent; any authenticated
     * user may read. There is also a per-project variant ({@code uploadMetamodel} / {@code downloadMetamodel}, gated
     * ADMINISTER / READ). This is the kit's {@link HttpRepositoryGateway} over the HTTP port; the server stores the
     * bytes opaquely, so the sample publishes the raw {@code extlibrary.ecore} classpath resource.
     */
    private void metamodelCatalog(LocalServer server) {
        byte[] ecore;
        try (java.io.InputStream in = getClass().getResourceAsStream("/model/extlibrary.ecore")) {
            require(in != null, "the extlibrary.ecore resource is on the classpath");
            ecore = in.readAllBytes();
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot read extlibrary.ecore", e);
        }
        String nsUri = EXTLibraryPackage.eNS_URI; // http:///org/eclipse/emf/examples/library/extlibrary.ecore/1.0.0

        // Ada publishes to the server-wide catalog; the return is the content hash (catalog id).
        RepositoryHttpClient adaClient = server.login("ada", "pw");
        HttpRepositoryGateway ada = new HttpRepositoryGateway(adaClient);
        SessionId adaSession = new SessionId(adaClient.sessionId());
        String catalogId = ada.publishMetamodel(adaSession, nsUri, ecore);
        require(catalogId.length() == 64, "publish returns the ecore's SHA-256 content hash as the catalog id");
        require(catalogId.equals(ada.publishMetamodel(adaSession, nsUri, ecore)),
                "publishing is idempotent — the same bytes hash to the same catalog id");

        // Bob — a different authenticated user — fetches the exact bytes back.
        RepositoryHttpClient bobClient = server.login("ada", "pw");
        HttpRepositoryGateway bob = new HttpRepositoryGateway(bobClient);
        byte[] fetched = bob.fetchCatalogMetamodel(new SessionId(bobClient.sessionId()), nsUri);
        require(Arrays.equals(ecore, fetched), "fetchCatalogMetamodel returns the published ecore verbatim");

        // The per-project variant: attach the metamodel to a project Ada owns (ADMINISTER), read it back (READ).
        EmfWorkspace.of(ServerConnection.http(adaClient), "ada", java.time.Clock.systemUTC())
                .share("catalog-library", buildSeed(), EXTLibraryPackage.eINSTANCE, "seed for catalog").close();
        ada.uploadMetamodel(adaSession, "catalog-library", ecore);
        require(Arrays.equals(ecore, ada.downloadMetamodel(adaSession, "catalog-library")),
                "the per-project metamodel round-trips (upload ADMINISTER, download READ)");
        say("26. Metamodel catalog — published extlibrary.ecore (hash " + catalogId.substring(0, 12)
                + "…), fetched verbatim by a peer; per-project attach round-tripped");
    }

    /** A child JVM that stays alive until reaped (self-terminating after 2 min as a backstop) — scene 23's orphan. */
    private static Process launchSleeper() {
        String javaExe = System.getProperty("java.home") + java.io.File.separator + "bin"
                + java.io.File.separator + "java";
        String classpath = System.getProperty("java.class.path");
        try {
            return new ProcessBuilder(javaExe, "-cp", classpath, OrphanSleeperMain.class.getName())
                    .redirectErrorStream(true).start();
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot launch the orphan sleeper child", e);
        }
    }

    // ---- Scene 27: multi-server workspace & session persistence -------------------------------------------------

    /**
     * One workspace spanning two servers, plus the honest state of "remember me". A single {@link WorkspaceSdk} is
     * opened over a <em>dispatching</em> {@link ConnectionProvider} keyed by {@code server.id()}, so
     * {@code shareProject("alpha", …)} and {@code shareProject("beta", …)} reach two different in-process servers;
     * reopening the workspace restores both server registrations and both project handles <em>offline</em> from the
     * on-disk registry, no re-share.
     *
     * <p>Session persistence is the truthful edge. The SDK's {@code login(…, remember)} boolean is a <b>documented
     * no-op</b> in the headless SDK — the session token is held in memory only and never written (spec §13.2), so a
     * reopened workspace restores project handles but not an authenticated session. The real "remember me" mechanism
     * is a {@link CredentialStore} that seals the <em>secret</em> at rest (only ciphertext hits disk) and
     * re-authenticates on reopen — demonstrated here with the AES-GCM {@link EncryptedFileCredentialStore}, the same
     * seam the Eclipse workbench wires to its "remember password" preference.
     */
    private void multiServerAndPersistence() {
        Path root;
        try {
            root = java.nio.file.Files.createTempDirectory("vellum-multi-ws");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot create the workspace root", e);
        }
        try (LocalServer alpha = LocalServer.inMemory().withUser("ada", "pw").start();
             LocalServer beta = LocalServer.inMemory().withUser("ada", "pw").start()) {
            Map<String, LocalServer> byId = Map.of("alpha", alpha, "beta", beta);
            ConnectionProvider provider = (info, session) ->
                    InProcessServerConnection.of(byId.get(info.id()).service());

            WorkspaceSdk sdk = WorkspaceSdk.open(root, provider);
            sdk.addServer("alpha", "localhost", alpha.port(), Protocol.IN_PROCESS, "");
            sdk.addServer("beta", "localhost", beta.port(), Protocol.IN_PROCESS, "");
            sdk.shareProject("alpha", "library-a", "lib-a", buildSeed());
            sdk.shareProject("beta", "library-b", "lib-b", buildSeed());
            require(sdk.servers().size() == 2, "one workspace registers two servers");
            require(sdk.list().size() == 2, "a project is shared on each server, in the one workspace");
            sdk.close();

            // Reopen: the registry (servers + project handles) is restored offline — no re-share, no server round-trip.
            WorkspaceSdk reopened = WorkspaceSdk.open(root, provider);
            require(reopened.servers().size() == 2 && reopened.list().size() == 2,
                    "reopening restored both servers and both project handles offline");
            reopened.close();
        }

        // "Remember me", done honestly: seal the secret at rest, reopen the store, re-authenticate a fresh client.
        try (LocalServer secured = LocalServer.inMemory().withUser("ada", "s3cr3t-passphrase").start()) {
            Path credDir = java.nio.file.Files.createTempDirectory("vellum-cred");
            javax.crypto.KeyGenerator keygen = javax.crypto.KeyGenerator.getInstance("AES");
            keygen.init(128);
            javax.crypto.SecretKey masterKey = keygen.generateKey(); // in production this lives in the OS keychain
            PayloadCipher cipher = new AesGcmPayloadCipher(masterKey);

            new EncryptedFileCredentialStore(credDir, cipher)
                    .store("secured", "ada", new Secret("s3cr3t-passphrase".toCharArray()));

            // A fresh store over the same sealed directory + keychain-held key restores the secret; no re-prompt.
            CredentialStore reopenedStore = new EncryptedFileCredentialStore(credDir, cipher);
            char[] remembered = reopenedStore.load("secured", "ada").orElseThrow().value();
            RepositoryHttpClient client = secured.login("ada", new String(remembered));
            require(client.listProjects() != null,
                    "the remembered secret re-authenticated a fresh client without a password prompt");
            java.util.Arrays.fill(remembered, '\0'); // scrub the recovered secret
        } catch (java.security.GeneralSecurityException | java.io.IOException e) {
            throw new IllegalStateException("credential-store round-trip failed", e);
        }
        say("27. Multi-server & persistence — one workspace over two servers, reopened offline; a sealed credential "
                + "store re-authenticated on reopen (the SDK's own remember flag persists no token)");
    }

    // ---- Scene 28: presence richness (per-element, character cursors, speculative shadow) ------------------------

    /**
     * Presence beyond "also here" — the same Jetty WebSocket channel scene 10 uses, but exercising the richness that
     * rides inside its one opaque pointer. <b>Per-element granularity:</b> Ada and Bob announce <em>different</em>
     * elements, and a {@link PresenceRegistry} answers {@code peersAt(element)} per node. <b>Character cursors:</b> a
     * caret offset is encoded into the pointer by {@link PresenceLocation#caret} / {@code toPointer()} and read back
     * through {@code cursorsAt(element)} → {@link PresenceCursor} — no new wire, no new channel method, just a richer
     * pointer that survives the round trip. <b>{@link SpeculativeShadow}:</b> the L3 overlay of a peer's uncommitted
     * ops; today it is a standalone in-memory lifecycle (it binds to a future bidirectional frontier the commit-only
     * SSE/WebSocket does not yet provide), so the scene drives it by hand and says so.
     */
    private void presenceRichness() {
        try (LocalServer presenceServer =
                     LocalServer.inMemory().withUser("ada", "pw").withUser("bob", "pw").withPresence().start()) {
            String proj = "presence-rich-library";
            RepositoryHttpClient adaClient = presenceServer.login("ada", "pw");
            EmfWorkspace.of(ServerConnection.http(adaClient), "ada", java.time.Clock.systemUTC())
                    .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed for rich presence").close();
            adaClient.grantRole(proj, "bob", Role.READER);
            RepositoryHttpClient bobClient = presenceServer.login("bob", "pw");

            ModelElementId chapter = ModelElementId.fromString("chapter-1"); // Ada edits here, with a caret
            ModelElementId preface = ModelElementId.fromString("preface");   // Bob edits a different element
            PresenceRegistry adaView = new PresenceRegistry();
            PresenceRegistry bobView = new PresenceRegistry();
            try (PresenceChannel ada =
                         new WebSocketPresenceTransport(adaClient).open(proj, peers -> adaView.replace(proj, peers));
                 PresenceChannel bob =
                         new WebSocketPresenceTransport(bobClient).open(proj, peers -> bobView.replace(proj, peers))) {
                // Re-announce each poll (beat the subscription race): Ada carries a caret at offset 42 on chapter-1.
                require(awaitCondition(() -> {
                    ada.announce(PresenceLocation.caret(chapter, 42).toPointer());
                    bob.announce(preface);
                    return adaView.presentIn(proj).size() == 2 && bobView.presentIn(proj).size() == 2
                            && !bobView.cursorsAt(proj, chapter).isEmpty();
                }, 20_000), "both peers present; Bob's registry carries Ada's caret on chapter-1");

                // Per-element granularity: each peer is queryable by the element they occupy.
                require(bobView.peersAt(proj, chapter).stream().anyMatch(p -> p.username().equals("ada"))
                                && bobView.peersAt(proj, chapter).stream().noneMatch(p -> p.username().equals("bob")),
                        "peersAt(chapter-1) returns Ada, not Bob — per-element granularity");
                require(adaView.peersAt(proj, preface).stream().anyMatch(p -> p.username().equals("bob")),
                        "Ada sees Bob on the preface element, a different node");

                // Character-level cursor: Bob reads Ada's caret offset off the same opaque pointer.
                List<PresenceCursor> carets = bobView.cursorsAt(proj, chapter);
                require(carets.size() == 1 && "ada".equals(carets.get(0).username())
                                && carets.get(0).location().caret() == 42,
                        "Bob reads Ada's character cursor (caret offset 42) on chapter-1");
            }
        }

        // SpeculativeShadow — the uncommitted-edit overlay, driven by hand (not yet fed by the presence WebSocket).
        SpeculativeShadow shadow = new SpeculativeShadow();
        require(shadow.state() == SpeculativeShadow.State.EMPTY, "a fresh shadow is EMPTY");
        shadow.apply(previewOp("b0"));
        shadow.apply(previewOp("b0"));
        require(shadow.state() == SpeculativeShadow.State.SPECULATING && shadow.preview().size() == 2,
                "two speculative ops overlay the model while the peer is still typing");
        shadow.reconcileOnCommit(List.of(previewOp("b0")));
        require(shadow.state() == SpeculativeShadow.State.RECONCILED && shadow.preview().size() == 1,
                "on the peer's commit the speculative overlay is replaced by the authoritative op");
        say("28. Presence richness — per-element peersAt, a character caret (offset 42) read across the socket, "
                + "and a SpeculativeShadow overlay reconciled on commit");
    }

    /** A throwaway no-op operation for scene 28's speculative overlay (held, never applied to a real project). */
    private static AbstractOperation previewOp(String elementId) {
        return new AbstractOperation() {
            @Override public void apply(Project project) { /* speculative preview — intentionally does nothing */ }
            @Override public AbstractOperation reverse() { return this; }
            @Override public ModelElementId modelElementId() { return ModelElementId.fromString(elementId); }
        };
    }

    // ---- Scene 29: previewUpdate (dry-run — "what would this update change?") -----------------------------------

    /**
     * The speculative update (spec §8.5): {@code previewUpdate(policy)} answers "what will this incoming update change,
     * and would it conflict?" <em>before</em> touching the workspace. It merges on a <b>copy</b> and returns a
     * {@link MergePreview} — the {@link MergeResult.Status} it would reach, the {@link com.humanfactor.emf.repository.merge.Decision}s
     * it would face, and the rebased pending list it would produce — mutating nothing. This is a <em>neutral-handle</em>
     * verb: {@link WorkspaceProject#previewUpdate} / {@link WorkspaceSdk#previewUpdate}; the type-safe EMF handle has
     * none, so (as with the directory scene) the sample drives it through the in-process {@link WorkspaceSdk}.
     *
     * <p>Two beats, each asserting the preview foretells the real {@code update} <b>and</b> leaves the workspace
     * untouched: a <em>clean</em> merge (a disjoint incoming edit previews {@code MERGED}, then applies to match) and a
     * <em>conflict</em> (a same-element collision previews {@code ABORTED} with a decision, then really conflicts).
     */
    private void previewUpdateDryRun(LocalServer server) {
        Path root;
        try {
            root = java.nio.file.Files.createTempDirectory("vellum-preview-ws");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot create the workspace root", e);
        }
        WorkspaceSdk sdk = server.openWorkspace(root);
        ModelElementId bookId = ModelElementId.fromString("b0");
        ModelElementId libraryId = ModelElementId.fromString("lib");

        // Beat 1 — a clean merge. Bob moves the head with a DISJOINT edit (the library's name — a persisted
        //          attribute, unlike the derived Writer.name); Ada is left behind with a pending title edit.
        WorkspaceProject ada = sdk.shareProject(LocalServer.SERVER_ID, "preview-library", "pv-ada", buildSeed());
        WorkspaceProject bob = sdk.checkoutProject(LocalServer.SERVER_ID, "preview-library", "pv-bob");
        bob.edit(rec -> rec.setAttribute(libraryId, "name", "City Archive"));
        bob.push("bob renames the library");
        ada.edit(rec -> rec.setAttribute(bookId, "title", "Foundation (ada)"));

        VersionId baseBefore = ada.baseVersion();
        MergePreview preview = ada.previewUpdate(new PreferLocalPolicy());
        require(preview.merged(), "the dry run says the disjoint update would merge cleanly (MERGED)");
        require(preview.decisions().isEmpty(), "no conflicting decisions to face");
        require(!preview.mergedPending().isEmpty(), "the preview shows the rebased pending it would produce");
        // The dry run mutated NOTHING: base unchanged, Bob's rename not yet pulled in.
        require(ada.baseVersion().equals(baseBefore), "previewUpdate did not advance the base version");
        require("Metropolitan Central Library".equals(ada.model().element(libraryId).getAttribute("name")),
                "previewUpdate did not pull Bob's change into Ada's live model");

        // Apply for real — the outcome matches the preview.
        require(ada.update(new PreferLocalPolicy()).status() == UpdateResult.Status.MERGED,
                "the real update merges, exactly as previewed");
        require("City Archive".equals(ada.model().element(libraryId).getAttribute("name"))
                        && "Foundation (ada)".equals(ada.model().element(bookId).getAttribute("title")),
                "after applying, Ada carries Bob's rename and her own edit survived");

        // Beat 2 — a conflict. Both edit the SAME element; the dry run flags it (ABORTED) without mutating anything.
        WorkspaceProject ada2 = sdk.shareProject(LocalServer.SERVER_ID, "preview-conflict", "cf-ada", buildSeed());
        WorkspaceProject bob2 = sdk.checkoutProject(LocalServer.SERVER_ID, "preview-conflict", "cf-bob");
        bob2.edit(rec -> rec.setAttribute(bookId, "title", "Bob's title"));
        bob2.push("bob retitles");
        ada2.edit(rec -> rec.setAttribute(bookId, "title", "Ada's title"));

        MergePreview conflictPreview = ada2.previewUpdate(new AbortOnHardConflictPolicy());
        require(!conflictPreview.merged() && !conflictPreview.decisions().isEmpty(),
                "the preview flags the collision (ABORTED, one decision) before any apply");
        require("Ada's title".equals(ada2.model().element(bookId).getAttribute("title")),
                "the conflict preview left Ada's workspace untouched");
        require(ada2.update().status() == UpdateResult.Status.CONFLICT, "the real update conflicts, as previewed");

        say("29. Preview update (dry-run) — a clean merge and a conflict both foretold by previewUpdate, "
                + "each without mutating the workspace");
    }

    // ---- type-safe fixture + helpers ------------------------------------------------------------------------------

    /** A one-Library seed with a Writer (w0) and a Book (b0) authored by that writer — authored type-safely. */
    private Project buildSeed() {
        ResourceSet rs = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource res = (XMIResource) rs.createResource(URI.createURI("extlibrary-seed.xmi"));
        EXTLibraryFactory f = EXTLibraryFactory.eINSTANCE;

        Library library = f.createLibrary();
        library.setName("Metropolitan Central Library");
        Writer writer = f.createWriter();
        writer.setName("Isaac Asimov");
        Book book = f.createBook();
        book.setTitle("Foundation");
        book.setPages(255);
        book.setAuthor(writer);                       // eOpposite: writer.getBooks() now contains book

        library.getWriters().add(writer);
        library.getStock().add(book);
        res.getContents().add(library);
        res.setID(library, "lib");
        res.setID(writer, "w0");
        res.setID(book, "b0");
        return mapper.toProject(res);
    }

    private static Book book(EmfWorkspaceProject p, String id) {
        return (Book) p.eObject(id);
    }

    private static Book book(XMIResource res, String id) {
        return (Book) res.getEObject(id);
    }

    private static Writer writer(EmfWorkspaceProject p, String id) {
        return (Writer) p.eObject(id);
    }

    private static Writer writer(XMIResource res, String id) {
        return (Writer) res.getEObject(id);
    }

    private static Library libraryOf(EmfWorkspaceProject p) {
        return (Library) p.resource().getContents().get(0);
    }

    private static void require(boolean condition, String what) {
        if (!condition) {
            throw new IllegalStateException("tour invariant failed: " + what);
        }
    }

    private static void say(String line) {
        System.out.println(line);
    }
}
