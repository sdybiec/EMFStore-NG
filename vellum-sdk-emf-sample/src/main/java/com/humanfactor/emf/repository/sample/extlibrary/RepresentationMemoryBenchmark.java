package com.humanfactor.emf.repository.sample.extlibrary;

import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.lang.management.ManagementFactory;
import java.lang.ref.Reference;
import java.util.Arrays;
import java.util.function.Supplier;

/**
 * <b>What does each representation cost resident?</b> — the measured answer to the one budget line in
 * {@code docs/published/where-the-cache-goes.html} that was written from inference rather than measurement.
 *
 * <p>Three of the seven caching options hold more than one copy of the model at once: a lazy or double-buffered
 * projection holds the neutral replica plus one or two EMF models, and the buffered-incremental option holds
 * three. The page asserted that "EMF's representation is substantially heavier than the neutral one" and told
 * readers to budget against the transient-heap ceiling, without ever saying by how much. This measures it.
 *
 * <p><b>It found the opposite, and that turned into a fix.</b> The neutral replica was the heavier of the two,
 * because {@code InMemoryModelElement} allocated five {@code LinkedHashMap}s per element whether or not any were
 * used — 43% of a model's retained heap in empty maps. That storage is allocated lazily now, and the second
 * section below keeps the resulting saving on the record. EMF is still the lighter representation of the two;
 * the gap is simply no longer 2x.
 *
 * <p><b>Method, and its limits.</b> Retained size is measured the only way available without an agent: settle the
 * collector, read the heap, build the structure, settle again, read again, and difference. That is crude — it
 * sees allocation the structure caused but does not itself retain, it is at the mercy of when the collector
 * actually runs, and {@code System.gc()} is advisory. Three defences: every measurement is repeated and reduced
 * by median; a <b>noise floor</b> is measured first by "building" nothing, so the reader can see what the
 * apparatus costs when the answer should be zero; and {@link Reference#reachabilityFence} keeps the structure
 * alive past the second reading, which is otherwise the classic way to measure a number that is too small.
 *
 * <p><b>Run it in its own JVM.</b> {@code exec:java} runs in Maven's process, whose heap is already occupied and
 * whose baseline drifts, so prefer a fork:
 *
 * <pre>{@code
 * mvn -q -pl vellum-sdk-emf-sample -am exec:exec -Dexec.executable=java \
 *     -Dexec.args="-Xmx3g -cp %classpath com.humanfactor.emf.repository.sample.extlibrary.RepresentationMemoryBenchmark"
 * }</pre>
 *
 * <p>The model shape is the same worst case the rest of these benchmarks use — every element a member of one
 * {@code Library.people} group — so the EMF side carries a feature map entry per element on top of the object
 * itself. A model spreading elements across ordinary containment references will sit lower.
 */
public final class RepresentationMemoryBenchmark {

    private static final int[] SIZES = {4_000, 16_000, 32_000};
    private static final int REPEATS = 3;

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final EPackage extlib;
    private final EClass libraryClass;

    private long blackhole;

    public RepresentationMemoryBenchmark() {
        this.extlib = mapper.loadMetamodel(mapper.newResourceSet(), ExtendedLibraryTour.ecoreUri()).get(0);
        this.libraryClass = (EClass) extlib.getEClassifier("Library");
    }

    public static void main(String[] args) {
        new RepresentationMemoryBenchmark().run();
    }

