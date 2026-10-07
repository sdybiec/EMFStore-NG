package com.humanfactor.emf.repository.clientkit.realtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link SpeculationCodec} — the speculation frames round-trip, and a malformed frame is refused rather than
 * mis-decoded (offline-client spec §10.6).
 *
 * <p>The refusals matter more here than they do for presence. A presence frame arrives from the server and describes
 * who is where; a speculation frame carries <b>another user's operations</b>, so the decoder is the boundary between
 * a peer and the local model. Every assertion below that a bad frame throws is an assertion that it is not quietly
 * reinterpreted into a plausible good one.
 */
class SpeculationCodecTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book-1");

    private static List<AbstractOperation> ops(String... values) {
        List<AbstractOperation> ops = new java.util.ArrayList<>();
        for (String value : values) {
            ops.add(new AttributeOperation(BOOK, "title", null, value));
        }
        return List.copyOf(ops);
    }

    @Test
    void aSpeculateFrameRoundTrips() {
        SpeculationFrame.Speculate sent = new SpeculationFrame.Speculate(7, ops("Dune", "Dune Messiah"));

        SpeculationFrame back = SpeculationCodec.decode(SpeculationCodec.encode(sent));

        assertTrue(back instanceof SpeculationFrame.Speculate, "decoded as " + back.getClass());
        SpeculationFrame.Speculate decoded = (SpeculationFrame.Speculate) back;
        assertEquals(7, decoded.seq());
        assertEquals(2, decoded.ops().size());
        assertEquals(sent.ops(), decoded.ops(), "the operation taxonomy survives the WireCodec round trip");
    }

    @Test
    void anAbandonFrameRoundTrips() {
        assertTrue(SpeculationCodec.decode(SpeculationCodec.encode(new SpeculationFrame.Abandon()))
                instanceof SpeculationFrame.Abandon);
    }

    @Test
    void aSpeculatedFrameRoundTripsWithItsOrigin() {
        SpeculationFrame.Speculated sent = new SpeculationFrame.Speculated("ana", 1, ops("Dune"));

        SpeculationFrame.Speculated back =
                (SpeculationFrame.Speculated) SpeculationCodec.decode(SpeculationCodec.encode(sent));

        assertEquals("ana", back.origin());
        assertEquals(1, back.seq());
        assertEquals(sent.ops(), back.ops());
    }

    @Test
    void anAbandonedFrameRoundTripsWithItsOrigin() {
        SpeculationFrame.Abandoned back =
                (SpeculationFrame.Abandoned) SpeculationCodec.decode(
                        SpeculationCodec.encode(new SpeculationFrame.Abandoned("bob")));

        assertEquals("bob", back.origin());
    }

    @Test
    void aFrameWithNoTypeTagIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> SpeculationCodec.decode("{\"seq\":1,\"ops\":[]}"));
    }

    @Test
    void anUnknownTypeTagIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> SpeculationCodec.decode("{\"t\":\"announce\"}"),
                "a presence frame is not a speculation frame, even though both are frames");
    }

    @Test
    void aSpeculateFrameWithoutOpsIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> SpeculationCodec.decode("{\"t\":\"speculate\",\"seq\":1}"));
    }

    @Test
    void aSpeculateFrameWhoseOpsAreNotAnArrayIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> SpeculationCodec.decode("{\"t\":\"speculate\",\"seq\":1,\"ops\":\"Dune\"}"));
    }

    /** An empty operation list is refused by the frame itself, so a numbered no-op can never reach the wire. */
    @Test
    void anEmptyOperationListIsRefusedAtConstructionAndOnDecode() {
        assertThrows(IllegalArgumentException.class, () -> new SpeculationFrame.Speculate(1, List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> SpeculationCodec.decode("{\"t\":\"speculate\",\"seq\":1,\"ops\":[]}"));
    }

    /**
     * A sequence number below 1 is refused.
     *
     * <p>Not pedantry: 1 means "start of a stream" to a receiver, so a 0 would be a frame that is neither a start nor
     * a successor of anything — it would land in the gap branch and silently drop a preview that was fine.
     */
    @Test
    void aSequenceNumberBelowOneIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new SpeculationFrame.Speculate(0, ops("Dune")));
        assertThrows(IllegalArgumentException.class,
                () -> SpeculationCodec.decode("{\"t\":\"speculate\",\"seq\":0,\"ops\":[]}"));
    }

    /**
     * A fractional {@code seq} is refused rather than truncated.
     *
     * <p>Truncating {@code 2.5} to {@code 2} would turn a malformed frame into a perfectly plausible duplicate or
     * out-of-order one, which the gap rule would then act on as if it were real.
     */
    @Test
    void aFractionalSequenceNumberIsRefusedRatherThanTruncated() {
        assertThrows(IllegalArgumentException.class,
                () -> SpeculationCodec.decode("{\"t\":\"speculate\",\"seq\":2.5,\"ops\":[]}"));
    }

    @Test
    void aSpeculatedFrameWithNoOriginIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> SpeculationCodec.decode("{\"t\":\"speculated\",\"seq\":1,\"ops\":[]}"));
        assertThrows(IllegalArgumentException.class, () -> new SpeculationFrame.Speculated("", 1, ops("Dune")));
    }

    @Test
    void outrightJunkIsRefused() {
        assertThrows(RuntimeException.class, () -> SpeculationCodec.decode("not json at all"));
    }

    /**
     * The encoded operations use the transport's own schema, not a second one invented for speculation.
     *
     * <p>Pinned because the alternative is attractive and wrong: a bespoke "lightweight" speculative encoding would
     * be a second place that has to track {@code AbstractOperation}, and the first operation kind added after that
     * would preview correctly on one path and not the other.
     */
    @Test
    void theOperationsAreEncodedByTheSharedTransportSchema() {
        String json = SpeculationCodec.encode(new SpeculationFrame.Speculate(1, ops("Dune")));
        Object envelope = com.humanfactor.emf.repository.transport.Json.parseObject(json).get("ops");

        assertEquals(com.humanfactor.emf.repository.transport.WireCodec.encodeOps(ops("Dune")), envelope,
                "the ops payload is exactly WireCodec's encoding");
        assertFalse(json.contains("\"origin\""), "a client->server frame never names its own user");
    }
}
