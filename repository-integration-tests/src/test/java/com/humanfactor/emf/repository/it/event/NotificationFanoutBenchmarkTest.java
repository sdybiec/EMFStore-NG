package com.humanfactor.emf.repository.it.event;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.event.InMemoryNotificationTransport;
import com.humanfactor.emf.repository.event.VersionEvent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Notification fan-out</b> (spec §14.5): one commit notifies every subscriber watching the project. The
 * {@link InMemoryNotificationTransport} dispatches <em>synchronously on the committing thread</em>, so fan-out
 * is O(subscribers) inline work the commit pays for — a hot project with thousands of watchers taxes every
 * commit. This benchmark sweeps the subscriber count and measures both sides:
 *
 * <ul>
 *   <li><b>transport fan-out</b> — the time for one {@code publish} to reach all N subscribers, and the
 *       per-subscriber cost (which should stay ~flat: linear fan-out).</li>
 *   <li><b>commit tax</b> — commit throughput as the subscriber count grows, against a zero-subscriber
 *       baseline: how much the synchronous fan-out slows the commit path.</li>
 * </ul>
 *
 * The takeaway motivates the §14.5 note that the production binding offloads delivery to a WebSocket/SSE
 * gateway — inline fan-out does not scale to large subscriber fleets. Correctness is asserted (every publish
 * reaches exactly N subscribers); the scaling is in the printed numbers.
 *
 * <p>Opt-in: {@code mvn -q test -Dtest=NotificationFanoutBenchmarkTest -Dvellum.bench=true}. Tunables:
 * {@code -Dvellum.bench.subscribers} (1,10,100,1000,10000), {@code .commitsPerPoint} (300).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class NotificationFanoutBenchmarkTest {

    private final String subscribersCsv = System.getProperty("vellum.bench.subscribers", "1,10,100,1000,10000");
    private final int commitsPerPoint = Integer.getInteger("vellum.bench.commitsPerPoint", 300);

    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("bench", Instant.ofEpochSecond(1_700), "fanout");

    @Test
    void benchmarkNotificationFanout() {
        int[] counts = parse(subscribersCsv);
        System.out.printf("%n==== notification fan-out (synchronous in-process transport) ====%n");

        // ---- Part A: transport fan-out (isolated publish cost) ----
        System.out.printf("  transport fan-out:  %-13s %-14s %-14s %-14s%n",
                "subscribers", "fan-out", "per-sub", "deliveries/s");
        for (int n : counts) {
            InMemoryNotificationTransport transport = new InMemoryNotificationTransport();
            AtomicLong received = new AtomicLong();
            for (int i = 0; i < n; i++) {
                transport.subscribe("p", e -> received.incrementAndGet());
            }
            VersionEvent event = new VersionEvent("p", Branch.DEFAULT, VersionId.of("v1"));

            received.set(0);
            transport.publish(event);
            assertEquals(n, received.get(), "one publish must reach every subscriber");

            double fanoutNs = meanNs(50, () -> transport.publish(event));
            System.out.printf("  %-20s %-13s %-14s %-14s %-14s%n", "", n,
                    String.format("%.3f ms", fanoutNs / 1e6),
                    String.format("%.0f ns", fanoutNs / n),
                    String.format("%,.0f", n / (fanoutNs / 1e9)));
        }

        // ---- Part B: the tax on commit throughput ----
        System.out.printf("  commit tax:         %-13s %-14s %-14s%n", "subscribers", "commits/s", "vs 0-subs");
        commitThroughput(100); // warm the commit+publish path so the baseline is not measured cold
        double baseline = commitThroughput(0);
        System.out.printf("  %-20s %-13s %-14s %-14s%n", "", 0, String.format("%,.0f", baseline), "1.00x");
        for (int n : counts) {
            double rate = commitThroughput(n);
            System.out.printf("  %-20s %-13s %-14s %-14s%n", "", n,
                    String.format("%,.0f", rate), String.format("%.2fx", rate / baseline));
        }
        assertTrue(baseline > 0, "commit throughput must be positive");
    }

    /** Median of three throughput runs, so GC/JIT jitter on these microsecond commits doesn't dominate. */
    private double commitThroughput(int subscribers) {
        double[] runs = {commitThroughputOnce(subscribers), commitThroughputOnce(subscribers),
                commitThroughputOnce(subscribers)};
        java.util.Arrays.sort(runs);
        return runs[1];
    }

    /** One sequential commit-throughput run (commits/s) with {@code subscribers} listeners synchronously notified. */
    private double commitThroughputOnce(int subscribers) {
        InMemoryNotificationTransport transport = new InMemoryNotificationTransport();
        AtomicLong received = new AtomicLong();
        for (int i = 0; i < subscribers; i++) {
            transport.subscribe("t", e -> received.incrementAndGet());
        }
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider())
                .withNotifications(transport);
        VersionId base = service.share("t", oneBook(), log).id();

        int warm = Math.min(50, commitsPerPoint);
        for (int i = 0; i < warm; i++) {
            base = service.commit("t", Branch.DEFAULT, base, ops(i), log, "o").id();
        }
        received.set(0);
        long t0 = System.nanoTime();
        for (int i = 0; i < commitsPerPoint; i++) {
            base = service.commit("t", Branch.DEFAULT, base, ops(i), log, "o").id();
        }
        double seconds = (System.nanoTime() - t0) / 1e9;
        assertEquals((long) commitsPerPoint * subscribers, received.get(),
                "each committed version must fan out to every subscriber");
        return commitsPerPoint / seconds;
    }

    // ---- helpers --------------------------------------------------------------

    private ChangePackage ops(int iteration) {
        List<AbstractOperation> list = new ArrayList<>(1);
        list.add(new AttributeOperation(book, "title", null, "v" + iteration)); // constant-size element
        return new ChangePackage(list, log);
    }

    private InMemoryProject oneBook() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private static double meanNs(int iters, Runnable body) {
        int warm = Math.min(5, iters);
        for (int i = 0; i < warm; i++) {
            body.run();
        }
        long total = 0;
        for (int i = 0; i < iters; i++) {
            long t = System.nanoTime();
            body.run();
            total += System.nanoTime() - t;
        }
        return total / (double) iters;
    }

    private static int[] parse(String csv) {
        String[] parts = csv.split(",");
        int[] counts = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            counts[i] = Integer.parseInt(parts[i].trim());
        }
        java.util.Arrays.sort(counts);
        return counts;
    }
}