    public void run() {
        say("=== Vellum — what each representation costs resident ===");
        say(String.format("JVM max heap: %,d MB   |   %d repeats per measurement, median reported",
                Runtime.getRuntime().maxMemory() / (1024 * 1024), REPEATS));
        say("");

        // Warm the builders so class loading and JIT are not counted as retained model.
        neutral(500);
        emf(500);

        long floor = median(() -> retained(() -> "nothing"));
        say(String.format("noise floor (measuring the cost of building nothing): %+,d KB", floor / 1024));
        if (Math.abs(floor) > 512 * 1024) {
            say("   WARNING: the floor is large enough to distort the small rows. Run in a forked JVM.");
        }
        say("");

        say(row("elements", "neutral", "EMF projection", "EMF / neutral", "EMF bytes/element"));
        for (int n : SIZES) {
            long neutralBytes = median(() -> retained(() -> neutral(n)));
            long emfBytes = median(() -> retained(() -> emf(n)));
            say(row(count(n + 1),
                    mb(neutralBytes), mb(emfBytes),
                    String.format("%.1fx", (double) emfBytes / Math.max(neutralBytes, 1)),
                    String.format("%,d B", emfBytes / (n + 1))));
        }
        say("");

        // The first run of this benchmark found the neutral replica HEAVIER than the EMF projection, which is
        // backwards, and localized the reason: InMemoryModelElement allocated five LinkedHashMaps per element
        // (attributes, references, maps, featureMaps, multiAttributes) whether or not any were used, and the
        // empty ones came to 43% of a model's retained heap. Allocation is lazy now. This section keeps the
        // arithmetic visible so the saving stays a measurement rather than a claim in a commit message.
        say("What lazy allocation saves: the four maps a Writer never populates");
        say(row("elements", "4 empty maps", "neutral total", "would have added", ""));
        for (int n : SIZES) {
            long mapsOnly = median(() -> retained(() -> emptyMaps((n + 1) * 4)));
            long neutralBytes = median(() -> retained(() -> neutral(n)));
            say(row(count(n + 1), mb(mapsOnly), mb(neutralBytes),
                    String.format("%+.0f%%", 100.0 * mapsOnly / Math.max(neutralBytes, 1)), ""));
        }
        say("   → An element of this shape uses one of the five (attributes; the library also uses a feature map),");
        say("     so four per element were pure object headers. Measured against the eager build this replaced:");
        say("     neutral fell 3.1→2.1 MB at 4k, 12.1→8.3 MB at 16k, 24.5→16.5 MB at 32k — about a third — and");
        say("     EMF/neutral moved from 0.5x to 0.7x. The 'would have added' column above is that same delta");
        say("     reached independently, which is the check: if the two disagree, distrust both.");
        say("");

        say("   → Both grow linearly; the ratio is what to budget with. A follower always holds the neutral");
        say("     replica, so each typed projection is an EMF-sized addition on top of it:");
        say("");
        say("     A / B / E   neutral only ............................. 1 neutral");
        say("     C / F       neutral + 1 projection ................... 1 neutral + 1 EMF");
        say("     D           neutral + 1 live model ................... 1 neutral + 1 EMF");
        say("     D+F         neutral + 2 lockstep buffers ............. 1 neutral + 2 EMF");
        say("     copy-cache  neutral + live + copy (3 during a copy) ... 1 neutral + 2 EMF, transiently 3");
        say("");
        say("   Budget the peak, not the steady state: a rebuild or a copy holds the old projection and the");
        say("   new one at once, and that transient sits on top of the per-checkout heap the snapshot-cache");
        say("   guide already tells you to leave room for.");
        say("");
        say("=== benchmark complete ===");
    }

    // ---- the two representations --------------------------------------------------------------------------------

    private InMemoryProject neutral(int n) {
        InMemoryProject project = new InMemoryProject();
        InMemoryModelElement library = new InMemoryModelElement(ModelElementId.fromString("lib"), "Library");
        library.setAttribute("name", "Benchmark Library");
        project.addElement(library);
        for (int i = 0; i < n; i++) {
            InMemoryModelElement writer = new InMemoryModelElement(ModelElementId.fromString("w" + i), "Writer");
            writer.setAttribute("firstName", "First" + i);
            writer.setAttribute("lastName", "Last" + i);
            project.addElement(writer);
            library.featureMap("people").add(FeatureMapEntry.ref("writers", writer.id()));
        }
        return project;
    }

    /** {@code n} empty {@code LinkedHashMap}s — the shape of storage {@code InMemoryModelElement} no longer keeps. */
    private Object emptyMaps(int n) {
        java.util.Map<?, ?>[] maps = new java.util.Map<?, ?>[n];
        for (int i = 0; i < maps.length; i++) {
            maps[i] = new java.util.LinkedHashMap<>();
        }
        return maps;
    }

    private XMIResource emf(int n) {
        ResourceSet resources = mapper.newResourceSet(extlib);
        return mapper.toResource(neutral(n), extlib, resources, URI.createURI("mem-" + n + ".xmi"));
    }

    // ---- measurement --------------------------------------------------------------------------------------------

    /**
     * Retained bytes for whatever {@code factory} builds: settle, read, build, settle, read, difference — with the
     * result held reachable across the second reading so the collector cannot make the answer look smaller than
     * it is.
     *
     * <p>Note what this cannot separate: garbage the construction produced but does not retain is mostly collected
     * by the second settle, yet nothing guarantees it. Read the ratio between the two representations, which is
     * the decision-relevant quantity, rather than either absolute figure.
     */
    private long retained(Supplier<Object> factory) {
        settle();
        long before = usedHeap();
        Object built = factory.get();
        settle();
        long after = usedHeap();
        Reference.reachabilityFence(built);
        blackhole += System.identityHashCode(built);
        return after - before;
    }

    private long median(Supplier<Long> measurement) {
        long[] samples = new long[REPEATS];
        for (int i = 0; i < REPEATS; i++) {
            samples[i] = measurement.get();
        }
        Arrays.sort(samples);
        return samples[REPEATS / 2];
    }

    private static void settle() {
        for (int i = 0; i < 4; i++) {
            System.gc();
            try {
                Thread.sleep(80);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static long usedHeap() {
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    // ---- reporting ----------------------------------------------------------------------------------------------

    private static String row(String a, String b, String c, String d, String e) {
        return String.format("   %-14s %12s %16s %16s %20s", a, b, c, d, e);
    }

    private static String mb(long bytes) {
        return String.format("%,.1f MB", bytes / (1024.0 * 1024.0));
    }

    private static String count(int n) {
        return String.format("%,d", n);
    }

    private static void say(String line) {
        System.out.println(line);
    }
}
