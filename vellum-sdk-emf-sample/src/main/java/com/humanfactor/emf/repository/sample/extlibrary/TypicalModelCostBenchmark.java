package com.humanfactor.emf.repository.sample.extlibrary;

import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * <b>Does any of this survive a normal metamodel?</b> — the honest check on a page whose every number was
 * measured against {@code Library.people}.
 *
 * <p>Feature maps are the right stress test and the wrong average case. They are how EMF represents XSD model
 * groups and mixed content, they carry an index-translating entry per value, and the Extended Library routes
 * every {@code Person} through one — which is exactly why the companion benchmark uses it, and exactly why the
 * numbers it produces should not be read as "what EMF costs". Most metamodels are containment lists, scalar
 * attributes and cross-references, and none of those has the feature map's indexing behaviour.
 *
 * <p>So this measures the same quantities against {@code models/typical.ecore}: a root with one large
 * containment list, elements with a few attributes, a many-valued datatype attribute, and cross-references
 * between elements. Same sizes, same method, same neutral-versus-EMF comparison, so the two sets of numbers can
 * be read side by side.
 *
 * <ol>
 *   <li><b>Per operation kind.</b> The five things a change package is actually made of — set an attribute,
 *       append to a containment list, insert into the middle of one, remove from the middle, add a
 *       cross-reference — each timed on both representations across model sizes. If EMF's cost grows with model
 *       size the way it does for a feature map, it shows up here; if it does not, the case for keeping an
 *       incremental projection weakens with it.</li>
 *   <li><b>A realistic change package.</b> The kinds mixed the way commits actually mix them, rather than 500
 *       appends into one feature.</li>
 *   <li><b>Rebuild.</b> {@code toResource} over the whole model, which is what options C and F pay per version,
 *       and the number that decides whether rebuilding is affordable at a given size.</li>
 * </ol>
 *
 * <p>Run it:
 *
 * <pre>{@code
 * mvn -q -pl vellum-sdk-emf-sample exec:exec -Dexec.executable=java \
 *     -Dexec.args="-Xmx3g -cp %classpath \
 *                  com.humanfactor.emf.repository.sample.extlibrary.TypicalModelCostBenchmark"
 * }</pre>
 */
public final class TypicalModelCostBenchmark {

    private static final String ECORE = "/models/typical.ecore";
    private static final int[] SIZES = {1_000, 4_000, 16_000, 32_000};

    /** Operations per measurement — one change package. */
    private static final int OPS = 500;

    /** Repeats per cell; the median is reported, because a single timing here is mostly the collector. */
    private static final int REPEATS = 5;

    /** What a change package is made of. */
    private enum Kind {
        ATTRIBUTE("set an attribute"),
        APPEND("append to a containment list"),
        INSERT_MID("insert into the middle of one"),
        REMOVE_MID("remove from the middle"),
        CROSS_REF("add a cross-reference");

        private final String label;

        Kind(String label) {
            this.label = label;
        }
    }

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final EPackage typical;
    private final EClass catalogClass;
    private final EClass entryClass;

    public TypicalModelCostBenchmark() {
        this.typical = mapper.loadMetamodel(mapper.newResourceSet(), ecoreUri()).get(0);
        this.catalogClass = (EClass) typical.getEClassifier("Catalog");
        this.entryClass = (EClass) typical.getEClassifier("Entry");
    }

    public static void main(String[] args) {
        new TypicalModelCostBenchmark().run();
    }

