package com.humanfactor.emf.repository.parity;

import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.WireCodec;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The cross-order digest corpus</b> — fixtures built the opposite way round from the merge-parity ones, and
 * the only thing that can show the canonicaliser actually canonicalises.
 *
 * <h2>Why these cannot be merge-parity fixtures</h2>
 * The 25 fixtures next door are compared <b>byte for byte</b>, which works only because every one of them is
 * constructed so both engines produce the same serialisation. A digest taken over such a fixture agrees for the
 * same reason the bytes agree, and <b>never exercises canonicalisation at all</b>: it would pass on day one and
 * keep passing if the browser's canonicaliser sorted nothing.
 *
 * <p>The two gates want opposite inputs, which is why this is a separate corpus rather than another field:
 *
 * <table><caption>opposite construction</caption>
 * <tr><th>gate</th><th>needs fixtures where the two sides…</th></tr>
 * <tr><td>merge parity</td><td><b>agree</b> on serialisation</td></tr>
 * <tr><td>digest parity</td><td><b>disagree</b> on serialisation and agree on value</td></tr>
 * </table>
 *
 * <h2>Both halves, or it proves nothing</h2>
 * Each fixture asserts <b>digests equal</b> <em>and</em> <b>raw encodings unequal</b>. Without the second half it
 * is the same vacuity one layer up — a check that cannot tell canonicalisation from coincidence — so the
 * generator refuses to write a fixture whose two sides serialise identically.
 *
 * <p>That refusal passed on the first run, which is worth saying plainly rather than dressing up: nothing here
 * was caught by it yet. It is here because the failure it guards against is <em>silent</em> — a fixture whose
 * two sides happen to encode the same bytes still reports agreeing digests, and reports them for the least
 * interesting reason there is.
 *
 * <h2>The negative controls are the important half</h2>
 * "Digests are equal" is trivially achievable by canonicalising everything, which is exactly the trap
 * {@link ProjectDigest}'s rule 3 exists to avoid: sorting multi-valued features would make the digest blind to a
 * genuine ordering divergence, which is one of the few things a state digest is uniquely good at catching. So
 * half these fixtures assert the digests are <b>different</b>, over models that differ only in the order of an
 * indexed feature's values. <b>A corpus of only positive cases would be passed by a canonicaliser that sorted
 * the whole document, and that canonicaliser would be wrong.</b>
 */
class CrossOrderDigestFixturesTest {

    private static final ModelElementId A = ModelElementId.fromString("alpha");
    private static final ModelElementId B = ModelElementId.fromString("beta");
    private static final ModelElementId T1 = ModelElementId.fromString("t1");
    private static final ModelElementId T2 = ModelElementId.fromString("t2");

    /** One fixture: two routes to a pair of models, and whether their digests should agree. */
    private record Case(String name, String rule, String description,
                        Supplier<Project> left, Supplier<Project> right, boolean digestsEqual) { }

