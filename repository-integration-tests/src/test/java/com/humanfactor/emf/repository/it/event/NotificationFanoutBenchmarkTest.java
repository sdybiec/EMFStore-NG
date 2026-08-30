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
import java.time.Duration;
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
    /**
     * Commits per measured window. The default was 300, which at the ~100,000 commits/s this path actually
     * reaches is a <b>3 ms</b> window — short enough that scheduling and compilation noise dominate completely,
     * and taking the median of three such windows does not help, because all three are noise. That is what
     * produced the impossible readings this section used to print (commits appearing to get three times faster
     * with ten thousand subscribers attached). 5,000 gives roughly a 50 ms window at that rate, and half a second
     * if the path is ten times slower than measured here — still a few seconds for the whole sweep.
     */
    private final int commitsPerPoint = Integer.getInteger("vellum.bench.commitsPerPoint", 5_000);

    /** Fan-outs the bounded queue discarded during the most recent measured point. */
    private long lastDropped;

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
            // direct(), not the async default. Two things broke when publish moved off the committing thread
            // (4754b3b) and this gated benchmark was not run again: the assertion below became a race, and —
            // worse, because it fails silently — meanNs() started timing a bounded-queue offer rather than the
            // fan-out this section claims to measure, which would have reported a flat per-subscriber cost no
            // matter how many subscribers there were. direct() is what the transport's own javadoc prescribes
            // for "a test that publishes and then asserts immediately".
            InMemoryNotificationTransport transport = InMemoryNotificationTransport.direct();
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
        //
        // READ THE RATIO WITH SUSPICION. Three confounds were removed here — the baseline is now measured beside
        // each point rather than once up front, the window went from 300 commits (~3 ms, pure noise) to 5,000,
        // and the discard count is printed because a saturated queue is a real regime change. The ratio is still
        // not stable: the same subscriber count has produced 1.44x and 4.36x on consecutive runs of this file,
        // and the discard counts do not track the ratio (995 drops at 1.01x, one drop at 4.36x), which rules out
        // queue saturation as the explanation. Run-to-run variance simply exceeds the effect.
        //
        // What that means: the per-subscriber *fan-out* cost in part A is a real measurement, and the discard
        // column is a real signal. The "vs 0-subs" column is not, on this machine, evidence of anything, and a
        // trustworthy version needs a proper harness — forked JVMs, controlled warm-up, many iterations, reported
        // variance — not a larger constant here. It is left printing because the discard column beside it is
        // worth having, and because a number labelled unreliable is safer than a number quietly removed.
        //
        // Each point is measured against a baseline taken *beside it*, not once up front. Measuring the baseline
        // first and then sweeping upward reports the JIT warming, not the subscriber cost: this benchmark used to
        // print 0.71x at one subscriber rising monotonically to 2.75x at ten thousand — that is, it claimed
        // commits get nearly three times *faster* when ten thousand listeners are attached. The ratios tracked
        // position in the sequence and plateaued at the end, which is what JIT saturation looks like. A single
        // warm-up call was not enough, and no assertion here could have noticed, because every number was a
        // plausible throughput.
        System.out.printf("  commit tax:         %-13s %-14s %-14s %-12s %-10s%n",
                "subscribers", "commits/s", "0-sub beside it", "vs 0-subs", "dropped");
        commitThroughput(100); // warm the commit+publish path before any number is kept
        double firstBaseline = commitThroughput(0);
        System.out.printf("  %-20s %-13s %-14s %-14s %-12s %-10s%n", "", 0,
                String.format("%,.0f", firstBaseline), String.format("%,.0f", firstBaseline), "1.00x", "0");
        for (int n : counts) {
            double adjacent = commitThroughput(0); // re-measured here, so drift affects both halves alike
            lastDropped = 0;
            double rate = commitThroughput(n);
            System.out.printf("  %-20s %-13s %-14s %-14s %-12s %-10s%n", "", n,
                    String.format("%,.0f", rate), String.format("%,.0f", adjacent),
                    String.format("%.2fx", rate / adjacent), String.format("%,d", lastDropped));
        }
        assertTrue(firstBaseline > 0, "commit throughput must be positive");
    }

    /** Median of three throughput runs, so GC/JIT jitter on these microsecond commits doesn't dominate. */
    private double commitThroughput(int subscribers) {
        double[] runs = {commitThroughputOnce(subscribers), commitThroughputOnce(subscribers),
                commitThroughputOnce(subscribers)};
        java.util.Arrays.sort(runs);
        return runs[1];
    }

    /**
     * One sequential commit-throughput run (commits/s) with {@code subscribers} listeners attached.
     *
     * <p>Deliberately the <b>asynchronous</b> transport, because that is what a server runs: since 4754b3b the
     * committing thread pays one bounded-queue offer and fan-out happens on a dispatcher thread. So a commit tax
     * that stays near flat as subscribers grow is not a broken measurement here — it is the redesign working, and
     * it is the number this section exists to show.
     */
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
        // Drain the warm-up before zeroing the counter. Its last fan-outs are still queued on the dispatcher,
        // and an asynchronous publish does not stop being in flight because the caller reset a counter — the
        // first version of this fix over-counted by exactly one warm-up event times the subscriber count.
        drain(transport);
        received.set(0);
        long droppedBefore = transport.dropped();
        long t0 = System.nanoTime();
        for (int i = 0; i < commitsPerPoint; i++) {
            base = service.commit("t", Branch.DEFAULT, base, ops(i), log, "o").id();
        }
        double seconds = (System.nanoTime() - t0) / 1e9;

        // Drain before counting: publish is asynchronous, so reading the counter here without waiting would
        // race the dispatcher — which is what this assertion used to do, and why it failed the first time this
        // gated benchmark was run after 4754b3b.
        drain(transport);

        // And assert what the transport actually promises. It is documented best-effort / at-most-once over a
        // bounded queue that discards the oldest when full, and it counts what it discarded — so "every commit
        // reached every subscriber" is not a property it has. What must hold is that nothing vanished
        // unaccounted for: delivered plus dropped covers every published fan-out. That still fails loudly if
        // fan-out actually loses events, which is the thing worth guarding.
        long dropped = transport.dropped() - droppedBefore;
        lastDropped = Math.max(lastDropped, dropped);
        assertEquals((long) commitsPerPoint * subscribers, received.get() + dropped * subscribers,
                "every published fan-out must be either delivered to each subscriber or counted as dropped");
        return commitsPerPoint / seconds;
    }

    // ---- helpers --------------------------------------------------------------

    /** Waits for the dispatcher to deliver everything published so far. */
    private static void drain(InMemoryNotificationTransport transport) {
        try {
            assertTrue(transport.awaitDelivered(Duration.ofSeconds(30)), "dispatcher must drain");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while draining the dispatcher", e);
        }
    }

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
