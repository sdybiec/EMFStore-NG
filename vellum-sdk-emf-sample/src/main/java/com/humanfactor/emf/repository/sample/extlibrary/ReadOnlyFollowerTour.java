package com.humanfactor.emf.repository.sample.extlibrary;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.event.InMemoryNotificationTransport;
import com.humanfactor.emf.repository.event.NotificationTransport;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;

/**
 * A narrated, headless demonstration of the <b>read-only model follower</b> — how an application serves high-volume
 * reads of a Vellum-hosted model without polling the repository, and without the CQRS projection. The runnable
 * companion to {@code docs/design/read-only-model-followers.md}; the follower itself is {@link ModelFollower}.
 *
 * <p>The scenario: one Extended Library catalog is edited by a curator and read by three application nodes — a search
 * indexer, a reporting service, and a public catalog API. Each node attaches a {@link ModelFollower}, which checks the
 * project out exactly once and then tails the deltas. All three then answer their own read traffic from memory.
 *
 * <p><b>What the transcript proves</b>, in order, each assertion enforced by {@code require}:
 *
 * <ol>
 *   <li><b>Cold start is once.</b> Three followers, three checkouts, and no checkout ever again.</li>
 *   <li><b>Push converges the replicas.</b> The curator commits; every follower reaches the new head and reads the
 *       new value, without asking for the model again.</li>
 *   <li><b>Reads are local.</b> Tens of thousands of reads are served while the round-trip count stays at the number
 *       of <em>commits</em>. Read volume and repository load are decoupled — that is the entire point.</li>
 *   <li><b>The delta is a delta.</b> The operation span that carried the change is compared against the element count
 *       of the model it updated; per-commit cost tracks the edit, not the model.</li>
 *   <li><b>Reads survive a repository outage.</b> The server is stopped outright. Reads keep answering from the last
 *       good version, and the version stamp stops advancing — stale, never wrong, and visibly so.</li>
 *   <li><b>The replica self-heals.</b> The server comes back, the curator commits again, and the followers catch up on
 *       their own — via the reconnecting push channel or the periodic reconcile, whichever arrives first. The
 *       transcript reports which one did it.</li>
 * </ol>
 *
 * <p>Nothing here is mocked: a real {@link RepositoryHttpServer} on a loopback port, real SSE streams, a real
 * checkout, and real {@code getChanges} spans. The one concession to being a sample is the in-memory persistence
 * provider — deliberately kept across the restart, so scene 5 stops a <em>server</em>, not a database.
 */
public final class ReadOnlyFollowerTour {

    private static final String PROJECT_ID = "library-catalog";
    private static final String USER = "catalog-reader";
    private static final String PASSWORD = "pw";
    private static final int BOOKS = 200;

    /** Short so the transcript does not idle; a real follower's reconcile is the staleness bound you can tolerate. */
    private static final Duration RECONCILE_EVERY = Duration.ofMillis(250);

    private static final ModelElementId FEATURED = ModelElementId.fromString("b0");
    private static final String RETITLED = "The Litigators (second edition)";
    private static final String RETITLED_AGAIN = "The Litigators (third edition)";

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final EPackage extlib;
    private final EClass libraryClass;
    private final EClass bookClass;
    private final EClass writerClass;
    private long clock = 2_000; // deterministic commit timestamps; never Instant.now()

    public ReadOnlyFollowerTour() {
        this.extlib = mapper.loadMetamodel(mapper.newResourceSet(), ExtendedLibraryTour.ecoreUri()).get(0);
        this.libraryClass = (EClass) extlib.getEClassifier("Library");
        this.bookClass = (EClass) extlib.getEClassifier("Book");
        this.writerClass = (EClass) extlib.getEClassifier("Writer");
    }

    public static void main(String[] args) {
        TourResult result = new ReadOnlyFollowerTour().run();
        if (!result.converged() || !result.survivedOutage() || !result.recovered()) {
            throw new IllegalStateException("the follower tour did not hold — see the transcript above");
        }
    }

