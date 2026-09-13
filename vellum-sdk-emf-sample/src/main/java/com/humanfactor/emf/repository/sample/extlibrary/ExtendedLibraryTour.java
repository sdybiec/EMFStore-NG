package com.humanfactor.emf.repository.sample.extlibrary;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.blob.InMemoryBlobStore;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.FineGrainedConflictDetection;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.workspace.SyncNotConvergedException;
import com.humanfactor.emf.repository.client.workspace.SyncRetry;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.VellumCommandStack;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.EmfProject;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.merge.PreferIncomingPolicy;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.files.Attachment;
import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.humanfactor.emf.repository.clientkit.files.HttpBlobTransport;
import com.humanfactor.emf.repository.clientkit.files.ProjectSpaceFileNodeStore;
import com.humanfactor.emf.repository.clientkit.history.HistoryEntry;
import com.humanfactor.emf.repository.clientkit.history.HttpHistoryGateway;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdateEvent;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdater;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceChannel;
import com.humanfactor.emf.repository.clientkit.realtime.SseCommitNotifier;
import com.humanfactor.emf.repository.clientkit.realtime.WebSocketPresenceTransport;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.event.InMemoryNotificationTransport;
import com.humanfactor.emf.repository.event.NotificationTransport;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.presence.PresenceAuthorizer;
import com.humanfactor.emf.repository.presence.PresenceHub;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.transport.jetty.JettyHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Version;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;

/**
 * A narrated, headless walkthrough of the Vellum offline collaboration loop over the classic <b>Extended Library</b>
 * metamodel — the runnable companion to {@code docs/design/emf-extlibrary-sample-app.md}.
 *
 * <p>Two librarians, <b>Ada</b> and <b>Bob</b>, curate one shared library. Each edits its own checked-out copy with
 * ordinary EMF — {@code EcoreUtil.create}, {@code eSet}, containment {@code EList} edits on a live {@code XMIResource} —
 * and a {@link NotificationChangeRecorder} translates those EMF notifications into Vellum's neutral operation algebra.
 * The edits then {@code share} / {@code checkout} / {@code commit} / {@code update} through the client SDK spine
 * ({@link ProjectSpace} + {@link SynchronizationController}) against an embedded in-process {@link RepositoryService},
 * so the whole sample runs with just a JDK.
 *
 * <p><b>The spine</b> (scenes 1–4, deterministic and asserted): provision + share of a seeded Extended Library; two
 * checkouts into write-through {@link EmfProject}s; concurrent offline edits that collide on one {@code Book.title}
 * (forcing a rebase/merge) plus disjoint edits (a page count, a new {@code Book} with its {@code author}); optimistic
 * commit-with-rebase; and convergence of both replicas to the one server head. This exercises containment
 * ({@code Library.stock}), a bidirectional reference with {@code eOpposite} ({@code Book.author} ↔
 * {@code Writer.books}), scalar attributes, element creation, and operation-based merge.
 *
 * <p><b>And the rest of the tour</b> — all ten scenes now run and assert, none are scaffolded: {@code emfBreadthScene}
 * (4b) edits the richer EMF features the metamodel carries — the {@code BookCategory} enum on an {@code unsettable}
 * feature, a Writer added through the {@code Library.people} feature map, a {@code derived}/{@code volatile} check —
 * with {@code ExtendedLibraryRoundTripTest} pinning their codec fidelity besides; then conflict resolution under an
 * explicit merge policy (5), live SSE auto-update via {@code AutoUpdater} (6), EMF command-stack do/undo via
 * {@code CommandStackChangeRecorder} (7), blob attachments via {@code BlobService} (8), history + tags and historical
 * checkout (9), and presence over a Jetty {@code PresenceHub} (10). Scenes 6, 8 and 9 share one embedded loopback HTTP
 * server; scene 10 needs WebSocket, so it stands up its own Jetty host.
 */
public final class ExtendedLibraryTour {

    private static final String ECORE = "/models/extlibrary.ecore";
    private static final String PROJECT_ID = "extended-library";
    private static final String USER = "librarian";
    private static final String PASSWORD = "pw";

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final EPackage extlib;
    private final EClass libraryClass;
    private final EClass bookClass;
    private final EClass writerClass;
    private long clock = 1_000; // deterministic commit timestamps; never Instant.now()

    public ExtendedLibraryTour() {
        this.extlib = mapper.loadMetamodel(mapper.newResourceSet(), ecoreUri()).get(0);
        this.libraryClass = (EClass) extlib.getEClassifier("Library");
        this.bookClass = (EClass) extlib.getEClassifier("Book");
        this.writerClass = (EClass) extlib.getEClassifier("Writer");
    }

    public static void main(String[] args) {
        TourResult result = new ExtendedLibraryTour().run();
        if (!result.converged()) {
            throw new IllegalStateException("the tour did not converge — see the transcript above");
        }
    }

    /** The result of a tour run — enough for a test to assert on. */
    public record TourResult(boolean converged, String headVersion, int headElementCount) {}

