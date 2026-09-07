package com.humanfactor.emf.repository.sample.extlibrary;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.event.InMemoryNotificationTransport;
import com.humanfactor.emf.repository.event.NotificationTransport;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A diagnostic for the question <b>"what delays will my consumers actually see?"</b> — the measuring companion to
 * {@code docs/design/read-only-model-followers.md} §"What delays consumers see".
 *
 * <p>It stands up a loopback server, attaches one {@link ModelFollower}, points a reader thread at it, and lands a
 * deliberately <b>large change package</b> ({@value #OPS} operations against a {@value #ELEMENTS}-element model). It
 * then reports the two delays that matter, which are not the same delay and do not have the same cause:
 *
 * <ul>
 *   <li><b>staleness</b> — how long consumers keep reading the <em>previous</em> version. Dominated by fetching the
 *       span, which happens off the reader lock, so readers run at full speed throughout it.</li>
 *   <li><b>read stall</b> — how long a read actually blocks, which is only the replay of the span under the write
 *       lock. This is the number that grows with change-package size and the one to watch.</li>
 * </ul>
 *
 * <p>Run it against numbers that match your own deployment (model size, span size, and — most importantly — a real
 * network and datastore rather than loopback and an in-memory store, both of which flatter the fetch):
 *
 * <pre>{@code
 * mvn -q -pl vellum-sdk-emf-sample -am exec:java \
 *     -Dexec.mainClass=com.humanfactor.emf.repository.sample.extlibrary.FollowerDelayProbe
 * }</pre>
 *
 * <p>The reader thread's own worst-read figure is printed too, but treat it as a noise floor rather than a
 * measurement: it picks up JIT and GC pauses that have nothing to do with the follower. The follower's own
 * instrumentation ({@link ModelFollower.Stats#maxFetchMicros()} / {@link ModelFollower.Stats#maxApplyMicros()}) is
 * the honest split, which is exactly why those counters exist.
 */
public final class FollowerDelayProbe {

    private static final String PROJECT = "delay-probe";
    private static final int ELEMENTS = 5_000;
    private static final int OPS = 4_000;

    public static void main(String[] args) throws Exception {
        SessionManager sessions = new SessionManager(new InMemoryAuthenticationStrategy().addUser("u", "p"));
        NotificationTransport bus = new InMemoryNotificationTransport();
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider()).withNotifications(bus);
        RepositoryHttpServer server = new RepositoryHttpServer(
                new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy()), sessions, 0)
                .withWorkerThreads(8).withNotifications(bus).start();
        java.net.URI base = java.net.URI.create("http://localhost:" + server.port());

        RepositoryHttpClient writerClient = login(base);
        writerClient.share(PROJECT, seed(), new LogMessage("w", Instant.ofEpochSecond(1), "seed"));

        try (ModelFollower follower = ModelFollower.attach("probe", login(base), PROJECT, Branch.DEFAULT,
                Duration.ofSeconds(60))) {

            AtomicBoolean running = new AtomicBoolean(true);
            AtomicLong maxStallMicros = new AtomicLong();
            AtomicLong readCount = new AtomicLong();
            Thread reader = new Thread(() -> {
                while (running.get()) {
                    long t0 = System.nanoTime();
                    follower.read(p -> p.element(ModelElementId.fromString("e0")).getAttribute("v"));
                    long micros = (System.nanoTime() - t0) / 1_000;
                    readCount.incrementAndGet();
                    maxStallMicros.accumulateAndGet(micros, Math::max);
                }
            }, "probe-reader");
            reader.setDaemon(true);
            reader.start();

            Thread.sleep(300); // let the reader establish a quiet-state baseline
            long quietMax = maxStallMicros.getAndSet(0);
            long quietReads = readCount.getAndSet(0);

            // A big change package: OPS attribute writes in one commit.
            CheckoutResult co = writerClient.checkout(PROJECT, Branch.DEFAULT);
            ProjectSpace writerSpace = new ProjectSpace(PROJECT, co.project(), co.version());
            ApiChangeRecorder recorder = new ApiChangeRecorder();
            recorder.install(writerSpace);
            for (int i = 0; i < OPS; i++) {
                recorder.setAttribute(ModelElementId.fromString("e" + i), "v", "bulk-" + i);
            }
            long commitStart = System.nanoTime();
            new ControllerSyncGateway(writerClient, writerSpace)
                    .commit(new LogMessage("w", Instant.ofEpochSecond(2), "bulk edit"));
            long commitMillis = (System.nanoTime() - commitStart) / 1_000_000;

            long waitStart = System.nanoTime();
            while (!"bulk-0".equals(follower.read(p -> p.element(ModelElementId.fromString("e0"))
                    .getAttribute("v")))) {
                Thread.sleep(2);
                if (System.nanoTime() - waitStart > 60_000_000_000L) {
                    throw new IllegalStateException("follower never caught up");
                }
            }
            long stalenessMillis = (System.nanoTime() - waitStart) / 1_000_000;
            running.set(false);
            reader.join(2_000);

            System.out.println("model elements ............ " + ELEMENTS);
            System.out.println("ops in the change package . " + OPS);
            System.out.println("writer commit .............. " + commitMillis + " ms");
            System.out.println("quiet-state reads .......... " + quietReads + ", worst read " + quietMax + " us");
            System.out.println("reads during the update .... " + readCount.get());
            System.out.println("WORST READER STALL ......... " + maxStallMicros.get() / 1000.0 + " ms");
            System.out.println("staleness (commit visible) . " + stalenessMillis + " ms after the event");

            // Decompose the update: how much of that stall is fetching the span vs applying it? The fetch is one
            // call and is timed as one — timing only getChanges, with headOf already paid outside the clock, would
            // under-report the fetch by a whole round trip and quietly flatter the protocol this probe measures.
            var from = co.version();
            long t = System.nanoTime();
            var fetched = writerClient.update(PROJECT, Branch.DEFAULT, from);
            long fetchMillis = (System.nanoTime() - t) / 1_000_000;
            var head = fetched.head();
            var span = fetched.operations();

            Project scratch = writerClient.checkoutVersion(PROJECT, from).project();
            t = System.nanoTime();
            for (var op : span) {
                op.apply(scratch);
            }
            long applyMillis = (System.nanoTime() - t) / 1_000_000;

            Project toCopy = writerClient.checkout(PROJECT, Branch.DEFAULT).project();
            t = System.nanoTime();
            toCopy.copy();
            long copyMillis = (System.nanoTime() - t) / 1_000_000;

            System.out.println("  standalone fetch ......... " + fetchMillis + " ms (" + span.size() + " ops)");
            System.out.println("  standalone apply ......... " + applyMillis + " ms");
            System.out.println("  Project.copy() (model) ... " + copyMillis + " ms");

            // The follower's own instrumentation — this is the honest split, uncontaminated by the reader thread's
            // GC noise: fetch is staleness (readers run through it), apply is the stall (readers are blocked).
            var s = follower.stats();
            System.out.println("FOLLOWER-REPORTED:");
            System.out.println("  worst fetch (staleness) .. " + s.maxFetchMicros() / 1000.0 + " ms");
            System.out.println("  worst apply (READ STALL) . " + s.maxApplyMicros() / 1000.0 + " ms");
            System.out.println("  biggest span ............. " + s.largestSpanOps() + " ops");
        } finally {
            server.stop();
        }
    }

    private static RepositoryHttpClient login(java.net.URI base) {
        RepositoryHttpClient client = new RepositoryHttpClient(base, HttpClient.newHttpClient());
        client.login("u", "p");
        return client;
    }

    private static Project seed() {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < ELEMENTS; i++) {
            InMemoryModelElement e = new InMemoryModelElement(ModelElementId.fromString("e" + i), "Node");
            e.setAttribute("v", "seed-" + i);
            project.addElement(e);
        }
        return project;
    }
}
