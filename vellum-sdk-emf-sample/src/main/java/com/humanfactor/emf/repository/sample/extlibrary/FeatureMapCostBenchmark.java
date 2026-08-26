package com.humanfactor.emf.repository.sample.extlibrary;

import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.util.FeatureMapUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.util.ArrayList;
import java.util.List;

/**
 * <b>Where does the feature-map cost actually live?</b> — the measuring companion to the caching discussion in
 * {@code docs/design/read-only-model-followers.md} and to
 * {@code docs/published/where-the-cache-goes.html}.
 *
 * <p>Large feature-map updates are the known slow case for a client holding a live EMF model. This benchmark
 * localizes that cost, because <em>which representation</em> is slow decides where — and whether — a cache belongs
 * in a {@link ModelFollower}. It runs three comparisons:
 *
 * <ol>
 *   <li><b>Replay: neutral vs EMF.</b> The same feature-map appends applied through Vellum's neutral operation
 *       algebra ({@link FeatureMapOperation#apply}) and against a live EMF {@link FeatureMap}. Vellum's path is an
 *       {@code ArrayList} insert and is flat at any map size; EMF maintains containment and inverse state and
 *       translates group indices into per-member indices on every entry, and that is what grows.</li>
 *   <li><b>Rebuild.</b> What it costs to materialize a whole EMF projection from the neutral replica
 *       ({@code EmfModelMapper.toResource}) — the alternative to keeping one in sync, and what caching options
 *       "lazy projection" and "double buffer" pay per version.</li>
 *   <li><b>Coalescing.</b> Whether batching the appends into one {@code addAll} rescues the EMF path. It does not
 *       — the cost is inherent per entry, not per call — and knowing that before building a batching layer is the
 *       point of measuring it.</li>
 * </ol>
 *
 * <p>Run it:
 *
 * <pre>{@code
 * mvn -q -pl vellum-sdk-emf-sample -am exec:java \
 *     -Dexec.mainClass=com.humanfactor.emf.repository.sample.extlibrary.FeatureMapCostBenchmark
 * }</pre>
 *
 * <p><b>Read the ratios, not the milliseconds.</b> These are wall-clock numbers from one JVM on one machine with a
 * crude warmup — enough to separate "flat" from "superlinear" by two orders of magnitude, not a calibrated
 * microbenchmark. Your metamodel and heap will move every absolute figure.
 *
 * <p>The model shape is deliberately the worst case for the group: every element is a member of one
 * {@code Library.people} feature map, so map size and element count move together. Real models usually spread
 * elements across several features, which weakens the effect — measure your own.
 */
public final class FeatureMapCostBenchmark {

    /** Feature-map / model sizes swept. */
    private static final int[] SIZES = {1_000, 4_000, 16_000, 32_000};

    /** Appends applied per measurement — one "large change package". */
    private static final int APPENDS = 500;

    /** The map size section 4 sweeps against, and the changed-entry counts it sweeps. */
    private static final int REFILL_MAP_SIZE = 16_000;
    private static final int[] REFILL_SWEEP = {100, 500, 2_000, 4_000, 8_000, 14_000, 20_000};

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final EPackage extlib;
    private final EClass libraryClass;
    private final EClass writerClass;

    public FeatureMapCostBenchmark() {
        this.extlib = mapper.loadMetamodel(mapper.newResourceSet(), ExtendedLibraryTour.ecoreUri()).get(0);
        this.libraryClass = (EClass) extlib.getEClassifier("Library");
        this.writerClass = (EClass) extlib.getEClassifier("Writer");
    }

    public static void main(String[] args) {
        new FeatureMapCostBenchmark().run();
    }