    /** Runs the full narrated tour and returns its outcome. */
    public TourResult run() {
        say("=== Vellum × Extended Library — a Workspace SDK tour ===");
        RepositoryService server = new RepositoryService(new InMemoryPersistenceProvider());

        // Scene 1 — provision a seeded library and share it.
        Version base = provisionAndShare(server);
        say("1. Ada shared the seeded library at version " + base.id());

        // Scene 2 — two librarians check the project out into write-through EMF models.
        Librarian ada = checkout("Ada", server);
        Librarian bob = checkout("Bob", server);
        say("2. Ada and Bob each checked out the library");

        // Scene 3 — go offline and edit. Ada and Bob collide on b0's title; each also makes disjoint edits.
        ada.retitle("b0", "The Litigators (Ada's cut)");
        ada.setPages("b1", 512);
        ada.addBook("b3", "New Arrival", 128, "w0");
        bob.retitle("b0", "The Litigators (Bob's cut)"); // collides with Ada on b0.title → forces a merge
        bob.setPages("b2", 640);
        say("3. Ada and Bob edited offline (colliding on b0.title, plus disjoint edits)");

        // Scene 4 — optimistic commit with rebase, then drain everyone to the one head.
        ada.syncWithRebase();
        bob.syncWithRebase(); // rejected against Ada's moved head → rebases (PreferLocal) → re-commits
        ada.drain();
        bob.drain();
        say("4. Both committed with rebase and drained to head");

        Project head = server.checkout(PROJECT_ID).project();
        boolean converged = head.equals(ada.state()) && head.equals(bob.state());
        say("   convergence: both replicas equal the server head → " + converged);

        // Scene 4b — the trickier EMF metamodeling features, edited live and driven through the sync loop.
        emfBreadthScene(server);

        // Scene 5 (conflict) and scene 7 (do/undo) run in-process. Scenes 6, 8, 9 need the wire (SSE, blob upload,
        // remote history), so they share one embedded loopback HTTP server; scene 10 needs WebSocket and stands up
        // its own Jetty host.
        conflictResolutionScene(server);
        try (EmbeddedServer http = EmbeddedServer.start()) {
            liveAutoUpdateScene(http);   // 6
            doUndoScene(server);         // 7 — in-process; the HTTP server is simply open, unused, here
            attachmentsScene(http);      // 8
            historyScene(http);          // 9
        }
        presenceScene();                 // 10

        say("=== tour complete ===");
        return new TourResult(converged, server.checkout(PROJECT_ID).project() == null ? "?" : head.toString(),
                count(head));
    }

    // ---- Scene 1: provision + share -------------------------------------------------------------------------------

    private Version provisionAndShare(RepositoryService server) {
        return server.share(PROJECT_ID, mapper.toProject(buildSeed()), log("seed", "share the seeded library"));
    }

    /** Builds a small, deterministic Extended Library as an {@code XMIResource} (reused by the in-process and HTTP
     *  scenes). Writers are top-level for this spine (the {@code Library.people} FeatureMap containment is exercised
     *  for fidelity in {@code ExtendedLibraryRoundTripTest}); Books live under the containment reference
     *  {@code Library.stock}, each with a required {@code author}. */
    private XMIResource buildSeed() {
        ResourceSet rs = mapper.newResourceSet(extlib);
        XMIResource seed = (XMIResource) rs.createResource(URI.createURI("extended-library.xmi"));

        EObject library = create(seed, "lib", libraryClass);
        library.eSet(feature(libraryClass, "name"), "Metropolitan Central Library");
        seed.getContents().add(library);

        EObject ada = writer(seed, "w0", "Ada", "Turing");
        EObject grace = writer(seed, "w1", "Grace", "Hopper");
        seed.getContents().add(ada);
        seed.getContents().add(grace);

        addBookTo(library, seed, "b0", "The Litigators", 380, ada);
        addBookTo(library, seed, "b1", "Digital Minimalism", 304, grace);
        addBookTo(library, seed, "b2", "Dune", 412, grace);
        return seed;
    }

    private EObject writer(XMIResource resource, String id, String first, String last) {
        EObject w = create(resource, id, writerClass);
        w.eSet(feature(writerClass, "firstName"), first);
        w.eSet(feature(writerClass, "lastName"), last);
        return w;
    }

    /** Creates a Book under the library's containment {@code stock} and sets its required single {@code author}. */
    private void addBookTo(EObject library, XMIResource resource, String id, String title, int pages, EObject author) {
        EObject book = create(resource, id, bookClass);
        book.eSet(feature(bookClass, "title"), title);
        book.eSet(feature(bookClass, "pages"), pages);
        elements(library, "stock").add(book);           // containment
        book.eSet(feature(bookClass, "author"), author); // bidirectional single ref (maintains Writer.books opposite)
    }

    // ---- Scene 2: one librarian's checked-out, write-through EMF workspace -----------------------------------------

    private Librarian checkout(String name, RepositoryService server) {
        return new Librarian(name, server);
    }

    /**
     * One librarian: a checked-out {@link EmfProject} (a live {@code XMIResource} kept in lock-step with the pending
     * operation log), a {@link NotificationChangeRecorder} that turns EMF edits into operations, and a
     * {@link SynchronizationController} that commits/updates against the server. Edits are ordinary EMF.
     */
    private final class Librarian {
        private final String name;
        private final XMIResource resource;
        private final NotificationChangeRecorder recorder;
        private final SynchronizationController controller;

