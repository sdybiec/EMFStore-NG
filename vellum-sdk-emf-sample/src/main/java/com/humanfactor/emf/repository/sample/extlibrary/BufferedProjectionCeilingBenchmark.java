package com.humanfactor.emf.repository.sample.extlibrary;

import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

/**
 * <b>Where does a buffered incremental EMF projection actually saturate?</b> — the measured answer to the
 * throughput ceiling quoted in {@code docs/published/where-the-cache-goes.html} for the D+F option.
 *
 * <p>That page originally derived the ceiling arithmetically: ~93 µs per feature-map insertion at 16,000 entries,
 * doubled because a lockstep pair applies every operation twice, therefore ~5,400 operations per second. Arithmetic
 * on a micro-measurement is a hypothesis, not a ceiling — a real one has to be watched failing. This benchmark
 * builds a working lockstep pair and drives it until it does.
 *
 * <p><b>The harness.</b> Two EMF models, each holding a {@code Library.people} feature map of the configured size.
 * A span is applied the way the design note prescribes: to the spare, then swap, then the same span to the buffer
 * that just stopped serving — so both stay at the same version and every operation is applied twice. The workload
 * is <em>churn</em> rather than growth (each operation removes one entry and appends one), so the map size stays
 * fixed and the service rate has a genuine steady state instead of decaying as the map grows.
 *
 * <ol>
 *   <li><b>Saturation.</b> Apply spans back to back with no pacing, sampled as many short windows and reduced by
 *       median. The median matters: this workload allocates an {@code EObject} and a map entry per operation, so a
 *       collector pause lands wherever it lands and consecutive windows differ by tens of percent. A single window
 *       — or an average over one long one — produces a confident-looking number that the next run will not
 *       reproduce. Min and max are printed alongside so the spread stays visible.</li>
 *   <li><b>Offered load.</b> Feed spans through a queue at fractions of the measured ceiling and watch the lag.
 *       Below it, the queue stays bounded; above it, the queue grows for as long as the load lasts and staleness
 *       runs away. The difference between those two behaviours is the thing the page claims exists, and it is the
 *       part that survives the noise: the 200% row falls behind on every run.</li>
 * </ol>
 *
 * <p><b>What it found.</b> At 16,000 entries the median ceiling lands around <b>4,100–5,000</b> logical operations
 * per second in a forked JVM, against roughly 5,400 predicted from the per-insertion micro-cost — so the arithmetic
 * was sound, but the real quantity is a band tens of percent wide, not the tidy figure the prediction implied. Near
 * the boundary the behaviour is genuinely ambiguous: the 120% row keeps up on some runs and falls behind on others,
 * which is what a soft saturation point looks like. Size for the bottom of the band, not the median.
 *
 * <p><b>Section 2 is a check on section 1, and it earns its keep.</b> The two measure the same quantity differently
 * — section 1 takes the best of many short windows, section 2 sustains a fixed rate for four seconds — so when they
 * disagree, section 1 is the one that is wrong: a median over short windows can miss the collector, a four-second
 * sustained run cannot. On one run here section 1 reported 6,848 ops/sec and section 2 then showed <em>80% of that
 * figure</em> already falling behind, which is the harness contradicting itself in the direction that matters.
 * Read the highest offered-load row marked "keeps up" as the sustainable rate; read the section 1 median as an
 * upper bound on it. Across four runs on one machine those confirmed-sustainable rates ranged from 3,400 to 4,800.
 *
 * <p>Two incidental findings the harness checks on every run. EMF <b>does</b> release detached objects from the
 * resource's id map (churning 90,000 entries through a 16,000-entry map leaves the id map at 16,001), so a
 * long-lived projection does not leak there. And assigning XMI ids costs about 5% of throughput and most of the
 * allocation pressure — {@code -Dids=false} isolates it, though a real projection needs the ids.
 *
 * <p>Run it, optionally against your own map size:
 *
 * <pre>{@code
 * mvn -q -pl vellum-sdk-emf-sample -am exec:java \
 *     -Dexec.mainClass=com.humanfactor.emf.repository.sample.extlibrary.BufferedProjectionCeilingBenchmark \
 *     -Dexec.args="32000"
 * }</pre>
 *
 * <p>This is a measurement harness, not a production component: the lockstep pair below is the smallest thing that
 * exhibits the behaviour, with no version stamping, no failure handling and no reader path. A real follower
 * implementing D+F needs all three.
 */
public final class BufferedProjectionCeilingBenchmark {

    private static final int DEFAULT_MAP_SIZE = 16_000;
    private static final int OPS_PER_SPAN = 100;
    private static final boolean ASSIGN_IDS = !"false".equals(System.getProperty("ids", "true"));
    private static final int SAMPLE_WINDOWS = 14;
    private static final int DISCARD_WINDOWS = 4;
    private static final long WINDOW_MILLIS = 1_200;
    private static final long LOAD_MILLIS = 4_000;
    private static final double[] OFFERED_FRACTIONS = {0.50, 0.80, 0.95, 1.20, 2.00};

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final EPackage extlib;
    private final EClass libraryClass;
    private final EClass writerClass;
    private final int mapSize;

