package com.humanfactor.emf.repository.server.codec;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MAttributeMoveOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@link MultiAttributeOperation} and {@link MAttributeMoveOperation} over a many-valued attribute
 * (spec §4.2, §4.1): index-addressed add/remove and move apply robustly and preserve order, reverse is
 * involutive and cancels, equality is value-based, and a multi-attribute-bearing version round-trips through
 * both the binary and JSON/compact-binary codecs.
 */
class MultiAttributeOperationTest {

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    private Project projectWith(ModelElement element) {
        InMemoryProject p = new InMemoryProject();
        p.addElement(element);
        return p;
    }

    @Test
    void addsInsertAtIndexPreservingOrder() {
        ModelElement e = ModelElement.create(id("b"), "Book");
        Project p = projectWith(e);
        new MultiAttributeOperation(id("b"), "tags", true, 0, List.of("a", "c")).apply(p);
        new MultiAttributeOperation(id("b"), "tags", true, 1, List.of("b")).apply(p);
        assertEquals(List.of("a", "b", "c"), p.element(id("b")).attributeValues("tags"));
    }

    @Test
    void removeDeletesMatchingValues() {
        ModelElement e = ModelElement.create(id("b"), "Book");
        Project p = projectWith(e);
        new MultiAttributeOperation(id("b"), "tags", true, 0, List.of("a", "b", "c")).apply(p);
        new MultiAttributeOperation(id("b"), "tags", false, 0, List.of("b")).apply(p);
        assertEquals(List.of("a", "c"), p.element(id("b")).attributeValues("tags"));
    }

    @Test
    void moveReordersAValue() {
        ModelElement e = ModelElement.create(id("b"), "Book");
        Project p = projectWith(e);
        new MultiAttributeOperation(id("b"), "tags", true, 0, List.of("a", "b", "c")).apply(p);
        new MAttributeMoveOperation(id("b"), "tags", "a", 0, 2).apply(p);
        assertEquals(List.of("b", "c", "a"), p.element(id("b")).attributeValues("tags"));
    }

    @Test
    void reverseIsInvolutiveAndCancels() {
        MultiAttributeOperation add = new MultiAttributeOperation(id("b"), "tags", true, 0, List.of("x"));
        assertEquals(add, add.reverse().reverse());
        MAttributeMoveOperation move = new MAttributeMoveOperation(id("b"), "tags", "x", 0, 1);
        assertEquals(move, move.reverse().reverse());

        ModelElement e = ModelElement.create(id("b"), "Book");
        Project p = projectWith(e);
        add.apply(p);
        add.reverse().apply(p); // undo restores the prior (empty) state
        assertTrue(p.element(id("b")).attributeValues("tags").isEmpty());
    }

    @Test
    void applyOnaMissingElementIsaNoOp() {
        Project p = new InMemoryProject();
        new MultiAttributeOperation(id("b"), "tags", true, 0, List.of("x")).apply(p); // must not throw
        new MAttributeMoveOperation(id("b"), "tags", "x", 0, 1).apply(p);
        assertNull(p.element(id("b")));
    }

    @Test
    void aNullValueIsCarried() {
        ModelElement e = ModelElement.create(id("b"), "Book");
        Project p = projectWith(e);
        new MultiAttributeOperation(id("b"), "tags", true, 0, Arrays.asList("a", null)).apply(p);
        assertEquals(Arrays.asList("a", null), p.element(id("b")).attributeValues("tags"));
    }

    @Test
    void equalityIsValueBased() {
        assertEquals(
                new MultiAttributeOperation(id("b"), "tags", true, 1, List.of("x")),
                new MultiAttributeOperation(id("b"), "tags", true, 1, List.of("x")));
        assertEquals(
                new MAttributeMoveOperation(id("b"), "tags", "x", 0, 2),
                new MAttributeMoveOperation(id("b"), "tags", "x", 0, 2));
        // A move is not equal to a plain remove even though it extends it.
        assertTrue(!new MAttributeMoveOperation(id("b"), "tags", "x", 0, 2)
                .equals(new MultiAttributeOperation(id("b"), "tags", false, 0, List.of("x"))));
    }

    @Test
    void aMultiAttributeBearingVersionRoundTripsThroughBothCodecs() {
        ModelElement book = ModelElement.create(id("b"), "Book");
        book.attributeValues("tags").addAll(List.of("epic", "classic"));   // string values
        book.attributeValues("ratings").addAll(List.of(4, 5));             // non-string datatype values
        InMemoryProject snapshot = new InMemoryProject();
        snapshot.addElement(book);

        List<AbstractOperation> ops = List.of(
                new MultiAttributeOperation(id("b"), "tags", true, 2, List.of("rare")),
                new MultiAttributeOperation(id("b"), "tags", false, 0, List.of("epic")),
                new MAttributeMoveOperation(id("b"), "ratings", 4, 0, 1));
        Version original = new Version(VersionId.of("v1"), "main", 1, null, null,
                new ChangePackage(ops, new LogMessage("al", Instant.ofEpochSecond(1), "m")),
                Snapshot.of(snapshot));

        BinaryVersionCodec binary = new BinaryVersionCodec();
        Version viaBinary = binary.decode("p", binary.encode("p", original));
        assertEquals(ops, viaBinary.changePackage().operations());
        assertEquals(book, viaBinary.snapshot().state().element(id("b")));

        for (AbstractOperation op : ops) {
            assertEquals(op, WireCodec.decodeOp(WireCodec.encodeOp(op)));
            assertEquals(op, WireCodec.decodeOpBinary(WireCodec.encodeOpBinary(op)));
        }
        Project viaJson = WireCodec.decodeProject(WireCodec.encodeProject(snapshot));
        assertEquals(book, viaJson.element(id("b")));
    }
}
