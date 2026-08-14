package com.humanfactor.emf.repository.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.transport.Json;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The server presence wire (design note presence-websocket-channel.md): strict client parsing, snapshot formatting. */
class PresenceWireTest {

    @Test
    void parsesAnnounce() {
        PresenceWire.ClientFrame frame = PresenceWire.parseClient(
                "{\"t\":\"announce\",\"node\":\"n1\",\"since\":\"2026-08-14T10:00:00Z\"}");
        assertEquals(new PresenceWire.Announce("n1", Instant.parse("2026-08-14T10:00:00Z")), frame);
    }

    @Test
    void parsesWithdrawAndPing() {
        assertEquals(new PresenceWire.Withdraw(), PresenceWire.parseClient("{\"t\":\"withdraw\"}"));
        assertEquals(new PresenceWire.Ping(), PresenceWire.parseClient("{\"t\":\"ping\"}"));
    }

    @Test
    void rejectsMissingUnknownAndMalformedFrames() {
        assertThrows(IllegalArgumentException.class, () -> PresenceWire.parseClient("{\"node\":\"n1\"}"));
        assertThrows(IllegalArgumentException.class, () -> PresenceWire.parseClient("{\"t\":\"present\"}"));
        assertThrows(IllegalArgumentException.class,
                () -> PresenceWire.parseClient("{\"t\":\"announce\",\"node\":\"n1\",\"since\":\"nope\"}"));
    }

    @Test
    void formatsPresentSnapshotWithServerOwnedUsernames() {
        String json = PresenceWire.present(List.of(
                new PresencePeer("ana", "na", Instant.parse("2026-08-14T10:00:00Z")),
                new PresencePeer("bob", "nb", Instant.parse("2026-08-14T10:05:00Z"))));

        // Re-read with the shared Json to assert the exact wire shape the kit's PresenceCodec decodes.
        Map<String, Object> m = Json.parseObject(json);
        assertEquals("present", m.get("t"));
        @SuppressWarnings("unchecked")
        List<Object> peers = (List<Object>) m.get("peers");
        assertEquals(2, peers.size());
        @SuppressWarnings("unchecked")
        Map<String, Object> first = (Map<String, Object>) peers.get(0);
        assertEquals("ana", first.get("user"));
        assertEquals("na", first.get("node"));
        assertEquals("2026-08-14T10:00:00Z", first.get("since"));
    }

    @Test
    void formatsPong() {
        assertTrue(PresenceWire.pong().contains("\"t\":\"pong\""));
    }
}