        Librarian(String name, RepositoryService server) {
            this.name = name;
            CheckoutResult co = server.checkout(PROJECT_ID);
            ResourceSet rs = mapper.newResourceSet(extlib);
            this.resource = mapper.toResource(co.project(), extlib, rs, URI.createURI("library-" + name + ".xmi"));
            EmfProject project = new EmfProject(resource, extlib);
            ProjectSpace space = new ProjectSpace(PROJECT_ID, project, co.version());
            this.recorder = new NotificationChangeRecorder(resource);
            recorder.install(space);
            this.controller = new SynchronizationController(server, space);
        }

        void retitle(String bookId, String title) {
            book(bookId).eSet(feature(bookClass, "title"), title);
        }

        void setPages(String bookId, int pages) {
            book(bookId).eSet(feature(bookClass, "pages"), pages);
        }

        /** Creates a new Book (under {@code stock}) authored by an existing writer — a create + containment + ref. */
        void addBook(String bookId, String title, int pages, String authorId) {
            EObject library = resource.getEObject("lib");
            addBookTo(library, resource, bookId, title, pages, resource.getEObject(authorId));
        }

        /**
         * Optimistic commit; on REJECTED, rebase onto head (PreferLocal) with the recorder suspended, then retry —
         * <b>waiting between rounds</b>.
         *
         * <h2>Prefer the SDK verb over this loop</h2>
         * {@code WorkspaceProject.push} and {@code EmfWorkspaceProject.push} do all of this for you, including the
         * waiting, and a new application should call one of those rather than copy this method. It remains here
         * because this tour works one layer down, at {@link SynchronizationController}, and an adopter who has a
         * reason to be at that layer still needs to see the loop written correctly.
         *
         * <p>Which is why the {@code pause} matters and is not tidying. This method used to retry sixteen times
         * with no delay, and that shape was measured with 100 clients on one project leaving <b>98 of them landing
         * nothing</b> — each contender's retry invalidated by whichever peer won the race, and every contender
         * re-asking instantly. A sample is the most-copied code in a product, so a loop written the wrong way here
         * propagates into applications long after the SDK itself was fixed. This was in fact the third copy of that
         * loop in the tree: the two in the SDK were corrected first and this one outlived them.
         */
        void syncWithRebase() {
            SyncRetry.Budget budget = SyncRetry.defaults().begin();
            while (budget.mayAttempt()) {
                budget.attempted();
                CommitResult r = controller.commit(log(name, "round commit"));
                if (r.status() == CommitResult.Status.COMMITTED || r.status() == CommitResult.Status.NOTHING_TO_COMMIT) {
                    return;
                }
                suspendedUpdate(() -> controller.update(new PreferLocalPolicy()));
                if (!budget.pause()) {
                    break; // interrupted — let the interrupt stand rather than spinning through it
                }
            }
            controller.recordRetriesExhausted();
            throw new SyncNotConvergedException("sync", name, budget.attempts(), budget.elapsed());
        }

        /** Pull forward to the current head (pending already empty), recorder suspended so applied ops don't echo. */
        void drain() {
            for (int attempt = 0; attempt < 16; attempt++) {
                if (suspendedUpdate(controller::update).status() == UpdateResult.Status.UP_TO_DATE) {
                    return;
                }
            }
            throw new IllegalStateException(name + " did not reach head");
        }

        Project state() {
            return mapper.toProject(resource);
        }

        private EObject book(String id) {
            return resource.getEObject(id);
        }

        /**
         * The load-bearing seam (design note §"Option 5"): while {@code update()} applies an incoming span to the live
         * write-through {@link EmfProject}, the notification recorder must be suspended, or those applied mutations are
         * echoed back as new local edits.
         */
        private UpdateResult suspendedUpdate(Supplier<UpdateResult> update) {
            recorder.suspend();
            try {
                return update.get();
            } finally {
                recorder.resume();
            }
        }
    }

    // ---- Scenes 5–10: each mirrors an it/example test, run and asserted here against the same seeded library -------