    /**
     * The outcome of a run — enough for a test to assert on without re-reading the transcript.
     *
     * @param converged      every follower reached the curator's head and read the committed value
     * @param followers      how many replicas were attached
     * @param readsServed    read functions answered from local memory across all followers
     * @param roundTrips     operations that actually went to the server (pushed updates + reconciles)
     * @param spanOperations operations in the change span that carried the edit
     * @param modelElements  elements in the model that span updated
     * @param survivedOutage reads kept answering while the server was stopped
     * @param recovered      the followers caught back up once the server returned
     * @param healedBy       which channel delivered the recovery — {@code "push"} or {@code "reconcile"}
     */
    public record TourResult(boolean converged, int followers, long readsServed, long roundTrips, int spanOperations,
                             int modelElements, boolean survivedOutage, boolean recovered, String healedBy) {}

    /** Runs the full narrated demonstration and returns its outcome. */
    public TourResult run() {
        say("=== Vellum — read-only model followers ===");

        // The store, the session registry and the ACLs outlive the server process in scene 5, so the restart is a
        // *server* restart against surviving state — what a rolling deploy or a crash-and-recover looks like. (Hand
        // the server a fresh ACL strategy instead and the followers come back to a 403: the project's grants live in
        // the authorization store, not in the version log.)
        PersistenceProvider store = new InMemoryPersistenceProvider();
        SessionManager sessions = new SessionManager(new InMemoryAuthenticationStrategy().addUser(USER, PASSWORD));
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy();

        Server server = Server.start(store, sessions, acl, 0);
        int port = server.port();
        List<ModelFollower> followers = new ArrayList<>();
        try {
            // ---- Scene 1: seed the catalog, then attach three followers -------------------------------------------
            RepositoryHttpClient curatorClient = server.login();
            Project seeded = mapper.toProject(buildCatalog());
            VersionId shared = curatorClient.share(PROJECT_ID, seeded, log("curator", "seed the catalog"));
            int elements = count(seeded);
            say("1. Curator shared a " + elements + "-element catalog at " + shared);

            followers.add(attach("search-indexer", server));
            followers.add(attach("reporting", server));
            followers.add(attach("catalog-api", server));
            for (ModelFollower follower : followers) {
                require(shared.equals(follower.version()), follower + " starts at the shared version");
            }
            say("2. Three followers attached — one checkout each, and that is the last checkout any of them makes");

            // ---- Scene 2: the curator commits; push carries it to every replica -----------------------------------
            Curator curator = new Curator(curatorClient);
            VersionId afterFirst = curator.retitle(FEATURED, RETITLED, "second edition");
            awaitAll(followers, afterFirst, Duration.ofSeconds(20));
            boolean converged = true;
            for (ModelFollower follower : followers) {
                converged &= RETITLED.equals(follower.read(p -> p.element(FEATURED).getAttribute("title")));
            }
            require(converged, "every follower reads the curator's committed title");
            say("3. Curator committed " + afterFirst + " — all three followers converged over the push channel "
                    + "and read \"" + RETITLED + "\"");

            // ---- Scene 3: the read burst — volume that never leaves the process ------------------------------------
            // The round-trip count keeps ticking during the burst, but only because the reconcile timer fires on a
            // schedule. The falsifiable claim is that it is bounded by *elapsed time*, not by the number of reads:
            // one poll per follower per interval, plus slack for a tick already in flight.
            long before = roundTrips(followers);
            long start = System.nanoTime();
            long scanned = readBurst(followers, 20_000, 200);
            long elapsedMillis = (System.nanoTime() - start) / 1_000_000;
            long during = roundTrips(followers) - before;
            long timeBound = followers.size() * (elapsedMillis / RECONCILE_EVERY.toMillis() + 2);
            require(during <= timeBound,
                    "round-trips during the burst stayed within the reconcile cadence (" + during + " ≤ " + timeBound
                            + ") — reads contributed none of them");
            say("4. Served " + total(followers, ModelFollower.Stats::readsServed) + " reads across the three replicas "
                    + "in " + elapsedMillis + " ms on this machine (" + scanned + " elements visited); server "
                    + "round-trips during the burst: " + during + " — all of them the background reconcile timer, "
                    + "none of them a read");

            // ---- Scene 4: what a commit actually costs a replica ---------------------------------------------------
            List<AbstractOperation> span = curatorClient.getChanges(PROJECT_ID, shared, afterFirst);
            say("5. That commit cost each replica " + span.size() + " operation(s) to apply, against a model of "
                    + elements + " elements — per-commit cost tracks the edit, not the model");

            // ---- Scene 5: the repository goes away ------------------------------------------------------------------
            VersionId frozenAt = followers.get(0).version();
            server.close();
            say("6. Repository stopped.");
            long servedOffline = readBurst(followers, 5_000, 0);
            boolean stillAnswering = true;
            for (ModelFollower follower : followers) {
                stillAnswering &= RETITLED.equals(follower.read(p -> p.element(FEATURED).getAttribute("title")));
                stillAnswering &= frozenAt.equals(follower.version()); // stale, and honest about it
            }
            require(stillAnswering, "reads keep answering from the last good version while the server is down");
            say("   Reads kept answering while it was down (" + servedOffline + " more elements visited); every "
                    + "replica still stamps " + frozenAt + " — stale, never wrong, and visibly so");

            // ---- Scene 6: it comes back, and the replicas catch up by themselves ------------------------------------
            server = Server.start(store, sessions, acl, port); // same port, same data, fresh process-equivalent
            RepositoryHttpClient reconnected = server.login();
            VersionId afterSecond = new Curator(reconnected).retitle(FEATURED, RETITLED_AGAIN, "third edition");
            say("7. Repository back on the same port; curator committed " + afterSecond + " while the followers were "
                    + "still holding a dead stream");

            long pushedBefore = total(followers, ModelFollower.Stats::pushedUpdates);
            awaitAll(followers, afterSecond, Duration.ofSeconds(30));
            boolean recovered = true;
            for (ModelFollower follower : followers) {
                recovered &= RETITLED_AGAIN.equals(follower.read(p -> p.element(FEATURED).getAttribute("title")));
            }
            require(recovered, "every follower caught back up on its own");
            ModelFollower.Stats totals = totals(followers); // snapshot before the loser channel catches up
            String healedBy = totals.pushedUpdates() > pushedBefore
                    ? "push (the SSE subscription reconnected)"
                    : "reconcile (the periodic safety-net poll)";
            say("8. All three recovered with no intervention and no re-checkout — first to deliver: " + healedBy
                    + ". Whichever channel loses reconnects moments later and finds nothing to do, so the totals "
                    + "below may credit both.");

            say("   totals — reads " + totals.readsServed() + " · server round-trips " + totals.roundTrips()
                    + " (pushed " + totals.pushedUpdates() + ", reconciles " + totals.reconciles()
                    + ", failed while down " + totals.failedSyncs() + ") · version advances "
                    + totals.versionsAdvanced());
            say("   worst delay a consumer could see — fetch " + totals.maxFetchMicros() / 1000.0 + " ms (staleness, "
                    + "readers keep running) vs replay " + totals.maxApplyMicros() / 1000.0 + " ms (the read stall), "
                    + "biggest span " + totals.largestSpanOps() + " op(s). The fetch is off the reader lock on "
                    + "purpose — see docs/design/read-only-model-followers.md");
            say("=== follower tour complete ===");

            return new TourResult(converged, followers.size(), totals.readsServed(), totals.roundTrips(),
                    span.size(), elements, stillAnswering, recovered, healedBy);
        } finally {
            for (ModelFollower follower : followers) {
                follower.close();
            }
            server.close();
        }
    }

