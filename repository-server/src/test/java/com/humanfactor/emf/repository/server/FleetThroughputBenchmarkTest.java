package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.commit.JdbcCommitCoordinator;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.api.CommitRejectedException;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Fleet throughput scaling</b> (spec §7.1, §14.8): the dimension the concurrency harness proves
 * <em>correct</em> but never measures — does adding server nodes add commit <em>capacity</em>? A fleet of
 * separate {@link RepositoryService}s over one shared H2 datastore, each with its own
 * {@link JdbcCommitCoordinator}, is swept across fleet sizes under two workloads:
 *
 * <ul>
 *   <li><b>hot project</b> — every client commits to one branch. The coordinator serializes the critical
 *       section fleet-wide (a shared row lock), so throughput is bounded by the <b>per-project
 *       serialization ceiling</b>: more nodes add contention, not capacity, and the retry tax climbs.</li>
 *   <li><b>spread</b> — one project per client. Commits to different projects take different row locks and
 *       proceed concurrently (§14.8 isolation), so throughput <b>scales with the fleet</b> until the shared
 *       datastore saturates. This is the headroom the hot-project ceiling hides.</li>
 * </ul>
 *
 * The contrast is the point: a deployment scales by spreading load across projects, not by piling more
 * nodes onto one hot branch. Correctness is asserted (every commit lands); the scaling story is in the
 * printed commits/s, since absolute numbers are environment-bound (one JVM, in-memory H2).
 *
 * <p>Opt-in: {@code mvn -q test -Dtest=FleetThroughputBenchmarkTest -Dvellum.bench=true}. Tunables:
 * {@code -Dvellum.bench.fleetSizes} (1,2,4,8), {@code .threadsPerNode} (2), {@code .commitsPerThread} (150),
 * {@code .opsPerCommit} (5).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class FleetThroughputBenchmarkTest {

    private final String fleetSizesCsv = System.getProperty("vellum.bench.fleetSizes", "1,2,4,8");
    private final int threadsPerNode = Integer.getInteger("vellum.bench.threadsPerNode", 2);
    private final int commitsPerThread = Integer.getInteger("vellum.bench.commitsPerThread", 150);
    private final int opsPerCommit = Integer.getInteger("vellum.bench.opsPerCommit", 5);

    private static int dbSeq = 0;
    private final LogMessage log = new LogMessage("bench", Instant.ofEpochSecond(1_700), "fleet");

    private record Result(int fleet, int threads, int commits, int retries, double commitsPerSec) {
    }

    @Test
    void benchmarkFleetThroughput() {
        int[] fleetSizes = parse(fleetSizesCsv);
        System.out.printf("%n==== fleet throughput scaling (%d cores; %d threads/node, %,d commits/thread) ====%n",
                Runtime.getRuntime().availableProcessors(), threadsPerNode, commitsPerThread);

        warmup(); // JIT the commit path + first-connection schema init before timing

        System.out.println("  hot project — all clients to one branch (per-project serialization ceiling):");
        List<Result> hot = new ArrayList<>();
        for (int fleet : fleetSizes) {
            hot.add(runHot(fleet));
        }
        printRows(hot);

        System.out.println("  spread — one project per client (cross-project parallelism):");
        List<Result> spread = new ArrayList<>();
        for (int fleet : fleetSizes) {
            spread.add(runSpread(fleet));
        }
        printRows(spread);

        // Correctness: every commit eventually lands under both workloads. Scaling is read from the numbers,
        // not asserted (absolute rates are environment-bound), but disjoint projects must never contend, so
        // the spread workload takes no retries at all.
        for (Result r : hot) {
            assertEquals(r.threads() * commitsPerThread, r.commits(), "every hot-project commit must land");
            assertTrue(r.commitsPerSec() > 0, "hot throughput must be positive");
        }
        for (Result r : spread) {
            assertEquals(r.threads() * commitsPerThread, r.commits(), "every spread commit must land");
            assertEquals(0, r.retries(), "disjoint projects must never reject a commit");
        }
    }

    private void printRows(List<Result> rows) {
        System.out.printf("    %-7s %-9s %-13s %-16s %-9s%n", "fleet", "threads", "commits/s", "retries/commit", "speedup");
        double baseline = rows.get(0).commitsPerSec();
        for (Result r : rows) {
            System.out.printf("    %-7d %-9d %-,13.0f %-16.2f %-9s%n",
                    r.fleet(), r.threads(), r.commitsPerSec(),
                    r.retries() / (double) Math.max(1, r.commits()),
                    String.format("%.2fx", r.commitsPerSec() / baseline));
        }
    }

    // ---- hot project: one branch, fleet-wide serialized -----------------------

    private Result runHot(int fleet) {
        int threads = fleet * threadsPerNode;
        List<RepositoryService> nodes = fleet(newDatabase(), fleet);

        InMemoryProject seed = new InMemoryProject();
        for (int t = 0; t < threads; t++) {
            seed.addElement(ModelElement.create(ModelElementId.fromString("e" + t), "Book"));
        }
        nodes.get(0).share("hot", seed, log);

        AtomicInteger commits = new AtomicInteger();
        AtomicInteger retries = new AtomicInteger();
        long wall = runThreads(threads, t -> {
            RepositoryService node = nodes.get(t % nodes.size());
            String mine = "e" + t; // disjoint element → pure stale-base contention, never a hard conflict
            VersionId base = node.headOf("hot", Branch.DEFAULT);
            // RETRY-POLICY: none, deliberately, and this is the one place in the tree where that is the point. The
            // number being measured is the per-project serialization ceiling and the retry tax that climbs with
            // fleet size; a backoff here would measure the backoff schedule instead. It is also the load generator
            // that produced the finding SyncRetry exists for — 100 clients spinning on one project — so it has to
            // keep spinning. Nothing is lost: the loop is unbounded, so every commit still lands.
            for (int i = 0; i < commitsPerThread; i++) {
                ChangePackage cp = ops(mine, i);
                while (true) {
                    try {
                        base = node.commit("hot", Branch.DEFAULT, base, cp, log, "o" + t).id();
                        commits.incrementAndGet();
                        break;
                    } catch (CommitRejectedException rejected) {
                        retries.incrementAndGet();
                        base = node.headOf("hot", Branch.DEFAULT); // someone else advanced the head; retry
                    }
                }
            }
        });
        return new Result(fleet, threads, commits.get(), retries.get(), commits.get() / (wall / 1e9));
    }

    // ---- spread: one project per client, no contention ------------------------

    private Result runSpread(int fleet) {
        int threads = fleet * threadsPerNode;
        List<RepositoryService> nodes = fleet(newDatabase(), fleet);
        for (int t = 0; t < threads; t++) {
            nodes.get(t % nodes.size()).share("p" + t, oneBook(), log);
        }

        AtomicInteger commits = new AtomicInteger();
        long wall = runThreads(threads, t -> {
            RepositoryService node = nodes.get(t % nodes.size());
            String proj = "p" + t;
            VersionId base = node.headOf(proj, Branch.DEFAULT);
            for (int i = 0; i < commitsPerThread; i++) {
                base = node.commit(proj, Branch.DEFAULT, base, ops("b0", i), log, "o").id();
                commits.incrementAndGet();
            }
        });
        return new Result(fleet, threads, commits.get(), 0, commits.get() / (wall / 1e9));
    }

    // ---- fixtures / helpers ---------------------------------------------------

    private void warmup() {
        int saved = dbSeq;
        runHot(2);
        runSpread(2);
        dbSeq = saved + 100; // keep warmup db names from colliding with the measured runs
    }

    /** A fleet of {@code size} nodes: separate services + coordinators, all over the one shared datastore. */
    private static List<RepositoryService> fleet(JdbcDataSource ds, int size) {
        List<RepositoryService> nodes = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            nodes.add(new RepositoryService(new JdbcPersistenceProvider(ds))
                    .withCommitCoordinator(new JdbcCommitCoordinator(ds)));
        }
        return nodes;
    }

    private static JdbcDataSource newDatabase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:fleet-" + (++dbSeq) + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    // A fixed set of features overwritten each iteration, so the element does not grow — every commit is the
    // same constant cost regardless of how many precede it.
    private ChangePackage ops(String elementId, int iteration) {
        List<AbstractOperation> list = new ArrayList<>(opsPerCommit);
        ModelElementId id = ModelElementId.fromString(elementId);
        for (int j = 0; j < opsPerCommit; j++) {
            list.add(new AttributeOperation(id, "f" + j, null, "v" + iteration));
        }
        return new ChangePackage(list, log);
    }

    private InMemoryProject oneBook() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(ModelElementId.fromString("b0"), "Book"));
        return p;
    }

    private static int[] parse(String csv) {
        String[] parts = csv.split(",");
        int[] sizes = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            sizes[i] = Integer.parseInt(parts[i].trim());
        }
        Arrays.sort(sizes);
        return sizes;
    }

    private static long runThreads(int n, java.util.function.IntConsumer body) {
        Thread[] pool = new Thread[n];
        CountDownLatch ready = new CountDownLatch(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Throwable> failures = new ArrayList<>();
        for (int t = 0; t < n; t++) {
            int id = t;
            pool[t] = new Thread(() -> {
                ready.countDown();
                try {
                    go.await();
                    body.accept(id);
                } catch (Throwable e) {
                    synchronized (failures) {
                        failures.add(e);
                    }
                }
            });
            pool[t].start();
        }
        try {
            ready.await();
            long start = System.nanoTime();
            go.countDown();
            for (Thread thread : pool) {
                thread.join();
            }
            if (!failures.isEmpty()) {
                throw new AssertionError("worker failed", failures.get(0));
            }
            return System.nanoTime() - start;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }
}
