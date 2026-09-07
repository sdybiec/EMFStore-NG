package com.humanfactor.emf.repository.it.client;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.api.UpdateSpan;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.FineGrainedConflictDetection;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>High-latency transport</b> (spec §7, §14.7): Vellum is offline-first, so the question a WAN deployment
 * asks is which operations pay the network round-trip and how many. This wraps the in-process
 * {@link RepositoryEndpoint} in a {@link LatentEndpoint} that sleeps one RTT per RPC and counts round-trips,
 * then sweeps the RTT and measures four operations:
 *
 * <ul>
 *   <li><b>offline edit</b> — a burst of local edits: <b>zero</b> round-trips, so its cost is flat no matter
 *       the link — the offline-first payoff.</li>
 *   <li><b>commit</b> — one optimistic-commit RPC: ~1 × RTT.</li>
 *   <li><b>update</b> — a single {@code update} call: ~1 × RTT. It was two, {@code headOf} + {@code getChanges},
 *       because {@code getChanges} needs an explicit {@code to} and an update had to spend a call fetching the
 *       argument for the next one. The pair now travels as one {@link UpdateSpan}.</li>
 *   <li><b>sync</b> — {@code acquireLock} + {@code update} + {@code commit} +
 *       {@code releaseLock}: ~4 × RTT.</li>
 * </ul>
 *
 * The takeaway: sync-back wall-clock is (round-trips × RTT) + compute, so on a high-latency link the number
 * of round-trips per operation — not bandwidth — is what to minimize, and editing stays instant regardless.
 * The round-trip counts are exact protocol invariants and are asserted; the RTT multiplier is in the numbers.
 *
 * <p>Opt-in: {@code mvn -q test -Dtest=HighLatencyTransportBenchmarkTest -Dvellum.bench=true}. Tunables:
 * {@code -Dvellum.bench.rtts} (0,1,10,50,100,200), {@code .offlineEditOps} (100), {@code .incomingVersions} (5).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class HighLatencyTransportBenchmarkTest {

    private final String rttsCsv = System.getProperty("vellum.bench.rtts", "0,1,10,50,100,200");
    private final int offlineEditOps = Integer.getInteger("vellum.bench.offlineEditOps", 100);
    private final int incomingVersions = Integer.getInteger("vellum.bench.incomingVersions", 5);

    private static final ModelElementId LOCAL = ModelElementId.fromString("b0");  // the client edits this
    private static final ModelElementId REMOTE = ModelElementId.fromString("b1"); // the server advances this
    private final LogMessage log = new LogMessage("bench", Instant.ofEpochSecond(1_700), "latency");

    private record Op(double ms, int roundTrips) {
    }

    @Test
    void benchmarkHighLatencyTransport() {
        int[] rtts = parse(rttsCsv);
        System.out.printf("%n==== high-latency transport (offline-first: only sync round-trips pay the RTT) ====%n");
        System.out.printf("  %-9s %-15s %-16s %-16s %-16s%n",
                "RTT", "offline-edit", "commit", "update", "sync");

        for (int rtt : rtts) {
            Op offline = measureOfflineEdit(rtt);
            Op commit = measureCommit(rtt);
            Op update = measureUpdate(rtt);
            Op sync = measureSync(rtt);

            System.out.printf("  %-9s %-15s %-16s %-16s %-16s%n", rtt + " ms",
                    String.format("%.2f ms", offline.ms()),
                    cell(commit), cell(update), cell(sync));

            // Exact protocol round-trip counts — the invariant that makes RTT cost predictable.
            assertEquals(0, offline.roundTrips(), "offline editing must make no round-trips");
            assertEquals(1, commit.roundTrips(), "commit is one round-trip");
            assertEquals(1, update.roundTrips(),
                    "update is one call: the head and the span to it come back together, and a client that still "
                            + "pays two is falling back to the RepositoryEndpoint default rather than using a "
                            + "transport that implements the route");
            assertEquals(4, sync.roundTrips(), "sync is lock + update + commit + unlock");
        }

        // The offline-first guarantee: at a high RTT, a local edit burst still costs far less than one sync.
        int hi = rtts[rtts.length - 1];
        if (hi >= 50) {
            assertTrue(measureOfflineEdit(hi).ms() < measureCommit(hi).ms(),
                    "offline editing must not pay the network RTT");
        }
    }

    // ---- the four operations --------------------------------------------------

    /** A burst of local edits recorded into the workspace — no server contact at all. */
    private Op measureOfflineEdit(int rtt) {
        RepositoryService server = seededServer();
        LatentEndpoint endpoint = new LatentEndpoint(server, rtt);
        ProjectSpace ps = new ProjectSpace("p", project(), VersionId.of("v0"));
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(ps);
        endpoint.roundTrips.set(0);
        long t = System.nanoTime();
        for (int i = 0; i < offlineEditOps; i++) {
            recorder.setAttribute(LOCAL, "f" + i, "v" + i);
        }
        double ms = (System.nanoTime() - t) / 1e6;
        assertTrue(ps.hasPendingOperations(), "the burst should produce pending work");
        return new Op(ms, endpoint.roundTrips.get());
    }

    /** Commit a pending batch against an up-to-date head: a single optimistic-commit RPC. */
    private Op measureCommit(int rtt) {
        RepositoryService server = seededServer();
        VersionId head = server.headOf("p", Branch.DEFAULT);
        LatentEndpoint endpoint = new LatentEndpoint(server, rtt);
        ProjectSpace ps = new ProjectSpace("p", project(), head);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(ps);
        recorder.setAttribute(LOCAL, "title", "edited");
        SynchronizationController ctrl = new SynchronizationController(endpoint, ps);

        endpoint.roundTrips.set(0);
        long t = System.nanoTime();
        CommitResult result = ctrl.commit(log);
        double ms = (System.nanoTime() - t) / 1e6;
        assertEquals(CommitResult.Status.COMMITTED, result.status());
        return new Op(ms, endpoint.roundTrips.get());
    }

    /** Pull an incoming span into a client with no local pending: headOf + getChanges. */
    private Op measureUpdate(int rtt) {
        RepositoryService server = seededServer();
        VersionId base = server.headOf("p", Branch.DEFAULT);
        advanceServer(server, base);
        LatentEndpoint endpoint = new LatentEndpoint(server, rtt);
        ProjectSpace ps = new ProjectSpace("p", project(), base);
        SynchronizationController ctrl = new SynchronizationController(endpoint, ps);

        endpoint.roundTrips.set(0);
        long t = System.nanoTime();
        UpdateResult result = ctrl.update();
        double ms = (System.nanoTime() - t) / 1e6;
        assertEquals(UpdateResult.Status.UPDATED, result.status());
        return new Op(ms, endpoint.roundTrips.get());
    }

    /** Locked update + commit with disjoint local pending: lock + update + commit + unlock. */
    private Op measureSync(int rtt) {
        RepositoryService server = seededServer();
        VersionId base = server.headOf("p", Branch.DEFAULT);
        advanceServer(server, base);
        LatentEndpoint endpoint = new LatentEndpoint(server, rtt);
        ProjectSpace ps = new ProjectSpace("p", project(), base);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(ps);
        recorder.setAttribute(LOCAL, "title", "edited"); // disjoint from the server's REMOTE edits → no conflict
        SynchronizationController ctrl = new SynchronizationController(endpoint, ps, Branch.DEFAULT,
                new FineGrainedConflictDetection(), "client");

        endpoint.roundTrips.set(0);
        long t = System.nanoTime();
        SyncResult result = ctrl.sync(log);
        double ms = (System.nanoTime() - t) / 1e6;
        assertEquals(SyncResult.Status.SYNCED, result.status());
        return new Op(ms, endpoint.roundTrips.get());
    }

    // ---- fixtures -------------------------------------------------------------

    private RepositoryService seededServer() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share("p", project(), log);
        return service;
    }

    /** Advances the server head by {@code incomingVersions}, each editing REMOTE with a fresh feature. */
    private void advanceServer(RepositoryService server, VersionId base) {
        VersionId head = base;
        for (int v = 0; v < incomingVersions; v++) {
            ChangePackage cp = new ChangePackage(
                    List.of(new com.humanfactor.emf.repository.operation.AttributeOperation(REMOTE, "sf" + v, null, "s" + v)),
                    log);
            head = server.commit("p", Branch.DEFAULT, head, cp, log, "server").id();
        }
    }

    private static InMemoryProject project() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(LOCAL, "Book"));
        p.addElement(ModelElement.create(REMOTE, "Book"));
        return p;
    }

    private static String cell(Op op) {
        return String.format("%.2f ms (%drt)", op.ms(), op.roundTrips());
    }

    private static int[] parse(String csv) {
        String[] parts = csv.split(",");
        int[] rtts = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            rtts[i] = Integer.parseInt(parts[i].trim());
        }
        java.util.Arrays.sort(rtts);
        return rtts;
    }

    /**
     * A {@link RepositoryEndpoint} decorator that models a network link: each RPC sleeps one round-trip time
     * and increments a counter, so wall-clock reflects (round-trips × RTT) and the round-trips are countable.
     */
    private static final class LatentEndpoint implements RepositoryEndpoint {
        private final RepositoryEndpoint delegate;
        private final long rttMillis;
        private final AtomicInteger roundTrips = new AtomicInteger();

        LatentEndpoint(RepositoryEndpoint delegate, long rttMillis) {
            this.delegate = delegate;
            this.rttMillis = rttMillis;
        }

        private void hop() {
            roundTrips.incrementAndGet();
            if (rttMillis > 0) {
                try {
                    Thread.sleep(rttMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                }
            }
        }

        @Override
        public Version commit(String projectId, String branch, VersionId expectedBase,
                              ChangePackage changePackage, LogMessage log, String owner) {
            hop();
            return delegate.commit(projectId, branch, expectedBase, changePackage, log, owner);
        }

        @Override
        public Version commit(String projectId, String branch, VersionId expectedBase,
                              ChangePackage changePackage, LogMessage log, String owner, CommitToken token) {
            hop();
            return delegate.commit(projectId, branch, expectedBase, changePackage, log, owner, token);
        }

        @Override
        public VersionId headOf(String projectId, String branch) {
            hop();
            return delegate.headOf(projectId, branch);
        }

        @Override
        public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
            hop();
            return delegate.getChanges(projectId, from, to);
        }

        /**
         * One hop, because this models a transport that <em>implements</em> the update route.
         *
         * <p>Without this override the decorator would inherit {@code RepositoryEndpoint}'s default, which composes
         * {@code headOf} + {@code getChanges} and would therefore hop twice — and the benchmark would faithfully
         * report the old cost while the JSON and Hessian ports were paying the new one. That is the shape of the
         * §2.6 mistake: an instrument that measures the fallback and is read as measuring the deployment.
         */
        @Override
        public UpdateSpan update(String projectId, String branch, VersionId base) {
            hop();
            return delegate.update(projectId, branch, base);
        }

        @Override
        public LockToken acquireLock(String projectId, String owner) {
            hop();
            return delegate.acquireLock(projectId, owner);
        }

        @Override
        public void releaseLock(String projectId, LockToken token) {
            hop();
            delegate.releaseLock(projectId, token);
        }
    }
}
