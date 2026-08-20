package com.humanfactor.emf.repository.sample.extlibrary.goldenpaths;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.cli.LocalServer;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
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
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdateEvent;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceChannel;
import com.humanfactor.emf.repository.clientkit.realtime.RemoteChangeWatch;
import com.humanfactor.emf.repository.clientkit.realtime.SseCommitNotifier;
import com.humanfactor.emf.repository.clientkit.realtime.WebSocketPresenceTransport;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.Role;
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
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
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
 * tri-state — each a one-line type-safe edit that round-trips through the neutral op model.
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
                ada.announce(library);
                bob.announce(library);
                require(awaitCondition(() -> distinctUsers(adaSnapshot.get()) == 2 && distinctUsers(bobSnapshot.get()) == 2,
                        20_000), "Ada and Bob each saw both peers on the Library element");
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
