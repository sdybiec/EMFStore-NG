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
}
