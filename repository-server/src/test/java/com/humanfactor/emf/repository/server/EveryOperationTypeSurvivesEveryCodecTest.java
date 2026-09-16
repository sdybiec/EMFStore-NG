package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureMapMoveOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.operation.MAttributeMoveOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MapOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Every concrete operation type survives every codec — <b>discovered</b> from the operation package, never listed.
 *
 * <h2>The defect class this closes</h2>
 * Six times on this branch a new edge or operation shipped and some reader was never taught about it. The sixth
 * was the worst: {@code BinaryVersionCodec} had no branch for {@link ReparentOperation}, which is the persistence
 * path, so a JDBC-backed server could not commit a change package containing one <em>at all</em>. The operation
 * had already shipped across four recording surfaces. Nothing in the repository asked the question this class
 * asks, and every existing test was green.
 *
 * <p>The near-miss is the instructive part. {@code BinaryVersionCodecTest} has a {@code canonical()} fixture
 * whose comment says it exercises "every operation type" — a hand-maintained list that was true when written and
 * silently stopped being true. <b>A list of types maintained beside the types is a list that goes stale.</b> So
 * this test does not contain one: it reads the operation package off the classpath, keeps every concrete
 * {@link AbstractOperation}, and fails when a discovered type has no sample here. Adding an operation class to
 * the tree therefore turns this red until someone says how it serialises, which is the whole point.
 *
 * <h2>What it does not cover, stated so the green is not over-read</h2>
 * Two codecs: the durable store ({@link BinaryVersionCodec}) and the JSON wire ({@link WireCodec}). It does
 * <b>not</b> reach the Hessian surface, the J2CL-transpiled engine, or the three type-dispatching
 * <em>readers</em> that are not codecs at all — {@code Canonization}, {@code OppositeReservations} and
 * {@code ReservationContributors}, each of which is a positive-match filter that silently omits an operation it
 * does not recognise. Those are the same defect class and this test says nothing about them.
 *
 * <p>Round-tripping is also a weaker claim than correctness: it proves a codec pair agrees with itself, not that
 * either matches a format on disk. The golden-blob locks in {@code BinaryVersionCodecTest} are what pin that, and
 * they are deliberately left alone here.
 */
class EveryOperationTypeSurvivesEveryCodecTest {

    private static final String OPERATION_PACKAGE = "com.humanfactor.emf.repository.operation";

    private static final ModelElementId E1 = ModelElementId.fromString("e1");
    private static final ModelElementId E2 = ModelElementId.fromString("e2");
    private static final ModelElementId E3 = ModelElementId.fromString("e3");

    /**
     * One instance per concrete operation type. Hand-written on purpose — a generic instance cannot know which
     * field values are meaningful — but <b>checked against the discovered set</b> by
     * {@link #everyConcreteOperationTypeHasASample()}, so it cannot fall behind the way a hand-maintained
     * fixture list does.
     */
    private static Map<Class<?>, AbstractOperation> samples() {
        Map<Class<?>, AbstractOperation> samples = new LinkedHashMap<>();
        put(samples, new AttributeOperation(E1, "title", "old", "new"));
        put(samples, new SingleReferenceOperation(E1, "author", false, null, E2, E3));
        put(samples, new MultiReferenceOperation(E1, "tags", false, null, true, 0, List.of(E2, E3)));
        put(samples, new MReferenceMoveOperation(E1, "tags", E2, 0, 1));
        put(samples, new CreateDeleteOperation(ModelElement.create(E2, "Node"), false));
        put(samples, new CompositeOperation(List.of(new AttributeOperation(E1, "pages", 1, 2))));
        put(samples, new MapOperation(E1, "props", "k", MapValue.datatype("was"), MapValue.datatype("is")));
        put(samples, new FeatureMapOperation(E1, "content", true, 0, FeatureMapEntry.datatype("text", "v")));
        put(samples, new FeatureMapMoveOperation(E1, "content", FeatureMapEntry.datatype("text", "v"), 0, 1));
        put(samples, new MultiAttributeOperation(E1, "keywords", true, 0, List.of("kw")));
        put(samples, new MAttributeMoveOperation(E1, "keywords", "kw", 0, 1));
        put(samples, new ReparentOperation(E1, E2, "parts", 2, E3, "sections", 5));
        return samples;
    }

    private static void put(Map<Class<?>, AbstractOperation> samples, AbstractOperation op) {
        samples.put(op.getClass(), op);
    }

    /**
     * The guard itself: the discovered set and the sample set must agree, in both directions.
     *
     * <p>A missing sample is a new operation type nobody has said how to serialise. An extra sample is a type
     * that has been deleted or moved, which would otherwise leave this test quietly exercising a class the
     * product no longer has.
     */
    @Test
    void everyConcreteOperationTypeHasASample() {
        List<Class<?>> discovered = concreteOperationTypes();

        // Population floor: a scan that finds nothing passes every assertion built on it, and a classpath scan
        // is exactly the kind of thing that silently stops matching.
        assertTrue(discovered.size() >= 10,
                "the operation-package scan found only " + discovered.size() + " concrete types, which is fewer "
                        + "than this package has ever had — the scan has stopped matching, and a scan that finds "
                        + "nothing agrees with everything: " + names(discovered));

        Map<Class<?>, AbstractOperation> samples = samples();
        List<String> missing = discovered.stream().filter(c -> !samples.containsKey(c)).map(Class::getSimpleName)
                .sorted().toList();
        assertTrue(missing.isEmpty(),
                "these operation types exist in " + OPERATION_PACKAGE + " and have no sample here, so no codec "
                        + "in this test is being asked about them: " + missing
                        + ". Add a sample; if the type genuinely cannot be persisted, say so where it is defined.");

        List<String> extra = samples.keySet().stream().filter(c -> !discovered.contains(c))
                .map(Class::getSimpleName).sorted().toList();
        assertTrue(extra.isEmpty(),
                "these samples name types the scan did not find, so this test is exercising classes the product "
                        + "may no longer have: " + extra);
    }