    /**
     * The trickier EMF metamodeling features, edited <em>live</em> and driven through the sync loop (not just
     * round-tripped): the {@code BookCategory} <b>enum</b> on an {@code unsettable} feature (set then unset), a Writer
     * added through the {@code Library.people} <b>FeatureMap</b> group, and a check that a {@code derived}/{@code volatile}
     * feature never leaks into the operation model. One EMF client edits reflectively through a
     * {@link NotificationChangeRecorder} and commits; a fresh checkout confirms each change (or its absence) at head.
     */
    private void emfBreadthScene(RepositoryService server) {
        ModelElementId b0 = ModelElementId.fromString("b0");
        ModelElementId w0 = ModelElementId.fromString("w0");
        ModelElementId newWriterId = ModelElementId.fromString("w2");

        CheckoutResult co = server.checkout(PROJECT_ID);
        ResourceSet rs = mapper.newResourceSet(extlib);
        XMIResource resource = mapper.toResource(co.project(), extlib, rs, URI.createURI("breadth.xmi"));
        ProjectSpace space = new ProjectSpace(PROJECT_ID, new EmfProject(resource, extlib), co.version());
        new NotificationChangeRecorder(resource).install(space);
        SynchronizationController controller = new SynchronizationController(server, space);

        // (a) Enum on an unsettable feature. b0.category starts unset. Set it to a literal and commit; observe the
        //     unsettable tri-state EMF-side (eIsSet / eUnset); then commit a change to a different literal. (The neutral
        //     operation model tracks feature *values*, not EMF's set/unset tri-state, so the unset is shown EMF-side.)
        EObject book = resource.getEObject("b0");
        EStructuralFeature category = feature(bookClass, "category");
        EDataType categoryType = (EDataType) extlib.getEClassifier("BookCategory");
        book.eSet(category, extlib.getEFactoryInstance().createFromString(categoryType, "ScienceFiction"));
        require(book.eIsSet(category), "the unsettable category reads as set after eSet");
        controller.commit(log("Ada", "classify b0 as ScienceFiction"));
        Object sciFi = server.checkout(PROJECT_ID).project().element(b0).getAttribute("category");
        require(sciFi != null, "the BookCategory enum committed and maps into the neutral model");

        book.eUnset(category);
        require(!book.eIsSet(category), "eUnset returns the unsettable feature to its unset state (EMF tri-state)");
        book.eSet(category, extlib.getEFactoryInstance().createFromString(categoryType, "Biography"));
        controller.commit(log("Ada", "reclassify b0 as Biography"));
        Object biography = server.checkout(PROJECT_ID).project().element(b0).getAttribute("category");
        require(biography != null && !biography.equals(sciFi), "the enum change committed to a different literal");

        // (b) FeatureMap. Add a Writer through the Library.people group (the 'writers' member), commit, confirm it
        //     reached head as a contained element.
        EObject library = resource.getEObject("lib");
        EObject writer = create(resource, "w2", writerClass);
        writer.eSet(feature(writerClass, "firstName"), "Ursula");
        writer.eSet(feature(writerClass, "lastName"), "Le Guin");
        elements(library, "writers").add(writer);
        controller.commit(log("Ada", "add a writer through the people feature map"));
        require(server.checkout(PROJECT_ID).project().contains(newWriterId),
                "the writer added through the FeatureMap group committed and reached head");

        // (c) Derived / volatile. Writer.name is derived+volatile+transient: it must never cross into the operation
        //     model, while the real firstName/lastName do.
        var writerAtHead = server.checkout(PROJECT_ID).project().element(w0);
        require(writerAtHead.getAttribute("firstName") != null, "a real attribute (firstName) is projected");
        require(writerAtHead.getAttribute("name") == null,
                "the derived/volatile Writer.name never leaks into the operation model");

        say("4b. Rich EMF features — committed a BookCategory enum change (with the unsettable tri-state shown "
                + "EMF-side), added a Writer through the Library.people feature map, and confirmed the derived "
                + "Writer.name never leaks");
    }

    /**
     * Conflict detection and resolution (spec §8, §9). Two clients edit the same {@code Book.title} offline;
     * {@link FineGrainedConflictDetection} (per element <em>and feature</em>) tells a genuine collision apart from
     * coexisting edits. The scene shows a plain {@code update()} <em>reporting</em> the collision and leaving the
     * workspace untouched, then resolving the same collision three ways: keep-local ({@link PreferLocalPolicy}),
     * take-incoming ({@link PreferIncomingPolicy}), and — across two independent collisions in one update — an
     * {@link InteractiveMergePolicy} that answers each decision on its own. The conflict machinery is at the operation
     * level and driver-agnostic, so this drives it through the neutral {@link ApiChangeRecorder} over the same
     * write-through {@link EmfProject} models the rest of the tour edits with EMF — a focused, suspend-free view.
     * Mirrors {@code it/example/ConflictResolutionSyncTest}.
     */
    private void conflictResolutionScene(RepositoryService server) {
        ModelElementId b0 = ModelElementId.fromString("b0");
        ModelElementId b1 = ModelElementId.fromString("b1");
        ModelElementId b2 = ModelElementId.fromString("b2");

        // (a) Detect, then keep-local. Ada and Bob both retitle b2; Ada commits, Bob's plain update reports CONFLICT,
        //     then Bob resolves keeping his edit and commits.
        ConflictClient ada = conflictClient("Ada", server);
        ConflictClient bob = conflictClient("Bob", server);
        ada.recorder().setAttribute(b2, "title", "Dune (Ada's cut)");
        require(ada.controller().commit(log("Ada", "retitle b2")).status() == CommitResult.Status.COMMITTED,
                "Ada committed her retitle");
        bob.recorder().setAttribute(b2, "title", "Dune (Bob's cut)");
        require(bob.controller().update().status() == UpdateResult.Status.CONFLICT,
                "Bob's plain update detects the same-feature collision");
        require("Dune (Bob's cut)".equals(bob.project().element(b2).getAttribute("title")),
                "a plain update leaves Bob's workspace exactly as it was");
        require(bob.controller().update(new PreferLocalPolicy()).status() == UpdateResult.Status.MERGED,
                "keep-local merges the collision");
        require("Dune (Bob's cut)".equals(bob.project().element(b2).getAttribute("title")),
                "Bob's edit is kept through the merge");
        require(bob.controller().commit(log("Bob", "keep my title")).status() == CommitResult.Status.COMMITTED,
                "Bob committed the kept edit");

        // (b) Take-incoming. A fresh pair collides on b1; the loser takes the incoming value and has nothing to commit.
        ConflictClient cara = conflictClient("Cara", server);
        ConflictClient dan = conflictClient("Dan", server);
        cara.recorder().setAttribute(b1, "title", "Minimalism (Cara's cut)");
        cara.controller().commit(log("Cara", "retitle b1"));
        dan.recorder().setAttribute(b1, "title", "Minimalism (Dan's cut)");
        require(dan.controller().update(new PreferIncomingPolicy()).status() == UpdateResult.Status.MERGED,
                "take-incoming merges the collision");
        require("Minimalism (Cara's cut)".equals(dan.project().element(b1).getAttribute("title")),
                "the incoming edit won; Dan's was dropped");
        require(dan.controller().commit(log("Dan", "nothing to commit")).status() == CommitResult.Status.NOTHING_TO_COMMIT,
                "the loser has nothing left to commit");

        // (c) Interactive. Two independent collisions in one update, resolved differently: keep mine on b0, take theirs
        //     on b2 — the per-conflict choice a merge UI gives a user, which no single blanket policy expresses.
        ConflictClient eve = conflictClient("Eve", server);
        ConflictClient finn = conflictClient("Finn", server);
        eve.recorder().setAttribute(b0, "title", "E-b0");
        eve.recorder().setAttribute(b2, "title", "E-b2");
        eve.controller().commit(log("Eve", "retitle b0 and b2"));
        finn.recorder().setAttribute(b0, "title", "F-b0");
        finn.recorder().setAttribute(b2, "title", "F-b2");
        InteractiveMergePolicy interactive = new InteractiveMergePolicy(decision -> {
            ModelElementId element = decision.localOperations().get(0).modelElementId();
            return element.equals(b0) ? MergeChoice.ACCEPT_LOCAL : MergeChoice.ACCEPT_INCOMING;
        });
        require(finn.controller().update(interactive).status() == UpdateResult.Status.MERGED,
                "the interactive merge resolves both collisions");
        require(interactive.presented().size() == 2, "two independent decisions were raised, one per colliding book");
        require("F-b0".equals(finn.project().element(b0).getAttribute("title")), "b0: Finn kept his local title");
        require("E-b2".equals(finn.project().element(b2).getAttribute("title")), "b2: Finn took the incoming title");
        finn.controller().commit(log("Finn", "split outcome"));

        say("5. Conflict resolution — detected a same-feature collision, then resolved it keep-local, take-incoming, "
                + "and per-conflict (interactive: kept b0, took b2)");
    }