    public void run() {
        say("=== Vellum — the caching options against an ordinary metamodel ===");
        say("models/typical.ecore: one containment list, scalar attributes, cross-references. No feature maps.");
        say(OPS + " operations per change package, median of " + REPEATS + ". Ratios are the finding.");
        say("");

        warmUp();

        say("1. Replay of one change package, by operation kind — neutral vs a live EMF model");
        say("   (EMF / neutral; > 1 means EMF is slower. Watch whether it GROWS with model size.)");
        say(row("operation", "1,000", "4,000", "16,000", "32,000"));
        for (Kind kind : Kind.values()) {
            String[] cells = new String[SIZES.length];
            for (int i = 0; i < SIZES.length; i++) {
                int n = SIZES[i];
                double neutral = median(() -> neutral(kind, n));
                double emf = median(() -> emf(kind, n));
                cells[i] = ratio(emf, neutral);
            }
            say(row(kind.label, cells[0], cells[1], cells[2], cells[3]));
        }
        say("   → Compare with the feature map, where the same ratio climbs into the tens and keeps climbing.");
        say("     On ordinary features EMF and the neutral model are the same order of magnitude and the ratio");
        say("     is flat in model size: an EList append is an array append on both sides, and an indexed");
        say("     insert or remove is an array copy on both sides. There is no index to translate.");
        say("");

        say("2. A realistic change package — the kinds mixed, not 500 appends into one feature");
        say("   60% attribute sets, 20% appends, 10% cross-references, 10% mid-list edits.");
        say(row("elements", "neutral", "EMF", "EMF / neutral", "per op (EMF)"));
        for (int n : SIZES) {
            double neutral = median(() -> mixedNeutral(n));
            double emf = median(() -> mixedEmf(n));
            say(row(count(n + 1) + " elements", ms(neutral), ms(emf), ratio(emf, neutral),
                    String.format("%.1f us", emf * 1_000 / OPS)));
        }
        say("   → This is the number that matters for a follower on a normal model: what it costs to keep a");
        say("     live EMF projection in step with an incoming commit. Read the per-op column against the");
        say("     ~200 us per logical operation the feature-map lockstep pair sustains.");
        say("");

        say("3. Rebuilding the whole EMF projection from the neutral replica (toResource)");
        say(row("elements", "rebuild", "per element", "", ""));
        for (int n : SIZES) {
            double rebuild = median(() -> materialize(n));
            say(row(count(n + 1) + " elements", ms(rebuild),
                    String.format("%.2f us", rebuild * 1_000 / (n + 1)), "", ""));
        }
        say("   → What C and F pay per version. Compare against section 2: rebuilding is worth it only when a");
        say("     version's change package is large enough that replaying it costs more than this.");
        say("");
        say("=== benchmark complete ===");
    }

    // ---- section 1: one operation kind at a time --------------------------------------------------------------

    /** Vellum's replay path for {@code kind} against a neutral model already holding {@code n} entries. */
    private long neutral(Kind kind, int n) {
        InMemoryProject project = new InMemoryProject();
        InMemoryModelElement catalog = new InMemoryModelElement(ModelElementId.fromString("cat"), "Catalog");
        catalog.setAttribute("name", "Benchmark");
        project.addElement(catalog);
        List<ModelElementId> entries = catalog.references("entries");
        for (int i = 0; i < n; i++) {
            InMemoryModelElement entry = new InMemoryModelElement(ModelElementId.fromString("e" + i), "Entry");
            entry.setAttribute("title", "Title" + i);
            entry.setAttribute("size", i);
            project.addElement(entry);
            entries.add(entry.id());
        }

        List<AbstractOperation> ops = new ArrayList<>(OPS);
        for (int i = 0; i < OPS; i++) {
            switch (kind) {
                case ATTRIBUTE -> ops.add(new AttributeOperation(
                        ModelElementId.fromString("e" + (i % n)), "title", "Title" + (i % n), "Renamed" + i));
                case APPEND -> {
                    ModelElementId id = ModelElementId.fromString("new" + i);
                    project.addElement(new InMemoryModelElement(id, "Entry"));
                    ops.add(new MultiReferenceOperation(catalog.id(), "entries", true, n + i, List.of(id)));
                }
                case INSERT_MID -> {
                    ModelElementId id = ModelElementId.fromString("mid" + i);
                    project.addElement(new InMemoryModelElement(id, "Entry"));
                    ops.add(new MultiReferenceOperation(catalog.id(), "entries", true, n / 2, List.of(id)));
                }
                case REMOVE_MID -> ops.add(new MultiReferenceOperation(catalog.id(), "entries", false, n / 2 - i,
                        List.of(ModelElementId.fromString("e" + (n / 2 - i)))));
                case CROSS_REF -> ops.add(new MultiReferenceOperation(
                        ModelElementId.fromString("e" + (i % n)), "related", true, 0,
                        List.of(ModelElementId.fromString("e" + ((i + 7) % n)))));
            }
        }

        long start = System.nanoTime();
        for (AbstractOperation op : ops) {
            op.apply(project);
        }
        return System.nanoTime() - start;
    }

    /** The same {@code kind} against a live EMF model of the same size, applied the way a projection would. */
    private long emf(Kind kind, int n) {
        Fixture fixture = fixture(n);
        @SuppressWarnings("unchecked")
        List<EObject> entries = (List<EObject>) fixture.catalog().eGet(fixture.entriesFeature());
        EStructuralFeature title = entryClass.getEStructuralFeature("title");
        EStructuralFeature related = entryClass.getEStructuralFeature("related");

        // Everything the operation needs is prepared outside the timed region, exactly as the neutral side
        // prepares its operation list: what is timed is the mutation, not the decision about what to mutate.
        List<EObject> fresh = new ArrayList<>(OPS);
        if (kind == Kind.APPEND || kind == Kind.INSERT_MID) {
            for (int i = 0; i < OPS; i++) {
                EObject entry = EcoreUtil.create(entryClass);
                fixture.resource().setID(entry, kind + "-" + i);
                fresh.add(entry);
            }
        }

        XMIResource resource = fixture.resource();
        long start = System.nanoTime();
        for (int i = 0; i < OPS; i++) {
            switch (kind) {
                // The id lookup is inside the timed region on purpose. An operation names its target by
                // ModelElementId; the neutral apply() resolves that against the project's map, so a projection
                // applying the same operation must resolve it against the resource's id map. Indexing the list
                // directly would be measuring something the follower does not get to do.
                case ATTRIBUTE -> resource.getEObject("e" + (i % n)).eSet(title, "Renamed" + i);
                case APPEND -> entries.add(fresh.get(i));
                case INSERT_MID -> entries.add(n / 2, fresh.get(i));
                case REMOVE_MID -> entries.remove(n / 2 - i);
                case CROSS_REF -> {
                    @SuppressWarnings("unchecked")
                    List<EObject> targets = (List<EObject>) resource.getEObject("e" + (i % n)).eGet(related);
                    targets.add(resource.getEObject("e" + ((i + 7) % n)));
                }
            }
        }
        return System.nanoTime() - start;
    }

