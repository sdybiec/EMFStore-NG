package com.humanfactor.emf.repository.sample.extlibrary;

import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;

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

import java.util.List;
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
 * <p><b>The ceiling is a fact about feature maps, not about EMF.</b> {@code -Dshape=typical} runs the identical
 * harness against an ordinary containment list ({@code Catalog.entries} of {@code models/typical.ecore}) instead
 * of {@code Library.people}: same size, same churn, same lockstep pair. It sustains <b>168,000–190,000</b> logical
 * operations per second against the feature map's 3,600–4,500 — roughly <b>40x</b>. An {@code EList} removal and
 * append are an array copy and an array append; a feature-map removal and append additionally translate a member
 * index, and that is the whole difference. On a metamodel without feature maps there is no throughput ceiling here
 * worth designing around, and the options that exist to dodge it lose their reason to exist with it. Note the
 * driven figure is well below what the per-operation micro-cost predicts, because this harness's churn removes at
 * a strided index — an O(n) array copy — far more often than a realistic change package does.
 *
 * <p><b>The replica is free; the projection is what costs.</b> The three modes exist because the original harness
 * measured the buffer pair alone, which is a configuration no deployment runs — a follower always holds the neutral
 * replica the projection is derived from, and applies every span to it. Measured per-mode in separate forks, the
 * ceiling is <b>the same to within run-to-run noise</b> whether the replica is absent, held, or held and updated
 * (medians spanning 3,800–5,400 across every combination; sustained rates 3,600–4,500). Applying a span to the
 * neutral model is lost beside the cost of applying it to two EMF feature maps. So the D+F ceiling is set by the
 * projection, and the replica the design note budgets memory for does not additionally cost throughput.
 *
 * <p><b>Run the modes in separate JVMs, and beware of what happens if you do not.</b> Running all three in one
 * process — the default, for convenience — gives whichever goes first the freshest heap, and that alone produced an
 * apparent 15–25% penalty for holding the replica that vanished once each mode got its own fork. It looked like a
 * footprint effect and read as a plausible one. Use {@code -Dmode=NONE|RESIDENT|MAINTAINED} for any comparison
 * worth quoting; the single-JVM run prints a warning saying so.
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
 * <p>Run one mode in its own JVM — the form whose numbers are comparable — optionally against your own map size:
 *
 * <pre>{@code
 * mvn -q -pl vellum-sdk-emf-sample exec:exec -Dexec.executable=java \
 *     -Dexec.args="-Xmx3g -Dmode=MAINTAINED -cp %classpath \
 *                  com.humanfactor.emf.repository.sample.extlibrary.BufferedProjectionCeilingBenchmark 32000"
 * }</pre>
 *
 * <p>Or all three at once for a quick look, accepting the ordering caveat above:
 *
 * <pre>{@code
 * mvn -q -pl vellum-sdk-emf-sample exec:java \
 *     -Dexec.mainClass=com.humanfactor.emf.repository.sample.extlibrary.BufferedProjectionCeilingBenchmark
 * }</pre>
 *
 * <p>This is a measurement harness, not a production component: the lockstep pair below is the smallest thing that
 * exhibits the behaviour, with no version stamping, no failure handling and no reader path.
 *
 * <p><b>If you want the real thing rather than the measurement, it exists.</b>
 * {@code BufferedIncrementalProjection} in {@code repository-clientkit} and
 * {@code BufferedIncrementalEmfProjection} in {@code repository-clientkit-emf} are option D+F with all three of
 * those, plus the per-buffer locking this harness does not need and a production follower does — after a swap, the
 * buffer a reader is already on is the next one written, which is the hazard the "write the spare" rule does not
 * cover. Use this class to decide <em>whether</em> you need that option; use those to build it.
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

    /**
     * Which configurations this JVM measures. Running all three in one process is convenient but confounded —
     * whichever goes first gets the freshest heap — so {@code -Dmode=NONE} (or RESIDENT / MAINTAINED) runs exactly
     * one, and the comparison is made across forks instead of within a run.
     */
    private static final Mode[] MODES = "all".equalsIgnoreCase(System.getProperty("mode", "all"))
            ? Mode.values()
            : new Mode[] {Mode.valueOf(System.getProperty("mode").toUpperCase(java.util.Locale.ROOT))};

    private final EmfModelMapper mapper = new EmfModelMapper();
    /**
     * Which metamodel shape carries the churn. The feature map is the worst case and the reason this benchmark
     * exists; the ordinary containment list is what most models are made of, and the gap between them is large
     * enough that quoting one as "the D+F ceiling" without saying which would be misleading.
     */
    private enum Shape {
        FEATUREMAP("Library.people feature map (Extended Library) — the worst case"),
        TYPICAL("Catalog.entries containment list (typical.ecore) — the ordinary case");

        private final String description;

        Shape(String description) {
            this.description = description;
        }
    }

    private static final Shape SHAPE =
            Shape.valueOf(System.getProperty("shape", "featuremap").toUpperCase(java.util.Locale.ROOT));

    private final Shape shape = SHAPE;
    private final EPackage metamodel;
    private final EClass rootClass;
    private final EClass childClass;
    private final int mapSize;

    public BufferedProjectionCeilingBenchmark(int mapSize) {
        this.mapSize = mapSize;
        URI ecore = shape == Shape.FEATUREMAP
                ? ExtendedLibraryTour.ecoreUri()
                : TypicalModelCostBenchmark.ecoreUri();
        this.metamodel = mapper.loadMetamodel(mapper.newResourceSet(), ecore).get(0);
        this.rootClass = (EClass) metamodel.getEClassifier(shape == Shape.FEATUREMAP ? "Library" : "Catalog");
        this.childClass = (EClass) metamodel.getEClassifier(shape == Shape.FEATUREMAP ? "Writer" : "Entry");
    }

    public static void main(String[] args) {
        int size = args.length > 0 ? Integer.parseInt(args[0].replace("_", "")) : DEFAULT_MAP_SIZE;
        new BufferedProjectionCeilingBenchmark(size).run();
    }

    public void run() {
        say("=== Vellum — the D+F throughput ceiling, measured ===");
        say("Shape: " + shape.description);
        say("Two lockstep EMF buffers, " + count(mapSize) + " entries each, "
                + OPS_PER_SPAN + " ops per span, churn workload (size held constant).");
        say("");
        say("Three configurations, because a real follower is not just the buffer pair:");
        for (Mode mode : Mode.values()) {
            say(String.format("   %-11s %s", mode.label, mode.description));
        }
        say("");

        Pair warmup = new Pair(Mode.MAINTAINED);
        for (int i = 0; i < 40; i++) {
            warmup.apply(span(i));
        }

        double baseline = 0;
        for (Mode mode : MODES) {
            double ceiling = measure(mode, baseline);
            if (mode == Mode.NONE) {
                baseline = ceiling;
            }
        }
        say("   → NONE vs RESIDENT isolates what merely holding the replica costs — footprint and collector");
        say("     pressure, no extra work per operation. RESIDENT vs MAINTAINED is the work itself: applying");
        say("     every span to the neutral model as well as to both buffers, which is what a follower does.");
        if (MODES.length > 1) {
            say("");
            say("   NOTE: all three ran in one JVM, in this order, so the first has the freshest heap and the");
            say("   comparison between them is confounded with that. For a comparison worth quoting, run each");
            say("   mode in its own fork with -Dmode=NONE / RESIDENT / MAINTAINED and compare across runs.");
        }
        say("");
        say("=== benchmark complete ===");
    }

    /** Runs both sections for one configuration and returns the section-1 median. */
    private double measure(Mode mode, double baseline) {
        say("### " + mode.label + " — " + mode.description);
        say("");

        // ---- 1. saturation ------------------------------------------------------------------------------------
        // Sampled as many short windows, then reduced by MEDIAN. A single window is not a measurement here: the
        // workload allocates heavily (an EObject and a map entry per operation) and a collector pause lands
        // wherever it lands, so consecutive windows on this machine differ by 20% or more. The median is robust to
        // those spikes in a way a mean or a "final window" is not; min and max are printed so the spread is
        // visible rather than hidden behind one confident-looking number.
        Pair pair = new Pair(mode);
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
                + " both buffers)%s", ceilingOps, ceilingSpans, ceilingOps * 2,
                baseline > 0 ? String.format("   [%.2fx of no-replica]", ceilingOps / baseline) : ""));
        say(String.format("   spread: %,.0f low / %,.0f high — %.0f%% of the median. Treat the ceiling as a band,"
                + " not a point.", settled[0], settled[settled.length - 1], spread));
        say(String.format("   per logical op: %.0f us   |   %,d spans applied in total",
                1e6 / ceilingOps, spans));
        say(String.format("   leak check: the churned feature holds %,d entries; the resource's id map holds %,d after"
                + " %,d churned — %s", mapSize, pair.idMapSize(), spans * OPS_PER_SPAN,
                pair.idMapSize() <= mapSize + 8 ? "clean, EMF releases detached objects" : "LEAKING"));
        // Also keeps the replica reachable past the timed loop, and proves it did the work it was asked to do
        // rather than being quietly elided: a maintained replica must still hold exactly mapSize entries.
        say("   " + pair.replicaCheck());
        say("");

        // ---- 2. offered load ----------------------------------------------------------------------------------
        say("2. Offered load — does the queue stay bounded?");
        say(row("offered", "ops/sec", "applied", "final lag", "lag trend"));
        double sustained = 0;
        for (double fraction : OFFERED_FRACTIONS) {
            Load result = offer(ceilingSpans * fraction, mode);
            if (result.verdict().startsWith("flat")) {
                sustained = ceilingOps * fraction;
            }
            say(row(String.format("%.0f%% of ceiling", fraction * 100),
                    String.format("%,.0f", ceilingOps * fraction),
                    String.format("%,d", result.applied()),
                    String.format("%,d spans", result.finalLag()),
                    result.verdict()));
        }
        say(String.format("   highest rate confirmed sustained: %,.0f ops/sec — read this, not the median above,"
                + " as the usable figure.", sustained));
        say("");
        return ceilingOps;
    }

    /** Runs {@code spansPerSecond} of offered load for {@link #LOAD_MILLIS} and reports how the lag behaved. */
    private Load offer(double spansPerSecond, Mode mode) {
        Pair pair = new Pair(mode);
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
     * What the harness holds besides the buffer pair. A follower never has only the projection: it holds the
     * neutral replica the projection is built from, and the operations it receives are applied to that replica
     * whether or not a projection exists. Measuring the pair alone therefore measures something no deployment
     * runs, which is why {@link #NONE} is a baseline rather than the answer.
     */
    private enum Mode {
        NONE("NONE", "buffer pair only — the original harness, and not a real deployment"),
        RESIDENT("RESIDENT", "replica built and held, but not updated — isolates footprint from work"),
        MAINTAINED("MAINTAINED", "replica held and updated with every span — what a follower actually does");

        private final String label;
        private final String description;

        Mode(String label, String description) {
            this.label = label;
            this.description = description;
        }
    }

    /**
     * A lockstep pair: apply to the spare, swap, then apply the same span to the buffer that just stopped serving.
     * Both buffers therefore see every span exactly once and never diverge — the property the design note calls out
     * as the thing naive double buffering gets wrong. Depending on {@link Mode} it also carries the neutral replica
     * a real follower would hold alongside them.
     */
    private final class Pair {
        private final Mode mode;
        private final Replica replica;
        private Buffer serving = newBuffer();
        private Buffer spare = newBuffer();

        Pair(Mode mode) {
            this.mode = mode;
            this.replica = mode == Mode.NONE ? null : new Replica();
        }

        int idMapSize() {
            return serving.idMapSize();
        }

        void apply(int[] span) {
            if (mode == Mode.MAINTAINED) {
                replica.apply(span);  // the replica is updated first: the projection is derived from it
            }
            spare.apply(span);
            Buffer justServed = serving;
            serving = spare;      // readers would move here; no reader path in this harness
            spare = justServed;
            spare.apply(span);    // catch the other one up, off the read path
        }

        /** Reports the replica's state — and, by reading it here, keeps it reachable past the timed loop. */
        String replicaCheck() {
            if (replica == null) {
                return "replica: none held";
            }
            int entries = replica.entryCount();
            return String.format("replica: %,d entries, %,d elements — %s", entries, replica.elementCount(),
                    entries == mapSize ? "consistent" : "INCONSISTENT, expected " + count(mapSize));
        }
    }

    /**
     * The neutral replica: an {@link InMemoryProject} holding a Library whose {@code people} feature map carries
     * {@link #mapSize} entries, one {@code Writer} element behind each. Churn is applied the way an operation
     * would apply it — drop the entry, delete the element it referenced, create a fresh element and append an
     * entry for it — so the replica does the same work per logical operation that a real follower's replay does.
     */
    private final class Replica {
        private final InMemoryProject project = new InMemoryProject();
        /** Populated for {@link Shape#FEATUREMAP}; null for the ordinary-containment shape. */
        private final List<FeatureMapEntry> people;
        /** Populated for {@link Shape#TYPICAL}; null for the feature-map shape. */
        private final List<ModelElementId> entries;
        private long created;

        Replica() {
            if (shape == Shape.FEATUREMAP) {
                InMemoryModelElement library = new InMemoryModelElement(ModelElementId.fromString("lib"), "Library");
                library.setAttribute("name", "Benchmark Library");
                project.addElement(library);
                this.people = library.featureMap("people");
                this.entries = null;
                for (int i = 0; i < mapSize; i++) {
                    people.add(FeatureMapEntry.ref("writers", newWriter()));
                }
            } else {
                InMemoryModelElement catalog = new InMemoryModelElement(ModelElementId.fromString("cat"), "Catalog");
                catalog.setAttribute("name", "Benchmark Catalog");
                project.addElement(catalog);
                this.people = null;
                this.entries = catalog.references("entries");
                for (int i = 0; i < mapSize; i++) {
                    entries.add(newWriter());
                }
            }
        }

        void apply(int[] removeAt) {
            if (people != null) {
                for (int index : removeAt) {
                    if (index < people.size()) {
                        FeatureMapEntry gone = people.remove(index);
                        project.removeElement(gone.value().reference());
                    }
                    people.add(FeatureMapEntry.ref("writers", newWriter()));
                }
            } else {
                for (int index : removeAt) {
                    if (index < entries.size()) {
                        project.removeElement(entries.remove(index));
                    }
                    entries.add(newWriter());
                }
            }
        }

        int entryCount() {
            return people != null ? people.size() : entries.size();
        }

        int elementCount() {
            int n = 0;
            for (ModelElementId ignored : project.elementIds()) {
                n++;
            }
            return n;
        }

        private ModelElementId newWriter() {
            InMemoryModelElement writer =
                    new InMemoryModelElement(ModelElementId.fromString("w" + created++), "Writer");
            writer.setAttribute("firstName", "First");
            writer.setAttribute("lastName", "Last");
            project.addElement(writer);
            return writer.id();
        }
    }

    /** One EMF model, churned in place. Which feature carries the churn is what {@link Shape} selects. */
    private interface Buffer {
        void apply(int[] removeAt);

        int idMapSize();
    }

    private Buffer newBuffer() {
        return shape == Shape.FEATUREMAP ? new FeatureMapBuffer() : new TypicalBuffer();
    }

    /** One EMF model holding a Library whose {@code people} group carries {@link #mapSize} entries. */
    private final class FeatureMapBuffer implements Buffer {
        private final XMIResource resource;
        private final FeatureMap featureMap;
        private final EStructuralFeature writers;
        private long created;

        FeatureMapBuffer() {
            ResourceSet resources = mapper.newResourceSet(metamodel);
            this.resource = (XMIResource) resources.createResource(URI.createURI("buffer.xmi"));
            EObject library = EcoreUtil.create(rootClass);
            resource.setID(library, "lib");
            resource.getContents().add(library);
            EAttribute people = (EAttribute) rootClass.getEStructuralFeature("people");
            this.writers = rootClass.getEStructuralFeature("writers");
            this.featureMap = (FeatureMap) library.eGet(people);
            for (int i = 0; i < mapSize; i++) {
                featureMap.add(writers, newWriter());
            }
        }

        @Override
        public void apply(int[] removeAt) {
            for (int index : removeAt) {
                if (index < featureMap.size()) {
                    featureMap.remove(index);
                }
                featureMap.add(featureMap.size(), writers, newWriter());
            }
        }

        @Override
        public int idMapSize() {
            return resource.getIDToEObjectMap().size();
        }

        private EObject newWriter() {
            EObject writer = EcoreUtil.create(childClass);
            if (ASSIGN_IDS) {
                resource.setID(writer, "w" + created++);
            }
            return writer;
        }
    }

    /**
     * The same churn against an <b>ordinary containment list</b> — {@code Catalog.entries} of
     * {@code models/typical.ecore} — which is the shape most metamodels actually have. Same operation count,
     * same map size, same lockstep discipline; the only difference is that an {@code EList} has no member index
     * to translate, so a removal and an append are an array copy and an array append rather than a scan.
     */
    private final class TypicalBuffer implements Buffer {
        private final XMIResource resource;
        private final List<EObject> entries;
        private long created;

        TypicalBuffer() {
            ResourceSet resources = mapper.newResourceSet(metamodel);
            this.resource = (XMIResource) resources.createResource(URI.createURI("buffer.xmi"));
            EObject catalog = EcoreUtil.create(rootClass);
            resource.setID(catalog, "cat");
            resource.getContents().add(catalog);
            @SuppressWarnings("unchecked")
            List<EObject> list = (List<EObject>) catalog.eGet(rootClass.getEStructuralFeature("entries"));
            this.entries = list;
            for (int i = 0; i < mapSize; i++) {
                entries.add(newEntry());
            }
        }

        @Override
        public void apply(int[] removeAt) {
            for (int index : removeAt) {
                if (index < entries.size()) {
                    entries.remove(index);
                }
                entries.add(newEntry());
            }
        }

        @Override
        public int idMapSize() {
            return resource.getIDToEObjectMap().size();
        }

        private EObject newEntry() {
            EObject entry = EcoreUtil.create(childClass);
            if (ASSIGN_IDS) {
                resource.setID(entry, "e" + created++);
            }
            return entry;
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