    private static List<Case> cases() {
        return List.of(
            new Case("cross-order-attribute-keys",
                "1 — object keys are sorted, recursively",
                "The same three attributes, set in opposite orders. The wire form is feature-keyed and unordered, "
                    + "so insertion order reaches the bytes; the digest must not see it.",
                () -> oneElement("title", "author", "year"),
                () -> oneElement("year", "author", "title"),
                true),

            new Case("cross-order-reference-keys",
                "1 — object keys are sorted, recursively",
                "The same two single references, set in opposite orders — the same rule as attributes, on the "
                    + "facet where an apply-order divergence actually arose in the torture harness.",
                () -> refs("writtenBy", "editedBy"),
                () -> refs("editedBy", "writtenBy"),
                true),

            new Case("cross-order-featuremap-keys",
                "1 — object keys are sorted, recursively",
                "Feature-map keys in opposite orders. This is the case the design note names by hand: unordered "
                    + "feature-map key insertion is apply-order dependent, and comparing bytes there reported "
                    + "correct merges as divergences.",
                () -> featureMaps("content", "notes"),
                () -> featureMaps("notes", "content"),
                true),

            new Case("cross-order-element-order",
                "2 — elements are an identity set",
                "The same two elements added to the project in opposite orders. Element order is not semantic, "
                    + "so the digest orders by id and must not see it.",
                () -> twoElements(true),
                () -> twoElements(false),
                true),

            new Case("order-sensitive-multi-attribute",
                "3 — value-array order is preserved (NEGATIVE CONTROL)",
                "The same two tag values in opposite orders on an indexed multi-valued attribute. These digests "
                    + "MUST differ: the converged order of an indexed feature is a merge guarantee, and a digest "
                    + "that sorted it would be blind to a real ordering divergence.",
                () -> tags("urgent", "review"),
                () -> tags("review", "urgent"),
                false),

            new Case("facet-sensitive-element-type",
                "the digest covers every facet WireCodec.encodeElement emits (NEGATIVE CONTROL)",
                "Two elements with the same id and different types. These digests MUST differ — and the pair is "
                    + "here to cross-examine the browser torture oracle, whose own value-equality function "
                    + "compared id, attributes, references, multiAttributes and featureMaps, and so could not "
                    + "see a type change at all.",
                () -> typed("Book"),
                () -> typed("Booklet"),
                false),

            new Case("facet-sensitive-map-value",
                "the digest covers every facet WireCodec.encodeElement emits (NEGATIVE CONTROL)",
                "The same map feature holding different values. These digests MUST differ — the second facet the "
                    + "browser oracle omitted, and the one it was least likely to notice, since no scenario it "
                    + "runs uses maps.",
                () -> mapped("first"),
                () -> mapped("second"),
                false),

            new Case("order-sensitive-multi-reference",
                "3 — value-array order is preserved (NEGATIVE CONTROL)",
                "The same two reference targets in opposite orders on an indexed multi-reference. Differs for the "
                    + "same reason as the multi-attribute case, on the other indexed facet.",
                () -> items(T1, T2),
                () -> items(T2, T1),
                false)
        );
    }

    // ---- model builders: each pair differs only in the order things were put in --------------------------------

    private static Project oneElement(String... featuresInOrder) {
        InMemoryProject p = new InMemoryProject();
        ModelElement e = ModelElement.create(A, "Book");
        for (String feature : featuresInOrder) {
            e.setAttribute(feature, "v-" + feature);
        }
        p.addElement(e);
        return p;
    }

    private static Project refs(String... featuresInOrder) {
        InMemoryProject p = new InMemoryProject();
        ModelElement e = ModelElement.create(A, "Book");
        for (String feature : featuresInOrder) {
            e.references(feature).add(B);
        }
        p.addElement(e);
        p.addElement(ModelElement.create(B, "Person"));
        return p;
    }

    private static Project featureMaps(String... featuresInOrder) {
        InMemoryProject p = new InMemoryProject();
        ModelElement e = ModelElement.create(A, "Library");
        for (String feature : featuresInOrder) {
            e.featureMap(feature).add(FeatureMapEntry.datatype("note", "n-" + feature));
        }
        p.addElement(e);
        return p;
    }

    private static Project twoElements(boolean alphaFirst) {
        InMemoryProject p = new InMemoryProject();
        ModelElement alpha = ModelElement.create(A, "Book");
        ModelElement beta = ModelElement.create(B, "Person");
        if (alphaFirst) {
            p.addElement(alpha);
            p.addElement(beta);
        } else {
            p.addElement(beta);
            p.addElement(alpha);
        }
        return p;
    }

    private static Project tags(String... valuesInOrder) {
        InMemoryProject p = new InMemoryProject();
        ModelElement e = ModelElement.create(A, "Book");
        for (String value : valuesInOrder) {
            e.attributeValues("tags").add(value);
        }
        p.addElement(e);
        return p;
    }

    private static Project typed(String type) {
        InMemoryProject p = new InMemoryProject();
        ModelElement e = ModelElement.create(A, type);
        e.setAttribute("title", "same");
        p.addElement(e);
        return p;
    }

    private static Project mapped(String value) {
        InMemoryProject p = new InMemoryProject();
        ModelElement e = ModelElement.create(A, "Book");
        e.mapValues("index").put("k", com.humanfactor.emf.repository.model.MapValue.datatype(value));
        p.addElement(e);
        return p;
    }