    // ---- the two roles --------------------------------------------------------------------------------------------

    private ModelFollower attach(String name, Server server) {
        return ModelFollower.attach(name, server.login(), PROJECT_ID, Branch.DEFAULT, RECONCILE_EVERY);
    }

    /** The write side: an ordinary editing client, with a recorder installed — exactly what a follower is not. */
    private final class Curator {
        private final ProjectSpace space;
        private final ApiChangeRecorder recorder = new ApiChangeRecorder();
        private final ControllerSyncGateway gateway;

        Curator(RepositoryHttpClient client) {
            CheckoutResult checkout = client.checkout(PROJECT_ID, Branch.DEFAULT);
            this.space = new ProjectSpace(PROJECT_ID, checkout.project(), checkout.version());
            this.recorder.install(space);
            this.gateway = new ControllerSyncGateway(client, space);
        }

        VersionId retitle(ModelElementId book, String title, String why) {
            recorder.setAttribute(book, "title", title);
            CommitResult committed = gateway.commit(log("curator", why));
            require(committed.status() == CommitResult.Status.COMMITTED, "the curator's commit landed");
            return committed.newVersion();
        }
    }

    // ---- read load ------------------------------------------------------------------------------------------------

    /**
     * Runs {@code pointReads} single-element lookups and {@code scans} whole-model walks, spread round-robin across
     * the followers. Returns the number of elements visited, so the transcript can report work done rather than just
     * a call count.
     */
    private static long readBurst(List<ModelFollower> followers, int pointReads, int scans) {
        long visited = 0;
        for (int i = 0; i < pointReads; i++) {
            ModelFollower follower = followers.get(i % followers.size());
            Object title = follower.read(p -> p.element(FEATURED).getAttribute("title"));
            visited += title == null ? 0 : 1;
        }
        for (int i = 0; i < scans; i++) {
            ModelFollower follower = followers.get(i % followers.size());
            visited += follower.read(ReadOnlyFollowerTour::count);
        }
        return visited;
    }

