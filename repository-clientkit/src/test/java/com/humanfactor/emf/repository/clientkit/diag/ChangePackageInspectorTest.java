package com.humanfactor.emf.repository.clientkit.diag;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.transport.WireCodec;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static com.humanfactor.emf.repository.clientkit.diag.DiagFixtures.composite;
import static com.humanfactor.emf.repository.clientkit.diag.DiagFixtures.leaf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link ChangePackageInspector} semantic + raw-wire views (drill-down §2). */
class ChangePackageInspectorTest {

    private final ChangePackageInspector inspector = new ChangePackageInspector();

    @Test
    void semanticRendersLabelsAndCounts() {
        List<AbstractOperation> ops = List.of(leaf("a"), composite(leaf("b"), leaf("c")));

        assertEquals(List.of("Leaf on a", "Composite change (2 changes)"), inspector.semantic(ops));
        assertEquals(2, inspector.compositeCount(ops));
        assertEquals(3, inspector.overallCount(ops));
    }

    @Test
    void rawWireEncodesAndRoundTripsThroughWireCodec() {
        LogMessage log = new LogMessage("alice", Instant.parse("2026-01-01T00:00:00Z"), "initial import");

        Map<String, Object> wire = inspector.rawWire(List.of(), log);

        assertNotNull(wire, "raw wire is the JSON a commit sends");
        ChangePackage decoded = WireCodec.decodeChangePackage(wire);
        assertTrue(decoded.operations().isEmpty(), "round-trips through the real codec");
        assertEquals("initial import", decoded.logMessage().message());
    }
}
