package com.humanfactor.emf.repository.clientkit.realtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.model.ModelElementId;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The presence wire codec (design note presence-websocket-channel.md): faithful round-trips and strict decoding. */
class PresenceCodecTest {

    private static Presence peer(String user, String node, String iso) {
        return new Presence(user, ModelElementId.fromString(node), Instant.parse(iso));
    }

    private static PresenceFrame roundTrip(PresenceFrame frame) {
        return PresenceCodec.decode(PresenceCodec.encode(frame));
    }

    @Test
    void announceRoundTripsNodeAndSince() {
        PresenceFrame.Announce frame = new PresenceFrame.Announce(
                ModelElementId.fromString("node-42"), Instant.parse("2026-08-14T10:15:30.500Z"));
        assertEquals(frame, roundTrip(frame));
    }

    @Test
    void withdrawPingPongRoundTrip() {
        assertEquals(new PresenceFrame.Withdraw(), roundTrip(new PresenceFrame.Withdraw()));
        assertEquals(new PresenceFrame.Ping(), roundTrip(new PresenceFrame.Ping()));
        assertEquals(new PresenceFrame.Pong(), roundTrip(new PresenceFrame.Pong()));
    }

    @Test
    void presentRoundTripsPeersInOrder() {
        PresenceFrame.Present frame = new PresenceFrame.Present(List.of(
                peer("ana", "node-a", "2026-08-14T10:00:00Z"),
                peer("bob", "node-b", "2026-08-14T10:05:00Z")));
        PresenceFrame decoded = roundTrip(frame);
        assertEquals(frame, decoded);
        assertEquals(List.of("ana", "bob"),
                ((PresenceFrame.Present) decoded).peers().stream().map(Presence::username).toList());
    }

    @Test
    void presentWithNoPeersRoundTrips() {
        PresenceFrame.Present frame = new PresenceFrame.Present(List.of());
        assertEquals(frame, roundTrip(frame));
    }

    @Test
    void announceEncodesTheExpectedWireShape() {
        String json = PresenceCodec.encode(new PresenceFrame.Announce(
                ModelElementId.fromString("n1"), Instant.parse("2026-08-14T10:00:00Z")));
        assertTrue(json.contains("\"t\":\"announce\""), json);
        assertTrue(json.contains("\"node\":\"n1\""), json);
        assertTrue(json.contains("\"since\":\"2026-08-14T10:00:00Z\""), json);
    }

    @Test
    void decodeRejectsMissingType() {
        assertThrows(IllegalArgumentException.class, () -> PresenceCodec.decode("{\"node\":\"n1\"}"));
    }

    @Test
    void decodeRejectsUnknownType() {
        assertThrows(IllegalArgumentException.class, () -> PresenceCodec.decode("{\"t\":\"bogus\"}"));
    }

    @Test
    void decodeRejectsMalformedSince() {
        assertThrows(IllegalArgumentException.class,
                () -> PresenceCodec.decode("{\"t\":\"announce\",\"node\":\"n1\",\"since\":\"not-a-time\"}"));
    }

    @Test
    void decodeRejectsNonArrayPeers() {
        assertThrows(IllegalArgumentException.class,
                () -> PresenceCodec.decode("{\"t\":\"present\",\"peers\":\"nope\"}"));
    }
}