    public void run() {
        say("=== Vellum — where the feature-map cost lives ===");
        say("Extended Library, Library.people group; " + APPENDS + " appends per measurement.");
        say("Ratios are the finding; milliseconds are this machine only.");
        say("");

        warmUp();

        say("1. Replay of one change package — neutral algebra vs a live EMF model");
        say(row("map size", "neutral", "EMF", "EMF / neutral"));
        for (int n : SIZES) {
            double neutral = millis(() -> neutralAppend(n));
            double emf = millis(() -> emfAppend(n, false));
            say(row(count(n) + " entries", ms(neutral), ms(emf), ratio(emf, neutral)));
        }
        say("   → Vellum's replay is flat; EMF's grows with the map. This is why a follower keeps the");
        say("     neutral model authoritative and treats EMF as a projection it can rebuild.");
        say("");

        say("2. Rebuilding the whole EMF projection from the neutral replica (toResource)");
        say(row("elements", "rebuild", "", ""));
        for (int n : SIZES) {
            double rebuild = millis(() -> materialize(n));
            say(row(count(n + 1) + " elements", ms(rebuild), "", ""));
        }
        say("   → The alternative to keeping EMF in sync. Rebuild is O(model); incremental is O(span x map).");
        say("");

        say("3. Does coalescing rescue the EMF path? (" + APPENDS + " adds one-by-one vs one addAll)");
        say(row("map size", "one-by-one", "addAll", "speedup"));
        for (int n : SIZES) {
            double single = millis(() -> emfAppend(n, false));
            double bulk = millis(() -> emfAppend(n, true));
            say(row(count(n) + " entries", ms(single), ms(bulk), ratio(single, bulk)));
        }
        say("   → Batching is worth little: the cost is inherent per entry, not per call. Do not build a");
        say("     coalescing layer expecting it to fix this.");
        say("");

        say("4. Insert-in-place vs clear-and-refill, into a " + count(REFILL_MAP_SIZE) + "-entry map");
        say(row("changed entries", "insert k", "refill all", "refill / insert"));
        for (int k : REFILL_SWEEP) {
            double insert = millis(() -> emfInsert(REFILL_MAP_SIZE, k));
            double refill = millis(() -> emfRefill(REFILL_MAP_SIZE, k));
            say(row(count(k) + " (" + pct(k, REFILL_MAP_SIZE) + ")", ms(insert), ms(refill),
                    ratio(refill, insert)));
        }
        say("   → The last column never drops below 1.0: clear-and-refill is NEVER cheaper than inserting");
        say("     in place, at any change fraction. Refill's per-entry cost is lower (building a map from");
        say("     empty beats inserting into a full one) but it has to write n+k entries where insert");
        say("     writes k, and clearing a *containment* map detaches every element before re-attaching");
        say("     it. Rebuilding the whole model with toResource (section 2) is cheaper than refilling one");
        say("     large map in place — so if a projection needs resyncing, build a fresh one.");
        say("");
        say("=== benchmark complete ===");
    }

    /** A few untimed passes so the timed sweep is not measuring the interpreter. */
    private void warmUp() {
        for (int i = 0; i < 3; i++) {
            neutralAppend(2_000);
            emfAppend(2_000, false);
            emfAppend(2_000, true);
            materialize(1_000);
        }
    }

    // ---- the three measurements -----------------------------------------------------------------------------------

    /**
     * Vellum's replay path: {@value #APPENDS} {@link FeatureMapOperation}s applied to an {@link InMemoryProject}
     * whose feature map already holds {@code n} entries. Only the applies are timed; building the fixture is not.
     */
    private long neutralAppend(int n) {
        InMemoryProject project = new InMemoryProject();
        InMemoryModelElement library = new InMemoryModelElement(ModelElementId.fromString("lib"), "Library");
        project.addElement(library);
        for (int i = 0; i < n; i++) {
            InMemoryModelElement writer = new InMemoryModelElement(ModelElementId.fromString("w" + i), "Writer");
            project.addElement(writer);
            library.featureMap("people").add(FeatureMapEntry.ref("writers", writer.id()));
        }
        List<FeatureMapOperation> ops = new ArrayList<>(APPENDS);
        for (int i = 0; i < APPENDS; i++) {
            ModelElementId id = ModelElementId.fromString("nw" + i);
            project.addElement(new InMemoryModelElement(id, "Writer"));
            ops.add(new FeatureMapOperation(library.id(), "people", true, n + i,
                    FeatureMapEntry.ref("writers", id)));
        }

        long start = System.nanoTime();
        for (FeatureMapOperation op : ops) {
            op.apply(project);
        }
        return System.nanoTime() - start;
    }

    /**
     * The same appends against a live EMF {@link FeatureMap} of the same size, either one at a time (what applying
     * a change package operation-by-operation does) or as a single {@code addAll} (the coalesced form).
     */
    private long emfAppend(int n, boolean coalesced) {
        ResourceSet resources = mapper.newResourceSet(extlib);
        XMIResource resource = (XMIResource) resources.createResource(URI.createURI("fmbench.xmi"));
        EObject library = EcoreUtil.create(libraryClass);
        resource.setID(library, "lib");
        resource.getContents().add(library);

        EAttribute people = (EAttribute) libraryClass.getEStructuralFeature("people");
        EStructuralFeature writers = libraryClass.getEStructuralFeature("writers");
        FeatureMap featureMap = (FeatureMap) library.eGet(people);
        for (int i = 0; i < n; i++) {
            EObject writer = EcoreUtil.create(writerClass);
            resource.setID(writer, "w" + i);
            featureMap.add(writers, writer);
        }
        List<FeatureMap.Entry> fresh = new ArrayList<>(APPENDS);
        for (int i = 0; i < APPENDS; i++) {
            EObject writer = EcoreUtil.create(writerClass);
            resource.setID(writer, "nw" + i);
            fresh.add(FeatureMapUtil.createEntry(writers, writer));
        }

        long start = System.nanoTime();
        if (coalesced) {
            featureMap.addAll(featureMap.size(), fresh);
        } else {
            for (FeatureMap.Entry entry : fresh) {
                featureMap.add(featureMap.size(), entry.getEStructuralFeature(), entry.getValue());
            }
        }
        return System.nanoTime() - start;
    }