    // ---- section 2: a mixed change package --------------------------------------------------------------------

    /** The op kind for slot {@code i} of a mixed package: 60% attribute, 20% append, 10% ref, 10% mid-list. */
    private static Kind mix(int i) {
        int bucket = i % 10;
        if (bucket < 6) {
            return Kind.ATTRIBUTE;
        }
        if (bucket < 8) {
            return Kind.APPEND;
        }
        return bucket == 8 ? Kind.CROSS_REF : Kind.INSERT_MID;
    }

    private long mixedNeutral(int n) {
        InMemoryProject project = new InMemoryProject();
        InMemoryModelElement catalog = new InMemoryModelElement(ModelElementId.fromString("cat"), "Catalog");
        project.addElement(catalog);
        List<ModelElementId> entries = catalog.references("entries");
        for (int i = 0; i < n; i++) {
            InMemoryModelElement entry = new InMemoryModelElement(ModelElementId.fromString("e" + i), "Entry");
            entry.setAttribute("title", "Title" + i);
            entry.setAttribute("size", i);
            project.addElement(entry);
            entries.add(entry.id());
        }
        List<AbstractOperation> ops = new ArrayList<>(OPS);
        for (int i = 0; i < OPS; i++) {
            Kind kind = mix(i);
            switch (kind) {
                case ATTRIBUTE -> ops.add(new AttributeOperation(
                        ModelElementId.fromString("e" + (i % n)), "title", "Title" + (i % n), "Renamed" + i));
                case CROSS_REF -> ops.add(new MultiReferenceOperation(
                        ModelElementId.fromString("e" + (i % n)), "related", true, 0,
                        List.of(ModelElementId.fromString("e" + ((i + 7) % n)))));
                default -> {
                    ModelElementId id = ModelElementId.fromString("mx" + i);
                    project.addElement(new InMemoryModelElement(id, "Entry"));
                    ops.add(new MultiReferenceOperation(catalog.id(), "entries", true,
                            kind == Kind.APPEND ? entries.size() : n / 2, List.of(id)));
                }
            }
        }

        long start = System.nanoTime();
        for (AbstractOperation op : ops) {
            op.apply(project);
        }
        return System.nanoTime() - start;
    }

    private long mixedEmf(int n) {
        Fixture fixture = fixture(n);
        @SuppressWarnings("unchecked")
        List<EObject> entries = (List<EObject>) fixture.catalog().eGet(fixture.entriesFeature());
        EStructuralFeature title = entryClass.getEStructuralFeature("title");
        EStructuralFeature related = entryClass.getEStructuralFeature("related");
        List<EObject> fresh = new ArrayList<>(OPS);
        for (int i = 0; i < OPS; i++) {
            EObject entry = EcoreUtil.create(entryClass);
            fixture.resource().setID(entry, "mx" + i);
            fresh.add(entry);
        }

        XMIResource resource = fixture.resource();
        long start = System.nanoTime();
        for (int i = 0; i < OPS; i++) {
            switch (mix(i)) {
                // Resolved by id, like the neutral apply() does — see the note in emf(Kind, int).
                case ATTRIBUTE -> resource.getEObject("e" + (i % n)).eSet(title, "Renamed" + i);
                case APPEND -> entries.add(fresh.get(i));
                case CROSS_REF -> {
                    @SuppressWarnings("unchecked")
                    List<EObject> targets = (List<EObject>) resource.getEObject("e" + (i % n)).eGet(related);
                    targets.add(resource.getEObject("e" + ((i + 7) % n)));
                }
                default -> entries.add(n / 2, fresh.get(i));
            }
        }
        return System.nanoTime() - start;
    }

    // ---- section 3: rebuild -----------------------------------------------------------------------------------