    /** A conflict-scene client: a write-through {@link EmfProject} edited through the neutral recorder, with
     *  fine-grained (per element+feature) detection so coexisting edits and true collisions are told apart. */
    private record ConflictClient(EmfProject project, ProjectSpace space,
                                  SynchronizationController controller, ApiChangeRecorder recorder) {}

    private ConflictClient conflictClient(String clientId, RepositoryService server) {
        CheckoutResult co = server.checkout(PROJECT_ID);
        ResourceSet rs = mapper.newResourceSet(extlib);
        XMIResource resource = mapper.toResource(co.project(), extlib, rs, URI.createURI("library-" + clientId + ".xmi"));
        EmfProject project = new EmfProject(resource, extlib);
        ProjectSpace space = new ProjectSpace(PROJECT_ID, project, co.version());
        SynchronizationController controller =
                new SynchronizationController(server, space, Branch.DEFAULT, new FineGrainedConflictDetection(), clientId);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        return new ConflictClient(project, space, controller, recorder);
    }

    /**
     * Live auto-update over a real SSE stream (spec §10). Bob's {@link AutoUpdater} subscribes to the project's event
     * stream through an {@link SseCommitNotifier}; when Ada edits a Book title through EMF and commits over HTTP, the
     * server pushes a {@code VersionEvent} down Bob's stream and his {@link ControllerSyncGateway} pulls the change in
     * — no polling, no shared in-process bus. Mirrors {@code it/example/AutoUpdateOverSseTest}.
     */
    private void liveAutoUpdateScene(EmbeddedServer http) {
        String proj = "auto-library";
        ModelElementId b0 = ModelElementId.fromString("b0");
        String liveTitle = "The Litigators (live edit)";

        RepositoryHttpClient ada = http.login();
        ada.share(proj, mapper.toProject(buildSeed()), log("Ada", "share for the live demo"));
        RepositoryHttpClient bob = http.login();

        // Ada: a write-through EMF workspace with a notification recorder.
        CheckoutResult coA = ada.checkout(proj, Branch.DEFAULT);
        ResourceSet rsA = mapper.newResourceSet(extlib);
        XMIResource resA = mapper.toResource(coA.project(), extlib, rsA, URI.createURI("auto-ada.xmi"));
        ProjectSpace adaSpace = new ProjectSpace(proj, new EmfProject(resA, extlib), coA.version());
        new NotificationChangeRecorder(resA).install(adaSpace);

        // Bob: a write-through EMF workspace watched by an AutoUpdater (no recorder, so applied ops don't echo).
        CheckoutResult coB = bob.checkout(proj, Branch.DEFAULT);
        ResourceSet rsB = mapper.newResourceSet(extlib);
        XMIResource resB = mapper.toResource(coB.project(), extlib, rsB, URI.createURI("auto-bob.xmi"));
        ProjectSpace bobSpace = new ProjectSpace(proj, new EmfProject(resB, extlib), coB.version());

        CountDownLatch applied = new CountDownLatch(1);
        AtomicReference<AutoUpdateEvent> seen = new AtomicReference<>();
        try (AutoUpdater updater = new AutoUpdater(proj, Branch.DEFAULT,
                new ControllerSyncGateway(bob, bobSpace), new SseCommitNotifier(bob))) {
            updater.addListener(event -> {
                seen.set(event);
                applied.countDown();
            });
            updater.start();

            resA.getEObject("b0").eSet(feature(bookClass, "title"), liveTitle);
            new ControllerSyncGateway(ada, adaSpace).commit(log("Ada", "live edit b0.title"));

            require(applied.await(15, TimeUnit.SECONDS), "Bob auto-updated over SSE within the timeout");
            require(seen.get().wasApplied(), "the remote change was integrated into Bob's replica");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted waiting for the SSE update", e);
        }
        require(liveTitle.equals(bobSpace.project().element(b0).getAttribute("title")),
                "Bob's model carries Ada's live edit");
        say("6. Live auto-update — Ada committed b0.title over HTTP; Bob auto-updated over SSE and saw \"" + liveTitle + "\"");
    }