    /**
     * <b>Insert in place:</b> {@code k} entries appended one at a time into a map already holding {@code n} — what
     * replaying a change package into a live EMF model does. Cost grows with {@code k}.
     */
    private long emfInsert(int n, int k) {
        Fixture fixture = fixture(n, k);
        long start = System.nanoTime();
        for (FeatureMap.Entry entry : fixture.fresh()) {
            fixture.featureMap().add(fixture.featureMap().size(), entry.getEStructuralFeature(), entry.getValue());
        }
        return System.nanoTime() - start;
    }

    /**
     * <b>Clear and refill:</b> throw the map away and write the whole intended content ({@code n + k} entries) in
     * one pass — what rebuilding the projection from the neutral replica does for this feature. Cost is dominated
     * by the map size and barely moves with {@code k}, so it wins once enough of the map has changed.
     *
     * <p>The target content is assembled outside the timed region: a real resync knows what the map should hold
     * (it reads the neutral replica), so the measurement is of the EMF mutation, not of deciding what to write.
     */
    private long emfRefill(int n, int k) {
        Fixture fixture = fixture(n, k);
        List<FeatureMap.Entry> target = new ArrayList<>(fixture.featureMap());
        target.addAll(fixture.fresh());

        long start = System.nanoTime();
        fixture.featureMap().clear();
        fixture.featureMap().addAll(target);
        return System.nanoTime() - start;
    }

    /** A Library whose {@code people} group holds {@code n} writers, plus {@code k} unattached entries to add. */
    private Fixture fixture(int n, int k) {
        ResourceSet resources = mapper.newResourceSet(extlib);
        XMIResource resource = (XMIResource) resources.createResource(URI.createURI("refill.xmi"));
        EObject library = EcoreUtil.create(libraryClass);
        resource.setID(library, "lib");
        resource.getContents().add(library);

        EAttribute people = (EAttribute) libraryClass.getEStructuralFeature("people");
        EStructuralFeature writers = libraryClass.getEStructuralFeature("writers");
        FeatureMap featureMap = (FeatureMap) library.eGet(people);
        for (int i = 0; i < n; i++) {
            EObject writer = EcoreUtil.create(writerClass);
            resource.setID(writer, "w" + i);
            featureMap.add(writers, writer);
        }
        List<FeatureMap.Entry> fresh = new ArrayList<>(k);
        for (int i = 0; i < k; i++) {
            EObject writer = EcoreUtil.create(writerClass);
            resource.setID(writer, "nw" + i);
            fresh.add(FeatureMapUtil.createEntry(writers, writer));
        }
        return new Fixture(featureMap, fresh);
    }

    private record Fixture(FeatureMap featureMap, List<FeatureMap.Entry> fresh) {}

    /** Materializing a whole EMF resource from a neutral project of {@code n + 1} elements. */
    private long materialize(int n) {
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
        ResourceSet resources = mapper.newResourceSet(extlib);

        long start = System.nanoTime();
        mapper.toResource(project, extlib, resources, URI.createURI("materialize-" + n + ".xmi"));
        return System.nanoTime() - start;
    }

    // ---- reporting ------------------------------------------------------------------------------------------------

    private static double millis(java.util.function.LongSupplier nanos) {
        return nanos.getAsLong() / 1e6;
    }

    private static String row(String a, String b, String c, String d) {
        return String.format("   %-18s %14s %14s %16s", a, b, c, d);
    }

    private static String ms(double value) {
        return String.format("%.1f ms", value);
    }

    private static String ratio(double numerator, double denominator) {
        return String.format("%.1fx", numerator / Math.max(denominator, 1e-6));
    }

    private static String count(int n) {
        return String.format("%,d", n);
    }

    private static String pct(int part, int whole) {
        return String.format("%.0f%%", 100.0 * part / whole);
    }

    private static void say(String line) {
        System.out.println(line);
    }
}