    /**
     * The durable store. This is the assertion that would have failed the day {@code ReparentOperation} landed,
     * with a message naming the type rather than a torture seed.
     */
    @Test
    void everyOperationTypeRoundTripsThroughTheBinaryVersionCodec() {
        BinaryVersionCodec codec = new BinaryVersionCodec();
        List<String> broken = new ArrayList<>();
        for (Map.Entry<Class<?>, AbstractOperation> sample : samples().entrySet()) {
            Version original = new Version(VersionId.of("v1"), "main", 1, null, null,
                    new ChangePackage(List.of(sample.getValue()), null), null);
            try {
                Version decoded = codec.decode("p", codec.encode("p", original));
                AbstractOperation back = decoded.changePackage().operations().get(0);
                if (!sample.getValue().equals(back)) {
                    broken.add(sample.getKey().getSimpleName() + ": decoded to " + back);
                }
            } catch (RuntimeException refused) {
                broken.add(sample.getKey().getSimpleName() + ": " + refused);
            }
        }
        if (!broken.isEmpty()) {
            fail("the store cannot hold these operation types, so a JDBC-backed server cannot commit a change "
                    + "package containing one:\n  " + String.join("\n  ", broken));
        }
    }

    /** The JSON wire, held to the same standard as the store — one unaware reader is as bad as the other. */
    @Test
    void everyOperationTypeRoundTripsThroughTheWireCodec() {
        List<String> broken = new ArrayList<>();
        for (Map.Entry<Class<?>, AbstractOperation> sample : samples().entrySet()) {
            try {
                List<AbstractOperation> decoded =
                        WireCodec.decodeOps(WireCodec.encodeOps(List.of(sample.getValue())));
                if (decoded.size() != 1 || !sample.getValue().equals(decoded.get(0))) {
                    broken.add(sample.getKey().getSimpleName() + ": decoded to " + decoded);
                }
            } catch (RuntimeException refused) {
                broken.add(sample.getKey().getSimpleName() + ": " + refused);
            }
        }
        if (!broken.isEmpty()) {
            fail("these operation types do not survive the JSON wire:\n  " + String.join("\n  ", broken));
        }
    }

    // ---- discovery -------------------------------------------------------------------------------------------

    /**
     * Every concrete {@link AbstractOperation} in the operation package, read off the classpath.
     *
     * <p>From {@code AbstractOperation}'s own code source, so it finds the package wherever the build put it —
     * a jar in the local repository for a normal build, a {@code target/classes} directory in a reactor build.
     * Both shapes appear in this project depending on how the module is invoked, and a scanner that handles only
     * one of them reports an empty set in the other, which the population floor above turns into a failure
     * rather than a silent pass.
     */
    private static List<Class<?>> concreteOperationTypes() {
        List<Class<?>> found = new ArrayList<>();
        for (String name : new TreeSet<>(classNamesInOperationPackage())) {
            Class<?> type;
            try {
                type = Class.forName(name);
            } catch (Throwable notLoadable) {
                continue;
            }
            if (AbstractOperation.class.isAssignableFrom(type)
                    && !Modifier.isAbstract(type.getModifiers())
                    && !type.isAnonymousClass() && !type.isSynthetic()) {
                found.add(type);
            }
        }
        return found;
    }

    private static List<String> classNamesInOperationPackage() {
        URI source;
        try {
            source = AbstractOperation.class.getProtectionDomain().getCodeSource().getLocation().toURI();
        } catch (Exception cannotLocate) {
            throw new IllegalStateException("cannot locate the code source of AbstractOperation", cannotLocate);
        }
        File file = new File(source);
        String prefix = OPERATION_PACKAGE.replace('.', '/') + "/";
        List<String> names = new ArrayList<>();
        if (file.isDirectory()) {
            Path dir = file.toPath().resolve(prefix);
            if (Files.isDirectory(dir)) {
                try (Stream<Path> entries = Files.list(dir)) {
                    for (Path entry : entries.toList()) {
                        String simple = entry.getFileName().toString();
                        if (simple.endsWith(".class")) {
                            names.add(OPERATION_PACKAGE + "." + simple.substring(0, simple.length() - 6));
                        }
                    }
                } catch (Exception unreadable) {
                    throw new IllegalStateException("cannot list " + dir, unreadable);
                }
            }
            return names;
        }
        try (JarFile jar = new JarFile(file)) {
            jar.stream().map(java.util.jar.JarEntry::getName)
                    .filter(n -> n.startsWith(prefix) && n.endsWith(".class"))
                    .forEach(n -> names.add(n.substring(0, n.length() - 6).replace('/', '.')));
        } catch (Exception unreadable) {
            throw new IllegalStateException("cannot read " + file, unreadable);
        }
        return names;
    }

    private static List<String> names(List<Class<?>> types) {
        return types.stream().map(Class::getSimpleName).sorted().toList();
    }

    /** Kept so a reader can see what the scan actually found without running a debugger. */
    @Test
    void theScanFindsTheOperationPackage() {
        List<Class<?>> discovered = concreteOperationTypes();
        assertEquals(samples().size(), discovered.size(),
                "discovered " + names(discovered) + ", sampled " + names(new ArrayList<>(samples().keySet())));
    }
}