    /**
     * Do / undo through an EMF.Edit {@link EditingDomain} + undoable {@link BasicCommandStack}, recorded by a
     * {@link CommandStackChangeRecorder}. A {@link SetCommand} retitles a Book; {@code undo()} reverts it and
     * {@code redo()} restores it — and the recorder flushes on <em>execute, undo, and redo</em>, so each is captured as
     * a further Vellum operation (pending grows 1 → 2 → 3) and the local model stays in lock-step with the operation
     * log. The redone edit then commits and a peer sees it at head — do/undo woven into the collaboration loop.
     * Mirrors {@code it/example/EditingDomainCommandTest}, but end to end against the server.
     */
    private void doUndoScene(RepositoryService server) {
        CheckoutResult co = server.checkout(PROJECT_ID);
        ResourceSet rs = mapper.newResourceSet(extlib);
        XMIResource resource = mapper.toResource(co.project(), extlib, rs, URI.createURI("library-doundo.xmi"));

        VellumCommandStack stack = new VellumCommandStack();
        EditingDomain domain = new AdapterFactoryEditingDomain(new ReflectiveItemProviderAdapterFactory(), stack, rs);
        EmfProject project = new EmfProject(resource, extlib);
        ProjectSpace space = new ProjectSpace(PROJECT_ID, project, co.version());
        CommandStackChangeRecorder recorder = new CommandStackChangeRecorder(resource, stack);
        recorder.install(space);
        SynchronizationController controller = new SynchronizationController(server, space);

        EObject book = resource.getEObject("b1");
        EStructuralFeature title = feature(bookClass, "title");
        Object original = book.eGet(title);
        String edited = original + " (annotated)";

        // Do — a command mutates the model and records one operation.
        stack.execute(SetCommand.create(domain, book, title, edited));
        require(edited.equals(book.eGet(title)), "do: the title is set");
        require(space.pendingOperations().size() == 1, "do: one operation recorded");

        // Undo — the model reverts and the command's operation is REMOVED from the log, not compensated.
        //
        // This used to read "the reverse is itself recorded", with the pending count going 1 → 2 → 3: an undo fired
        // the inverse notifications, the recorder observed them, and the log carried [op, inverse] until the commit
        // path canonized the pair away. That worked and it leaned on reverse() equality holding for every operation
        // shape — the assumption that fails for a rebased index-bearing operation, which is the ordered-list
        // divergence the torture harness found. The recorder now pops the entry the command recorded instead, so
        // the count goes 1 → 0 → 1 and nothing has to be cancelled later.
        stack.undo();
        require(java.util.Objects.equals(original, book.eGet(title)), "undo: the title reverted");
        require(space.pendingOperations().isEmpty(), "undo: the recorded operation was removed, not compensated");

        // Redo — the edit returns, recorded fresh against the state it lands on.
        stack.redo();
        require(edited.equals(book.eGet(title)), "redo: the title restored");
        require(space.pendingOperations().size() == 1, "redo: recorded again");

        // Commit the (net) edit; a peer checkout sees the redone title at head.
        CommitResult r = controller.commit(log("Ada", "retitle b1 via command stack (do/undo/redo)"));
        require(r.status() == CommitResult.Status.COMMITTED, "the command-stack edit committed");
        Object headTitle = server.checkout(PROJECT_ID).project()
                .element(ModelElementId.fromString("b1")).getAttribute("title");
        require(edited.equals(headTitle), "a peer sees the redone title at head");

        say("7. Do / undo — SetCommand on b1.title, undo, redo (pending 1→0→1: undo pops, it does not compensate), "
                + "committed; a peer reads \"" + edited + "\"");
    }

