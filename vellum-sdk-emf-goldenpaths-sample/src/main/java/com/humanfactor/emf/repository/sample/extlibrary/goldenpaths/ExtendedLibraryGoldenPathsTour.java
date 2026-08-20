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
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdateEvent;
import com.humanfactor.emf.repository.clientkit.realtime.RemoteChangeWatch;
import com.humanfactor.emf.repository.clientkit.realtime.SseCommitNotifier;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;

import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.eclipse.emf.examples.extlibrary.Book;
import org.eclipse.emf.examples.extlibrary.BookCategory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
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
 * ({@code ExtendedLibraryGoldenPathsTourTest}). Scenes 6–10 are scaffolded with a pointer to the layer each lives
 * at today (see the design note's operation→verb table): live events and outcomes are handle verbs; do/undo,
 * attachments, history, and presence still drop to the kit / Jetty, and are candidate handle extensions.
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
            scaffoldedScenes();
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

    // ---- Scenes 8–10: scaffolded (each names the layer it lives at; see the design note's operation→verb table) --

    private void scaffoldedScenes() {
        todo("8. Attachments", "BlobService / HttpBlobTransport (kit) — not yet folded onto the handle");
        todo("9. History & revert", "HttpHistoryGateway (kit) — not yet folded onto the handle");
        todo("10. Presence", "JettyHttpServer.withPresence — LocalServer is JDK-only (no WebSocket)");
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

    private static void todo(String title, String how) {
        say(title + " — [scaffold] " + how);
    }

    private static void say(String line) {
        System.out.println(line);
    }
}