    /** Waits for every follower to reach {@code target}, polling its version stamp. */
    private static void awaitAll(List<ModelFollower> followers, VersionId target, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        for (ModelFollower follower : followers) {
            while (!target.equals(follower.version())) {
                if (System.nanoTime() > deadline) {
                    throw new IllegalStateException(follower + " did not reach " + target + " within " + timeout);
                }
                sleep(20);
            }
        }
    }

    private static long roundTrips(List<ModelFollower> followers) {
        return total(followers, ModelFollower.Stats::roundTrips);
    }

    private static long total(List<ModelFollower> followers,
                              java.util.function.ToLongFunction<ModelFollower.Stats> field) {
        long sum = 0;
        for (ModelFollower follower : followers) {
            sum += field.applyAsLong(follower.stats());
        }
        return sum;
    }

    /** Counters sum across replicas; the fetch/apply high-water marks are worst-of, not sums. */
    private static ModelFollower.Stats totals(List<ModelFollower> followers) {
        return new ModelFollower.Stats(
                total(followers, ModelFollower.Stats::readsServed),
                total(followers, ModelFollower.Stats::pushedUpdates),
                total(followers, ModelFollower.Stats::reconciles),
                total(followers, ModelFollower.Stats::versionsAdvanced),
                total(followers, ModelFollower.Stats::failedSyncs),
                worst(followers, ModelFollower.Stats::maxFetchMicros),
                worst(followers, ModelFollower.Stats::maxApplyMicros),
                worst(followers, ModelFollower.Stats::largestSpanOps));
    }

    private static long worst(List<ModelFollower> followers,
                              java.util.function.ToLongFunction<ModelFollower.Stats> field) {
        long max = 0;
        for (ModelFollower follower : followers) {
            max = Math.max(max, field.applyAsLong(follower.stats()));
        }
        return max;
    }

    // ---- the seeded catalog ---------------------------------------------------------------------------------------

