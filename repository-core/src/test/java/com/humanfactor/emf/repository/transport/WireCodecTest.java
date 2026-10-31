package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The JSON wire codec (spec §3.2): every operation kind, typed attribute value, model
 * element, project, and change package survives a write → parse → decode round trip
 * unchanged — independent of any network.
 */
class WireCodecTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId author = ModelElementId.fromString("author");
    private final ModelElementId shelf = ModelElementId.fromString("shelf");
    private final LogMessage log = new LogMessage("scott", Instant.EPOCH, "edit");

    private AbstractOperation roundTrip(AbstractOperation op) {
        return WireCodec.decodeOp(Json.parse(Json.write(WireCodec.encodeOp(op))));
    }

    @Test
    void attributeValuesPreserveTheirExactJavaType() {
        assertEquals(new AttributeOperation(book, "title", "old", "new"),
                roundTrip(new AttributeOperation(book, "title", "old", "new")));

        AbstractOperation intOp = roundTrip(new AttributeOperation(book, "copies", null, 3));
        assertEquals(new AttributeOperation(book, "copies", null, 3), intOp);
        assertEquals(Integer.class, ((AttributeOperation) intOp).newValue().getClass()); // not widened to Long

        assertEquals(new AttributeOperation(book, "inPrint", null, Boolean.TRUE),
                roundTrip(new AttributeOperation(book, "inPrint", null, Boolean.TRUE)));
        assertEquals(new AttributeOperation(book, "isbn", null, 9780262045630L),
                roundTrip(new AttributeOperation(book, "isbn", null, 9780262045630L)));
        assertEquals(new AttributeOperation(book, "price", null, 39.95d),
                roundTrip(new AttributeOperation(book, "price", null, 39.95d)));
    }

    /**
     * <b>The JVM half of the pin.</b> The exact text a double, float and long serialise to.
     *
     * <p>This is the assertion that makes the encoding decidable rather than trusted. The bit patterns below are
     * IEEE-754 binary64, published and checkable against any reference — {@code 1.0} is
     * {@code 0x3FF0000000000000}, {@code -0.0} is {@code 0x8000000000000000}, {@code +∞} is
     * {@code 0x7FF0000000000000} — so "is this really the bit pattern?" has an answer that does not depend on
     * this codebase agreeing with itself. The browser half is the parity gate's text stage, which replays the
     * {@code attribute-double-formatting} fixture through the transpiled engine and compares the bytes; before
     * this encoding it was a declared divergence, and it agrees now.
     *
     * <p>A test that only asserted a round trip would pass on the old encoding too. <b>Round-tripping proves the
     * writer and reader agree with each other, which is exactly what two disagreeing runtimes each do
     * privately.</b> Only the text pins the thing that crosses.
     */
    @Test
    void theExactTextOfADoubleFloatAndLongIsPinned() {
        assertEquals("{\"k\":\"d\",\"v\":\"4607182418800017408\"}", Json.write(WireCodec.encodeValue(1.0d)));
        assertEquals("{\"k\":\"d\",\"v\":\"-9223372036854775808\"}", Json.write(WireCodec.encodeValue(-0.0d)));
        assertEquals("{\"k\":\"d\",\"v\":\"9218868437227405312\"}",
                Json.write(WireCodec.encodeValue(Double.POSITIVE_INFINITY)));
        assertEquals("{\"k\":\"d\",\"v\":\"1\"}", Json.write(WireCodec.encodeValue(Double.MIN_VALUE)));
        assertEquals("{\"k\":\"f\",\"v\":\"4607182418800017408\"}", Json.write(WireCodec.encodeValue(1.0f)));
        assertEquals("{\"k\":\"l\",\"v\":\"9223372036854775807\"}", Json.write(WireCodec.encodeValue(Long.MAX_VALUE)));

        // And the tag still names the Java type, so nothing above changed what a kind means.
        assertEquals(Double.class, WireCodec.decodeValue(WireCodec.encodeValue(1.0d)).getClass());
        assertEquals(Float.class, WireCodec.decodeValue(WireCodec.encodeValue(1.0f)).getClass());
        assertEquals(Long.class, WireCodec.decodeValue(WireCodec.encodeValue(1L)).getClass());
    }

    /**
     * The values the old encoding could not carry, and the one it silently destroyed.
     *
     * <p>{@code -0.0} and the non-finite doubles are the first three: {@code Json.writeNumber} throws on a
     * non-finite number, so a model holding one could not be serialised at all, and {@code -0.0} survived Java's
     * formatter but not JavaScript's. {@code Long.MAX_VALUE} is the fourth and the worst, because it did not
     * fail — it came back as {@code 9223372036854776000} from any JavaScript consumer, including the browser
     * client's own pending-log recovery.
     */
    @Test
    void valuesTheOldEncodingCouldNotCarryNowRoundTrip() {
        for (double d : new double[] {
                -0.0d, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN,
                Double.MIN_VALUE, Double.MAX_VALUE, 1.0E21d, 1.0E-7d, 0.1d }) {
            Object back = WireCodec.decodeValue(Json.parse(Json.write(WireCodec.encodeValue(d))));
            assertEquals(Double.valueOf(d), back, "double did not survive the wire form: " + d);
            assertEquals(Double.doubleToLongBits(d), Double.doubleToLongBits((Double) back),
                    "the bits differ, so -0.0 or a NaN payload was flattened: " + d);
        }
        for (long l : new long[] { Long.MIN_VALUE, -9007199254740993L, 9007199254740993L, Long.MAX_VALUE }) {
            assertEquals(Long.valueOf(l), WireCodec.decodeValue(Json.parse(Json.write(WireCodec.encodeValue(l)))),
                    "long did not survive the wire form: " + l);
        }
    }

    /**
     * A blob written before this change still decodes — the half of a format change that is easy to forget and
     * expensive to get wrong, since every stored snapshot and every replayed operation is one of these.
     */
    /**
     * <b>The JVM half of the pin for {@code t}.</b> Two integers, no calendar.
     *
     * <p>An {@code Instant} used to travel as {@code Instant.toString()}, and the browser's hand-written
     * {@code java.time} stand-in throws on ISO text — so a project with a date attribute could not be decoded
     * there at all. The values below are the ones ISO-8601 prints differently, which is exactly what the wire
     * form no longer depends on: each becomes the same two integers regardless.
     */
    @Test
    void anInstantTravelsAsSecondsAndNanos() {
        assertEquals("{\"k\":\"t\",\"v\":\"0:0\"}", Json.write(WireCodec.encodeValue(Instant.EPOCH)));
        assertEquals("{\"k\":\"t\",\"v\":\"1:500000000\"}",
                Json.write(WireCodec.encodeValue(Instant.ofEpochMilli(1_500))));
        assertEquals("{\"k\":\"t\",\"v\":\"0:1\"}",
                Json.write(WireCodec.encodeValue(Instant.ofEpochSecond(0, 1))));
        assertEquals("{\"k\":\"t\",\"v\":\"-1:0\"}",
                Json.write(WireCodec.encodeValue(Instant.ofEpochSecond(-1))));
        assertEquals("{\"k\":\"t\",\"v\":\"253402300800:0\"}",
                Json.write(WireCodec.encodeValue(Instant.ofEpochSecond(253_402_300_800L))));

        for (Instant t : new Instant[] {
                Instant.EPOCH, Instant.ofEpochSecond(-1, 1), Instant.ofEpochSecond(1_700_000_000L, 123_456_789),
                Instant.ofEpochSecond(253_402_300_800L), Instant.MIN, Instant.MAX }) {
            assertEquals(t, WireCodec.decodeValue(Json.parse(Json.write(WireCodec.encodeValue(t)))),
                    "instant did not survive the wire form: " + t);
        }
    }

    /** The same representation carries a log message's timestamp, so a change package has no ISO in it either. */
    @Test
    void aLogMessageTimestampUsesTheSameForm() {
        LogMessage stamped = new LogMessage("scott", Instant.ofEpochSecond(1_700_000_000L, 5), "edit");
        assertTrue(Json.write(WireCodec.encodeLog(stamped)).contains("\"timestamp\":\"1700000000:5\""),
                Json.write(WireCodec.encodeLog(stamped)));
        assertEquals(stamped, WireCodec.decodeLog(Json.parse(Json.write(WireCodec.encodeLog(stamped)))));
        assertEquals(new LogMessage("scott", null, "edit"),
                WireCodec.decodeLog(Json.parse(Json.write(WireCodec.encodeLog(new LogMessage("scott", null, "edit"))))));
    }

    @Test
    void theLegacyNumberFormStillDecodes() {
        assertEquals(1.0d, WireCodec.decodeValue(Json.parse("{\"k\":\"d\",\"v\":1.0}")));
        assertEquals(39.95d, WireCodec.decodeValue(Json.parse("{\"k\":\"d\",\"v\":39.95}")));
        assertEquals(1.5f, WireCodec.decodeValue(Json.parse("{\"k\":\"f\",\"v\":1.5}")));
        assertEquals(42L, WireCodec.decodeValue(Json.parse("{\"k\":\"l\",\"v\":42}")));
        assertEquals(Instant.EPOCH, WireCodec.decodeValue(Json.parse("{\"k\":\"t\",\"v\":\"1970-01-01T00:00:00Z\"}")));
        assertEquals(Instant.ofEpochSecond(0, 1),
                WireCodec.decodeValue(Json.parse("{\"k\":\"t\",\"v\":\"1970-01-01T00:00:00.000000001Z\"}")));
    }

    @Test
    void referenceOperationsRoundTrip() {
        assertEquals(new SingleReferenceOperation(book, "editor", null, author),
                roundTrip(new SingleReferenceOperation(book, "editor", null, author)));
        assertEquals(new SingleReferenceOperation(book, "editor", true, "edits", author, null),
                roundTrip(new SingleReferenceOperation(book, "editor", true, "edits", author, null)));
        assertEquals(new MultiReferenceOperation(book, "authors", true, 2, List.of(author)),
                roundTrip(new MultiReferenceOperation(book, "authors", true, 2, List.of(author))));
        assertEquals(new MReferenceMoveOperation(book, "authors", author, 3, 1),
                roundTrip(new MReferenceMoveOperation(book, "authors", author, 3, 1)));

        // Per-feature uniqueness survives the wire (it is not part of equals(), so assert it directly). A default
        // reference add is unique; a non-unique reference (e.g. mixed/ordered content) round-trips as non-unique.
        assertTrue(((MultiReferenceOperation) roundTrip(
                new MultiReferenceOperation(book, "authors", true, 0, List.of(author)))).unique());
        assertFalse(((MultiReferenceOperation) roundTrip(
                new MultiReferenceOperation(book, "authors", false, null, true, 0, List.of(author), false))).unique());
    }

    @Test
    void multiAttributeUniquenessSurvivesTheWire() {
        // Attribute uniqueness is per-feature and not part of equals(), so assert it directly. The default is a bag
        // (unique=false); a schema-declared unique attribute round-trips as a set.
        assertEquals(new MultiAttributeOperation(book, "notes", true, 0, List.of("a")),
                roundTrip(new MultiAttributeOperation(book, "notes", true, 0, List.of("a"))));
        assertFalse(((MultiAttributeOperation) roundTrip(
                new MultiAttributeOperation(book, "notes", true, 0, List.of("a")))).unique(), "default is a bag");
        assertTrue(((MultiAttributeOperation) roundTrip(
                new MultiAttributeOperation(book, "keywords", true, 0, List.of("a"), true))).unique(), "unique survives");
    }

    @Test
    void createDeleteEmbedsTheElementGraph() {
        ModelElement e = ModelElement.create(author, "Author");
        e.setAttribute("name", "Ada");
        e.setAttribute("works", 7);
        e.references("wrote").add(book);
        assertEquals(new CreateDeleteOperation(e, false), roundTrip(new CreateDeleteOperation(e, false)));
        assertEquals(new CreateDeleteOperation(e, true), roundTrip(new CreateDeleteOperation(e, true)));
    }

    @Test
    void compositePreservesNestedStructure() {
        CompositeOperation c = new CompositeOperation(List.of(
                new AttributeOperation(book, "title", null, "X"),
                new CompositeOperation(List.of(
                        new AttributeOperation(book, "subtitle", null, "Y"),
                        new SingleReferenceOperation(book, "editor", null, author)))));
        assertEquals(c, roundTrip(c));
    }

    @Test
    void changePackageAndProjectRoundTrip() {
        ChangePackage cp = new ChangePackage(List.of(
                new AttributeOperation(book, "title", null, "EMF"),
                new MultiReferenceOperation(book, "authors", true, 0, List.of(author))), log);
        assertEquals(cp.operations(),
                WireCodec.decodeChangePackage(Json.parse(Json.write(WireCodec.encodeChangePackage(cp)))).operations());

        InMemoryProject p = new InMemoryProject();
        ModelElement b = ModelElement.create(book, "Book");
        b.setAttribute("title", "EMF");
        b.references("authors").add(author);
        p.addElement(b);
        p.addElement(ModelElement.create(author, "Author"));
        Project decoded = WireCodec.decodeProject(Json.parse(Json.write(WireCodec.encodeProject(p))));
        assertEquals(p, decoded);
    }

    @Test
    void projectSurvivesTheStreamingSnapshotRoundTrip() throws Exception {
        // The durable state.snap format: one element streamed after another (no whole-graph handle table, no
        // depth-N recursion), reusing the same element encoding as the wire. It must round-trip a project exactly.
        InMemoryProject p = new InMemoryProject();
        ModelElement b = ModelElement.create(book, "Book");
        b.setAttribute("title", "EMF");
        b.setAttribute("copies", 7);         // Integer — its exact type must survive
        b.setAttribute("price", 39.95d);
        b.references("authors").add(author);
        b.attributeValues("tags").add("classic"); // a multi-valued attribute
        p.addElement(b);
        p.addElement(ModelElement.create(author, "Author"));

        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        WireCodec.writeProjectStream(p, bytes);
        Project decoded = WireCodec.readProjectStream(new java.io.ByteArrayInputStream(bytes.toByteArray()));

        assertEquals(p, decoded);
        assertEquals(Integer.class, decoded.element(book).attributes().get("copies").getClass(),
                "the streaming form preserves attribute types, like the wire form");
    }

    @Test
    void readingANonSnapshotStreamIsRejected() {
        assertThrows(java.io.IOException.class,
                () -> WireCodec.readProjectStream(new java.io.ByteArrayInputStream(new byte[] {1, 2, 3, 4, 5, 6, 7, 8})),
                "a stream without the snapshot magic is not silently accepted");
    }

    @Test
    void everyOperationKindSurvivesTheCompactBinaryRoundTrip() {
        ModelElement e = ModelElement.create(author, "Author");
        e.setAttribute("name", "Ada");
        e.setAttribute("works", 7);
        e.references("wrote").add(book);
        List<AbstractOperation> taxonomy = List.of(
                new AttributeOperation(book, "title", "old", "new"),
                new AttributeOperation(book, "copies", null, 3),
                new AttributeOperation(book, "price", null, 39.95d),
                new SingleReferenceOperation(book, "editor", true, "edits", author, null),
                new MultiReferenceOperation(book, "authors", true, 2, List.of(author)),
                new MReferenceMoveOperation(book, "authors", author, 3, 1),
                new ReparentOperation(book, author, "wrote", 0, shelf, "holds", 2),
                new CreateDeleteOperation(e, false),
                new CompositeOperation(List.of(
                        new AttributeOperation(book, "title", null, "X"),
                        new SingleReferenceOperation(book, "editor", null, author))));
        for (AbstractOperation op : taxonomy) {
            assertEquals(op, WireCodec.decodeOpBinary(WireCodec.encodeOpBinary(op)), op.getClass().getSimpleName());
        }
        // Integer type is preserved through the binary form (not widened to Long).
        AbstractOperation intOp = WireCodec.decodeOpBinary(
                WireCodec.encodeOpBinary(new AttributeOperation(book, "copies", null, 3)));
        assertEquals(Integer.class, ((AttributeOperation) intOp).newValue().getClass());
    }

    @Test
    void theCompactBinaryFormIsMuchSmallerThanJavaSerialization() throws Exception {
        AbstractOperation op = new AttributeOperation(book, "title", "Refactoring", "Refactoring, 2nd ed");
        int binary = WireCodec.encodeOpBinary(op).length;
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (java.io.ObjectOutputStream out = new java.io.ObjectOutputStream(bos)) {
            out.writeObject(op);
        }
        int javaSerialized = bos.toByteArray().length;
        assertTrue(binary * 2 < javaSerialized,
                "compact binary (" + binary + " B) should be < half of Java serialization (" + javaSerialized + " B)");
    }

    @Test
    void jsonHandlesEscapesAndNesting() {
        Object v = Json.parse(Json.write(Json.obj(
                "s", "quote:\" backslash:\\ newline:\n tab:\t",
                "n", 42L, "d", 3.5d, "b", true, "nil", null,
                "arr", List.of("a", 1L, false))));
        assertEquals("quote:\" backslash:\\ newline:\n tab:\t", ((java.util.Map<?, ?>) v).get("s"));
        assertEquals(List.of("a", 1L, false), ((java.util.Map<?, ?>) v).get("arr"));
    }

    /**
     * This tier's half of the share's progress seam: the encode counts one unit per element and states no
     * total.
     *
     * <p>Structured the way {@code ACheckoutSaysHowFarItHasGotTest} describes for the read side — each tier
     * proves its own half, and only a test with every tier on its classpath can show that a bar moves. The
     * encode is the half that lives here.
     *
     * <p><b>{@code expecting} must not be called</b>, and that is the assertion with teeth. {@code Project}
     * exposes {@code elementIds()} and no {@code size()}, so the only way to a denominator is a pre-walk of
     * every id whose sole output is that number — a cost a progress bar must not add to the wait it describes.
     * A future edit that "improves" this by stating a total has paid for exactly that walk, and the recorder
     * below is what notices.
     */
    @Test
    void encodeProjectCountsEveryElementAndClaimsNoTotal() {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < 7; i++) {
            project.addElement(ModelElement.create(ModelElementId.fromString("e" + i), "Thing"));
        }
        int[] worked = {0};
        int[] expectings = {0};
        WireCodec.encodeProject(project, new com.humanfactor.emf.repository.progress.WorkCounter() {
            @Override
            public void expecting(int units) {
                expectings[0]++;
            }

            @Override
            public void worked(int units) {
                worked[0] += units;
            }
        });

        assertEquals(7, worked[0], "one unit per element encoded, which is what lets a caller tally the "
                + "element count without walking the ids itself");
        assertEquals(0, expectings[0], "and no denominator is stated: there is none to state without a "
                + "pre-walk, and ProgressSink.counting turns a counter that works without expecting into an "
                + "honest indeterminate task");
    }

    /** The uncounted form is the ordinary one and must be unchanged by the overload above. */
    @Test
    void encodeProjectWithoutACounterEncodesTheSameThing() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("b0"), "Book"));
        assertEquals(WireCodec.encodeProject(project, com.humanfactor.emf.repository.progress.WorkCounter.NONE),
                WireCodec.encodeProject(project),
                "the one-argument form must differ from the counting form only in what it reports");
    }
}
