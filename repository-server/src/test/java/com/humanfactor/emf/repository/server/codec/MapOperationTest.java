package com.humanfactor.emf.repository.server.codec;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MapOperation;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@link MapOperation} over a map-valued feature (an EMF EMap; spec §4.2, §4.1): put/update/remove apply
 * robustly, reverse is involutive and cancels, equality is value-based, and a map-bearing version round-trips
 * through both the binary and JSON/compact-binary codecs.
 */
class MapOperationTest {

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    private Project projectWith(ModelElement element) {
        InMemoryProject p = new InMemoryProject();
        p.addElement(element);
        return p;
    }

    @Test
    void putThenUpdateThenRemove() {
        ModelElement e = ModelElement.create(id("cfg"), "Config");
        Project p = projectWith(e);

        // put a fresh key
        new MapOperation(id("cfg"), "settings", "theme", null, MapValue.datatype("dark")).apply(p);
        assertEquals(MapValue.datatype("dark"), p.element(id("cfg")).mapValues("settings").get("theme"));

        // update the value
        new MapOperation(id("cfg"), "settings", "theme",
                MapValue.datatype("dark"), MapValue.datatype("light")).apply(p);
        assertEquals(MapValue.datatype("light"), p.element(id("cfg")).mapValues("settings").get("theme"));

        // remove the key
        new MapOperation(id("cfg"), "settings", "theme", MapValue.datatype("light"), null).apply(p);
        assertTrue(p.element(id("cfg")).mapValues("settings").isEmpty());
    }

    @Test
    void reverseIsInvolutiveAndCancels() {
        MapOperation put = new MapOperation(id("cfg"), "settings", "k", null, MapValue.datatype("v"));
        assertEquals(put, put.reverse().reverse());

        ModelElement e = ModelElement.create(id("cfg"), "Config");
        Project p = projectWith(e);
        put.apply(p);
        put.reverse().apply(p); // undo restores the prior (empty) state
        assertTrue(p.element(id("cfg")).mapValues("settings").isEmpty());
    }

    @Test
    void applyOnaMissingElementIsaNoOp() {
        Project p = new InMemoryProject(); // element "cfg" does not exist
        new MapOperation(id("cfg"), "settings", "k", null, MapValue.datatype("v")).apply(p); // must not throw
        assertNull(p.element(id("cfg")));
    }

    @Test
    void equalityIsValueBased() {
        assertEquals(
                new MapOperation(id("cfg"), "settings", "k", null, MapValue.datatype("v")),
                new MapOperation(id("cfg"), "settings", "k", null, MapValue.datatype("v")));
        assertEquals(
                new MapOperation(id("cfg"), "settings", "k", null, MapValue.datatype("v")).hashCode(),
                new MapOperation(id("cfg"), "settings", "k", null, MapValue.datatype("v")).hashCode());
    }

    @Test
    void aReferenceValuedEntryStoresAnElementId() {
        ModelElement e = ModelElement.create(id("owner"), "Owner");
        Project p = projectWith(e);
        new MapOperation(id("owner"), "children", "first", null, MapValue.ref(id("child"))).apply(p);
        MapValue cell = p.element(id("owner")).mapValues("children").get("first");
        assertTrue(cell.isReference());
        assertEquals(id("child"), cell.reference());
    }

    @Test
    void aMapBearingVersionRoundTripsThroughBothCodecs() {
        ModelElement cfg = ModelElement.create(id("cfg"), "Config");
        cfg.mapValues("settings").put("theme", MapValue.datatype("dark"));
        cfg.mapValues("settings").put("size", MapValue.datatype(12));       // a non-string datatype value
        cfg.mapValues("owners").put("lead", MapValue.ref(id("alice")));     // a reference value
        cfg.mapValues("roles").put(id("alice"), MapValue.datatype("admin")); // an EObject (id) key
        InMemoryProject snapshot = new InMemoryProject();
        snapshot.addElement(cfg);
        snapshot.addElement(ModelElement.create(id("alice"), "Person"));

        List<AbstractOperation> ops = List.of(
                new MapOperation(id("cfg"), "settings", "theme",
                        MapValue.datatype("dark"), MapValue.datatype("light")),
                new MapOperation(id("cfg"), "settings", "gone", MapValue.datatype("x"), null),
                new MapOperation(id("cfg"), "roles", id("alice"),                 // an EObject-keyed put
                        null, MapValue.datatype("admin")));
        Version original = new Version(VersionId.of("v1"), "main", 1, null, null,
                new ChangePackage(ops, new LogMessage("al", Instant.ofEpochSecond(1), "m")),
                Snapshot.of(snapshot));

        // Binary codec (persistence).
        BinaryVersionCodec binary = new BinaryVersionCodec();
        Version viaBinary = binary.decode("p", binary.encode("p", original));
        assertEquals(ops, viaBinary.changePackage().operations());
        assertEquals(cfg, viaBinary.snapshot().state().element(id("cfg")));

        // Wire codec (JSON) and its compact binary form (per op).
        for (AbstractOperation op : ops) {
            assertEquals(op, WireCodec.decodeOp(WireCodec.encodeOp(op)));
            assertEquals(op, WireCodec.decodeOpBinary(WireCodec.encodeOpBinary(op)));
        }
        Project viaJson = WireCodec.decodeProject(WireCodec.encodeProject(snapshot));
        assertEquals(cfg, viaJson.element(id("cfg")));
    }
}