    /** A deterministic Extended Library with {@value #BOOKS} books, big enough that "delta, not model" is visible. */
    private XMIResource buildCatalog() {
        ResourceSet rs = mapper.newResourceSet(extlib);
        XMIResource seed = (XMIResource) rs.createResource(URI.createURI("library-catalog.xmi"));

        EObject library = create(seed, "lib", libraryClass);
        library.eSet(feature(libraryClass, "name"), "Metropolitan Central Library");
        seed.getContents().add(library);

        EObject[] writers = new EObject[4];
        for (int w = 0; w < writers.length; w++) {
            writers[w] = create(seed, "w" + w, writerClass);
            writers[w].eSet(feature(writerClass, "firstName"), "Writer");
            writers[w].eSet(feature(writerClass, "lastName"), "Number" + w);
            seed.getContents().add(writers[w]);
        }

        addBook(library, seed, "b0", "The Litigators", 380, writers[0]);
        for (int b = 1; b < BOOKS; b++) {
            addBook(library, seed, "b" + b, "Catalog Title " + b, 120 + (b % 400), writers[b % writers.length]);
        }
        return seed;
    }

    private void addBook(EObject library, XMIResource resource, String id, String title, int pages, EObject author) {
        EObject book = create(resource, id, bookClass);
        book.eSet(feature(bookClass, "title"), title);
        book.eSet(feature(bookClass, "pages"), pages);
        elements(library, "stock").add(book);           // containment
        book.eSet(feature(bookClass, "author"), author); // bidirectional single ref
    }

    private EObject create(XMIResource resource, String id, EClass type) {
        EObject o = EcoreUtil.create(type);
        resource.setID(o, id);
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
    private EList<EObject> elements(EObject owner, String featureName) {
        return (EList<EObject>) owner.eGet(feature(owner.eClass(), featureName));
    }

    private LogMessage log(String author, String comment) {
        return new LogMessage(author, Instant.ofEpochSecond(clock++), comment);
    }

    // ---- small helpers --------------------------------------------------------------------------------------------

    private static int count(Project project) {
        int n = 0;
        for (var ignored : project.elementIds()) {
            n++;
        }
        return n;
    }

    private static void sleep(long millis) {
        try {
            TimeUnit.MILLISECONDS.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    private static void require(boolean condition, String what) {
        if (!condition) {
            throw new IllegalStateException("follower tour invariant failed: " + what);
        }
    }

    private static void say(String line) {
        System.out.println(line);
    }

    /**
     * A loopback Vellum server the tour can stop and restart. The {@link PersistenceProvider}, {@link SessionManager}
     * and {@link AclAuthorizationStrategy} are passed in and outlive it, so a restart keeps the data, the logged-in
     * sessions and the project's grants — the followers reconnect rather than re-authenticate from scratch. The
     * notification bus, by contrast, is per-server: it is live routing state, and the new server rebuilds it as
     * clients re-subscribe.
     */
    private static final class Server implements AutoCloseable {
        private final RepositoryHttpServer server;
        private final java.net.URI baseUri;

        private Server(RepositoryHttpServer server, java.net.URI baseUri) {
            this.server = server;
            this.baseUri = baseUri;
        }

        static Server start(PersistenceProvider store, SessionManager sessions, AclAuthorizationStrategy acl,
                            int port) {
            NotificationTransport bus = new InMemoryNotificationTransport();
            RepositoryService service = new RepositoryService(store).withNotifications(bus);
            SecuredRepositoryService secured = new SecuredRepositoryService(service, sessions, acl);
            RepositoryHttpServer http = new RepositoryHttpServer(secured, sessions, port)
                    .withWorkerThreads(12) // one thread per open SSE stream, plus headroom for request traffic
                    .withNotifications(bus)
                    .start();
            return new Server(http, java.net.URI.create("http://localhost:" + http.port()));
        }

        int port() {
            return server.port();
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
}