    public BufferedProjectionCeilingBenchmark(int mapSize) {
        this.mapSize = mapSize;
        this.extlib = mapper.loadMetamodel(mapper.newResourceSet(), ExtendedLibraryTour.ecoreUri()).get(0);
        this.libraryClass = (EClass) extlib.getEClassifier("Library");
        this.writerClass = (EClass) extlib.getEClassifier("Writer");
    }

    public static void main(String[] args) {
        int size = args.length > 0 ? Integer.parseInt(args[0].replace("_", "")) : DEFAULT_MAP_SIZE;
        new BufferedProjectionCeilingBenchmark(size).run();
    }

    public void run() {
        say("=== Vellum — the D+F throughput ceiling, measured ===");
        say("Two lockstep EMF buffers, " + count(mapSize) + "-entry feature map each, "
                + OPS_PER_SPAN + " ops per span, churn workload (size held constant).");
        say("");

        Pair warmup = new Pair();
        for (int i = 0; i < 40; i++) {
            warmup.apply(span(i));
        }

        // ---- 1. saturation ------------------------------------------------------------------------------------
        // Sampled as many short windows, then reduced by MEDIAN. A single window is not a measurement here: the
        // workload allocates heavily (an EObject and a map entry per operation) and a collector pause lands
        // wherever it lands, so consecutive windows on this machine differ by 20% or more. The median is robust to
        // those spikes in a way a mean or a "final window" is not; min and max are printed so the spread is
        // visible rather than hidden behind one confident-looking number.
        Pair pair = new Pair();
        double[] samples = new double[SAMPLE_WINDOWS];
        long windowNanos = TimeUnit.MILLISECONDS.toNanos(WINDOW_MILLIS);
        long spans = 0;
        for (int w = 0; w < SAMPLE_WINDOWS; w++) {
            long windowStart = System.nanoTime();
            long until = windowStart + windowNanos;
            long before = spans;
            while (System.nanoTime() < until) {
                pair.apply(span(spans++));
            }
            samples[w] = (spans - before) * OPS_PER_SPAN / ((System.nanoTime() - windowStart) / 1e9);
        }
        double[] settled = java.util.Arrays.copyOfRange(samples, DISCARD_WINDOWS, SAMPLE_WINDOWS);
        java.util.Arrays.sort(settled);
        double ceilingOps = settled[settled.length / 2];
        double ceilingSpans = ceilingOps / OPS_PER_SPAN;
        double spread = 100.0 * (settled[settled.length - 1] - settled[0]) / ceilingOps;

        say("1. Saturation — spans applied back to back, no pacing");
        say(String.format("   %d windows of %d ms; first %d discarded as warm-up, median of the rest",
                SAMPLE_WINDOWS, WINDOW_MILLIS, DISCARD_WINDOWS));
        say(String.format("   CEILING (median): %,.0f logical ops/sec   (%,.1f spans/sec, %,.0f EMF ops/sec across"
                + " both buffers)", ceilingOps, ceilingSpans, ceilingOps * 2));
        say(String.format("   spread: %,.0f low / %,.0f high — %.0f%% of the median. Treat the ceiling as a band,"
                + " not a point.", settled[0], settled[settled.length - 1], spread));
        say(String.format("   per logical op: %.0f us   |   %,d spans applied in total",
                1e6 / ceilingOps, spans));
        say(String.format("   leak check: feature map holds %,d entries; the resource's id map holds %,d after"
                + " %,d churned — %s", mapSize, pair.idMapSize(), spans * OPS_PER_SPAN,
                pair.idMapSize() <= mapSize + 8 ? "clean, EMF releases detached objects" : "LEAKING"));
        say("");

        // ---- 2. offered load ----------------------------------------------------------------------------------
        say("2. Offered load — does the queue stay bounded?");
        say(row("offered", "ops/sec", "applied", "final lag", "lag trend"));
        for (double fraction : OFFERED_FRACTIONS) {
            Load result = offer(ceilingSpans * fraction);
            say(row(String.format("%.0f%% of ceiling", fraction * 100),
                    String.format("%,.0f", ceilingOps * fraction),
                    String.format("%,d", result.applied()),
                    String.format("%,d spans", result.finalLag()),
                    result.verdict()));
        }
        say("");
        say("   → Below the ceiling the queue drains as fast as it fills and lag stays flat. Above it the");
        say("     queue grows for as long as the load lasts: the projection falls further behind every second,");
        say("     and staleness is unbounded rather than settling at one version. That is the failure mode.");
        say("");
        say("=== benchmark complete ===");
    }