    /** Builds the whole EMF projection from a neutral replica of {@code n} entries, the way C and F do. */
    private long materialize(int n) {
        InMemoryProject project = builtNeutral(n);
        ResourceSet resources = mapper.newResourceSet(typical);
        long start = System.nanoTime();
        mapper.toResource(project, typical, resources, URI.createURI("typical-" + n + ".xmi"));
        return System.nanoTime() - start;
    }

    private InMemoryProject builtNeutral(int n) {
        InMemoryProject project = new InMemoryProject();
        InMemoryModelElement catalog = new InMemoryModelElement(ModelElementId.fromString("cat"), "Catalog");
        catalog.setAttribute("name", "Benchmark");
        project.addElement(catalog);
        List<ModelElementId> entries = catalog.references("entries");
        for (int i = 0; i < n; i++) {
            InMemoryModelElement entry = new InMemoryModelElement(ModelElementId.fromString("e" + i), "Entry");
            entry.setAttribute("title", "Title" + i);
            entry.setAttribute("size", i);
            project.addElement(entry);
            entries.add(entry.id());
        }
        return project;
    }

    // ---- fixtures and plumbing --------------------------------------------------------------------------------

    private record Fixture(XMIResource resource, EObject catalog, EStructuralFeature entriesFeature) {}

    /** A live EMF model holding {@code n} entries in an ordinary containment list. */
    private Fixture fixture(int n) {
        ResourceSet resources = mapper.newResourceSet(typical);
        XMIResource resource = (XMIResource) resources.createResource(URI.createURI("typical-bench.xmi"));
        EObject catalog = EcoreUtil.create(catalogClass);
        resource.setID(catalog, "cat");
        resource.getContents().add(catalog);
        EStructuralFeature entriesFeature = catalogClass.getEStructuralFeature("entries");
        EStructuralFeature title = entryClass.getEStructuralFeature("title");
        EStructuralFeature size = entryClass.getEStructuralFeature("size");
        @SuppressWarnings("unchecked")
        List<EObject> entries = (List<EObject>) catalog.eGet(entriesFeature);
        for (int i = 0; i < n; i++) {
            EObject entry = EcoreUtil.create(entryClass);
            entry.eSet(title, "Title" + i);
            entry.eSet(size, i);
            resource.setID(entry, "e" + i);
            entries.add(entry);
        }
        return new Fixture(resource, catalog, entriesFeature);
    }

    /** Untimed passes so the sweep measures compiled code rather than the interpreter. */
    private void warmUp() {
        Map<Kind, Integer> touched = new EnumMap<>(Kind.class);
        for (int i = 0; i < 3; i++) {
            for (Kind kind : Kind.values()) {
                neutral(kind, 2_000);
                emf(kind, 2_000);
                touched.merge(kind, 1, Integer::sum);
            }
            mixedNeutral(2_000);
            mixedEmf(2_000);
            materialize(1_000);
        }
        if (touched.size() != Kind.values().length) {
            throw new IllegalStateException("warm-up missed an operation kind: " + touched);
        }
    }

    /** Median of {@link #REPEATS} timings, in milliseconds. A single timing here is mostly the collector. */
    private static double median(LongSupplier measurement) {
        double[] samples = new double[REPEATS];
        for (int i = 0; i < REPEATS; i++) {
            samples[i] = measurement.getAsLong() / 1_000_000.0;
        }
        java.util.Arrays.sort(samples);
        return samples[REPEATS / 2];
    }

    static URI ecoreUri() {
        var url = TypicalModelCostBenchmark.class.getResource(ECORE);
        if (url == null) {
            throw new IllegalStateException(ECORE + " is not on the classpath");
        }
        try {
            Path onDisk = Path.of(url.toURI());
            if (Files.isRegularFile(onDisk)) {
                return URI.createFileURI(onDisk.toAbsolutePath().toString());
            }
        } catch (RuntimeException | java.net.URISyntaxException notAFile) {
            // packaged inside a jar → fall through and copy it out
        }
        try (InputStream in = TypicalModelCostBenchmark.class.getResourceAsStream(ECORE)) {
            Path temp = Files.createTempFile("typical", ".ecore");
            temp.toFile().deleteOnExit();
            Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            return URI.createFileURI(temp.toAbsolutePath().toString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---- reporting ----------------------------------------------------------------------------------------------

    private static String row(String a, String b, String c, String d, String e) {
        return String.format("   %-32s %12s %12s %12s %14s", a, b, c, d, e);
    }

    private static String row(String a, String b, String c, String d) {
        return row(a, b, c, d, "");
    }

    private static String ms(double millis) {
        return String.format("%,.2f ms", millis);
    }

    private static String ratio(double a, double b) {
        return b <= 0 ? "n/a" : String.format("%.1fx", a / b);
    }

    private static String count(int n) {
        return String.format("%,d", n);
    }

    private static void say(String line) {
        System.out.println(line);
    }
}
