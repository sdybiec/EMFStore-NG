package com.humanfactor.emf.repository.server.codec;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.FeatureMapMoveOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@link FeatureMapOperation} over a feature-map-valued feature (an EMF FeatureMap; spec §4.2, §4.1):
 * index-addressed add/remove apply robustly and preserve order, reverse is involutive and cancels, equality
 * is value-based, and a feature-map-bearing version round-trips through both the binary and JSON/compact-binary
 * codecs.
 */
class FeatureMapOperationTest {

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
        ModelElement e = ModelElement.create(id("lib"), "Library");
        Project p = projectWith(e);

        new FeatureMapOperation(id("lib"), "books", true, 0, FeatureMapEntry.ref("borrowed", id("b1"))).apply(p);
        new FeatureMapOperation(id("lib"), "books", true, 1, FeatureMapEntry.ref("returned", id("b2"))).apply(p);
        new FeatureMapOperation(id("lib"), "books", true, 1, FeatureMapEntry.ref("borrowed", id("b3"))).apply(p);

        assertEquals(List.of(
                        FeatureMapEntry.ref("borrowed", id("b1")),
                        FeatureMapEntry.ref("borrowed", id("b3")),
                        FeatureMapEntry.ref("returned", id("b2"))),
                p.element(id("lib")).featureMap("books"));
    }

    @Test
    void removeDeletesTheEntryAtIndex() {
        ModelElement e = ModelElement.create(id("lib"), "Library");
        Project p = projectWith(e);
        FeatureMapEntry x = FeatureMapEntry.datatype("kind", "x");
        new FeatureMapOperation(id("lib"), "books", true, 0, x).apply(p);
        new FeatureMapOperation(id("lib"), "books", false, 0, x).apply(p);
        assertTrue(p.element(id("lib")).featureMap("books").isEmpty());
    }

    @Test
    void removeAtaMismatchedIndexIsaNoOp() {
        ModelElement e = ModelElement.create(id("lib"), "Library");
        Project p = projectWith(e);
        FeatureMapEntry present = FeatureMapEntry.datatype("kind", "here");
        new FeatureMapOperation(id("lib"), "books", true, 0, present).apply(p);
        // Removing a different entry at that index does nothing (the entry does not match).
        new FeatureMapOperation(id("lib"), "books", false, 0, FeatureMapEntry.datatype("kind", "other")).apply(p);
        assertEquals(List.of(present), p.element(id("lib")).featureMap("books"));
    }

    @Test
    void reverseIsInvolutiveAndCancels() {
        FeatureMapEntry entry = FeatureMapEntry.ref("borrowed", id("b1"));
        FeatureMapOperation add = new FeatureMapOperation(id("lib"), "books", true, 0, entry);
        assertEquals(add, add.reverse().reverse());

        ModelElement e = ModelElement.create(id("lib"), "Library");
        Project p = projectWith(e);
        add.apply(p);
        add.reverse().apply(p); // undo restores the prior (empty) state
        assertTrue(p.element(id("lib")).featureMap("books").isEmpty());
    }

    @Test
    void applyOnaMissingElementIsaNoOp() {
        Project p = new InMemoryProject(); // element "lib" does not exist
        new FeatureMapOperation(id("lib"), "books", true, 0, FeatureMapEntry.datatype("k", "v")).apply(p); // no throw
        assertNull(p.element(id("lib")));
    }

    @Test
    void equalityIsValueBased() {
        FeatureMapEntry entry = FeatureMapEntry.ref("borrowed", id("b1"));
        assertEquals(
                new FeatureMapOperation(id("lib"), "books", true, 2, entry),
                new FeatureMapOperation(id("lib"), "books", true, 2, entry));
        assertEquals(
                new FeatureMapOperation(id("lib"), "books", true, 2, entry).hashCode(),
                new FeatureMapOperation(id("lib"), "books", true, 2, entry).hashCode());
    }

    @Test
    void aMoveReordersTheEntryAndReversesBack() {
        ModelElement e = ModelElement.create(id("lib"), "Library");
        Project p = projectWith(e);
        FeatureMapEntry b1 = FeatureMapEntry.ref("borrowed", id("b1"));
        FeatureMapEntry b2 = FeatureMapEntry.ref("returned", id("b2"));
        FeatureMapEntry b3 = FeatureMapEntry.ref("borrowed", id("b3"));
        p.element(id("lib")).featureMap("books").addAll(List.of(b1, b2, b3));

        // Move the entry at index 2 (b3) to the front.
        FeatureMapMoveOperation move = new FeatureMapMoveOperation(id("lib"), "books", b3, 2, 0);
        move.apply(p);
        assertEquals(List.of(b3, b1, b2), p.element(id("lib")).featureMap("books"), "the entry moved, nothing lost");

        move.reverse().apply(p);
        assertEquals(List.of(b1, b2, b3), p.element(id("lib")).featureMap("books"), "reverse restores the order");
        assertEquals(move, move.reverse().reverse());
    }

    @Test
    void aFeatureMapBearingVersionRoundTripsThroughBothCodecs() {
        ModelElement lib = ModelElement.create(id("lib"), "Library");
        lib.featureMap("books").add(FeatureMapEntry.ref("borrowed", id("b1")));   // reference entry
        lib.featureMap("books").add(FeatureMapEntry.datatype("note", "hello"));   // datatype entry
        InMemoryProject snapshot = new InMemoryProject();
        snapshot.addElement(lib);
        snapshot.addElement(ModelElement.create(id("b1"), "Book"));

        List<AbstractOperation> ops = List.of(
                new FeatureMapOperation(id("lib"), "books", true, 2, FeatureMapEntry.ref("returned", id("b2"))),
                new FeatureMapMoveOperation(id("lib"), "books", FeatureMapEntry.ref("returned", id("b2")), 2, 0),
                new FeatureMapOperation(id("lib"), "books", false, 0, FeatureMapEntry.ref("borrowed", id("b1"))));
        Version original = new Version(VersionId.of("v1"), "main", 1, null, null,
                new ChangePackage(ops, new LogMessage("al", Instant.ofEpochSecond(1), "m")),
                Snapshot.of(snapshot));

        // Binary codec (persistence).
        BinaryVersionCodec binary = new BinaryVersionCodec();
        Version viaBinary = binary.decode("p", binary.encode("p", original));
        assertEquals(ops, viaBinary.changePackage().operations());
        assertEquals(lib, viaBinary.snapshot().state().element(id("lib")));

        // Wire codec (JSON) and its compact binary form (per op).
        for (AbstractOperation op : ops) {
            assertEquals(op, WireCodec.decodeOp(WireCodec.encodeOp(op)));
            assertEquals(op, WireCodec.decodeOpBinary(WireCodec.encodeOpBinary(op)));
        }
        Project viaJson = WireCodec.decodeProject(WireCodec.encodeProject(snapshot));
        assertEquals(lib, viaJson.element(id("lib")));
    }
}