    /** Runs {@code spansPerSecond} of offered load for {@link #LOAD_MILLIS} and reports how the lag behaved. */
    private Load offer(double spansPerSecond) {
        Pair pair = new Pair();
        LinkedBlockingQueue<int[]> queue = new LinkedBlockingQueue<>();
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicLong applied = new AtomicLong();

        Thread consumer = new Thread(() -> {
            while (running.get() || !queue.isEmpty()) {
                int[] next;
                try {
                    next = queue.poll(20, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                if (next != null) {
                    pair.apply(next);
                    applied.incrementAndGet();
                }
            }
        }, "projection-updater");
        consumer.setDaemon(true);
        consumer.start();

        long intervalNanos = (long) (1e9 / spansPerSecond);
        long begin = System.nanoTime();
        long end = begin + TimeUnit.MILLISECONDS.toNanos(LOAD_MILLIS);
        long midLag = -1;
        long produced = 0;
        for (long next = begin; next < end; next += intervalNanos) {
            parkUntil(next);
            queue.add(span(produced++));
            if (midLag < 0 && System.nanoTime() > begin + TimeUnit.MILLISECONDS.toNanos(LOAD_MILLIS / 2)) {
                midLag = queue.size();
            }
        }
        long finalLag = queue.size();
        running.set(false);
        try {
            consumer.join(2_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        // Bounded means the backlog is not systematically larger at the end than it was halfway through.
        boolean bounded = finalLag <= Math.max(midLag, 2) + Math.max(2, produced / 100);
        String verdict = bounded
                ? "flat — keeps up"
                : "growing (" + midLag + " → " + finalLag + ") — falls behind";
        return new Load(applied.get(), finalLag, verdict);
    }

    private record Load(long applied, long finalLag, String verdict) {}

    private static void parkUntil(long deadlineNanos) {
        long remaining = deadlineNanos - System.nanoTime();
        while (remaining > 0) {
            LockSupport.parkNanos(remaining);
            remaining = deadlineNanos - System.nanoTime();
        }
    }

    /**
     * One span as a list of removal indices — each operation removes an entry and appends a fresh one, so the map
     * size holds constant and the service rate reaches a steady state. Indices are strided deterministically so the
     * churn spreads across the map rather than hammering one end.
     */
    private int[] span(long sequence) {
        int[] removeAt = new int[OPS_PER_SPAN];
        for (int i = 0; i < OPS_PER_SPAN; i++) {
            removeAt[i] = (int) Math.floorMod(sequence * 7919L + i * 104_729L, mapSize);
        }
        return removeAt;
    }

    /**
     * A lockstep pair: apply to the spare, swap, then apply the same span to the buffer that just stopped serving.
     * Both buffers therefore see every span exactly once and never diverge — the property the design note calls out
     * as the thing naive double buffering gets wrong.
     */
    private final class Pair {
        private Buffer serving = new Buffer();
        private Buffer spare = new Buffer();

        int idMapSize() {
            return serving.idMapSize();
        }

        void apply(int[] span) {
            spare.apply(span);
            Buffer justServed = serving;
            serving = spare;      // readers would move here; no reader path in this harness
            spare = justServed;
            spare.apply(span);    // catch the other one up, off the read path
        }
    }

    /** One EMF model holding a Library whose {@code people} group carries {@link #mapSize} entries. */
    private final class Buffer {
        private final XMIResource resource;
        private final FeatureMap featureMap;
        private final EStructuralFeature writers;
        private long created;

        Buffer() {
            ResourceSet resources = mapper.newResourceSet(extlib);
            this.resource = (XMIResource) resources.createResource(URI.createURI("buffer.xmi"));
            EObject library = EcoreUtil.create(libraryClass);
            resource.setID(library, "lib");
            resource.getContents().add(library);
            EAttribute people = (EAttribute) libraryClass.getEStructuralFeature("people");
            this.writers = libraryClass.getEStructuralFeature("writers");
            this.featureMap = (FeatureMap) library.eGet(people);
            for (int i = 0; i < mapSize; i++) {
                featureMap.add(writers, newWriter());
            }
        }

        void apply(int[] removeAt) {
            for (int index : removeAt) {
                if (index < featureMap.size()) {
                    featureMap.remove(index);
                }
                featureMap.add(featureMap.size(), writers, newWriter());
            }
        }

        int idMapSize() {
            return resource.getIDToEObjectMap().size();
        }

        private EObject newWriter() {
            EObject writer = EcoreUtil.create(writerClass);
            if (ASSIGN_IDS) {
                resource.setID(writer, "w" + created++);
            }
            return writer;
        }
    }

    // ---- reporting ------------------------------------------------------------------------------------------

    private static String row(String a, String b, String c, String d, String e) {
        return String.format("   %-18s %12s %12s %14s   %s", a, b, c, d, e);
    }

    private static String count(int n) {
        return String.format("%,d", n);
    }

    private static void say(String line) {
        System.out.println(line);
    }
}