    /**
     * File attachments (spec §M9). Ada attaches a cover-image blob via {@link BlobService} (content-hashed and cached
     * locally, uploaded on commit, then a File node referencing it is committed); Bob checks the project out — bringing
     * the File node, not the bytes — and {@code open}s it to download the exact content on demand. Mirrors
     * {@code it/example/WorkbenchAttachmentsOverHttpTest}.
     */
    private void attachmentsScene(EmbeddedServer http) {
        String proj = "blob-library";
        RepositoryHttpClient ada = http.login();
        ada.share(proj, mapper.toProject(buildSeed()), log("Ada", "share for attachments"));

        CheckoutResult coA = ada.checkout(proj, Branch.DEFAULT);
        ProjectSpace adaSpace = new ProjectSpace(proj, coA.project(), coA.version());
        BlobService adaFiles = new BlobService(new ProjectSpaceFileNodeStore(adaSpace), new HttpBlobTransport(ada));
        byte[] cover = "PNG… pretend Dune cover image bytes …".getBytes(StandardCharsets.UTF_8);
        Attachment attached = adaFiles.attach("/", "dune-cover.png", cover, "image/png");
        require(adaFiles.isPendingUpload(attached), "the cover is cache-only until commit");
        require(adaFiles.uploadPending() == 1, "the one blob is uploaded on commit");
        require(new ControllerSyncGateway(ada, adaSpace).commit(log("Ada", "attach the cover")).isCommitted(),
                "the file-node commit landed");

        RepositoryHttpClient bob = http.login();
        CheckoutResult coB = bob.checkout(proj, Branch.DEFAULT);
        ProjectSpace bobSpace = new ProjectSpace(proj, coB.project(), coB.version());
        BlobService bobFiles = new BlobService(new ProjectSpaceFileNodeStore(bobSpace), new HttpBlobTransport(bob));
        List<Attachment> listed = bobFiles.list("/");
        require(listed.size() == 1 && "dune-cover.png".equals(listed.get(0).name()),
                "the attachment checked out with the project as a reference");
        require(Arrays.equals(cover, bobFiles.open(listed.get(0))), "Open downloads the exact bytes Ada attached");
        say("8. Attachments — Ada attached dune-cover.png (" + cover.length + " B); Bob checked out and opened identical bytes");
    }

    /**
     * History, tags, and historical checkout (spec §M7). Ada builds a version history with two edits, lists it through
     * the {@link HttpHistoryGateway}, tags the head, and then checks out an <em>earlier</em> version to revisit the
     * original state — the read-only time-travel a client uses to browse or revert.
     */
    private void historyScene(EmbeddedServer http) {
        String proj = "history-library";
        ModelElementId b0 = ModelElementId.fromString("b0");
        RepositoryHttpClient ada = http.login();
        ada.share(proj, mapper.toProject(buildSeed()), log("Ada", "share for history"));

        CheckoutResult co = ada.checkout(proj, Branch.DEFAULT);
        VersionId seedVersion = co.version(); // remember v0 so we can travel back to it
        ProjectSpace space = new ProjectSpace(proj, co.project(), co.version());
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        ControllerSyncGateway gateway = new ControllerSyncGateway(ada, space);

        recorder.setAttribute(b0, "title", "The Litigators (2nd ed.)");
        gateway.commit(log("Ada", "second edition"));
        recorder.setAttribute(b0, "title", "The Litigators (3rd ed.)");
        gateway.commit(log("Ada", "third edition"));

        List<HistoryEntry> history = new HttpHistoryGateway(ada).history(proj, Branch.DEFAULT);
        require(history.size() >= 3, "the history carries the seed plus two commits");

        VersionId head = ada.headOf(proj, Branch.DEFAULT);
        ada.tag(proj, head, "v1.0");
        require(ada.tags(proj).containsKey("v1.0"), "the tag maps its name to a version");

        // Travel back: check out the seed version and confirm the original title.
        Object oldTitle = ada.checkoutVersion(proj, seedVersion).project().element(b0).getAttribute("title");
        require("The Litigators".equals(oldTitle), "checking out the seed version shows the original title");
        say("9. History & revert — " + history.size() + " versions, tagged head v1.0, and checked out v0 to read \"The Litigators\"");
    }

    /**
     * Presence — the "also here" co-editing signal (design note {@code presence-websocket-channel.md}). This is the one
     * WebSocket scene, so it uses a {@link JettyHttpServer} with a {@code PresenceHub} (the JDK {@code RepositoryHttpServer}
     * of the other HTTP scenes has no WebSocket transport). Two librarians open a presence channel on the same project,
     * announce their location on the same {@code Library} element, and each receives a snapshot listing both — the peer
     * awareness a live editor decorates the tree with. Presence is genuinely asynchronous (a real socket handshake and
     * push), so the scene awaits the snapshot with a generous timeout. Mirrors {@code it/presence/PresenceOverJettyTest}.
     */
    private void presenceScene() {
        String proj = "extended-library";
        PresenceHub hub = new PresenceHub();
        // Stub authorizer: a "<user>-token" session grants READ as <user> (real auth is covered by the presence ITs).
        PresenceAuthorizer authorizer = (sessionId, projectId) ->
                sessionId != null && sessionId.endsWith("-token")
                        ? PresenceAuthorizer.Decision.authorized(sessionId.substring(0, sessionId.length() - 6))
                        : PresenceAuthorizer.Decision.denied();
        JettyHttpServer server = new JettyHttpServer(exchange -> { /* REST path unused for presence */ }, 0)
                .withPresence(hub, authorizer)
                .start();
        String baseUrl = "http://localhost:" + server.port();
        try {
            Peer ada = openPeer(baseUrl, "ada", proj, "lib");
            Peer bob = openPeer(baseUrl, "bob", proj, "lib");
            try {
                boolean bothSeeEachOther =
                        awaitCondition(() -> ada.userCount() == 2 && bob.userCount() == 2, 20_000);
                require(bothSeeEachOther, "both librarians appear on each other's presence channel");
                require(ada.usernames().equals(java.util.Set.of("ada", "bob")),
                        "Ada's peer view lists both librarians");
                say("10. Presence — Ada and Bob announced on the same Library element and each saw the other (\"also here\")");
            } finally {
                ada.close();
                bob.close();
            }
        } finally {
            server.stop();
        }
    }

