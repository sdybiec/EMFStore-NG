package com.humanfactor.emf.repository.parity;

import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferIncomingPolicy;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.OverlayDiff;
import com.humanfactor.emf.repository.model.OverlayProject;
import com.humanfactor.emf.repository.model.Project;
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
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.WireCodec;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR 0015 phase 2 — the merge-algebra <b>parity gate</b>, generator side. Runs the real, server-validated
 * {@link Merger} over a curated set of merge scenarios and serializes each as a portable JSON fixture (base project,
 * local ops, incoming ops, and the merged result) via {@link WireCodec}/{@link Json}. Those fixtures are the golden
 * corpus the browser engine (the J2CL transpile of this same code) must reproduce <b>byte-for-byte</b>: because the
 * transpiled engine runs this exact merge + WireCodec, agreement is the property that makes the transpile trustworthy.
 *
 * <p>The fixtures are committed under {@code vellum-client-web/parity/merge/} and consumed by the JS runner
 * ({@code vellum-client-web/test/parity.test.ts}). This test keeps them honest: {@link #fixturesMatchCommittedGoldens}
 * fails if the merger's output drifts from the committed bytes, and regenerates them when run with
 * {@code -Dvellum.parity.write=true}.
 */
class MergeParityFixturesTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final ModelElementId AUTHOR = ModelElementId.fromString("author");
    private static final ModelElementId LIST = ModelElementId.fromString("list");
    private static final ModelElementId ITEM = ModelElementId.fromString("item");
    private static final ModelElementId LIB = ModelElementId.fromString("lib");
    private static final ModelElementId B1 = ModelElementId.fromString("b1");
    private static final ModelElementId SENSOR = ModelElementId.fromString("sensor");
    private static final ModelElementId LEDGER = ModelElementId.fromString("ledger");
    private static final ModelElementId GAUGE = ModelElementId.fromString("gauge");
    private static final ModelElementId SCHEDULE = ModelElementId.fromString("schedule");
    private static final ModelElementId DIALS = ModelElementId.fromString("dials");
    private static final ModelElementId TEXT = ModelElementId.fromString("text");
    private static final ModelElementId ATTACHMENT = ModelElementId.fromString("file:attachment");

    /** One merge scenario. Suppliers hand out fresh instances so each run (determinism check) is independent. */
    private record Scenario(String name, String description, String policy,
                            Supplier<Project> base,
                            Supplier<List<AbstractOperation>> local,
                            Supplier<List<AbstractOperation>> incoming) {}

    private static List<Scenario> scenarios() {
        return List.of(
            new Scenario("attribute-independent-merge",
                "Local edits title, incoming edits a different attribute — a soft merge, no decision.",
                "PreferLocal",
                () -> book("orig", 100),
                () -> List.of(new AttributeOperation(BOOK, "title", "orig", "local")),
                () -> List.of(new AttributeOperation(BOOK, "pages", 100, 200))),

            new Scenario("attribute-conflict-prefer-local",
                "Both edit title; PreferLocal keeps the local value and rebases it onto the incoming edit.",
                "PreferLocal",
                () -> book("orig", 100),
                () -> List.of(new AttributeOperation(BOOK, "title", "orig", "local")),
                () -> List.of(new AttributeOperation(BOOK, "title", "orig", "incoming"))),

            new Scenario("attribute-conflict-prefer-incoming",
                "Both edit title; PreferIncoming drops the local edit in favor of the incoming value.",
                "PreferIncoming",
                () -> book("orig", 100),
                () -> List.of(new AttributeOperation(BOOK, "title", "orig", "local")),
                () -> List.of(new AttributeOperation(BOOK, "title", "orig", "incoming"))),

            new Scenario("attribute-conflict-abort",
                "Both edit title under AbortOnHardConflict — the merge aborts and the workspace is left untouched.",
                "AbortOnHardConflict",
                () -> book("orig", 100),
                () -> List.of(new AttributeOperation(BOOK, "title", "orig", "local")),
                () -> List.of(new AttributeOperation(BOOK, "title", "orig", "incoming"))),

            new Scenario("multiref-concurrent-add-same-target",
                "Both add the same target to a unique multi-reference — set-union converges with no hard conflict.",
                "PreferLocal",
                MergeParityFixturesTest::listWithItem,
                () -> List.of(new MultiReferenceOperation(LIST, "items", true, 0, List.of(ITEM))),
                () -> List.of(new MultiReferenceOperation(LIST, "items", true, 0, List.of(ITEM)))),

            new Scenario("delete-vs-reference-prefer-incoming",
                "Local sets a reference to an element the incoming side deletes; PreferIncoming: delete wins, ref rejected.",
                "PreferIncoming",
                () -> bookAndAuthor(),
                () -> List.of(new SingleReferenceOperation(BOOK, "writtenBy", null, AUTHOR)),
                () -> List.of(new CreateDeleteOperation(ModelElement.create(AUTHOR, "Author"), true))),

            new Scenario("delete-vs-reference-prefer-local",
                "Local sets a reference to an element the incoming side deletes, under PreferLocal. The policy decides for "
                    + "local, but a reference cannot bring a deleted element back: the delete stands and the local "
                    + "reference is dropped, exactly as under PreferIncoming.",
                "PreferLocal",
                () -> bookAndAuthor(),
                () -> List.of(new SingleReferenceOperation(BOOK, "writtenBy", null, AUTHOR)),
                () -> List.of(new CreateDeleteOperation(ModelElement.create(AUTHOR, "Author"), true))),

            new Scenario("delete-vs-reference-abort",
                "Local references an element the incoming side deletes, under AbortOnHardConflict — the hard conflict aborts.",
                "AbortOnHardConflict",
                () -> bookAndAuthor(),
                () -> List.of(new SingleReferenceOperation(BOOK, "writtenBy", null, AUTHOR)),
                () -> List.of(new CreateDeleteOperation(ModelElement.create(AUTHOR, "Author"), true))),

            new Scenario("double-delete-converges",
                "Both sides delete the same element — a concurrent delete converges (the element is gone) with no decision.",
                "AbortOnHardConflict",
                () -> bookAndAuthor(),
                () -> List.of(new CreateDeleteOperation(ModelElement.create(AUTHOR, "Author"), true)),
                () -> List.of(new CreateDeleteOperation(ModelElement.create(AUTHOR, "Author"), true))),

            new Scenario("attribute-idempotent-convergence",
                "Both sides set the same attribute to the same new value — an idempotent edit converges, no hard conflict.",
                "AbortOnHardConflict",
                () -> book("orig", 100),
                () -> List.of(new AttributeOperation(BOOK, "title", "orig", "same")),
                () -> List.of(new AttributeOperation(BOOK, "title", "orig", "same"))),

            new Scenario("multiattribute-concurrent-add-automerge",
                "Both sides add a distinct value to a unique multi-valued attribute — set-union rides both along, no decision.",
                "PreferLocal",
                MergeParityFixturesTest::listWithItem,
                () -> List.of(new MultiAttributeOperation(LIST, "tags", true, 0, List.<Object>of("urgent"), true)),
                () -> List.of(new MultiAttributeOperation(LIST, "tags", true, 0, List.<Object>of("review"), true))),

            new Scenario("featuremap-concurrent-add-datatype",
                "Both sides add a distinct datatype entry to the same feature map — the merger reconciles the two adds.",
                "PreferLocal",
                MergeParityFixturesTest::library,
                () -> List.of(new FeatureMapOperation(LIB, "content", true, 0, FeatureMapEntry.datatype("note", "a"))),
                () -> List.of(new FeatureMapOperation(LIB, "content", true, 0, FeatureMapEntry.datatype("note", "b")))),

            new Scenario("featuremap-add-ref-vs-delete-target-abort",
                "Local adds a feature-map entry referencing an element the incoming side deletes — a hard conflict aborts.",
                "AbortOnHardConflict",
                MergeParityFixturesTest::libraryAndBook,
                () -> List.of(new FeatureMapOperation(LIB, "content", true, 0, FeatureMapEntry.ref("borrowed", B1))),
                () -> List.of(new CreateDeleteOperation(ModelElement.create(B1, "Book"), true))),

            new Scenario("moveattr-reorder-vs-add",
                "Local reorders a multi-valued attribute while incoming appends to it — a reordering and an "
                    + "addition over the same indexed list, which is where an index recorded against the "
                    + "pre-merge state goes wrong if the rebase does not adjust it.",
                "PreferLocal",
                MergeParityFixturesTest::orderedLists,
                () -> List.of(new MAttributeMoveOperation(LIST, "tags", "a", 0, 1)),
                () -> List.of(new MultiAttributeOperation(LIST, "tags", true, 2, List.<Object>of("c"), true))),

            new Scenario("moveref-concurrent-opposite-moves",
                "Both sides reorder the same multi-reference to different orders — and the merger COMPOSES them "
                    + "rather than reporting a conflict: [item,b1,author] becomes [author,b1,item], which is "
                    + "neither side's intended order but the result of rebasing the second move onto the first. "
                    + "The fixture exists to pin that, because it is a semantic choice rather than an obvious "
                    + "one, and nothing else in this corpus states it. Three entries, because over two every "
                    + "move yields the same permutation and the two sides would agree by accident.",
                "PreferLocal",
                MergeParityFixturesTest::orderedLists,
                () -> List.of(new MReferenceMoveOperation(LIST, "items", ITEM, 0, 2)),
                () -> List.of(new MReferenceMoveOperation(LIST, "items", AUTHOR, 2, 0))),

            new Scenario("movefeaturemap-reorder-vs-add",
                "Local reorders a feature map while incoming appends an entry — the feature-map twin of "
                    + "moveattr-reorder-vs-add, over entries rather than plain values.",
                "PreferLocal",
                MergeParityFixturesTest::orderedLists,
                () -> List.of(new FeatureMapMoveOperation(LIST, "content", FeatureMapEntry.datatype("note", "n1"), 0, 1)),
                () -> List.of(new FeatureMapOperation(LIST, "content", true, 2, FeatureMapEntry.datatype("note", "n3")))),

            new Scenario("composite-independent-merge",
                "A composite wrapping two sub-operations on disjoint features, against an incoming edit to a "
                    + "third — the wrapper must rebase as a unit and BOTH sub-operations must land. A fixture "
                    + "reading only one of them would pass on a composite that lost half of what it wrapped.",
                "PreferLocal",
                MergeParityFixturesTest::orderedLists,
                () -> List.of(new CompositeOperation(List.of(
                        new AttributeOperation(LIST, "title", "orig", "local"),
                        new MultiAttributeOperation(LIST, "tags", true, 2, List.<Object>of("z"), true)),
                        LIST, "grouped edit")),
                () -> List.of(new AttributeOperation(ITEM, "label", null, "incoming"))),

            new Scenario("composite-vs-conflicting-edit",
                "A composite whose sub-operation edits the same attribute the incoming side edits — the "
                    + "conflict has to be detected through the wrapper, not merely on the ops beside it.",
                "PreferLocal",
                MergeParityFixturesTest::orderedLists,
                () -> List.of(new CompositeOperation(List.of(
                        new AttributeOperation(LIST, "title", "orig", "local"),
                        new MultiAttributeOperation(LIST, "tags", true, 2, List.<Object>of("z"), true)),
                        LIST, "grouped edit")),
                () -> List.of(new AttributeOperation(LIST, "title", "orig", "incoming"))),

            new Scenario("map-element-keyed-disjoint-keys",
                "Both sides put into a map whose KEYS are elements, at different keys — the merger rides both "
                    + "along. The fixture exists for the key's wire shape as much as for the merge: a map key is "
                    + "encoded by encodeValue, so an element key travels as {k:\"ref\"} and not as the "
                    + "{ref:...} a reference-valued map ENTRY carries.",
                "PreferLocal",
                MergeParityFixturesTest::shelfKeyedByElement,
                // The base holds b1 -> "seed", so the local put's old value is "seed". It was null until the browser's
                // journal rebuilt a base from the server's operations and found the engine's own base, derived by
                // undoing this put, had lost "seed" (design ledger, 2026-12-10).
                () -> List.of(new MapOperation(LIB, "byElement", B1, MapValue.datatype("seed"), MapValue.datatype("local"))),
                () -> List.of(new MapOperation(LIB, "byElement", AUTHOR, null, MapValue.datatype("incoming")))),

            new Scenario("map-element-keyed-same-key-conflict",
                "Both sides put a different value at the SAME element key — key equality is over ModelElementId "
                    + "rather than over a string, which is the part a string-keyed fixture cannot reach. "
                    + "PreferLocal decides it.",
                "PreferLocal",
                MergeParityFixturesTest::shelfKeyedByElement,
                () -> List.of(new MapOperation(LIB, "byElement", B1, MapValue.datatype("seed"), MapValue.datatype("local"))),
                () -> List.of(new MapOperation(LIB, "byElement", B1, MapValue.datatype("seed"), MapValue.datatype("incoming")))),

            new Scenario("attribute-double-formatting",
                "An independent merge whose values are doubles chosen where Java's and JavaScript's "
                    + "number-to-string algorithms disagree, plus the non-finite and 64-bit values no JSON number "
                    + "could carry — the fixture exists to hold the numeric wire form to the transpiled engine, "
                    + "not to exercise the merger.",
                "PreferLocal",
                MergeParityFixturesTest::reading,
                () -> List.of(new AttributeOperation(SENSOR, "fraction", 0.1d, 0.30000000000000004d)),
                () -> List.of(new AttributeOperation(SENSOR, "scale", 2.0d, 2.5d))),

            new Scenario("attribute-arbitrary-precision",
                "An independent merge over BigDecimal and BigInteger values, chosen where toString is not the "
                    + "identity on its own input — trailing zeros, negative scale, and the adjusted-exponent "
                    + "threshold where the JDK switches to scientific notation. The fixture exists to hold "
                    + "J2CL's emulation of those rules to the JDK's, which nothing had ever checked.",
                "PreferLocal",
                MergeParityFixturesTest::ledger,
                () -> List.of(new AttributeOperation(LEDGER, "balance",
                        new BigDecimal("1.10"), new BigDecimal("1.100"))),
                () -> List.of(new AttributeOperation(LEDGER, "count",
                        new BigInteger("1"), new BigInteger("123456789012345678901234567890")))),

            new Scenario("attribute-float-narrowing",
                "An independent merge over float values. Encoding widens a float to double and decoding narrows "
                    + "it back, so this exists to hold J2CL's narrowing — implemented with Math.fround — to the "
                    + "JVM's, at the boundaries where the two could disagree.",
                "PreferLocal",
                MergeParityFixturesTest::gauge,
                () -> List.of(new AttributeOperation(GAUGE, "reading", 0.1f, 0.2f)),
                () -> List.of(new AttributeOperation(GAUGE, "trim", 1.0f, 1.5f))),

            new Scenario("attribute-instant-precision",
                "An independent merge over Instant values, at each fractional-second width ISO-8601 prints "
                    + "differently and on both sides of the epoch — the analogue of BigDecimal's scale rules, "
                    + "and the one kind whose emulation might not exist at all.",
                "PreferLocal",
                MergeParityFixturesTest::schedule,
                () -> List.of(new AttributeOperation(SCHEDULE, "startedAt",
                        Instant.EPOCH, Instant.ofEpochSecond(1_700_000_000L, 123_456_789))),
                () -> List.of(new AttributeOperation(SCHEDULE, "endedAt",
                        Instant.ofEpochSecond(1), Instant.ofEpochMilli(1_500)))),

            new Scenario("attribute-scalar-kinds",
                "An independent merge over the remaining scalar kinds — boolean, short, byte and "
                    + "element-id-as-value — at the boundaries where a narrowing cast could disagree.",
                "PreferLocal",
                MergeParityFixturesTest::dials,
                () -> List.of(new AttributeOperation(DIALS, "editedFlag", Boolean.TRUE, Boolean.FALSE)),
                () -> List.of(new AttributeOperation(DIALS, "editedShort",
                        (short) 1, (short) 2))),

            new Scenario("attribute-text-escaping",
                "An independent merge over strings and chars that exercise Json.writeString — every escape in "
                    + "its table, the control characters below 0x20 it spells as \\u, and non-ASCII it emits "
                    + "raw. The corpus's 67 string values were ten lowercase ASCII words, so none of that code "
                    + "had ever crossed the boundary.",
                "PreferLocal",
                MergeParityFixturesTest::text,
                () -> List.of(new AttributeOperation(TEXT, "editedLocal", "a", "a\"b")),
                () -> List.of(new AttributeOperation(TEXT, "editedIncoming", "b", "a\\b"))),

            new Scenario("create-with-long-attributes",
                "Incoming creates an element holding long values, and sets a long that was unset — the shape of a "
                    + "File node's size. Every other long in the corpus replaced a long, so none had been compared "
                    + "with a missing value, and J2CL's Long.equals(null) throws where the JVM's returns false.",
                "PreferLocal",
                MergeParityFixturesTest::listWithItem,
                () -> List.of(),
                () -> List.of(new CreateDeleteOperation(attachment(), false),
                        new AttributeOperation(ITEM, "count", null, 7L)))
        );
    }

    // ---- scenario base builders ------------------------------------------------------------------------------------

    private static Project book(String title, int pages) {
        InMemoryProject p = new InMemoryProject();
        ModelElement b = ModelElement.create(BOOK, "Book");
        b.setAttribute("title", title);
        b.setAttribute("pages", pages);
        p.addElement(b);
        return p;
    }

    /** A created element with long values at the boundaries a double cannot hold, as a File node carries size. */
    private static ModelElement attachment() {
        ModelElement a = ModelElement.create(ATTACHMENT, "File");
        a.setAttribute("name", "cover.png");
        a.setAttribute("size", 12L);
        a.setAttribute("largest", Long.MAX_VALUE);
        a.setAttribute("smallest", Long.MIN_VALUE);
        return a;
    }

    private static Project listWithItem() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(LIST, "List"));
        p.addElement(ModelElement.create(ITEM, "Item"));
        return p;
    }

    private static Project bookAndAuthor() {
        InMemoryProject p = new InMemoryProject();
        ModelElement b = ModelElement.create(BOOK, "Book");
        b.setAttribute("title", "orig");
        p.addElement(b);
        p.addElement(ModelElement.create(AUTHOR, "Author"));
        return p;
    }

    private static Project library() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(LIB, "Library"));
        return p;
    }

    /**
     * The base for {@code attribute-double-formatting}, and the values are the whole point of it.
     *
     * <p>The canonical wire form is JSON <em>text</em>, and {@code Json.writeNumber} renders a double with
     * {@code StringBuilder.append(double)} — that is, {@code Double.toString}, which J2CL <b>emulates</b>. If the
     * emulation defers to JavaScript's number-to-string algorithm, the transpiled engine writes different bytes
     * for the same model, and every consumer of this corpus is affected: the parity gate compares bytes, and the
     * state digest defined over this same text would report drift between two replicas that agree.
     *
     * <p>So the attributes below are not arbitrary doubles. Each is a value where {@code Double.toString} and
     * JavaScript's {@code String(x)} are known to differ, plus one control where they agree:
     *
     * <table><caption>chosen divergences</caption>
     * <tr><th>attribute</th><th>Java</th><th>JavaScript</th></tr>
     * <tr><td>{@code whole}</td><td>{@code 1.0}</td><td>{@code 1}</td></tr>
     * <tr><td>{@code scale} (after merge, {@code 2.5})</td><td colspan="2">agree</td></tr>
     * <tr><td>{@code exponentLarge}</td><td>{@code 1.0E21}</td><td>{@code 1e+21}</td></tr>
     * <tr><td>{@code exponentSmall}</td><td>{@code 1.0E-7}</td><td>{@code 1e-7}</td></tr>
     * <tr><td>{@code integralExponent}</td><td>{@code 1.0E7}</td><td>{@code 10000000}</td></tr>
     * <tr><td>{@code subnormal}</td><td>{@code 4.9E-324}</td><td>{@code 5e-324}</td></tr>
     * <tr><td>{@code fraction}</td><td colspan="2">{@code 0.1} — the control; both agree</td></tr>
     * </table>
     *
     * <p>A fixture carrying one benign double would pass and prove nothing, which is the failure this whole line
     * of work keeps finding: <b>a check that cannot fail looks exactly like a check that found nothing wrong.</b>
     * The control is here for the opposite reason — if it ever diverges too, the problem is not formatting.
     *
     * <p>{@code scale} exists only to give the incoming side something to edit. The first draft had the incoming
     * op edit {@code whole}, which replaced {@code 1.0} with {@code 2.5} in the merged project and so left the
     * single most common divergence — a whole-number double, {@code 1.0} against {@code 1} — out of the output
     * the gate compares. The fixture was carrying the interesting value and then overwriting it.
     */
    private static Project reading() {
        InMemoryProject p = new InMemoryProject();
        ModelElement r = ModelElement.create(SENSOR, "Reading");
        r.setAttribute("whole", 1.0d);
        r.setAttribute("scale", 2.0d);
        r.setAttribute("exponentLarge", 1.0E21d);
        r.setAttribute("exponentSmall", 1.0E-7d);
        r.setAttribute("integralExponent", 1.0E7d);
        r.setAttribute("subnormal", Double.MIN_VALUE);
        r.setAttribute("fraction", 0.1d);
        // Added once the encoding moved to bit patterns, because these are what it bought and none of them could
        // have appeared here before: the first two could not be serialised at all (Json.writeNumber refuses a
        // non-finite number), the third survived Java's formatter and not JavaScript's, and the fourth is the
        // long that any JavaScript consumer rounded to 9223372036854776000.
        r.setAttribute("infinite", Double.POSITIVE_INFINITY);
        r.setAttribute("notANumber", Double.NaN);
        r.setAttribute("negativeZero", -0.0d);
        r.setAttribute("bigLong", Long.MAX_VALUE);
        p.addElement(r);
        return p;
    }

    /**
     * The base for {@code attribute-arbitrary-precision}, and as with {@code reading()} the values are the point.
     *
     * <p>{@code bi} and {@code bd} were already carried as strings, so they were never exposed to either
     * runtime's number formatter and looked safe. They are not automatically safe, because
     * {@link BigDecimal#toString()} <b>is not the identity on its own input</b> — it preserves trailing zeros,
     * keeps a negative scale in scientific form, and switches to scientific notation when the adjusted exponent
     * drops below -6. Those are three separate rules in the JDK's specification, and the browser runs J2CL's
     * emulation of them. Nothing has ever compared the two.
     *
     * <table><caption>chosen for the rule each exercises</caption>
     * <tr><th>attribute</th><th>value</th><th>the rule</th></tr>
     * <tr><td>{@code trailingZero}</td><td>{@code 1.10}</td><td>scale 2 survives; must not normalise to 1.1</td></tr>
     * <tr><td>{@code negativeScale}</td><td>{@code 1E+3}</td><td>negative scale stays scientific</td></tr>
     * <tr><td>{@code justPlain}</td><td>{@code 0.000001}</td><td>adjusted exponent -6: stays plain</td></tr>
     * <tr><td>{@code justScientific}</td><td>{@code 0.0000001}</td><td>adjusted exponent -7: becomes {@code 1E-7}</td></tr>
     * <tr><td>{@code zeroWithScale}</td><td>{@code 0.00}</td><td>a zero still carries its scale</td></tr>
     * <tr><td>{@code signedTrailing}</td><td>{@code -1.500}</td><td>sign and trailing zeros together</td></tr>
     * <tr><td>{@code huge}</td><td>30 digits and a fraction</td><td>beyond any double, which is the whole reason the kind exists</td></tr>
     * <tr><td>{@code signedZeroInteger}</td><td>{@code -0}</td><td>{@code BigInteger} normalises it to {@code 0}</td></tr>
     * </table>
     *
     * <p>The last two rows in that table are the ones a careless check gets wrong. A first probe of these values
     * compared the engine's output against the <em>input strings</em> and reported two divergences — the two
     * cases where the JDK itself rewrites the input. <b>The oracle was wrong, not the engine.</b> The right
     * oracle is this generator: whatever the JVM writes is the golden, and the question is only whether the
     * transpile writes the same thing.
     */
    private static Project ledger() {
        InMemoryProject p = new InMemoryProject();
        ModelElement l = ModelElement.create(LEDGER, "Ledger");
        l.setAttribute("balance", new BigDecimal("1.10"));
        l.setAttribute("count", new BigInteger("1"));
        l.setAttribute("trailingZero", new BigDecimal("2.00"));
        l.setAttribute("negativeScale", new BigDecimal("1E+3"));
        l.setAttribute("justPlain", new BigDecimal("0.000001"));
        l.setAttribute("justScientific", new BigDecimal("0.0000001"));
        l.setAttribute("zeroWithScale", new BigDecimal("0.00"));
        l.setAttribute("signedTrailing", new BigDecimal("-1.500"));
        l.setAttribute("huge", new BigDecimal("123456789012345678901234567890.123456789"));
        l.setAttribute("signedZeroInteger", new BigInteger("-0"));
        p.addElement(l);
        return p;
    }

    /**
     * The base for {@code attribute-float-narrowing}.
     *
     * <p>A float's wire form is the bit pattern of the <em>double</em> it widens to, which is exact and shared
     * with {@code d}. So the encoding half needs no separate check. What is untested is the <b>decode</b>: the
     * {@code (float)} narrowing, which J2CL implements with {@code Math.fround}. The values below are the ones
     * where a narrowing can differ if it is not exactly round-to-nearest-even in binary32 — the subnormal floor,
     * the largest finite value, the normal/subnormal boundary, a decimal that is not exactly representable, and
     * the signed zero and non-finites that carry no mantissa at all.
     */
    private static Project gauge() {
        InMemoryProject p = new InMemoryProject();
        ModelElement g = ModelElement.create(GAUGE, "Gauge");
        g.setAttribute("reading", 0.1f);          // not exactly representable in binary32
        g.setAttribute("trim", 1.0f);
        g.setAttribute("smallest", Float.MIN_VALUE);    // 1.4E-45, subnormal
        g.setAttribute("smallestNormal", Float.MIN_NORMAL);
        g.setAttribute("largest", Float.MAX_VALUE);
        g.setAttribute("negativeZero", -0.0f);
        g.setAttribute("infinite", Float.NEGATIVE_INFINITY);
        g.setAttribute("notANumber", Float.NaN);
        p.addElement(g);
        return p;
    }

    /**
     * The base for {@code attribute-instant-precision}, and the kind with the most ways to go wrong.
     *
     * <p>{@code Instant.toString} is {@code DateTimeFormatter.ISO_INSTANT}, which prints the fractional second
     * in <b>groups of three digits</b> — nothing, milli, micro or nano — chosen by the smallest group that
     * represents the value exactly, and omits the fraction entirely when it is zero. That is the same shape of
     * rule as {@code BigDecimal}'s scale, and it is decided by an emulation in the browser. Dates before the
     * epoch and outside four-digit years add their own formatting branches.
     *
     * <p>It is also the kind most likely to be missing rather than wrong: {@code java.time} is emulated only in
     * part by J2CL, and a stub that compiles and throws at runtime would leave a {@code t} attribute working on
     * the server and failing in the browser — which no Java test could see.
     */
    private static Project schedule() {
        InMemoryProject p = new InMemoryProject();
        ModelElement s = ModelElement.create(SCHEDULE, "Schedule");
        s.setAttribute("startedAt", Instant.EPOCH);                             // no fraction printed
        s.setAttribute("endedAt", Instant.ofEpochSecond(1));
        s.setAttribute("milli", Instant.ofEpochMilli(1_500));                   // 3 digits
        s.setAttribute("micro", Instant.ofEpochSecond(0, 1_000));               // 6 digits
        s.setAttribute("nano", Instant.ofEpochSecond(0, 1));                    // 9 digits
        s.setAttribute("beforeEpoch", Instant.ofEpochSecond(-1));               // 1969-12-31T23:59:59Z
        s.setAttribute("beforeEpochWithNanos", Instant.ofEpochSecond(-1, 1));
        s.setAttribute("farFuture", Instant.ofEpochSecond(253_402_300_799L));   // 9999-12-31T23:59:59Z
        s.setAttribute("beyondFourDigitYears", Instant.ofEpochSecond(253_402_300_800L));
        p.addElement(s);
        return p;
    }

    /**
     * The base for {@code attribute-scalar-kinds} — {@code b}, {@code sh}, {@code by} and {@code ref}.
     *
     * <p>These are the kinds with no formatter to disagree about: a boolean is a JSON literal, a short and a
     * byte are small integers that fit a double exactly, and an element id is carried as its own string. What
     * is left to check is the <b>narrowing on decode</b> — {@code (short)} and {@code (byte)} are two's
     * complement truncations, which J2CL implements with bit operations rather than with the JVM's — so the
     * values below are the wrap points and the signed extremes rather than a spread of ordinary numbers.
     */
    private static Project dials() {
        InMemoryProject p = new InMemoryProject();
        ModelElement d = ModelElement.create(DIALS, "Dials");
        d.setAttribute("flagOn", Boolean.TRUE);
        d.setAttribute("flagOff", Boolean.FALSE);
        // Separate targets for the two operations, so no boundary value below is overwritten before the gate
        // compares it — the mistake the double fixture made on its first draft and this one repeated.
        d.setAttribute("editedFlag", Boolean.TRUE);
        d.setAttribute("editedShort", (short) 1);
        d.setAttribute("smallestShort", Short.MIN_VALUE);
        d.setAttribute("largestShort", Short.MAX_VALUE);
        d.setAttribute("negativeShort", (short) -1);
        d.setAttribute("smallestByte", Byte.MIN_VALUE);
        d.setAttribute("largestByte", Byte.MAX_VALUE);
        d.setAttribute("negativeByte", (byte) -1);
        d.setAttribute("pointsAt", ModelElementId.fromString("some-other-element"));
        p.addElement(d);
        return p;
    }

    /**
     * The base for {@code attribute-text-escaping}, which is the fixture this sweep did not expect to need.
     *
     * <p>{@code c} was filed with the cheap kinds — "a one-character string, nothing to disagree about". That
     * was wrong in an interesting way: a char is written by {@code Json.writeString}, the same hand-written
     * escaper every {@code s} value goes through, and <b>the corpus's 67 string values were ten lowercase ASCII
     * words</b>. Not one escape, not one byte above {@code 0x7f}, in the most-used kind in the corpus. So the
     * escaper — seven named escapes, a {@code \\u} path for everything below {@code 0x20} built from
     * {@code Integer.toHexString} with manual zero-padding, and raw pass-through above it — had never been
     * executed on anything but {@code [a-z]} by the gate that exists to prove the transpile faithful.
     *
     * <p>Deliberately excluded: an unpaired surrogate. A Java {@code char} can hold one, and it is not a
     * portability question at all — {@code Files.writeString} throws {@code UnmappableCharacterException},
     * because the wire form is UTF-8 text and a lone surrogate has no UTF-8 encoding. That is a property of the
     * format, it fails loudly on the JVM before anything reaches a browser, and a fixture cannot carry it.
     */
    private static Project text() {
        InMemoryProject p = new InMemoryProject();
        ModelElement t = ModelElement.create(TEXT, "Text");
        t.setAttribute("quote", "\"");
        t.setAttribute("backslash", "\\");
        t.setAttribute("editedLocal", "a");       // the two operations get their own targets, so every
        t.setAttribute("editedIncoming", "b");    // value listed here survives into the merged project
        t.setAttribute("allSevenEscapes", "\"\\\n\r\t\b\f");
        t.setAttribute("nul", String.valueOf((char) 0x00));
        t.setAttribute("unitSeparator", String.valueOf((char) 0x1f));
        t.setAttribute("del", String.valueOf((char) 0x7f));                 // 0x7f is NOT escaped — above the < 0x20 branch
        t.setAttribute("latin1", "café");
        t.setAttribute("cjk", "中文");
        t.setAttribute("astral", "😀");        // one code point, two chars
        t.setAttribute("charQuote", '"');
        t.setAttribute("charBackslash", '\\');
        t.setAttribute("charNewline", '\n');
        t.setAttribute("charNul", (char) 0x00);
        t.setAttribute("charUnitSeparator", (char) 0x1f);
        t.setAttribute("charDel", (char) 0x7f);
        t.setAttribute("charLatin1", 'é');
        t.setAttribute("charCjk", '中');
        p.addElement(t);
        return p;
    }

    private static Project libraryAndBook() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(LIB, "Library"));
        p.addElement(ModelElement.create(B1, "Book"));
        return p;
    }

    /**
     * The base for the two {@code map-element-keyed-*} scenarios: a library whose {@code byElement} map is keyed by
     * <em>elements</em>, with one entry already present at {@code b1}.
     *
     * <p>Seeding the base matters more here than in most fixtures. The corpus compares the {@code base} encoding
     * byte for byte as well as the merged one, so a pre-existing entry puts the element-key wire form on both
     * sides of the comparison rather than only in the output. It also gives the same-key scenario a non-null
     * {@code oldValue} to record, which is the half of {@link MapOperation} a fresh insert never exercises.
     *
     * <p><b>Why this shape was missing.</b> The corpus had no {@link MapOperation} at all — the {@code map}
     * family is not among the six {@code REQUIRED_FAMILIES} the JS loader insists on — so until now neither a
     * string-keyed nor an element-keyed map had ever crossed the transpile boundary through this gate. The
     * element key is the sharper of the two: it is a tagged value ({@code {k:"ref", v:"<id>"}}) where a
     * reference-valued map <em>entry</em> is a {@code MapValue} ({@code {ref:"<id>"}}), and confusing the two is
     * exactly the defect the engine-soak tier integrity oracle carried for its whole life.
     */
    private static Project shelfKeyedByElement() {
        InMemoryProject p = new InMemoryProject();
        ModelElement lib = ModelElement.create(LIB, "Library");
        lib.mapValues("byElement").put(B1, MapValue.datatype("seed"));
        p.addElement(lib);
        p.addElement(ModelElement.create(B1, "Book"));
        p.addElement(ModelElement.create(AUTHOR, "Author"));
        return p;
    }

    /**
     * The base for the four {@code move*} / {@code composite} scenarios: one element whose three <em>indexed</em>
     * features are already populated, plus the elements its reference list names.
     *
     * <p>Seeded, and seeded with <b>three</b> reference entries rather than two, for a reason the browser tiers
     * ran into first. A move over a list of fewer than two entries cannot express a reordering at all, so it is a
     * no-op that still reports as driven; and over exactly two entries every move produces the same permutation,
     * so two sides moving <em>different</em> values reach the same result and the concurrent case is degenerate.
     * Three entries is the smallest list on which two moves can genuinely disagree, which is what
     * {@code moveref-concurrent-opposite-moves} needs to be a conflict rather than a coincidence.
     */
    private static Project orderedLists() {
        InMemoryProject p = new InMemoryProject();
        ModelElement l = ModelElement.create(LIST, "List");
        l.setAttribute("title", "orig");
        l.attributeValues("tags").addAll(List.of("a", "b"));
        l.references("items").addAll(List.of(ITEM, B1, AUTHOR));
        l.featureMap("content").addAll(List.of(
                FeatureMapEntry.datatype("note", "n1"),
                FeatureMapEntry.datatype("note", "n2")));
        p.addElement(l);
        p.addElement(ModelElement.create(ITEM, "Item"));
        p.addElement(ModelElement.create(B1, "Book"));
        p.addElement(ModelElement.create(AUTHOR, "Author"));
        return p;
    }

    private static HeadlessMergePolicy policyFor(String name) {
        return switch (name) {
            case "PreferLocal" -> new PreferLocalPolicy();
            case "PreferIncoming" -> new PreferIncomingPolicy();
            case "AbortOnHardConflict" -> new AbortOnHardConflictPolicy();
            default -> throw new IllegalArgumentException("unknown policy " + name);
        };
    }

    /** Runs one scenario through the real merger and returns the fixture as a neutral JSON structure. */
    private static Object buildFixture(Scenario scenario) {
        Project workspace = scenario.base().get().copy();
        List<AbstractOperation> local = new ArrayList<>(scenario.local().get());
        List<AbstractOperation> incoming = new ArrayList<>(scenario.incoming().get());
        for (AbstractOperation op : local) {
            op.apply(workspace); // the merger expects the workspace already at base + local
        }
        MergeResult result = new Merger().merge(workspace, local, incoming, policyFor(scenario.policy()));
        return Json.obj(
            "name", scenario.name(),
            "description", scenario.description(),
            "policy", scenario.policy(),
            "base", WireCodec.encodeProject(scenario.base().get()),
            "local", WireCodec.encodeOps(scenario.local().get()),
            "incoming", WireCodec.encodeOps(scenario.incoming().get()),
            "expected", Json.obj(
                "status", result.status().name(),
                "decisionCount", result.decisions().size(),
                "mergedProject", WireCodec.encodeProject(workspace),
                "mergedPending", WireCodec.encodeOps(result.mergedPending()),
                // The state digest of the merged project, so the browser's hash is measured against the JVM's
                // rather than merely existing. Added once ProjectDigest could run in the browser at all; before
                // that the transpiled engine had no SHA-256 and this field would have had nothing to compare to.
                "mergedDigest", ProjectDigest.of(workspace)));
    }

    /**
     * Every scenario merged on an {@link OverlayProject} over the workspace, then written in by {@link OverlayDiff},
     * leaves the workspace and the merged pending exactly as merging in place does, digest included (design note
     * {@code metamodel-aware-merging.md}, step 2). On a neutral workspace the two must agree to the byte: anything
     * else is the overlay or the diff changing what a merge means.
     */
    @Test void everyScenarioMergesOnAnOverlayAsItDoesInPlace() {
        for (Scenario scenario : scenarios()) {
            Project inPlace = scenario.base().get().copy();
            Project overlaid = scenario.base().get().copy();
            List<AbstractOperation> local = new ArrayList<>(scenario.local().get());
            for (AbstractOperation op : local) {
                op.apply(inPlace);
            }
            for (AbstractOperation op : scenario.local().get()) {
                op.apply(overlaid);
            }
            MergeResult expected = new Merger().merge(inPlace, local, new ArrayList<>(scenario.incoming().get()),
                    policyFor(scenario.policy()));
            OverlayProject overlay = new OverlayProject(overlaid);
            MergeResult actual = new Merger().merge(overlay, new ArrayList<>(scenario.local().get()),
                    new ArrayList<>(scenario.incoming().get()), policyFor(scenario.policy()));
            if (!actual.isAborted()) {
                OverlayDiff.apply(overlay);
            }
            assertEquals(expected.status(), actual.status(), scenario.name() + ": status");
            assertEquals(Json.write(WireCodec.encodeOps(expected.mergedPending())),
                    Json.write(WireCodec.encodeOps(actual.mergedPending())), scenario.name() + ": merged pending");
            assertEquals(ProjectDigest.of(inPlace), ProjectDigest.of(overlaid), scenario.name() + ": merged project");
        }
    }

    // ---- the gate: the fixtures are deterministic, round-trip, and match the committed goldens ----------------------

    @Test void fixturesAreDeterministicAndRoundTrip() {
        for (Scenario scenario : scenarios()) {
            String first = Json.write(buildFixture(scenario));
            String second = Json.write(buildFixture(scenario));
            assertEquals(first, second, "merge is non-deterministic for " + scenario.name());

            // Every serialized project/op list must survive a WireCodec decode→encode unchanged, so the golden bytes
            // are a faithful, replayable wire form (the same property the JS runner relies on).
            Object fixture = buildFixture(scenario);
            Object expected = ((java.util.Map<?, ?>) fixture).get("expected");
            Object mergedProject = ((java.util.Map<?, ?>) expected).get("mergedProject");
            Object mergedPending = ((java.util.Map<?, ?>) expected).get("mergedPending");
            assertEquals(Json.write(mergedProject),
                Json.write(WireCodec.encodeProject(WireCodec.decodeProject(reparse(mergedProject)))),
                "mergedProject does not round-trip for " + scenario.name());
            assertEquals(Json.write(mergedPending),
                Json.write(WireCodec.encodeOps(WireCodec.decodeOps(reparse(mergedPending)))),
                "mergedPending does not round-trip for " + scenario.name());
        }
    }

    @Test void fixturesMatchCommittedGoldens() throws IOException {
        boolean write = Boolean.getBoolean("vellum.parity.write");
        Path dir = repoRoot().resolve("vellum-client-web").resolve("parity").resolve("merge");
        if (write) {
            Files.createDirectories(dir);
        }
        for (Scenario scenario : scenarios()) {
            String json = Json.write(buildFixture(scenario));
            Path file = dir.resolve(scenario.name() + ".json");
            if (write) {
                Files.writeString(file, json + "\n");
            } else {
                assertTrue(Files.exists(file),
                    "missing golden fixture " + file + " — regenerate with -Dvellum.parity.write=true");
                assertEquals(json, Files.readString(file).strip(),
                    "golden fixture " + scenario.name() + " is stale — regenerate with -Dvellum.parity.write=true");
            }
        }
    }

    private static Object reparse(Object neutral) {
        return Json.parse(Json.write(neutral));
    }

    /** Locates the reactor root by walking up until the sibling {@code vellum-client-web} package appears. */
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