    private static Project items(ModelElementId... targetsInOrder) {
        InMemoryProject p = new InMemoryProject();
        ModelElement e = ModelElement.create(A, "List");
        for (ModelElementId target : targetsInOrder) {
            e.references("items").add(target);
        }
        p.addElement(e);
        // Targets added in a fixed order, so the only thing that varies between the two sides is the order of
        // the indexed reference's values — the thing rule 3 says must reach the digest.
        p.addElement(ModelElement.create(T1, "Item"));
        p.addElement(ModelElement.create(T2, "Item"));
        return p;
    }

    // ---- the gate ---------------------------------------------------------------------------------------------

    /**
     * <b>The refusal that keeps the corpus honest.</b> A fixture whose two sides serialise identically is not a
     * cross-order fixture; it is a pair of identical inputs whose digests agree for the least interesting reason
     * there is. Checked before anything else, because every other assertion here would pass on such a pair.
     */
    @Test
    void everyFixturesTwoSidesReallySerialiseDifferently() {
        for (Case c : cases()) {
            String left = Json.write(WireCodec.encodeProject(c.left().get()));
            String right = Json.write(WireCodec.encodeProject(c.right().get()));
            assertNotEquals(left, right,
                    c.name() + ": the two sides encode to identical bytes, so this fixture cannot tell "
                            + "canonicalisation from coincidence — build the second side a different way");
        }
    }

    /** The property itself, on the JVM, before asking whether the browser agrees about it. */
    @Test
    void digestsAgreeWhereTheRuleSaysTheyShould() {
        for (Case c : cases()) {
            String left = ProjectDigest.of(c.left().get());
            String right = ProjectDigest.of(c.right().get());
            if (c.digestsEqual()) {
                assertEquals(left, right,
                        c.name() + " (rule " + c.rule() + "): two routes to the same model digested differently, "
                                + "so the canonicaliser is sensitive to how state was built rather than to what "
                                + "it is\n  left  = " + ProjectDigest.canonicalForm(c.left().get())
                                + "\n  right = " + ProjectDigest.canonicalForm(c.right().get()));
            } else {
                assertNotEquals(left, right,
                        c.name() + " (rule " + c.rule() + "): two models that differ in an INDEXED feature's "
                                + "order digested the same, so the canonicaliser is sorting something it must "
                                + "not — see ProjectDigest rule 3");
            }
        }
    }

    /** At least one of each polarity, so the set cannot quietly become all-positive and prove less. */
    @Test
    void theCorpusKeepsBothPolarities() {
        long positive = cases().stream().filter(Case::digestsEqual).count();
        long negative = cases().size() - positive;
        assertTrue(positive >= 3, "expected at least three cross-order cases, found " + positive);
        assertTrue(negative >= 2,
                "expected at least two order-sensitive negative controls, found " + negative
                        + " — without them a canonicaliser that sorted the whole document would pass");
    }

    @Test
    void fixturesMatchCommittedGoldens() throws IOException {
        boolean write = Boolean.getBoolean("vellum.parity.write");
        Path dir = repoRoot().resolve("vellum-client-web").resolve("parity").resolve("digest");
        if (write) {
            Files.createDirectories(dir);
        }
        for (Case c : cases()) {
            String json = Json.write(fixture(c));
            Path file = dir.resolve(c.name() + ".json");
            if (write) {
                Files.writeString(file, json + "\n");
            } else {
                assertTrue(Files.exists(file),
                        "missing golden fixture " + file + " — regenerate with -Dvellum.parity.write=true");
                assertEquals(json, Files.readString(file).strip(),
                        "golden fixture " + c.name() + " is stale — regenerate with -Dvellum.parity.write=true");
            }
        }
    }

    private static Object fixture(Case c) {
        Project left = c.left().get();
        Project right = c.right().get();
        return Json.obj(
            "name", c.name(),
            "rule", c.rule(),
            "description", c.description(),
            "left", WireCodec.encodeProject(left),
            "right", WireCodec.encodeProject(right),
            "expected", Json.obj(
                "digestsEqual", c.digestsEqual(),
                "leftDigest", ProjectDigest.of(left),
                "rightDigest", ProjectDigest.of(right)));
    }

    private static Path repoRoot() {
        Path p = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (p != null && !Files.isDirectory(p.resolve("vellum-client-web"))) {
            p = p.getParent();
        }
        if (p == null) {
            throw new IllegalStateException("cannot locate the reactor root (no vellum-client-web ancestor)");
        }
        return p;
    }
}