    private Peer openPeer(String baseUrl, String user, String projectId, String node) {
        RepositoryHttpClient client = new RepositoryHttpClient(java.net.URI.create(baseUrl), HttpClient.newHttpClient())
                .useSession(user + "-token");
        Peer peer = new Peer();
        peer.channel = new WebSocketPresenceTransport(client).open(projectId, snapshot -> peer.latest = snapshot);
        peer.channel.announce(ModelElementId.fromString(node));
        return peer;
    }

    /** One presence client: its channel plus the latest peer snapshot it received. */
    private static final class Peer {
        private volatile List<Presence> latest = List.of();
        private PresenceChannel channel;

        int userCount() {
            return (int) latest.stream().map(Presence::username).distinct().count();
        }

        java.util.Set<String> usernames() {
            return latest.stream().map(Presence::username).collect(java.util.stream.Collectors.toSet());
        }

        void close() {
            channel.close();
        }
    }

    /** Polls {@code condition} until true or the timeout elapses (async scenes only; the correctness scenes are sync). */
    private static boolean awaitCondition(java.util.function.BooleanSupplier condition, long timeoutMillis) {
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

    // ---- small helpers --------------------------------------------------------------------------------------------

    private EObject create(XMIResource resource, String id, EClass type) {
        EObject o = EcoreUtil.create(type);
        resource.setID(o, id); // fix the id before the create notification so the recorder reports a stable identity
        return o;
    }

    private EStructuralFeature feature(EClass type, String name) {
        EStructuralFeature f = type.getEStructuralFeature(name);
        if (f == null) {
            throw new IllegalStateException("no feature " + name + " on " + type.getName());
        }
        return f;
    }

    @SuppressWarnings("unchecked")
    private EList<EObject> elements(EObject owner, String feature) {
        return (EList<EObject>) owner.eGet(feature(owner.eClass(), feature));
    }

    private LogMessage log(String author, String comment) {
        return new LogMessage(author, Instant.ofEpochSecond(clock++), comment);
    }

    private static int count(Project project) {
        int n = 0;
        for (var ignored : project.elementIds()) {
            n++;
        }
        return n;
    }

    private static void require(boolean condition, String what) {
        if (!condition) {
            throw new IllegalStateException("tour invariant failed: " + what);
        }
    }

    /**
     * A self-contained loopback HTTP server for the wire-only scenes: a secured {@link RepositoryService} behind a
     * {@link RepositoryHttpServer} on an ephemeral port, wired for SSE notifications, with a single {@code librarian}
     * user. {@code login()} returns a fresh authenticated {@link RepositoryHttpClient}. Closing stops the server.
     */
    private static final class EmbeddedServer implements AutoCloseable {
        private final RepositoryHttpServer server;
        private final java.net.URI baseUri;

        private EmbeddedServer(RepositoryHttpServer server, java.net.URI baseUri) {
            this.server = server;
            this.baseUri = baseUri;
        }

        static EmbeddedServer start() {
            InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser(USER, PASSWORD);
            SessionManager sessions = new SessionManager(users);
            NotificationTransport bus = new InMemoryNotificationTransport();
            RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider()).withNotifications(bus);
            SecuredRepositoryService secured =
                    new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy());
            RepositoryHttpServer server = new RepositoryHttpServer(secured, sessions, 0)
                    .withWorkerThreads(6).withNotifications(bus).withBlobStore(new InMemoryBlobStore()).start();
            return new EmbeddedServer(server, java.net.URI.create("http://localhost:" + server.port()));
        }

        RepositoryHttpClient login() {
            RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
            client.login(USER, PASSWORD);
            return client;
        }

        @Override
        public void close() {
            server.stop();
        }
    }

    private static void say(String line) {
        System.out.println(line);
    }

    /** Package-private so {@link ReadOnlyFollowerTour} can load the same metamodel without duplicating this. */
    static URI ecoreUri() {
        try {
            var url = ExtendedLibraryTour.class.getResource(ECORE);
            if (url == null) {
                throw new IllegalStateException(ECORE + " is not on the classpath");
            }
            try {
                Path onDisk = Path.of(url.toURI());
                if (Files.isRegularFile(onDisk)) {
                    return URI.createFileURI(onDisk.toAbsolutePath().toString());
                }
            } catch (RuntimeException | java.net.URISyntaxException notAFile) {
                // packaged inside a jar → fall through and copy to a temp file
            }
            Path tmp = Files.createTempFile("extlibrary", ".ecore");
            tmp.toFile().deleteOnExit();
            try (var in = ExtendedLibraryTour.class.getResourceAsStream(ECORE)) {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            }
            return URI.createFileURI(tmp.toAbsolutePath().toString());
        } catch (Exception e) {
            throw new IllegalStateException("could not locate " + ECORE, e);
        }
    }
}
